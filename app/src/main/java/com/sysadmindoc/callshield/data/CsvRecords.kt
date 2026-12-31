package com.sysadmindoc.callshield.data

/**
 * Reads CSV text into rows of trimmed cells, one row at a time. [text] has
 * `\n` line ends.
 *
 * A quoted cell may hold the separator, doubled quotes and line breaks, which
 * become spaces. A quote opens a cell only at its start, and only when a
 * closing one follows, so a stray quote can't swallow the rows after it. A line
 * starting with `#` and a space is a comment, while `#promo` is a cell like any
 * other. Blank rows are left out.
 */
internal class CsvRecords(
    private val text: String,
    private val separator: Char,
) {
    private class Cell(
        val value: String,
        /** Where the separator, line break or end of the text after the cell is. */
        val end: Int,
    )

    fun rows(): Sequence<List<String>> =
        sequence {
            var row = mutableListOf<String>()
            var at = 0
            while (at < text.length) {
                if (row.isEmpty() && startsComment(at)) {
                    at = lineEnd(at) + 1
                    continue
                }
                val cell = cellAt(at)
                row += cell.value
                at = cell.end + 1
                val more = cell.end < text.length && text[cell.end] == separator
                if (!more) {
                    if (row.any { it.isNotEmpty() }) yield(row.toList())
                    row = mutableListOf()
                }
            }
            // The text ended right after a separator.
            if (row.any { it.isNotEmpty() }) yield(row.toList())
        }

    private fun cellAt(start: Int): Cell {
        val open = skipBlanks(start)
        val close = closingQuote(open)
        if (close < 0) {
            val end = cellEnd(start)
            return Cell(text.substring(start, end).trim(), end)
        }
        val value = text.substring(open + 1, close).replace("\"\"", "\"").replace('\n', ' ')
        return Cell(value.trim(), skipBlanks(close + 1))
    }

    /** The quote closing the cell opened at [open], or -1 when no cell opens there. */
    private fun closingQuote(open: Int): Int {
        if (text.getOrNull(open) != '"') return -1
        val limit = minOf(text.length, open + MAX_QUOTED_LENGTH)
        var at = open + 1
        while (at < limit && !(text[at] == '"' && text.getOrNull(at + 1) != '"')) {
            at += if (text[at] == '"') 2 else 1
        }
        if (at >= limit) return -1
        val after = skipBlanks(at + 1)
        return if (after == text.length || endsCell(text[after])) at else -1
    }

    private fun startsComment(at: Int): Boolean {
        val start = skipBlanks(at)
        if (text.getOrNull(start) != '#') return false
        val next = text.getOrNull(start + 1)
        return next == null || next == '#' || next.isWhitespace()
    }

    private fun endsCell(char: Char) = char == separator || char == '\n'

    private fun skipBlanks(from: Int): Int {
        var at = from
        while (at < text.length && !endsCell(text[at]) && text[at].isWhitespace()) at++
        return at
    }

    private fun cellEnd(from: Int): Int {
        var at = from
        while (at < text.length && !endsCell(text[at])) at++
        return at
    }

    private fun lineEnd(from: Int): Int = text.indexOf('\n', from).let { if (it < 0) text.length else it }

    private companion object {
        /** Past this a quoted cell isn't one: the quote that opened it was stray. */
        const val MAX_QUOTED_LENGTH = 10_000
    }
}
