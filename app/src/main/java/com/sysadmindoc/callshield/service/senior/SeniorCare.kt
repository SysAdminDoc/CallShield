package com.sysadmindoc.callshield.service.senior

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.sysadmindoc.callshield.CallShieldApp
import com.sysadmindoc.callshield.data.NightHours
import com.sysadmindoc.callshield.data.SeniorCareSettings
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.TrustedMedia
import com.sysadmindoc.callshield.service.ShortWakeLock
import com.sysadmindoc.callshield.service.SoundHold
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

/**
 * Where calls and settings reach senior care. A ringing phone call comes
 * from the PHONE_STATE broadcast, a ringing WhatsApp, Telegram or Signal call
 * from the notification listener; either one gets a [SeniorRingSession], one
 * at a time. Ring and notification callbacks arrive on the main thread, and
 * everything that touches the session stays there.
 */
internal object SeniorCare {
    private const val TAG = "SeniorCare"
    private const val CELLULAR = "cellular"

    /** How often an answer or hang-up Telecom doesn't back yet is looked at again. */
    private const val RECHECK_MS = 1_000L

    /** How long a night ring waits to hear who's calling before it goes on as it would by day. */
    private const val NIGHT_WAIT_MS = 5_000L

    /** How long screening's sound hold waits for the ring to take it over. A loaded phone can send the ring broadcast late. */
    private const val SCREENING_HOLD_MS = 60_000L

    /** How the phone's audio is set while a call rings or is on. */
    private val CALL_MODES = setOf(AudioManager.MODE_RINGTONE, AudioManager.MODE_IN_CALL, AudioManager.MODE_IN_COMMUNICATION)

    /** When to look in the call log after a call ends: Telecom writes the row a moment later. */
    private val SCAN_DELAYS_MS = listOf(1_500L, 4_000L)

    /** The longest the phone is kept awake for those looks. */
    private const val SCAN_AWAKE_MS = 15_000L

    @Volatile
    private var cached: SeniorCareSettings? = null
    private val main = Handler(Looper.getMainLooper())
    private var session: SeniorRingSession? = null
    private var sessionKey: String? = null
    private var announced = false
    private var nightAsked = false
    private var cellularState: String? = null

    /** A second call rang while one was on, so off-hook broadcasts no longer say who the person is talking to. */
    private var rangDuringCall = false
    private var phoneStates = 0
    private var callVolume: CallVolumeFloor? = null
    private var userPresentReceiver: BroadcastReceiver? = null

    /** Whether senior care is following a ring now. Main thread. */
    val ringing: Boolean get() = session != null

    suspend fun settings(
        context: Context,
        fresh: Boolean = false,
    ): SeniorCareSettings {
        if (!fresh) cached?.let { return it }
        val read = SeniorCareSettings.from(SpamRepository.getInstance(context).readPrefsSnapshot())
        cached = read
        return read
    }

    /** Every change to the settings, from CallShieldApp. Runs off the main thread. */
    fun onSettings(
        context: Context,
        settings: SeniorCareSettings,
    ) {
        val app = context.applicationContext
        cached = settings
        guarded("ringer check") { if (settings.keepRingerAudible) SeniorCareWorker.schedule(app) else SeniorCareWorker.cancel(app) }
        checkRinger(app, settings)
        guarded("reminders") { if (!settings.remindMissedCalls) MissedCallReminders.clear(app) }
        if (settings.remindMissedCalls && MissedCallReminders.hasOpen(app)) {
            CallShieldApp.appScope.launch { guardedSuspend("missed call card") { MissedCallReminders.restoreCard(app, settings) } }
        }
        main.post { guarded("unlock watch") { watchUnlocks(app, settings.remindMissedCalls) } }
    }

    /**
     * The ringer floor's own check, on a settings change and every 15 minutes. At
     * night (#53) it stops at the cap and leaves a muted ringer muted, as that
     * night's rings do. A level left by a ring or reminder whose process died goes
     * back first, or the floor would take it for the person's own.
     */
    fun checkRinger(
        context: Context,
        settings: SeniorCareSettings,
    ) {
        val app = context.applicationContext
        onMain {
            if (session == null && !ReminderAlert.holdingDown) {
                guarded("restore") { SeniorRingSession.restore(SystemRingAudio(app), PrefsVolumeMemory(app)) }
            }
            if (settings.keepRingerAudible) {
                val cap = settings.nightCapAt(NightHours.now())
                RingerFloor.apply(app, settings.ringerFloorPercent, cap, unmute = cap == null)
            } else if (session == null && !ReminderAlert.holdingDown) {
                // A ring in progress or a soft reminder has the volume now; its end puts the floor's level back too.
                releaseFloor(app)
            }
        }
    }

    /**
     * A PHONE_STATE broadcast. [goAsync] is the receiver's, for work that outlives
     * onReceive; it gives null when the receiver isn't in a real broadcast.
     */
    fun onPhoneState(
        context: Context,
        state: String?,
        number: String?,
        hasNumber: Boolean,
        goAsync: () -> BroadcastReceiver.PendingResult?,
    ) {
        val app = context.applicationContext
        val seen = ++phoneStates
        // A reminder's voice (#65) and card (#78) give way to a call, ringing or answered.
        if (state == TelephonyManager.EXTRA_STATE_RINGING || state == TelephonyManager.EXTRA_STATE_OFFHOOK) {
            ReminderAlert.stop()
            MissedCallCard.pause()
        }
        val ending = state == TelephonyManager.EXTRA_STATE_OFFHOOK || state == TelephonyManager.EXTRA_STATE_IDLE
        if (ending && sessionKey == CELLULAR && telecomRinging(app)) {
            // #67: an answer or hang-up while Telecom still has the call ringing is
            // another SIM's broadcast or an early one (Android 10 and older send each
            // SIM's state as PHONE_STATE too). Ending on it put the louder ring back
            // down mid-ring. It counts once Telecom agrees, or a newer state comes.
            recheckLater(app, state, number, hasNumber, seen)
            return
        }
        if (state == TelephonyManager.EXTRA_STATE_RINGING && cellularState == TelephonyManager.EXTRA_STATE_OFFHOOK) rangDuringCall = true
        // Android sends each state twice, the second time with the number. That copy has nothing more to hold on for.
        val repeated = cellularState == state
        cellularState = state
        if (ending) endRing(app, CELLULAR)
        if (state == TelephonyManager.EXTRA_STATE_IDLE) {
            // What screening noted belongs to the calls that just ended, never to the next one.
            SeniorCareCallNotes.clear()
            rangDuringCall = false
            MissedCallCard.resume(app)
        }
        if (state == TelephonyManager.EXTRA_STATE_OFFHOOK) {
            // Off hook names the person on the line, for a call placed or answered. After a second
            // call rang in, it names that one, answered or not, so then the call log decides.
            if (!number.isNullOrBlank() && !rangDuringCall) talkedTo(app, number, goAsync)
            // It stops by itself once Telecom has no call, not on a broadcast that may be another SIM's.
            holdCallVolume(app)
            return
        }
        if (state != TelephonyManager.EXTRA_STATE_RINGING && state != TelephonyManager.EXTRA_STATE_IDLE) return
        val known = cached
        if (known != null && !known.enabled) return
        if (state == TelephonyManager.EXTRA_STATE_RINGING && known != null) {
            startPhoneCall(app, known, number, hasNumber)
            return
        }
        if (state == TelephonyManager.EXTRA_STATE_IDLE && known != null && !known.remindMissedCalls) return
        followUp(app, state, number, hasNumber, if (repeated) null else goAsync())
    }

    /**
     * What a ring or a hang-up needs the settings or the call log for. Android
     * hands an app one broadcast at a time, so the next ring waits for [held]: a
     * hang-up keeps it for one look at the call log, never for all of them.
     */
    private fun followUp(
        app: Context,
        state: String,
        number: String?,
        hasNumber: Boolean,
        held: BroadcastReceiver.PendingResult?,
    ) {
        val pending = AtomicReference(held)
        val letGo = { pending.getAndSet(null)?.finish() }
        CallShieldApp.appScope.launch {
            try {
                val settings = settings(app)
                if (state == TelephonyManager.EXTRA_STATE_RINGING) {
                    withContext(Dispatchers.Main) {
                        // A call answered or gone while the settings loaded gets nothing.
                        if (cellularState == TelephonyManager.EXTRA_STATE_RINGING) startPhoneCall(app, settings, number, hasNumber)
                    }
                } else if (settings.remindMissedCalls) {
                    scanAfterCall(app, settings) { letGo() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Senior care couldn't handle the call", e)
            } finally {
                letGo()
            }
        }
    }

    /** The person is on the phone with [number], so a missed call from them needs no reminder (#78). */
    private fun talkedTo(
        app: Context,
        number: String,
        goAsync: () -> BroadcastReceiver.PendingResult?,
    ) {
        if (!MissedCallReminders.hasOpen(app)) return
        val pending = goAsync()
        CallShieldApp.appScope.launch {
            try {
                guardedSuspend("missed call reminder") { MissedCallReminders.talkedTo(app, number) }
            } finally {
                pending?.finish()
            }
        }
    }

    /** Whether the phone is on a call or one is ringing, a messenger's included. */
    @Suppress("DEPRECATION")
    fun callOn(context: Context): Boolean {
        if (ringing || context.getSystemService(AudioManager::class.java)?.mode in CALL_MODES) return true
        return try {
            (context.getSystemService(TelephonyManager::class.java)?.callState ?: TelephonyManager.CALL_STATE_IDLE) != TelephonyManager.CALL_STATE_IDLE
        } catch (_: SecurityException) {
            false
        }
    }

    fun onCallNotification(
        context: Context,
        sbn: StatusBarNotification,
    ) {
        if (!SeniorVoipCalls.covers(sbn.packageName)) return
        val app = context.applicationContext
        // The app's settings collector fills this in as the process starts (after the
        // first unlock); a ring before then goes by as it would without senior care.
        val settings = cached ?: return
        val rings = SeniorVoipCalls.isRinging(sbn)
        if (rings) {
            ReminderAlert.stop()
            MissedCallCard.pause()
        }
        if (!settings.actsOnRing) return
        if (!rings) {
            endRing(app, sbn.key)
            return
        }
        if (sessionKey != null) return
        val started = startRing(app, settings, sbn.key)
        val name = SeniorVoipCalls.callerName(sbn)
        askNight(app, settings, started) { NightRules.softensAppCall(app, settings, name.orEmpty()) }
        started.announce(SeniorCallers.announcement(app, if (name != null) SeniorCaller.Named(name) else SeniorCaller.Unknown))
    }

    fun onCallNotificationRemoved(
        context: Context,
        key: String,
    ) {
        endRing(context.applicationContext, key)
        // A notification key is user|package|id|tag|uid.
        if (key.split('|').any(SeniorVoipCalls::covers)) MissedCallCard.resume(context)
    }

    /** The listener lost its connection, so a VoIP call's end can't reach us. */
    fun onListenerDisconnected(context: Context) {
        MissedCallCard.resume(context)
        val key = sessionKey ?: return
        if (key != CELLULAR) endRing(context.applicationContext, key)
    }

    private fun recheckLater(
        app: Context,
        state: String?,
        number: String?,
        hasNumber: Boolean,
        seen: Int,
    ) {
        main.postDelayed({
            guarded("ring end recheck") {
                when {
                    // A newer broadcast has spoken for the call since.
                    phoneStates != seen -> Unit

                    sessionKey == CELLULAR && telecomRinging(app) -> recheckLater(app, state, number, hasNumber, seen)

                    else -> onPhoneState(app, state, number, hasNumber) { null }
                }
            }
        }, RECHECK_MS)
    }

    /** A call is on: the call volume floor runs until it ends, if it's switched on. */
    private fun holdCallVolume(app: Context) {
        val known = cached
        if (known != null) {
            startCallVolume(app, known)
            return
        }
        CallShieldApp.appScope.launch {
            guardedSuspend("call volume") {
                val settings = settings(app)
                withContext(Dispatchers.Main) {
                    // A call that ended while the settings loaded gets nothing.
                    if (cellularState == TelephonyManager.EXTRA_STATE_OFFHOOK) startCallVolume(app, settings)
                }
            }
        }
    }

    private fun startCallVolume(
        app: Context,
        settings: SeniorCareSettings,
    ) {
        if (!settings.keepCallVolume || callVolume?.isStopped == false) return
        guarded("call volume") {
            val floor = CallVolumeFloor(MainScheduler(), SystemCallAudio(app), settings.callVolumePercent) { SoundHold.release(SoundHold.CALL_VOLUME) }
            callVolume = floor
            SoundHold.hold(app, SoundHold.CALL_VOLUME)
            floor.start()
        }
    }

    @Suppress("DEPRECATION")
    private fun telecomRinging(app: Context): Boolean =
        try {
            app.getSystemService(TelephonyManager::class.java)?.callState == TelephonyManager.CALL_STATE_RINGING
        } catch (_: SecurityException) {
            false
        }

    private fun startPhoneCall(
        app: Context,
        settings: SeniorCareSettings,
        number: String?,
        hasNumber: Boolean,
    ) {
        if (!settings.actsOnRing) return
        val note = SeniorCareCallNotes.find(number)
        if (note?.silenced == true) {
            // CallShield silenced this call; senior care stays out of it.
            endRing(app, CELLULAR)
            return
        }
        val current =
            when (sessionKey) {
                null -> {
                    startRing(app, settings, CELLULAR)
                }

                CELLULAR -> {
                    session ?: return
                }

                else -> {
                    return
                }
            }
        if (hasNumber) askNight(app, settings, current) { NightRules.softensCall(app, settings, number.orEmpty()) }
        if (announced) return
        val flagged = note?.flagged == true
        when {
            // The trusted entry is read whenever the number is known: its own
            // ring sound (#60) plays with the spoken name switched off too.
            hasNumber -> {
                announced = true
                CallShieldApp.appScope.launch {
                    guardedSuspend("caller name") {
                        val trusted = SeniorCallers.trustedEntry(app, number.orEmpty())
                        val clip = TrustedMedia.file(app, trusted?.ringFile)
                        val text =
                            if (settings.announceCaller) {
                                SeniorCallers.announcement(app, SeniorCallers.forCall(app, number.orEmpty(), flagged, trusted))
                            } else {
                                null
                            }
                        withContext(Dispatchers.Main) {
                            if (session === current) {
                                if (clip != null) current.useClip(RingClip(app, SoundSource.Stored(clip), settings.soundTuning))
                                current.announce(text)
                            }
                        }
                    }
                }
            }

            // Without call log access the number never comes; a flagged call can still be named.
            flagged && settings.announceCaller -> {
                announced = true
                current.announce(SeniorCallers.announcement(app, SeniorCaller.PossibleSpam))
            }
        }
    }

    /**
     * A ring begins. By day the ringer floor acts at once; at night (#53) it
     * waits for [settleNight], since it goes no higher than the cap for a call
     * that has to stay soft. No night ring takes the phone off vibrate or
     * silent: that wouldn't start this call's ringtone, only the next one's.
     */
    private fun startRing(
        app: Context,
        settings: SeniorCareSettings,
        key: String,
    ): SeniorRingSession {
        // A level left by a ring whose process died, or held down by a reminder's
        // chime, goes back first: what this ring finds has to be the person's own.
        guarded("restore") { SeniorRingSession.restore(SystemRingAudio(app), PrefsVolumeMemory(app)) }
        val night = settings.nightCapAt(NightHours.now()) != null
        val ask = night && NightRules.canAsk(app)
        if (!ask && settings.keepRingerAudible) RingerFloor.apply(app, settings.ringerFloorPercent, unmute = !night)
        nightAsked = false
        val started = startSession(app, settings, key, ask)
        // Android 17 drops the floor and the sounds of an app with no foreground service.
        SoundHold.hold(app, SoundHold.RING) {
            if (session === started && !ask && settings.keepRingerAudible) RingerFloor.apply(app, settings.ringerFloorPercent, unmute = !night)
        }
        SoundHold.release(SoundHold.SCREENING)
        if (ask) main.postDelayed({ guarded("night wait") { settleNight(app, settings, started, false) } }, NIGHT_WAIT_MS)
        return started
    }

    /** Finds out once per ring whether it has to stay soft, off the main thread. */
    private fun askNight(
        app: Context,
        settings: SeniorCareSettings,
        current: SeniorRingSession,
        softens: suspend () -> Boolean,
    ) {
        if (nightAsked || !current.askingNight) return
        nightAsked = true
        CallShieldApp.appScope.launch {
            guardedSuspend("night volume") {
                val soft = softens()
                withContext(Dispatchers.Main) { settleNight(app, settings, current, soft) }
            }
        }
    }

    private fun settleNight(
        app: Context,
        settings: SeniorCareSettings,
        current: SeniorRingSession,
        soft: Boolean,
    ) {
        if (session !== current || !current.askingNight) return
        if (settings.keepRingerAudible && !current.isSilenced) {
            RingerFloor.apply(app, settings.ringerFloorPercent, settings.nightCapPercent.takeIf { soft }, unmute = false)
        }
        current.settleNight(soft)
    }

    private fun startSession(
        app: Context,
        settings: SeniorCareSettings,
        key: String,
        askNight: Boolean,
    ): SeniorRingSession {
        val started =
            SeniorRingSession(
                settings = settings,
                scheduler = MainScheduler(),
                clock = SystemClock::elapsedRealtime,
                audio = SystemRingAudio(app),
                memory = PrefsVolumeMemory(app),
                speaker = if (settings.announceCaller) TtsSpeaker(app, settings.soundTuning, engine = settings.speechEngine) else null,
                torch = if (settings.flash) TorchBlinker.forCall(app) else null,
                haptics = if (settings.vibrateStrongly) StrongVibration(app, settings.vibrationPattern) else null,
                screen = if (settings.screenPulse) ScreenPulse(app) else null,
                attention = AttentionPlayer.forRing(app, settings),
                askNight = askNight,
            )
        session = started
        sessionKey = key
        announced = false
        started.start()
        return started
    }

    /**
     * From call screening, for a call it lets ring. Android lets CallShield start
     * a foreground service while Telecom binds the screening service, which it
     * may refuse once the ring broadcast comes. The ring takes the hold over; if
     * no ring comes, it goes after [SCREENING_HOLD_MS]. Any thread.
     */
    fun holdSoundForRing(context: Context) {
        val known = cached ?: return
        if (!known.actsOnRing && !known.keepCallVolume) return
        SoundHold.hold(context, SoundHold.SCREENING)
        // A second call within the minute keeps the hold for its own full minute.
        main.removeCallbacks(releaseScreening)
        main.postDelayed(releaseScreening, SCREENING_HOLD_MS)
    }

    private val releaseScreening = Runnable { SoundHold.release(SoundHold.SCREENING) }

    /** Puts back what the ringer floor raised, unless the floor is on again by now. */
    fun releaseFloor(app: Context) {
        if (cached?.keepRingerAudible == false) RingerFloor.release(app)
    }

    private fun endRing(
        app: Context,
        key: String,
    ) {
        when (sessionKey) {
            key -> {
                session?.end()
                session = null
                sessionKey = null
                announced = false
                releaseFloor(app)
                SoundHold.release(SoundHold.RING)
            }

            // A ring volume moved by a process that died mid-ring, or a floor that couldn't be let go while the phone was muted.
            null -> {
                guarded("restore") { SeniorRingSession.restore(SystemRingAudio(app), PrefsVolumeMemory(app)) }
                releaseFloor(app)
            }
        }
    }

    /** Looks for the call that just ended in the call log; [looked] runs after each look that found nothing new. */
    private suspend fun scanAfterCall(
        app: Context,
        settings: SeniorCareSettings,
        looked: () -> Unit,
    ) {
        val awake = ShortWakeLock.hold(app, "call-log", SCAN_AWAKE_MS)
        try {
            for (wait in SCAN_DELAYS_MS) {
                delay(wait)
                if (MissedCallReminders.scanCallLog(app, settings)) return
                looked()
            }
        } finally {
            awake.release()
        }
    }

    private fun watchUnlocks(
        app: Context,
        wanted: Boolean,
    ) {
        val current = userPresentReceiver
        if (wanted && current == null) {
            val receiver =
                object : BroadcastReceiver() {
                    override fun onReceive(
                        context: Context,
                        intent: Intent,
                    ) {
                        if (intent.action == Intent.ACTION_USER_PRESENT) MissedCallReminders.userPresent(context.applicationContext)
                    }
                }
            // USER_PRESENT can't reach a manifest receiver (implicit broadcast), so it's
            // registered while the app runs. Reminders keep it running: each alarm starts it.
            // System UI sends it, not the system itself, so a receiver that isn't exported
            // never gets it. It's a protected broadcast: no app can send a false one.
            ContextCompat.registerReceiver(app, receiver, IntentFilter(Intent.ACTION_USER_PRESENT), ContextCompat.RECEIVER_EXPORTED)
            userPresentReceiver = receiver
        } else if (!wanted && current != null) {
            app.unregisterReceiver(current)
            userPresentReceiver = null
        }
    }

    /** Now when this is the main thread, which owns [session]; else as soon as it's free. */
    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    private inline fun guarded(
        what: String,
        block: () -> Unit,
    ) {
        try {
            block()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Senior care: $what failed", e)
        }
    }

    private suspend inline fun guardedSuspend(
        what: String,
        block: () -> Unit,
    ) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Senior care: $what failed", e)
        }
    }
}
