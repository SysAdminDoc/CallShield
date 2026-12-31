package com.sysadmindoc.callshield.service

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Keeps the emergency contacts' buttons on the lock screen (#80). From Android
 * 16 the lock screen folds every notification that was seen once into a row of
 * small icons, so after the first unlock the buttons would be gone. One in its
 * own color from a foreground service keeps a place of its own there. The
 * service does nothing else, and runs only while the buttons are on.
 *
 * Android lets a background app start it after a restart or an update, or with
 * a CallShield screen open. When it refuses, the plain notification
 * [LockScreenCall] has already posted stays.
 */
class LockScreenCallService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        val settings = LockScreenCall.read(this)
        // Even when it's no longer wanted: a service asked for with startForegroundService
        // that stops before it calls startForeground crashes the app.
        val foreground =
            try {
                ServiceCompat.startForeground(
                    this,
                    NotificationHelper.LOCK_SCREEN_CALL_NOTIFICATION_ID,
                    LockScreenCall.notification(this, settings.people),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
                )
                true
            } catch (e: RuntimeException) {
                Log.w(TAG, "Couldn't keep the emergency contacts in the foreground", e)
                false
            }
        val stay = foreground && settings.active
        started(this, stay)
        if (stay) return START_STICKY
        if (foreground) ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        destroyed(this)
        super.onDestroy()
    }

    companion object {
        private const val TAG = "LockScreenCallService"

        private var running: LockScreenCallService? = null
        private var starting = false

        /** Starts it where the lock screen needs it. Nothing changes when it runs already. */
        @Synchronized
        internal fun start(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.BAKLAVA || running != null || starting) return
            val app = context.applicationContext
            try {
                ContextCompat.startForegroundService(app, Intent(app, LockScreenCallService::class.java))
                starting = true
            } catch (e: RuntimeException) {
                // ForegroundServiceStartNotAllowedException (an IllegalStateException) or a SecurityException.
                Log.i(TAG, "Android didn't let CallShield keep the emergency contacts in the foreground", e)
            }
        }

        /** One still starting stops itself once it has read that it's off. */
        @Synchronized
        internal fun stop() {
            val service = running ?: return
            running = null
            ServiceCompat.stopForeground(service, ServiceCompat.STOP_FOREGROUND_REMOVE)
            service.stopSelf()
        }

        @Synchronized
        private fun started(
            service: LockScreenCallService,
            stays: Boolean,
        ) {
            starting = false
            running = service.takeIf { stays }
        }

        @Synchronized
        private fun destroyed(service: LockScreenCallService) {
            if (running === service) running = null
        }

        @Synchronized
        internal fun resetForTest() {
            running = null
            starting = false
        }
    }
}
