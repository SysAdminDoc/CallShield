package com.sysadmindoc.callshield.ui

import com.sysadmindoc.callshield.domain.model.BlockReasonGroup

/**
 * A user-facing status line plus whether it represents success. Carrying the
 * boolean means the UI never has to sniff the (localized) message text with
 * `startsWith("Restored ")` / `startsWith("Applied")` to pick success vs error
 * styling — that broke under non-English locales and the shipped pseudolocales.
 */
data class StatusMessage(
    val text: String,
    val success: Boolean,
)

/** One request from Statistics to open the Blocked log at [group], counting from [since]. */
data class LogDrillDown(
    val id: Int,
    val group: BlockReasonGroup,
    val since: Long,
)

sealed class SyncState {
    data object Idle : SyncState()

    data object Syncing : SyncState()

    data class Success(
        val message: String,
    ) : SyncState()

    data class Warning(
        val message: String,
    ) : SyncState()

    data class Error(
        val message: String,
    ) : SyncState()
}
