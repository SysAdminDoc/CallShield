package com.sysadmindoc.callshield.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import kotlinx.coroutines.flow.first

/** A contact saved on the phone: its name, every number it holds and where the Contacts app finds it. */
data class SavedContact(
    val name: String,
    val numbers: List<String>,
    val uri: Uri,
)

/**
 * "Keep private" on a contact's number page (#60). It copies the contact's
 * name and numbers to the trusted list, where the name is kept encrypted and
 * apps that read Contacts can't reach it, then opens the contact so the person
 * can delete it there. CallShield can't edit contacts and never deletes one.
 */
object KeepPrivate {
    /**
     * The contact holding [number], or null when there is none or contacts
     * can't be read. [number] itself leads the list, since Contacts also
     * matches a shorter spelling of it. Runs content queries: call it off the
     * main thread.
     */
    fun contactFor(
        context: Context,
        number: String,
    ): SavedContact? =
        try {
            val lookup = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
            val columns =
                arrayOf(
                    ContactsContract.PhoneLookup.CONTACT_ID,
                    ContactsContract.PhoneLookup.LOOKUP_KEY,
                    ContactsContract.PhoneLookup.DISPLAY_NAME,
                )
            context.contentResolver.query(lookup, columns, null, null, null)?.use { row ->
                if (!row.moveToFirst()) return null
                val id = row.getLong(0)
                val name = row.getString(2)?.takeIf { it.isNotBlank() } ?: return null
                val uri = ContactsContract.Contacts.getLookupUri(id, row.getString(1)) ?: return null
                SavedContact(name, (listOf(number) + numbersOf(context, id)).distinct(), uri)
            }
        } catch (_: Exception) {
            // No contacts permission, or a provider that fails the lookup.
            null
        }

    private fun numbersOf(
        context: Context,
        contactId: Long,
    ): List<String> {
        val columns =
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
            )
        return context.contentResolver
            .query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                columns,
                "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?",
                arrayOf(contactId.toString()),
                null,
            )?.use { rows ->
                buildList {
                    while (rows.moveToNext()) (rows.getString(0) ?: rows.getString(1))?.let(::add)
                }
            }.orEmpty()
    }

    /** How a copy went: [saved] of the contact's [total] numbers show a private name now. */
    data class Copied(
        val saved: Int,
        val total: Int,
    ) {
        /** Only then is it safe to delete the contact: a number left out would lose its name. */
        val all: Boolean get() = saved > 0 && saved == total
    }

    /**
     * Puts [contact]'s numbers on the trusted list under its name. An entry
     * already there keeps its own name, note and settings, a temporary one
     * becomes permanent, and a number the user blocked stays blocked and
     * counts as not saved.
     */
    suspend fun copy(
        repository: SpamRepository,
        contact: SavedContact,
    ): Copied {
        val blocked = repository.getUserBlockedNumbers().first().mapTo(HashSet()) { it.number }
        val (usable, unusable) = contact.numbers.partition { repository.normalizeNumber(it).isNotBlank() }
        val numbers = usable.map(repository::normalizeNumber).distinctBy { repository.lookupForms(it).toSet() }
        val saved =
            numbers
                .filter { number -> repository.lookupForms(number).none(blocked::contains) }
                .count { number ->
                    val temporary = repository.trustedEntryFor(number)?.takeIf { it.expiresAt != null }
                    repository.addToWhitelist(
                        number,
                        description = temporary?.description.orEmpty(),
                        keepLocal = true,
                        name = contact.name.takeIf { temporary?.name.isNullOrBlank() },
                    )
                    repository.privateNameFor(number) != null
                }
        return Copied(saved = saved, total = numbers.size + unusable.distinct().size)
    }

    /** Opens [contact] in the Contacts app. */
    fun openIntent(contact: SavedContact): Intent = Intent(Intent.ACTION_VIEW, contact.uri)
}
