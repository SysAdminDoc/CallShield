package com.sysadmindoc.callshield.service

import android.content.Context
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.i18n.LanguageFiles
import com.sysadmindoc.callshield.service.senior.MissedCallReminders
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Android keeps a notification's text and a channel's name as they were posted,
 * so after a language change the ones that stay up for a while would go on in
 * the old language. This posts those again, without a sound. One that was swiped
 * away stays away, and a notice about something that's over keeps its text.
 */
internal object NoticeLanguage {
    private const val TAG = "NoticeLanguage"
    private const val PREFS = "notice_language"
    private const val KEY_POSTED = "posted"
    private val lock = Mutex()

    /** The language the app's text is in, and the language file it comes from when there is one. */
    fun of(context: Context): String {
        val configuration = context.resources.configuration
        val file = LanguageFiles.activeTable()?.takeIf { it.appliesTo(configuration) }
        return if (file != null) "file ${file.languageTag} ${file.applied}" else configuration.locales[0].toLanguageTag()
    }

    /** Call it when the language may have changed. Without a change it does nothing. */
    suspend fun catchUp(
        context: Context,
        repo: SpamRepository,
    ) = lock.withLock {
        val now = of(context)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val before = prefs.getString(KEY_POSTED, null)
        if (before == now) return@withLock
        // Saved on this thread. Waiting on Android's shared writer while holding the lock could keep later changes out.
        prefs.edit(commit = true) { putString(KEY_POSTED, now) }
        // Nothing to compare with yet: this start made the channels, and a first look can't tell what's old.
        if (before != null) postAgain(context, repo)
    }

    private suspend fun postAgain(
        context: Context,
        repo: SpamRepository,
    ) {
        NotificationHelper.createChannels(context)
        EmergencyAlertStatus.catchUp(context)
        val up = NotificationManagerCompat.from(context).activeNotifications.map { it.id }
        if (NotificationHelper.LOCK_SCREEN_CALL_NOTIFICATION_ID in up) LockScreenCall.refresh(context)
        if (NotificationHelper.EXPECTING_CALL_NOTIFICATION_ID in up) ExpectingCallController.restoreNotification(context, repo)
        if (NotificationHelper.PROTECTION_HEALTH_NOTIFICATION_ID in up) NotificationHelper.notifyCallScreeningRoleLost(context, quiet = true)
        if (NotificationHelper.LISTENER_LOST_NOTIFICATION_ID in up) NotificationHelper.notifyNotificationAccessLost(context, quiet = true)
        if (NotificationHelper.LOCK_SCREEN_CALL_BROKEN_NOTIFICATION_ID in up) NotificationHelper.notifyLockScreenCallBroken(context, quiet = true)
        MissedCallReminders.languageChanged(context)
        Log.i(TAG, "The language changed: channels and ${up.size} notices checked")
    }
}
