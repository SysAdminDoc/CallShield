package com.sysadmindoc.callshield.data

import android.content.ContentResolver
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract

/**
 * A messenger a call button can start a call in (#57), in the order the
 * buttons show. Each package is named in the manifest's queries block, or
 * Android 11+ hides it (ManifestQueriesTest). The app's contacts account is
 * its package name, which is how its own call rows are found.
 */
enum class MessengerApp(
    val packageName: String,
    /** Shown when Android can't give the app's own label. */
    val stableName: String,
) {
    MAX("ru.oneme.app", "MAX"),
    WHATSAPP("com.whatsapp", "WhatsApp"),
    TELEGRAM(TelegramPackage.NAME, "Telegram"),
    ;

    val accountType: String get() = packageName

    companion object {
        fun forPackage(packageName: String?): MessengerApp? = entries.firstOrNull { it.packageName == packageName }
    }
}

/** One of a contact's rows in ContactsContract.Data. */
internal data class ContactDataRow(
    val id: Long,
    val mimeType: String,
    /** DATA1, which for WhatsApp holds the number the row calls. */
    val data1: String? = null,
    /** DATA3, the line the contacts app shows for the row. */
    val summary: String? = null,
)

/** What a messenger button opens, and how it got there. */
internal sealed class MessengerCallTarget {
    abstract val intent: Intent

    /** The app's own call row on the contact: the call starts in the app. */
    data class CallRow(
        override val intent: Intent,
    ) : MessengerCallTarget()

    /** No call row: a chat with the number, or the app itself. */
    data class Fallback(
        override val intent: Intent,
    ) : MessengerCallTarget()
}

internal object MessengerCalls {
    val packageNames: Set<String> = MessengerApp.entries.mapTo(linkedSetOf()) { it.packageName }

    private const val MATCH_DIGITS = 7

    /**
     * The buttons to show: catalog apps that are [installed] and not
     * switched off, in catalog order, with [preferred] moved to the front.
     */
    fun visible(
        installed: Set<String>,
        switchedOff: Set<String>,
        preferred: String? = null,
    ): List<MessengerApp> {
        val shown = MessengerApp.entries.filter { it.packageName in installed && it.packageName !in switchedOff }
        val first = shown.firstOrNull { it.packageName == preferred } ?: return shown
        return listOf(first) + (shown - first)
    }

    /** A voice call row, not a video call or a chat row. */
    fun isVoiceCallMime(mimeType: String): Boolean {
        val mime = mimeType.lowercase()
        return ("call" in mime || "voip" in mime) && "video" !in mime
    }

    /**
     * The voice call row among [rows] for [number]. A row that names another of
     * the contact's numbers is never used, and neither is a guess: between
     * several rows that name none (Telegram hides some numbers), or for the only
     * one when the contact has other numbers it could belong to
     * ([hasOneNumber]). Null opens a chat with [number] instead. Numbers are
     * compared whole, since a contact's work and home numbers can share their
     * last seven digits, and [homes] are the phone's own countries.
     */
    fun pickCallRow(
        rows: List<ContactDataRow>,
        number: String,
        homes: List<String> = emptyList(),
        hasOneNumber: () -> Boolean = { true },
    ): ContactDataRow? {
        val calls = rows.filter { isVoiceCallMime(it.mimeType) }
        return calls.firstOrNull { row -> namedNumbers(row).any { CallTimeLimitPolicy.sameNumber(it, number, homes) } }
            ?: calls.singleOrNull()?.takeIf { namedNumbers(it).isEmpty() && hasOneNumber() }
    }

    /**
     * The numbers [row] says it calls. DATA1 is only a number in WhatsApp's
     * "number@server", where it starts with the country code; in Telegram it's
     * a user ID.
     */
    private fun namedNumbers(row: ContactDataRow): List<String> =
        listOfNotNull(
            row.summary?.let { (if ('+' in it) "+" else "") + digits(it) },
            row.data1
                ?.takeIf { "@" in it }
                ?.let { "+" + digits(it.substringBefore('@').substringBefore(':')) },
        ).filter { digits(it).length >= MATCH_DIGITS }

    /** Opens a contact's call row in [app], installed as [packageName], which starts the call there. */
    fun callRowIntent(
        app: MessengerApp,
        row: ContactDataRow,
        packageName: String = app.packageName,
    ): Intent =
        Intent(Intent.ACTION_VIEW)
            .setDataAndType(ContentUris.withAppendedId(ContactsContract.Data.CONTENT_URI, row.id), row.mimeType)
            .setPackage(packageName)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /**
     * A chat with [number] in [app] when the app has a link for one, else
     * the app itself; null when the app has neither (not installed).
     * [number] should be in international form: the links take digits only.
     */
    fun fallbackIntent(
        app: MessengerApp,
        number: String,
        packageManager: PackageManager,
    ): Intent? {
        val digits = digits(number)
        val packageName = installedName(app, packageManager)
        val link =
            when (app) {
                MessengerApp.WHATSAPP -> "https://wa.me/$digits"
                MessengerApp.TELEGRAM -> "tg://resolve?phone=$digits"
                MessengerApp.MAX -> null
            }
        val intent =
            if (link != null && digits.isNotEmpty()) {
                Intent(Intent.ACTION_VIEW, Uri.parse(link)).setPackage(packageName)
            } else {
                packageManager.getLaunchIntentForPackage(packageName) ?: return null
            }
        return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun installedName(
        app: MessengerApp,
        packageManager: PackageManager,
    ): String = TelegramPackage.installed(packageManager, app.packageName)?.packageName ?: app.packageName

    /**
     * The call row when [canReadContacts] and the number belongs to a
     * contact with one, otherwise the fallback. Reads the contacts provider,
     * so call it off the main thread.
     */
    @Suppress("TooGenericExceptionCaught")
    fun target(
        app: MessengerApp,
        number: String,
        canReadContacts: Boolean,
        resolver: ContentResolver,
        packageManager: PackageManager,
        homes: List<String> = emptyList(),
    ): MessengerCallTarget? {
        if (canReadContacts) {
            val row =
                try {
                    val contacts = contactIds(resolver, number)
                    pickCallRow(contactRows(resolver, app, contacts), number, homes) { hasOneNumber(resolver, contacts, homes) }
                } catch (e: Exception) {
                    // A contacts provider that refuses or fails leaves the fallback.
                    android.util.Log.w("MessengerCalls", "Contact call rows unreadable", e)
                    null
                }
            if (row != null) return MessengerCallTarget.CallRow(callRowIntent(app, row, installedName(app, packageManager)))
        }
        return fallbackIntent(app, number, packageManager)?.let { MessengerCallTarget.Fallback(it) }
    }

    /** The contacts [number] belongs to. */
    private fun contactIds(
        resolver: ContentResolver,
        number: String,
    ): List<Long> {
        if (number.isBlank()) return emptyList()
        return longColumn(
            resolver,
            Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number)),
            ContactsContract.PhoneLookup._ID,
            null,
            null,
        )
    }

    /** Whether every phone number saved on [contactIds] is the same one, however it's spelled. */
    private fun hasOneNumber(
        resolver: ContentResolver,
        contactIds: List<Long>,
        homes: List<String>,
    ): Boolean {
        val numbers = mutableListOf<String>()
        resolver
            .query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} IN (${contactIds.joinToString(",")})",
                null,
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val saved = cursor.getString(0) ?: continue
                    if (numbers.none { CallTimeLimitPolicy.sameNumber(it, saved, homes) }) numbers += saved
                }
            }
        return numbers.size <= 1
    }

    /** [app]'s Data rows on [contactIds], found by the app's account type. */
    private fun contactRows(
        resolver: ContentResolver,
        app: MessengerApp,
        contactIds: List<Long>,
    ): List<ContactDataRow> {
        if (contactIds.isEmpty()) return emptyList()
        val rawIds =
            longColumn(
                resolver,
                ContactsContract.RawContacts.CONTENT_URI,
                ContactsContract.RawContacts._ID,
                "${ContactsContract.RawContacts.CONTACT_ID} IN (${contactIds.joinToString(",")}) AND " +
                    "${ContactsContract.RawContacts.ACCOUNT_TYPE} = ?",
                arrayOf(app.accountType),
            )
        if (rawIds.isEmpty()) return emptyList()
        val rows = mutableListOf<ContactDataRow>()
        resolver
            .query(
                ContactsContract.Data.CONTENT_URI,
                arrayOf(
                    ContactsContract.Data._ID,
                    ContactsContract.Data.MIMETYPE,
                    ContactsContract.Data.DATA1,
                    ContactsContract.Data.DATA3,
                ),
                "${ContactsContract.Data.RAW_CONTACT_ID} IN (${rawIds.joinToString(",")})",
                null,
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val mime = cursor.getString(1) ?: continue
                    rows += ContactDataRow(cursor.getLong(0), mime, cursor.getString(2), cursor.getString(3))
                }
            }
        return rows
    }

    private fun longColumn(
        resolver: ContentResolver,
        uri: Uri,
        column: String,
        selection: String?,
        args: Array<String>?,
    ): List<Long> {
        val values = mutableListOf<Long>()
        resolver.query(uri, arrayOf(column), selection, args, null)?.use { cursor ->
            while (cursor.moveToNext()) values += cursor.getLong(0)
        }
        return values.distinct()
    }

    private fun digits(value: String): String = value.filter { it in '0'..'9' }
}

/**
 * The per-number choice of messenger (#57): "number=package" lines, oldest
 * first, at most [MAX_ENTRIES]. Setting one moves it to the end, and the
 * oldest goes when the list is full.
 */
internal object MessengerCallDefaults {
    const val MAX_ENTRIES = 200

    fun decode(stored: String?): LinkedHashMap<String, String> {
        val map = LinkedHashMap<String, String>()
        stored.orEmpty().lineSequence().forEach { line ->
            val split = line.lastIndexOf('=')
            if (split <= 0) return@forEach
            val number = line.substring(0, split).trim()
            val packageName = line.substring(split + 1).trim()
            if (number.isNotEmpty() && MessengerApp.forPackage(packageName) != null) {
                map.remove(number)
                map[number] = packageName
            }
        }
        while (map.size > MAX_ENTRIES) map.remove(map.keys.first())
        return map
    }

    fun encode(map: Map<String, String>): String = map.entries.joinToString("\n") { "${it.key}=${it.value}" }

    /** [map] with [number] set to [packageName], or cleared when it's null. */
    fun with(
        map: Map<String, String>,
        number: String,
        packageName: String?,
    ): LinkedHashMap<String, String> {
        val next = LinkedHashMap(map)
        next.remove(number)
        if (packageName != null && MessengerApp.forPackage(packageName) != null) next[number] = packageName
        while (next.size > MAX_ENTRIES) next.remove(next.keys.first())
        return next
    }
}
