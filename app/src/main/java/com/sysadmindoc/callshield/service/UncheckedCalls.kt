package com.sysadmindoc.callshield.service

import android.Manifest
import android.app.role.RoleManager
import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.ContactsContract
import com.sysadmindoc.callshield.data.CallRingTimes
import com.sysadmindoc.callshield.data.EmergencyCallMemory
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.permissions.CallShieldPermissions
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * Calls that rang though CallShield never checked them, so Home can say so
 * instead of leaving people to think the blocker failed. Either Android didn't
 * hand the call over, or the check ran out of its five seconds or broke.
 *
 * Calls Android may leave out on purpose never count: contacts, withheld
 * numbers, and calls around an emergency call. Only the time and the reason
 * are kept, never the number.
 */
object UncheckedCalls {
    enum class Reason(
        internal val code: Char,
    ) {
        /** The phone rang and Android never asked about the call. */
        NOT_ASKED('N'),
        TIMED_OUT('T'),
        FAILED('F'),
    }

    data class Entry(
        val reason: Reason,
        val at: Long,
    )

    /** One could be chance, such as an update installing while the phone rang. */
    const val WORTH_TELLING = 2

    private const val PREFS = "unchecked_calls"
    private const val KEY_ENTRIES = "entries"
    private const val MAX_ENTRIES = 50
    private val KEEP_MS = TimeUnit.DAYS.toMillis(7)

    /** A withheld number has none, and no real caller has fewer. */
    private const val MIN_DIGITS = 3
    private const val EMERGENCY_MINUTES = 60

    /** Screening takes up to five seconds, and the ringing broadcast may come a while after. */
    private const val ASKED_MS = 60_000L
    private const val MAX_ASKED = 8

    /** Two notes this close are the same call, told twice by a phone with two SIMs. */
    private const val SAME_CALL_MS = 5_000L

    private data class Asked(
        val digits: String,
        val at: Long,
    )

    /** In memory only: if the app is killed mid-check, the call does ring unchecked. */
    private val asked = ArrayDeque<Asked>()
    private val lock = Any()

    internal var clock: () -> Long = System::currentTimeMillis
    internal var isScreening: (Context) -> Boolean = ::screeningIsOn

    /** Whether the number is a contact; null when that can't be told. */
    internal var isContact: (Context, String) -> Boolean? = ::savedInContacts

    /** Android asked about a call from [number]. */
    fun asked(number: String?) {
        synchronized(asked) {
            asked.addLast(Asked(CallRingTimes.digitsOf(number), clock()))
            while (asked.size > MAX_ASKED) asked.removeFirst()
        }
    }

    /** The phone rang for [number]. Reads settings and contacts, so call it off the main thread. */
    fun onRing(
        context: Context,
        number: String,
        at: Long,
    ) {
        val digits = CallRingTimes.digitsOf(number)
        val wasAsked =
            synchronized(asked) { asked.any { abs(at - it.at) <= ASKED_MS && (it.digits.isEmpty() || it.digits == digits) } }
        if (!wasAsked && digits.length >= MIN_DIGITS && isScreening(context)) note(context, number, Reason.NOT_ASKED, at)
    }

    /** A call from [number] rings unchecked for [reason]. Reads contacts, so call it off the main thread. */
    fun note(
        context: Context,
        number: String,
        reason: Reason,
        at: Long = clock(),
    ) {
        if (CallRingTimes.digitsOf(number).length < MIN_DIGITS) return
        if (EmergencyCallMemory.isWithin(context, EMERGENCY_MINUTES, at)) return
        if (isContact(context, number) != false) return
        synchronized(lock) {
            val kept = recent(context, at)
            if (kept.any { at - it.at < SAME_CALL_MS }) return
            val entries = (kept + Entry(reason, at)).takeLast(MAX_ENTRIES)
            prefs(context).edit().putString(KEY_ENTRIES, entries.joinToString(",") { "${it.reason.code}${it.at}" }).apply()
        }
    }

    /** The last seven days' unchecked calls, oldest first. Reads private storage, so call it off the main thread. */
    fun recent(
        context: Context,
        now: Long = clock(),
    ): List<Entry> =
        prefs(context)
            .getString(KEY_ENTRIES, null)
            .orEmpty()
            .split(',')
            .mapNotNull { stored ->
                val reason = Reason.entries.firstOrNull { it.code == stored.firstOrNull() }
                val at = stored.drop(1).toLongOrNull()
                if (reason == null || at == null) null else Entry(reason, at)
            }.filter { now - it.at in 0 until KEEP_MS }

    internal fun resetForTests(context: Context) {
        synchronized(asked) { asked.clear() }
        prefs(context).edit().clear().commit()
        clock = System::currentTimeMillis
        isScreening = ::screeningIsOn
        isContact = ::savedInContacts
    }

    /** With blocking off or the role gone, other parts of Home already say calls aren't checked. */
    private fun screeningIsOn(context: Context): Boolean =
        CallShieldPermissions.hasCallScreeningRole(context.getSystemService(Context.ROLE_SERVICE) as? RoleManager) &&
            runBlocking { SpamRepository.getInstance(context).blockCallsEnabled.first() }

    private fun savedInContacts(
        context: Context,
        number: String,
    ): Boolean? {
        if (!CallShieldPermissions.isPermissionGranted(context, Manifest.permission.READ_CONTACTS)) return null
        val uri = Uri.withAppendedPath(ContactsContract.PhoneLookup.CONTENT_FILTER_URI, Uri.encode(number))
        return try {
            context.contentResolver.query(uri, arrayOf(ContactsContract.PhoneLookup._ID), null, null, null)?.use { it.count > 0 }
        } catch (_: RuntimeException) {
            null
        }
    }

    private fun prefs(context: Context): SharedPreferences = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
