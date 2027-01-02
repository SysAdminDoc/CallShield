package com.sysadmindoc.callshield.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import com.sysadmindoc.callshield.data.CorruptionRescue
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.data.model.*

/** Single source of truth for the Room database version. */
const val DB_VERSION = 29
private const val DB_VERSION_9 = 9
private const val DB_VERSION_10 = 10
private const val DB_VERSION_11 = 11
private const val DB_VERSION_12 = 12
private const val DB_VERSION_13 = 13
private const val DB_VERSION_14 = 14
private const val DB_VERSION_15 = 15
private const val DB_VERSION_16 = 16
private const val DB_VERSION_17 = 17
private const val DB_VERSION_18 = 18
private const val DB_VERSION_19 = 19
private const val DB_VERSION_20 = 20
private const val DB_VERSION_21 = 21
private const val DB_VERSION_22 = 22
private const val DB_VERSION_23 = 23
private const val DB_VERSION_24 = 24
private const val DB_VERSION_25 = 25
private const val DB_VERSION_26 = 26
private const val DB_VERSION_27 = 27
private const val DB_VERSION_28 = 28

/**
 * v5 → v6: Add `isEmergency INTEGER NOT NULL DEFAULT 0` to the whitelist
 * table so users can flag a subset of whitelist entries as emergency
 * contacts that always ring through regardless of quiet hours,
 * aggressive mode, blocklist, etc. Default 0 so existing whitelist rows
 * retain their current behavior.
 */
val MIGRATION_5_6 =
    object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE whitelist ADD COLUMN isEmergency INTEGER NOT NULL DEFAULT 0")
        }
    }

/**
 * v6 → v7: Add the `hash_wildcard_rules` table for Saracroche-style
 * length-locked `#` wildcard patterns (see data/HashWildcardMatcher.kt).
 *
 * These live in their own table (not reused from `wildcard_rules`)
 * because `#` patterns and `*`/regex patterns have genuinely different
 * semantics:
 *   - `#` is length-locked; `*` is variable-length.
 *   - `#` matches exactly one digit; `*` matches any substring.
 *   - `#` patterns expose a coverage count (10^N) that glob/regex
 *     patterns can't compute in general.
 *
 * Keeping them separate means the rule-edit UI can show each rule type
 * with its own semantics rather than a confusing "isHashPattern: Boolean"
 * flag on a shared row.
 */
val MIGRATION_6_7 =
    object : Migration(6, 7) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `hash_wildcard_rules` (
                    `id` INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT,
                    `pattern` TEXT NOT NULL,
                    `description` TEXT NOT NULL DEFAULT '',
                    `enabled` INTEGER NOT NULL DEFAULT 1,
                    `addedTimestamp` INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_hash_wildcard_rules_pattern` " +
                    "ON `hash_wildcard_rules`(`pattern`)",
            )
        }
    }

/**
 * v7 → v8: Add A7 per-rule schedule gating to `hash_wildcard_rules`.
 *
 * Three plain columns rather than an @Embedded TimeSchedule because the
 * sentinel is `scheduleDays == 0` → "no gating" (see data/TimeSchedule.kt),
 * which means a rule inserted without schedule columns (legacy row after
 * this migration) still behaves as "always active" without any special
 * handling. Default values ensure the ALTER is safe.
 */
val MIGRATION_7_8 =
    object : Migration(7, 8) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE hash_wildcard_rules ADD COLUMN scheduleDays INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE hash_wildcard_rules ADD COLUMN scheduleStartHour INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE hash_wildcard_rules ADD COLUMN scheduleEndHour INTEGER NOT NULL DEFAULT 0")
        }
    }

/**
 * v8 → v9: Extend the A7 schedule gating to the remaining rule tables —
 * `wildcard_rules` (glob/regex) and `sms_keyword_rules`. Same three
 * columns, same `DEFAULT 0` sentinel → "no gating, always active".
 *
 * Additive ALTER statements keep existing rows untouched; users who
 * haven't set a schedule experience identical pre-v9 behaviour.
 */
val MIGRATION_8_9 =
    object : Migration(8, 9) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE wildcard_rules ADD COLUMN scheduleDays INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE wildcard_rules ADD COLUMN scheduleStartHour INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE wildcard_rules ADD COLUMN scheduleEndHour INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE sms_keyword_rules ADD COLUMN scheduleDays INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE sms_keyword_rules ADD COLUMN scheduleStartHour INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE sms_keyword_rules ADD COLUMN scheduleEndHour INTEGER NOT NULL DEFAULT 0")
        }
    }

/**
 * v9 -> v10: Add a durable, idempotent pending-log queue for blocked calls.
 *
 * CallScreeningService still answers Android immediately, but now inserts a
 * tiny pending row first. A follow-up worker consumes that row into `call_log`.
 * The nullable unique `logKey` on final call-log rows prevents duplicate log
 * entries if a retry races with an already-consumed pending row.
 */
val MIGRATION_9_10 =
    object : Migration(DB_VERSION_9, DB_VERSION_10) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE call_log ADD COLUMN logKey TEXT")
            db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_call_log_logKey` ON `call_log`(`logKey`)")
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `pending_blocked_call_logs` (
                    `idempotencyKey` TEXT NOT NULL,
                    `number` TEXT NOT NULL,
                    `timestamp` INTEGER NOT NULL,
                    `type` TEXT NOT NULL,
                    `isCall` INTEGER NOT NULL,
                    `smsBody` TEXT,
                    `matchReason` TEXT NOT NULL,
                    `confidence` INTEGER NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    `attempts` INTEGER NOT NULL,
                    `nextAttemptAt` INTEGER NOT NULL,
                    PRIMARY KEY(`idempotencyKey`)
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_pending_blocked_call_logs_createdAt` " +
                    "ON `pending_blocked_call_logs`(`createdAt`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_pending_blocked_call_logs_nextAttemptAt` " +
                    "ON `pending_blocked_call_logs`(`nextAttemptAt`)",
            )
        }
    }

/**
 * v10 -> v11: Add nullable expiry timestamps for temporary user decisions.
 *
 * `spam_numbers.expiresAt` scopes temporary block rows and temporary user-block
 * flags on synced rows. `whitelist.expiresAt` scopes temporary allow rows.
 * NULL keeps existing permanent block/allow semantics.
 */
val MIGRATION_10_11 =
    object : Migration(DB_VERSION_10, DB_VERSION_11) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE spam_numbers ADD COLUMN expiresAt INTEGER")
            db.execSQL("ALTER TABLE whitelist ADD COLUMN expiresAt INTEGER")
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_spam_numbers_expiresAt` " +
                    "ON `spam_numbers`(`expiresAt`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_whitelist_expiresAt` " +
                    "ON `whitelist`(`expiresAt`)",
            )
        }
    }

/** v12 -> v13: Add the singleton two-phase backup-restore journal. */
val MIGRATION_12_13 =
    object : Migration(DB_VERSION_12, DB_VERSION_13) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `restore_journal` (
                    `journalId` INTEGER NOT NULL,
                    `phase` TEXT NOT NULL,
                    `beforeSettingsJson` TEXT NOT NULL,
                    `desiredSettingsJson` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    PRIMARY KEY(`journalId`)
                )
                """.trimIndent(),
            )
        }
    }

/**
 * v13 -> v14: retain source evidence and independent feed freshness.
 *
 * Until 2026-09-22 this also created indexes on `evidenceExpiresAt`, which no
 * entity declares. Room's post-migration check then failed and rolled back on
 * every launch, so no database ever committed them and dropping the two
 * statements needs no version bump.
 */
val MIGRATION_13_14 =
    object : Migration(DB_VERSION_13, DB_VERSION_14) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE spam_numbers ADD COLUMN evidenceJson TEXT NOT NULL DEFAULT '[]'")
            db.execSQL("ALTER TABLE spam_numbers ADD COLUMN evidenceExpiresAt INTEGER")
            db.execSQL("ALTER TABLE spam_prefixes ADD COLUMN evidenceJson TEXT NOT NULL DEFAULT '[]'")
            db.execSQL("ALTER TABLE spam_prefixes ADD COLUMN evidenceExpiresAt INTEGER")
        }
    }

/** v14 -> v15: retain the responsible user-rule row on screening log entries. */
val MIGRATION_14_15 =
    object : Migration(DB_VERSION_14, DB_VERSION_15) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE call_log ADD COLUMN ruleId INTEGER")
            db.execSQL("ALTER TABLE pending_blocked_call_logs ADD COLUMN ruleId INTEGER")
            db.execSQL("ALTER TABLE call_log ADD COLUMN reasonCode TEXT NOT NULL DEFAULT 'unknown'")
            db.execSQL("ALTER TABLE pending_blocked_call_logs ADD COLUMN reasonCode TEXT NOT NULL DEFAULT 'unknown'")
            db.execSQL("UPDATE call_log SET reasonCode = ${reasonCodeSql("matchReason")}")
            db.execSQL("UPDATE pending_blocked_call_logs SET reasonCode = ${reasonCodeSql("matchReason")}")
        }
    }

/** v15 -> v16: retain bounded local neighbor-number campaign observations. */
val MIGRATION_15_16 =
    object : Migration(DB_VERSION_15, DB_VERSION_16) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `campaign_observations` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `number` TEXT NOT NULL,
                    `prefix` TEXT NOT NULL,
                    `observedAt` INTEGER NOT NULL,
                    `sourceIds` TEXT NOT NULL
                )
                """.trimIndent(),
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_campaign_observations_prefix_observedAt` " +
                    "ON `campaign_observations`(`prefix`, `observedAt`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_campaign_observations_observedAt` " +
                    "ON `campaign_observations`(`observedAt`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_campaign_observations_number_observedAt` " +
                    "ON `campaign_observations`(`number`, `observedAt`)",
            )
        }
    }

/** v16 -> v17: retain only the PASSporT origid correlation UUID on call logs. */
val MIGRATION_16_17 =
    object : Migration(DB_VERSION_16, DB_VERSION_17) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE call_log ADD COLUMN origid TEXT")
            db.execSQL("ALTER TABLE pending_blocked_call_logs ADD COLUMN origid TEXT")
        }
    }

/** v17 -> v18: retain privacy-safe checker cutoff/error diagnostics. */
val MIGRATION_17_18 =
    object : Migration(DB_VERSION_17, DB_VERSION_18) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE call_log ADD COLUMN pipelineDiagnostic TEXT")
            db.execSQL("ALTER TABLE pending_blocked_call_logs ADD COLUMN pipelineDiagnostic TEXT")
        }
    }

/** v18 -> v19: let an allow-list entry cover the numbers that differ only in their last digits. */
val MIGRATION_18_19 =
    object : Migration(DB_VERSION_18, DB_VERSION_19) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE whitelist ADD COLUMN rangeDigits INTEGER NOT NULL DEFAULT 0")
        }
    }

/** v19 -> v20: numbers found in flagged texts, so a callback to one can be held. */
val MIGRATION_19_20 =
    object : Migration(DB_VERSION_19, DB_VERSION_20) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `flagged_text_numbers` " +
                    "(`number` TEXT NOT NULL, `sender` TEXT NOT NULL, `seenAt` INTEGER NOT NULL, PRIMARY KEY(`number`, `sender`))",
            )
        }
    }

/** v20 -> v21: when the user blocked each number, so the blocklist can sort newest first. */
val MIGRATION_20_21 =
    object : Migration(DB_VERSION_20, DB_VERSION_21) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE spam_numbers ADD COLUMN blockedAt INTEGER")
        }
    }

/** v21 -> v22: numbers the user says never call them, like a bank's published line. */
val MIGRATION_21_22 =
    object : Migration(DB_VERSION_21, DB_VERSION_22) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `inbound_only_numbers` " +
                    "(`number` TEXT NOT NULL, `description` TEXT NOT NULL, `addedAt` INTEGER NOT NULL, PRIMARY KEY(`number`))",
            )
        }
    }

/** v22 -> v23: a private name the user gives a trusted caller. */
val MIGRATION_22_23 =
    object : Migration(DB_VERSION_22, DB_VERSION_23) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE whitelist ADD COLUMN name TEXT NOT NULL DEFAULT ''")
        }
    }

/** v23 -> v24: labels from imported caller label lists, one per number per list. */
val MIGRATION_23_24 =
    object : Migration(DB_VERSION_23, DB_VERSION_24) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE TABLE IF NOT EXISTS `caller_labels` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`number` TEXT NOT NULL, `label` TEXT NOT NULL, `category` TEXT NOT NULL, `source` TEXT NOT NULL)",
            )
            db.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS `index_caller_labels_source_number` ON `caller_labels` (`source`, `number`)",
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_caller_labels_number` ON `caller_labels` (`number`)")
        }
    }

/** v24 -> v25: targeted indexes on spam_numbers for user blocks, sync-by-source, and paged browsing. */
val MIGRATION_24_25 =
    object : Migration(DB_VERSION_24, DB_VERSION_25) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_spam_numbers_isUserBlocked_number` " +
                    "ON `spam_numbers` (`isUserBlocked`, `number`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_spam_numbers_source` " +
                    "ON `spam_numbers` (`source`)",
            )
            db.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_spam_numbers_reports_id` " +
                    "ON `spam_numbers` (`reports`, `id`)",
            )
        }
    }

/**
 * v25 -> v26: a trusted caller's reminder question (sealed like the private
 * name) and the file names of its private photo and ring sound, all empty for
 * the rows already there.
 */
val MIGRATION_25_26 =
    object : Migration(DB_VERSION_25, DB_VERSION_26) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE whitelist ADD COLUMN reminder TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE whitelist ADD COLUMN photoFile TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE whitelist ADD COLUMN ringFile TEXT NOT NULL DEFAULT ''")
        }
    }

/** v26 -> v27: remember which SIM a logged call came in on. */
val MIGRATION_26_27 =
    object : Migration(DB_VERSION_26, DB_VERSION_27) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE call_log ADD COLUMN simLabel TEXT")
            db.execSQL("ALTER TABLE pending_blocked_call_logs ADD COLUMN simLabel TEXT")
        }
    }

/** v27 -> v28: a keyword rule can ignore accents. Off for the rules already there, so none starts catching more. */
val MIGRATION_27_28 =
    object : Migration(DB_VERSION_27, DB_VERSION_28) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE sms_keyword_rules ADD COLUMN ignoreAccents INTEGER NOT NULL DEFAULT 0")
        }
    }

/** v28 -> v29: a wildcard or range rule can end on its own. The rules already there stay, with no end. */
val MIGRATION_28_29 =
    object : Migration(DB_VERSION_28, DB_VERSION) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL("ALTER TABLE wildcard_rules ADD COLUMN expiresAt INTEGER")
            db.execSQL("ALTER TABLE hash_wildcard_rules ADD COLUMN expiresAt INTEGER")
        }
    }

private fun reasonCodeSql(column: String): String =
    """
    CASE
        WHEN lower(trim($column)) LIKE 'rcs_%' THEN 'rcs_filter'
        WHEN lower(trim($column)) LIKE 'category_policy:%' THEN 'category_policy'
        WHEN lower(trim($column)) LIKE 'database%' THEN 'database'
        WHEN lower(trim($column)) LIKE 'db_prefix%' THEN 'db_prefix_expansion'
        WHEN lower(trim($column)) LIKE 'hash_wildcard%' THEN 'hash_wildcard'
        WHEN lower(trim($column)) LIKE 'wildcard%' THEN 'wildcard'
        WHEN lower(trim($column)) LIKE 'prefix%' THEN 'prefix'
        WHEN lower(trim($column)) LIKE 'heuristic%' THEN 'heuristic'
        WHEN lower(trim($column)) LIKE 'campaign_burst%' THEN 'campaign_burst'
        WHEN lower(trim($column)) LIKE 'hot_campaign%' THEN 'campaign_burst'
        WHEN lower(trim($column)) LIKE 'ml_scorer%' THEN 'ml_scorer'
        WHEN lower(trim($column)) LIKE 'known_spam_domain%' THEN 'spam_domain'
        WHEN lower(trim($column)) LIKE 'local_spam_domain%' THEN 'spam_domain'
        WHEN lower(trim($column)) LIKE 'spam_keywords%' THEN 'keyword'
        WHEN lower(trim($column)) LIKE 'sms_content%' THEN 'sms_content'
        WHEN lower(trim($column)) LIKE 'sms_burst%' THEN 'sms_burst'
        WHEN lower(trim($column)) IN (
            'emergency_floor', 'otp_floor', 'emergency_contact', 'manual_whitelist',
            'contact_whitelist', 'contacts_only', 'stir_shaken_trusted',
            'stir_shaken_failed', 'temporary_allow', 'temporary_block',
            'system_block_list', 'user_blocklist', 'hidden_number',
            'prefix', 'recently_dialed', 'answered_caller', 'emergency_callback',
            'repeated_urgent', 'caller_name_trust', 'caller_name', 'region_block',
            'campaign_recorder', 'time_block', 'frequency', 'push_alert',
            'sms_context', 'keyword', 'sms_content', 'rcs_filter', 'hot_list',
            'spam_domain', 'category_policy', 'pipeline_diagnostic', 'unknown'
        ) THEN lower(trim($column))
        ELSE 'unknown'
    END
    """.trimIndent()

@Database(
    entities = [
        SpamNumber::class,
        SpamPrefix::class,
        BlockedCall::class,
        WildcardRule::class,
        WhitelistEntry::class,
        SmsKeywordRule::class,
        HashWildcardRule::class,
        PendingBlockedCallLog::class,
        RestoreJournal::class,
        CampaignObservation::class,
        FlaggedTextNumber::class,
        InboundOnlyNumber::class,
        CallerLabel::class,
    ],
    version = DB_VERSION,
    exportSchema = true,
)
@TypeConverters(BlockReasonCodeConverters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun spamDao(): SpamDao

    companion object {
        @Volatile
        private var instance: AppDatabase? = null

        fun getInstance(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: builder(context.applicationContext, "callshield.db")
                    .build()
                    .also { instance = it }
            }

        /**
         * The database configuration that ships. `ExportedSchemaMigrationTest`
         * opens a database built from every exported schema through it, so the
         * JVM test gate checks this exact migration chain.
         */
        internal fun builder(
            context: Context,
            name: String,
            afterRebuild: () -> Unit = { CorruptionRescue.afterRebuild(context) },
        ): RoomDatabase.Builder<AppDatabase> =
            Room
                .databaseBuilder(context, AppDatabase::class.java, name)
                // SQLite deletes a damaged database on the spot; the user's own
                // rows are read out of it first and put back afterwards.
                .openHelperFactory(
                    RescuingOpenHelperFactory(
                        delegate = FrameworkSQLiteOpenHelperFactory(),
                        beforeDelete = { db -> CorruptionRescue.save(context, db) },
                        afterDelete = afterRebuild,
                    ),
                )
                // Destructive migration is restricted to legacy schema versions (1–4)
                // whose schemas were never exported, so retroactive Migration objects
                // cannot be written. From DB_VERSION 5 onward EVERY version bump
                // REQUIRES an explicit Migration — Room will throw
                // IllegalStateException at startup if one is missing instead of
                // silently wiping user data.
                .fallbackToDestructiveMigrationFrom(true, 1, 2, 3, 4)
                .addMigrations(
                    MIGRATION_5_6,
                    MIGRATION_6_7,
                    MIGRATION_7_8,
                    MIGRATION_8_9,
                    MIGRATION_9_10,
                    MIGRATION_10_11,
                    phoneIdentityMigration(PhoneIdentityCanonicalizer.fromContext(context)),
                    MIGRATION_12_13,
                    MIGRATION_13_14,
                    MIGRATION_14_15,
                    MIGRATION_15_16,
                    MIGRATION_16_17,
                    MIGRATION_17_18,
                    MIGRATION_18_19,
                    MIGRATION_19_20,
                    MIGRATION_20_21,
                    MIGRATION_21_22,
                    MIGRATION_22_23,
                    MIGRATION_23_24,
                    MIGRATION_24_25,
                    MIGRATION_25_26,
                    MIGRATION_26_27,
                    MIGRATION_27_28,
                    MIGRATION_28_29,
                )

        /** SQLite corruption messages that a rebuild can recover from. */
        private val CORRUPTION_MESSAGES =
            listOf(
                "database disk image is malformed",
                "file is not a database",
                "file is encrypted or is not a database",
            )

        /**
         * True when [t] (or any cause in its chain) indicates on-disk SQLite
         * corruption rather than a transient/logic error. Pure type/string
         * matching so it is unit-testable off-device without touching the
         * Android SQLite stack. The cause chain is walked with a depth bound
         * so a self-referential cause can't spin.
         */
        fun isCorruptionException(t: Throwable?): Boolean {
            var cur = t
            var depth = 0
            while (cur != null && depth < 12) {
                if (cur.javaClass.name.endsWith("SQLiteDatabaseCorruptException")) return true
                val msg = cur.message?.lowercase().orEmpty()
                if (CORRUPTION_MESSAGES.any { msg.contains(it) }) return true
                cur = cur.cause
                depth++
            }
            return false
        }
    }
}
