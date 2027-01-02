package com.sysadmindoc.callshield.data

import android.content.Context
import android.net.Uri
import android.provider.ContactsContract
import com.sysadmindoc.callshield.data.model.WhitelistEntry

/**
 * Which name the app shows for a caller.
 *
 * Precedence, highest first:
 *  1. The device contact's name. It's what the dialer shows and the name the
 *     user keeps up to date there, so a second name for the same number would
 *     only disagree with it.
 *  2. The private name the user gave the number on the trusted list, for
 *     callers they don't want in their contacts (a caregiver, a contractor).
 *  3. No name: the screen shows the formatted number.
 *
 * A label from an imported caller label list is never a name. It's someone
 * else's description of the number, so it shows on its own line as
 * "Label: X, from list Y" and never replaces either name.
 */
object CallerDisplayName {
    /** Longest private name kept; longer ones are cut, as an import's would be. */
    const val MAX_NAME_LENGTH = 80

    private val whitespace = Regex("\\s+")

    /** The name to show: [contactName] first, then [privateName], or null for none. */
    fun pick(
        contactName: String?,
        privateName: String?,
    ): String? = contactName?.trim()?.takeIf { it.isNotEmpty() } ?: privateName?.trim()?.takeIf { it.isNotEmpty() }

    /** One line of plain text, no control characters, at most [MAX_NAME_LENGTH] characters. */
    fun sanitize(raw: String): String =
        raw
            .filterNot { it.isISOControl() && !it.isWhitespace() }
            .replace(whitespace, " ")
            .trim()
            .take(MAX_NAME_LENGTH)
            .trim()

    /** Stored number to private name, for the trusted entries that have one. */
    fun namesByNumber(entries: List<WhitelistEntry>): Map<String, String> =
        entries
            .filter { it.name.isNotBlank() }
            .associate { it.number to it.name }

    /**
     * The device contact name for [number], or null when there is none,
     * contacts can't be read, or [number] is a text sender's name: the lookup
     * would go by the digits in it. Runs a content query: call it off the main thread.
     */
    fun contactName(
        context: Context,
        number: String,
    ): String? {
        if (!PhoneIdentityCanonicalizer.isPhoneSender(number)) return null
        return try {
            val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
            context.contentResolver
                .query(uri, arrayOf(ContactsContract.PhoneLookup.DISPLAY_NAME), null, null, null)
                ?.use { if (it.moveToFirst()) it.getString(0) else null }
                ?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            // No contacts permission, or a provider that fails the lookup.
            null
        }
    }

    /** The name to show for [number] by the precedence above. Does I/O; a database failure throws. */
    suspend fun resolve(
        context: Context,
        repository: SpamRepository,
        number: String,
    ): String? = contactName(context, number) ?: repository.privateNameFor(number)
}
