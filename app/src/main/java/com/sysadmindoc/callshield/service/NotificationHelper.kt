package com.sysadmindoc.callshield.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.notification.StatusBarNotification
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.AppUpdateRelease
import com.sysadmindoc.callshield.data.CallTimeLimitPolicy
import com.sysadmindoc.callshield.data.CategoryCallPolicy
import com.sysadmindoc.callshield.data.OperatorReporting
import com.sysadmindoc.callshield.data.OutgoingCallGuard
import com.sysadmindoc.callshield.data.PhoneFormatter
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.data.RemoteControlApps
import com.sysadmindoc.callshield.data.SmsContentAnalyzer
import com.sysadmindoc.callshield.data.SpamHeuristics
import com.sysadmindoc.callshield.data.model.ExternalBlocklistSubscription
import com.sysadmindoc.callshield.data.normalizePhoneNumber
import com.sysadmindoc.callshield.data.remote.StrictOffline
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import com.sysadmindoc.callshield.ui.ACTION_OPEN_BLOCKED_LOG
import com.sysadmindoc.callshield.ui.CallAnywayActivity
import com.sysadmindoc.callshield.ui.CallInsteadActivity
import com.sysadmindoc.callshield.ui.EXTRA_OPERATOR_REPORT
import com.sysadmindoc.callshield.ui.MainActivity
import com.sysadmindoc.callshield.ui.reasonCodeLabelRes
import com.sysadmindoc.callshield.util.SettingsPages
import com.sysadmindoc.callshield.util.filterAsciiDigits
import com.sysadmindoc.callshield.util.filterAsciiDigitsLast
import java.text.DateFormat
import java.util.Date

private const val STABLE_ID_MULTIPLIER = 0x9E3779B9.toInt()
private const val STABLE_ID_MASK = 0x7FFFFFFF

private fun stableId(
    number: String,
    salt: Int = 0,
): Int = (number.hashCode() xor (salt * STABLE_ID_MULTIPLIER)) and STABLE_ID_MASK

private fun reportableSmsIndicators(
    isCall: Boolean,
    smsBody: String?,
): SmsContentAnalyzer.SmsReportIndicators =
    if (!isCall && !smsBody.isNullOrBlank()) {
        SmsContentAnalyzer.extractReportableIndicators(smsBody)
    } else {
        SmsContentAnalyzer.SmsReportIndicators()
    }

@Suppress("LargeClass", "TooManyFunctions")
object NotificationHelper {
    const val CHANNEL_BLOCKED = "blocked_calls"
    const val CHANNEL_RATING = "spam_rating"
    const val CHANNEL_STATUS = "protection_status"
    const val CHANNEL_PHISHING = "phishing_warning"
    const val CHANNEL_ALLOWED = "allowed_call_decisions"
    const val CHANNEL_DIGEST = "daily_digest"
    const val CHANNEL_MESSAGE_SCREENING = "message_screening"
    const val CHANNEL_SYNC = "database_sync"
    const val CHANNEL_PROTECTION_HEALTH = "protection_health"
    const val CHANNEL_APP_UPDATES = "app_updates"
    const val CHANNEL_OUTGOING_HOLD = "outgoing_call_hold"
    const val CHANNEL_CODE_DURING_CALL = "code_during_call"
    const val CHANNEL_CALL_FORWARDING = "call_forwarding_code"
    const val CHANNEL_CALL_TIME_LIMIT = "call_time_limit"
    const val CHANNEL_SENIOR_MISSED_CALL = "senior_missed_call"
    const val CHANNEL_TWO_G_CALL = "two_g_call"
    const val CHANNEL_EMERGENCY_ALERT = "emergency_alert_status"
    const val CHANNEL_SOUND_HOLD = "call_sounds"
    const val CHANNEL_CALLER_ID_WARNING = "caller_id_warning"
    const val ACTION_BLOCK = "com.sysadmindoc.callshield.ACTION_BLOCK"
    const val ACTION_REPORT = "com.sysadmindoc.callshield.ACTION_REPORT"
    const val ACTION_SAFE = "com.sysadmindoc.callshield.ACTION_SAFE"
    const val ACTION_NOT_SPAM = "com.sysadmindoc.callshield.ACTION_NOT_SPAM"
    const val ACTION_CLEAR_SUMMARY = "com.sysadmindoc.callshield.ACTION_CLEAR_SUMMARY"
    const val ACTION_END_EXPECTING_CALL = "com.sysadmindoc.callshield.ACTION_END_EXPECTING_CALL"
    const val ACTION_SHOW_HIDDEN_CODE = "com.sysadmindoc.callshield.ACTION_SHOW_HIDDEN_CODE"
    const val EXTRA_NUMBER = "extra_number"
    const val EXTRA_NOTIF_ID = "extra_notif_id"
    const val EXTRA_IS_CALL = "extra_is_call"
    const val EXTRA_REASON_CODE = "extra_reason_code"

    /** The source of the row a database match found, such as "github" or a list subscription's. */
    const val EXTRA_ROW_SOURCE = "extra_row_source"

    /** How long "Not spam" on a blocked-call alert lets the number ring. */
    const val NOT_SPAM_ALLOW_MS = 24 * 60 * 60 * 1000L
    const val EXTRA_SMS_DOMAINS = "extra_sms_domains"
    const val EXTRA_SMS_URL_INDICATORS = "extra_sms_url_indicators"

    private const val GROUP_BLOCKED = "com.sysadmindoc.callshield.BLOCKED"
    private const val SUMMARY_ID = 1
    private const val STATUS_ID = 2
    private const val RATE_LIMIT_MS = 5_000L // Min 5s between block notifications
    private const val NOT_SPAM_REFUSED_ID_SALT = 3
    private const val SMS_SAFE_ACTION_SALT = 30
    private const val FEEDBACK_ID_SALT = 62
    private const val AFTER_CALL_OPEN_SALT = 63
    private const val OUTGOING_HOLD_ID_SALT = 80
    private const val OUTGOING_HOLD_CALL_SALT = 81
    private const val OUTGOING_HOLD_OPEN_SALT = 82
    private const val CODE_DURING_CALL_ID_SALT = 90
    private const val CODE_DURING_CALL_OPEN_SALT = 91
    private const val CALL_FORWARDING_ID_SALT = 92
    private const val CALL_FORWARDING_OPEN_SALT = 93
    private const val REMOTE_CONTROL_APP_ID_SALT = 94
    private const val REMOTE_CONTROL_APP_OPEN_SALT = 95
    private const val PROGRESS_TOTAL = 100
    private const val CALL_TIME_LIMIT_WARNING_GRACE_MS = 15_000L
    private const val CALL_AGAIN_TIMEOUT_MS = 10 * 60_000L
    private const val CONTACT_UNVERIFIED_TIMEOUT_MS = 5 * 60_000L
    internal const val SYNC_NOTIFICATION_ID = 3
    internal const val PROTECTION_HEALTH_NOTIFICATION_ID = 4
    internal const val APP_UPDATE_NOTIFICATION_ID = 5
    internal const val FEED_TRUST_NOTIFICATION_ID = 6
    internal const val EXPECTING_CALL_NOTIFICATION_ID = 7
    internal const val CALL_TIME_LIMIT_WARNING_ID = 8
    internal const val CALL_TIME_LIMIT_ENDED_ID = 9
    internal const val TWO_G_CALL_NOTIFICATION_ID = 10
    internal const val CALL_AGAIN_NOTIFICATION_ID = 11
    internal const val SETTINGS_DAMAGE_NOTIFICATION_ID = 12
    internal const val CODE_HIDDEN_NOTIFICATION_ID = 13
    internal const val SOUND_HOLD_NOTIFICATION_ID = 14
    internal const val LISTENER_LOST_NOTIFICATION_ID = 15
    internal const val CONTACT_UNVERIFIED_NOTIFICATION_ID = 16
    internal const val LOCK_SCREEN_CALL_NOTIFICATION_ID = 17
    internal const val LOCK_SCREEN_CALL_BROKEN_NOTIFICATION_ID = 18
    internal const val EMERGENCY_ALERT_NOTIFICATION_ID = 19

    /**
     * Notification ID for the after-call "Was this spam?" feedback notice.
     * Single source of truth so the posting site and the action receiver
     * (which must cancel it after the user taps Spam/Not-Spam) always agree.
     */
    fun feedbackNotificationId(number: String): Int = stableId(number, FEEDBACK_ID_SALT)

    /**
     * The Not spam refusal's own ID. Reusing the alert's let it overwrite a
     * newer alert for the same caller, posted while the allow was checked.
     */
    internal fun notSpamRefusedNotificationId(number: String): Int = stableId(number, NOT_SPAM_REFUSED_ID_SALT)

    private var lastNotifTime = 0L
    private var blockedSinceLastNotif = 0
    private val lock = Any()
    private val repeatedUrgentNoticeGate = OneShotNoticeGate()

    /**
     * Safely post a notification, honoring the API 33+ POST_NOTIFICATIONS runtime
     * permission. If the permission is not granted we silently drop the notification
     * instead of letting `nm.notify()` raise a SecurityException under StrictMode or
     * crash on devices that enforce the permission strictly. Channel creation does
     * not need a permission, only the actual post.
     */
    internal fun safeNotify(
        context: Context,
        id: Int,
        builder: NotificationCompat.Builder,
    ): Boolean = safeNotify(context, id, builder.build())

    private fun safeNotify(
        context: Context,
        id: Int,
        notification: Notification,
    ): Boolean {
        if (!CallShieldPermissions.hasNotificationPermission(context)) return false
        return try {
            NotificationManagerCompat.from(context).notify(id, notification)
            true
        } catch (_: SecurityException) {
            // Revoked at runtime between the check and the post — drop silently.
            false
        }
    }

    /**
     * The ongoing "Expecting a call" notice: when the window ends, a countdown
     * and End now. It removes itself when the window ends.
     */
    fun showExpectingCall(
        context: Context,
        until: Long,
        now: Long = System.currentTimeMillis(),
    ) {
        val endIntent =
            PendingIntent.getBroadcast(
                context,
                EXPECTING_CALL_NOTIFICATION_ID,
                Intent(context, SpamActionReceiver::class.java).setAction(ACTION_END_EXPECTING_CALL),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val openIntent =
            PendingIntent.getActivity(
                context,
                EXPECTING_CALL_NOTIFICATION_ID,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
        val endTime =
            android.text.format.DateFormat
                .getTimeFormat(context)
                .format(java.util.Date(until))
        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_STATUS)
                .setSmallIcon(R.drawable.ic_tile_expecting_call)
                .setContentTitle(context.getString(R.string.expecting_call_title))
                .setContentText(context.getString(R.string.expecting_call_notification_text, endTime))
                .setContentIntent(openIntent)
                .setOngoing(true)
                .setSilent(true)
                .setWhen(until)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                .setTimeoutAfter((until - now).coerceAtLeast(1L))
                .addAction(0, context.getString(R.string.expecting_call_end), endIntent)
        safeNotify(context, EXPECTING_CALL_NOTIFICATION_ID, builder)
    }

    fun cancelExpectingCall(context: Context) {
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(EXPECTING_CALL_NOTIFICATION_ID)
    }

    /**
     * The heads-up 30 seconds before the call time limit: a countdown to
     * [deadline] (wall clock), Extend when [canExtend], and "Call <name>
     * instead" when [callInstead] is someone other than the caller.
     */
    fun showCallTimeLimitWarning(
        context: Context,
        deadline: Long,
        canExtend: Boolean,
        callInstead: CallTimeLimitPolicy.TrustedPerson?,
        now: Long = System.currentTimeMillis(),
    ): Boolean {
        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_CALL_TIME_LIMIT)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(R.string.call_time_limit_warning_title))
                .setContentText(context.getString(R.string.call_time_limit_warning_text))
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .setShowWhen(true)
                .setWhen(deadline)
                .setUsesChronometer(true)
                .setChronometerCountDown(true)
                // Gone soon after the limit, whether the call ended or was extended.
                .setTimeoutAfter((deadline - now).coerceAtLeast(0L) + CALL_TIME_LIMIT_WARNING_GRACE_MS)
        if (canExtend) {
            val extend =
                PendingIntent.getBroadcast(
                    context,
                    CALL_TIME_LIMIT_WARNING_ID,
                    Intent(context, CallTimeLimitReceiver::class.java).setAction(CallTimeLimit.ACTION_EXTEND),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            builder.addAction(0, context.getString(R.string.call_time_limit_extend), extend)
        }
        callInstead?.let { person ->
            // An activity, not a receiver: Android 12+ won't let a receiver
            // started from a notification open the dialer.
            val call =
                PendingIntent.getActivity(
                    context,
                    CALL_TIME_LIMIT_WARNING_ID,
                    Intent(context, CallInsteadActivity::class.java)
                        .putExtra(CallInsteadActivity.EXTRA_NUMBER, person.number),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            builder.addAction(0, context.getString(R.string.call_time_limit_call_instead, person.label), call)
        }
        return safeNotify(context, CALL_TIME_LIMIT_WARNING_ID, builder)
    }

    fun cancelCallTimeLimitWarning(context: Context) {
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(CALL_TIME_LIMIT_WARNING_ID)
    }

    /** Says why the call dropped, or that it couldn't be ended. Quiet: the warning already rang. */
    fun showCallTimeLimitEnded(
        context: Context,
        ended: Boolean,
    ): Boolean {
        val text =
            context.getString(
                if (ended) R.string.call_time_limit_ended_text else R.string.call_time_limit_not_ended_text,
            )
        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_CALL_TIME_LIMIT)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(R.string.settings_call_time_limit))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setSilent(true)
                .setAutoCancel(true)
        return safeNotify(context, CALL_TIME_LIMIT_ENDED_ID, builder)
    }

    /**
     * "No answer from Ana" after the ring limit hung up a placed call (#53).
     * A tap or "Call again" opens the dialer with the number filled in, so
     * each try is the user's own and CallShield never calls again by itself.
     */
    fun showCallAgain(
        context: Context,
        number: String,
        name: String?,
    ): Boolean {
        val dial =
            PendingIntent.getActivity(
                context,
                CALL_AGAIN_NOTIFICATION_ID,
                Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", number, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val shown = name?.takeIf { it.isNotBlank() }?.let(PhoneFormatter::isolate) ?: PhoneFormatter.formatIsolated(number)
        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_CALL_TIME_LIMIT)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(R.string.outgoing_no_answer_title, shown))
                .setContentText(context.getString(R.string.outgoing_no_answer_text))
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(dial)
                .addAction(0, context.getString(R.string.outgoing_call_again), dial)
                .setTimeoutAfter(CALL_AGAIN_TIMEOUT_MS)
                .setAutoCancel(true)
        return safeNotify(context, CALL_AGAIN_NOTIFICATION_ID, builder)
    }

    /**
     * Takes down the notices that came from a download, a new app version and a
     * feed that failed its check. Strict offline mode stops both, and what they
     * ask for needs the network it just turned off.
     */
    fun cancelNetworkNotices(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        manager.cancel(APP_UPDATE_NOTIFICATION_ID)
        manager.cancel(FEED_TRUST_NOTIFICATION_ID)
    }

    /** An action tap leaves its notification up, so the next placed call takes it down. */
    fun cancelCallAgain(context: Context) {
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(CALL_AGAIN_NOTIFICATION_ID)
    }

    /**
     * "This call is on 2G" (#68), quiet: it shows in the shade without a
     * sound, since the call is already under way. A tap opens the mobile
     * network settings where the phone has them.
     */
    fun showTwoGCall(context: Context): Boolean {
        val text = context.getString(R.string.two_g_call_notice_text)
        val target =
            SettingsPages.firstThatOpens(context.packageManager, SettingsPages.MOBILE_NETWORK)
                ?: Intent(context, MainActivity::class.java)
        val open =
            PendingIntent.getActivity(
                context,
                TWO_G_CALL_NOTIFICATION_ID,
                target,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_TWO_G_CALL)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(R.string.two_g_call_notice_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setPriority(NotificationCompat.PRIORITY_LOW)
                .setContentIntent(open)
                .setSilent(true)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)
        return safeNotify(context, TWO_G_CALL_NOTIFICATION_ID, builder)
    }

    /** The foreground notice [SoundHoldService] shows while CallShield plays a sound with no screen open. */
    fun soundHoldNotification(context: Context): Notification {
        createChannels(context)
        return NotificationCompat
            .Builder(context, CHANNEL_SOUND_HOLD)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(context.getString(R.string.sound_hold_notice))
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setSilent(true)
            .setOngoing(true)
            .build()
    }

    fun createChannels(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_BLOCKED, context.getString(R.string.notif_channel_blocked), NotificationManager.IMPORTANCE_LOW).apply {
                description = context.getString(R.string.notif_channel_blocked_desc)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_RATING, context.getString(R.string.notif_channel_rating), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = context.getString(R.string.notif_channel_rating_desc)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_STATUS, context.getString(R.string.notif_channel_status), NotificationManager.IMPORTANCE_MIN).apply {
                description = context.getString(R.string.notif_channel_status_desc)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_PHISHING, context.getString(R.string.notif_channel_phishing), NotificationManager.IMPORTANCE_HIGH).apply {
                description = context.getString(R.string.notif_channel_phishing_desc)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_ALLOWED, context.getString(R.string.notif_channel_allowed), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = context.getString(R.string.notif_channel_allowed_desc)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_DIGEST, context.getString(R.string.notif_channel_digest), NotificationManager.IMPORTANCE_LOW).apply {
                description = context.getString(R.string.notif_channel_digest_desc)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_SYNC,
                context.getString(R.string.notif_channel_sync),
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = context.getString(R.string.notif_channel_sync_desc)
            },
        )
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_MESSAGE_SCREENING,
                context.getString(R.string.notif_channel_message_screening),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = context.getString(R.string.notif_channel_message_screening_desc)
            },
        )
        createProtectionHealthChannel(context, nm)
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_APP_UPDATES,
                context.getString(R.string.notif_channel_app_updates),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = context.getString(R.string.notif_channel_app_updates_desc)
            },
        )
        // High importance: the user just watched a call fail to start and needs
        // to see why, and where to call anyway, right away.
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_OUTGOING_HOLD,
                context.getString(R.string.notif_channel_outgoing_hold),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.notif_channel_outgoing_hold_desc)
            },
        )
        // High importance: it has to show while the contact's call is still ringing.
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_CALLER_ID_WARNING,
                context.getString(R.string.notif_channel_caller_id_warning),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.notif_channel_caller_id_warning_desc)
            },
        )
        // High importance: the caller may be asking for the code, or for the app to be opened, right now.
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_CODE_DURING_CALL,
                context.getString(R.string.notif_channel_code_during_call),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.notif_channel_code_during_call_desc)
            },
        )
        // High importance: the text is still in the inbox, one tap from the dialer.
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_CALL_FORWARDING,
                context.getString(R.string.notif_channel_call_forwarding),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.notif_channel_call_forwarding_desc)
            },
        )
        // High importance with sound and vibration: it has to be noticed mid-call.
        nm.createNotificationChannel(
            NotificationChannel(
                CHANNEL_CALL_TIME_LIMIT,
                context.getString(R.string.settings_call_time_limit),
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = context.getString(R.string.notif_channel_call_time_limit_desc)
                enableVibration(true)
            },
        )
        // Low importance: a call is already under way.
        createSilentChannel(
            nm,
            CHANNEL_TWO_G_CALL,
            context.getString(R.string.notif_channel_two_g_call),
            context.getString(R.string.notif_channel_two_g_call_desc),
            NotificationManager.IMPORTANCE_LOW,
        )
        // The texts themselves ring, and this one only shows where things stand.
        createSilentChannel(
            nm,
            CHANNEL_EMERGENCY_ALERT,
            context.getString(R.string.settings_emergency_alert_status),
            context.getString(R.string.notif_channel_emergency_alert_desc),
            NotificationManager.IMPORTANCE_LOW,
        )
        // Senior care plays its own chime, speech and vibration on the reminder
        // alarm, gated on the ringer mode and Do Not Disturb.
        createSilentChannel(
            nm,
            CHANNEL_SENIOR_MISSED_CALL,
            context.getString(R.string.notif_channel_senior_missed_call),
            context.getString(R.string.notif_channel_senior_missed_call_desc),
            NotificationManager.IMPORTANCE_HIGH,
        )
        // It only keeps a ring or reminder audible on Android 17.
        createSilentChannel(
            nm,
            CHANNEL_SOUND_HOLD,
            context.getString(R.string.notif_channel_sound_hold),
            context.getString(R.string.notif_channel_sound_hold_desc),
            NotificationManager.IMPORTANCE_MIN,
        )
    }

    /** A channel with no sound or vibration of its own, whatever its importance. */
    private fun createSilentChannel(
        nm: NotificationManager,
        id: String,
        name: String,
        about: String,
        importance: Int,
    ) {
        nm.createNotificationChannel(
            NotificationChannel(id, name, importance).apply {
                description = about
                setSound(null, null)
                enableVibration(false)
            },
        )
    }

    /**
     * Whether a held-call notification would actually reach the user. A post
     * to a disabled app or a blocked channel is dropped without an error. A
     * channel turned down below high importance no longer pops up over the
     * dialer. Do Not Disturb hides it unless the channel may break through,
     * and a channel breaks through only in priority mode: total silence and
     * alarms-only hide it whatever the channel says. Android 15 also lets a
     * mode block priority channels, but an app can't read the policy of a
     * mode it doesn't own, so that case can't be seen here. A hold nobody
     * sees is a call that silently fails, so the redirection service places
     * the call when this is false.
     */
    internal fun canShowOutgoingHold(context: Context): Boolean {
        if (!CallShieldPermissions.hasNotificationPermission(context)) return false
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return false
        val channel = manager.getNotificationChannel(CHANNEL_OUTGOING_HOLD) ?: return false
        if (channel.importance < NotificationManager.IMPORTANCE_HIGH) return false
        return when (context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter) {
            null, NotificationManager.INTERRUPTION_FILTER_ALL, NotificationManager.INTERRUPTION_FILTER_UNKNOWN -> true
            NotificationManager.INTERRUPTION_FILTER_PRIORITY -> channel.canBypassDnd()
            else -> false
        }
    }

    /** A held outgoing call: why it was stopped, and a way to call anyway. */
    internal fun notifyOutgoingCallHeld(
        context: Context,
        number: String,
        reason: OutgoingCallGuard.Reason,
        seenAt: Long? = null,
        blockedBy: BlockReasonCode? = null,
    ): Boolean {
        val notificationId = stableId(number, OUTGOING_HOLD_ID_SALT)
        // A forwarding code is no number to open or to format as one.
        val forwarding = reason == OutgoingCallGuard.Reason.FORWARDING_CODE
        val callAnyway =
            PendingIntent.getActivity(
                context,
                stableId(number, OUTGOING_HOLD_CALL_SALT),
                Intent(context, CallAnywayActivity::class.java).apply {
                    putExtra(CallAnywayActivity.EXTRA_NUMBER, number)
                    putExtra(CallAnywayActivity.EXTRA_NOTIFICATION_ID, notificationId)
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val openNumber =
            PendingIntent.getActivity(
                context,
                stableId(number, OUTGOING_HOLD_OPEN_SALT),
                Intent(context, MainActivity::class.java).apply {
                    if (!forwarding) putExtra("open_number", number)
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val date by lazy { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(seenAt ?: System.currentTimeMillis())) }
        val reasonText =
            when (reason) {
                OutgoingCallGuard.Reason.FLAGGED_TEXT -> {
                    context.getString(reason.textRes, date)
                }

                OutgoingCallGuard.Reason.BLOCKED_CALL, OutgoingCallGuard.Reason.BLOCKED_TEXT -> {
                    context.getString(reason.textRes, date, context.getString(reasonCodeLabelRes(blockedBy ?: BlockReasonCode.UNKNOWN)))
                }

                else -> {
                    context.getString(reason.textRes)
                }
            }
        val title =
            if (forwarding) {
                context.getString(R.string.notif_forwarding_held_title)
            } else {
                context.getString(R.string.notif_outgoing_held_title, PhoneFormatter.formatIsolated(number))
            }
        val bigText = context.getString(if (forwarding) R.string.notif_forwarding_held_big_text else R.string.notif_outgoing_held_big_text, reasonText)
        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_OUTGOING_HOLD)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(title)
                .setContentText(reasonText)
                .setStyle(NotificationCompat.BigTextStyle().bigText(bigText))
                .setContentIntent(openNumber)
                .addAction(0, context.getString(R.string.notif_outgoing_call_anyway), callAnyway)
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
        return safeNotify(context, notificationId, builder)
    }

    fun notifyAppUpdate(
        context: Context,
        release: AppUpdateRelease,
    ): Boolean {
        val openIntent =
            PendingIntent.getActivity(
                context,
                APP_UPDATE_NOTIFICATION_ID,
                Intent(Intent.ACTION_VIEW, Uri.parse(release.htmlUrl)),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val checksumText =
            if (release.checksumUrl.isNullOrBlank()) {
                context.getString(R.string.notif_app_update_body, release.tagName)
            } else {
                context.getString(R.string.notif_app_update_body_checksum, release.tagName)
            }
        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_APP_UPDATES)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(R.string.notif_app_update_title))
                .setContentText(checksumText)
                .setStyle(NotificationCompat.BigTextStyle().bigText(checksumText))
                .setContentIntent(openIntent)
                .addAction(0, context.getString(R.string.notif_app_update_open), openIntent)
                .setAutoCancel(true)
                .setCategory(NotificationCompat.CATEGORY_STATUS)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
        return safeNotify(context, APP_UPDATE_NOTIFICATION_ID, builder)
    }

    private fun createProtectionHealthChannel(
        context: Context,
        notificationManager: NotificationManager,
    ) {
        val channel =
            NotificationChannel(
                CHANNEL_PROTECTION_HEALTH,
                context.getString(R.string.notif_channel_protection_health),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = context.getString(R.string.notif_channel_protection_health_desc)
            }
        notificationManager.createNotificationChannel(channel)
    }

    fun notifyCallScreeningRoleLost(
        context: Context,
        quiet: Boolean = false,
    ): Boolean {
        val openIntent =
            PendingIntent.getActivity(
                context,
                PROTECTION_HEALTH_NOTIFICATION_ID,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_PROTECTION_HEALTH)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(R.string.notif_role_lost_title))
                .setContentText(context.getString(R.string.notif_role_lost_text))
                .setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        context.getString(R.string.notif_role_lost_text),
                    ),
                ).setContentIntent(openIntent)
                .addAction(0, context.getString(R.string.notif_role_lost_action), openIntent)
                .setCategory(NotificationCompat.CATEGORY_ERROR)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setSilent(quiet)
        return safeNotify(context, PROTECTION_HEALTH_NOTIFICATION_ID, builder)
    }

    /**
     * A settings file was damaged. Its contents came back from CallShield's own
     * copy, unless there was none: then every setting went back to its default
     * ([settingsReset]) or the Settings PIN is gone ([pinReset]).
     */
    fun notifySettingsDamage(
        context: Context,
        settingsReset: Boolean,
        pinReset: Boolean,
    ): Boolean {
        val openIntent =
            PendingIntent.getActivity(
                context,
                SETTINGS_DAMAGE_NOTIFICATION_ID,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val lost =
            listOfNotNull(
                R.string.notif_settings_reset_text.takeIf { settingsReset },
                R.string.notif_settings_reset_pin_text.takeIf { pinReset },
            )
        val title = if (lost.isEmpty()) R.string.notif_settings_restored_title else R.string.notif_settings_reset_title
        val text = lost.ifEmpty { listOf(R.string.notif_settings_restored_text) }.joinToString("\n") { context.getString(it) }
        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_PROTECTION_HEALTH)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(openIntent)
                .setCategory(NotificationCompat.CATEGORY_ERROR)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
        return safeNotify(context, SETTINGS_DAMAGE_NOTIFICATION_ID, builder)
    }

    /**
     * This build's certificate pins no longer match the data server, so no
     * sync can succeed until the app is updated. Opens the releases page;
     * checking for the release itself would be another network call to a
     * host this build may not trust either.
     */
    fun notifyFeedTrustFailure(
        context: Context,
        releasesUrl: String,
    ): Boolean {
        val openIntent =
            PendingIntent.getActivity(
                context,
                FEED_TRUST_NOTIFICATION_ID,
                Intent(Intent.ACTION_VIEW, Uri.parse(releasesUrl)),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val text = context.getString(R.string.notif_feed_trust_text)
        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_PROTECTION_HEALTH)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(R.string.notif_feed_trust_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(openIntent)
                .addAction(0, context.getString(R.string.notif_feed_trust_action), openIntent)
                .setCategory(NotificationCompat.CATEGORY_ERROR)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
        return safeNotify(context, FEED_TRUST_NOTIFICATION_ID, builder)
    }

    fun dismissCallScreeningRoleLost(context: Context) {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.cancel(PROTECTION_HEALTH_NOTIFICATION_ID)
    }

    /** Meeting mode or Hide codes during calls is on, and Android took CallShield's notification access away. */
    fun notifyNotificationAccessLost(
        context: Context,
        quiet: Boolean = false,
    ): Boolean {
        val openIntent =
            PendingIntent.getActivity(
                context,
                LISTENER_LOST_NOTIFICATION_ID,
                CallShieldPermissions.notificationAccessIntent(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_PROTECTION_HEALTH)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(R.string.notif_listener_lost_title))
                .setContentText(context.getString(R.string.notif_listener_lost_text))
                .setStyle(NotificationCompat.BigTextStyle().bigText(context.getString(R.string.notif_listener_lost_text)))
                .setContentIntent(openIntent)
                .addAction(0, context.getString(R.string.dashboard_enable_notification_access), openIntent)
                .setCategory(NotificationCompat.CATEGORY_ERROR)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setSilent(quiet)
        return safeNotify(context, LISTENER_LOST_NOTIFICATION_ID, builder)
    }

    /** A contact is ringing and the carrier says the caller ID failed its check, so it may not be them. */
    fun notifyContactCallUnverified(
        context: Context,
        name: String,
    ): Boolean {
        val text = context.getString(R.string.notif_contact_unverified_text, name)
        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_CALLER_ID_WARNING)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(R.string.notif_contact_unverified_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setTimeoutAfter(CONTACT_UNVERIFIED_TIMEOUT_MS)
        return safeNotify(context, CONTACT_UNVERIFIED_NOTIFICATION_ID, builder)
    }

    /** The lock screen's emergency buttons can't call without the Phone permission. Home has the row that asks for it. */
    fun notifyLockScreenCallBroken(
        context: Context,
        quiet: Boolean = false,
    ): Boolean {
        val openIntent =
            PendingIntent.getActivity(
                context,
                LOCK_SCREEN_CALL_BROKEN_NOTIFICATION_ID,
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val text = context.getString(R.string.settings_lock_screen_call_permission)
        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_PROTECTION_HEALTH)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(R.string.notif_lock_screen_call_broken_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(openIntent)
                .setCategory(NotificationCompat.CATEGORY_ERROR)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .setSilent(quiet)
        return safeNotify(context, LOCK_SCREEN_CALL_BROKEN_NOTIFICATION_ID, builder)
    }

    fun dismissLockScreenCallBroken(context: Context) = (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(LOCK_SCREEN_CALL_BROKEN_NOTIFICATION_ID)

    fun dismissNotificationAccessLost(context: Context) {
        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.cancel(LISTENER_LOST_NOTIFICATION_ID)
    }

    /** A call is blocked. A text still reaches the messages app, so it's only flagged. */
    internal fun blockedAlertTitle(
        context: Context,
        isCall: Boolean,
        typeText: String,
    ): String =
        if (isCall) {
            context.getString(R.string.notif_blocked_title, typeText)
        } else {
            context.getString(R.string.notif_flagged_text_title)
        }

    /** The formatted number, after the caller's private name when there is one. */
    private fun shownCaller(
        context: Context,
        number: String,
        callerName: String?,
    ): String {
        val formatted = PhoneFormatter.formatIsolated(number)
        val name = callerName?.takeIf { it.isNotBlank() } ?: return formatted
        return context.getString(R.string.caller_name_with_number, PhoneFormatter.isolate(name), formatted)
    }

    fun notifyBlocked(
        context: Context,
        number: String,
        reason: String,
        isCall: Boolean,
        smsBody: String? = null,
        rowSource: String? = null,
        // The caller's private name from the trusted list, shown beside the number.
        callerName: String? = null,
        hideBlock: Boolean = false,
    ) {
        // A meeting-mode silence says nothing against the caller, so no "blocked"
        // alert with Block and Report. Android's own missed-call notice covers it.
        if (BlockReasonCode.fromMatchSource(reason) == BlockReasonCode.MEETING_MODE) return
        val now = System.currentTimeMillis()
        val nid = stableId(number, if (isCall) 1 else 2)
        val smsIndicators = reportableSmsIndicators(isCall, smsBody)

        // Rate limiting — batch rapid blocks into summary (synchronized to avoid race)
        synchronized(lock) {
            if (now - lastNotifTime < RATE_LIMIT_MS) {
                blockedSinceLastNotif++
                updateSummary(context)
                return
            }
            lastNotifTime = now
            blockedSinceLastNotif = 1
        }

        val typeText = context.getString(if (isCall) R.string.notif_type_call else R.string.notif_type_sms)
        val displayReason =
            CategoryCallPolicy.parseMatchSource(reason)?.let { policy ->
                context.getString(
                    R.string.notif_category_policy_reason,
                    context.getString(policy.category.stringResId),
                    context.getString(policy.action.labelResId),
                )
            } ?: context.getString(reasonCodeLabelRes(BlockReasonCode.fromMatchSource(reason)))

        val openIntent = openNumberIntent(context, number)

        // Fold isCall into the action request-code salts so a blocked-call and a
        // blocked-SMS from the same number get DISTINCT Block/Report PendingIntents.
        // Otherwise FLAG_UPDATE_CURRENT lets the second post overwrite the first's
        // extras (notif id, isCall, indicators), so tapping the older notification
        // cancels the wrong one and reports the wrong spam type.
        // A blocked call is already blocked, so its first action lets a real
        // caller through instead. A flagged text was only flagged, and keeps Block.
        val firstIntent =
            PendingIntent.getBroadcast(
                context,
                stableId(number, if (isCall) 10 else 11),
                Intent(context, SpamActionReceiver::class.java).apply {
                    action = if (isCall) ACTION_NOT_SPAM else ACTION_BLOCK
                    putExtra(EXTRA_NUMBER, number)
                    putExtra(EXTRA_NOTIF_ID, nid)
                    putExtra(EXTRA_REASON_CODE, notSpamReasonCode(reason).wireValue)
                    rowSource?.let { putExtra(EXTRA_ROW_SOURCE, it) }
                    putReportExtras(isCall, smsIndicators)
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        // In India a report goes to the person's operator, so Report opens the
        // number's page with the sheet that says how, and sends nothing.
        val reportIntent =
            if (OperatorReporting.appliesTo(context)) {
                PendingIntent.getActivity(
                    context,
                    stableId(number, if (isCall) 22 else 23),
                    Intent(context, MainActivity::class.java).apply {
                        putExtra("open_number", number)
                        putExtra(EXTRA_OPERATOR_REPORT, true)
                        flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                    },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            } else {
                PendingIntent.getBroadcast(
                    context,
                    stableId(number, if (isCall) 20 else 21),
                    Intent(context, SpamActionReceiver::class.java).apply {
                        action = ACTION_REPORT
                        putExtra(EXTRA_NUMBER, number)
                        putExtra(EXTRA_NOTIF_ID, nid)
                        putReportExtras(isCall, smsIndicators)
                    },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
            }

        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_BLOCKED)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(blockedAlertTitle(context, isCall, typeText))
                .setContentText(
                    context.getString(
                        R.string.notif_blocked_text,
                        shownCaller(context, number, callerName),
                        displayReason,
                    ),
                ).setContentIntent(openIntent)
                .setAutoCancel(true)
                .setGroup(GROUP_BLOCKED)
                .addExtras(Bundle().apply { putString(EXTRA_NUMBER, number) })
                // Android 16 auto-groups same-app notifications and cooldown-mutes
                // rapid children. Alert via the summary only so a burst of blocks
                // stays a single coherent, non-muted group.
                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY)
        // A day's allow can't outrank the user's own rules, so a call they
        // blocked themselves gets no Not spam that promises it will ring.
        // Senior care's Hide block buttons leaves Block forever off a text.
        // A sender that's a name or an address has no number to block, trust or report.
        val hasNumber = isCall || PhoneIdentityCanonicalizer.isPhoneSender(number)
        val offerFirstAction = if (isCall) notSpamCanAllow(number, BlockReasonCode.fromMatchSource(reason)) else !hideBlock && hasNumber
        if (offerFirstAction) {
            builder.addAction(
                if (isCall) android.R.drawable.ic_menu_call else android.R.drawable.ic_menu_close_clear_cancel,
                context.getString(if (isCall) R.string.notif_action_not_spam else R.string.notif_action_block_forever),
                firstIntent,
            )
        }
        // A report needs the network, so strict offline mode leaves it off (#62).
        // An operator takes one about a sender's name too.
        if (!StrictOffline.isOn() && (hasNumber || OperatorReporting.appliesTo(context))) {
            builder.addAction(android.R.drawable.ic_menu_send, context.getString(R.string.notif_action_report), reportIntent)
        }
        if (hasNumber) builder.addSmsSafeAction(context, number, nid, isCall)

        safeNotify(context, nid, builder)
        updateSummary(context)
    }

    /**
     * Takes the place of a blocked-call alert whose Not spam the user's own
     * block refused. Android 12 and later cut a toast at two lines, so the
     * toast only says the block stands and this says why and where to undo it.
     * It stays in the blocked-call group, under the summary that counted the
     * call, and like the alerts it leaves any alerting to that summary.
     */
    fun notifyNotSpamRefused(
        context: Context,
        number: String,
    ): Boolean {
        val text = context.getString(R.string.notif_not_spam_refused_text)
        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_BLOCKED)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(R.string.notif_not_spam_refused_title, PhoneFormatter.formatIsolated(number)))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(openNumberIntent(context, number))
                .setAutoCancel(true)
                .setGroup(GROUP_BLOCKED)
                .addExtras(Bundle().apply { putString(EXTRA_NUMBER, number) })
                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY)
        return safeNotify(context, notSpamRefusedNotificationId(number), builder)
    }

    private fun openNumberIntent(
        context: Context,
        number: String,
    ): PendingIntent =
        PendingIntent.getActivity(
            context,
            stableId(number, 40),
            Intent(context, MainActivity::class.java).apply {
                putExtra("open_number", number)
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    /**
     * The detection a Not spam answers. A category policy only changes how a
     * detection is handled, so a blocked call's alert carries the detection
     * underneath it.
     */
    fun notSpamReasonCode(reason: String): BlockReasonCode = BlockReasonCode.fromMatchSource(CategoryCallPolicy.parseMatchSource(reason)?.originalMatchSource ?: reason)

    /**
     * Whether "Not spam" on a block also tells the community database. Only a
     * verdict that came from the shared data can be wrong there; a not-spam vote
     * against the user's own rule, a list they subscribed to or an on-device
     * signal would be noise. Rows from list subscriptions match as database
     * and prefix expansion too, so those count only when [rowSource], the
     * source of the row they found, is the shared database's.
     */
    fun notSpamReachesCommunity(
        reasonCode: BlockReasonCode,
        rowSource: String?,
    ): Boolean =
        when (reasonCode) {
            BlockReasonCode.DATABASE, BlockReasonCode.DB_PREFIX_EXPANSION -> rowSource != null && isSharedDatabaseRow(rowSource)
            BlockReasonCode.HOT_LIST -> true
            else -> false
        }

    internal fun isSharedDatabaseRow(source: String): Boolean = source != "user" && !source.startsWith(ExternalBlocklistSubscription.SOURCE_PREFIX)

    /**
     * Whether Not spam can make this caller ring. The 24-hour allow runs at
     * [com.sysadmindoc.callshield.data.checker.CheckerPriority.TEMPORARY_ALLOW],
     * below contacts-only, a failed STIR/SHAKEN check and the user's own
     * blocklist, system list and wildcard rules. A hidden caller has no
     * number to allow, and neither does one too long to normalize, which the
     * allow refuses like a block of the user's own.
     */
    fun notSpamCanAllow(
        number: String,
        reasonCode: BlockReasonCode,
    ): Boolean = normalizePhoneNumber(number).isNotBlank() && reasonCode !in reasonsAboveTemporaryAllow

    private val reasonsAboveTemporaryAllow =
        setOf(
            BlockReasonCode.CONTACTS_ONLY,
            BlockReasonCode.STIR_SHAKEN_FAILED,
            BlockReasonCode.USER_BLOCKLIST,
            BlockReasonCode.INBOUND_ONLY,
            BlockReasonCode.SYSTEM_BLOCK_LIST,
            BlockReasonCode.WILDCARD,
            BlockReasonCode.HASH_WILDCARD,
            BlockReasonCode.HIDDEN_NUMBER,
        )

    private fun NotificationCompat.Builder.addSmsSafeAction(
        context: Context,
        number: String,
        notificationId: Int,
        isCall: Boolean,
    ) {
        if (isCall) return
        val safeIntent =
            PendingIntent.getBroadcast(
                context,
                stableId(number, SMS_SAFE_ACTION_SALT),
                Intent(context, SpamActionReceiver::class.java).apply {
                    action = ACTION_SAFE
                    putExtra(EXTRA_NUMBER, number)
                    putExtra(EXTRA_NOTIF_ID, notificationId)
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        addAction(
            android.R.drawable.ic_menu_save,
            context.getString(R.string.notif_repeated_urgent_action_safe),
            safeIntent,
        )
    }

    private fun Intent.putReportExtras(
        isCall: Boolean,
        smsIndicators: SmsContentAnalyzer.SmsReportIndicators,
    ) {
        putExtra(EXTRA_IS_CALL, isCall)
        if (!smsIndicators.isEmpty()) {
            putStringArrayListExtra(EXTRA_SMS_DOMAINS, ArrayList(smsIndicators.domains))
            putStringArrayListExtra(EXTRA_SMS_URL_INDICATORS, ArrayList(smsIndicators.urlIndicators))
        }
    }

    /**
     * Build and post (or cancel) the group-summary notification. The count
     * read and the eventual `notify()` are NOT serialized — `safeNotify`
     * itself talks to the system service and we don't want to hold the
     * `lock` across a binder call. Worst case: two concurrent callers post
     * a summary with off-by-one counts; both target the same notification
     * ID so the latest one wins. We avoided the previous race where a
     * stale `count` from `synchronized(lock) { blockedSinceLastNotif }`
     * could be used to post a summary AFTER another thread had reset the
     * counter — by snapshotting the count and short-circuiting on zero
     * inside the same call.
     */
    private fun updateSummary(context: Context) {
        val count = synchronized(lock) { blockedSinceLastNotif }
        if (count <= 0) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            try {
                nm.cancel(SUMMARY_ID)
            } catch (_: SecurityException) {
            }
            return
        }
        val summaryText = context.resources.getQuantityString(R.plurals.notif_summary_text_recent, count, count)
        val summary =
            NotificationCompat
                .Builder(context, CHANNEL_BLOCKED)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(R.string.app_name))
                .setContentText(summaryText)
                .setGroup(GROUP_BLOCKED)
                .setGroupSummary(true)
                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_SUMMARY)
                .setContentIntent(blockedLogIntent(context))
                .setAutoCancel(true)
                // Zero the per-process counter when the user dismisses the group,
                // so the next block starts counting from that block instead of
                // carrying a stale "N blocked recently" total forward all session.
                .setDeleteIntent(summaryDeleteIntent(context))
        safeNotify(context, SUMMARY_ID, summary)
    }

    /** The summary counts blocks, so tapping it opens the Blocked log that lists them. */
    private fun blockedLogIntent(context: Context): PendingIntent =
        PendingIntent.getActivity(
            context,
            SUMMARY_ID,
            Intent(context, MainActivity::class.java).apply {
                action = ACTION_OPEN_BLOCKED_LOG
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun summaryDeleteIntent(context: Context): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            SUMMARY_ID,
            Intent(context, SpamActionReceiver::class.java).setAction(ACTION_CLEAR_SUMMARY),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    /** Reset the "blocked recently" summary counter (see [ACTION_CLEAR_SUMMARY]). */
    internal fun clearBlockedSummaryCount() {
        synchronized(lock) { blockedSinceLastNotif = 0 }
    }

    /**
     * Dismisses every active notification on [CHANNEL_BLOCKED] (blocked calls,
     * flagged texts, Not-spam refusal notices, and the group summary) while
     * preserving active alerts on every other channel (call time limit,
     * expecting-a-call, protection health, sync, phishing, etc.).
     */
    fun cancelAllBlockedNotifications(context: Context) {
        clearBlockedSummaryCount()
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        try {
            nm.activeNotifications
                .filter { it.notification.channelId == CHANNEL_BLOCKED }
                .forEach { nm.cancel(it.tag, it.id) }
            nm.cancel(SUMMARY_ID)
        } catch (_: SecurityException) {
        }
    }

    /**
     * Dismisses active blocked-call, flagged-text, and Not-spam refusal alerts
     * for [number] (and any [equivalentForms], such as canonical vs national).
     * Snapshots active [CHANNEL_BLOCKED] alerts before canceling so Android's
     * asynchronous NotificationManagerService cancellation cannot race with the
     * empty-group summary cleanup, and matches [EXTRA_NUMBER] via
     * [PhoneIdentityCanonicalizer] so raw national/formatted/alphanumeric SMS
     * senders dismiss cleanly from canonical detail screens.
     */
    fun cancelBlockedNotificationForNumber(
        context: Context,
        number: String,
        equivalentForms: Collection<String> = emptyList(),
    ) {
        val candidates =
            buildSet {
                if (number.isNotBlank()) add(number)
                equivalentForms.filterTo(this) { it.isNotBlank() }
            }
        if (candidates.isEmpty()) return
        val canonicalizer = PhoneIdentityCanonicalizer.cachedFromContext(context)
        val targetKeys =
            buildSet {
                candidates.forEach { candidate ->
                    add(candidate.trim())
                    canonicalizer.canonicalizeIdentity(candidate).takeIf { it.isNotBlank() }?.let(::add)
                }
            }
        val targetIds =
            candidates.flatMapTo(mutableSetOf()) { candidate ->
                listOf(stableId(candidate, 1), stableId(candidate, 2), notSpamRefusedNotificationId(candidate))
            }
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        try {
            val activeBlocked =
                nm.activeNotifications.filter {
                    it.id != SUMMARY_ID && it.notification.channelId == CHANNEL_BLOCKED
                }
            val matched = activeBlocked.filter { it.matchesBlockedTarget(targetIds, targetKeys, canonicalizer) }
            matched.forEach { nm.cancel(it.tag, it.id) }
            if (matched.isNotEmpty() && activeBlocked.size == matched.size) {
                clearBlockedSummaryCount()
                nm.cancel(SUMMARY_ID)
            }
        } catch (_: SecurityException) {
        }
    }

    private fun StatusBarNotification.matchesBlockedTarget(
        targetIds: Set<Int>,
        targetKeys: Set<String>,
        canonicalizer: PhoneIdentityCanonicalizer,
    ): Boolean {
        if (tag == null && id in targetIds) return true
        val postedNumber = notification.extras?.getString(EXTRA_NUMBER) ?: return false
        return postedNumber.trim() in targetKeys || canonicalizer.canonicalizeIdentity(postedNumber) in targetKeys
    }

    /** Lets a test post an alert without the 5-second rate limit left by an earlier one. */
    internal fun resetRateLimitForTest() {
        synchronized(lock) { lastNotifTime = 0L }
    }

    /**
     * [sourceName] names the chat or email app a flagged message came from. Its
     * [sender] is a name rather than a texted number, so the alert says which
     * app and opens CallShield instead of a number's screen.
     *
     * A text's flagged [links] give the alert its id: the SMS receiver and the
     * notification listener both read a text, name its sender differently, and
     * still post one alert.
     */
    fun notifyPhishingUrl(
        context: Context,
        sender: String,
        threats: String,
        links: List<String> = emptyList(),
        sourceName: String? = null,
    ) {
        val identity =
            when {
                links.isNotEmpty() -> links.distinct().sorted().joinToString("|")
                sourceName == null -> sender
                else -> "$sourceName|$sender"
            }
        val nid = stableId(identity, 50)

        val openIntent =
            PendingIntent.getActivity(
                context,
                stableId(identity, 51),
                Intent(context, MainActivity::class.java).apply {
                    if (sourceName == null) putExtra("open_number", sender)
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val (text, bigText) =
            if (sourceName == null) {
                val shown = PhoneFormatter.formatIsolated(sender)
                Pair(
                    context.getString(R.string.notif_phishing_text, shown, threats),
                    context.getString(R.string.notif_phishing_big_text, shown, threats),
                )
            } else {
                Pair(
                    context.getString(R.string.notif_phishing_app_text, sourceName, sender, threats),
                    context.getString(R.string.notif_phishing_app_big_text, sourceName, sender, threats),
                )
            }
        // The expanded alert also says what to do for someone who already tapped the link.
        val alreadyOpened = context.getString(R.string.link_opened_title) + " " + context.getString(R.string.link_opened_steps)

        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_PHISHING)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(R.string.notif_phishing_title))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(bigText + "\n\n" + alreadyOpened))
                .setContentIntent(openIntent)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)

        safeNotify(context, nid, builder)
    }

    /**
     * A message from [sender] asks the reader to dial [code], a
     * [com.sysadmindoc.callshield.data.CallForwardingCode]. CallShield isn't
     * the SMS app, so the text stays in the inbox either way. The id comes
     * from the code, so the copy the SMS receiver and the notification
     * listener both read posts one alert.
     */
    fun notifyCallForwardingCode(
        context: Context,
        sender: String,
        code: String,
    ): Boolean {
        val textedNumber = sender.none { it.isLetter() } && filterAsciiDigits(sender).length >= 7
        val shown = if (textedNumber) PhoneFormatter.formatIsolated(sender) else PhoneFormatter.isolate(sender)
        val identity = filterAsciiDigits(code)
        val openIntent =
            PendingIntent.getActivity(
                context,
                stableId(identity, CALL_FORWARDING_OPEN_SALT),
                Intent(context, MainActivity::class.java).apply {
                    if (textedNumber) putExtra("open_number", sender)
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_CALL_FORWARDING)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(R.string.notif_call_forwarding_title))
                .setContentText(context.getString(R.string.notif_call_forwarding_text, shown))
                .setStyle(
                    NotificationCompat
                        .BigTextStyle()
                        .bigText(context.getString(R.string.notif_call_forwarding_big_text, shown, PhoneFormatter.isolate(code))),
                ).setContentIntent(openIntent)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setOnlyAlertOnce(true)
                .setAutoCancel(true)

        return safeNotify(context, stableId(identity, CALL_FORWARDING_ID_SALT), builder)
    }

    /** A one-time code arrived during or just after a call from [caller], who isn't a contact ("" when hidden). */
    fun notifyCodeDuringCall(
        context: Context,
        caller: String,
    ): Boolean {
        val shown = shownUnknownCaller(context, caller)
        val openIntent =
            PendingIntent.getActivity(
                context,
                stableId(caller, CODE_DURING_CALL_OPEN_SALT),
                Intent(context, MainActivity::class.java).apply {
                    if (caller.isNotEmpty()) putExtra("open_number", caller)
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_CODE_DURING_CALL)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(R.string.notif_code_during_call_title))
                .setContentText(context.getString(R.string.notif_code_during_call_text, shown))
                .setStyle(
                    NotificationCompat
                        .BigTextStyle()
                        .bigText(context.getString(R.string.notif_code_during_call_big_text, shown)),
                ).setContentIntent(openIntent)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)

        return safeNotify(context, stableId(caller, CODE_DURING_CALL_ID_SALT), builder)
    }

    fun cancelCodeDuringCall(
        context: Context,
        caller: String,
    ) {
        NotificationManagerCompat.from(context).cancel(stableId(caller, CODE_DURING_CALL_ID_SALT))
    }

    /** Whether [notifyCodeHidden] would show anything. A post to a blocked app or channel is dropped without an error. */
    fun canShowCodeHidden(context: Context): Boolean {
        if (!CallShieldPermissions.hasNotificationPermission(context)) return false
        val manager = NotificationManagerCompat.from(context)
        if (!manager.areNotificationsEnabled()) return false
        val channel = manager.getNotificationChannel(CHANNEL_CODE_DURING_CALL) ?: return false
        return channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** Says a code's notification was taken off the screen for the rest of the call (#75), with nothing about the code or its sender. */
    fun notifyCodeHidden(context: Context): Boolean {
        val showNow =
            PendingIntent.getBroadcast(
                context,
                CODE_HIDDEN_NOTIFICATION_ID,
                Intent(context, SpamActionReceiver::class.java).setAction(ACTION_SHOW_HIDDEN_CODE),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_CODE_DURING_CALL)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(R.string.notif_code_hidden_title))
                .setContentText(context.getString(R.string.notif_code_hidden_text))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setOnlyAlertOnce(true)
                .addAction(0, context.getString(R.string.notif_code_hidden_show), showNow)
        return safeNotify(context, CODE_HIDDEN_NOTIFICATION_ID, builder)
    }

    fun cancelCodeHidden(context: Context) {
        NotificationManagerCompat.from(context).cancel(CODE_HIDDEN_NOTIFICATION_ID)
    }

    private fun shownUnknownCaller(
        context: Context,
        caller: String,
    ): String =
        if (caller.isEmpty()) {
            context.getString(R.string.notif_code_during_call_hidden_caller)
        } else {
            PhoneFormatter.formatIsolated(caller)
        }

    /**
     * [packageName], an app that lets someone else control the phone, was
     * installed during or just after a call from [caller], who isn't a contact
     * ("" when hidden). A tap opens the app's own page in the phone's settings,
     * where Uninstall is.
     */
    fun notifyRemoteControlApp(
        context: Context,
        packageName: String,
        caller: String,
    ): Boolean {
        val app = RemoteControlApps.NAMES[packageName] ?: packageName
        val shown = shownUnknownCaller(context, caller)
        val openIntent =
            PendingIntent.getActivity(
                context,
                stableId(packageName, REMOTE_CONTROL_APP_OPEN_SALT),
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_CODE_DURING_CALL)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(R.string.notif_remote_control_app_title, app))
                .setContentText(context.getString(R.string.notif_remote_control_app_text, shown))
                .setStyle(
                    NotificationCompat
                        .BigTextStyle()
                        .bigText(context.getString(R.string.notif_remote_control_app_big_text, app, shown)),
                ).setContentIntent(openIntent)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)

        return safeNotify(context, stableId(packageName, REMOTE_CONTROL_APP_ID_SALT), builder)
    }

    /** Takes down the warning about [packageName], which isn't on the phone any more. */
    fun cancelRemoteControlApp(
        context: Context,
        packageName: String,
    ) = NotificationManagerCompat.from(context).cancel(stableId(packageName, REMOTE_CONTROL_APP_ID_SALT))

    /**
     * Non-destructive warning for opted-in private messenger and email
     * notifications. The original app notification remains visible and its
     * message text is never copied into CallShield's notification.
     */
    fun notifyScreenedMessage(
        context: Context,
        sourceName: String,
        sender: String,
        confidence: Int,
        reason: String,
    ) {
        val identity = "$sourceName|$sender"
        val openIntent =
            PendingIntent.getActivity(
                context,
                stableId(identity, 71),
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val detail = reason.ifBlank { context.getString(R.string.notif_message_screening_generic_reason) }
        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_MESSAGE_SCREENING)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(R.string.notif_message_screening_title, sourceName))
                .setContentText(context.getString(R.string.notif_message_screening_text, sender, confidence))
                .setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        context.getString(
                            R.string.notif_message_screening_big_text,
                            sourceName,
                            sender,
                            confidence,
                            detail,
                        ),
                    ),
                ).setContentIntent(openIntent)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)

        safeNotify(context, stableId(identity, 70), builder)
    }

    fun notifyAfterCall(
        context: Context,
        number: String,
        callerName: String? = null,
        hideBlock: Boolean = false,
    ) {
        // Don't show for very short numbers (short codes)
        if (filterAsciiDigits(number).length < 7) return

        // Create intents for "Spam" and "Not Spam" actions. Use distinct
        // [stableId] salts (instead of `number.hashCode()` / `+ 1`) so the
        // pending-intent request codes can't collide with the IDs the
        // block notification uses for its own intents — `hashCode()` and
        // `hashCode() + 1` previously had a real chance of clashing with
        // the block path's `stableId(number, 10/20/40)` outputs.
        val spamIntent =
            Intent(context, SpamActionReceiver::class.java).apply {
                action = SpamActionReceiver.ACTION_FEEDBACK_SPAM
                putExtra(SpamActionReceiver.EXTRA_FEEDBACK_NUMBER, number)
            }
        val notSpamIntent =
            Intent(context, SpamActionReceiver::class.java).apply {
                action = SpamActionReceiver.ACTION_FEEDBACK_NOT_SPAM
                putExtra(SpamActionReceiver.EXTRA_FEEDBACK_NUMBER, number)
            }

        val spamPending =
            PendingIntent.getBroadcast(
                context,
                stableId(number, 60),
                spamIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val notSpamPending =
            PendingIntent.getBroadcast(
                context,
                stableId(number, 61),
                notSpamIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        val formatted = shownCaller(context, number, callerName)
        val openIntent =
            PendingIntent.getActivity(
                context,
                stableId(number, AFTER_CALL_OPEN_SALT),
                Intent(context, MainActivity::class.java).apply {
                    putExtra("open_number", number)
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_RATING)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(R.string.feedback_title))
                .setContentText(context.getString(R.string.feedback_text, formatted))
                .setContentIntent(openIntent)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_LOW)
        // Spam blocks the number, so Senior care's Hide block buttons leaves it off.
        if (!hideBlock) builder.addAction(0, context.getString(R.string.feedback_spam), spamPending)
        builder.addAction(0, context.getString(R.string.feedback_not_spam), notSpamPending)
        val watchReporters = SpamHeuristics.communityWatchReporterCount(context, number)
        if (watchReporters >= SpamHeuristics.COMMUNITY_WATCH_MIN_REPORTERS) {
            val label =
                context.resources.getQuantityString(R.plurals.community_watch_label, watchReporters, watchReporters)
            builder
                .setContentText(label)
                .setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        label + "\n" + context.getString(R.string.feedback_text, formatted),
                    ),
                )
        }

        // Distinct notification ID via [feedbackNotificationId] (salt 62) —
        // avoids the previous `number.hashCode() + 10_000` scheme, which
        // produced IDs that could collide with blocked-notification IDs from a
        // different number whose `hashCode()` differed by ~10 000. The action
        // receiver cancels this same ID when the user taps Spam/Not-Spam.
        safeNotify(context, feedbackNotificationId(number), builder)
    }

    fun showSyncProgress(context: Context) {
        val openIntent =
            PendingIntent.getActivity(
                context,
                SYNC_NOTIFICATION_ID,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val fallback =
            NotificationCompat
                .Builder(context, CHANNEL_SYNC)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(R.string.notif_sync_title))
                .setContentText(context.getString(R.string.notif_sync_text))
                .setContentIntent(openIntent)
                .setProgress(0, 0, true)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .build()
        val notification =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA) {
                applyProgressStyle(context, fallback)
            } else {
                fallback
            }
        safeNotify(context, SYNC_NOTIFICATION_ID, notification)
    }

    fun hideSyncProgress(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.cancel(SYNC_NOTIFICATION_ID)
    }

    @RequiresApi(Build.VERSION_CODES.BAKLAVA)
    private fun applyProgressStyle(
        context: Context,
        fallback: Notification,
    ): Notification {
        val segment =
            Notification.ProgressStyle
                .Segment(PROGRESS_TOTAL)
                .setColor(context.getColor(android.R.color.holo_blue_light))
        val style =
            Notification
                .ProgressStyle()
                .setProgressIndeterminate(true)
                .setProgressSegments(listOf(segment))
                .setProgressTrackerIcon(Icon.createWithResource(context, android.R.drawable.stat_sys_download))
        return Notification.Builder
            .recoverBuilder(context, fallback)
            .setStyle(style)
            .build()
    }

    fun notifyRepeatedUrgentAllowed(
        context: Context,
        number: String,
        hideBlock: Boolean = false,
    ) {
        val digits = filterAsciiDigitsLast(number, 10)
        if (digits.length < 7) return
        if (!repeatedUrgentNoticeGate.shouldShow("repeated_urgent:$digits")) return

        val nid = stableId(number, 70)
        val formatted = PhoneFormatter.formatIsolated(number)
        val openIntent =
            PendingIntent.getActivity(
                context,
                stableId(number, 71),
                Intent(context, MainActivity::class.java).apply {
                    putExtra("open_number", number)
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val blockIntent =
            PendingIntent.getBroadcast(
                context,
                stableId(number, 72),
                Intent(context, SpamActionReceiver::class.java).apply {
                    action = ACTION_BLOCK
                    putExtra(EXTRA_NUMBER, number)
                    putExtra(EXTRA_NOTIF_ID, nid)
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        val safeIntent =
            PendingIntent.getBroadcast(
                context,
                stableId(number, 73),
                Intent(context, SpamActionReceiver::class.java).apply {
                    action = ACTION_SAFE
                    putExtra(EXTRA_NUMBER, number)
                    putExtra(EXTRA_NOTIF_ID, nid)
                },
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_ALLOWED)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(R.string.notif_repeated_urgent_title))
                .setContentText(context.getString(R.string.notif_repeated_urgent_text, formatted))
                .setStyle(
                    NotificationCompat.BigTextStyle().bigText(
                        context.getString(R.string.notif_repeated_urgent_big_text, formatted),
                    ),
                ).setContentIntent(openIntent)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
        if (!hideBlock) {
            builder.addAction(android.R.drawable.ic_menu_close_clear_cancel, context.getString(R.string.notif_action_block_forever), blockIntent)
        }
        builder.addAction(android.R.drawable.ic_menu_save, context.getString(R.string.notif_repeated_urgent_action_safe), safeIntent)

        safeNotify(context, nid, builder)
    }

    fun showPersistentStatus(
        context: Context,
        active: Boolean,
    ) {
        if (!active) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(STATUS_ID)
            return
        }
        val openIntent =
            PendingIntent.getActivity(
                context,
                0,
                Intent(context, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE,
            )
        val builder =
            NotificationCompat
                .Builder(context, CHANNEL_STATUS)
                .setSmallIcon(R.drawable.ic_launcher_monochrome)
                .setContentTitle(context.getString(R.string.notif_status_title))
                .setContentText(context.getString(R.string.notif_status_text))
                .setContentIntent(openIntent)
                .setOngoing(true)
                .setSilent(true)
        safeNotify(context, STATUS_ID, builder)
    }
}
