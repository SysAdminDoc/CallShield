package com.sysadmindoc.callshield.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.sysadmindoc.callshield.data.RemoteControlApps
import com.sysadmindoc.callshield.data.SpamHeuristics
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.UnknownCallWindow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException

/**
 * Warns when an app that lets someone else control the phone ([RemoteControlApps])
 * is installed during a call from someone the user doesn't know, or in the 10
 * minutes after it. "Tech support" and "bank" callers ask for exactly that.
 * Each app gets one warning per call.
 *
 * A receiver for new apps is registered only while such a call counts. Android
 * holds its broadcasts back while CallShield is frozen in the background and
 * drops the receiver with the process, so [RemoteControlAppCheckWorker] looks
 * too: every minute of the call and once as the 10 minutes run out. That look
 * goes by when each app was first installed, so an app that was there before
 * the call, or one that only updated, is never warned about.
 *
 * Removing the app takes its warning down ([RemoteControlAppRemovedReceiver]),
 * and putting it back during the same call warns again.
 */
internal object RemoteControlAppWarning {
    private const val TAG = "RemoteControlAppWarning"
    private const val WORK_NAME = "callshield_remote_control_app_check"
    private const val PREFS = "remote_control_app"
    private const val KEY_CALL = "call_started_at"
    private const val KEY_WARNED = "warned"

    /** How often the worker looks while the call goes on, when nothing says how long it will take. */
    internal const val RECHECK_MS = 60_000L

    /** The window counts up to and including its last millisecond, so the last look runs just after. */
    private const val CLOSE_MARGIN_MS = 1_000L

    /** The call being watched, known by when it started, and the apps already warned about. No number is kept. */
    private data class Watched(
        val callStartedAt: Long,
        val warned: Set<String> = emptySet(),
    )

    private val mutex = Mutex()
    private var watched: Watched? = null
    private var arrivals: BroadcastReceiver? = null

    internal var scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    internal var readEnabled: suspend (Context) -> Boolean = ::enabledInSettings
    internal var isKnownCaller: suspend (Context, String) -> Boolean = ::contactOrTrusted

    /** An unknown call just opened [window], in place of [replaced] when an earlier one still counted. */
    fun callStarted(
        context: Context,
        window: UnknownCallWindow = UnknownCallWindow.shared,
        replaced: UnknownCallWindow.Span? = null,
    ) = inBackground {
        // The earlier call's closing look won't come now, so this is it.
        if (replaced != null) mutex.withLock { if (readEnabled(context) && watching(context, replaced)) warnAbout(context, replaced) }
        look(context, window)?.let { schedule(context, it, ExistingWorkPolicy.REPLACE) }
    }

    /** The call [window] was watching has ended, so the last look can be given its time. */
    fun callEnded(
        context: Context,
        window: UnknownCallWindow = UnknownCallWindow.shared,
    ) = inBackground {
        look(context, window)?.let { schedule(context, it, ExistingWorkPolicy.REPLACE) }
    }

    /**
     * Warns about any listed app that arrived since the call began. Returns how
     * long until the next look, or null once the call no longer counts.
     */
    suspend fun look(
        context: Context,
        window: UnknownCallWindow = UnknownCallWindow.shared,
    ): Long? =
        mutex.withLock {
            val call = CodeDuringCallWarning.lastCall(context, window)
            if (call == null || !readEnabled(context)) {
                stop(context)
                return@withLock null
            }
            val open = call.closesIn >= 0
            if (open) {
                if (!watching(context, call)) watch(context, Watched(call.startedAt))
                listen(context, window)
            }
            if (watching(context, call)) warnAbout(context, call)
            when {
                !open -> {
                    stop(context)
                    null
                }

                call.ended -> {
                    call.closesIn + CLOSE_MARGIN_MS
                }

                else -> {
                    RECHECK_MS
                }
            }
        }

    /** [packageName] is gone from the phone, so there's nothing left to remove. [done] runs at the end, whatever happens. */
    fun appRemoved(
        context: Context,
        packageName: String,
        done: () -> Unit = {},
    ) = inBackground {
        try {
            NotificationHelper.cancelRemoteControlApp(context, packageName)
            mutex.withLock {
                val now = watched ?: readStored(context)
                if (now != null && packageName in now.warned) watch(context, now.copy(warned = now.warned - packageName))
            }
        } finally {
            done()
        }
    }

    internal fun schedule(
        context: Context,
        delayMs: Long,
        policy: ExistingWorkPolicy,
    ) {
        WorkManager.getInstance(context).enqueueUniqueWork(
            WORK_NAME,
            policy,
            OneTimeWorkRequestBuilder<RemoteControlAppCheckWorker>()
                .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                .build(),
        )
    }

    private suspend fun warnAbout(
        context: Context,
        call: UnknownCallWindow.Span,
    ) {
        val warned = watched?.warned.orEmpty()
        val arrived =
            RemoteControlApps.NAMES.keys.filter { it !in warned && firstInstalledAt(context, it) in call.startedAt..call.closesAt }
        // Known callers are checked again here: the user may have saved this one during the call.
        if (arrived.isEmpty() || (call.caller.isNotEmpty() && isKnownCaller(context, call.caller))) return
        // Taken before posting, so a second look at the same app can't warn twice.
        watch(context, Watched(call.startedAt, warned + arrived))
        arrived.forEach { NotificationHelper.notifyRemoteControlApp(context, it, call.caller) }
    }

    /** When [packageName] was first installed, or null when it isn't. An update keeps the first date. */
    private fun firstInstalledAt(
        context: Context,
        packageName: String,
    ): Long? =
        try {
            context.packageManager.getPackageInfo(packageName, 0).firstInstallTime
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }

    private fun listen(
        context: Context,
        window: UnknownCallWindow,
    ) {
        if (arrivals != null) return
        val receiver = Arrivals(window)
        val added = IntentFilter(Intent.ACTION_PACKAGE_ADDED).apply { addDataScheme("package") }
        ContextCompat.registerReceiver(context.applicationContext, receiver, added, ContextCompat.RECEIVER_NOT_EXPORTED)
        arrivals = receiver
    }

    private fun stop(context: Context) {
        letGo(context)
        stored(context) { clear() }
    }

    private fun letGo(context: Context) {
        arrivals?.let { context.applicationContext.unregisterReceiver(it) }
        arrivals = null
        watched = null
    }

    /** Whether [call] is the one being watched, by this process or one that has died since. */
    private fun watching(
        context: Context,
        call: UnknownCallWindow.Span,
    ): Boolean {
        if (watched == null) watched = readStored(context)
        return watched?.callStartedAt == call.startedAt
    }

    private fun watch(
        context: Context,
        now: Watched,
    ) {
        watched = now
        stored(context) { putLong(KEY_CALL, now.callStartedAt).putStringSet(KEY_WARNED, now.warned) }
    }

    private fun readStored(context: Context): Watched? =
        try {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (KEY_CALL in prefs) Watched(prefs.getLong(KEY_CALL, 0L), prefs.getStringSet(KEY_WARNED, null).orEmpty().toSet()) else null
        } catch (e: IllegalStateException) {
            // Before the first unlock there's no app storage; the call is watched from memory.
            Log.w(TAG, "Couldn't read the watched call", e)
            null
        }

    private fun stored(
        context: Context,
        change: SharedPreferences.Editor.() -> Unit,
    ) {
        try {
            context
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit()
                .apply(change)
                .apply()
        } catch (e: IllegalStateException) {
            Log.w(TAG, "Couldn't save the watched call", e)
        }
    }

    private suspend fun enabledInSettings(context: Context): Boolean = SpamRepository.getInstance(context).readPrefsSnapshot()[SpamRepository.KEY_REMOTE_CONTROL_APP_WARNING] ?: true

    private suspend fun contactOrTrusted(
        context: Context,
        caller: String,
    ): Boolean =
        SpamHeuristics.isInContacts(context, caller) ||
            CodeDuringCallWarning.allowListed({ SpamRepository.getInstance(context) }, caller)

    /** Nothing here may end the process: a call is on, and screening runs in it. */
    private fun inBackground(block: suspend () -> Unit) =
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't look for remote-control apps", e)
            }
        }

    /** What a dead process leaves behind: no receiver and nothing in memory, only what's stored. */
    internal fun forgetForTests(context: Context) = letGo(context)

    /** Also ends what an earlier test left going. Its receiver went away with that test's application. */
    internal suspend fun resetForTests(context: Context) {
        scope.coroutineContext.job.cancelAndJoin()
        arrivals = null
        watched = null
        stored(context) { clear() }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        readEnabled = ::enabledInSettings
        isKnownCaller = ::contactOrTrusted
    }

    private class Arrivals(
        private val window: UnknownCallWindow,
    ) : BroadcastReceiver() {
        override fun onReceive(
            context: Context,
            intent: Intent,
        ) {
            if (intent.data?.schemeSpecificPart !in RemoteControlApps.NAMES) return
            val pending: PendingResult? = goAsync()
            inBackground {
                try {
                    look(context.applicationContext, window)
                } finally {
                    pending?.finish()
                }
            }
        }
    }
}

/** Android tells this one about a removed app even while CallShield isn't running. */
class RemoteControlAppRemovedReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action != Intent.ACTION_PACKAGE_FULLY_REMOVED) return
        val removed = intent.data?.schemeSpecificPart?.takeIf { it in RemoteControlApps.NAMES } ?: return
        val pending: PendingResult? = goAsync()
        RemoteControlAppWarning.appRemoved(context.applicationContext, removed) { pending?.finish() }
    }
}
