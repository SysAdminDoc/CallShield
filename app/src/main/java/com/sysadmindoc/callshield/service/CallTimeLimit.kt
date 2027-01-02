package com.sysadmindoc.callshield.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import android.os.UserManager
import android.provider.Settings
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.util.Log
import com.sysadmindoc.callshield.data.CallTimeLimitPolicy
import com.sysadmindoc.callshield.data.EmergencyNumbers
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.data.SpamHeuristics
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import com.sysadmindoc.callshield.service.senior.NightRules
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first

/**
 * Hangs up a call that runs past the call time limit, after a warning 30
 * seconds before that can add five minutes or hand over to the trusted person.
 * The warning is a notification, and with "Display over other apps" also a
 * large card over the call screen ([CallTimeLimitCard], #60).
 *
 * The protected PHONE_STATE broadcasts mark a call's start (off hook) and end
 * (idle); see [onPhoneState]. The limit counts from off hook, so an incoming
 * call's ringing and a call that's never answered don't count. A call the
 * person places is off hook from dialing, and Android tells an ordinary app
 * nothing when it's answered, so its limit counts from dialing unless the
 * in-call service sees the answer ([LiveCalls], [onOutgoingAnswered]), which
 * moves the start there. Everything about the call in
 * progress is committed to private SharedPreferences as it changes, so a
 * process killed mid-call picks up where it left off when an alarm or the next
 * broadcast starts it again. A second call during the first (call waiting)
 * stays part of the same call: the limit runs from the first off hook until
 * the phone is idle again.
 *
 * Why exact alarms: the warning and the hang-up have to land on time with the
 * screen off, often in Doze, and with no process left running. An exact
 * allow-while-idle alarm wakes the phone and starts the process for both, and
 * an app targeting Android 12 or later gets a quota of dozens of those an
 * hour in Doze, so a warning and an end 30 seconds apart both fire (the old
 * one per nine minutes applies only to apps targeting Android 11 or lower). A
 * WorkManager job can run minutes late in Doze, and a foreground service can't
 * be started from a background broadcast on Android 12 or later, and its
 * phoneCall type is for calling apps. USE_EXACT_ALARM (Android 13 and later) is
 * granted at install; SCHEDULE_EXACT_ALARM covers Android 12 and 12L, where the
 * user can revoke it, so there the alarms fall back to inexact allow-while-idle
 * ones, which can run a few minutes late.
 */
object CallTimeLimit {
    const val ACTION_WARN = "com.sysadmindoc.callshield.CALL_TIME_LIMIT_WARN"
    const val ACTION_END = "com.sysadmindoc.callshield.CALL_TIME_LIMIT_END"
    const val ACTION_EXTEND = "com.sysadmindoc.callshield.CALL_TIME_LIMIT_EXTEND"

    private const val TAG = "CallTimeLimit"
    private const val PREFS = "call_time_limit"
    private const val KEY_ACTIVE = "active"
    private const val KEY_BOOT = "boot_count"
    private const val KEY_STARTED_AT = "started_at"
    private const val KEY_NUMBER = "number"
    private const val KEY_RINGING_NUMBER = "ringing_number"
    private const val KEY_DEADLINE = "deadline"
    private const val KEY_WARNED = "warned"
    private const val KEY_CAN_EXTEND = "can_extend"
    private const val KEY_EXEMPT = "exempt"
    private const val KEY_ANSWERED = "answered"

    /** An alarm that fires this much early (it doesn't, but a clock can disagree) still counts. */
    private const val EARLY_TOLERANCE_MS = 1_000L

    /** How long to wait when a second call is ringing at the limit; endCall() would reject that one. */
    internal const val RINGING_RETRY_MS = 5_000L

    /** One call, from off hook until the phone is idle again. Times are elapsedRealtime. */
    internal data class Session(
        val startedAt: Long,
        val number: String,
        /** When the call ends, or 0 while no limit runs (off, not armed yet, or already ended). */
        val deadline: Long,
        val warned: Boolean,
        val canExtend: Boolean,
        /** Not covered: a known caller under "Numbers not in my contacts", or the limit was off. */
        val exempt: Boolean,
    )

    internal interface Alarms {
        fun set(
            context: Context,
            action: String,
            atElapsed: Long,
        )

        fun cancel(
            context: Context,
            action: String,
        )
    }

    internal interface CallControl {
        /** The phone's call state, or null when it can't be read. */
        fun callState(context: Context): Int?

        fun endCall(context: Context): Boolean
    }

    /** The warning as a card over the call screen (#60), beside the notification. */
    internal interface WarningCard {
        /** [deadline] is elapsedRealtime, like [clock]. */
        fun show(
            context: Context,
            deadline: Long,
            canExtend: Boolean,
            callInstead: CallTimeLimitPolicy.TrustedPerson?,
            reminder: String = "",
        )

        fun hide(context: Context)
    }

    private val lock = Any()

    internal var clock: () -> Long = SystemClock::elapsedRealtime
    internal var wallClock: () -> Long = System::currentTimeMillis
    internal var alarms: Alarms = ProductionAlarms
    internal var callControl: CallControl = ProductionCallControl
    internal var warningCard: WarningCard = CallTimeLimitCard
    internal var readSettings: suspend (Context) -> CallTimeLimitPolicy.Settings = { context ->
        SpamRepository.getInstance(context).callTimeLimitSettings.first()
    }

    /** Whether a number is a contact or on the allow list. The trusted person is checked apart from this. */
    internal var isKnownCaller: suspend (Context, String) -> Boolean = ::contactOrAllowListed

    /** Whether a call with this number is never cut off, whatever the limit covers. */
    internal var isHelp: suspend (Context, String) -> Boolean = ::helpOnTheLine

    /** The question the user set for a trusted number (#53), opened, or "" when there's none. */
    internal var readReminder: suspend (Context, String) -> String = ::trustedReminderFor

    /**
     * Notes a PHONE_STATE broadcast. Quick and synchronous, so the order of
     * broadcasts is kept. Returns true when a call just started and [arm] should
     * run. Each state arrives twice for an app that reads the call log, once
     * with the number and once without, so every step here is idempotent.
     */
    fun onPhoneState(
        context: Context,
        state: String?,
        number: String?,
    ): Boolean {
        val reported = number.orEmpty().trim()
        synchronized(lock) {
            val prefs = prefs(context)
            val session = readSession(context, prefs)
            when (state) {
                TelephonyManager.EXTRA_STATE_RINGING -> {
                    if (session == null && reported.isNotEmpty()) {
                        prefs.edit().putString(KEY_RINGING_NUMBER, reported).commit()
                    }
                }

                TelephonyManager.EXTRA_STATE_OFFHOOK -> {
                    if (session != null) {
                        if (session.number.isEmpty() && reported.isNotEmpty()) {
                            prefs.edit().putString(KEY_NUMBER, reported).commit()
                        }
                        return false
                    }
                    val caller = reported.ifEmpty { prefs.getString(KEY_RINGING_NUMBER, null).orEmpty() }
                    prefs
                        .edit()
                        .clear()
                        .putBoolean(KEY_ACTIVE, true)
                        .putInt(KEY_BOOT, bootCount(context))
                        .putLong(KEY_STARTED_AT, clock())
                        .putString(KEY_NUMBER, caller)
                        .commit()
                    return true
                }

                TelephonyManager.EXTRA_STATE_IDLE -> {
                    if (prefs.all.isNotEmpty()) clearLocked(context, prefs)
                }
            }
        }
        return false
    }

    /** Starts the limit for the call [onPhoneState] just saw start, when the limit is on. */
    suspend fun arm(context: Context) {
        if (synchronized(lock) { readSession(context, prefs(context)) } == null) return
        val settings = readSettings(context)
        if (!settings.enabled) return
        if (current(context)?.let { isHelp(context, it.number) } == true) {
            standDown(context)
            return
        }
        synchronized(lock) {
            val prefs = prefs(context)
            val session = readSession(context, prefs) ?: return
            if (session.deadline != 0L || session.exempt) return
            val deadline = session.startedAt + settings.limitMs
            prefs.edit().putLong(KEY_DEADLINE, deadline).commit()
            scheduleLocked(context, deadline)
        }
    }

    /**
     * The call the person placed was answered just now (#53, #59): the start
     * moves here from dialing, and a limit already running moves with it, so
     * the ringing doesn't count. Once per call; only the in-call service sees
     * the answer, through [LiveCalls].
     */
    fun onOutgoingAnswered(context: Context) {
        val warnedWhileRinging =
            synchronized(lock) {
                val prefs = prefs(context)
                val session = readSession(context, prefs) ?: return
                if (prefs.getBoolean(KEY_ANSWERED, false)) return
                val now = clock()
                val edit = prefs.edit().putBoolean(KEY_ANSWERED, true).putLong(KEY_STARTED_AT, now)
                if (session.deadline == 0L || session.exempt) {
                    // Not armed yet: arm() counts from the new start.
                    edit.commit()
                    return
                }
                val deadline = session.deadline + (now - session.startedAt).coerceAtLeast(0L)
                edit
                    .putLong(KEY_DEADLINE, deadline)
                    .putBoolean(KEY_WARNED, false)
                    .commit()
                scheduleLocked(context, deadline)
                session.warned
            }
        // A warning shown while it rang comes back 30 seconds before the new end.
        if (warnedWhileRinging) cancelWarning(context)
    }

    /**
     * An emergency contact is about to be called from the lock screen (#80).
     * With a limited call already up, Android sends no broadcast for the second
     * one and [arm] doesn't run again, so the limit stops here, for both calls.
     * It stops before the call is placed: [end] checks for that in the same lock
     * it hangs up in, so it can't end the new call. Returns what
     * [onEmergencyContactNotCalled] needs to bring the limit back, or null when
     * there's none to bring back.
     */
    fun onEmergencyContactCalling(context: Context): Long? {
        // Before the first unlock the call in progress can't be read, and no limit runs: every alarm went with the restart.
        if (context.getSystemService(UserManager::class.java)?.isUserUnlocked == false) return null
        val stopped = synchronized(lock) { readSession(context, prefs(context))?.takeUnless { it.exempt }?.also { standDownLocked(context) } }
        if (stopped != null) cancelWarning(context)
        return stopped?.deadline
    }

    /** Android didn't take that call, so the limit that ended at [deadline] runs again. */
    fun onEmergencyContactNotCalled(
        context: Context,
        deadline: Long,
    ) {
        synchronized(lock) {
            val prefs = prefs(context)
            if (readSession(context, prefs) == null) return
            prefs
                .edit()
                .putBoolean(KEY_EXEMPT, false)
                .putLong(KEY_DEADLINE, deadline)
                .putBoolean(KEY_WARNED, false)
                .commit()
            // 0 is a call whose limit isn't armed yet, and arm() still does that.
            if (deadline != 0L) scheduleLocked(context, deadline)
        }
    }

    /**
     * A call to [number] is going out. Android sends no broadcast for one placed
     * beside a limited call, so the in-call service reports it ([LiveCalls]), and
     * a call for help stops the limit for both.
     */
    fun onPlaced(
        context: Context,
        number: String,
    ) {
        if (current(context)?.exempt != false) return
        if (EmergencyNumbers.isEmergency(context, number)) {
            standDown(context)
            return
        }
        CallTimeLimitReceiver.runAsync(null) { if (isHelp(context, number)) standDown(context) }
    }

    /** Thirty seconds to go: shows the warning, or stands the limit down for a call it doesn't cover. */
    suspend fun warn(context: Context) {
        val session = current(context) ?: return
        if (session.deadline == 0L || session.exempt || session.warned) return
        if (callControl.callState(context) == TelephonyManager.CALL_STATE_IDLE) {
            clear(context)
            return
        }
        val settings = readSettings(context)
        val known = isKnown(context, session.number, settings)
        if (!covers(context, session.number, settings, known)) {
            standDown(context)
            return
        }
        val canExtend = CallTimeLimitPolicy.canExtend(settings, known)
        val deadline =
            synchronized(lock) {
                val prefs = prefs(context)
                val latest = readSession(context, prefs) ?: return
                if (latest.deadline == 0L || latest.exempt) return
                prefs
                    .edit()
                    .putBoolean(KEY_WARNED, true)
                    .putBoolean(KEY_CAN_EXTEND, canExtend)
                    .commit()
                latest.deadline
            }
        val callInstead =
            settings.trustedPerson?.takeIf {
                CallTimeLimitPolicy.offersCallInstead(it, session.number, PhoneIdentityCanonicalizer.cachedHomeRegions(context))
            }
        val now = wallClock()
        NotificationHelper.showCallTimeLimitWarning(
            context,
            deadline = now + (deadline - clock()).coerceAtLeast(0L),
            canExtend = canExtend,
            callInstead = callInstead,
            now = now,
        )
        // Only with "Display over other apps"; the card checks that itself.
        // The card is the only thing on screen during the call, so it also
        // carries the question the user wants asked of this caller (#53).
        val question = reminderFor(context, session.number)
        synchronized(lock) {
            // The call can end while the question is read, and nothing would take the card down after that.
            if (readSession(context, prefs(context))?.deadline != deadline) return
            warningCard.show(context, deadline, canExtend, callInstead, question)
        }
    }

    /** The limit: hangs up, unless the call already ended or isn't covered after all. */
    suspend fun end(context: Context) {
        val session = current(context) ?: return
        if (session.deadline == 0L || session.exempt) return
        val now = clock()
        if (now < session.deadline - EARLY_TOLERANCE_MS) {
            // An alarm from before an extension; the extension set the real one.
            synchronized(lock) { alarms.set(context, ACTION_END, session.deadline) }
            return
        }
        val state = callControl.callState(context)
        if (state == TelephonyManager.CALL_STATE_IDLE) {
            clear(context)
            return
        }
        if (!session.warned) {
            // The warning never ran (a late inexact alarm, or a limit set inside 30 seconds).
            val settings = readSettings(context)
            if (!covers(context, session.number, settings, isKnown(context, session.number, settings))) {
                standDown(context)
                return
            }
        }
        if (state == TelephonyManager.CALL_STATE_RINGING) {
            synchronized(lock) { alarms.set(context, ACTION_END, now + RINGING_RETRY_MS) }
            return
        }
        // Null: the limit was extended or stood down while this was checking.
        val ended = hangUp(context, due = session.deadline) ?: return
        NotificationHelper.showCallTimeLimitEnded(context, ended)
    }

    /** "Extend 5 min". False when this call can't be extended, or has no limit running. */
    fun extend(context: Context): Boolean {
        synchronized(lock) {
            val prefs = prefs(context)
            val session = readSession(context, prefs) ?: return false
            if (session.deadline == 0L || session.exempt || !session.warned || !session.canExtend) return false
            val deadline = maxOf(session.deadline, clock()) + CallTimeLimitPolicy.EXTEND_MS
            prefs
                .edit()
                .putLong(KEY_DEADLINE, deadline)
                .putBoolean(KEY_WARNED, false)
                .commit()
            scheduleLocked(context, deadline)
        }
        cancelWarning(context)
        return true
    }

    /**
     * "Call <name> instead": hangs up now so the dialer can call the trusted
     * person. True when the line is free for that call. Dialing with a call
     * still up puts it on hold (#64), so it's false when a second call rings
     * (endCall() would reject that one and leave this one up) or the hang-up
     * didn't go through.
     */
    fun endForCallInstead(context: Context): Boolean {
        if (current(context) == null) return callControl.callState(context) == TelephonyManager.CALL_STATE_IDLE
        if (callControl.callState(context) == TelephonyManager.CALL_STATE_RINGING) return false
        return hangUp(context) == true
    }

    /**
     * Rejects the call ringing from [number] when it's the only call (#59).
     * endCall() rejects whatever rings, so it's only asked while the last
     * ringing broadcast named this number and no call is up: with one up, the
     * ringing call could be a second one nothing here tells apart.
     */
    internal fun endRingingCallFrom(
        context: Context,
        number: String,
    ): Boolean {
        val ringing =
            synchronized(lock) {
                val prefs = prefs(context)
                if (readSession(context, prefs) != null) null else prefs.getString(KEY_RINGING_NUMBER, null)
            }
        if (!CallTimeLimitPolicy.sameNumber(ringing, number, PhoneIdentityCanonicalizer.cachedHomeRegions(context))) return false
        if (callControl.callState(context) != TelephonyManager.CALL_STATE_RINGING) return false
        return try {
            callControl.endCall(context)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't end the blocked number's call", e)
            false
        }
    }

    internal fun current(context: Context): Session? = synchronized(lock) { readSession(context, prefs(context)) }

    /**
     * Ends the call. With [due], only while the limit still ends at it: null,
     * and nothing hung up, when it doesn't. The call ends inside the lock, so
     * a call to an emergency contact starts after it or stops it.
     */
    private fun hangUp(
        context: Context,
        due: Long? = null,
    ): Boolean? {
        val ended =
            synchronized(lock) {
                val prefs = prefs(context)
                if (due != null && readSession(context, prefs)?.takeUnless { it.exempt }?.deadline != due) return null
                prefs
                    .edit()
                    .putLong(KEY_DEADLINE, 0L)
                    .putBoolean(KEY_WARNED, false)
                    .commit()
                alarms.cancel(context, ACTION_WARN)
                alarms.cancel(context, ACTION_END)
                try {
                    callControl.endCall(context)
                } catch (e: RuntimeException) {
                    Log.w(TAG, "Couldn't end the call", e)
                    false
                }
            }
        cancelWarning(context)
        return ended
    }

    /** A failed lookup costs only the reminder line, never the warning. */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun reminderFor(
        context: Context,
        number: String,
    ): String =
        try {
            if (number.isBlank()) "" else readReminder(context, number)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't read the trusted reminder", e)
            ""
        }

    private suspend fun trustedReminderFor(
        context: Context,
        number: String,
    ): String =
        SpamRepository
            .getInstance(context)
            .trustedEntryFor(number)
            ?.reminder
            .orEmpty()

    /** Whether the limit still ends the call with [number], who is [known] or not. */
    private suspend fun covers(
        context: Context,
        number: String,
        settings: CallTimeLimitPolicy.Settings,
        known: Boolean,
    ): Boolean = settings.enabled && CallTimeLimitPolicy.applies(settings.scope, known) && !isHelp(context, number)

    /**
     * A call from a button on the lock screen (#80), a call with an emergency
     * number, with one of those contacts or with a trusted number marked as an
     * emergency contact, and any call in the hours after an emergency call,
     * which can be the operator calling back.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun helpOnTheLine(
        context: Context,
        number: String,
    ): Boolean {
        if (LockScreenCall.placed(context, number) || EmergencyNumbers.isEmergency(context, number)) return true
        val homes = PhoneIdentityCanonicalizer.cachedHomeRegions(context)
        if (LockScreenCall.read(context).people.any { CallTimeLimitPolicy.sameNumber(it.number, number, homes) }) return true
        return try {
            NightRules.afterEmergencyCall(context) || SpamRepository.getInstance(context).trustedEntryFor(number)?.isEmergency == true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't tell whether a call is with an emergency contact", e)
            false
        }
    }

    private suspend fun isKnown(
        context: Context,
        number: String,
        settings: CallTimeLimitPolicy.Settings,
    ): Boolean {
        // A hidden number can't be looked up, so it's never known.
        if (number.isEmpty()) return false
        if (CallTimeLimitPolicy.sameNumber(number, settings.trustedPerson?.number, PhoneIdentityCanonicalizer.cachedHomeRegions(context))) return true
        return isKnownCaller(context, number)
    }

    private fun standDown(context: Context) {
        synchronized(lock) {
            if (readSession(context, prefs(context)) == null) return
            standDownLocked(context)
        }
        cancelWarning(context)
    }

    private fun standDownLocked(context: Context) {
        prefs(context)
            .edit()
            .putBoolean(KEY_EXEMPT, true)
            .putLong(KEY_DEADLINE, 0L)
            .commit()
        alarms.cancel(context, ACTION_WARN)
        alarms.cancel(context, ACTION_END)
    }

    /** Takes the warning down wherever it shows: the notification and the card. */
    private fun cancelWarning(context: Context) {
        NotificationHelper.cancelCallTimeLimitWarning(context)
        try {
            warningCard.hide(context)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't take the warning card down", e)
        }
    }

    private fun clear(context: Context) {
        synchronized(lock) { clearLocked(context, prefs(context)) }
    }

    private fun clearLocked(
        context: Context,
        prefs: SharedPreferences,
    ) {
        val armed = prefs.getLong(KEY_DEADLINE, 0L) != 0L
        val warned = prefs.getBoolean(KEY_WARNED, false)
        prefs.edit().clear().commit()
        if (armed) {
            alarms.cancel(context, ACTION_WARN)
            alarms.cancel(context, ACTION_END)
        }
        if (warned) cancelWarning(context)
    }

    private fun scheduleLocked(
        context: Context,
        deadline: Long,
    ) {
        alarms.set(context, ACTION_WARN, deadline - CallTimeLimitPolicy.WARNING_LEAD_MS)
        alarms.set(context, ACTION_END, deadline)
    }

    /** The call in progress, or null when there's none or the record is from before a reboot. */
    private fun readSession(
        context: Context,
        prefs: SharedPreferences,
    ): Session? {
        if (!prefs.getBoolean(KEY_ACTIVE, false)) return null
        val startedAt = prefs.getLong(KEY_STARTED_AT, 0L)
        if (prefs.getInt(KEY_BOOT, -1) != bootCount(context) || startedAt > clock()) return null
        return Session(
            startedAt = startedAt,
            number = prefs.getString(KEY_NUMBER, null).orEmpty(),
            deadline = prefs.getLong(KEY_DEADLINE, 0L),
            warned = prefs.getBoolean(KEY_WARNED, false),
            canExtend = prefs.getBoolean(KEY_CAN_EXTEND, false),
            exempt = prefs.getBoolean(KEY_EXEMPT, false),
        )
    }

    private fun prefs(context: Context): SharedPreferences = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun bootCount(context: Context): Int = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0)

    /** A saved contact or an allow-list entry. Without Contacts access, only the allow list counts. */
    internal suspend fun contactOrAllowListed(
        context: Context,
        number: String,
    ): Boolean {
        val repo = SpamRepository.getInstance(context)
        val normalized = PhoneIdentityCanonicalizer.cachedFromContext(context).canonicalizePhone(number)
        if (CodeDuringCallWarning.allowListed({ repo }, normalized)) return true
        return CallShieldPermissions.isPermissionGranted(context, Manifest.permission.READ_CONTACTS) &&
            SpamHeuristics.isInContacts(context, number)
    }

    internal fun resetForTests() {
        clock = SystemClock::elapsedRealtime
        wallClock = System::currentTimeMillis
        alarms = ProductionAlarms
        callControl = ProductionCallControl
        readSettings = { context -> SpamRepository.getInstance(context).callTimeLimitSettings.first() }
        isKnownCaller = ::contactOrAllowListed
        readReminder = ::trustedReminderFor
        isHelp = ::helpOnTheLine
        warningCard = CallTimeLimitCard
        CallTimeLimitCard.resetForTests()
    }

    private object ProductionAlarms : Alarms {
        override fun set(
            context: Context,
            action: String,
            atElapsed: Long,
        ) {
            val manager = context.getSystemService(AlarmManager::class.java) ?: return
            val operation = operation(context, action)
            try {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()) {
                    manager.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, atElapsed, operation)
                } else {
                    manager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, atElapsed, operation)
                }
            } catch (e: SecurityException) {
                // Exact alarm access revoked between the check and the call.
                Log.w(TAG, "Exact alarm refused; scheduling an inexact one", e)
                manager.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, atElapsed, operation)
            }
        }

        override fun cancel(
            context: Context,
            action: String,
        ) {
            context.getSystemService(AlarmManager::class.java)?.cancel(operation(context, action))
        }

        private fun operation(
            context: Context,
            action: String,
        ): PendingIntent =
            PendingIntent.getBroadcast(
                context,
                0,
                Intent(context, CallTimeLimitReceiver::class.java).setAction(action),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
    }

    private object ProductionCallControl : CallControl {
        @Suppress("DEPRECATION")
        override fun callState(context: Context): Int? =
            try {
                context.getSystemService(TelephonyManager::class.java)?.callState
            } catch (_: SecurityException) {
                null
            }

        // The permission is checked first; lint doesn't follow the helper.
        @SuppressLint("MissingPermission")
        @Suppress("DEPRECATION")
        override fun endCall(context: Context): Boolean {
            if (!CallShieldPermissions.isPermissionGranted(context, Manifest.permission.ANSWER_PHONE_CALLS)) return false
            return context.getSystemService(TelecomManager::class.java)?.endCall() == true
        }
    }
}
