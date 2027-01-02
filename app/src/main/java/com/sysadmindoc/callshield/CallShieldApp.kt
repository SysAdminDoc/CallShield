package com.sysadmindoc.callshield

import android.Manifest
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.pm.PackageManager
import android.content.res.Resources
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.StrictMode
import android.os.SystemClock
import android.os.UserManager
import android.provider.BlockedNumberContract
import android.provider.ContactsContract
import android.util.Log
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import com.sysadmindoc.callshield.data.BackupRestore
import com.sysadmindoc.callshield.data.CorruptionRescue
import com.sysadmindoc.callshield.data.PrivateText
import com.sysadmindoc.callshield.data.RestoreSentinel
import com.sysadmindoc.callshield.data.SettingsStores
import com.sysadmindoc.callshield.data.SpamHeuristics
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.SystemBlockList
import com.sysadmindoc.callshield.data.areacodes.NumberGeodata
import com.sysadmindoc.callshield.data.checker.CheckerDependencies
import com.sysadmindoc.callshield.data.remote.FeedMirror
import com.sysadmindoc.callshield.data.remote.HttpClient
import com.sysadmindoc.callshield.data.remote.StrictOffline
import com.sysadmindoc.callshield.data.remote.UrlSafetyChecker
import com.sysadmindoc.callshield.di.ApplicationScope
import com.sysadmindoc.callshield.i18n.LanguageFileResourcesSlot
import com.sysadmindoc.callshield.i18n.LanguageFiles
import com.sysadmindoc.callshield.service.AppUpdateWorker
import com.sysadmindoc.callshield.service.CrashReporter
import com.sysadmindoc.callshield.service.DigestWorker
import com.sysadmindoc.callshield.service.DirectBootScreeningStore
import com.sysadmindoc.callshield.service.ExternalBlocklistRefreshWorker
import com.sysadmindoc.callshield.service.HotDataSync
import com.sysadmindoc.callshield.service.HotListSyncWorker
import com.sysadmindoc.callshield.service.LockScreenCall
import com.sysadmindoc.callshield.service.LockedCallLog
import com.sysadmindoc.callshield.service.NoticeLanguage
import com.sysadmindoc.callshield.service.NotificationHelper
import com.sysadmindoc.callshield.service.PendingBlockedCallLogWorker
import com.sysadmindoc.callshield.service.ProtectionHealthWorker
import com.sysadmindoc.callshield.service.SyncWorker
import com.sysadmindoc.callshield.service.senior.SeniorCare
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import javax.inject.Inject

@HiltAndroidApp
class CallShieldApp :
    Application(),
    Configuration.Provider {
    @Volatile
    private var contactsObserverRegistered = false

    @Volatile
    private var unlockedInitializationComplete = false

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var checkerDependencies: CheckerDependencies

    @Inject
    @ApplicationScope
    lateinit var applicationScope: CoroutineScope

    override val workManagerConfiguration: Configuration
        get() {
            return Configuration
                .Builder()
                .setWorkerFactory(workerFactory)
                .build()
        }

    private val languageFileResources = LanguageFileResourcesSlot()

    // Text read through the application context (notifications, workers, toasts)
    // gets an imported language file too.
    override fun getResources(): Resources = languageFileResources.wrap(super.getResources())

    override fun onCreate() {
        LanguageFiles.install(this)
        super.onCreate()
        if (BuildConfig.DEBUG) logImplicitUriGrants()
        appScope = applicationScope
        // Before anything that could start a request: until the collector below has a
        // value, the HTTP client reads the stored switch itself and treats a failure as on.
        StrictOffline.installReader { runBlocking { SpamRepository.readStrictOffline(this@CallShieldApp) } }
        registerActivityLifecycleCallbacks(ScreensClosedWatcher(::releaseScreenCaches))
        initializeAfterUserUnlock()
    }

    /** A language picked for the app or the phone. Notices already up would keep the old one. */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (unlockedInitializationComplete) appScope.launch { catchUpNoticeLanguage() }
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun catchUpNoticeLanguage() {
        try {
            NoticeLanguage.catchUp(this, SpamRepository.getInstance(this))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("CallShieldApp", "Failed to bring the notices to the app's language", e)
        }
    }

    /** What only the app's screens need: offline places and private names already opened. */
    private fun releaseScreenCaches() {
        NumberGeodata.trimSharedCache()
        PrivateText.clearCache()
    }

    /**
     * Releases UI and secondary lookup caches when the UI leaves the foreground or
     * the system trims background memory (including Android 18 `memory.high` cgroup
     * limits on UI-less `CallScreeningService` processes), while keeping the small
     * hot-path screening caches warm inside the 5-second call-screening budget.
     * [ScreensClosedWatcher] covers the first case on Android 18, which no longer
     * sends UI_HIDDEN while call screening keeps the process bound.
     */
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            releaseScreenCaches()
        }
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) {
            UrlSafetyChecker.clearCache()
            HttpClient.evictIdleConnections()
        }
    }

    /**
     * Android 18 stops granting a share's EXTRA_STREAM file to the receiving app
     * unless the intent carries it in ClipData (FileShareIntent does). A debug
     * build logs any intent that still leans on the old implicit grant.
     */
    private fun logImplicitUriGrants() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.CINNAMON_BUN) return
        StrictMode.setVmPolicy(
            StrictMode.VmPolicy
                .Builder()
                .detectImplicitUriPermissionGrant()
                .penaltyLog()
                .build(),
        )
    }

    internal fun initializeAfterUserUnlock() {
        if (getSystemService(UserManager::class.java)?.isUserUnlocked == false || unlockedInitializationComplete) return
        synchronized(this) {
            if (unlockedInitializationComplete) return
            val initStartedAt = SystemClock.elapsedRealtime()
            // Install the uncaught-exception handler BEFORE anything else so we
            // capture crashes even during app-startup init.
            CrashReporter.install(this)
            // Before any worker is scheduled, so one that runs at once waits for
            // the stored mirror setting instead of building its sources without it.
            FeedMirror.startLoading()
            val restoreCheckStartedAt = SystemClock.elapsedRealtime()
            val lookedForRestore = !RestoreSentinel.isClean(this)
            try {
                // A pending restore must reconcile before workers or screening
                // components can observe cross-store partial state. The sentinel
                // proves there's none without opening Room or initializing
                // BackupRestore (its reflective Moshi adapter alone took about
                // 500 ms), which together held the main thread 640 ms on every
                // start (API 29 emulator).
                if (lookedForRestore) {
                    runBlocking { BackupRestore.reconcilePendingRestore(this@CallShieldApp) }
                }
            } catch (e: Exception) {
                Log.e("CallShieldApp", "Failed to reconcile an interrupted restore", e)
            }
            try {
                // Rows saved from a damaged database that the last process
                // didn't get to put back go in before a worker or the screener
                // reads the database.
                if (CorruptionRescue.isPending(this)) {
                    runBlocking { CorruptionRescue.importPending(this@CallShieldApp) }
                    SyncWorker.syncNow(this)
                }
            } catch (e: Exception) {
                Log.e("CallShieldApp", "Failed to put back the rows saved from a corrupt database", e)
            }
            val restoreCheckMillis = SystemClock.elapsedRealtime() - restoreCheckStartedAt
            val restoreProofLeft = !lookedForRestore || RestoreSentinel.isClean(this)
            // After the restore check, so the caches hold the restored rules.
            // Boot and app updates start the process here too, so the first
            // screened call no longer loads them inside its five-second budget.
            appScope.launch {
                try {
                    SpamRepository.getInstance(this@CallShieldApp).warmScreeningCaches()
                } catch (e: Exception) {
                    Log.w("CallShieldApp", "Failed to warm the screening caches", e)
                }
            }
            NotificationHelper.createChannels(this)
            SyncWorker.schedule(this)
            HotListSyncWorker.schedule(this)
            DigestWorker.schedule(this)
            ExternalBlocklistRefreshWorker.schedule(this)
            PendingBlockedCallLogWorker.schedule(this)
            ProtectionHealthWorker.schedule(this)
            ProtectionHealthWorker.checkNow(this)
            appScope.launch {
                AppUpdateWorker.scheduleIfEnabled(this@CallShieldApp) {
                    SpamRepository.getInstance(this@CallShieldApp).appUpdateChecksEnabled.first()
                }
            }

            registerCacheInvalidationObservers()

            // Looks once at the start, in case the language changed while the app wasn't
            // running, and again when a language file comes or goes.
            appScope.launch { LanguageFiles.info.collect { catchUpNoticeLanguage() } }

            // After the channels, since a damaged settings file is reported here.
            appScope.launch {
                try {
                    SettingsStores.get(this@CallShieldApp).keepCopies()
                } catch (e: Exception) {
                    Log.w("CallShieldApp", "Failed to keep copies of the settings files", e)
                }
            }

            appScope.launch {
                try {
                    SpamRepository.getInstance(this@CallShieldApp).strictOfflineEnabled.collect { on ->
                        StrictOffline.set(on)
                        if (on) NotificationHelper.cancelNetworkNotices(this@CallShieldApp)
                    }
                } catch (e: Exception) {
                    // Back to unknown: the next request reads the stored switch again, and a failed read refuses it.
                    StrictOffline.forget()
                    Log.w("CallShieldApp", "Failed to follow the strict offline setting", e)
                }
            }

            appScope.launch {
                try {
                    SpamRepository.getInstance(this@CallShieldApp).feedMirrorUrl.collect { FeedMirror.set(it) }
                } catch (e: Exception) {
                    FeedMirror.loadFailed()
                    Log.w("CallShieldApp", "Failed to follow the feed mirror setting", e)
                }
            }

            appScope.launch {
                try {
                    SpamRepository
                        .getInstance(this@CallShieldApp)
                        .seniorCare
                        .distinctUntilChanged()
                        .collect { SeniorCare.onSettings(this@CallShieldApp, it) }
                } catch (e: Exception) {
                    Log.w("CallShieldApp", "Failed to follow the senior care settings", e)
                }
            }

            appScope.launch {
                try {
                    SpamRepository
                        .getInstance(this@CallShieldApp)
                        .lockScreenCall
                        .distinctUntilChanged()
                        .collect { LockScreenCall.apply(this@CallShieldApp, it) }
                } catch (e: Exception) {
                    Log.w("CallShieldApp", "Failed to follow the emergency contacts", e)
                }
            }

            appScope.launch {
                checkerDependencies.spamMLScorer.loadWeights(this@CallShieldApp)
            }

            appScope.launch {
                try {
                    val wantsRefresh =
                        HotDataSync.primeBundled(
                            context = this@CallShieldApp,
                            dependencies = checkerDependencies,
                        )
                    if (wantsRefresh) HotListSyncWorker.syncNow(this@CallShieldApp)
                } catch (e: Exception) {
                    Log.w("CallShieldApp", "Failed to prime bundled hot data", e)
                }
            }

            launchStartupMaintenance()
            unlockedInitializationComplete = true
            startupTimings =
                StartupTimings(
                    initMillis = SystemClock.elapsedRealtime() - initStartedAt,
                    restoreCheckMillis = restoreCheckMillis,
                    readyAtElapsedRealtime = SystemClock.elapsedRealtime(),
                    lookedForRestore = lookedForRestore,
                    restoreProofLeft = restoreProofLeft,
                ).also { Log.i("CallShieldApp", "Startup held the main thread ${it.initMillis}ms (restore check ${it.restoreCheckMillis}ms)") }
        }
    }

    private fun launchStartupMaintenance() {
        appScope.launch {
            try {
                SpamRepository.getInstance(this@CallShieldApp).cleanupOldLogs()
            } catch (e: Exception) {
                Log.w("CallShieldApp", "Failed to clean up old logs", e)
            }
        }

        appScope.launch {
            try {
                SpamRepository.getInstance(this@CallShieldApp).purgeLegacyAbstractApiKey()
            } catch (e: Exception) {
                Log.w("CallShieldApp", "Failed to purge legacy API key", e)
            }
        }

        appScope.launch {
            try {
                SpamRepository.getInstance(this@CallShieldApp).applyLatestEvidenceExpiryRule()
            } catch (e: Exception) {
                Log.w("CallShieldApp", "Failed to update stored evidence expiry", e)
            }
        }

        appScope.launch {
            try {
                LockedCallLog.moveIntoLog(this@CallShieldApp, SpamRepository.getInstance(this@CallShieldApp))
            } catch (e: Exception) {
                Log.w("CallShieldApp", "Failed to log the calls blocked before the unlock", e)
            }
        }

        // Trusted names and notes saved before they were kept encrypted get sealed once.
        appScope.launch {
            try {
                SpamRepository.getInstance(this@CallShieldApp).encryptTrustedNames()
            } catch (e: Exception) {
                Log.w("CallShieldApp", "Failed to encrypt saved trusted names", e)
            }
        }

        // A trusted number's photo or ring sound whose entry went (removed, replaced
        // by a restore, or the app closed during an Undo) is deleted here.
        appScope.launch {
            try {
                SpamRepository.getInstance(this@CallShieldApp).forgetUnusedTrustedMedia()
            } catch (e: Exception) {
                Log.w("CallShieldApp", "Failed to clear unused trusted media", e)
            }
        }

        appScope.launch {
            try {
                SpamRepository.getInstance(this@CallShieldApp).clearEndedExpectingCall(System.currentTimeMillis())
            } catch (e: Exception) {
                Log.w("CallShieldApp", "Failed to clear an ended expecting-a-call window", e)
            }
        }

        appScope.launch {
            try {
                DirectBootScreeningStore.observeAndMirror(
                    context = this@CallShieldApp,
                    repository = SpamRepository.getInstance(this@CallShieldApp),
                )
            } catch (e: Exception) {
                Log.w("CallShieldApp", "Failed to refresh direct-boot screening mirror", e)
            }
        }
    }

    private fun registerCacheInvalidationObservers() {
        val handler = Handler(Looper.getMainLooper())

        ensureContactsObserver(handler)

        try {
            contentResolver.registerContentObserver(
                BlockedNumberContract.BlockedNumbers.CONTENT_URI,
                true,
                object : ContentObserver(handler) {
                    override fun onChange(
                        selfChange: Boolean,
                        uri: Uri?,
                    ) {
                        SystemBlockList.clearCache()
                    }
                },
            )
        } catch (_: SecurityException) {
            // Not the default dialer — BlockedNumberContract may not be readable.
        }
    }

    internal fun ensureContactsObserver(handler: Handler = Handler(Looper.getMainLooper())) {
        if (!contactsObserverRegistered &&
            checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        ) {
            synchronized(this) {
                if (!contactsObserverRegistered) {
                    try {
                        contentResolver.registerContentObserver(
                            ContactsContract.AUTHORITY_URI,
                            true,
                            object : ContentObserver(handler) {
                                override fun onChange(
                                    selfChange: Boolean,
                                    uri: Uri?,
                                ) {
                                    checkerDependencies.spamHeuristics.clearContactCache()
                                }
                            },
                        )
                        contactsObserverRegistered = true
                    } catch (_: SecurityException) {
                        // Permission can be revoked between the check and registration.
                    }
                }
            }
        }
    }

    companion object {
        /**
         * Process-lifetime coroutine scope for fire-and-forget work that MUST
         * outlive the component that launched it — specifically the 10-second
         * after-call feedback notification scheduled by
         * CallShieldScreeningService, which is typically unbound by the system
         * seconds after respondToCall() returns.
         *
         * Do NOT use this for work that should be cancelled when a UI surface
         * goes away (use viewModelScope / rememberCoroutineScope for that).
         * Do NOT add long-running loops here — the scope never cancels.
         *
         * Populated in onCreate(); reads before onCreate() will crash, which
         * is intentional (they indicate an ordering bug).
         */
        lateinit var appScope: CoroutineScope
            private set

        /** What the last unlocked initialization cost, read by the cold-start test. */
        @Volatile
        internal var startupTimings: StartupTimings? = null
            private set
    }
}

/**
 * Main-thread cost of [CallShieldApp.initializeAfterUserUnlock]. The restore
 * check is part of [initMillis]; [readyAtElapsedRealtime] is when it finished.
 * [lookedForRestore] is true on the one start after an install, an update or a
 * restore that had to open Room because [RestoreSentinel] had no proof yet.
 * [restoreProofLeft] is whether the proof was there right after that check,
 * before a restore later in the process could take it away again.
 */
internal data class StartupTimings(
    val initMillis: Long,
    val restoreCheckMillis: Long,
    val readyAtElapsedRealtime: Long,
    val lookedForRestore: Boolean,
    val restoreProofLeft: Boolean,
)
