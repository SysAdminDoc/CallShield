package com.sysadmindoc.callshield.data.model

import com.squareup.moshi.JsonClass
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

@JsonClass(generateAdapter = true)
data class ExternalBlocklistSubscription(
    val id: String,
    val label: String,
    val url: String,
    val enabled: Boolean = true,
    val lastSyncedAt: Long = 0L,
    val lastNumberCount: Int = 0,
    val lastAdded: Int = 0,
    val lastRemoved: Int = 0,
    /** Why the last refresh kept the previous copy, as ListRefreshProblem saves it, or "". */
    val lastError: String = "",
    /** Hours between refreshes that the list declares in an `Expires:` line, or 0 for none. */
    val declaredRefreshHours: Int = 0,
    /** The last fetch, successful or not. Paces retries of a list that keeps failing. */
    val lastAttemptAt: Long = 0L,
    /** How to read the list's national numbers, for a list added from the catalog. */
    val numberPlan: ListNumberPlan? = null,
    /** The catalog entry it was added from, or "" for a typed URL. */
    val catalogId: String = "",
    /** [KIND_BLOCKLIST], or [KIND_LABELS] for a caller label list. */
    val kind: String = KIND_BLOCKLIST,
    /** "" for a list read as text, or [FORMAT_YACB] for a YACB database archive. */
    val format: String = "",
    /** Numbers a label list labels, blocking ones included. Blocklists keep 0. */
    val lastLabelCount: Int = 0,
    /** Only rows with at least this many reports are used, one of [MIN_REPORTS_CHOICES]. 1 uses them all. */
    val minReports: Int = 1,
    /** Whether the list said how many reports its rows have, the last time it was read. */
    val countsReports: Boolean = false,
    /** Numbers the last read left out for having fewer than [minReports] reports. */
    val lastBelowFloor: Int = 0,
) {
    val source: String get() = sourceFor(id)

    val isLabelList: Boolean get() = kind == KIND_LABELS

    /**
     * Imported from a file rather than a link: there's nothing to fetch again,
     * so it never refreshes and can't be switched back on, only imported again.
     */
    val isFromFile: Boolean get() = url.isBlank()

    /**
     * Only the host the list comes from, which is all a settings row has room
     * for. Read with the parser that fetches the list, which accepts addresses
     * java.net.URI can't read, and never the whole address, which can carry a
     * token in its query.
     */
    val host: String get() = url.toHttpUrlOrNull()?.host.orEmpty()

    companion object {
        const val SOURCE_PREFIX = "subscription:"
        const val KIND_BLOCKLIST = "blocklist"
        const val KIND_LABELS = "labels"
        const val FORMAT_YACB = "yacb"

        val MIN_REPORTS_CHOICES = listOf(1, 2, 3, 5)

        /** The choice that asks for at least [reports], or the highest one there is. */
        fun minReportsChoice(reports: Int): Int = MIN_REPORTS_CHOICES.firstOrNull { it >= reports } ?: MIN_REPORTS_CHOICES.last()

        fun sourceFor(id: String): String = "$SOURCE_PREFIX$id"
    }
}

data class ExternalBlocklistPreview(
    val id: String,
    val label: String,
    val url: String,
    val source: String,
    val format: String,
    val numberCount: Int,
    val added: Int,
    val removed: Int,
    val unchanged: Int,
    val skippedRows: Int,
    val blockedByOtherSources: Int,
    val kind: String = ExternalBlocklistSubscription.KIND_BLOCKLIST,
    /** For a label list, how many numbers it labels; [numberCount] is the ones it blocks. */
    val labelCount: Int = 0,
    /** Numbers a YACB database had worth keeping that didn't fit under the label list row cap. */
    val leftOutRows: Int = 0,
    /** Numbers left out because none of their rows has [minReports] reports. */
    val belowFloor: Int = 0,
    val minReports: Int = 1,
)

enum class ExternalBlocklistRefreshOutcome {
    REFRESHED,

    /** The download was empty or under half the list's size, so the last good rows stay. */
    HELD,
    FAILED,
}

data class ExternalBlocklistImportResult(
    val success: Boolean,
    val message: String,
    val preview: ExternalBlocklistPreview? = null,
    val subscription: ExternalBlocklistSubscription? = null,
    /** Strict offline mode is why nothing was fetched. */
    val offline: Boolean = false,
)
