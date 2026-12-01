package com.sysadmindoc.callshield.i18n

import java.util.IllegalFormatException
import java.util.Locale

/**
 * Format specifiers the way scripts/check_translations.py reads them, so a
 * language file is held to the same rule as a translation in the repo: flags,
 * width and precision may change, the argument count and types may not.
 * Normalized to `index:conversion`, sorted, without repeats. A literal %% is
 * no argument.
 */
internal object FormatSpecifiers {
    private const val FLAGS = "-#+ 0,(<"

    // Arguments past this aren't sampled; no CallShield string comes close.
    private const val MAX_SAMPLED_ARGUMENTS = 20

    private class Token(
        val index: String?,
        val conversion: Char,
        val end: Int,
    )

    fun of(text: String): List<String> {
        val found = sortedSetOf<String>()
        var implicit = 0
        var percent = text.indexOf('%')
        while (percent != -1) {
            val token = token(text, percent + 1)
            val cursor =
                if (token == null) {
                    percent + 1
                } else {
                    if (token.conversion != '%') {
                        val position = token.index ?: (++implicit).toString()
                        found += "$position:${token.conversion.lowercaseChar()}"
                    }
                    token.end
                }
            percent = text.indexOf('%', cursor)
        }
        return found.toList()
    }

    /**
     * Whether [text] formats with arguments shaped like the ones [english]
     * takes. The script compares conversions only, so "%1$.2d" passes it for
     * "%1$d", but String.format throws on it at the moment the text shows.
     * When [english] doesn't format with the samples either, the specifier
     * comparison has to stand alone.
     */
    fun formatsLike(
        text: String,
        english: String,
        locale: Locale,
    ): Boolean {
        val arguments = sampleArguments(of(english)) ?: return true
        if (!formats(english, arguments, locale)) return true
        return formats(text, arguments, locale)
    }

    private fun token(
        text: String,
        start: Int,
    ): Token? {
        var at = start
        var index: String? = null
        val indexEnd = digitsEnd(text, at)
        if (indexEnd > at && indexEnd < text.length && text[indexEnd] == '$') {
            index = text.substring(at, indexEnd).trimStart('0').ifEmpty { "0" }
            at = indexEnd + 1
        }
        while (at < text.length && text[at] in FLAGS) at++
        at = digitsEnd(text, at)
        if (at < text.length && text[at] == '.') {
            val precisionEnd = digitsEnd(text, at + 1)
            if (precisionEnd == at + 1) return null
            at = precisionEnd
        }
        val conversion = text.getOrNull(at) ?: return null
        val isConversion = conversion in 'a'..'z' || conversion in 'A'..'Z' || conversion == '%'
        return if (isConversion) Token(index, conversion, at + 1) else null
    }

    private fun digitsEnd(
        text: String,
        from: Int,
    ): Int {
        var at = from
        while (at < text.length && text[at] in '0'..'9') at++
        return at
    }

    private fun sampleArguments(specifiers: List<String>): Array<Any?>? {
        if (specifiers.isEmpty()) return null
        val byPosition =
            specifiers.associate { spec ->
                val position = spec.substringBefore(':').toIntOrNull() ?: return null
                position to spec.substringAfter(':').first()
            }
        val count = byPosition.keys.max()
        if (count !in 1..MAX_SAMPLED_ARGUMENTS) return null
        return Array(count) { sample(byPosition[it + 1]) }
    }

    private fun sample(conversion: Char?): Any =
        when (conversion) {
            'd', 'o', 'x' -> 1
            'e', 'f', 'g', 'a' -> 1.5
            'c' -> 'a'
            'b' -> true
            't' -> 0L
            else -> "a"
        }

    // Runs once per entry when a file loads, with a handful of sample arguments.
    @Suppress("SpreadOperator")
    private fun formats(
        text: String,
        arguments: Array<Any?>,
        locale: Locale,
    ): Boolean =
        try {
            String.format(locale, text, *arguments)
            true
        } catch (_: IllegalFormatException) {
            false
        }
}
