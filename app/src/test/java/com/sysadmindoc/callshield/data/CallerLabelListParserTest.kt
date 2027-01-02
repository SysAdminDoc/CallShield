package com.sysadmindoc.callshield.data

import com.sysadmindoc.callshield.data.model.CallerLabel
import com.sysadmindoc.callshield.data.model.CallerLabelCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** A caller label list maps numbers to a label and an optional category. */
class CallerLabelListParserTest {
    // Plain JVM tests have no phone region, so numbers here are already international.
    private val normalize: (String) -> String = { raw -> raw.filter { it.isDigit() || it == '+' } }

    @Test
    fun `a CSV with a header reads its columns by name`() {
        val text =
            "Category,Phone,Name\n" +
                "scam,+12125550101,IRS impersonator\n" +
                "Debt Collector,+12125550102,\"Acme Recovery, LLC\"\n" +
                ",+12125550103,City Pharmacy\n" +
                "trusted,+12125550104,\n"

        val parsed = CallerLabelListParser.parse(text, SOURCE, normalize)

        assertEquals(
            listOf(
                label("+12125550101", "IRS impersonator", CallerLabelCategory.SCAM),
                label("+12125550102", "Acme Recovery, LLC", CallerLabelCategory.DEBT_COLLECTOR),
                label("+12125550103", "City Pharmacy", CallerLabelCategory.NEUTRAL),
                label("+12125550104", "", CallerLabelCategory.SAFE),
            ),
            parsed.labels,
        )
        assertEquals(0, parsed.skippedRows)
    }

    @Test
    fun `hidden characters leave a label and its own letters stay`() {
        val override = Char(0x202E)
        val zeroWidth = Char(0x200B)
        val nonJoiner = Char(0x200C)
        assertEquals("Chase Bank", CallerLabelListParser.cleanLabel("Cha${zeroWidth}se$override Bank"))
        assertEquals("Chase", CallerLabelListParser.cleanLabel("Cha${nonJoiner}se"))

        val arabic = "بنك القاهرة"
        assertEquals(arabic, CallerLabelListParser.cleanLabel(arabic))
        val persian = "می${nonJoiner}خواهم"
        assertEquals(persian, CallerLabelListParser.cleanLabel(persian))
    }

    @Test
    fun `a CSV without a header reads number, label and category, and skips rows that say nothing`() {
        val text =
            Char(0xFEFF).toString() + "# my list\n" +
                "+12125550101,Robocaller,spam\n" +
                "+12125550101,Second row for the same number,safe\n" +
                "+12125550102\n" +
                ",No number,scam\n" +
                "+12125550103,Dentist,business\n"

        val parsed = CallerLabelListParser.parse(text, SOURCE, normalize)

        assertEquals(
            listOf(
                label("+12125550101", "Robocaller", CallerLabelCategory.SPAM),
                label("+12125550103", "Dentist", CallerLabelCategory.BUSINESS),
            ),
            parsed.labels,
        )
        assertEquals(3, parsed.skippedRows)
    }

    @Test
    fun `JSON takes a bare array or an object holding one, with other field names`() {
        val array = """[{"number": "+12125550101", "label": "Fake bank", "category": "fraud"}, {"phone": 12125550102, "name": "Clinic", "type": "Company"}]"""
        val wrapped = """{"name": "My list", "labels": $array}"""

        val expected =
            listOf(
                label("+12125550101", "Fake bank", CallerLabelCategory.SCAM),
                label("12125550102", "Clinic", CallerLabelCategory.BUSINESS),
            )
        assertEquals(expected, CallerLabelListParser.parse(array, SOURCE, normalize).labels)
        assertEquals(expected, CallerLabelListParser.parse(wrapped, SOURCE, normalize).labels)
    }

    @Test
    fun `a label is kept to one short line`() {
        val text = """[{"number": "+12125550101", "label": "Line one\nline two ${"x".repeat(200)}", "category": "spam"}]"""

        val label =
            CallerLabelListParser
                .parse(text, SOURCE, normalize)
                .labels
                .single()
                .label

        assertEquals(CallerLabelListParser.MAX_LABEL_LENGTH, label.length)
        assertFalse(label.contains('\n'))
    }

    @Test
    fun `only the spam-type categories block`() {
        val blocking =
            listOf("spam", "scam", "telemarketer", "debt collector", "robocall", "sales")
                .map(CallerLabelCategory::fromRaw)
        val labeling = listOf("business", "safe", "neutral", "", "something else").map(CallerLabelCategory::fromRaw)

        assertTrue(blocking.toString(), blocking.all(CallerLabelCategory::blocks))
        assertFalse(labeling.toString(), labeling.any(CallerLabelCategory::blocks))
        assertEquals("debt_collector", CallerLabelCategory.spamType(CallerLabelCategory.DEBT_COLLECTOR))
    }

    @Test
    fun `an empty, broken or oversized list is refused`() {
        fun reason(text: String) = assertThrows(ExternalBlocklistValidationException::class.java) { CallerLabelListParser.parse(text, SOURCE, normalize) }.reason

        assertEquals(ExternalBlocklistFailureReason.EMPTY, reason("number,label\n,nothing\n"))
        assertEquals(ExternalBlocklistFailureReason.INVALID_FORMAT, reason("[{\"number\": "))
        assertEquals(ExternalBlocklistFailureReason.INVALID_FORMAT, reason("{\"other\": []}"))
        val tooMany = (0..CallerLabelListParser.MAX_LABEL_LIST_ROWS).joinToString("\n") { "+1212${it.toString().padStart(7, '0')},x" }
        assertEquals(ExternalBlocklistFailureReason.ROW_LIMIT, reason(tooMany))
    }

    @Test
    fun `bytes that start a zip read as a YACB database, anything else as text with its own cap`() {
        val archive =
            YacbArchives.zip(
                "data_slice_0.dat" to YacbArchives.community(YacbArchives.Item(12125550101, 0, 9, 0, 0, 10)),
                "featured_slice_0.dat" to YacbArchives.featured(13105550123 to "City Pharmacy"),
            )

        val yacb = CallerLabelListParser.parseBytes(archive, SOURCE, normalize)

        assertEquals("yacb", yacb.format)
        assertEquals(
            listOf(
                label("+12125550101", "", CallerLabelCategory.SCAM),
                label("+13105550123", "City Pharmacy", CallerLabelCategory.BUSINESS),
            ),
            yacb.labels,
        )
        assertEquals("csv", CallerLabelListParser.parseBytes("+12125550101,Robocaller,spam\n".toByteArray(), SOURCE, normalize).format)
        // A text list past its 8 MB cap is refused even though an archive may be larger.
        val oversized = ByteArray(CallerLabelListParser.MAX_LABEL_LIST_BYTES.toInt() + 1) { 'x'.code.toByte() }
        val error = assertThrows(ExternalBlocklistValidationException::class.java) { CallerLabelListParser.parseBytes(oversized, SOURCE, normalize) }
        assertEquals(ExternalBlocklistFailureReason.OVERSIZE, error.reason)
        assertTrue(CallerLabelListParser.MAX_ARCHIVE_BYTES > CallerLabelListParser.MAX_LABEL_LIST_BYTES)
        assertFalse(CallerLabelListParser.isArchive("PK".toByteArray()))
    }

    private fun label(
        number: String,
        label: String,
        category: String,
    ) = CallerLabel(number = number, label = label, category = category, source = SOURCE)

    private companion object {
        const val SOURCE = "subscription:0123456789abcdef"
    }
}
