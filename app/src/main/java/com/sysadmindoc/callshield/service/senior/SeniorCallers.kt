package com.sysadmindoc.callshield.service.senior

import android.Manifest
import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import android.util.Log
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.openedPrivateFields
import com.sysadmindoc.callshield.data.model.WhitelistEntry
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import com.sysadmindoc.callshield.data.PhoneFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Who's calling, as senior care says it out loud. */
internal sealed interface SeniorCaller {
    data class Named(
        val name: String,
    ) : SeniorCaller

    /** On the allow list with no description to read out. */
    data object Trusted : SeniorCaller

    /** CallShield flagged the call but let it ring. */
    data object PossibleSpam : SeniorCaller

    data object Unknown : SeniorCaller

    companion object {
        /** A contact's name first, then the allow-list description, then CallShield's verdict. */
        fun pick(
            contactName: String?,
            trusted: WhitelistEntry?,
            flagged: Boolean,
        ): SeniorCaller =
            when {
                !contactName.isNullOrBlank() -> Named(contactName.trim())
                trusted != null && trusted.description.isNotBlank() -> Named(trusted.description.trim())
                trusted != null -> Trusted
                flagged -> PossibleSpam
                else -> Unknown
            }

        /** Who a missed-call reminder names: a contact or an allow-listed number, or nobody (no reminder). */
        fun forReminder(
            contactName: String?,
            trusted: WhitelistEntry?,
            number: String,
        ): String? =
            when {
                !contactName.isNullOrBlank() -> contactName.trim()
                trusted != null && trusted.description.isNotBlank() -> trusted.description.trim()
                trusted != null -> number
                else -> null
            }
    }
}

internal object SeniorCallers {
    private const val TAG = "SeniorCallers"

    fun announcement(
        context: Context,
        caller: SeniorCaller,
    ): String =
        when (caller) {
            is SeniorCaller.Named -> context.getString(R.string.senior_say_call_from, caller.name)
            SeniorCaller.Trusted -> context.getString(R.string.senior_say_call_trusted)
            SeniorCaller.PossibleSpam -> context.getString(R.string.senior_say_possible_spam)
            SeniorCaller.Unknown -> context.getString(R.string.senior_say_unknown_caller)
        }

    /** What to say for a phone call from [number] ("" when the caller hid it). */
    suspend fun forCall(
        context: Context,
        number: String,
        flagged: Boolean,
    ): SeniorCaller {
        if (number.isBlank()) return if (flagged) SeniorCaller.PossibleSpam else SeniorCaller.Unknown
        return SeniorCaller.pick(contactName(context, number), trustedEntry(context, number), flagged)
    }

    /** The name a reminder for a missed call from [number] uses, or null when it gets no reminder. */
    suspend fun forReminder(
        context: Context,
        number: String,
        cachedName: String?,
    ): String? {
        if (number.isBlank()) return null
        val contact = cachedName?.takeIf { it.isNotBlank() } ?: contactName(context, number)
        val trusted = if (contact == null) trustedEntry(context, number) else null
        return SeniorCaller.forReminder(contact, trusted, PhoneFormatter.formatIsolated(number))
    }

    suspend fun contactName(
        context: Context,
        number: String,
    ): String? {
        if (!CallShieldPermissions.isPermissionGranted(context, Manifest.permission.READ_CONTACTS)) return null
        return withContext(Dispatchers.IO) {
            try {
                val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
                context.contentResolver
                    .query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
                    ?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0)?.takeIf { it.isNotBlank() } else null }
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                Log.w(TAG, "Couldn't look up the contact", e)
                null
            }
        }
    }

    suspend fun trustedEntry(
        context: Context,
        number: String,
    ): WhitelistEntry? =
        try {
            val repo = SpamRepository.getInstance(context)
            val normalized = repo.normalizeNumber(number)
            if (normalized.isBlank()) {
                null
            } else {
                // Runs after the call is answered or left ringing, so opening the sealed name here is off the screening path.
                repo.lookupForms(normalized).firstNotNullOfOrNull { repo.activeWhitelistEntry(it) }?.openedPrivateFields()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't read the allow list", e)
            null
        }
}
