package com.sysadmindoc.callshield.data

import android.content.Context
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.BackupRestore.MAX_BACKUP_RESTORE_ROWS
import com.sysadmindoc.callshield.data.BackupRestore.RestoreFailure
import com.sysadmindoc.callshield.data.BackupRestore.RestoreValidation
import com.sysadmindoc.callshield.util.filterAsciiDigits

// What a restore says when a file can't be used, and how the numbers in one are cleaned.

private const val MIN_IMPORTED_DIGITS = 5

/** Length cap for a non-numeric log sender identity kept verbatim on restore. */
private const val MAX_LOG_IDENTITY_LEN = 64

internal fun PortableBackupCrypto.DecryptionResult.Invalid.message(context: Context): String =
    when (reason) {
        PortableBackupCrypto.InvalidReason.TOO_LARGE -> {
            context.getString(R.string.backup_restore_file_too_large)
        }

        PortableBackupCrypto.InvalidReason.UNSUPPORTED_VERSION -> {
            context.getString(R.string.backup_restore_encryption_version_unsupported)
        }

        PortableBackupCrypto.InvalidReason.AUTHENTICATION_FAILED -> {
            context.getString(R.string.backup_restore_decryption_failed)
        }

        PortableBackupCrypto.InvalidReason.INVALID_FORMAT -> {
            context.getString(R.string.backup_restore_encrypted_invalid)
        }
    }

internal fun RestoreValidation.Invalid.message(context: Context): String =
    when (failure) {
        RestoreFailure.INVALID_FORMAT -> {
            context.getString(R.string.backup_restore_invalid_format)
        }

        RestoreFailure.WRONG_APP -> {
            context.getString(R.string.backup_restore_wrong_app)
        }

        RestoreFailure.UNSUPPORTED_VERSION -> {
            context.getString(R.string.backup_restore_unsupported_version, version ?: -1)
        }

        RestoreFailure.EMPTY -> {
            context.getString(R.string.backup_restore_no_data)
        }

        RestoreFailure.TOO_MANY_ITEMS -> {
            context.getString(R.string.backup_restore_too_many_items, MAX_BACKUP_RESTORE_ROWS)
        }

        RestoreFailure.NO_VALID_ITEMS -> {
            context.getString(R.string.backup_restore_no_valid_items)
        }
    }

internal fun normalizeImportedNumber(rawNumber: String): String? {
    val trimmed = rawNumber.trim()
    val digits = filterAsciiDigits(trimmed)
    if (digits.length !in MIN_IMPORTED_DIGITS..15) {
        return null
    }
    return if (trimmed.startsWith("+")) "+$digits" else digits
}

/**
 * Log-row sender identity. Unlike [normalizeImportedNumber], accepts a
 * non-numeric alphanumeric sender ID (e.g. "BANK-ALERT") or a hashed opaque
 * sender — these are legitimate `call_log.number` values that a phone-number
 * normalizer would drop, silently losing SMS history on a backup round-trip.
 * Length-capped so a hostile backup can't inject an oversized string;
 * malformed pure-digit strings still fall through to null.
 */
internal fun normalizeImportedLogIdentity(rawNumber: String): String? {
    normalizeImportedNumber(rawNumber)?.let { return it }
    val trimmed = rawNumber.trim()
    val hasNonDigit = trimmed.any { it !in '0'..'9' && it != '+' }
    return if (trimmed.isNotBlank() && hasNonDigit) trimmed.take(MAX_LOG_IDENTITY_LEN) else null
}
