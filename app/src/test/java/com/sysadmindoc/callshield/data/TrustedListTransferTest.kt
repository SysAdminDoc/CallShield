package com.sysadmindoc.callshield.data

import com.sysadmindoc.callshield.data.model.WhitelistEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Trusted callers and their private names move in and out as CSV or JSON. */
class TrustedListTransferTest {
    @Test
    fun `a CSV export reads back the same, and a spreadsheet sees text, not formulas`() {
        val csv = TrustedListTransfer.toCsv(ENTRIES)

        val lines = csv.lines()
        assertEquals("number,name,note", lines.first())
        // A leading + or = would make a spreadsheet run the cell as a formula.
        assertTrue(lines[1], lines[1].startsWith("'+12125550101,Dr. Lee,"))
        assertTrue(lines[2], lines[2].startsWith("'+14155550100,'=HYPERLINK(1),"))
        assertEquals(EXPECTED, TrustedListTransfer.parse(csv).entries)
    }

    @Test
    fun `a JSON export reads back the same`() {
        val json = TrustedListTransfer.toJson(ENTRIES)

        assertTrue(json, json.contains("\"format\": \"callshield-trusted\""))
        assertEquals(TrustedTransferParse(EXPECTED, skippedRows = 0), TrustedListTransfer.parse(json))
    }

    @Test
    fun `a CSV without a header reads number, name and note in that order`() {
        val text =
            BOM + "# my people\n\n" +
                "+12125550101,Dr. Lee,front desk\n" +
                "4155550100, \"Plumber, Joe\" \n" +
                "6465550123\n"

        val parsed = TrustedListTransfer.parse(text)

        assertEquals(
            listOf(
                TrustedTransferEntry("+12125550101", "Dr. Lee", "front desk"),
                TrustedTransferEntry("4155550100", "Plumber, Joe"),
                TrustedTransferEntry("6465550123"),
            ),
            parsed.entries,
        )
    }

    @Test
    fun `a header picks the columns by name in any order, and rows with no number are skipped`() {
        val text =
            "Note,Alias,Phone\n" +
                "kid's school,School office,+12125550101\n" +
                "no number here,Someone,\n" +
                ",Babysitter,4155550100\n"

        val parsed = TrustedListTransfer.parse(text)

        assertEquals(
            listOf(
                TrustedTransferEntry("+12125550101", "School office", "kid's school"),
                TrustedTransferEntry("4155550100", "Babysitter"),
            ),
            parsed.entries,
        )
        assertEquals(1, parsed.skippedRows)
    }

    @Test
    fun `a bare JSON array takes plain numbers and objects with other field names`() {
        val text = """[ "+12125550101", 4155550100, {"phone": "6465550123", "alias": "Vet", "comment": "Max's vet"}, {"name": "No number"}, true ]"""

        val parsed = TrustedListTransfer.parse(text)

        assertEquals(
            listOf(
                TrustedTransferEntry("+12125550101"),
                TrustedTransferEntry("4155550100"),
                TrustedTransferEntry("6465550123", "Vet", "Max's vet"),
            ),
            parsed.entries,
        )
        assertEquals(2, parsed.skippedRows)
    }

    @Test
    fun `a name or note from a file is cut down to one plain line`() {
        val text = """{"entries": [{"number": "+12125550101", "name": "Dr.\nLee ${"x".repeat(200)}", "note": "a\tb"}]}"""

        val entry = TrustedListTransfer.parse(text).entries.single()

        assertEquals(CallerDisplayName.MAX_NAME_LENGTH, entry.name.length)
        assertTrue(entry.name, entry.name.startsWith("Dr. Lee x"))
        assertEquals("a b", entry.note)
    }

    @Test
    fun `a file that isn't a trusted list, or holds too many rows, is refused`() {
        assertThrows(TrustedTransferFormatException::class.java) { TrustedListTransfer.parse("{\"entries\": [") }
        assertThrows(TrustedTransferFormatException::class.java) { TrustedListTransfer.parse("{\"something\": 1}") }
        val tooMany = (0..MAX_IMPORT_ROWS).joinToString("\n") { "+1212555${(it % 10_000).toString().padStart(4, '0')}" }
        assertThrows(TrustedTransferFormatException::class.java) { TrustedListTransfer.parse(tooMany) }
    }

    private companion object {
        val BOM = Char(0xFEFF).toString()

        val ENTRIES =
            listOf(
                WhitelistEntry(id = 1, number = "+12125550101", name = "Dr. Lee", description = "front desk, 2nd floor"),
                WhitelistEntry(id = 2, number = "+14155550100", name = "=HYPERLINK(1)", description = "said \"hi\""),
                WhitelistEntry(id = 3, number = "+16465550123"),
            )

        val EXPECTED =
            listOf(
                TrustedTransferEntry("+12125550101", "Dr. Lee", "front desk, 2nd floor"),
                TrustedTransferEntry("+14155550100", "=HYPERLINK(1)", "said \"hi\""),
                TrustedTransferEntry("+16465550123"),
            )
    }
}
