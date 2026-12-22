package com.sysadmindoc.callshield.data

import java.util.concurrent.ConcurrentHashMap
import java.util.regex.Matcher
import java.util.regex.Pattern
import java.util.regex.PatternSyntaxException

/**
 * Groups a number outside North America the way its country writes it
 * internationally (+7 861 991-33-78, +44 20 7946 0018), the way
 * libphonenumber's INTERNATIONAL format does: the first of the calling
 * code's formats ([INTERNATIONAL_NUMBER_FORMATS]) whose leading digits start
 * the national number and whose pattern matches all of it. A country's
 * formats are compiled the first time one of its numbers is grouped. No disk
 * reads, so it's safe anywhere PhoneFormatter is.
 */
internal object InternationalGrouping {
    private const val MAX_CALLING_CODE_DIGITS = 3
    private const val RULE_SEPARATOR = ';'
    private const val FIELD_SEPARATOR = ' '
    private const val FIELDS = 3

    private class Rule(
        val leading: Pattern?,
        val pattern: Pattern,
        val grouping: String,
    )

    private val compiled = ConcurrentHashMap<String, List<Rule>>()

    /** [digits], an E.164 number without its `+`, grouped; null when no format of its country fits. */
    fun format(digits: String): String? {
        val code = (1..MAX_CALLING_CODE_DIGITS).map { digits.take(it) }.firstOrNull { it in INTERNATIONAL_NUMBER_FORMATS } ?: return null
        val national = digits.substring(code.length)
        if (national.isEmpty()) return null
        for (rule in rules(code)) {
            if (rule.leading != null && !rule.leading.matcher(national).lookingAt()) continue
            val matcher = rule.pattern.matcher(national)
            if (matcher.matches()) return "+$code " + group(rule.grouping, matcher)
        }
        return null
    }

    private fun rules(code: String): List<Rule> =
        compiled.getOrPut(code) {
            INTERNATIONAL_NUMBER_FORMATS.getValue(code).split(RULE_SEPARATOR).mapNotNull { encoded ->
                val (leading, pattern, grouping) = encoded.split(FIELD_SEPARATOR, limit = FIELDS).takeIf { it.size == FIELDS } ?: return@mapNotNull null
                try {
                    Rule(leading.takeIf { it.isNotEmpty() }?.let(Pattern::compile), Pattern.compile(pattern), grouping)
                } catch (_: PatternSyntaxException) {
                    // A pattern this phone's regex engine refuses leaves its numbers ungrouped, never a crash.
                    null
                }
            }
        }

    // "$1 $2-$3" with each group's digits.
    private fun group(
        grouping: String,
        matcher: Matcher,
    ): String =
        buildString {
            var i = 0
            while (i < grouping.length) {
                val c = grouping[i]
                val index = grouping.getOrNull(i + 1)?.digitToIntOrNull()
                if (c == '$' && index != null && index <= matcher.groupCount()) {
                    append(matcher.group(index).orEmpty())
                    i += 2
                } else {
                    append(c)
                    i++
                }
            }
        }
}
