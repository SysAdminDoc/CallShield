package com.sysadmindoc.callshield.data

import com.sysadmindoc.callshield.domain.model.SpamCheckResult
import com.sysadmindoc.callshield.util.countryCallingCodeOf
import com.sysadmindoc.callshield.util.filterAsciiDigits

/**
 * The text a user shares to say CallShield flagged a number wrongly: the
 * number's pattern, the layer that decided, its confidence, and the app and
 * database versions, which is what it takes to find the rule at fault. It
 * reads nothing else from the result. A description can quote a text message
 * or name a contact, and nothing from contacts, messages or the call log
 * belongs in a report that ends up in a public discussion. The number itself
 * doesn't either: the discussion asks for patterns only, and the first report
 * through this button posted a full number (discussion #9).
 */
internal object FalsePositiveReport {
    const val DISCUSSION_URL = "https://github.com/SysAdminDoc/CallShield/discussions/9"

    fun text(
        number: String,
        result: SpamCheckResult,
        appVersion: String,
        databaseVersion: Int?,
        databaseUpdated: String?,
    ): String {
        val database =
            when {
                databaseVersion == null -> "not synced yet"
                databaseUpdated.isNullOrBlank() -> "version $databaseVersion"
                else -> "version $databaseVersion, updated $databaseUpdated"
            }
        return listOf(
            "CallShield flagged a number I think is safe.",
            "Number pattern: ${numberPattern(number)}",
            "Decided by: ${result.reasonCode.wireValue}",
            "Confidence: ${result.confidence}%",
            "App: $appVersion",
            "Database: $database",
            "Where to post it: $DISCUSSION_URL",
        ).joinToString("\n")
    }

    /**
     * What a rule can be found from without the subscriber digits: the country
     * code and the area code (the first three national digits outside North
     * America), the rest as x. A short code shows only its length, an email
     * sender nothing, and a business sender name stays, since it names a
     * company rather than a person.
     */
    internal fun numberPattern(number: String): String {
        val value = number.trim()
        if (value.any { it.isLetter() }) {
            return if ('@' in value) "an email address" else value
        }
        val digits = filterAsciiDigits(value)
        if (digits.isEmpty()) return "hidden"
        if (!value.startsWith("+")) {
            return if (digits.length <= SHORT_CODE_MAX_DIGITS) {
                "a ${digits.length}-digit short code"
            } else {
                masked(digits, NATIONAL_PREFIX_KEPT)
            }
        }
        val callingCode = countryCallingCodeOf(digits) ?: return "+" + "x".repeat(digits.length)
        val national = digits.removePrefix(callingCode)
        if (callingCode == "1" && national.length == NANP_NATIONAL_DIGITS) {
            val area = national.take(NANP_AREA_DIGITS)
            val kind = if (area in TOLL_FREE_AREA_CODES) ", North American toll-free" else ""
            return "+1 $area-xxx-xxxx$kind"
        }
        return "+$callingCode ${masked(national, NATIONAL_PREFIX_KEPT)}"
    }

    /** Keeps [kept] leading digits, but never more than leaves half the number hidden. */
    private fun masked(
        digits: String,
        kept: Int,
    ): String {
        val shown = minOf(kept, digits.length / 2)
        return digits.take(shown) + "x".repeat(digits.length - shown)
    }

    private const val SHORT_CODE_MAX_DIGITS = 6
    private const val NANP_NATIONAL_DIGITS = 10
    private const val NANP_AREA_DIGITS = 3
    private const val NATIONAL_PREFIX_KEPT = 3
    private val TOLL_FREE_AREA_CODES = setOf("800", "833", "844", "855", "866", "877", "888")
}
