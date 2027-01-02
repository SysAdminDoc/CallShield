package com.sysadmindoc.callshield.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CallTimeLimitPolicy
import com.sysadmindoc.callshield.data.CallTimeLimitPolicy.TrustedPerson
import com.sysadmindoc.callshield.data.EmergencyNumbers
import com.sysadmindoc.callshield.data.LockScreenCallSettings
import com.sysadmindoc.callshield.data.OutgoingCallGuard
import com.sysadmindoc.callshield.data.PhoneFormatter
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import com.sysadmindoc.callshield.ui.LockScreenCallActivity

/**
 * One or two people a notification on the lock screen calls with one tap (#80),
 * for someone who can't get past a PIN or a pattern in an emergency.
 *
 * The buttons send a broadcast, which Android lets through on a locked phone;
 * an activity would ask for the PIN first. The call itself goes through Telecom
 * ([CallPlacer]), whose call screen shows over the lock screen. A tap beside
 * the buttons opens [LockScreenCallActivity], the same buttons at full size,
 * which Android may show without unlocking.
 *
 * The people are copied to device-protected storage, so the buttons also work
 * after a restart, before the phone has been unlocked once. That copy holds
 * what the lock screen already shows anyone: a name and a number.
 */
internal object LockScreenCall {
    const val ACTION_CALL = "com.sysadmindoc.callshield.LOCK_SCREEN_CALL"
    const val ACTION_RESTORE = "com.sysadmindoc.callshield.LOCK_SCREEN_CALL_RESTORE"
    const val EXTRA_NUMBER = "number"
    const val CHANNEL = "lock_screen_call"

    private const val TAG = "LockScreenCall"
    private const val PREFS = "lock_screen_call"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_PEOPLE = "people"
    private const val KEY_PLACED_NUMBER = "placed_number"
    private const val KEY_PLACED_AT = "placed_at"

    /** A second tap this soon is the same tap again: the call screen takes a moment to come up. */
    private const val REPEAT_TAP_MS = 4_000L

    /** How long after a tap a call to that person still counts as the one it placed. */
    private const val PLACED_WINDOW_MS = 60_000L

    /** The same for a call whose number the phone doesn't tell. */
    private const val UNKNOWN_NUMBER_WINDOW_MS = 15_000L

    /** From this many digits on a number is an ordinary one, whatever Android's emergency list says. */
    private const val ORDINARY_NUMBER_DIGITS = 7

    internal var clock: () -> Long = SystemClock::elapsedRealtime

    /** The settings as they are now: the copy the lock screen uses, then the notification. */
    fun apply(
        context: Context,
        settings: LockScreenCallSettings,
    ) {
        prefs(context)
            .edit()
            .putBoolean(KEY_ENABLED, settings.enabled)
            .putString(KEY_PEOPLE, LockScreenCallSettings.encode(settings.people))
            .apply()
        refresh(context)
    }

    /** The settings from the copy, readable before the phone is first unlocked. */
    fun read(context: Context): LockScreenCallSettings {
        val prefs = prefs(context)
        return LockScreenCallSettings(prefs.getBoolean(KEY_ENABLED, false), LockScreenCallSettings.decode(prefs.getString(KEY_PEOPLE, null)))
    }

    /** Shows or takes down the notification: after a start, a permission change, or a swipe. */
    fun refresh(context: Context) {
        val settings = read(context)
        val manager = NotificationManagerCompat.from(context)
        if (!settings.active) {
            LockScreenCallService.stop()
            manager.cancel(NotificationHelper.LOCK_SCREEN_CALL_NOTIFICATION_ID)
            return
        }
        if (!CallShieldPermissions.hasNotificationPermission(context)) return
        try {
            manager.notify(NotificationHelper.LOCK_SCREEN_CALL_NOTIFICATION_ID, notification(context, settings.people))
        } catch (e: SecurityException) {
            Log.w(TAG, "Couldn't show the emergency contacts", e)
            return
        }
        LockScreenCallService.start(context)
    }

    /** 911 and the like: Android lets no app call them, so the lock screen's own Emergency button has to. */
    fun needsEmergencyButton(
        context: Context,
        number: String,
    ): Boolean = number.count(Char::isDigit) < ORDINARY_NUMBER_DIGITS && EmergencyNumbers.isEmergency(context, number)

    /**
     * Calls the person with [number], if they're still one of the contacts.
     * The outgoing-call check lets it through whatever list the number is on.
     * False when Android didn't take the call.
     */
    fun call(
        context: Context,
        number: String,
    ): Boolean {
        val person = read(context).takeIf { it.enabled }?.people?.firstOrNull { it.number == number } ?: return false
        val now = clock()
        if (startedWithin(context, person.number, now, REPEAT_TAP_MS)) return true
        val identity = PhoneIdentityCanonicalizer.cachedFromContext(context)
        OutgoingCallGuard.allow(OutgoingCallGuard.bypassKey(identity.canonicalizePhone(person.number), identity.homeRegionIso), now)
        val prefs = prefs(context)
        prefs
            .edit()
            .putString(KEY_PLACED_NUMBER, person.number)
            .putLong(KEY_PLACED_AT, now)
            .apply()
        val limit = CallTimeLimit.onEmergencyContactCalling(context)
        if (CallPlacer.place(context, person.number)) return true
        limit?.let { CallTimeLimit.onEmergencyContactNotCalled(context, it) }
        prefs
            .edit()
            .remove(KEY_PLACED_NUMBER)
            .remove(KEY_PLACED_AT)
            .apply()
        return false
    }

    /**
     * Whether the call with [number], going on or being placed now, came from
     * here. Nothing CallShield does hangs up such a call: neither the call time
     * limit nor the limit on calls nobody answers. [number] is blank when the
     * phone doesn't tell it.
     */
    fun placed(
        context: Context,
        number: String,
    ): Boolean = startedWithin(context, number, clock(), if (number.isBlank()) UNKNOWN_NUMBER_WINDOW_MS else PLACED_WINDOW_MS)

    private fun startedWithin(
        context: Context,
        number: String,
        now: Long,
        window: Long,
    ): Boolean {
        val prefs = prefs(context)
        val to = prefs.getString(KEY_PLACED_NUMBER, null) ?: return false
        // The clock starts over with the phone, so a time still to come is from before that.
        if (now - prefs.getLong(KEY_PLACED_AT, 0L) !in 0 until window) return false
        return number.isBlank() || CallTimeLimitPolicy.sameNumber(to, number, PhoneIdentityCanonicalizer.cachedHomeRegions(context))
    }

    /** Only the channel's own importance keeps it off "silent" notifications, which many phones leave off the lock screen. */
    private fun createChannel(context: Context) {
        context.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.settings_lock_screen_call), NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = context.getString(R.string.notif_channel_lock_screen_call_desc)
                lockscreenVisibility = NotificationCompat.VISIBILITY_PUBLIC
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            },
        )
    }

    /** The one [LockScreenCallService] holds and the one posted without it are the same. */
    internal fun notification(
        context: Context,
        people: List<TrustedPerson>,
    ): Notification {
        createChannel(context)
        val title = context.getString(R.string.lock_screen_call_title)
        val open =
            PendingIntent.getActivity(
                context,
                0,
                Intent(context, LockScreenCallActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
        return NotificationCompat
            .Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_launcher_monochrome)
            .setContentTitle(title)
            .setContentText(people.joinToString { it.label })
            .setSubText(title)
            // The buttons are in the notification's own row, because a lock screen
            // shows actions only once the notification is pulled open.
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(buttons(context, R.layout.notification_lock_screen_call, people))
            .setCustomBigContentView(buttons(context, R.layout.notification_lock_screen_call_big, people))
            .setContentIntent(open)
            // Android 14 and later let an ongoing notification be swiped away.
            .setDeleteIntent(broadcast(context, people.size, Intent(ACTION_RESTORE)))
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setLocalOnly(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            // Android folds an app's fourth notification and the rest into one row, and the buttons
            // with them. It leaves out one that has a group already.
            .setGroup(CHANNEL)
            // The color is what puts the service's notification above the others on the lock screen.
            .setColorized(true)
            .setColor(ContextCompat.getColor(context, R.color.lock_screen_call_background))
            .build()
    }

    private fun buttons(
        context: Context,
        layout: Int,
        people: List<TrustedPerson>,
    ): RemoteViews =
        RemoteViews(context.packageName, layout).apply {
            val canCall = CallPlacer.canPlace(context)
            listOf(R.id.lock_screen_call_first, R.id.lock_screen_call_second).forEachIndexed { index, view ->
                val person = people.getOrNull(index)
                if (person == null) {
                    setViewVisibility(view, View.GONE)
                    return@forEachIndexed
                }
                if (needsEmergencyButton(context, person.number)) {
                    // Saved before such a number was refused. With no tap of its own, the notification's opens
                    // the full-size screen, which says what to use instead.
                    setTextViewText(view, shownName(person))
                    setContentDescription(view, emergencyNote(context, person.number))
                    return@forEachIndexed
                }
                setTextViewText(view, label(context, person))
                setContentDescription(view, label(context, person))
                // Without the Phone permission Android asks for the unlock, then opens the dialer with the number.
                val tap = if (canCall) broadcast(context, index, Intent(ACTION_CALL).putExtra(EXTRA_NUMBER, person.number)) else dialer(context, index, person)
                setOnClickPendingIntent(view, tap)
            }
        }

    /** "Call Anna", or the number written out for someone with no name. */
    fun label(
        context: Context,
        person: TrustedPerson,
    ): String = context.getString(R.string.lock_screen_call_button, shownName(person))

    private fun shownName(person: TrustedPerson): String = person.name.ifBlank { PhoneFormatter.formatIsolated(person.number) }

    /** What to do instead of calling a number [needsEmergencyButton] is true for. */
    fun emergencyNote(
        context: Context,
        number: String,
    ): String = context.getString(R.string.lock_screen_call_emergency_number, PhoneFormatter.formatIsolated(number))

    private fun dialer(
        context: Context,
        request: Int,
        person: TrustedPerson,
    ): PendingIntent =
        PendingIntent.getActivity(
            context,
            request,
            Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", person.number, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun broadcast(
        context: Context,
        request: Int,
        intent: Intent,
    ): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            request,
            intent.setClass(context, LockScreenCallReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

    private fun prefs(context: Context) =
        context.applicationContext
            .createDeviceProtectedStorageContext()
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
