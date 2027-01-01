package com.sysadmindoc.callshield.service

import android.Manifest
import android.app.Notification
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import android.telephony.TelephonyManager
import android.util.Log
import androidx.datastore.preferences.core.Preferences
import com.sysadmindoc.callshield.data.RegionRules
import com.sysadmindoc.callshield.data.SpamHeuristics
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import com.sysadmindoc.callshield.service.senior.SeniorVoipCalls
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicReference

/**
 * Blocked caller names (Settings, Region & caller-name rules).
 *
 * Android gives a screening app no name: `callerDisplayName` is null in
 * onScreenCall on Android 10 to 17. The phone app shows the name on its own
 * notification once the phone rings, so a call the checks let through with no
 * allow rule behind it waits here, and [RcsNotificationListener] passes that
 * notification on. A name that matches ends the call with [BlockedCallEnder],
 * which never touches another one.
 */
internal object CallerNameBlock {
    const val MATCH_SOURCE = "caller_name"

    /** What reading the ringing number and ending its call takes, the same three as Answer and hang up. */
    val PERMISSIONS = listOf(Manifest.permission.ANSWER_PHONE_CALLS, Manifest.permission.READ_PHONE_STATE, Manifest.permission.READ_CALL_LOG)

    private const val TAG = "CallerNameBlock"

    /** Held by the maker's own call screens. Samsung's is a separate app from the default phone app. */
    private const val IN_CALL_PERMISSION = "android.permission.CONTROL_INCALL_EXPERIENCE"

    /** Longer than a network lets a phone ring. */
    private const val RINGING_MS = 90_000L

    /** The ringing broadcast that names the number can trail the notification by a few seconds. */
    private const val END_ATTEMPTS = 40
    private const val END_RETRY_MS = 200L

    private class Waiting(
        val number: String,
        val patterns: Set<String>,
        val since: Long,
    )

    private val waiting = AtomicReference<Waiting?>()

    @Volatile private var ended: Waiting? = null

    internal var clock: () -> Long = SystemClock::elapsedRealtime
    internal var endCall: (Context, String) -> Boolean = BlockedCallEnder::afterBlock
    internal var isContact: (Context, String) -> Boolean = { context, number -> SpamHeuristics.isInContacts(context, number) }
    internal var simLookupWaits = SpamRepository.SIM_LOOKUP_WAITS

    fun ready(context: Context): Boolean = PERMISSIONS.all { CallShieldPermissions.isPermissionGranted(context, it) }

    /** A screened call is about to ring. [matchSource] names the allow rule that let it, and every one of those beats a name. */
    fun onCallLetThrough(
        number: String,
        matchSource: String,
        prefs: Preferences,
    ) {
        val patterns = prefs[SpamRepository.KEY_CNAP_BLOCK_PATTERNS].orEmpty()
        waiting.set(if (matchSource.isEmpty() && patterns.isNotEmpty()) Waiting(number, patterns, clock()) else null)
    }

    /** Whether the last call from [number] was ended here, so nothing asks about it afterwards. */
    fun hungUpOn(number: String): Boolean = ended?.let { it.number == number && clock() - it.since < RINGING_MS } == true

    fun onNotificationPosted(
        context: Context,
        sbn: StatusBarNotification,
        scope: CoroutineScope,
    ) {
        val call = waiting.get() ?: return
        if (clock() - call.since >= RINGING_MS) {
            waiting.compareAndSet(call, null)
            return
        }
        val name = ringingName(sbn) ?: return
        if (!RegionRules.matchesPresentedName(name, call.patterns)) return
        if (!isPhoneApp(context, sbn.packageName) || !waiting.compareAndSet(call, null)) return
        scope.launch {
            try {
                hangUp(context.applicationContext, call)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't end a call with a blocked name", e)
            }
        }
    }

    private suspend fun hangUp(
        context: Context,
        call: Waiting,
    ) {
        // With contacts not trusted they're screened like anyone, and the name shown is the one the user gave them.
        if (isContact(context, call.number)) return
        repeat(END_ATTEMPTS) {
            if (!isRinging(context)) return
            if (endCall(context, call.number)) {
                ended = call
                val repository = SpamRepository.getInstance(context)
                val loggedAt = System.currentTimeMillis()
                repository.logBlockedCall(number = call.number, matchReason = MATCH_SOURCE, timestamp = loggedAt)
                repository.awaitCallSim(loggedAt, simLookupWaits)
                return
            }
            delay(END_RETRY_MS)
        }
    }

    /** The name on a phone app's ringing call, or null for another notification or a caller shown by number. */
    private fun ringingName(sbn: StatusBarNotification): String? {
        val notification = sbn.notification ?: return null
        if (notification.category != Notification.CATEGORY_CALL) return null
        val type = notification.extras?.getInt(SeniorVoipCalls.EXTRA_CALL_TYPE, 0) ?: 0
        if (type != 0 && type != SeniorVoipCalls.CALL_TYPE_INCOMING) return null
        return SeniorVoipCalls
            .callerName(sbn)
            ?.filterNot { it.category == CharCategory.FORMAT }
            ?.takeIf { name -> name.any(Char::isLetter) }
    }

    private fun isPhoneApp(
        context: Context,
        packageName: String,
    ): Boolean =
        packageName == context.getSystemService(TelecomManager::class.java)?.defaultDialerPackage ||
            context.packageManager.checkPermission(IN_CALL_PERMISSION, packageName) == PackageManager.PERMISSION_GRANTED

    @Suppress("DEPRECATION")
    private fun isRinging(context: Context): Boolean =
        try {
            context.getSystemService(TelephonyManager::class.java)?.callState == TelephonyManager.CALL_STATE_RINGING
        } catch (_: SecurityException) {
            false
        }

    internal fun resetForTests() {
        waiting.set(null)
        ended = null
        clock = SystemClock::elapsedRealtime
        endCall = BlockedCallEnder::afterBlock
        isContact = { context, number -> SpamHeuristics.isInContacts(context, number) }
        simLookupWaits = SpamRepository.SIM_LOOKUP_WAITS
    }
}
