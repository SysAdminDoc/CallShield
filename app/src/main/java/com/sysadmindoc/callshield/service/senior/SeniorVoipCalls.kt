package com.sysadmindoc.callshield.service.senior

import android.app.Notification
import android.app.Person
import android.os.Build
import android.service.notification.StatusBarNotification
import com.sysadmindoc.callshield.data.TelegramPackage

/**
 * Tells a WhatsApp, Telegram or Signal call that's ringing apart from one
 * that's under way, from the notification the app posts for it.
 *
 * Android 12's CallStyle says which it is in EXTRA_CALL_TYPE. Telegram posts
 * its own ids (202 while ringing, 201 during the call). Older notifications
 * without either are a ringing call when they're a call (category or call
 * style) with a full-screen intent, the incoming-call screen; a call under way
 * has none.
 */
internal object SeniorVoipCalls {
    const val WHATSAPP = "com.whatsapp"
    const val WHATSAPP_BUSINESS = "com.whatsapp.w4b"
    const val TELEGRAM = TelegramPackage.NAME
    const val SIGNAL = "org.thoughtcrime.securesms"
    val APPS = setOf(WHATSAPP, WHATSAPP_BUSINESS, TELEGRAM, SIGNAL)

    // Notification.EXTRA_CALL_TYPE and its values (API 31), spelled out so older phones read them too.
    const val EXTRA_CALL_TYPE = "android.callType"
    const val CALL_TYPE_INCOMING = 1
    private const val CALL_STYLE_TEMPLATE = "android.app.Notification\$CallStyle"
    private const val CALL_CATEGORY = "call"
    const val TELEGRAM_RINGING_ID = 202
    const val TELEGRAM_ONGOING_ID = 201

    /** Whether calls in [packageName] are read, under either of Telegram's package names. */
    fun covers(packageName: String): Boolean = TelegramPackage.catalogName(packageName) in APPS

    @Suppress("LongParameterList")
    fun isRinging(
        packageName: String,
        category: String?,
        template: String?,
        notificationId: Int,
        callType: Int,
        hasFullScreenIntent: Boolean,
    ): Boolean {
        if (!covers(packageName)) return false
        if (callType != 0) return callType == CALL_TYPE_INCOMING
        val isTelegram = TelegramPackage.catalogName(packageName) == TELEGRAM
        if (isTelegram && (notificationId == TELEGRAM_RINGING_ID || notificationId == TELEGRAM_ONGOING_ID)) {
            return notificationId == TELEGRAM_RINGING_ID
        }
        val isCall = category == CALL_CATEGORY || template == CALL_STYLE_TEMPLATE
        return isCall && hasFullScreenIntent
    }

    fun isRinging(sbn: StatusBarNotification): Boolean {
        if (!covers(sbn.packageName)) return false
        val notification = sbn.notification ?: return false
        val extras = notification.extras
        return isRinging(
            packageName = sbn.packageName,
            category = notification.category,
            template = extras?.getString(Notification.EXTRA_TEMPLATE),
            notificationId = sbn.id,
            callType = extras?.getInt(EXTRA_CALL_TYPE, 0) ?: 0,
            hasFullScreenIntent = notification.fullScreenIntent != null,
        )
    }

    /** The caller's name as the app shows it: the call style's person, else the title. */
    fun callerName(sbn: StatusBarNotification): String? {
        val extras = sbn.notification?.extras ?: return null
        val person =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    extras.getParcelable(Notification.EXTRA_CALL_PERSON, Person::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    extras.getParcelable(Notification.EXTRA_CALL_PERSON)
                }
            } else {
                null
            }
        return person?.name?.toString()?.takeIf { it.isNotBlank() }
            ?: extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.takeIf { it.isNotBlank() }
    }
}
