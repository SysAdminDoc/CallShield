package com.sysadmindoc.callshield.data.local

import androidx.paging.PagingSource
import androidx.room.*
import com.sysadmindoc.callshield.data.model.BlockedCall
import com.sysadmindoc.callshield.data.model.BlockedCallGroup
import com.sysadmindoc.callshield.data.model.CallerLabel
import com.sysadmindoc.callshield.data.model.CampaignObservation
import com.sysadmindoc.callshield.data.model.FlaggedTextNumber
import com.sysadmindoc.callshield.data.model.FlaggedTextSighting
import com.sysadmindoc.callshield.data.model.HashWildcardRule
import com.sysadmindoc.callshield.data.model.InboundOnlyNumber
import com.sysadmindoc.callshield.data.model.LogAggregate
import com.sysadmindoc.callshield.data.model.NumberCount
import com.sysadmindoc.callshield.data.model.NumberSighting
import com.sysadmindoc.callshield.data.model.PendingBlockedCallLog
import com.sysadmindoc.callshield.data.model.RestoreJournal
import com.sysadmindoc.callshield.data.model.SmsKeywordRule
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.data.model.SpamPrefix
import com.sysadmindoc.callshield.data.model.WhitelistEntry
import com.sysadmindoc.callshield.data.model.WildcardRule
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import kotlinx.coroutines.flow.Flow

@Dao
@Suppress("TooManyFunctions")
interface SpamDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRestoreJournal(journal: RestoreJournal)

    @Query("SELECT * FROM restore_journal WHERE journalId = 1 LIMIT 1")
    suspend fun getRestoreJournal(): RestoreJournal?

    @Query("UPDATE restore_journal SET phase = :phase WHERE journalId = 1")
    suspend fun updateRestoreJournalPhase(phase: String)

    @Query("DELETE FROM restore_journal WHERE journalId = 1")
    suspend fun deleteRestoreJournal()

    // Spam numbers
    @Query("SELECT * FROM spam_numbers WHERE number = :number LIMIT 1")
    suspend fun findByNumber(number: String): SpamNumber?

    @Query("SELECT * FROM spam_numbers WHERE number = :number LIMIT 1")
    fun observeNumber(number: String): Flow<SpamNumber?>

    @Query("SELECT * FROM spam_numbers ORDER BY reports DESC")
    fun getAllSpamNumbers(): Flow<List<SpamNumber>>

    // The Database tab's chips. An empty key matches every row. "other" is any
    // type without a chip of its own (DatabaseTypeFilter names them), "lists"
    // is every subscribed external blocklist, and "mine" is the user's blocks.
    // Types compare case-insensitively because subscribed lists store theirs as
    // written ("Robocall", "SPAM"). Trending also takes the numbers on the
    // current hot list: one already in the database keeps its database row.
    @Query(
        """SELECT * FROM spam_numbers
              WHERE (:type = ''
                     OR LOWER(type) = :type
                     OR (:type = 'other' AND LOWER(type) NOT IN ('robocall', 'telemarketer', 'spam', 'sms_spam')))
                AND (:source = ''
                     OR source = :source
                     OR (:source = 'hot_list' AND number IN (:trending))
                     OR (:source = 'lists' AND source >= 'subscription:' AND source < 'subscription;')
                     OR (:source = 'mine' AND isUserBlocked = 1))
              ORDER BY reports DESC, id DESC""",
    )
    fun pageSpamNumbers(
        type: String,
        source: String,
        trending: List<String>,
    ): PagingSource<Int, SpamNumber>

    @Query("SELECT * FROM spam_numbers WHERE isUserBlocked = 1 ORDER BY number")
    fun getUserBlockedNumbers(): Flow<List<SpamNumber>>

    /** Blocked calls and texts logged for each number the user blocked, for the blocklist's most-blocked sort. */
    @Query(
        "SELECT number, COUNT(*) AS cnt FROM call_log WHERE wasBlocked = 1 " +
            "AND number IN (SELECT number FROM spam_numbers WHERE isUserBlocked = 1) GROUP BY number",
    )
    fun observeUserBlockedHitCounts(): Flow<List<NumberCount>>

    @Query("SELECT COUNT(*) FROM spam_numbers")
    suspend fun getSpamCount(): Int

    @Query("SELECT COUNT(*) FROM spam_numbers")
    fun observeSpamCount(): Flow<Int>

    /** Listed numbers in the half-open index range [[prefix], [prefixEnd]), at most [limit] of them, for prefix expansion. */
    @Query(
        "SELECT number FROM spam_numbers " +
            "WHERE number >= :prefix AND number < :prefixEnd AND isUserBlocked = 0 " +
            "AND (evidenceExpiresAt IS NULL OR evidenceExpiresAt > :now) LIMIT :limit",
    )
    suspend fun numbersByPrefix(
        prefix: String,
        prefixEnd: String,
        now: Long,
        limit: Int,
    ): List<String>

    /** Where the rows a prefix-expansion match found came from, by the same filter as [numbersByPrefix]. */
    @Query(
        "SELECT DISTINCT source FROM spam_numbers " +
            "WHERE number >= :prefix AND number < :prefixEnd AND isUserBlocked = 0 " +
            "AND (evidenceExpiresAt IS NULL OR evidenceExpiresAt > :now)",
    )
    suspend fun sourcesByPrefix(
        prefix: String,
        prefixEnd: String,
        now: Long,
    ): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertNumber(number: SpamNumber)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertNumbers(numbers: List<SpamNumber>)

    /** Inserts the numbers not already present; an existing row always wins. Returns -1 for each one skipped. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertNumbersKeepingExisting(numbers: List<SpamNumber>): List<Long>

    @Delete
    suspend fun deleteNumber(number: SpamNumber)

    // Preserve user-owned blocks even when the backing source refreshes.
    // Example: a user-blocked number that also exists in the GitHub dataset
    // must survive the next sync instead of disappearing.
    @Query("DELETE FROM spam_numbers WHERE source = :source AND isUserBlocked = 0")
    suspend fun deleteBySource(source: String)

    @Query("SELECT COUNT(*) FROM spam_numbers WHERE source = :source")
    suspend fun getCountBySource(source: String): Int

    @Query("SELECT * FROM spam_numbers WHERE source = :source")
    suspend fun getNumbersBySource(source: String): List<SpamNumber>

    @Query("SELECT * FROM spam_numbers WHERE isUserBlocked = 1")
    suspend fun getUserBlockedNumbersSync(): List<SpamNumber>

    @Query("SELECT * FROM spam_numbers WHERE number IN (:numbers)")
    suspend fun getNumbersByNumbers(numbers: List<String>): List<SpamNumber>

    @Query("UPDATE spam_numbers SET isUserBlocked = 0, expiresAt = NULL, blockedAt = NULL WHERE isUserBlocked = 1 AND source != 'user'")
    suspend fun clearUserBlockFlagsOnSyncedNumbers()

    @Query("DELETE FROM spam_numbers WHERE isUserBlocked = 1 AND source = 'user'")
    suspend fun deleteUserOwnedBlockedNumbers()

    @Query(
        """
        DELETE FROM spam_numbers
        WHERE isUserBlocked = 1 AND source = 'user' AND expiresAt IS NOT NULL AND expiresAt <= :now
        """,
    )
    suspend fun deleteExpiredUserOwnedBlocks(now: Long): Int

    @Query(
        """
        UPDATE spam_numbers
        SET isUserBlocked = 0, expiresAt = NULL, blockedAt = NULL
        WHERE isUserBlocked = 1 AND source != 'user' AND expiresAt IS NOT NULL AND expiresAt <= :now
        """,
    )
    suspend fun clearExpiredSyncedUserBlockFlags(now: Long): Int

    @Query("SELECT * FROM spam_numbers WHERE evidenceExpiresAt IS NOT NULL")
    suspend fun getNumbersWithEvidenceExpiry(): List<SpamNumber>

    @Query("UPDATE spam_numbers SET evidenceExpiresAt = :expiresAt WHERE id = :id")
    suspend fun setNumberEvidenceExpiry(
        id: Long,
        expiresAt: Long?,
    )

    @Query("UPDATE spam_prefixes SET evidenceExpiresAt = :expiresAt WHERE id = :id")
    suspend fun setPrefixEvidenceExpiry(
        id: Long,
        expiresAt: Long?,
    )

    /** Rewrites stored expiries by row id in one transaction. */
    @Transaction
    suspend fun setEvidenceExpiries(
        numbers: Map<Long, Long?>,
        prefixes: Map<Long, Long?>,
    ) {
        numbers.forEach { (id, expiresAt) -> setNumberEvidenceExpiry(id, expiresAt) }
        prefixes.forEach { (id, expiresAt) -> setPrefixEvidenceExpiry(id, expiresAt) }
    }

    @Transaction
    suspend fun replaceBySource(
        source: String,
        numbers: List<SpamNumber>,
    ) {
        deleteBySource(source)
        if (numbers.isNotEmpty()) insertNumbers(numbers)
    }

    // Spam prefixes
    @Query("SELECT * FROM spam_prefixes WHERE evidenceExpiresAt IS NULL OR evidenceExpiresAt > :now")
    suspend fun getAllPrefixes(now: Long): List<SpamPrefix>

    @Query("SELECT * FROM spam_prefixes")
    fun observeAllPrefixes(): Flow<List<SpamPrefix>>

    /** Unfiltered snapshot used when retaining shards that did not change. */
    @Query("SELECT * FROM spam_prefixes")
    suspend fun getAllPrefixesForSync(): List<SpamPrefix>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPrefixes(prefixes: List<SpamPrefix>)

    @Query("DELETE FROM spam_prefixes")
    suspend fun deleteAllPrefixes()

    @Transaction
    suspend fun replaceGithubData(
        numbers: List<SpamNumber>,
        prefixes: List<SpamPrefix>,
    ) {
        deleteBySource("github")
        deleteAllPrefixes()
        if (numbers.isNotEmpty()) insertNumbers(numbers)
        if (prefixes.isNotEmpty()) insertPrefixes(prefixes)
    }

    // Call log
    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE)
    suspend fun insertBlockedCall(call: BlockedCall)

    @Insert(onConflict = androidx.room.OnConflictStrategy.REPLACE)
    suspend fun insertBlockedCalls(calls: List<BlockedCall>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertBlockedCallIgnoringDuplicate(call: BlockedCall): Long

    /**
     * The flagged texts from [number] logged since [since], which a second
     * sighting of one text would repeat. A row logged without a body comes
     * back with "", so it still counts.
     */
    @Query(
        "SELECT COALESCE(smsBody, '') AS body, matchReason FROM call_log " +
            "WHERE number = :number AND isCall = 0 AND wasBlocked = 1 AND timestamp >= :since",
    )
    suspend fun flaggedTextsSince(
        number: String,
        since: Long,
    ): List<FlaggedTextSighting>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertPendingBlockedCallLog(log: PendingBlockedCallLog): Long

    @Query(
        """
        SELECT * FROM pending_blocked_call_logs
        WHERE nextAttemptAt <= :now
        ORDER BY createdAt ASC
        LIMIT :limit
        """,
    )
    suspend fun getReadyPendingBlockedCallLogs(
        now: Long,
        limit: Int,
    ): List<PendingBlockedCallLog>

    @Query("SELECT COUNT(*) FROM pending_blocked_call_logs")
    suspend fun getPendingBlockedCallLogCount(): Int

    @Query("DELETE FROM pending_blocked_call_logs WHERE idempotencyKey = :idempotencyKey")
    suspend fun deletePendingBlockedCallLog(idempotencyKey: String): Int

    @Query(
        """
        UPDATE pending_blocked_call_logs
        SET attempts = attempts + 1, nextAttemptAt = :nextAttemptAt
        WHERE idempotencyKey = :idempotencyKey
        """,
    )
    suspend fun markPendingBlockedCallLogFailed(
        idempotencyKey: String,
        nextAttemptAt: Long,
    )

    @Transaction
    suspend fun consumePendingBlockedCallLog(log: PendingBlockedCallLog): Long {
        val inserted =
            insertBlockedCallIgnoringDuplicate(
                BlockedCall(
                    number = log.number,
                    timestamp = log.timestamp,
                    type = log.type,
                    isCall = log.isCall,
                    smsBody = log.smsBody,
                    matchReason = log.matchReason,
                    confidence = log.confidence,
                    logKey = log.idempotencyKey,
                    ruleId = log.ruleId,
                    reasonCode = log.reasonCode,
                    pipelineDiagnostic = log.pipelineDiagnostic,
                    origid = log.origid,
                    simLabel = log.simLabel,
                ),
            )
        deletePendingBlockedCallLog(log.idempotencyKey)
        return inserted
    }

    /** The newest calls logged since [since] that don't say which SIM they came in on. */
    @Query("SELECT * FROM call_log WHERE isCall = 1 AND simLabel IS NULL AND timestamp >= :since ORDER BY timestamp DESC LIMIT :limit")
    suspend fun callsWithoutSim(
        since: Long,
        limit: Int,
    ): List<BlockedCall>

    @Query("UPDATE call_log SET simLabel = :simLabel WHERE id = :id AND simLabel IS NULL")
    suspend fun setCallSim(
        id: Long,
        simLabel: String,
    )

    /** One change for all of [simLabels], so an open Blocked log reloads once. */
    @Transaction
    suspend fun setCallSims(simLabels: Map<Long, String>) {
        simLabels.forEach { (id, simLabel) -> setCallSim(id, simLabel) }
    }

    @Query("SELECT * FROM call_log ORDER BY timestamp DESC")
    fun getBlockedCalls(): Flow<List<BlockedCall>>

    /**
     * Reads a stable, bounded page for exports and backups without materializing
     * the complete call log. The `(timestamp, id)` cursor keeps equal-timestamp
     * rows deterministic and avoids OFFSET scans as the log grows.
     */
    @Query(
        """
        SELECT * FROM call_log
        WHERE timestamp < :beforeTimestamp
           OR (timestamp = :beforeTimestamp AND id < :beforeId)
        ORDER BY timestamp DESC, id DESC
        LIMIT :limit
        """,
    )
    suspend fun readBlockedCallsBatch(
        beforeTimestamp: Long,
        beforeId: Long,
        limit: Int,
    ): List<BlockedCall>

    @Query("SELECT * FROM call_log ORDER BY timestamp DESC, id DESC LIMIT :limit")
    fun observeRecentLog(limit: Int): Flow<List<BlockedCall>>

    @Query("SELECT * FROM call_log WHERE number = :number ORDER BY timestamp DESC, id DESC")
    fun observeBlockedCallsForNumber(number: String): Flow<List<BlockedCall>>

    // [anyReason] skips the reason test, since Room can't bind a null list.
    @Query(
        """
        SELECT * FROM call_log
        WHERE (:isCall IS NULL OR isCall = :isCall)
          AND (:anyReason OR reasonCode IN (:reasonCodes))
          AND timestamp >= :since
        ORDER BY timestamp DESC, id DESC
        """,
    )
    fun pageBlockedCalls(
        isCall: Int?,
        anyReason: Boolean,
        reasonCodes: List<String>,
        since: Long,
    ): PagingSource<Int, BlockedCall>

    @Query(
        """
        SELECT latest.*, COUNT(grouped.id) AS occurrences
        FROM call_log AS latest
        INNER JOIN call_log AS grouped ON grouped.number = latest.number
        WHERE latest.id = (
            SELECT candidate.id
            FROM call_log AS candidate
            WHERE candidate.number = latest.number
              AND (:isCall IS NULL OR candidate.isCall = :isCall)
              AND (:anyReason OR candidate.reasonCode IN (:reasonCodes))
              AND candidate.timestamp >= :since
            ORDER BY candidate.timestamp DESC, candidate.id DESC
            LIMIT 1
        )
          AND (:isCall IS NULL OR grouped.isCall = :isCall)
          AND (:anyReason OR grouped.reasonCode IN (:reasonCodes))
          AND grouped.timestamp >= :since
        GROUP BY latest.id
        ORDER BY occurrences DESC, latest.timestamp DESC, latest.id DESC
        """,
    )
    fun pageGroupedBlockedCalls(
        isCall: Int?,
        anyReason: Boolean,
        reasonCodes: List<String>,
        since: Long,
    ): PagingSource<Int, BlockedCallGroup>

    @Query(
        "SELECT DISTINCT reasonCode FROM call_log " +
            "WHERE reasonCode != 'unknown' ORDER BY reasonCode",
    )
    fun observeLogReasonCodes(): Flow<List<String>>

    @Query("SELECT COUNT(*) FROM call_log")
    fun observeLogCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM call_log WHERE isCall = 1")
    fun observeLogCallCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM call_log WHERE isCall = 0")
    fun observeLogSmsCount(): Flow<Int>

    @Query(
        "SELECT reasonCode AS `key`, COUNT(*) AS `count` FROM call_log " +
            "GROUP BY reasonCode ORDER BY `count` DESC, `key` ASC",
    )
    fun observeLogReasonCounts(): Flow<List<LogAggregate>>

    @Query(
        "SELECT reasonCode AS `key`, COUNT(*) AS `count` FROM call_log " +
            "WHERE timestamp >= :since GROUP BY reasonCode ORDER BY `count` DESC, `key` ASC",
    )
    fun observeLogReasonCountsSince(since: Long): Flow<List<LogAggregate>>

    @Query(
        "SELECT strftime('%H', timestamp / 1000, 'unixepoch', 'localtime') AS `key`, " +
            "COUNT(*) AS `count` FROM call_log " +
            "GROUP BY strftime('%H', timestamp / 1000, 'unixepoch', 'localtime') " +
            "ORDER BY `key` ASC",
    )
    fun observeLogHourCounts(): Flow<List<LogAggregate>>

    @Query(
        "SELECT strftime('%Y-%m-%d', timestamp / 1000, 'unixepoch', 'localtime') AS `key`, " +
            "COUNT(*) AS `count` FROM call_log WHERE timestamp >= :since " +
            "GROUP BY strftime('%Y-%m-%d', timestamp / 1000, 'unixepoch', 'localtime') " +
            "ORDER BY `key` ASC",
    )
    fun observeLogDayCounts(since: Long): Flow<List<LogAggregate>>

    @Query(
        "SELECT number AS `key`, COUNT(*) AS `count` FROM call_log " +
            "GROUP BY number ORDER BY `count` DESC, `key` ASC LIMIT :limit",
    )
    fun observeLogNumberCounts(limit: Int): Flow<List<LogAggregate>>

    /**
     * Counts per area code prefix, each keyed by one of its numbers. A +1
     * number and a bare ten-digit one stay apart ("+1415" and "415"), since
     * only the phone's home region says whether a bare number is North
     * American; ui.countsByAreaCode reads and merges them.
     */
    @Query(
        "SELECT MIN(number) AS `key`, COUNT(*) AS `count` FROM call_log " +
            "WHERE (length(number) = 12 AND substr(number, 1, 2) = '+1') OR length(number) = 10 " +
            "GROUP BY substr(number, 1, length(number) - 7) ORDER BY `count` DESC, `key` ASC LIMIT :limit",
    )
    fun observeLogAreaCodeCounts(limit: Int): Flow<List<LogAggregate>>

    /**
     * Each blocked number that could be North American with when it was first
     * blocked since [since], for the dashboard's exchange suggestion
     * (ui.slowCampaignExchanges). A bare ten-digit number is read there by the
     * phone's home region, as in [observeLogAreaCodeCounts].
     */
    @Query(
        "SELECT number, MIN(timestamp) AS firstSeen FROM call_log " +
            "WHERE wasBlocked = 1 AND timestamp >= :since " +
            "AND ((length(number) = 12 AND substr(number, 1, 2) = '+1') OR length(number) = 10) " +
            "GROUP BY number ORDER BY firstSeen DESC LIMIT :limit",
    )
    fun observeLogNanpSightingsSince(
        since: Long,
        limit: Int,
    ): Flow<List<NumberSighting>>

    @Query("SELECT COUNT(*) FROM call_log WHERE timestamp >= :start AND timestamp < :end")
    fun observeLogCountBetween(
        start: Long,
        end: Long,
    ): Flow<Int>

    @Query("SELECT * FROM call_log WHERE isCall = 1 ORDER BY timestamp DESC")
    fun getBlockedCallsOnly(): Flow<List<BlockedCall>>

    @Query("SELECT * FROM call_log WHERE isCall = 0 ORDER BY timestamp DESC")
    fun getBlockedSmsOnly(): Flow<List<BlockedCall>>

    @Query("SELECT COUNT(*) FROM call_log WHERE wasBlocked = 1")
    fun getTotalBlockedCount(): Flow<Int>

    @Query("SELECT COUNT(*) FROM call_log WHERE wasBlocked = 1 AND timestamp > :since")
    fun getBlockedCountSince(since: Long): Flow<Int>

    @Query("SELECT COUNT(*) FROM call_log WHERE wasBlocked = 1 AND isCall = :isCall AND timestamp > :since")
    fun getBlockedCountSinceByType(
        since: Long,
        isCall: Boolean,
    ): Flow<Int>

    @Query("SELECT COUNT(*) FROM call_log WHERE wasBlocked = 1 AND timestamp > :since")
    suspend fun getBlockedCountSinceSync(since: Long): Int

    /**
     * Restore-dedupe identity per row: the logKey when present, otherwise the
     * same `number|timestamp|isCall` fallback the restore preview uses. Kept
     * as a projection so restore never materializes full rows (SMS bodies).
     */
    @Query(
        "SELECT CASE WHEN logKey IS NOT NULL AND logKey != '' THEN logKey " +
            "ELSE number || '|' || timestamp || '|' || CASE WHEN isCall THEN 'true' ELSE 'false' END END " +
            "FROM call_log",
    )
    suspend fun getBlockedCallConflictKeysSync(): List<String>

    @Query("SELECT COUNT(*) FROM call_log WHERE wasBlocked = 1 AND timestamp > :start AND timestamp <= :end")
    fun getBlockedCountBetween(
        start: Long,
        end: Long,
    ): Flow<Int>

    @Query("SELECT COUNT(*) FROM call_log WHERE wasBlocked = 1 AND timestamp > :start AND timestamp <= :end")
    suspend fun getBlockedCountBetweenSync(
        start: Long,
        end: Long,
    ): Int

    @Query("SELECT MAX(timestamp) FROM call_log WHERE wasBlocked = 1")
    suspend fun getLastBlockedTimestamp(): Long?

    @Query("DELETE FROM call_log")
    suspend fun clearCallLog()

    /** Every log row, for an Undo of clearing the log. */
    @Query("SELECT * FROM call_log")
    suspend fun getAllCallLogOnce(): List<BlockedCall>

    @Delete
    suspend fun deleteBlockedCall(call: BlockedCall)

    // Only blocks that judged the caller are evidence against it. Meeting-mode and
    // quiet-hours silences and contacts-only rejections happen whoever calls, and
    // non-blocked exemption and diagnostic rows were never blocks, so rapid-fire
    // must not count them.
    @Query(
        "SELECT * FROM call_log WHERE timestamp > :since AND wasBlocked = 1 " +
            "AND reasonCode NOT IN ('meeting_mode', 'time_block', 'contacts_only') ORDER BY timestamp DESC",
    )
    suspend fun getRecentBlockedNumbers(since: Long): List<BlockedCall>

    // Local campaign evidence
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertCampaignObservation(observation: CampaignObservation)

    @Query(
        "SELECT * FROM campaign_observations " +
            "WHERE prefix = :prefix AND observedAt > :since ORDER BY observedAt ASC",
    )
    suspend fun getCampaignObservations(
        prefix: String,
        since: Long,
    ): List<CampaignObservation>

    @Query("DELETE FROM campaign_observations WHERE observedAt <= :before")
    suspend fun deleteCampaignObservationsBefore(before: Long)

    @Query(
        "DELETE FROM campaign_observations " +
            "WHERE id NOT IN (SELECT id FROM campaign_observations ORDER BY observedAt DESC LIMIT :maxRows)",
    )
    suspend fun trimCampaignObservations(maxRows: Int)

    // Numbers seen in flagged texts, for the outgoing-call hold
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFlaggedTextNumbers(rows: List<FlaggedTextNumber>)

    @Query("SELECT MAX(seenAt) FROM flagged_text_numbers WHERE number IN (:numbers) AND seenAt > :since")
    suspend fun lastFlaggedTextSighting(
        numbers: List<String>,
        since: Long,
    ): Long?

    // CallShield's latest block of a call or text from one of [numbers], for the outgoing-call hold.
    // Meeting-mode and quiet-hours silences say the time was wrong, not the caller. A number
    // on the blocklist now is held as that, and one the user unblocked since shouldn't be.
    @Query(
        "SELECT * FROM call_log WHERE number IN (:numbers) AND wasBlocked = 1 AND timestamp > :since " +
            "AND reasonCode NOT IN ('meeting_mode', 'time_block', 'user_blocklist', 'temporary_block') " +
            "ORDER BY timestamp DESC LIMIT 1",
    )
    suspend fun lastBlockFrom(
        numbers: List<String>,
        since: Long,
    ): BlockedCall?

    @Query("DELETE FROM flagged_text_numbers WHERE seenAt <= :before")
    suspend fun deleteFlaggedTextNumbersBefore(before: Long)

    @Query(
        "DELETE FROM flagged_text_numbers " +
            "WHERE rowid NOT IN (SELECT rowid FROM flagged_text_numbers ORDER BY seenAt DESC LIMIT :maxRows)",
    )
    suspend fun trimFlaggedTextNumbers(maxRows: Int)

    @Query("DELETE FROM flagged_text_numbers WHERE sender = :sender OR number IN (:numbers)")
    suspend fun deleteFlaggedTextNumbers(
        sender: String,
        numbers: List<String>,
    )

    // Bounded digest aggregates — avoid materializing the full 24h window
    // (including smsBody) in a constrained background process on heavy-spam
    // days. Counts are computed in SQL; the source breakdown reads only the
    // short reasonCode column, never full rows.
    @Query("SELECT COUNT(*) FROM call_log WHERE wasBlocked = 1 AND isCall = 1 AND timestamp > :since")
    suspend fun getBlockedCallCountSince(since: Long): Int

    @Query("SELECT COUNT(*) FROM call_log WHERE wasBlocked = 1 AND isCall = 0 AND timestamp > :since")
    suspend fun getBlockedSmsCountSince(since: Long): Int

    @Query("SELECT reasonCode FROM call_log WHERE wasBlocked = 1 AND timestamp > :since")
    suspend fun getBlockedMatchReasonsSince(since: Long): List<String>

    @Query("SELECT * FROM call_log WHERE reasonCode = :reasonCode ORDER BY timestamp DESC")
    fun getBlockedCallsByReasonCode(reasonCode: BlockReasonCode): Flow<List<BlockedCall>>

    // Screened blocks and silences may appear as missed calls on some devices.
    // The system call log supplies ringed calls; these timestamps exclude
    // CallShield decisions that prevented ringing, including meeting mode.
    @Query("SELECT timestamp FROM call_log WHERE number = :number AND isCall = 1 AND wasBlocked = 1 AND timestamp > :since")
    suspend fun getBlockedCallTimesSince(
        number: String,
        since: Long,
    ): List<Long>

    // Wildcard rules (Feature 8)
    @Query("SELECT * FROM wildcard_rules WHERE enabled = 1")
    suspend fun getActiveWildcardRules(): List<WildcardRule>

    @Query("SELECT * FROM wildcard_rules ORDER BY id DESC")
    fun getAllWildcardRules(): Flow<List<WildcardRule>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWildcardRule(rule: WildcardRule)

    @Query("SELECT * FROM wildcard_rules WHERE pattern = :pattern LIMIT 1")
    suspend fun findWildcardRule(pattern: String): WildcardRule?

    @Query("DELETE FROM wildcard_rules")
    suspend fun clearWildcardRules()

    @Delete
    suspend fun deleteWildcardRule(rule: WildcardRule)

    @Query("UPDATE wildcard_rules SET enabled = :enabled WHERE id = :id")
    suspend fun setWildcardRuleEnabled(
        id: Long,
        enabled: Boolean,
    )

    /** Switches a rule on until [expiresAt], or for good when that's null. */
    @Query("UPDATE wildcard_rules SET enabled = 1, expiresAt = :expiresAt WHERE id = :id")
    suspend fun renewWildcardRule(
        id: Long,
        expiresAt: Long?,
    )

    // Hash wildcard rules (length-locked `#` patterns, DB v7+)
    @Query("SELECT * FROM hash_wildcard_rules WHERE enabled = 1")
    suspend fun getActiveHashWildcardRules(): List<HashWildcardRule>

    @Query("SELECT * FROM hash_wildcard_rules ORDER BY addedTimestamp DESC")
    fun getAllHashWildcardRules(): Flow<List<HashWildcardRule>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHashWildcardRule(rule: HashWildcardRule)

    @Query("DELETE FROM hash_wildcard_rules")
    suspend fun clearHashWildcardRules()

    @Delete
    suspend fun deleteHashWildcardRule(rule: HashWildcardRule)

    @Query("UPDATE hash_wildcard_rules SET enabled = :enabled WHERE id = :id")
    suspend fun setHashWildcardRuleEnabled(
        id: Long,
        enabled: Boolean,
    )

    /** Switches a rule on until [expiresAt], or for good when that's null. */
    @Query("UPDATE hash_wildcard_rules SET enabled = 1, expiresAt = :expiresAt WHERE id = :id")
    suspend fun renewHashWildcardRule(
        id: Long,
        expiresAt: Long?,
    )

    // Search — repository pre-escapes `%`, `_`, and `\` in the user query
    // so typing a literal `%` doesn't silently become a wildcard and a
    // blank search doesn't return the whole table. Paged, so a broad search
    // keeps loading as the list scrolls instead of stopping at a fixed cap.
    @Query(
        """SELECT * FROM spam_numbers
              WHERE number LIKE '%' || :query || '%' ESCAPE '\'
                 OR description LIKE '%' || :query || '%' ESCAPE '\'
                 OR (:digitsQuery != '' AND number LIKE '%' || :digitsQuery || '%' ESCAPE '\')
              ORDER BY reports DESC, id DESC""",
    )
    fun pageSearchNumbers(
        query: String,
        digitsQuery: String,
    ): PagingSource<Int, SpamNumber>

    @Query(
        """SELECT COUNT(*) FROM spam_numbers
              WHERE number LIKE '%' || :query || '%' ESCAPE '\'
                 OR description LIKE '%' || :query || '%' ESCAPE '\'
                 OR (:digitsQuery != '' AND number LIKE '%' || :digitsQuery || '%' ESCAPE '\')""",
    )
    fun observeSearchCount(
        query: String,
        digitsQuery: String,
    ): Flow<Int>

    // Whitelist
    @Query("SELECT * FROM whitelist ORDER BY isEmergency DESC, addedTimestamp DESC")
    fun getAllWhitelist(): Flow<List<WhitelistEntry>>

    @Query("SELECT * FROM whitelist WHERE isEmergency = 1 ORDER BY addedTimestamp DESC")
    fun getEmergencyContacts(): Flow<List<WhitelistEntry>>

    @Query("SELECT * FROM whitelist WHERE number = :number LIMIT 1")
    suspend fun findWhitelistEntry(number: String): WhitelistEntry?

    @Query("SELECT * FROM whitelist WHERE number = :number AND expiresAt IS NULL LIMIT 1")
    suspend fun findPermanentWhitelistEntry(number: String): WhitelistEntry?

    /**
     * A permanent entry that covers [number] as part of its block: same length,
     * and the same up to the entry's last [WhitelistEntry.rangeDigits] digits.
     * An emergency entry wins, then the narrower range.
     */
    @Query(
        """SELECT * FROM whitelist
              WHERE rangeDigits > 0 AND expiresAt IS NULL
                AND length(number) = length(:number)
                AND substr(number, 1, length(number) - rangeDigits) = substr(:number, 1, length(:number) - rangeDigits)
              ORDER BY isEmergency DESC, rangeDigits ASC, id ASC
              LIMIT 1""",
    )
    suspend fun findWhitelistRangeEntry(number: String): WhitelistEntry?

    @Query("SELECT * FROM whitelist WHERE id = :id LIMIT 1")
    suspend fun findWhitelistEntryById(id: Long): WhitelistEntry?

    @Query("SELECT * FROM whitelist WHERE number = :number AND expiresAt IS NOT NULL AND expiresAt > :now LIMIT 1")
    suspend fun findActiveTemporaryWhitelistEntry(
        number: String,
        now: Long,
    ): WhitelistEntry?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertWhitelistEntry(entry: WhitelistEntry)

    @Query("DELETE FROM whitelist")
    suspend fun clearWhitelist()

    @Delete
    suspend fun deleteWhitelistEntry(entry: WhitelistEntry)

    @Query("UPDATE whitelist SET isEmergency = :emergency WHERE id = :id")
    suspend fun setWhitelistEmergency(
        id: Long,
        emergency: Boolean,
    )

    @Query("UPDATE whitelist SET rangeDigits = :rangeDigits WHERE id = :id")
    suspend fun setWhitelistRange(
        id: Long,
        rangeDigits: Int,
    )

    @Query("DELETE FROM whitelist WHERE expiresAt IS NOT NULL AND expiresAt <= :now")
    suspend fun deleteExpiredWhitelistEntries(now: Long): Int

    @Query("UPDATE whitelist SET name = :name, description = :note WHERE id = :id")
    suspend fun setWhitelistName(
        id: Long,
        name: String,
        note: String,
    ): Int

    @Query("UPDATE whitelist SET name = :name, description = :note, reminder = :reminder WHERE id = :id")
    suspend fun setWhitelistText(
        id: Long,
        name: String,
        note: String,
        reminder: String,
    ): Int

    @Query("UPDATE whitelist SET photoFile = :photoFile WHERE id = :id")
    suspend fun setWhitelistPhoto(
        id: Long,
        photoFile: String,
    ): Int

    @Query("UPDATE whitelist SET ringFile = :ringFile WHERE id = :id")
    suspend fun setWhitelistRing(
        id: Long,
        ringFile: String,
    ): Int

    /** Every photo and ring sound file a trusted entry still names. */
    @Query("SELECT photoFile FROM whitelist WHERE photoFile != '' UNION SELECT ringFile FROM whitelist WHERE ringFile != ''")
    suspend fun getTrustedMediaFiles(): List<String>

    /**
     * Sets a trusted entry's name and note only while it still holds
     * [oldName] and [oldNote], so an edit made in the meantime wins.
     */
    @Query(
        """UPDATE whitelist SET name = :name, description = :note
              WHERE id = :id AND name = :oldName AND description = :oldNote""",
    )
    suspend fun replaceWhitelistText(
        id: Long,
        name: String,
        note: String,
        oldName: String,
        oldNote: String,
    ): Int

    /** Live entries among [numbers] that carry a private name. */
    @Query("SELECT * FROM whitelist WHERE number IN (:numbers) AND name != '' AND (expiresAt IS NULL OR expiresAt > :now)")
    suspend fun findNamedWhitelistEntries(
        numbers: List<String>,
        now: Long,
    ): List<WhitelistEntry>

    @Query("SELECT EXISTS(SELECT 1 FROM whitelist WHERE rangeDigits > 0 AND name != '' AND expiresAt IS NULL)")
    suspend fun hasNamedWhitelistRange(): Boolean

    @Query("SELECT * FROM whitelist WHERE expiresAt IS NULL ORDER BY isEmergency DESC, addedTimestamp DESC")
    suspend fun getPermanentWhitelist(): List<WhitelistEntry>

    // Numbers that never call the user
    @Query("SELECT * FROM inbound_only_numbers ORDER BY addedAt DESC")
    fun observeInboundOnlyNumbers(): Flow<List<InboundOnlyNumber>>

    @Query("SELECT * FROM inbound_only_numbers ORDER BY addedAt DESC")
    suspend fun getInboundOnlyNumbers(): List<InboundOnlyNumber>

    @Query("SELECT * FROM inbound_only_numbers WHERE number IN (:numbers) LIMIT 1")
    suspend fun findInboundOnly(numbers: List<String>): InboundOnlyNumber?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertInboundOnly(entry: InboundOnlyNumber)

    @Query("DELETE FROM inbound_only_numbers WHERE number IN (:numbers)")
    suspend fun deleteInboundOnly(numbers: List<String>): Int

    @Query("DELETE FROM inbound_only_numbers")
    suspend fun clearInboundOnly()

    // Labels from imported caller label lists, kept apart from blocking rows:
    // a label says who a number is, and only a spam-type one also blocks.
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertCallerLabels(labels: List<CallerLabel>)

    @Query("DELETE FROM caller_labels WHERE source = :source")
    suspend fun deleteCallerLabelsBySource(source: String)

    @Query("SELECT COUNT(*) FROM caller_labels WHERE source = :source")
    suspend fun getCallerLabelCountBySource(source: String): Int

    @Query("SELECT * FROM caller_labels WHERE source = :source")
    suspend fun getCallerLabelsBySource(source: String): List<CallerLabel>

    /** Every list's label for any of [numbers]; a number appears once per list at most. */
    @Query("SELECT * FROM caller_labels WHERE number IN (:numbers) LIMIT 100")
    suspend fun findCallerLabels(numbers: List<String>): List<CallerLabel>

    // Auto-cleanup
    @Query("DELETE FROM call_log WHERE timestamp < :before")
    suspend fun deleteLogOlderThan(before: Long)

    // SMS keyword rules
    @Query("SELECT * FROM sms_keyword_rules WHERE enabled = 1")
    suspend fun getActiveKeywordRules(): List<SmsKeywordRule>

    @Query("SELECT * FROM sms_keyword_rules ORDER BY id DESC")
    fun getAllKeywordRules(): Flow<List<SmsKeywordRule>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertKeywordRule(rule: SmsKeywordRule)

    @Query("SELECT keyword FROM sms_keyword_rules")
    suspend fun getAllKeywords(): List<String>

    /** Adds [rules] in one transaction, leaving any keyword already stored as it is. Returns the new ids, -1 for one left out. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertKeywordRulesIfAbsent(rules: List<SmsKeywordRule>): List<Long>

    @Query("DELETE FROM sms_keyword_rules WHERE id IN (:ids)")
    suspend fun deleteKeywordRules(ids: List<Long>)

    @Query("DELETE FROM sms_keyword_rules")
    suspend fun clearKeywordRules()

    @Delete
    suspend fun deleteKeywordRule(rule: SmsKeywordRule)

    @Query("UPDATE sms_keyword_rules SET enabled = :enabled WHERE id = :id")
    suspend fun setKeywordRuleEnabled(
        id: Long,
        enabled: Boolean,
    )

    // Grouped blocked numbers — count per number
    @Query("SELECT number, COUNT(*) as cnt FROM call_log WHERE wasBlocked = 1 GROUP BY number ORDER BY cnt DESC LIMIT :limit")
    suspend fun getGroupedBlockedNumbers(limit: Int = 50): List<NumberCount>

    // Search across log — escaped like above
    @Query(
        """SELECT * FROM call_log
              WHERE number LIKE '%' || :query || '%' ESCAPE '\'
                 OR reasonCode LIKE '%' || :query || '%' ESCAPE '\'
              ORDER BY timestamp DESC LIMIT :limit""",
    )
    fun searchLog(
        query: String,
        limit: Int,
    ): Flow<List<BlockedCall>>
}
