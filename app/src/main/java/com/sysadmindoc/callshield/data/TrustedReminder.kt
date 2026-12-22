package com.sysadmindoc.callshield.data

/**
 * The reminder a trusted number can carry (#53): a question the family agreed
 * on, so the person can check a caller really is who the number says. Caller
 * ID can be faked and a voice copied, and a question only the real person can
 * answer still works then. Stored sealed like the private name.
 */
object TrustedReminder {
    /** Longest reminder kept; the editor stops typing there and a longer one is cut. */
    const val MAX_LENGTH = 80

    private val whitespace = Regex("\\s+")

    /** One line of plain text, no control characters, at most [MAX_LENGTH] characters. */
    fun sanitize(raw: String): String =
        raw
            .filterNot { it.isISOControl() && !it.isWhitespace() }
            .replace(whitespace, " ")
            .trim()
            .take(MAX_LENGTH)
            .trim()

    /**
     * Whether saving [new] in place of [stored] takes protection away: a
     * reminder that was set gets cleared or changed. Adding one where there
     * was none never does. Both are plain text.
     */
    fun lowersProtection(
        stored: String,
        new: String,
    ): Boolean {
        val before = sanitize(stored)
        return before.isNotEmpty() && before != sanitize(new)
    }
}
