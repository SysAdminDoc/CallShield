package com.sysadmindoc.callshield.service

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.database.Cursor
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.provider.Telephony
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.EmergencyAlertLog
import com.sysadmindoc.callshield.data.EmergencyAlertLog.Alert
import com.sysadmindoc.callshield.data.EmergencyAlertLog.Arrival
import com.sysadmindoc.callshield.data.EmergencyAlertLog.Level
import com.sysadmindoc.callshield.data.EmergencyAlertLog.Moment
import com.sysadmindoc.callshield.data.EmergencyAlertText.Danger
import com.sysadmindoc.callshield.data.EmergencyAlertText.Places
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import com.sysadmindoc.callshield.ui.MainActivity
import com.sysadmindoc.callshield.ui.emergencyAlertWords
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * "Emergency alert status" (#81): whether the emergency texts on this phone
 * say a drone, missile or air raid alert is on. Home and a silent notification
 * show it. Off by default, and nothing is kept while it's off. It only knows
 * what the texts said, so it never says anything is safe.
 */
internal object EmergencyAlertStatus {
    private const val TAG = "EmergencyAlertStatus"
    private const val PREFS = "emergency_alerts"
    private const val KEY_LOG = "log"
    private const val KEY_POSTED = "posted"
    private const val KEY_LANGUAGE = "posted_language"
    private const val WORK_NAME = "emergency_alert_status"
    private val INBOX: Uri = Uri.parse("content://sms/inbox")

    private val lock = Any()
    private val revision = MutableStateFlow(0)

    /** Goes up whenever a text changed something. */
    val changes: StateFlow<Int> = revision

    internal var clock: (Context) -> Moment = ::phoneClock
    internal var readSwitch: suspend (Context) -> Boolean = ::storedSwitch

    /** A text arrived. Called only with the switch on. */
    suspend fun onMessage(
        context: Context,
        sender: String,
        body: String,
        sentAt: Long,
    ) {
        if (take(context, listOf(Arrival(sender, body, sentAt, clock(context))))) refresh(context)
    }

    /**
     * Reads the last day's texts again, for one that came while CallShield was
     * stopped or the switch was off. Without access to the inbox it only
     * brings the notification up to date, also after the app's language changed.
     */
    suspend fun catchUp(context: Context) {
        if (!readSwitch(context)) return
        take(context, missedTexts(context))
        refresh(context, postAgain = upInOtherLanguage(context))
    }

    /** After a restart or an update, which take the notification away. */
    suspend fun restore(context: Context) {
        if (!readSwitch(context)) return
        take(context, missedTexts(context))
        refresh(context, postAgain = true)
    }

    suspend fun turnedOn(context: Context) = catchUp(context)

    /** Forgets everything and takes the notification away. */
    suspend fun turnedOff(context: Context) {
        synchronized(lock) { prefs(context).edit().clear().commit() }
        revision.value++
        refresh(context)
    }

    /** What to show right now. Reads private storage, so call it off the main thread. */
    fun view(context: Context): EmergencyAlertLog.View = read(context).view(clock(context))

    /** Brings the notification up to date, and comes back when time alone will change it. */
    suspend fun refresh(
        context: Context,
        policy: ExistingWorkPolicy = ExistingWorkPolicy.REPLACE,
        postAgain: Boolean = false,
    ) {
        val on = readSwitch(context)
        val now = clock(context)
        val log = forgetOld(context, now)
        val view = if (on) log.view(now) else EmergencyAlertLog.View(Level.NONE)
        val shown = "${view.level} ${view.alert?.danger} ${view.alert?.sentAt} ${view.others}"
        val stored = prefs(context)
        if (postAgain || stored.getString(KEY_POSTED, null) != shown) {
            val done = if (view.level == Level.NONE) cancel(context) else post(context, view)
            if (done) {
                stored
                    .edit()
                    .putString(KEY_POSTED, shown)
                    .putString(KEY_LANGUAGE, language(context))
                    .apply()
            }
        }
        val next = if (on) log.nextChange(now) else null
        val work = WorkManager.getInstance(context)
        if (next == null) {
            if (policy == ExistingWorkPolicy.REPLACE) work.cancelUniqueWork(WORK_NAME)
        } else {
            work.enqueueUniqueWork(
                WORK_NAME,
                policy,
                OneTimeWorkRequestBuilder<EmergencyAlertWorker>().setInitialDelay(next + 1, TimeUnit.MILLISECONDS).build(),
            )
        }
    }

    /** Whether the notification still reads in the language from before a change. One that was swiped away stays away. */
    private fun upInOtherLanguage(context: Context): Boolean {
        val postedIn = prefs(context).getString(KEY_LANGUAGE, null)
        if (postedIn == null || postedIn == language(context)) return false
        return NotificationManagerCompat.from(context).activeNotifications.any { it.id == NotificationHelper.EMERGENCY_ALERT_NOTIFICATION_ID }
    }

    private fun language(context: Context): String =
        context.resources.configuration.locales[0]
            .toLanguageTag()

    /** Returns whether any of [arrivals] changed the record. */
    private fun take(
        context: Context,
        arrivals: List<Arrival>,
    ): Boolean {
        if (arrivals.isEmpty()) return false
        val changed =
            synchronized(lock) {
                val before = read(context)
                val after = arrivals.fold(before) { log, arrival -> log.after(arrival) }
                // Written before the broadcast ends, when Android may stop the process.
                if (after != before) prefs(context).edit().putString(KEY_LOG, encode(after)).commit()
                after != before
            }
        if (changed) revision.value++
        return changed
    }

    /** The record without the texts that are over a day old, in storage too. */
    private fun forgetOld(
        context: Context,
        now: Moment,
    ): EmergencyAlertLog =
        synchronized(lock) {
            val stored = read(context)
            stored.pruned(now).also { if (it != stored) prefs(context).edit().putString(KEY_LOG, encode(it)).commit() }
        }

    private suspend fun storedSwitch(context: Context): Boolean = SpamRepository.getInstance(context).readPrefsSnapshot()[SpamRepository.KEY_EMERGENCY_ALERT_STATUS] == true

    private fun missedTexts(context: Context): List<Arrival> {
        if (!CallShieldPermissions.canReadSmsInbox(context)) return emptyList()
        val now = clock(context)
        val columns = arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE, Telephony.Sms.DATE_SENT)
        return try {
            context.contentResolver
                .query(INBOX, columns, "${Telephony.Sms.DATE} > ?", arrayOf((now.wall - EmergencyAlertLog.GONE_MS).toString()), "${Telephony.Sms.DATE} ASC")
                ?.use { rows -> generateSequence { if (rows.moveToNext()) arrival(rows, now) else null }.filter { EmergencyAlertLog.senderKey(it.sender) != null }.toList() }
                .orEmpty()
                .sortedBy { it.sentAt }
        } catch (e: RuntimeException) {
            // A phone maker's provider may refuse a column, or the permission went away just now.
            Log.w(TAG, "Couldn't read the last day's texts", e)
            emptyList()
        }
    }

    private fun arrival(
        rows: Cursor,
        now: Moment,
    ) = Arrival(
        sender = rows.getString(0).orEmpty(),
        body = rows.getString(1).orEmpty(),
        sentAt = rows.getLong(3).takeIf { it > 0 } ?: rows.getLong(2),
        now = now,
    )

    private fun post(
        context: Context,
        view: EmergencyAlertLog.View,
    ): Boolean {
        val words = emergencyAlertWords(context, view)
        val on = view.level == Level.CAUTION || view.level == Level.TAKE_COVER
        val open =
            PendingIntent.getActivity(
                context,
                NotificationHelper.EMERGENCY_ALERT_NOTIFICATION_ID,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val builder =
            NotificationCompat
                .Builder(context, NotificationHelper.CHANNEL_EMERGENCY_ALERT)
                .setSmallIcon(smallIcon(view.level))
                .setContentTitle(words.title)
                .setContentText(words.body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(listOfNotNull(words.body, words.others, words.quote).joinToString("\n")))
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                // It repeats a public announcement, and the lock screen is where it's glanced at.
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setContentIntent(open)
                .setSilent(true)
                .setOngoing(on)
        return NotificationHelper.safeNotify(context, NotificationHelper.EMERGENCY_ALERT_NOTIFICATION_ID, builder)
    }

    private fun cancel(context: Context): Boolean {
        NotificationManagerCompat.from(context).cancel(NotificationHelper.EMERGENCY_ALERT_NOTIFICATION_ID)
        return true
    }

    /** Each state has a shape of its own, so the status bar says it without color. */
    private fun smallIcon(level: Level): Int =
        when (level) {
            Level.TAKE_COVER -> R.drawable.ic_alert_octagon
            Level.CAUTION -> R.drawable.ic_alert_triangle
            Level.NOT_CONFIRMED -> R.drawable.ic_alert_question
            else -> R.drawable.ic_alert_envelope
        }

    private fun phoneClock(context: Context) =
        Moment(
            wall = System.currentTimeMillis(),
            elapsed = SystemClock.elapsedRealtime(),
            boot = Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, 0),
        )

    private fun read(context: Context): EmergencyAlertLog {
        val stored = prefs(context).getString(KEY_LOG, null) ?: return EmergencyAlertLog()
        return try {
            decode(stored)
        } catch (e: JSONException) {
            Log.w(TAG, "The saved alerts can't be read", e)
            EmergencyAlertLog()
        }
    }

    private fun encode(log: EmergencyAlertLog): String {
        val rows = JSONArray()
        log.alerts.forEach {
            rows.put(
                JSONObject()
                    .put("danger", it.danger.code.toString())
                    .put("regions", JSONArray(it.places.regions))
                    .put("districts", JSONArray(it.places.districts))
                    .put("sender", it.sender)
                    .put("shownSender", it.shownSender)
                    .put("text", it.text)
                    .put("sentAt", it.sentAt)
                    .put("wall", it.seen.wall)
                    .put("elapsed", it.seen.elapsed)
                    .put("boot", it.seen.boot)
                    .putOpt("endedAt", it.endedAt)
                    .put("doubtful", it.doubtful),
            )
        }
        return rows.toString()
    }

    private fun decode(stored: String): EmergencyAlertLog {
        val rows = JSONArray(stored)
        return EmergencyAlertLog(
            (0 until rows.length()).mapNotNull { index ->
                val row = rows.getJSONObject(index)
                val code = row.getString("danger")
                Danger.entries.firstOrNull { it.code.toString() == code }?.let { danger ->
                    Alert(
                        danger = danger,
                        places = Places(names(row.getJSONArray("regions")), names(row.getJSONArray("districts"))),
                        sender = row.getString("sender"),
                        shownSender = row.getString("shownSender"),
                        text = row.getString("text"),
                        sentAt = row.getLong("sentAt"),
                        seen = Moment(row.getLong("wall"), row.getLong("elapsed"), row.getInt("boot")),
                        endedAt = if (row.has("endedAt")) row.getLong("endedAt") else null,
                        doubtful = row.getBoolean("doubtful"),
                    )
                }
            },
        )
    }

    private fun names(array: JSONArray): Set<String> = (0 until array.length()).map(array::getString).toSet()

    internal fun resetForTests(context: Context) {
        prefs(context).edit().clear().commit()
        clock = ::phoneClock
        readSwitch = ::storedSwitch
    }

    private fun prefs(context: Context): SharedPreferences = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/** Comes back when an alert has gone unconfirmed, or when a cancel has been shown long enough. */
class EmergencyAlertWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        // Appended, so the next look starts once this run has finished.
        EmergencyAlertStatus.refresh(applicationContext, ExistingWorkPolicy.APPEND_OR_REPLACE)
        return Result.success()
    }
}
