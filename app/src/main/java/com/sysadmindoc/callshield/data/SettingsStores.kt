package com.sysadmindoc.callshield.data

import android.content.Context
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStoreFile
import com.sysadmindoc.callshield.data.SettingsKeeper.Loss
import com.sysadmindoc.callshield.data.repository.KeepShownThemeOnUpgrade
import com.sysadmindoc.callshield.service.NotificationHelper
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * CallShield's two settings files, each with a [SettingsKeeper] that brings its
 * contents back if the file is damaged: [settings], and [privateSettings], which
 * backups leave out because it holds the Settings PIN's hash and the report outbox.
 */
internal class SettingsStores(
    private val context: Context,
    private val scope: CoroutineScope,
    settleMillis: Long = SettingsKeeper.SETTLE_MS,
) {
    private val copies = File(context.noBackupFilesDir, "settings-copies")
    private val keeper =
        SettingsKeeper(
            file = context.preferencesDataStoreFile("callshield_prefs"),
            folder = copies,
            alwaysSet = SpamRepository.KEY_THEME_DEFAULT_SETTLED,
            syncState = SYNC_STATE,
            settleMillis = settleMillis,
        )
    private val privateKeeper =
        SettingsKeeper(
            file = File(context.noBackupFilesDir, "datastore/callshield_private_prefs.preferences_pb"),
            folder = copies,
            alwaysSet = SpamRepository.KEY_PROTECTION_ROLE_EVER_HELD,
            settleMillis = settleMillis,
        )

    val settings: DataStore<Preferences> = open(keeper, listOf(KeepShownThemeOnUpgrade { SpamRepository.lastShownTheme(context) }))
    val privateSettings: DataStore<Preferences> = open(privateKeeper)

    private fun open(
        keeper: SettingsKeeper,
        migrations: List<DataMigration<Preferences>> = emptyList(),
    ): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            corruptionHandler = keeper.corruptionHandler,
            migrations = listOf(keeper.lostSettings) + migrations,
            scope = scope,
            produceFile = { keeper.file.also { it.parentFile?.mkdirs() } },
        )

    /**
     * Tells the user about a damaged file, then keeps the copies up to date for
     * as long as the app runs. Needs the notification channels.
     */
    suspend fun keepCopies() =
        coroutineScope {
            // A damaged file is found by its first read. One that can't be read
            // at all has nothing to report and nothing to copy.
            listOf(settings, privateSettings).forEach { store -> store.data.catch { }.firstOrNull() }
            reportLoss()
            launch { keeper.followChanges(settings.data) }
            launch { privateKeeper.followChanges(privateSettings.data) }
        }

    /** Without permission to notify, the notes stay for a later start. */
    private fun reportLoss() {
        val loss = keeper.untoldLoss()
        val privateLoss = privateKeeper.untoldLoss()
        if (loss == null && privateLoss == null) return
        if (NotificationHelper.notifySettingsDamage(context, settingsReset = loss == Loss.RESET, pinReset = privateLoss == Loss.RESET)) {
            keeper.forgetLoss()
            privateKeeper.forgetLoss()
        }
    }

    companion object {
        private val opened = ConcurrentHashMap<String, SettingsStores>()

        /** The app's own stores. DataStore allows one per file, so a process opens each only once. */
        fun get(context: Context): SettingsStores {
            val appContext = context.applicationContext
            return opened.computeIfAbsent(appContext.noBackupFilesDir.absolutePath) {
                SettingsStores(appContext, CoroutineScope(SupervisorJob() + Dispatchers.IO))
            }
        }

        /** What the feeds, checks and counters write by themselves, some of it every half hour. Not settings. */
        private val SYNC_STATE: Set<Preferences.Key<*>> =
            with(SpamRepository) {
                setOf(
                    KEY_LAST_SYNC,
                    KEY_LAST_SYNC_SOURCE,
                    KEY_LAST_SHA,
                    KEY_LAST_SHARD_HASHES,
                    KEY_LAST_MANIFEST_DIGEST,
                    KEY_DB_VERSION,
                    KEY_DB_UPDATED,
                    KEY_HOT_DATA_LAST_GOOD,
                    KEY_HOT_DATA_UNAVAILABLE,
                    KEY_HOT_DATA_UNREACHABLE,
                    KEY_HOT_DATA_CLEARED,
                    KEY_HOT_DATA_REFUSED,
                    KEY_HOT_DATA_GENERATED_AT,
                    KEY_HOT_DATA_DIGESTS,
                    KEY_TRENDING_NUMBERS,
                    KEY_TRENDING_APPLIED_AT,
                    KEY_LIST_CATALOG,
                    KEY_RELEASE_NOTICE_CODE,
                    KEY_RELEASE_NOTICE_NAME,
                    KEY_RELEASE_NOTICE_URL,
                    KEY_RELEASE_NOTICE_SHA256,
                    KEY_APP_UPDATE_STATUS,
                    KEY_APP_UPDATE_TAG,
                    KEY_APP_UPDATE_RELEASE_URL,
                    KEY_APP_UPDATE_CHECKSUM_URL,
                    KEY_APP_UPDATE_CHECKED_AT,
                    KEY_FEED_TRUST_FAILED_AT,
                    KEY_FEED_TRUST_FAILED_VERSION,
                    KEY_FEED_TRUST_NOTICE_VERSION,
                    KEY_CNAP_SCREENED_WITH,
                    KEY_CNAP_SCREENED_WITHOUT,
                    KEY_SMS_CAPABILITY_STATE,
                    KEY_SMS_CAPABILITY_API,
                    KEY_SMS_CAPABILITY_OBSERVED_AT,
                    KEY_SMS_CAPABILITY_LATENCY,
                    KEY_NOTIFICATION_CAPABILITY_STATE,
                    KEY_NOTIFICATION_CAPABILITY_API,
                    KEY_NOTIFICATION_CAPABILITY_OBSERVED_AT,
                    KEY_NOTIFICATION_CAPABILITY_LATENCY,
                )
            }
    }
}
