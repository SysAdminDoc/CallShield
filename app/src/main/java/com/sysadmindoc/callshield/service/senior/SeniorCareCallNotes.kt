package com.sysadmindoc.callshield.service.senior

import java.util.concurrent.ConcurrentHashMap

/**
 * What call screening decided about a call it let ring, kept for the moment
 * the phone starts ringing: senior care says "Possible spam" for a flagged
 * call and stays out of the way of one CallShield silenced. Screening writes
 * from its own thread, in well under its deadline; the ring reads on the main
 * thread a moment later.
 */
internal object SeniorCareCallNotes {
    private const val FRESH_MS = 60_000L
    private const val MATCH_DIGITS = 10
    private const val MIN_MATCH_DIGITS = 7

    data class Note(
        val flagged: Boolean,
        val silenced: Boolean,
        val at: Long,
    )

    private val notes = ConcurrentHashMap<String, Note>()

    fun flagged(
        number: String,
        now: Long = System.currentTimeMillis(),
    ) = record(number, now) { it.copy(flagged = true) }

    fun silenced(
        number: String,
        now: Long = System.currentTimeMillis(),
    ) = record(number, now) { it.copy(silenced = true) }

    /**
     * The note for [number]. Without a number (an app without call log
     * access gets none), the one call screened in the last minute counts,
     * since that can only be the call ringing now.
     */
    fun find(
        number: String?,
        now: Long = System.currentTimeMillis(),
    ): Note? {
        notes.entries.removeIf { now - it.value.at > FRESH_MS }
        if (number.isNullOrBlank()) return notes.values.singleOrNull()
        val key = key(number) ?: return null
        notes[key]?.let { return it }
        return notes.entries
            .firstOrNull { (stored, _) ->
                minOf(stored.length, key.length) >= MIN_MATCH_DIGITS && (stored.endsWith(key) || key.endsWith(stored))
            }?.value
    }

    fun clear() = notes.clear()

    private fun record(
        number: String,
        now: Long,
        change: (Note) -> Note,
    ) {
        val key = key(number) ?: return
        notes.compute(key) { _, old ->
            val base = old?.takeIf { now - it.at <= FRESH_MS } ?: Note(flagged = false, silenced = false, at = now)
            change(base).copy(at = now)
        }
    }

    private fun key(number: String): String? = number.filter { it in '0'..'9' }.takeLast(MATCH_DIGITS).ifEmpty { null }
}
