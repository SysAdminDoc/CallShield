package com.sysadmindoc.callshield.service

import android.content.Context
import android.util.Log
import com.sysadmindoc.callshield.CallShieldApp
import com.sysadmindoc.callshield.data.MeetingModeRegistry
import com.sysadmindoc.callshield.data.SpamHeuristics
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.UnknownCallWindow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Keeps a one-time code off the screen while a stranger could be asking for
 * it (#75): during a call from someone the user doesn't know, or any call in
 * a messenger, which doesn't say who's on it. The notification with the code
 * is snoozed, never canceled, for [HIDE_MS] at a time, so Android brings it
 * back by itself soon after the call even if CallShield is gone by then. Only
 * its key is kept, in memory. The text never is.
 */
internal object CodeHiding {
    /** How long one snooze lasts. Short, because it's also the longest a code can stay hidden after the call. */
    const val HIDE_MS = 30_000L

    /**
     * How often a hidden notification's snooze is started over, so it doesn't
     * pop up again in the middle of the call. Android 10 can't extend a snooze:
     * there the notification comes back every [HIDE_MS] and is hidden again.
     */
    const val RENEW_MS = 10_000L

    /** Snoozing for this long brings a hidden notification back at once. Android 10 ignores it and waits out [HIDE_MS]. */
    const val BRING_BACK_MS = 1L

    const val CHECK_MS = 1_000L

    /** A messenger swaps its ringing notification for another when the call is answered, so one empty look isn't the end. */
    private const val LOOKS_UNTIL_OVER = 2
    private const val MESSENGER_CALL = "messenger"
    private const val TAG = "CodeHiding"

    private val lock = Any()

    /** The calls codes were hidden or shown during, by [callsNow]'s names. */
    private var during = emptySet<String>()

    /** The user asked to see the codes of the calls in [during]. */
    private var shown = false
    private val hiddenKeys = linkedSetOf<String>()
    private var snoozer: ((key: String, forMillis: Long) -> Unit)? = null
    private var watcher: Job? = null

    /**
     * A notification that shows a code was posted under [key]. While a risky
     * call is on it's hidden with [snooze], and CallShield's own notice says so
     * once. Returns whether it was hidden. It's left alone when that notice
     * can't be shown: a code that disappears without a word helps nobody.
     *
     * [hiddenWithIt] are the keys Android snoozes along with [key]: a group
     * summary's chats. They're renewed and brought back with it, or they'd come
     * back on their own in the middle of the call and bring the summary with them.
     */
    suspend fun onCodePosted(
        context: Context,
        key: String,
        scope: CoroutineScope = CallShieldApp.appScope,
        isTrusted: suspend (String) -> Boolean = { savedOrAllowed(context, it) },
        hiddenWithIt: Collection<String> = emptyList(),
        snooze: (key: String, forMillis: Long) -> Unit,
    ): Boolean {
        val calls = riskyCallsNow(context, isTrusted)
        synchronized(lock) {
            if (shown && calls.none { it in during }) shown = false
            val hide = calls.isNotEmpty() && !shown && NotificationHelper.canShowCodeHidden(context)
            if (!hide || !trySnooze(snooze, key, HIDE_MS)) {
                hiddenKeys.remove(key)
                return false
            }
            snoozer = snooze
            during = during + calls
            val firstTime = hiddenKeys.add(key)
            hiddenKeys.addAll(hiddenWithIt)
            if (firstTime) CodeDuringCallWarning.replaceWarning(context) { NotificationHelper.notifyCodeHidden(context) }
            watch(context, scope)
        }
        return true
    }

    /** "Show it now": brings the hidden codes back and leaves any others alone until the call is over. */
    fun showNow(
        context: Context,
        scope: CoroutineScope = CallShieldApp.appScope,
    ) {
        synchronized(lock) {
            shown = true
            during = during + callsNow(context)
            bringBack(context)
            watch(context, scope)
        }
    }

    /**
     * The listener came or went, so nothing hidden can be brought back early
     * any more. Android does that within [HIDE_MS], and a code that comes back
     * during the call is hidden again. Also takes down a notice left by a
     * process that died.
     */
    fun onListenerChanged(context: Context) {
        synchronized(lock) {
            hiddenKeys.clear()
            snoozer = null
            NotificationHelper.cancelCodeHidden(context)
        }
    }

    /** Follows the calls until they're over, then brings the codes back. Runs only under [lock]. */
    private fun watch(
        context: Context,
        scope: CoroutineScope,
    ) {
        if (watcher?.isActive == true) return
        watcher =
            scope.launch {
                var looksOver = 0
                var sinceRenewed = 0L
                while (looksOver < LOOKS_UNTIL_OVER) {
                    delay(CHECK_MS)
                    val calls = callsNow(context)
                    synchronized(lock) {
                        looksOver = if (calls.any { it in during }) 0 else looksOver + 1
                        sinceRenewed += CHECK_MS
                        if (sinceRenewed >= RENEW_MS) {
                            sinceRenewed = 0L
                            snoozer?.let { snooze -> hiddenKeys.forEach { trySnooze(snooze, it, HIDE_MS) } }
                        }
                    }
                }
                synchronized(lock) {
                    bringBack(context)
                    during = emptySet()
                    shown = false
                    watcher = null
                }
            }
    }

    private fun bringBack(context: Context) {
        snoozer?.let { snooze -> hiddenKeys.forEach { trySnooze(snooze, it, BRING_BACK_MS) } }
        hiddenKeys.clear()
        NotificationHelper.cancelCodeHidden(context)
    }

    private fun trySnooze(
        snooze: (key: String, forMillis: Long) -> Unit,
        key: String,
        forMillis: Long,
    ): Boolean =
        try {
            snooze(key, forMillis)
            true
        } catch (e: RuntimeException) {
            // Notification access was just taken away.
            Log.w(TAG, "Couldn't snooze a notification", e)
            false
        }

    /** Names for the calls under way: [phone], and one for all of the messengers', whose calls can't be told apart. */
    private fun callsNow(
        context: Context,
        phone: UnknownCallWindow.Saved? = CodeDuringCallWarning.callInProgress(context),
    ): Set<String> =
        buildSet {
            phone?.let { add("phone:${it.startedAt}") }
            if (MeetingModeRegistry.activePackages().isNotEmpty()) add(MESSENGER_CALL)
        }

    /** [callsNow] without a caller the user trusts: someone just saved or allowed is a stranger's call no more. */
    private suspend fun riskyCallsNow(
        context: Context,
        isTrusted: suspend (String) -> Boolean,
    ): Set<String> {
        val phone = CodeDuringCallWarning.callInProgress(context)
        return callsNow(context, phone?.takeUnless { it.caller.isNotEmpty() && isTrusted(it.caller) })
    }

    private suspend fun savedOrAllowed(
        context: Context,
        number: String,
    ): Boolean =
        SpamHeuristics.isInContacts(context, number) ||
            CodeDuringCallWarning.allowListed({ SpamRepository.getInstance(context) }, number)

    internal fun resetForTests() {
        synchronized(lock) {
            watcher?.cancel()
            watcher = null
            hiddenKeys.clear()
            during = emptySet()
            shown = false
            snoozer = null
        }
    }
}
