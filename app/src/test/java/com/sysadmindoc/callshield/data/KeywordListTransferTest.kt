package com.sysadmindoc.callshield.data

import com.sysadmindoc.callshield.data.KeywordListParser.FileKind
import com.sysadmindoc.callshield.data.model.SmsKeywordRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** #79: what an export writes, and that an import reads it back the same. */
class KeywordListTransferTest {
    @Test
    fun `CSV and JSON bring back every keyword with its description, case and accents`() {
        val csv = KeywordListTransfer.toCsv(RULES)
        val json = KeywordListTransfer.toJson(RULES)
        val expected = RULES.map { KeywordTransferEntry(it.keyword, it.description, it.caseSensitive, it.ignoreAccents) }

        assertEquals(expected, KeywordListParser.parse(csv, FileKind.CSV).entries)
        assertEquals(expected, KeywordListParser.parse(json, FileKind.JSON).entries)
        // Renamed on the way, or shared by an app that drops the ending.
        assertEquals(expected, KeywordListParser.parse(csv, FileKind.TXT).entries)
        assertEquals(expected, KeywordListParser.parse(json).entries)
    }

    @Test
    fun `plain text brings back every keyword`() {
        val txt = KeywordListTransfer.toTxt(RULES)

        assertEquals(RULES.map { it.keyword }, KeywordListParser.parse(txt, FileKind.TXT).entries.map { it.keyword })
    }

    @Test
    fun `an export with the first lines a reader expects`() {
        val rules = listOf(SmsKeywordRule(keyword = "alfândega", description = "Burla; comum", ignoreAccents = true))

        assertEquals("keyword,description,case_sensitive,ignore_accents\nalfândega,\"Burla; comum\",false,true\n", KeywordListTransfer.toCsv(rules))
        assertEquals("alfândega\n", KeywordListTransfer.toTxt(rules))
        val json = KeywordListTransfer.toJson(rules)
        assertTrue(json, json.startsWith("{\n  \"format\": \"callshield-keywords\",\n  \"version\": 1,\n  \"entries\": ["))
    }

    @Test
    fun `no cell starts the way a spreadsheet formula does`() {
        val formulas = listOf("=1+1", "+351 912", "-50%", "@premio", "'=x", "'quoted'", "\ttaxa")
        val csv = KeywordListTransfer.toCsv(formulas.map { SmsKeywordRule(keyword = it, description = it) })

        CsvRecords(csv, ',').rows().drop(1).forEach { cells ->
            assertTrue("$cells", cells.take(2).none { it.first() in "=+-@\t\r" })
        }
        assertEquals(formulas.map { it.trim() }, KeywordListParser.parse(csv, FileKind.CSV).entries.map { it.keyword })
    }

    private companion object {
        val RULES =
            listOf(
                SmsKeywordRule(keyword = "alfândega", description = "Fake customs, \"DHL\"", ignoreAccents = true),
                SmsKeywordRule(keyword = "operação", description = "with accents, but they count"),
                SmsKeywordRule(keyword = "MB WAY", caseSensitive = true),
                SmsKeywordRule(keyword = "Olá, sou eu; mãe", ignoreAccents = true),
                SmsKeywordRule(keyword = "#promo"),
                SmsKeywordRule(keyword = "# 1 offer", ignoreAccents = true),
                SmsKeywordRule(keyword = "\\#x1"),
                SmsKeywordRule(keyword = "+351 912", description = "-50%"),
                SmsKeywordRule(keyword = "[Urgent]"),
                SmsKeywordRule(keyword = "関税"),
            )
    }
}
