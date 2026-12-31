package com.sysadmindoc.callshield.data

import org.junit.Assert.assertEquals
import org.junit.Test

class CsvRecordsTest {
    @Test
    fun `cells are trimmed and blank rows left out`() {
        assertEquals(
            listOf(listOf("a", "b c", ""), listOf("d", "", "")),
            rows(" a , b c ,\n\n , ,\nd,,\n"),
        )
        assertEquals(listOf(listOf("a")), rows("a"))
        assertEquals(emptyList<List<String>>(), rows(""))
        assertEquals(emptyList<List<String>>(), rows("\n,\n"))
    }

    @Test
    fun `a quoted cell keeps separators and doubled quotes, and its line breaks become spaces`() {
        assertEquals(
            listOf(listOf("Olá, mãe", "say \"hi\"", "two lines"), listOf("next", "", "")),
            rows("\"Olá, mãe\" , \"say \"\"hi\"\"\",\"two\nlines\"\nnext,,\"\""),
        )
        assertEquals(listOf(listOf("\"")), rows("\"\"\"\""))
    }

    @Test
    fun `a stray quote stays text and doesn't swallow the rows after it`() {
        assertEquals(listOf(listOf("5\" screen", "x"), listOf("next", "y")), rows("5\" screen,x\nnext,y"))
        assertEquals(listOf(listOf("\"open", "x"), listOf("next", "y")), rows("\"open,x\nnext,y"))
        assertEquals(listOf(listOf("\"a\" b", "x")), rows("\"a\" b,x"))
        val far = "\"open,x\n" + "row,y\n".repeat(3_000) + "end,\"z\""
        assertEquals(3_002, rows(far).size)
    }

    @Test
    fun `a line starting with a hash and a space is a comment, and a hashtag is a cell`() {
        assertEquals(listOf(listOf("#promo", "x"), listOf("# quoted", "y")), rows("# Region: PT, south\n#promo,x\n##\n#\n\"# quoted\",y"))
    }

    @Test
    fun `semicolons and tabs split the same way`() {
        assertEquals(listOf(listOf("50,00 €", "a;b")), rows("50,00 €;\"a;b\"", ';'))
        assertEquals(listOf(listOf("a", "", "c")), rows("a\t\tc", '\t'))
    }

    private fun rows(
        text: String,
        separator: Char = ',',
    ) = CsvRecords(text, separator).rows().toList()
}
