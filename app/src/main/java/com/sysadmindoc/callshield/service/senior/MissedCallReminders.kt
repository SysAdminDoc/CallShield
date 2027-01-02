package com.sysadmindoc.callshield.service.senior

import android.Manifest
import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.CallLog
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CallRingTimes
import com.sysadmindoc.callshield.data.NightHours
import com.sysadmindoc.callshield.data.PhoneFormatter
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.data.PrivateText
import com.sysadmindoc.callshield.data.SeniorCareSettings
import com.sysadmindoc.callshield.data.SoundTuning
import com.sysadmindoc.callshield.data.TrustedMedia
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import com.sysadmindoc.callshield.service.CallTimingLog
import com.sysadmindoc.callshield.service.NotificationHelper
import com.sysadmindoc.callshield.service.ShortWakeLock
import com.sysadmindoc.callshield.service.SoundHold
import com.sysadmindoc.callshield.ui.CallBackActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.random.Random

/**
 * Missed-call reminders: a "Missed call from Daughter" notification that
 * comes back every 1, 2 or 5 minutes with a chime and, if picked, a spoken
 * reminder, for calls from a contact or a number on the allow list. They stop
 * when the notification is tapped or swiped away, when the phone is unlocked,
 * or an hour after the call. Calling the person back, or picking up when they
 * ring again, ends them too and takes the notification down (#78).
 * [MissedCallCard] shows the same calls as a large card, if that's picked.
 *
 * Scheduling: the reminder has to go off every minute or two with the screen
 * off for up to an hour. WorkManager can't (periodic work runs every 15
 * minutes at most, and one-time work waits out Doze), a Handler stops when the
 * CPU sleeps, and a foreground service would hold the phone awake for an hour
 * and can't be started from the background on Android 12 and later anyway. So
 * it's an alarm that's allowed to fire in Doze. With "Alarms & reminders"
 * (SCHEDULE_EXACT_ALARM) granted it's an exact one; AlarmManagerService lets an
 * app fire 72 of those an hour in Doze, enough for a reminder every minute
 * for the whole hour, and still enough with the gaps varied: those average
 * longer than the interval. Without the grant (Android 14 denies it by default to
 * apps targeting 13 and later) it's an inexact while-idle alarm, which Doze
 * holds to about one every 9 minutes, so Settings offers the grant.
 * USE_EXACT_ALARM isn't asked for: Android reserves it for alarm clock and
 * calendar apps.
 */
internal object MissedCallReminders {
    private const val TAG = "MissedCallReminders"
    private const val PREFS = "senior_missed_calls"
    private const val KEY_CALLS = "calls"
    private const val KEY_SCANNED_UNTIL = "scanned_until"
    private const val KEY_WAS_LOCKED = "was_locked"
    private const val ALARM_REQUEST = 5301
    const val ACTION_REMIND = "com.sysadmindoc.callshield.senior.REMIND"
    const val ACTION_DISMISSED = "com.sysadmindoc.callshield.senior.REMINDER_DISMISSED"
    const val EXTRA_NUMBER = "number"
    private val scanLock = Mutex()

    /** Guards every change to the stored calls: alarms and scans run off the main thread, taps and broadcasts on it. */
    private val bookLock = Any()

    /**
     * Looks in the call log for missed calls since the last look. Returns
     * whether the log has a newer call that ended just now, which tells the
     * caller the one that ended has been written.
     */
    suspend fun scanCallLog(
        context: Context,
        settings: SeniorCareSettings,
    ): Boolean =
        scanLock.withLock {
            val prefs = prefs(context)
            val now = System.currentTimeMillis()
            val lastBusy = CallRingTimes.lastBusy(withContext(Dispatchers.IO) { CallTimingLog.read(context) })
            val since = prefs.getLong(KEY_SCANNED_UNTIL, 0L).coerceAtLeast(MissedCallFinder.lookBackTo(lastBusy, now))
            val rows = queryCallLog(context, since) ?: return@withLock true
            rows.maxOfOrNull { it.date }?.let { newest -> prefs.edit().putLong(KEY_SCANNED_UNTIL, newest).apply() }
            MissedCallFinder.newMissed(rows, since).forEach { row ->
                val name = SeniorCallers.forReminder(context, row.number, row.cachedName) ?: return@forEach
                add(context, MissedCall(row.number, name, row.date), settings)
            }
            settle(context, rows)
            rows.any { it.endedAt > now - MissedCallFinder.LOOKBACK_MS }
        }

    /** Whether any missed call still has its notice up, heard or not. */
    fun hasOpen(context: Context): Boolean = load(context).isNotEmpty()

    /** The missed calls whose notice is up, oldest first, with their names still sealed (see [withNames]). */
    fun open(context: Context): List<MissedCall> = load(context)

    /**
     * Ends the reminders for calls the person has since talked to or called
     * back, going by the call log (#78). The phone-state broadcast does it
     * sooner ([talkedTo]), but a phone that kept CallShield from running then
     * still has the call in its log when the next reminder is due.
     */
    suspend fun settleFromCallLog(context: Context) {
        val oldest = load(context).minOfOrNull { it.missedAt } ?: return
        settle(context, queryCallLog(context, oldest) ?: return)
    }

    private suspend fun settle(
        context: Context,
        rows: List<MissedCallFinder.Row>,
    ) {
        val calls = load(context)
        val since = calls.minOfOrNull { it.missedAt } ?: return
        val later = rows.filter { it.type in MissedCallFinder.TALKED_TYPES && it.date > since }
        if (later.isEmpty()) return
        val sameContact = SeniorCallers.sameContact(context, calls.map { it.number }, later.map { it.number })
        val same = sameNumber(context)
        val left = ReminderBook.unsettled(calls, later) { logged, missed -> same(logged, missed) || missed to logged in sameContact }
        close(context, calls - left.toSet())
    }

    /** The person is on a call with [number], placed or answered: what they missed from it, or from the same contact, is done with (#78). */
    suspend fun talkedTo(
        context: Context,
        number: String,
    ) {
        val calls = load(context)
        if (calls.isEmpty()) return
        val sameContact = SeniorCallers.sameContact(context, calls.map { it.number }, listOf(number))
        val same = sameNumber(context)
        close(context, calls.filter { same(it.number, number) || it.number to number in sameContact })
    }

    /** The reminder book's comparison, with this phone's own countries to read a national number by. */
    private fun sameNumber(context: Context): (String, String) -> Boolean {
        val homes = PhoneIdentityCanonicalizer.cachedHomeRegions(context)
        return { first, second -> ReminderBook.sameNumber(first, second, homes) }
    }

    /** Takes [done] off the list, with their notifications and card. A newer missed call from one of them stays. */
    private fun close(
        context: Context,
        done: List<MissedCall>,
    ) {
        if (done.isEmpty()) return
        ReminderAlert.stop()
        val left = change(context) { calls -> calls.filterNot { call -> done.any { it.number == call.number && it.missedAt == call.missedAt } } }
        val manager = NotificationManagerCompat.from(context)
        val same = sameNumber(context)
        done.filterNot { gone -> left.any { same(it.number, gone.number) } }.forEach { manager.cancel(ReminderBook.notificationId(it.number)) }
        MissedCallCard.keepOnly(left)
    }

    /** Applies [edit] to the stored calls and stops the alarm once none of them has a reminder left. */
    private fun change(
        context: Context,
        edit: (List<MissedCall>) -> List<MissedCall>,
    ): List<MissedCall> =
        synchronized(bookLock) {
            val before = load(context)
            val after = edit(before)
            if (after != before) save(context, after)
            if (before.any { !it.seen } && after.all { it.seen }) schedule(context, null)
            after
        }

    fun add(
        context: Context,
        call: MissedCall,
        settings: SeniorCareSettings,
    ) {
        // The name can be a trusted caller's private name, so the stored
        // reminder keeps it sealed, as the trusted list does.
        val sealed = call.copy(name = sealedName(call.name))
        val same = sameNumber(context)
        // A notice goes by how its number was written, so the same caller written another way would leave the old one up.
        val id = ReminderBook.notificationId(call.number)
        load(context)
            .filter { same(it.number, call.number) }
            .map { ReminderBook.notificationId(it.number) }
            .filter { it != id }
            .forEach { NotificationManagerCompat.from(context).cancel(it) }
        val calls = change(context) { ReminderBook.add(it, sealed, same) }
        val locked = noteLock(context)
        // The notice pops up over the card and hides who called, so with the card there it only goes to the shade.
        notify(context, call, quiet = settings.showReminderCard && !locked && MissedCallCard.canShow(context))
        schedule(context, ReminderBook.nextAlarmAt(calls, System.currentTimeMillis(), settings.reminderMinutes, settings.gapSource()))
        if (settings.showReminderCard) {
            MissedCallCard.add(context, call.copy(count = calls.firstOrNull { same(it.number, call.number) }?.count ?: call.count))
        }
    }

    /**
     * Whether the phone was unlocked since it was last seen locked with a
     * reminder running. The unlock broadcast only reaches a running process, and
     * phones that stop background apps start CallShield again just for the
     * alarm, so the reminder went on after the phone had been in hand (#78).
     * A phone with no lock screen is never seen locked, so nothing is read into it.
     */
    fun unlockedSince(context: Context): Boolean {
        val wasLocked = prefs(context).getBoolean(KEY_WAS_LOCKED, false)
        val locked = noteLock(context)
        return wasLocked && !locked
    }

    /** Remembers whether the phone is locked now, and says so. */
    private fun noteLock(context: Context): Boolean {
        val locked = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        prefs(context).edit().putBoolean(KEY_WAS_LOCKED, locked).apply()
        return locked
    }

    /**
     * [calls] as [due] returned them, with their names opened for the reminder
     * to say. A name that won't open (or couldn't be sealed) is looked up again.
     */
    suspend fun withNames(
        context: Context,
        calls: List<MissedCall>,
    ): List<MissedCall> =
        calls.map { call ->
            val name =
                PrivateText.open(call.name).ifBlank {
                    SeniorCallers.forReminder(context, call.number, null) ?: PhoneFormatter.formatIsolated(call.number)
                }
            call.copy(name = name)
        }

    /** [name] sealed, or "" when it can't be sealed right now, so a stored reminder never holds a name in plain text. */
    private fun sealedName(name: String): String = PrivateText.seal(name).takeIf { PrivateText.isSealed(it) }.orEmpty()

    /** The alarm went off: the calls to remind about now, with the next alarm already set. */
    fun due(
        context: Context,
        settings: SeniorCareSettings,
    ): List<MissedCall> {
        if (!settings.remindMissedCalls) {
            clear(context)
            return emptyList()
        }
        val shown = shownIds(context)
        val now = System.currentTimeMillis()
        // The card stands in for a notification the phone won't show.
        val onCard = settings.showReminderCard && MissedCallCard.canShow(context)
        val open = change(context) { calls -> calls.filter { onCard || ReminderBook.notificationId(it.number) in shown } }
        val due = ReminderBook.stillDue(open, now) { true }
        schedule(context, ReminderBook.nextAlarmAt(due, now, settings.reminderMinutes, settings.gapSource()))
        MissedCallCard.keepOnly(open)
        return due
    }

    private fun SeniorCareSettings.gapSource(): Random? = Random.takeIf { varyReminders }

    /** Swiped away, tapped, or answered on the card: that call's reminders stop, and its notification and card go. */
    fun dismissed(
        context: Context,
        number: String,
    ) {
        ReminderAlert.stop()
        val left = change(context) { ReminderBook.remove(it, number, sameNumber(context)) }
        NotificationManagerCompat.from(context).cancel(ReminderBook.notificationId(number))
        MissedCallCard.keepOnly(left)
    }

    /** The phone was unlocked, so the person has the phone in hand. The notifications and the card stay; the reminders stop. */
    fun userPresent(context: Context) {
        ReminderAlert.stop()
        change(context) { calls -> calls.map { it.copy(seen = true) } }
        MissedCallCard.refresh()
    }

    /** Reminders were turned off, or the missed calls were looked at: the reminders, their notifications and the card go. */
    fun clear(context: Context) {
        ReminderAlert.stop()
        MissedCallCard.keepOnly(emptyList())
        val calls = load(context)
        if (calls.isEmpty()) return
        change(context) { emptyList() }
        val manager = NotificationManagerCompat.from(context)
        calls.forEach { manager.cancel(ReminderBook.notificationId(it.number)) }
    }

    /** CallShield's Recent calls was opened. With that switch on it counts as having seen them all (#78). */
    suspend fun callsLookedAt(context: Context) {
        if (hasOpen(context) && SeniorCare.settings(context).endRemindersOnRecents) clear(context)
    }

    /** Puts the card back for calls still open: after the process was killed, on each reminder, and when the card is turned on. */
    suspend fun restoreCard(
        context: Context,
        settings: SeniorCareSettings,
    ) {
        if (settings.showReminderCard) {
            MissedCallCard.show(context, withNames(context, load(context)))
            return
        }
        MissedCallCard.keepOnly(emptyList())
        // A restart takes the notifications away, and with no card nothing is left to show for these.
        val shown = shownIds(context)
        change(context) { calls -> calls.filter { ReminderBook.notificationId(it.number) in shown } }
    }

    /** The notices still up, and the card, read in the app's new language without another chime. */
    suspend fun languageChanged(context: Context) {
        val shown = shownIds(context)
        val up = load(context).filter { ReminderBook.notificationId(it.number) in shown }
        withNames(context, up).forEach { notify(context, it, quiet = true) }
        MissedCallCard.rebuild()
    }

    fun canScheduleExact(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            context.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true

    private fun schedule(
        context: Context,
        at: Long?,
    ) {
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return
        val intent =
            PendingIntent.getBroadcast(
                context,
                ALARM_REQUEST,
                Intent(context, SeniorCareReceiver::class.java).setAction(ACTION_REMIND),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        if (at == null) {
            alarms.cancel(intent)
            return
        }
        val trigger = SystemClock.elapsedRealtime() + (at - System.currentTimeMillis()).coerceAtLeast(0L)
        try {
            if (canScheduleExact(context)) {
                alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, intent)
            } else {
                alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, intent)
            }
        } catch (e: SecurityException) {
            // The exact-alarm grant went away between the check and the call.
            Log.w(TAG, "Exact alarm refused; using an inexact one", e)
            alarms.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, trigger, intent)
        }
    }

    private fun notify(
        context: Context,
        call: MissedCall,
        quiet: Boolean,
    ) {
        if (!CallShieldPermissions.hasNotificationPermission(context)) return
        val id = ReminderBook.notificationId(call.number)
        // A tap takes the notification down without telling anyone, so it goes
        // through CallShield, which ends the reminder and opens the dialer.
        val callBack =
            PendingIntent.getActivity(
                context,
                id,
                Intent(context, CallBackActivity::class.java).putExtra(CallBackActivity.EXTRA_NUMBER, call.number),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val swiped =
            PendingIntent.getBroadcast(
                context,
                id,
                Intent(context, SeniorCareReceiver::class.java)
                    .setAction(ACTION_DISMISSED)
                    .putExtra(EXTRA_NUMBER, call.number),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val builder =
            NotificationCompat
                .Builder(context, NotificationHelper.CHANNEL_SENIOR_MISSED_CALL)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(R.string.senior_missed_call_title, call.name))
                .setContentText(context.getString(R.string.senior_missed_call_text))
                .setContentIntent(callBack)
                .setDeleteIntent(swiped)
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_MISSED_CALL)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setWhen(call.missedAt)
                .setShowWhen(true)
                .setSilent(quiet)
        try {
            NotificationManagerCompat.from(context).notify(id, builder.build())
        } catch (e: SecurityException) {
            Log.w(TAG, "Couldn't post the reminder", e)
        }
    }

    private fun shownIds(context: Context): Set<Int> =
        try {
            context
                .getSystemService(NotificationManager::class.java)
                ?.activeNotifications
                .orEmpty()
                .map { it.id }
                .toSet()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't read the notifications", e)
            emptySet()
        }

    private suspend fun queryCallLog(
        context: Context,
        since: Long,
    ): List<MissedCallFinder.Row>? {
        if (!CallShieldPermissions.isPermissionGranted(context, Manifest.permission.READ_CALL_LOG)) return null
        val columns = arrayOf(CallLog.Calls.NUMBER, CallLog.Calls.DATE, CallLog.Calls.TYPE, CallLog.Calls.CACHED_NAME, CallLog.Calls.DURATION)
        val hasMissedReason = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        return withContext(Dispatchers.IO) {
            try {
                context.contentResolver
                    .query(
                        CallLog.Calls.CONTENT_URI,
                        if (hasMissedReason) columns + CallLog.Calls.MISSED_REASON else columns,
                        "${CallLog.Calls.DATE} > ?",
                        arrayOf(since.toString()),
                        "${CallLog.Calls.DATE} DESC",
                    )?.use { cursor ->
                        val rows = mutableListOf<MissedCallFinder.Row>()
                        while (cursor.moveToNext() && rows.size < ReminderBook.MAX_CALLS * 2) {
                            rows +=
                                MissedCallFinder.Row(
                                    number = cursor.getString(0).orEmpty(),
                                    date = cursor.getLong(1),
                                    type = cursor.getInt(2),
                                    cachedName = cursor.getString(3),
                                    durationSeconds = cursor.getLong(4),
                                    missedReason = if (hasMissedReason) cursor.getLong(5) else 0L,
                                )
                        }
                        rows
                    } ?: emptyList()
            } catch (e: RuntimeException) {
                Log.w(TAG, "Couldn't read the call log", e)
                null
            }
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun load(context: Context): List<MissedCall> = ReminderBook.decode(prefs(context).getString(KEY_CALLS, null))

    private fun save(
        context: Context,
        calls: List<MissedCall>,
    ) {
        prefs(context).edit().apply { if (calls.isEmpty()) remove(KEY_CALLS) else putString(KEY_CALLS, ReminderBook.encode(calls)) }.apply()
    }
}

/**
 * One reminder's alert: the ringer floor first, then a strong pulse and three
 * blinks if those aids are on, then the chime and the spoken reminder, or the
 * user's own recording in place of both (#65). Sound only plays with the
 * ringer on Normal and Do Not Disturb off; the pulse and the light follow
 * their own rules (see [StrongVibration], [TorchBlinker]).
 */
internal object ReminderAlert {
    private const val TAG = "ReminderAlert"
    private const val CHIME_MS = 2_500L
    private const val GIVE_UP_MS = 9_000L

    /**
     * The words may run past [GIVE_UP_MS], up to here: "how long ago" (#78)
     * made them longer, and a slow speech rate stretches them further. The
     * alarm's broadcast is let go at [GIVE_UP_MS] at the latest, as Android times it.
     */
    private const val SPEECH_GIVE_UP_MS = 15_000L

    /** How much longer than the alert the phone may be kept awake for it. */
    private const val AWAKE_SLACK_MS = 2_000L

    /** The longest a recording plays; the reminder is over by then. */
    const val MAX_RECORDING_MS = GIVE_UP_MS

    /** Whether a soft reminder holds the ring volume down now. Main thread. */
    var holdingDown = false
        private set

    /** Ends the alert that's playing now. Main thread. */
    private var endPlaying: (() -> Unit)? = null

    /**
     * Ends the alert that's playing: a call has come in or been answered, or the
     * person has seen the reminder. A chime is over before anyone can react to
     * it; a voice that goes on for seconds, recorded or spoken, isn't.
     */
    fun stop() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            endPlaying?.invoke()
        } else {
            Handler(Looper.getMainLooper()).post { endPlaying?.invoke() }
        }
    }

    /**
     * Plays the alert on the main thread and calls [finished] once, as soon as the
     * alarm's broadcast can be let go: when [SoundHold] has the app in the
     * foreground, and without it when the alert is over or after [GIVE_UP_MS].
     * Android hands an app one broadcast at a time, so one held for a nine-second
     * recording kept the next call's ring, and [stop], waiting. A [soft] one (#53)
     * has no flash, and holds the ring volume, which everything here plays at, to
     * the night's cap until it's over. A ring that's on has the volume to itself.
     */
    fun play(
        context: Context,
        calls: List<MissedCall>,
        settings: SeniorCareSettings,
        soft: Boolean = false,
        finished: () -> Unit,
    ) {
        val main = Handler(Looper.getMainLooper())
        val once = AtomicBoolean(false)
        val reported = AtomicBoolean(false)
        var speaker: TtsSpeaker? = null
        var recording: RingClip? = null
        var lowered = false
        val awake = ShortWakeLock.hold(context, "reminder", SPEECH_GIVE_UP_MS + AWAKE_SLACK_MS)
        val report = { if (reported.compareAndSet(false, true)) finished() }
        lateinit var finish: () -> Unit
        finish = {
            if (once.compareAndSet(false, true)) {
                if (endPlaying === finish) endPlaying = null
                speaker?.release()
                recording?.release()
                if (lowered) holdingDown = false
                if (lowered && !SeniorCare.ringing) {
                    SeniorRingSession.restore(SystemRingAudio(context), PrefsVolumeMemory(context))
                    // The floor may have been turned off meanwhile, and waited for this.
                    SeniorCare.releaseFloor(context)
                }
                SoundHold.release(SoundHold.REMINDER)
                awake.release()
                report()
            }
        }
        endPlaying = finish
        // Android 17 silences a reminder without a foreground service. The alarm's
        // receiver took the hold already, when Android allows starting one.
        SoundHold.hold(context, SoundHold.REMINDER) { if (SoundHold.isForeground) report() }
        main.postDelayed({ if (speaker == null) finish() else report() }, GIVE_UP_MS)
        main.postDelayed(finish, SPEECH_GIVE_UP_MS)
        try {
            if (settings.keepRingerAudible) {
                // At night a phone on vibrate or silent stays there, whoever called.
                val night = settings.nightCapAt(NightHours.now()) != null
                RingerFloor.apply(context, settings.ringerFloorPercent, settings.nightCapPercent.takeIf { soft }, unmute = !soft && !night)
            }
            if (settings.vibrateStrongly) StrongVibration(context, settings.vibrationPattern).pulse()
            val doNotDisturb = RingerFloor.doNotDisturbOn(context.getSystemService(NotificationManager::class.java))
            if (settings.flash && !doNotDisturb && !soft) TorchBlinker.forReminder(context)?.start()
            val ringerNormal = context.getSystemService(AudioManager::class.java)?.ringerMode == AudioManager.RINGER_MODE_NORMAL
            if (doNotDisturb || !ringerNormal) {
                finish()
                return
            }
            if (soft && !SeniorCare.ringing) {
                lowered = holdDown(context, settings.nightCapPercent)
                if (lowered) holdingDown = true
            }
            val chimeAndWords: () -> Unit = {
                chime(context, settings.soundTuning.chime)
                // The speech engine starts up during the chime, so the words follow it closely.
                val voice = if (settings.speakReminder) TtsSpeaker(context, settings.soundTuning, engine = settings.speechEngine).also { speaker = it } else null
                main.postDelayed({
                    if (voice != null && !once.get()) voice.speak(spokenText(context, calls), finish) else finish()
                }, CHIME_MS)
            }
            val clip = recordingToPlay(context, settings)
            if (clip == null) {
                chimeAndWords()
                return
            }
            recording = clip
            clip.play { played ->
                if (played) {
                    finish()
                } else if (!once.get()) {
                    try {
                        chimeAndWords()
                    } catch (e: RuntimeException) {
                        Log.w(TAG, "The reminder's chime failed", e)
                        finish()
                    }
                }
            }
        } catch (e: RuntimeException) {
            Log.w(TAG, "The reminder alert failed", e)
            finish()
        }
    }

    /**
     * The recording this alert plays, or null for the chime and the words: none
     * is set, its file is gone, or a call is ringing, which seconds of a voice
     * would talk over.
     */
    private fun recordingToPlay(
        context: Context,
        settings: SeniorCareSettings,
    ): RingClip? {
        if (SeniorCare.ringing) return null
        val file = TrustedMedia.file(context, settings.reminderRecording) ?: return null
        return RingClip(context, SoundSource.Stored(file), settings.soundTuning, maxPlayMs = MAX_RECORDING_MS)
    }

    /** Brings the ring volume down to [capPercent] of its top; false when it's already there. */
    private fun holdDown(
        context: Context,
        capPercent: Int,
    ): Boolean {
        val audio = SystemRingAudio(context)
        val memory = PrefsVolumeMemory(context)
        // A level an earlier alert or ring left behind when its process died.
        SeniorRingSession.restore(audio, memory)
        return SeniorRingSession.lower(audio, memory, RingerFloor.capIndex(audio.maxRingVolume(), capPercent))
    }

    /**
     * The phone's notification sound. Android's Ringtone gives no audio session
     * to put an effect on, so a chime that needs one plays through [RingClip];
     * a sound that can't open there still plays the plain way.
     */
    private fun chime(
        context: Context,
        tuning: SoundTuning,
    ) {
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION) ?: return
        if (!tuning.needsEffect) {
            plainChime(context, uri, tuning)
            return
        }
        val clip = RingClip(context, SoundSource.Content(uri), tuning, SeniorAudioAttributes.chime)
        clip.play { played ->
            clip.release()
            if (!played) plainChime(context, uri, tuning)
        }
        Handler(Looper.getMainLooper()).postDelayed({ clip.release() }, CHIME_MS)
    }

    private fun plainChime(
        context: Context,
        uri: Uri,
        tuning: SoundTuning,
    ) {
        try {
            val ringtone = RingtoneManager.getRingtone(context, uri) ?: return
            ringtone.audioAttributes = SeniorAudioAttributes.chime
            if (tuning.volume < 1f) ringtone.volume = tuning.volume
            ringtone.play()
            Handler(Looper.getMainLooper()).postDelayed({ ringtone.stop() }, CHIME_MS)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't play the chime", e)
        }
    }

    /**
     * "You missed a call from Daughter. That was 5 minutes ago." (#78), so the
     * same call said again isn't taken for a new one. A number with no name is
     * said by how it ends (#70). Several calls are said as a count and the
     * latest caller: the chime and the words have to finish inside
     * [SPEECH_GIVE_UP_MS], and one sentence per call ran on from the third call.
     */
    internal fun spokenText(
        context: Context,
        calls: List<MissedCall>,
        now: Long = System.currentTimeMillis(),
    ): String {
        val latest = calls.maxByOrNull { it.missedAt } ?: return ""
        val who = spokenCaller(context, calls, latest)
        val minutes = ReminderBook.minutesAgo(latest.missedAt, now)
        return if (minutes < 1) who else context.resources.getQuantityString(R.plurals.senior_say_minutes_ago, minutes, who, minutes)
    }

    private fun spokenCaller(
        context: Context,
        calls: List<MissedCall>,
        latest: MissedCall,
    ): String {
        // A number shown wrapped in direction marks is read without them.
        val name = latest.name.filterNot { Character.getType(it) == Character.FORMAT.toInt() }
        val ending = ReminderBook.spokenEnding(name, latest.number)
        val res = context.resources
        val missed = calls.sumOf { it.count }
        return when {
            missed == 1 && ending != null -> context.getString(R.string.senior_say_missed_call_ending, ending)
            missed == 1 -> context.getString(R.string.senior_say_missed_call, name)
            ending != null -> res.getQuantityString(R.plurals.senior_say_missed_calls_ending, missed, missed, ending)
            else -> res.getQuantityString(R.plurals.senior_say_missed_calls, missed, missed, name)
        }
    }
}
