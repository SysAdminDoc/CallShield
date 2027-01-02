package com.sysadmindoc.callshield.data.repository

import android.content.Context
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CallerLabelListParser
import com.sysadmindoc.callshield.data.ExternalBlocklistFailureReason
import com.sysadmindoc.callshield.data.ExternalBlocklistParser
import com.sysadmindoc.callshield.data.ExternalBlocklistRefreshPolicy
import com.sysadmindoc.callshield.data.ExternalBlocklistValidationException
import com.sysadmindoc.callshield.data.ListCatalog
import com.sysadmindoc.callshield.data.ListStorageFullException
import com.sysadmindoc.callshield.data.ParsedCallerLabels
import com.sysadmindoc.callshield.data.ParsedExternalBlocklist
import com.sysadmindoc.callshield.data.ParsedListCatalog
import com.sysadmindoc.callshield.data.SourceEvidenceCodec
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.evidenceExpiryCorrections
import com.sysadmindoc.callshield.data.local.SpamDao
import com.sysadmindoc.callshield.data.mergeHotListNumbers
import com.sysadmindoc.callshield.data.model.CallerLabel
import com.sysadmindoc.callshield.data.model.ExternalBlocklistImportResult
import com.sysadmindoc.callshield.data.model.ExternalBlocklistPreview
import com.sysadmindoc.callshield.data.model.ExternalBlocklistRefreshOutcome
import com.sysadmindoc.callshield.data.model.ExternalBlocklistSubscription
import com.sysadmindoc.callshield.data.model.ListCatalogEntry
import com.sysadmindoc.callshield.data.model.ListNumberPlan
import com.sysadmindoc.callshield.data.model.SourceEvidenceJson
import com.sysadmindoc.callshield.data.model.SpamDatabase
import com.sysadmindoc.callshield.data.model.SpamDatabaseShard
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.data.model.SpamPrefix
import com.sysadmindoc.callshield.data.model.SpamPrefixJson
import com.sysadmindoc.callshield.data.model.SpamShardDescriptor
import com.sysadmindoc.callshield.data.model.SpamShardManifest
import com.sysadmindoc.callshield.data.remote.ExternalBlocklistDataSource
import com.sysadmindoc.callshield.data.remote.ExternalBlocklistHttpException
import com.sysadmindoc.callshield.data.remote.ExternalBlocklistRedirectException
import com.sysadmindoc.callshield.data.remote.FeedMirror
import com.sysadmindoc.callshield.data.remote.GitHubDataSource
import com.sysadmindoc.callshield.data.remote.GitHubFeedFailureReason
import com.sysadmindoc.callshield.data.remote.GitHubFeedValidationException
import com.sysadmindoc.callshield.data.remote.HttpClient
import com.sysadmindoc.callshield.data.remote.OkHttpExternalBlocklistDataSource
import com.sysadmindoc.callshield.data.remote.SpamDataSource
import com.sysadmindoc.callshield.data.remote.StrictOffline
import com.sysadmindoc.callshield.data.remote.isStrictOffline
import com.sysadmindoc.callshield.data.remote.sha256Hex
import com.sysadmindoc.callshield.data.remote.spamShardIdFor
import com.sysadmindoc.callshield.data.sanitizeDatabaseNumbers
import com.sysadmindoc.callshield.domain.model.SyncResult
import com.sysadmindoc.callshield.ui.widget.CallShieldWidget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.InterruptedIOException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

@Suppress("LargeClass", "LongParameterList", "TooManyFunctions")
class SyncRepository(
    private val context: Context,
    private val dao: SpamDao,
    private val remote: SpamDataSource,
    private val settingsRepository: SettingsRepository,
    private val normalizeNumber: (String) -> String,
    private val invalidateAllCaches: () -> Unit,
    private val runInTransaction: suspend (suspend () -> Unit) -> Unit,
    private val externalBlocklistDataSource: ExternalBlocklistDataSource = OkHttpExternalBlocklistDataSource(),
    private val clock: () -> Long = System::currentTimeMillis,
    /** The phone's own calling code (digits, no plus), whose numbers a capped YACB import keeps first. */
    private val homeCallingCode: () -> String? = { null },
) {
    private val syncMutex = Mutex()
    private val shardDownloads = ShardDownloads(File(context.cacheDir, ShardDownloads.FOLDER))

    /**
     * Runs [block] holding the lock that syncs and list refreshes, removals
     * and toggles take, for a writer outside this class that reads and writes
     * the subscribed lists too (a backup restore). [block] must not call a
     * function here that takes the lock: it isn't reentrant.
     */
    suspend fun <T> holdingSyncLock(block: suspend () -> T): T = syncMutex.withLock { block() }

    /** What the last list removal took out, held so the user can undo it. Guarded by [syncMutex]. */
    private var lastRemovedExternalBlocklist: RemovedExternalBlocklist? = null

    /**
     * @param force When true, skips the SHA check and always downloads.
     *              Used for manual sync to guarantee fresh data.
     */
    @Suppress("LongMethod", "TooGenericExceptionCaught")
    suspend fun syncFromGitHub(force: Boolean = false): SyncResult =
        withContext(Dispatchers.IO) {
            // Strict offline mode: no fetch. Said plainly, as a notice rather than a failed sync.
            if (StrictOffline.blocksRequests()) return@withContext offlineSync()
            syncMutex.withLock {
                try {
                    val currentCount = dao.getSpamCount()
                    // Resolve the remote SHA BEFORE downloading. Resolving it
                    // after meant a data commit landing mid-sync recorded a SHA
                    // the download never contained — every later non-forced
                    // sync then compared equal and reported "up to date" while
                    // local data stayed one update stale. Recording the
                    // pre-fetch SHA fails the other way: at worst the next
                    // check sees a mismatch and re-downloads, which self-heals.
                    val preFetchSha = remote.checkForUpdate().getOrNull()
                    val currentShardHashes = settingsRepository.readLastDataShardHashes()
                    if (!force) {
                        val currentSha = settingsRepository.readLastDataSha()
                        // The stored commit describes the rows only while they're here. A
                        // database rebuilt after corruption, or settings restored from a
                        // cloud backup (which leaves the database out), keeps the commit
                        // and loses the rows.
                        if (preFetchSha != null &&
                            preFetchSha == currentSha &&
                            currentShardHashes != null &&
                            dao.getCountBySource(GITHUB_SOURCE) > 0
                        ) {
                            settingsRepository.recordSyncChecked()
                            return@withContext SyncResult(
                                success = true,
                                message = context.getString(R.string.sync_database_up_to_date),
                            )
                        }
                    }

                    val manifestResult = remote.fetchSpamShardManifest()
                    recordFeedTrust(manifestResult)
                    var remoteFailure = manifestResult.exceptionOrNull()
                    if (remoteFailure == null) {
                        val shardResult =
                            applyShardedDatabase(
                                manifest = manifestResult.getOrThrow(),
                                sha = commitIdFor(preFetchSha, GitHubDataSource.SHARD_MANIFEST_PATH),
                                force = force,
                            )
                        if (shardResult.isSuccess) {
                            val (numberCount, prefixCount) = shardResult.getOrThrow()
                            return@withContext SyncResult(
                                success = true,
                                message = context.getString(R.string.sync_success_counts, numberCount, prefixCount),
                            )
                        }
                        currentCoroutineContext().ensureActive()
                        recordFeedTrust(shardResult)
                        remoteFailure = shardResult.exceptionOrNull()
                    }

                    android.util.Log.w("SyncRepository", "Spam database download failed", remoteFailure)
                    val remoteError = SyncFailureText.sentence(context, remoteFailure)
                    if (currentCount > 0) {
                        return@withContext SyncResult(
                            success = true,
                            message = context.getString(R.string.sync_remote_unavailable_existing, remoteError),
                            warning = true,
                        )
                    }

                    val bundledDatabase = loadBundledSpamDatabase()
                    if (bundledDatabase.isSuccess) {
                        val database = bundledDatabase.getOrThrow()
                        val (numberCount, prefixCount) =
                            persistSpamDatabase(
                                database = database,
                                sha = null,
                                syncSource = SpamRepository.SYNC_SOURCE_BUNDLED,
                                shardHashes = emptyMap(),
                            )
                        return@withContext SyncResult(
                            success = true,
                            message =
                                context.getString(
                                    R.string.sync_bundled_snapshot_loaded,
                                    context.resources.getQuantityString(R.plurals.sync_bundled_snapshot_numbers, numberCount, numberCount),
                                    context.resources.getQuantityString(R.plurals.sync_bundled_snapshot_prefixes, prefixCount, prefixCount),
                                ),
                            warning = true,
                        )
                    }

                    android.util.Log.w("SyncRepository", "Bundled spam database failed to load", bundledDatabase.exceptionOrNull())
                    SyncResult(
                        success = false,
                        message = context.getString(R.string.sync_failed_no_fallback, remoteError),
                        shouldRetry = SyncFailureText.shouldRetry(remoteFailure),
                    )
                } catch (e: Exception) {
                    // A caller that went away (a stopped worker, a closed screen) ends the
                    // sync cancelled. Room's CancellationException from a closed database
                    // isn't the caller's, so it's still a failed sync.
                    currentCoroutineContext().ensureActive()
                    android.util.Log.w("SyncRepository", "Spam database sync failed", e)
                    SyncResult(
                        success = false,
                        message = context.getString(R.string.sync_failed, SyncFailureText.sentence(context, e)),
                        shouldRetry = true,
                    )
                }
            }
        }

    /**
     * A sync with strict offline on: nothing is requested. Someone who turned it
     * on (or chose Stay offline during setup) before the first download would
     * otherwise have no database at all, so an empty one gets the list that came
     * with the app. Rows already here are never replaced by it.
     */
    @Suppress("TooGenericExceptionCaught")
    private suspend fun offlineSync(): SyncResult =
        syncMutex.withLock {
            val loaded =
                try {
                    if (dao.getCountBySource(GITHUB_SOURCE) > 0) {
                        null
                    } else {
                        loadBundledSpamDatabase()
                            .onFailure { android.util.Log.w("SyncRepository", "Bundled spam database failed to load", it) }
                            .getOrNull()
                            ?.let { database ->
                                persistSpamDatabase(
                                    database = database,
                                    sha = null,
                                    syncSource = SpamRepository.SYNC_SOURCE_BUNDLED,
                                    shardHashes = emptyMap(),
                                )
                            }
                    }
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    android.util.Log.w("SyncRepository", "Bundled spam database failed to load", e)
                    null
                }
            val message =
                loaded?.let { (numberCount, prefixCount) ->
                    context.getString(
                        R.string.sync_strict_offline_bundled,
                        context.resources.getQuantityString(R.plurals.sync_bundled_snapshot_numbers, numberCount, numberCount),
                        context.resources.getQuantityString(R.plurals.sync_bundled_snapshot_prefixes, prefixCount, prefixCount),
                    )
                } ?: context.getString(R.string.sync_strict_offline)
            SyncResult(success = true, message = message, warning = true, offline = true)
        }

    suspend fun replaceHotList(
        numbers: List<SpamNumber>,
        recordTrending: Boolean = true,
        appliedAt: Long = System.currentTimeMillis(),
    ) = withContext(Dispatchers.IO) {
        val hotNumbers =
            numbers
                .filter { it.number.isNotBlank() }
                .distinctBy { it.number }

        val existingByNumber =
            if (hotNumbers.isEmpty()) {
                emptyMap()
            } else {
                hotNumbers
                    .map { it.number }
                    .chunked(EXTERNAL_BLOCKLIST_LOOKUP_CHUNK_SIZE)
                    .flatMap { chunk -> dao.getNumbersByNumbers(chunk) }
                    .associateBy { it.number }
            }

        val mergedHotNumbers =
            mergeHotListNumbers(
                hotNumbers = hotNumbers,
                existingByNumber = existingByNumber,
                // appliedAt is the feed's publish time; whether a row has expired is a question for now.
                now = clock(),
            )

        // Atomic delete + insert via the DAO's @Transaction helper. A bare
        // deleteBySource()/insertNumbers() pair left a window where a
        // concurrent screening lookup (HotListSyncWorker runs every 30 min)
        // could miss a hot-list number between the two statements.
        dao.replaceBySource("hot_list", mergedHotNumbers)
        // mergeHotListNumbers keeps a database row over its hot entry, so the
        // full list is recorded separately for the STIR/SHAKEN trust allow.
        // The build-time snapshot isn't trending now, so it's never recorded.
        if (recordTrending) {
            settingsRepository.recordTrendingNumbers(hotNumbers.mapTo(HashSet()) { it.number }, appliedAt)
        }
        // Hot list entries are exact number rows. Prefix/rule caches do not change here.
    }

    /**
     * Builds up to 1.10.0 stored each downloaded row's earliest evidence expiry,
     * and a shard that hasn't changed since keeps what they stored, so this
     * rewrites those values once under [SourceEvidenceCodec.rowExpiry]. It holds
     * the sync lock so a sync can't write back rows it read before the fix.
     * Returns how many rows changed.
     */
    suspend fun applyLatestEvidenceExpiryRule(): Int =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                if (settingsRepository.isEvidenceExpiryRuleApplied()) return@withLock 0
                val numbers =
                    evidenceExpiryCorrections(
                        dao.getNumbersWithEvidenceExpiry().map { Triple(it.id, it.evidenceJson, it.evidenceExpiresAt) },
                    )
                val prefixes =
                    evidenceExpiryCorrections(
                        dao
                            .getAllPrefixesForSync()
                            .filter { it.evidenceExpiresAt != null }
                            .map { Triple(it.id, it.evidenceJson, it.evidenceExpiresAt) },
                    )
                if (numbers.isNotEmpty() || prefixes.isNotEmpty()) {
                    dao.setEvidenceExpiries(numbers, prefixes)
                    invalidateAllCaches()
                }
                settingsRepository.markEvidenceExpiryRuleApplied()
                numbers.size + prefixes.size
            }
        }

    /**
     * Fetches the signed release notice and keeps it for Home. A missing,
     * unsigned or refused file changes nothing, so the last good notice stays,
     * and so does a stored notice for a later release than the one served.
     */
    suspend fun refreshAppReleaseNotice(): Boolean =
        withContext(Dispatchers.IO) {
            val notice = remote.fetchAppReleaseNotice().getOrNull() ?: return@withContext false
            settingsRepository.saveAppReleaseNotice(notice)
        }

    private val bundledListCatalog: ParsedListCatalog? by lazy {
        GitHubDataSource
            .readBundledAsset(context, GitHubDataSource.BUNDLED_LIST_CATALOG_ASSET)
            .mapCatching(ListCatalog::parse)
            .getOrNull()
    }

    /**
     * The recommended lists: the newer of the catalog bundled in the APK and
     * the signed one the last sync downloaded, so a list added after a release
     * shows without an update and an update's catalog shows before a sync.
     */
    val listCatalog: Flow<List<ListCatalogEntry>> =
        settingsRepository.storedListCatalog
            .map { stored ->
                val downloaded = stored?.let { runCatching { ListCatalog.parse(it) }.getOrNull() }
                listOfNotNull(downloaded, bundledListCatalog).maxByOrNull { it.revision }?.entries.orEmpty()
            }.flowOn(Dispatchers.IO)

    /**
     * Fetches the signed list catalog. A missing, unsigned or refused file keeps
     * the last good one, and so does an older revision: a mirror can serve any
     * catalog that was ever signed, and a list a later one took out stays out.
     */
    suspend fun refreshListCatalog(): Boolean =
        withContext(Dispatchers.IO) {
            val body = remote.fetchListCatalogJson().getOrNull() ?: return@withContext false
            val revision = runCatching { ListCatalog.parse(body).revision }.getOrNull() ?: return@withContext false
            val stored =
                settingsRepository.storedListCatalog
                    .first()
                    ?.let { runCatching { ListCatalog.parse(it).revision }.getOrNull() }
            if (stored != null && revision <= stored) return@withContext false
            settingsRepository.saveListCatalog(body)
            true
        }

    /** Saves [url] as the feed mirror once it serves this project's signed manifest. */
    suspend fun saveFeedMirrorUrl(url: String): FeedMirrorSave {
        val normalized = FeedMirror.normalize(url) ?: return FeedMirrorSave.INVALID
        if (StrictOffline.blocksRequests()) return FeedMirrorSave.OFFLINE
        if (remote.probeMirror(normalized).isFailure) return FeedMirrorSave.UNVERIFIED
        settingsRepository.setFeedMirrorUrl(normalized)
        return FeedMirrorSave.SAVED
    }

    /** Reads the list at [url] as a blocklist, or as a caller label list for [ExternalBlocklistSubscription.KIND_LABELS]. */
    suspend fun previewExternalBlocklistSubscription(
        url: String,
        label: String = "",
        kind: String = ExternalBlocklistSubscription.KIND_BLOCKLIST,
    ): ExternalBlocklistImportResult =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                runExternalBlocklistOperation(labelList = kind == ExternalBlocklistSubscription.KIND_LABELS) {
                    val parsed = fetchAndParseTypedList(url, label, kind)
                    val preview = buildExternalBlocklistPreview(parsed)
                    ExternalBlocklistImportResult(
                        success = true,
                        message = externalPreviewMessage(preview),
                        preview = preview,
                    )
                }
            }
        }

    suspend fun applyExternalBlocklistSubscription(
        url: String,
        label: String = "",
        kind: String = ExternalBlocklistSubscription.KIND_BLOCKLIST,
    ): ExternalBlocklistImportResult =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                runExternalBlocklistOperation(labelList = kind == ExternalBlocklistSubscription.KIND_LABELS) {
                    val parsed = fetchAndParseTypedList(url, label, kind)
                    commitExternalBlocklist(parsed)
                }
            }
        }

    /**
     * Adds the caller label list in a file the user picked, named [fileName].
     * There's no link to fetch again, so it never refreshes; importing a file
     * with the same name again replaces it.
     */
    suspend fun importCallerLabelFile(
        fileName: String,
        bytes: ByteArray,
    ): ExternalBlocklistImportResult = importCallerLabelFile(fileName) { id, name -> parseLabelListBytes(bytes, id, name, url = "") }

    /** [importCallerLabelFile] for a picked file already copied to [file], read from there as a stream. */
    suspend fun importCallerLabelFile(
        fileName: String,
        file: File,
    ): ExternalBlocklistImportResult = importCallerLabelFile(fileName) { id, name -> parseLabelListFile(file, id, name, url = "") }

    private suspend fun importCallerLabelFile(
        fileName: String,
        parse: (id: String, name: String) -> ParsedExternalBlocklist,
    ): ExternalBlocklistImportResult =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                runExternalBlocklistOperation(labelList = true) {
                    val name =
                        CallerLabelListParser
                            .cleanLabel(fileName.substringBeforeLast('.').ifBlank { fileName })
                            .ifBlank { context.getString(R.string.caller_label_file_default_name) }
                    val id = fileLabelListId(name)
                    try {
                        commitExternalBlocklist(parse(id, name))
                    } catch (e: ExternalBlocklistValidationException) {
                        // A file the user picked gets a reason they can act on,
                        // not the download failure's "check the URL".
                        val shownName = CallerLabelListParser.cleanLabel(fileName).ifBlank { name }
                        ExternalBlocklistImportResult(success = false, message = callerLabelFileRefusal(shownName, e.reason))
                    }
                }
            }
        }

    /**
     * Puts a file label list's [labels] back from a backup, under the list's
     * source, with its spam-type numbers blocking again. The caller holds the
     * sync lock and runs this inside its own transaction.
     */
    internal suspend fun restoreFileLabelList(
        subscription: ExternalBlocklistSubscription,
        labels: List<CallerLabel>,
    ) {
        if (labels.isEmpty()) return
        val parsed =
            CallerLabelListParser.asSubscribedList(
                id = subscription.id,
                name = subscription.label,
                url = "",
                format = subscription.format,
                parsed = ParsedCallerLabels(labels, skippedRows = 0),
            )
        replaceCallerLabels(parsed.source, parsed.labels)
        dao.replaceBySource(parsed.source, resolveExternalBlocklistCandidates(parsed).accepted)
        invalidateAllCaches()
    }

    /** Subscribes to [entry] from the catalog, reading its rows with the list's own [ListNumberPlan]. */
    suspend fun applyCatalogListSubscription(entry: ListCatalogEntry): ExternalBlocklistImportResult =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                runExternalBlocklistOperation(labelList = entry.kind == ExternalBlocklistSubscription.KIND_LABELS) {
                    val parsed =
                        fetchAndParseExternalBlocklist(
                            entry.url,
                            entry.name,
                            entry.numberPlan,
                            entry.id,
                            entry.kind,
                            entry.minReports.coerceAtLeast(1),
                        )
                    commitExternalBlocklist(parsed)
                }
            }
        }

    /**
     * Uses only the numbers of the list [id] that have at least [minReports]
     * reports. The ones left out aren't kept on the phone, so the list is
     * downloaded again, and a failed download leaves it as it was.
     */
    suspend fun setExternalBlocklistMinReports(
        id: String,
        minReports: Int,
    ): ExternalBlocklistImportResult =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                runExternalBlocklistOperation {
                    // Never one that's off: applying it would turn it back on.
                    val subscription =
                        settingsRepository.readExternalBlocklistSubscriptions().firstOrNull { it.id == id && it.enabled }
                            ?: return@runExternalBlocklistOperation ExternalBlocklistImportResult(
                                success = false,
                                message = context.getString(R.string.external_blocklist_not_found),
                            )
                    val floor = ExternalBlocklistSubscription.minReportsChoice(minReports)
                    commitExternalBlocklist(fetchAndParseSubscription(subscription.copy(minReports = floor)))
                }
            }
        }

    suspend fun setExternalBlocklistSubscriptionEnabled(
        id: String,
        enabled: Boolean,
    ): ExternalBlocklistImportResult =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                runExternalBlocklistOperation {
                    val subscriptions = settingsRepository.readExternalBlocklistSubscriptions()
                    val subscription =
                        subscriptions.firstOrNull { it.id == id }
                            ?: return@runExternalBlocklistOperation ExternalBlocklistImportResult(
                                success = false,
                                message = context.getString(R.string.external_blocklist_not_found),
                            )
                    if (enabled && subscription.isFromFile) {
                        // Its rows went when it was switched off, and only the file has them.
                        ExternalBlocklistImportResult(
                            success = false,
                            message = context.getString(R.string.caller_label_file_import_again, subscription.label),
                        )
                    } else if (enabled) {
                        commitExternalBlocklist(fetchAndParseSubscription(subscription))
                    } else {
                        val removed = disableExternalBlocklist(subscription, subscriptions)
                        ExternalBlocklistImportResult(
                            success = true,
                            message = context.getString(R.string.external_blocklist_disabled, subscription.label, removed),
                            subscription =
                                subscription.copy(
                                    enabled = false,
                                    lastRemoved = removed,
                                    lastError = "",
                                ),
                        )
                    }
                }
            }
        }

    /**
     * Fetches every enabled subscription that is due again (see
     * [ExternalBlocklistRefreshPolicy]). Nobody reads a preview in the
     * background, so a download that comes back empty or under half the
     * list's size is not applied: the last good rows stay and the list is
     * flagged, the way a collapsed database or hot-feed publish is refused.
     */
    @Suppress("TooGenericExceptionCaught")
    suspend fun refreshDueExternalBlocklists(now: Long = System.currentTimeMillis()): List<ExternalBlocklistRefreshOutcome> =
        withContext(Dispatchers.IO) {
            // Strict offline mode: leave every list as it is. Nothing is recorded as a failed attempt.
            if (StrictOffline.blocksRequests()) return@withContext emptyList()
            syncMutex.withLock {
                settingsRepository
                    .readExternalBlocklistSubscriptions()
                    .filter { ExternalBlocklistRefreshPolicy.isDue(it, now) }
                    .map { subscription ->
                        // A storage error on one list must not skip every list after it.
                        try {
                            refreshExternalBlocklist(subscription, now)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            failExternalBlocklist(subscription, now, e)
                        }
                    }
            }
        }

    suspend fun removeExternalBlocklistSubscription(id: String): ExternalBlocklistImportResult =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                runExternalBlocklistOperation {
                    val subscriptions = settingsRepository.readExternalBlocklistSubscriptions()
                    val subscription =
                        subscriptions.firstOrNull { it.id == id }
                            ?: return@runExternalBlocklistOperation ExternalBlocklistImportResult(
                                success = false,
                                message = context.getString(R.string.external_blocklist_not_found),
                            )
                    val before = dao.getCountBySource(subscription.source)
                    // deleteBySource keeps user-blocked rows, so these are all an undo puts back.
                    val removedRows = dao.getNumbersBySource(subscription.source).filterNot { it.isUserBlocked }
                    val removedLabels = dao.getCallerLabelsBySource(subscription.source)
                    dao.deleteBySource(subscription.source)
                    dao.deleteCallerLabelsBySource(subscription.source)
                    settingsRepository.saveExternalBlocklistSubscriptions(subscriptions.filterNot { it.id == id })
                    lastRemovedExternalBlocklist =
                        RemovedExternalBlocklist(subscription, subscriptions.indexOfFirst { it.id == id }, removedRows, removedLabels)
                    invalidateAllCaches()
                    CallShieldWidget.refreshAll(context)
                    // A label list's labels are what it holds; its blocking rows are some of them.
                    val removedCount = if (subscription.isLabelList) removedLabels.size else before
                    ExternalBlocklistImportResult(
                        success = true,
                        message = context.getString(R.string.external_blocklist_removed, subscription.label, removedCount),
                        subscription = subscription.copy(enabled = false, lastRemoved = removedCount),
                    )
                }
            }
        }

    /**
     * Puts back the list [removeExternalBlocklistSubscription] last took out,
     * in its old place and with its numbers, without downloading it again. A
     * number another source has claimed since keeps that row. Only the latest
     * removal can be undone, once, and not after the same list was added again.
     */
    suspend fun undoRemoveExternalBlocklistSubscription(id: String): ExternalBlocklistImportResult =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                runExternalBlocklistOperation {
                    val removed = lastRemovedExternalBlocklist?.takeIf { it.subscription.id == id }
                    val subscriptions = settingsRepository.readExternalBlocklistSubscriptions()
                    if (removed == null || subscriptions.any { it.id == id }) {
                        return@runExternalBlocklistOperation ExternalBlocklistImportResult(
                            success = false,
                            message = context.getString(R.string.external_blocklist_undo_unavailable),
                        )
                    }
                    lastRemovedExternalBlocklist = null
                    // The list goes back before its rows: a crash in between leaves a list
                    // that refills on its next refresh, never rows that no list owns.
                    settingsRepository.saveExternalBlocklistSubscriptions(
                        subscriptions.toMutableList().apply { add(removed.position.coerceIn(0, size), removed.subscription) },
                    )
                    // A number claimed since the removal (a user block, another list, the
                    // hot list) keeps its row. Looking first and then replacing left a window
                    // in which a block, which doesn't take the sync lock, was overwritten.
                    val restoredRows =
                        dao.insertNumbersKeepingExisting(removed.rows.map { it.copy(id = 0) }).count { it != -1L }
                    insertCallerLabelsInChunks(removed.labels.map { it.copy(id = 0) })
                    val restored = if (removed.subscription.isLabelList) removed.labels.size else restoredRows
                    invalidateAllCaches()
                    CallShieldWidget.refreshAll(context)
                    ExternalBlocklistImportResult(
                        success = true,
                        message =
                            context.resources.getQuantityString(
                                R.plurals.external_blocklist_restored,
                                restored,
                                removed.subscription.label,
                                restored,
                            ),
                        subscription = removed.subscription,
                    )
                }
            }
        }

    private suspend fun applyShardedDatabase(
        manifest: SpamShardManifest,
        sha: String?,
        force: Boolean,
    ): Result<Pair<Int, Int>> =
        runCatching {
            val manifestDigest = spamShardManifestDigest(manifest)
            validateSpamShardManifestPolicy(
                previous = oldestAcceptableFeed(),
                manifest = manifest,
                digest = manifestDigest,
            )
            val previousHashes =
                if (force) {
                    emptyMap()
                } else {
                    settingsRepository.readLastDataShardHashes().orEmpty()
                }
            // Only picks which shards to fetch. A shard that empties during the
            // downloads is fetched again at the next sync.
            val storedShardIds =
                dao.getNumbersBySource(GITHUB_SOURCE).mapTo(HashSet()) { spamShardIdFor(it.number) }.also { ids ->
                    dao.getAllPrefixesForSync().mapTo(ids) { spamShardIdFor(it.prefix) }
                }
            val descriptorsById = manifest.shards.associateBy { it.id }
            // A shard whose hash matches but whose rows are all gone lost them
            // under that hash (see syncFromGitHub), so it's fetched again.
            val changedDescriptors =
                manifest.shards.filter {
                    previousHashes[it.id] != it.sha256 || (it.numbers + it.prefixes > 0 && it.id !in storedShardIds)
                }
            val changedIds = changedDescriptors.map { it.id }.toSet()
            val removedIds = previousHashes.keys - descriptorsById.keys
            shardDownloads.keepOnly(manifest.shards.mapTo(HashSet()) { it.sha256 })
            val fetchedShards = fetchShards(changedDescriptors)

            val importedPrefixes = fetchedShards.values.flatMap { shard -> sanitizeDatabasePrefixes(shard.prefixes) }
            val changed = changedIds.isNotEmpty() || removedIds.isNotEmpty()
            var numberCount = 0
            var prefixCount = 0
            // All shard bodies and hashes have been verified before this single
            // Room transaction, so a failed or interrupted shard set never exposes
            // a half-applied database. The kept rows and the user's blocks are read
            // inside it, so a block, unblock or edit made before the write lands
            // is kept instead of being written back stale.
            runInTransaction {
                val preservedUserBlocks = readPreservedUserBlocks()
                val retainedNumbers =
                    dao
                        .getNumbersBySource(GITHUB_SOURCE)
                        .filter { number ->
                            val shardId = spamShardIdFor(number.number)
                            shardId in descriptorsById && shardId !in changedIds
                        }.map { row ->
                            val block = preservedUserBlocks[row.number]
                            row.copy(isUserBlocked = block != null, expiresAt = block?.expiresAt, blockedAt = block?.blockedAt)
                        }
                val importedNumbers =
                    fetchedShards.values.flatMap { shard ->
                        sanitizeDatabaseNumbers(
                            databaseNumbers = shard.numbers,
                            normalizeNumber = normalizeNumber,
                            preservedUserBlockedNumbers = preservedUserBlocks.mapValues { it.value.expiresAt },
                            blockedAtByNumber = preservedUserBlocks.blockTimes(),
                        )
                    }
                val numbers = mergeNumbers(retainedNumbers, importedNumbers)

                val retainedPrefixes =
                    dao.getAllPrefixesForSync().filter { prefix ->
                        val shardId = spamShardIdFor(prefix.prefix)
                        shardId in descriptorsById && shardId !in changedIds
                    }
                val prefixes = mergePrefixes(retainedPrefixes, importedPrefixes)

                if (changed) dao.replaceGithubData(numbers, prefixes)
                numberCount = numbers.size
                prefixCount = prefixes.size
            }
            shardDownloads.clear()
            if (changed) {
                invalidateAllCaches()
                CallShieldWidget.refreshAll(context)
            }

            settingsRepository.recordSyncSuccess(
                sha = sha,
                syncSource = SpamRepository.SYNC_SOURCE_REMOTE,
                databaseVersion = manifest.version,
                shardHashes = manifest.shards.associate { it.id to it.sha256 },
                databaseUpdated = manifest.updated,
                manifestDigest = manifestDigest,
            )
            numberCount to prefixCount
        }

    /**
     * What a downloaded database may not be older than: the one this phone last
     * accepted. Before the first sync it's the one inside the app, since a
     * signature proves who made a database and not that it's the latest.
     */
    private suspend fun oldestAcceptableFeed(): AcceptedSpamFeedMetadata {
        val accepted = settingsRepository.readAcceptedSpamFeedMetadata()
        if (accepted.version != null) return accepted
        val bundled =
            GitHubDataSource
                .readBundledAsset(context, GitHubDataSource.BUNDLED_SHARD_MANIFEST_ASSET)
                .mapCatching { remote.parseSpamShardManifestJson(it).getOrThrow() }
                .getOrNull() ?: return accepted
        return AcceptedSpamFeedMetadata(version = bundled.version, updated = bundled.updated, manifestDigest = null)
    }

    /**
     * Every changed shard, checked against the manifest. Each one is kept as it
     * arrives, so a sync that fails near the end leaves only the missing ones
     * to download next time. One that fails doesn't stop the rest, but after a
     * few the connection is the likely cause and the sync gives up.
     */
    private suspend fun fetchShards(descriptors: List<SpamShardDescriptor>): Map<String, SpamDatabaseShard> {
        val shards = LinkedHashMap<String, SpamDatabaseShard>()
        val failures = mutableListOf<Throwable>()
        for (descriptor in descriptors) {
            val kept = shardDownloads.read(descriptor.sha256)
            val shard =
                kept?.let { body -> runCatching { parseVerifiedShard(descriptor, body) }.getOrNull() }
                    ?: runCatching { fetchAndValidateShard(descriptor) }
                        .onFailure { failures += it }
                        .getOrNull()
            currentCoroutineContext().ensureActive()
            if (shard != null) shards[descriptor.id] = shard
            if (failures.size >= MAX_SHARD_FAILURES) break
        }
        failures.firstOrNull()?.let { throw it }
        return shards
    }

    private suspend fun fetchAndValidateShard(descriptor: SpamShardDescriptor): SpamDatabaseShard {
        val body =
            remote
                .fetchSpamShardJson(path = descriptor.path)
                .getOrThrow()
        val shard = parseVerifiedShard(descriptor, body)
        shardDownloads.keep(descriptor.sha256, body)
        return shard
    }

    private fun parseVerifiedShard(
        descriptor: SpamShardDescriptor,
        body: String,
    ): SpamDatabaseShard {
        // A damaged shard has to read as one in SyncFailureText, not as an unknown error.
        fun verify(
            matches: Boolean,
            problem: String,
        ) {
            if (!matches) throw GitHubFeedValidationException(GitHubFeedFailureReason.INVALID_SCHEMA, "Spam shard ${descriptor.id} $problem")
        }
        val bytes = body.toByteArray(Charsets.UTF_8)
        verify(bytes.size.toLong() == descriptor.bytes, "byte count did not match its manifest")
        verify(sha256Hex(bytes) == descriptor.sha256, "hash did not match its manifest")
        val shard = remote.parseSpamShardJson(body).getOrThrow()
        verify(shard.shardId == descriptor.id, "declared a different payload id")
        verify(shard.numbers.size == descriptor.numbers && shard.prefixes.size == descriptor.prefixes, "row counts did not match its manifest")
        return shard
    }

    private suspend fun loadBundledSpamDatabase(): Result<SpamDatabase> {
        val shardedResult =
            runCatching {
                val manifestBody =
                    GitHubDataSource
                        .readBundledAsset(context, GitHubDataSource.BUNDLED_SHARD_MANIFEST_ASSET)
                        .getOrThrow()
                val manifest = remote.parseSpamShardManifestJson(manifestBody).getOrThrow()
                val shards =
                    manifest.shards.map { descriptor ->
                        val assetName = descriptor.path.removePrefix("data/")
                        val body =
                            GitHubDataSource
                                .readBundledAssetBytes(context, assetName)
                                .getOrThrow()
                                .toString(Charsets.UTF_8)
                        parseVerifiedShard(descriptor, body)
                    }
                SpamDatabase(
                    version = manifest.version,
                    updated = manifest.updated,
                    numbers = shards.flatMap { it.numbers },
                    prefixes = shards.flatMap { it.prefixes },
                )
            }
        if (shardedResult.isSuccess) {
            return shardedResult
        }

        // Keep the legacy bundled asset as a compatibility fallback for an
        // older APK or a test fixture that predates the shard bundle.
        val legacyAsset = GitHubDataSource.readBundledAsset(context, GitHubDataSource.BUNDLED_DATABASE_ASSET)
        if (legacyAsset.isSuccess) {
            return remote.parseSpamDatabaseJson(legacyAsset.getOrThrow())
        }
        return Result.failure(shardedResult.exceptionOrNull() ?: legacyAsset.exceptionOrNull()!!)
    }

    private suspend fun persistSpamDatabase(
        database: SpamDatabase,
        sha: String?,
        syncSource: String,
        shardHashes: Map<String, String>,
    ): Pair<Int, Int> {
        // The accepted version describes the rows only while they're here. A cloud
        // restore keeps it and leaves the database out, and so does a rebuild after
        // corruption; judged against it, the older list in the app would be refused
        // and the phone left with no numbers at all.
        val bundledIntoEmpty = syncSource == SpamRepository.SYNC_SOURCE_BUNDLED && dao.getCountBySource(GITHUB_SOURCE) == 0
        validateSpamDatabasePolicy(
            previous = if (bundledIntoEmpty) AcceptedSpamFeedMetadata.NONE else settingsRepository.readAcceptedSpamFeedMetadata(),
            database = database,
        )
        val now = System.currentTimeMillis()
        val preservedUserBlocks = readPreservedUserBlocks(now)

        val numbers =
            sanitizeDatabaseNumbers(
                databaseNumbers = database.numbers,
                normalizeNumber = normalizeNumber,
                preservedUserBlockedNumbers = preservedUserBlocks.mapValues { it.value.expiresAt },
                blockedAtByNumber = preservedUserBlocks.blockTimes(),
            )
        val prefixes = sanitizeDatabasePrefixes(database.prefixes)

        dao.replaceGithubData(numbers, prefixes)
        invalidateAllCaches()

        settingsRepository.recordSyncSuccess(
            sha = sha,
            syncSource = syncSource,
            databaseVersion = database.version,
            shardHashes = shardHashes,
            databaseUpdated = database.updated,
        )

        CallShieldWidget.refreshAll(context)
        return numbers.size to prefixes.size
    }

    private suspend fun readPreservedUserBlocks(now: Long = System.currentTimeMillis()): Map<String, SpamNumber> =
        dao
            .getUserBlockedNumbersSync()
            .mapNotNull { row ->
                val activeRow = row.activeDecision(now)
                if (activeRow?.isUserBlocked == true) activeRow.number to activeRow else null
            }.toMap()

    private fun Map<String, SpamNumber>.blockTimes(): Map<String, Long> = mapNotNull { (number, row) -> row.blockedAt?.let { number to it } }.toMap()

    private fun sanitizeDatabasePrefixes(databasePrefixes: Collection<SpamPrefixJson>): List<SpamPrefix> =
        databasePrefixes.mapNotNull { json ->
            val trimmedPrefix = json.prefix.trim()
            // PrefixChecker is a startsWith hard block at priority 6000, so a
            // malformed feed row like "+" or "+1" would block every caller.
            if (!VALID_PREFIX_REGEX.matches(trimmedPrefix)) {
                null
            } else {
                val evidence =
                    json.evidence.ifEmpty {
                        listOf(
                            SourceEvidenceJson(
                                sourceId = "github_database",
                                evidenceType = "aggregate_database",
                                license = "CallShield database terms",
                                attribution = "CallShield maintained spam database",
                                confidenceTier = "unverified",
                                parserVersion = "legacy-v1",
                            ),
                        )
                    }
                val invalidSaracrocheEvidence =
                    evidence.any { item -> item.sourceId == SARACROCHE_SOURCE_ID } &&
                        !VALID_FRENCH_REGIONAL_PREFIX_REGEX.matches(trimmedPrefix)
                if (invalidSaracrocheEvidence) {
                    null
                } else {
                    SpamPrefix(
                        prefix = trimmedPrefix,
                        type = json.type.trim().ifBlank { "unknown" },
                        description = json.description.trim(),
                        evidenceJson = SourceEvidenceCodec.encode(evidence),
                        evidenceExpiresAt = SourceEvidenceCodec.rowExpiry(evidence),
                    )
                }
            }
        }

    private fun mergeNumbers(
        retained: Collection<SpamNumber>,
        imported: Collection<SpamNumber>,
    ): List<SpamNumber> {
        val byNumber = LinkedHashMap<String, SpamNumber>()
        retained.forEach { byNumber[it.number] = it }
        imported.forEach { byNumber[it.number] = it }
        return byNumber.values.toList()
    }

    private fun mergePrefixes(
        retained: Collection<SpamPrefix>,
        imported: Collection<SpamPrefix>,
    ): List<SpamPrefix> {
        val byPrefix = LinkedHashMap<String, SpamPrefix>()
        retained.forEach { byPrefix[it.prefix] = it }
        imported.forEach { byPrefix[it.prefix] = it }
        return byPrefix.values.toList()
    }

    /** The catalog list at [url], if it is one. */
    private suspend fun catalogEntryFor(url: String): ListCatalogEntry? {
        val normalized = runCatching { ExternalBlocklistParser.validateHttpUrl(url) }.getOrNull() ?: return null
        return listCatalog.first().firstOrNull { it.url == normalized }
    }

    /** Reads a typed [url], the way the catalog reads it when it's a catalog list's link. */
    private suspend fun fetchAndParseTypedList(
        url: String,
        label: String,
        kind: String,
    ): ParsedExternalBlocklist {
        val entry = catalogEntryFor(url)
        return fetchAndParseExternalBlocklist(
            url,
            label.ifBlank { entry?.name.orEmpty() },
            entry?.numberPlan,
            entry?.id.orEmpty(),
            // The catalog knows which kind of list its own link is.
            entry?.kind ?: kind,
            floorPickedFor(url) ?: entry?.minReports?.coerceAtLeast(1) ?: 1,
        )
    }

    /** The report floor of the list at [url] if it was added before, so adding it again doesn't drop it. */
    private suspend fun floorPickedFor(url: String): Int? {
        val normalized = runCatching { ExternalBlocklistParser.validateHttpUrl(url) }.getOrNull() ?: return null
        return settingsRepository.readExternalBlocklistSubscriptions().firstOrNull { it.url == normalized }?.minReports
    }

    /**
     * Downloads [subscription] again with its number plan, or with the
     * catalog's for a catalog list that was typed in before it had one.
     */
    private suspend fun fetchAndParseSubscription(subscription: ExternalBlocklistSubscription): ParsedExternalBlocklist {
        val entry = if (subscription.numberPlan == null) catalogEntryFor(subscription.url) else null
        return fetchAndParseExternalBlocklist(
            subscription.url,
            subscription.label,
            subscription.numberPlan ?: entry?.numberPlan,
            subscription.catalogId.ifEmpty { entry?.id.orEmpty() },
            subscription.kind,
            subscription.minReports,
        )
    }

    /**
     * Downloads and reads the list at [url]. With a [numberPlan], a row written
     * the list country's national way is made international before this phone
     * canonicalizes it, which would otherwise read it as one of its own numbers.
     * A blocklist's rows with fewer than [minReports] reports are left out.
     */
    @Suppress("LongParameterList")
    private suspend fun fetchAndParseExternalBlocklist(
        url: String,
        label: String,
        numberPlan: ListNumberPlan? = null,
        catalogId: String = "",
        kind: String = ExternalBlocklistSubscription.KIND_BLOCKLIST,
        minReports: Int = 1,
    ): ParsedExternalBlocklist {
        val normalize: (String) -> String =
            if (numberPlan == null) {
                normalizeNumber
            } else {
                { raw -> normalizeNumber(numberPlan.toInternational(raw) ?: raw) }
            }
        if (kind == ExternalBlocklistSubscription.KIND_LABELS) {
            val safeUrl = ExternalBlocklistParser.validateHttpUrl(url)
            val name = label.trim().ifBlank { safeUrl.toHttpUrlOrNull()?.host.orEmpty() }
            // Saved to a file and read from there, so a YACB database of any
            // size up to the cap never sits in memory whole.
            val file = withContext(Dispatchers.IO) { File.createTempFile(LABEL_LIST_TEMP_PREFIX, ".tmp", context.cacheDir) }
            try {
                externalBlocklistDataSource.fetchToFile(safeUrl, file, MAX_LABEL_LIST_DOWNLOAD_BYTES).getOrThrow()
                return withContext(Dispatchers.IO) {
                    parseLabelListFile(file, ExternalBlocklistParser.idForUrl(safeUrl), name, safeUrl, numberPlan, catalogId, normalize)
                }
            } finally {
                file.delete()
            }
        }
        return externalBlocklistDataSource
            .fetchText(url)
            .map { body ->
                ExternalBlocklistParser
                    .parse(
                        rawUrl = url,
                        rawLabel = label,
                        body = body,
                        minReports = minReports,
                        normalizeNumber = normalize,
                    ).copy(numberPlan = numberPlan, catalogId = catalogId)
            }.getOrThrow()
    }

    private suspend fun buildExternalBlocklistPreview(parsed: ParsedExternalBlocklist): ExternalBlocklistPreview {
        val candidates = resolveExternalBlocklistCandidates(parsed)
        val labelList = parsed.kind == ExternalBlocklistSubscription.KIND_LABELS
        // What a label list adds and takes away is labels; its blocking rows are some of them.
        val currentKeys =
            if (labelList) {
                dao.getCallerLabelsBySource(parsed.source).map { it.number }.toSet()
            } else {
                dao.getNumbersBySource(parsed.source).map { ExternalBlocklistParser.canonicalNumberKey(it.number) }.toSet()
            }
        val nextKeys =
            if (labelList) {
                parsed.labels.map { it.number }.toSet()
            } else {
                candidates.accepted.map { ExternalBlocklistParser.canonicalNumberKey(it.number) }.toSet()
            }
        return ExternalBlocklistPreview(
            id = parsed.id,
            label = parsed.label,
            url = parsed.url,
            source = parsed.source,
            format = parsed.format,
            numberCount = candidates.accepted.size,
            added = (nextKeys - currentKeys).size,
            removed = (currentKeys - nextKeys).size,
            unchanged = currentKeys.intersect(nextKeys).size,
            skippedRows = parsed.skippedRows,
            blockedByOtherSources = candidates.blockedByOtherSources,
            kind = parsed.kind,
            labelCount = parsed.labels.size,
            leftOutRows = parsed.leftOutRows,
            belowFloor = parsed.belowFloor,
            minReports = parsed.minReports,
        )
    }

    private suspend fun commitExternalBlocklist(
        parsed: ParsedExternalBlocklist,
        now: Long = System.currentTimeMillis(),
    ): ExternalBlocklistImportResult {
        val preview = buildExternalBlocklistPreview(parsed)
        val candidates = resolveExternalBlocklistCandidates(parsed)
        val labelList = parsed.kind == ExternalBlocklistSubscription.KIND_LABELS
        if (labelList) replaceCallerLabels(parsed.source, parsed.labels)
        dao.replaceBySource(parsed.source, candidates.accepted)
        invalidateAllCaches()

        val subscription =
            ExternalBlocklistSubscription(
                id = parsed.id,
                label = parsed.label,
                url = parsed.url,
                enabled = true,
                lastSyncedAt = now,
                lastNumberCount = candidates.accepted.size,
                lastAdded = preview.added,
                lastRemoved = preview.removed,
                lastError = "",
                declaredRefreshHours = parsed.declaredRefreshHours,
                lastAttemptAt = now,
                numberPlan = parsed.numberPlan,
                catalogId = parsed.catalogId,
                kind = parsed.kind,
                format = if (labelList) parsed.format else "",
                lastLabelCount = parsed.labels.size,
                minReports = parsed.minReports,
                countsReports = parsed.countsReports,
                lastBelowFloor = parsed.belowFloor,
            )
        upsertExternalBlocklistSubscription(subscription)
        CallShieldWidget.refreshAll(context)
        return ExternalBlocklistImportResult(
            success = true,
            message = externalAppliedMessage(preview),
            preview = preview,
            subscription = subscription,
        )
    }

    private suspend fun resolveExternalBlocklistCandidates(parsed: ParsedExternalBlocklist): ExternalCandidateSet {
        val requestedNumbers = parsed.numbers.distinctBy { ExternalBlocklistParser.canonicalNumberKey(it.number) }
        if (requestedNumbers.isEmpty()) return ExternalCandidateSet(emptyList(), 0)
        val existingByKey =
            requestedNumbers
                .map { it.number }
                .chunked(EXTERNAL_BLOCKLIST_LOOKUP_CHUNK_SIZE)
                .flatMap { chunk -> dao.getNumbersByNumbers(chunk) }
                .associateBy { ExternalBlocklistParser.canonicalNumberKey(it.number) }
        var blockedByOtherSources = 0
        val accepted =
            requestedNumbers.mapNotNull { candidate ->
                val key = ExternalBlocklistParser.canonicalNumberKey(candidate.number)
                val existing = existingByKey[key]
                when {
                    existing == null -> {
                        candidate
                    }

                    existing.source == parsed.source -> {
                        candidate.copy(
                            id = existing.id,
                            isUserBlocked = existing.isUserBlocked,
                            // Preserve an active temporary-block expiry (mirrors
                            // the GitHub-sync and hot-list merge paths). Dropping
                            // it would silently convert a "block for N hours" into
                            // a permanent block on the next feed refresh.
                            expiresAt = existing.expiresAt,
                            blockedAt = existing.blockedAt,
                        )
                    }

                    else -> {
                        blockedByOtherSources++
                        null
                    }
                }
            }
        return ExternalCandidateSet(accepted, blockedByOtherSources)
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun refreshExternalBlocklist(
        subscription: ExternalBlocklistSubscription,
        now: Long,
    ): ExternalBlocklistRefreshOutcome {
        val currentRows =
            if (subscription.isLabelList) {
                dao.getCallerLabelCountBySource(subscription.source)
            } else {
                dao.getCountBySource(subscription.source)
            }
        val parsed =
            try {
                fetchAndParseSubscription(subscription)
            } catch (e: CancellationException) {
                throw e
            } catch (e: ExternalBlocklistValidationException) {
                if (e.reason == ExternalBlocklistFailureReason.EMPTY && currentRows > 0) {
                    return holdExternalBlocklist(subscription, now, nextRows = 0, currentRows = currentRows)
                }
                return failExternalBlocklist(subscription, now, e)
            } catch (e: Exception) {
                return failExternalBlocklist(subscription, now, e)
            }
        val nextRows =
            if (subscription.isLabelList) parsed.labels.size else resolveExternalBlocklistCandidates(parsed).accepted.size
        if (ExternalBlocklistRefreshPolicy.isSuspiciousShrink(currentRows, nextRows) ||
            ExternalBlocklistRefreshPolicy.isSuspiciousGrowth(currentRows, nextRows)
        ) {
            return holdExternalBlocklist(subscription, now, nextRows, currentRows)
        }
        commitExternalBlocklist(parsed, now)
        return ExternalBlocklistRefreshOutcome.REFRESHED
    }

    private suspend fun holdExternalBlocklist(
        subscription: ExternalBlocklistSubscription,
        now: Long,
        nextRows: Int,
        currentRows: Int,
    ): ExternalBlocklistRefreshOutcome {
        val held =
            if (nextRows > currentRows) {
                R.string.external_blocklist_refresh_held_growth
            } else {
                R.string.external_blocklist_refresh_held
            }
        recordExternalBlocklistAttempt(subscription.id, now, context.getString(held, nextRows, currentRows))
        return ExternalBlocklistRefreshOutcome.HELD
    }

    @Suppress("TooGenericExceptionCaught")
    private suspend fun failExternalBlocklist(
        subscription: ExternalBlocklistSubscription,
        now: Long,
        error: Exception,
    ): ExternalBlocklistRefreshOutcome {
        // The cause can embed the list's full URL, so it goes to the log only.
        android.util.Log.w("SyncRepository", "External blocklist refresh failed", error)
        try {
            recordExternalBlocklistAttempt(subscription.id, now, externalBlocklistFailureText(error, subscription.isLabelList))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("SyncRepository", "Could not record the failed refresh", e)
        }
        return ExternalBlocklistRefreshOutcome.FAILED
    }

    /**
     * What went wrong, without the URL. A list that moved (HTTP 404) or grew past
     * the caps reads differently on its row from one that was briefly unreachable.
     */
    private fun externalBlocklistFailureText(
        error: Exception,
        labelList: Boolean,
    ): String {
        val reason = (error as? ExternalBlocklistValidationException)?.reason
        return when {
            error is ExternalBlocklistHttpException -> {
                context.getString(R.string.external_blocklist_refresh_http, error.code)
            }

            labelList && (reason == ExternalBlocklistFailureReason.OVERSIZE || reason == ExternalBlocklistFailureReason.ROW_LIMIT) -> {
                context.getString(R.string.caller_label_list_refresh_too_large, labelListLimitMegabytes())
            }

            reason == ExternalBlocklistFailureReason.OVERSIZE -> {
                context.getString(R.string.external_blocklist_refresh_too_large)
            }

            reason == ExternalBlocklistFailureReason.ROW_LIMIT -> {
                context.getString(R.string.external_blocklist_refresh_too_many_rows)
            }

            reason != null -> {
                context.getString(R.string.external_blocklist_refresh_unreadable)
            }

            HttpClient.isCertificateTrustFailure(error) -> {
                context.getString(R.string.external_blocklist_refresh_certificate)
            }

            else -> {
                context.getString(R.string.external_blocklist_refresh_failed)
            }
        }
    }

    private suspend fun recordExternalBlocklistAttempt(
        id: String,
        now: Long,
        error: String,
    ) {
        settingsRepository.saveExternalBlocklistSubscriptions(
            settingsRepository.readExternalBlocklistSubscriptions().map {
                if (it.id == id) it.copy(lastAttemptAt = now, lastError = error) else it
            },
        )
    }

    private suspend fun upsertExternalBlocklistSubscription(subscription: ExternalBlocklistSubscription) {
        val subscriptions = settingsRepository.readExternalBlocklistSubscriptions()
        settingsRepository.saveExternalBlocklistSubscriptions(
            subscriptions.filterNot { it.id == subscription.id } + subscription,
        )
    }

    private suspend fun disableExternalBlocklist(
        subscription: ExternalBlocklistSubscription,
        subscriptions: List<ExternalBlocklistSubscription>,
    ): Int {
        val labels = dao.getCallerLabelCountBySource(subscription.source)
        val before = if (subscription.isLabelList) labels else dao.getCountBySource(subscription.source)
        dao.deleteBySource(subscription.source)
        dao.deleteCallerLabelsBySource(subscription.source)
        settingsRepository.saveExternalBlocklistSubscriptions(
            subscriptions.map {
                if (it.id == subscription.id) {
                    it.copy(
                        enabled = false,
                        lastSyncedAt = System.currentTimeMillis(),
                        lastNumberCount = 0,
                        lastLabelCount = 0,
                        lastBelowFloor = 0,
                        lastAdded = 0,
                        lastRemoved = before,
                        lastError = "",
                    )
                } else {
                    it
                }
            },
        )
        invalidateAllCaches()
        CallShieldWidget.refreshAll(context)
        return before
    }

    private fun externalPreviewMessage(preview: ExternalBlocklistPreview): String =
        if (preview.kind == ExternalBlocklistSubscription.KIND_LABELS) {
            context.resources.getQuantityString(
                R.plurals.caller_label_list_previewed,
                preview.labelCount,
                preview.label,
                preview.labelCount,
                preview.numberCount,
            ) + leftOutNotice(preview)
        } else {
            externalBlocklistPreviewMessage(preview)
        }

    private fun externalBlocklistPreviewMessage(preview: ExternalBlocklistPreview): String =
        context.resources.getQuantityString(
            R.plurals.external_blocklist_previewed,
            preview.numberCount,
            preview.label,
            preview.numberCount,
            preview.added,
            preview.removed,
            preview.blockedByOtherSources,
        ) + belowFloorNotice(preview)

    private fun externalAppliedMessage(preview: ExternalBlocklistPreview): String =
        if (preview.kind == ExternalBlocklistSubscription.KIND_LABELS) {
            context.resources.getQuantityString(
                R.plurals.caller_label_list_applied,
                preview.labelCount,
                preview.label,
                preview.labelCount,
                preview.numberCount,
            ) + leftOutNotice(preview)
        } else {
            externalBlocklistAppliedMessage(preview)
        }

    /** What a YACB database had that didn't fit under the row cap, as a sentence to add, or "". */
    private fun leftOutNotice(preview: ExternalBlocklistPreview): String =
        if (preview.leftOutRows > 0) {
            " " + context.resources.getQuantityString(R.plurals.caller_label_list_left_out, preview.leftOutRows, preview.leftOutRows)
        } else {
            ""
        }

    private fun externalBlocklistAppliedMessage(preview: ExternalBlocklistPreview): String =
        context.resources.getQuantityString(
            R.plurals.external_blocklist_applied,
            preview.numberCount,
            preview.label,
            preview.numberCount,
            preview.added,
            preview.removed,
        ) + belowFloorNotice(preview)

    /** How many numbers the list's report floor left out, as a line to add, or "". */
    private fun belowFloorNotice(preview: ExternalBlocklistPreview): String =
        if (preview.belowFloor > 0) {
            "\n" +
                context.resources.getQuantityString(
                    R.plurals.external_blocklist_below_floor,
                    preview.belowFloor,
                    preview.belowFloor,
                    preview.minReports,
                )
        } else {
            ""
        }

    /** A file label list's id: the same file name always gets the same list, so importing it again replaces it. */
    private fun fileLabelListId(name: String): String = ExternalBlocklistParser.idForUrl("file:$name")

    /** Reads a caller label list's bytes, downloaded or picked, into the list it subscribes to. */
    @Suppress("LongParameterList")
    private fun parseLabelListBytes(
        bytes: ByteArray,
        id: String,
        name: String,
        url: String,
        numberPlan: ListNumberPlan? = null,
        catalogId: String = "",
        normalize: (String) -> String = normalizeNumber,
    ): ParsedExternalBlocklist {
        val source = ExternalBlocklistSubscription.sourceFor(id)
        val parsed = CallerLabelListParser.parseBytes(bytes, source, normalize, homeCallingCode())
        return CallerLabelListParser.asSubscribedList(id, name, url, parsed.format, parsed, numberPlan, catalogId)
    }

    /** [parseLabelListBytes] for a list saved to [file]; a YACB database is read from it as a stream. */
    @Suppress("LongParameterList")
    private fun parseLabelListFile(
        file: File,
        id: String,
        name: String,
        url: String,
        numberPlan: ListNumberPlan? = null,
        catalogId: String = "",
        normalize: (String) -> String = normalizeNumber,
    ): ParsedExternalBlocklist {
        val source = ExternalBlocklistSubscription.sourceFor(id)
        val parsed = CallerLabelListParser.parseFile(file, source, normalize, homeCallingCode())
        return CallerLabelListParser.asSubscribedList(id, name, url, parsed.format, parsed, numberPlan, catalogId)
    }

    /**
     * Makes [labels] the whole of [source]'s labels. Written a chunk at a time,
     * as an import is, so a large list never holds the database long enough to
     * stall the log write a ringing call waits on.
     */
    private suspend fun replaceCallerLabels(
        source: String,
        labels: List<CallerLabel>,
    ) {
        dao.deleteCallerLabelsBySource(source)
        insertCallerLabelsInChunks(labels)
    }

    private suspend fun insertCallerLabelsInChunks(labels: List<CallerLabel>) {
        labels.chunked(CALLER_LABEL_INSERT_CHUNK).forEach { dao.insertCallerLabels(it) }
    }

    /** Why a picked label list file wasn't added, in words that say what to change. */
    private fun callerLabelFileRefusal(
        name: String,
        reason: ExternalBlocklistFailureReason,
    ): String =
        when (reason) {
            ExternalBlocklistFailureReason.OVERSIZE, ExternalBlocklistFailureReason.ROW_LIMIT -> {
                context.getString(
                    R.string.caller_label_file_too_big,
                    name,
                    labelListLimitMegabytes(),
                    CallerLabelListParser.MAX_ARCHIVE_MEGABYTES,
                )
            }

            else -> {
                context.getString(R.string.caller_label_file_refused, name)
            }
        }

    private fun labelListLimitMegabytes(): Int = CallerLabelListParser.MAX_LABEL_LIST_MEGABYTES

    @Suppress("TooGenericExceptionCaught")
    private suspend inline fun runExternalBlocklistOperation(
        labelList: Boolean = false,
        block: () -> ExternalBlocklistImportResult,
    ): ExternalBlocklistImportResult =
        try {
            block()
        } catch (e: Exception) {
            // Same as the sync: a caller that went away isn't a failed download.
            currentCoroutineContext().ensureActive()
            if (e.isStrictOffline()) {
                return ExternalBlocklistImportResult(
                    success = false,
                    message = context.getString(R.string.strict_offline_lists),
                    offline = true,
                )
            }
            // Same hygiene as the v1.7.26 restore/import pass: raw e.message
            // embeds the full user URL (OkHttp) or SQLite constraint names —
            // log the cause for diagnostics, show a localized reason.
            android.util.Log.w("SyncRepository", "External blocklist operation failed", e)
            ExternalBlocklistImportResult(
                success = false,
                message = externalOperationFailureText(e, labelList),
            )
        }

    /**
     * Why adding or previewing a list failed, in words that say what to do,
     * without the URL. Only what none of these explain gets the generic line.
     */
    private fun externalOperationFailureText(
        error: Exception,
        labelList: Boolean,
    ): String {
        val causes = generateSequence<Throwable>(error) { it.cause }.take(MAX_FAILURE_CAUSE_DEPTH).toList()
        return when {
            error is ExternalBlocklistHttpException -> {
                context.getString(R.string.external_list_failed_http, error.code)
            }

            error is ExternalBlocklistRedirectException -> {
                context.getString(R.string.external_list_failed_redirect)
            }

            causes.any { it is ListStorageFullException } -> {
                context.getString(R.string.external_list_failed_no_space)
            }

            error is ExternalBlocklistValidationException -> {
                validationFailureText(error.reason, labelList)
            }

            HttpClient.isCertificateTrustFailure(error) -> {
                context.getString(R.string.external_list_failed_certificate)
            }

            causes.any { it is SSLException } -> {
                context.getString(R.string.external_list_failed_secure_connection)
            }

            causes.any { it is UnknownHostException } -> {
                context.getString(R.string.external_list_failed_no_server)
            }

            causes.any { it is InterruptedIOException } -> {
                context.getString(R.string.external_list_failed_timeout)
            }

            else -> {
                context.getString(R.string.external_blocklist_failed_generic)
            }
        }
    }

    private fun validationFailureText(
        reason: ExternalBlocklistFailureReason,
        labelList: Boolean,
    ): String =
        when (reason) {
            ExternalBlocklistFailureReason.UNSUPPORTED_URL -> {
                context.getString(R.string.external_list_failed_url)
            }

            ExternalBlocklistFailureReason.OVERSIZE -> {
                if (labelList) {
                    context.getString(R.string.caller_label_list_failed_too_large, labelListLimitMegabytes(), CallerLabelListParser.MAX_ARCHIVE_MEGABYTES)
                } else {
                    context.getString(R.string.external_list_failed_too_large)
                }
            }

            ExternalBlocklistFailureReason.ROW_LIMIT -> {
                context.getString(if (labelList) R.string.caller_label_list_failed_too_many_rows else R.string.external_list_failed_too_many_rows)
            }

            ExternalBlocklistFailureReason.INVALID_FORMAT, ExternalBlocklistFailureReason.EMPTY -> {
                context.getString(if (labelList) R.string.caller_label_list_failed_unreadable else R.string.external_list_failed_unreadable)
            }
        }

    /**
     * A download that failed certificate verification is recorded so
     * Protection Test and the update notice can say an app update is needed,
     * and so is one the mirror delivered while GitHub's own pins were
     * failing, since those pins still need the update. A download GitHub
     * served clears the record. Other failures say nothing about trust.
     */
    private suspend fun recordFeedTrust(result: Result<*>) {
        when {
            result.isSuccess -> settingsRepository.recordFeedTrust(failed = remote.gitHubTrustFailing)
            HttpClient.isCertificateTrustFailure(result.exceptionOrNull()) -> settingsRepository.recordFeedTrust(failed = true)
        }
    }

    /**
     * GitHub's commit id for the copy of [path] just fetched, or null when
     * the mirror served it. A mirror's copy can be hours behind GitHub's
     * newest commit, and filed under that commit's id it would read as up to
     * date from then on. A null id leaves the stored one alone, so the next
     * sync looks again.
     */
    private fun commitIdFor(
        preFetchSha: String?,
        path: String,
    ): String? = preFetchSha.takeUnless { remote.lastServedByMirror(path) }

    private class RemovedExternalBlocklist(
        val subscription: ExternalBlocklistSubscription,
        val position: Int,
        val rows: List<SpamNumber>,
        val labels: List<CallerLabel>,
    )

    private data class ExternalCandidateSet(
        val accepted: List<SpamNumber>,
        val blockedByOtherSources: Int,
    )
}

private const val EXTERNAL_BLOCKLIST_LOOKUP_CHUNK_SIZE = 500

/** Rows per write when a label list goes in. */
private const val CALLER_LABEL_INSERT_CHUNK = 2_000

/** The most a label list download may be. */
private const val MAX_LABEL_LIST_DOWNLOAD_BYTES = CallerLabelListParser.MAX_ARCHIVE_BYTES

/** A downloaded label list's file in the cache folder, deleted once it's read. */
private const val LABEL_LIST_TEMP_PREFIX = "label-list-"

/** Shards that fail before a sync stops asking for the rest. */
private const val MAX_SHARD_FAILURES = 3

/** How deep a failure's causes are searched for one with its own message. */
private const val MAX_FAILURE_CAUSE_DEPTH = 8

/** The source every row of the published spam database is stored under. */
private const val GITHUB_SOURCE = "github"

/** How saving a feed mirror went. */
enum class FeedMirrorSave {
    SAVED,

    /** Not an https base URL the app can use. */
    INVALID,

    /** It didn't serve a signed copy of the manifest. */
    UNVERIFIED,

    /** Strict offline mode is on, so the address wasn't checked. */
    OFFLINE,
}

/** "+", then 3-15 digits: whole-country-code rows are the shortest legitimate prefixes. */
private val VALID_PREFIX_REGEX = Regex("""\+[0-9]{3,15}""")

/** Saracroche publishes French (+33) ranges; keep regional evidence country-scoped. */
private val VALID_FRENCH_REGIONAL_PREFIX_REGEX = Regex("""\+33[1-9][0-9]{2,12}""")
private const val SARACROCHE_SOURCE_ID = "saracroche_prefixes"
