package com.sysadmindoc.callshield.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Android 17 ignores volume changes and silences playback from an app with no
 * visible activity and no foreground service, whatever its target SDK. Senior
 * care's ring floor, spoken name, call volume floor and reminders, and the SIT
 * tone, run from a receiver, the screening service, an alarm or the caller ID
 * overlay, so each one holds [SoundHoldService] while it plays. With
 * `adb shell cmd audio set-hardening throw` on an API 37 emulator, a ring floor
 * without it logs `AudioHardening ... ignored for com.sysadmindoc.callshield`.
 *
 * Android lets a background app start the service only at some moments:
 * during call screening, from an exact alarm, with a visible overlay, or with
 * the battery exemption. When it refuses, the sound goes ahead as it did before.
 * Safe from any thread; [hold]'s block runs on the caller's thread, or on the
 * main thread when it waits for the service.
 */
internal object SoundHold {
    const val RING = "ring"
    const val SCREENING = "screening"
    const val CALL_VOLUME = "call_volume"
    const val REMINDER = "reminder"
    const val SIT_TONE = "sit_tone"

    private const val TAG = "SoundHold"

    /** How long [hold]'s block waits for the service before it runs anyway. */
    internal const val START_WAIT_MS = 1_000L

    private val main = Handler(Looper.getMainLooper())
    private val holders = mutableSetOf<String>()
    private val waiting = mutableListOf<Runnable>()
    private var running: SoundHoldService? = null
    private var starting = false

    /** Whether the service is in the foreground now. */
    val isForeground: Boolean get() = running != null

    /**
     * Holds the service for [who] and runs [then] once it's in the foreground,
     * at once when it already is or Android refuses to start it, and after
     * [START_WAIT_MS] at the latest.
     */
    @Synchronized
    fun hold(
        context: Context,
        who: String,
        then: () -> Unit = {},
    ) {
        holders.add(who)
        if (running != null) {
            then()
            return
        }
        if (!starting) {
            val app = context.applicationContext
            try {
                ContextCompat.startForegroundService(app, Intent(app, SoundHoldService::class.java))
                starting = true
            } catch (e: RuntimeException) {
                // ForegroundServiceStartNotAllowedException (an IllegalStateException) or a SecurityException.
                Log.i(TAG, "Android didn't let CallShield hold its sound in the background", e)
                then()
                return
            }
        }
        val once =
            object : Runnable {
                private var ran = false

                override fun run() {
                    if (ran) return
                    ran = true
                    waiting.remove(this)
                    main.removeCallbacks(this)
                    then()
                }
            }
        waiting.add(once)
        main.postDelayed(once, START_WAIT_MS)
    }

    /** Lets go of [who]'s hold; the service stops once nobody holds it. */
    @Synchronized
    fun release(who: String) {
        if (!holders.remove(who) || holders.isNotEmpty()) return
        // A service still starting stops itself in onStartCommand, after startForeground:
        // one asked for with startForegroundService that stops before that crashes the app.
        running?.stopSelf()
        running = null
    }

    @Synchronized
    internal fun onStarted(
        service: SoundHoldService,
        foreground: Boolean,
    ) {
        starting = false
        if (holders.isEmpty()) {
            service.stopSelf()
            return
        }
        if (foreground) running = service
        waiting.toList().forEach { it.run() }
    }

    @Synchronized
    internal fun onStopped(service: SoundHoldService) {
        if (running === service) running = null
    }

    @Synchronized
    internal fun resetForTest() {
        holders.clear()
        waiting.clear()
        running = null
        starting = false
    }
}

/** The foreground service behind [SoundHold]. It plays nothing itself. */
class SoundHoldService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        val foreground =
            try {
                ServiceCompat.startForeground(
                    this,
                    NotificationHelper.SOUND_HOLD_NOTIFICATION_ID,
                    NotificationHelper.soundHoldNotification(this),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
                )
                true
            } catch (e: RuntimeException) {
                Log.w("SoundHold", "Couldn't put the sound hold in the foreground", e)
                false
            }
        SoundHold.onStarted(this, foreground)
        if (!foreground) stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        SoundHold.onStopped(this)
        super.onDestroy()
    }
}
