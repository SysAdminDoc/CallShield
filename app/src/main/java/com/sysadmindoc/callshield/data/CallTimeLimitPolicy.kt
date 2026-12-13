package com.sysadmindoc.callshield.data

/**
 * The rules of the call time limit: how long a call may run, which calls it
 * covers and what its warning offers. The timing and the hang-up itself live
 * in service/CallTimeLimit.
 *
 * Under "Numbers not in my contacts" a caller counts as known when the number
 * is a saved contact, on the allow list, or the trusted person's. A hidden or
 * withheld number can't be checked, so it counts as not in your contacts and
 * the limit applies: the scam calls this is for often hide their number.
 */
object CallTimeLimitPolicy {
    val MINUTE_CHOICES: List<Int> = listOf(5, 10, 15, 20, 30, 60)
    const val DEFAULT_MINUTES = 10

    /** How long before the limit the warning shows. */
    const val WARNING_LEAD_MS = 30_000L

    /** What "Extend 5 min" adds. */
    const val EXTEND_MS = 5 * 60_000L

    const val MAX_NAME_LENGTH = 60
    const val MAX_NUMBER_LENGTH = 32
    private const val MIN_NUMBER_DIGITS = 3
    private const val MIN_SUFFIX_MATCH_DIGITS = 7

    enum class Scope(
        val storageKey: String,
    ) {
        NOT_IN_CONTACTS("not_in_contacts"),
        ALL_CALLS("all_calls"),
        ;

        companion object {
            fun fromStorageKey(value: String?): Scope = entries.firstOrNull { it.storageKey == value } ?: NOT_IN_CONTACTS
        }
    }

    /** Who "Call <name> instead" dials. [number] is never blank. */
    data class TrustedPerson(
        val name: String,
        val number: String,
    ) {
        /** The name, or the number when the person has none. */
        val label: String get() = name.ifBlank { number }
    }

    data class Settings(
        val enabled: Boolean = false,
        val minutes: Int = DEFAULT_MINUTES,
        val scope: Scope = Scope.NOT_IN_CONTACTS,
        val trustedPerson: TrustedPerson? = null,
        /** "No extending for unknown callers": their calls end right at the limit. */
        val strictUnknown: Boolean = false,
        /**
         * Hang up a call the person places when nobody answers within
         * [ringTimeoutSeconds] (#53), before a carrier's voicemail picks up.
         * Apart from the limit; it needs the in-call service to see the answer.
         */
        val ringTimeout: Boolean = false,
        val ringTimeoutSeconds: Int = DEFAULT_RING_TIMEOUT_SECONDS,
    ) {
        val limitMs: Long get() = minutes * 60_000L
    }

    const val MIN_RING_TIMEOUT_SECONDS = 10
    const val MAX_RING_TIMEOUT_SECONDS = 60
    const val DEFAULT_RING_TIMEOUT_SECONDS = 25

    fun clampMinutes(value: Int?): Int = value?.takeIf { it in MINUTE_CHOICES } ?: DEFAULT_MINUTES

    fun clampRingTimeoutSeconds(value: Int?): Int = value?.coerceIn(MIN_RING_TIMEOUT_SECONDS, MAX_RING_TIMEOUT_SECONDS) ?: DEFAULT_RING_TIMEOUT_SECONDS

    /** A number a dialer takes: its digits, with a leading + kept. Empty when it holds too few digits. */
    fun sanitizeNumber(raw: String?): String {
        val trimmed = raw.orEmpty().trim()
        val digits = trimmed.filter(Char::isDigit)
        if (digits.length < MIN_NUMBER_DIGITS) return ""
        val plus = if (trimmed.startsWith("+")) "+" else ""
        return (plus + digits).take(MAX_NUMBER_LENGTH)
    }

    /** The person to save, or null when [number] isn't one a dialer could call. */
    fun trustedPerson(
        name: String?,
        number: String?,
    ): TrustedPerson? {
        val dialable = sanitizeNumber(number)
        if (dialable.isEmpty()) return null
        return TrustedPerson(name.orEmpty().trim().take(MAX_NAME_LENGTH), dialable)
    }

    /** Whether the limit covers a call: every call, or one whose caller isn't known. */
    fun applies(
        scope: Scope,
        known: Boolean,
    ): Boolean = scope == Scope.ALL_CALLS || !known

    /**
     * Whether the warning offers "Extend 5 min". With "No extending for
     * unknown callers" on, a caller who isn't known can't be given more time,
     * so the warning only offers the trusted person. A contact under "All
     * calls" can still be extended.
     */
    fun canExtend(
        settings: Settings,
        known: Boolean,
    ): Boolean = !settings.strictUnknown || known

    /**
     * The same phone number, allowing for a country code or trunk prefix on
     * one side only ("5551234567" and "+15551234567"). A hidden number matches
     * nothing.
     */
    fun sameNumber(
        first: String?,
        second: String?,
    ): Boolean {
        val a = first.orEmpty().filter(Char::isDigit)
        val b = second.orEmpty().filter(Char::isDigit)
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        val shorter = if (a.length <= b.length) a else b
        val longer = if (a.length <= b.length) b else a
        return shorter.length >= MIN_SUFFIX_MATCH_DIGITS && longer.endsWith(shorter)
    }

    /** "Call <name> instead" needs someone to call, and isn't offered when that person is the one on the line. */
    fun offersCallInstead(
        person: TrustedPerson?,
        caller: String,
    ): Boolean = person != null && !sameNumber(caller, person.number)
}
