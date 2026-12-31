package com.sysadmindoc.callshield.service.senior

import android.Manifest
import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import android.util.Log
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.PhoneFormatter
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.model.WhitelistEntry
import com.sysadmindoc.callshield.data.openedPrivateFields
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Who's calling, as senior care says it out loud. */
internal sealed interface SeniorCaller {
    data class Named(
        val name: String,
    ) : SeniorCaller

    /** On the allow list with no private name to read out. */
    data object Trusted : SeniorCaller

    /** CallShield flagged the call but let it ring. */
    data object PossibleSpam : SeniorCaller

    data object Unknown : SeniorCaller

    companion object {
        /**
         * A contact's name first, then the trusted number's private name, then
         * CallShield's verdict. The note stays private: it's never read out,
         * the same as the caller popup, which shows only the name.
         */
        fun pick(
            contactName: String?,
            trusted: WhitelistEntry?,
            flagged: Boolean,
        ): SeniorCaller =
            when {
                !contactName.isNullOrBlank() -> Named(contactName.trim())
                trusted != null && trusted.name.isNotBlank() -> Named(trusted.name.trim())
                trusted != null -> Trusted
                flagged -> PossibleSpam
                else -> Unknown
            }

        /** Who a missed-call reminder names: a contact or a trusted number, or nobody (no reminder). */
        fun forReminder(
            contactName: String?,
            trusted: WhitelistEntry?,
            number: String,
        ): String? =
            when {
                !contactName.isNullOrBlank() -> contactName.trim()
                trusted != null && trusted.name.isNotBlank() -> trusted.name.trim()
                trusted != null -> number
                else -> null
            }
    }
}

internal object SeniorCallers {
    private const val TAG = "SeniorCallers"
    private const val MAX_CONTACT_NUMBERS = 20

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
    ): SeniorCaller = forCall(context, number, flagged, if (number.isBlank()) null else trustedEntry(context, number))

    /** The same, with the allow-list entry for [number] already read. */
    suspend fun forCall(
        context: Context,
        number: String,
        flagged: Boolean,
        trusted: WhitelistEntry?,
    ): SeniorCaller {
        if (number.isBlank()) return if (flagged) SeniorCaller.PossibleSpam else SeniorCaller.Unknown
        return SeniorCaller.pick(contactName(context, number), trusted, flagged)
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

    /**
     * The pairs of [first] and [second] that one contact has both numbers of, so
     * calling Daughter's work number back counts for the call missed from her
     * mobile (#78). Empty without contacts access.
     */
    suspend fun sameContact(
        context: Context,
        first: Collection<String>,
        second: Collection<String>,
    ): Set<Pair<String, String>> {
        if (!CallShieldPermissions.isPermissionGranted(context, Manifest.permission.READ_CONTACTS)) return emptySet()
        val keys = (first + second).filter { it.isNotBlank() }.distinct().associateWith { contactKeys(context, it) }
        return first
            .flatMap { a -> second.map { b -> a to b } }
            .filterTo(mutableSetOf()) { (a, b) -> keys[a].orEmpty().any { it in keys[b].orEmpty() } }
    }

    private suspend fun contactKeys(
        context: Context,
        number: String,
    ): Set<String> =
        withContext(Dispatchers.IO) {
            try {
                val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
                val keys = mutableSetOf<String>()
                context.contentResolver
                    .query(uri, arrayOf(ContactsContract.PhoneLookup.LOOKUP_KEY), null, null, null)
                    ?.use { cursor -> while (cursor.moveToNext()) cursor.getString(0)?.takeIf { it.isNotBlank() }?.let { keys += it } }
                keys
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeException) {
                Log.w(TAG, "Couldn't look up the contact's key", e)
                emptySet()
            }
        }

    /**
     * Whether an app's caller shown as [name] is on the allow list: by the
     * private name an entry has, or by one of that contact's numbers. Those apps
     * post no number with a call.
     */
    suspend fun trustedByName(
        context: Context,
        name: String,
    ): Boolean {
        val wanted = name.trim()
        if (wanted.isEmpty()) return false
        val entries = SpamRepository.getInstance(context).getAllWhitelist().first()
        return entries.any { it.name.trim().equals(wanted, ignoreCase = true) } ||
            numbersOf(context, wanted).any { readTrustedEntry(context, it) != null }
    }

    private suspend fun numbersOf(
        context: Context,
        contactName: String,
    ): List<String> {
        if (!CallShieldPermissions.isPermissionGranted(context, Manifest.permission.READ_CONTACTS)) return emptyList()
        return withContext(Dispatchers.IO) {
            val numbers = mutableListOf<String>()
            context.contentResolver
                .query(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                    arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                    "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} = ?",
                    arrayOf(contactName),
                    null,
                )?.use { cursor ->
                    while (numbers.size < MAX_CONTACT_NUMBERS && cursor.moveToNext()) cursor.getString(0)?.let { numbers += it }
                }
            numbers
        }
    }

    suspend fun trustedEntry(
        context: Context,
        number: String,
    ): WhitelistEntry? =
        try {
            readTrustedEntry(context, number)
        } catch (e: CancellationException) {
            throw e
        } catch (e: RuntimeException) {
            Log.w(TAG, "Couldn't read the allow list", e)
            null
        }

    /** [trustedEntry] for a caller that has to tell "not on the list" from a list it couldn't read, which throws here. */
    suspend fun readTrustedEntry(
        context: Context,
        number: String,
    ): WhitelistEntry? {
        val repo = SpamRepository.getInstance(context)
        val normalized = repo.normalizeNumber(number)
        if (normalized.isBlank()) return null
        // Runs after the call is answered or left ringing, so opening the sealed name here is off the screening path.
        return repo.lookupForms(normalized).firstNotNullOfOrNull { repo.activeWhitelistEntry(it) }?.openedPrivateFields()
    }
}
