package com.sysadmindoc.callshield.data

import com.sysadmindoc.callshield.data.model.ListNumberPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalBlocklistParserTest {
    @Test
    fun `a JSON row's report count is kept, and a row without one counts one report`() {
        val parsed =
            parseJson(
                """
                {"numbers": [
                  {"number": "2125550101", "reports": 7},
                  {"number": "2125550102"},
                  {"number": "2125550103", "reports": "4"},
                  {"number": "2125550104", "reports": null},
                  {"number": "2125550105", "reports": -3},
                  {"number": "2125550106", "reports": "many"},
                  {"number": "2125550107", "reports": 99999999999},
                  "2125550108"
                ]}
                """,
            )

        assertEquals(listOf(7, 1, 4, 1, 1, 1, 1_000_000, 1), parsed.numbers.map { it.reports })
        assertTrue(parsed.countsReports)
        assertEquals(0, parsed.belowFloor)
        assertFalse(parseJson("""["2125550101", {"number": "2125550102"}]""").countsReports)
    }

    /** numeros-spam (Portugal) names its columns this way, in JSON and in CSV. */
    @Test
    fun `e164 numbers and total counts are read from JSON and CSV`() {
        val json =
            parseJson(
                """
                [{"e164": "+12125550101", "pais": "PT", "tipos": {"burla": 2, "spam": 1}, "total": 3, "ultimo": "2026-12-18"},
                 {"e164": "+12125550102", "pais": "FR", "tipos": {"spam": 1}, "total": 1, "ultimo": "2026-11-10"}]
                """,
            )
        assertEquals(listOf("+12125550101" to 3, "+12125550102" to 1), json.numbers.map { it.number to it.reports })
        assertTrue(json.countsReports)

        val csv =
            ExternalBlocklistParser.parse(
                rawUrl = "https://lists.example.test/spam.csv",
                rawLabel = "",
                body =
                    """
                    numero,pais,total,spam,burla,silenciosa,robo,outro,primeiro,ultimo
                    +12125550101,PT,3,1,2,0,0,0,2026-12-18,2026-12-18
                    +12125550102,FR,1,1,0,0,0,0,2026-11-10,2026-11-10
                    """.trimIndent(),
                minReports = 2,
                normalizeNumber = ::canonicalizeUs,
            )
        assertEquals(listOf("+12125550101" to 3), csv.numbers.map { it.number to it.reports })
        assertEquals(1, csv.belowFloor)
    }

    @Test
    fun `a list address loses the dot its host ends in`() {
        assertEquals("https://lists.example.test/block.txt", ExternalBlocklistParser.validateHttpUrl("https://lists.example.test./block.txt"))
        assertEquals("https://lists.example.test/block.txt", ExternalBlocklistParser.validateHttpUrl("https://lists.example.test/block.txt"))
    }

    @Test
    fun `a floor leaves out rows with fewer reports and counts them`() {
        val body =
            """
            [{"number": "2125550101", "reports": 1}, {"number": "2125550101", "reports": 2},
             {"number": "2125550102", "reports": 3}, {"number": "2125550103"}, {"number": "nothing", "reports": 1}]
            """

        val parsed = parseJson(body, minReports = 2)

        assertEquals(listOf("+12125550101" to 2, "+12125550102" to 3), parsed.numbers.map { it.number to it.reports })
        assertEquals("0103; 0101 is kept by its second row", 1, parsed.belowFloor)
        assertEquals("the row with no number", 1, parsed.skippedRows)
        assertEquals(2, parsed.minReports)
    }

    @Test
    fun `a number listed twice under the floor is left out once`() {
        val body =
            """
            [{"number": "2125550101", "reports": 1}, {"number": "212-555-0101", "reports": 1},
             {"number": "2125550102", "reports": 1}, {"number": "2125550103", "reports": 3}]
            """

        val parsed = parseJson(body, minReports = 2)

        assertEquals(listOf("+12125550103"), parsed.numbers.map { it.number })
        assertEquals("0101 and 0102", 2, parsed.belowFloor)
    }

    @Test
    fun `a floor no row reaches gives an empty list, not an unreadable one`() {
        val parsed = parseJson("""[{"number": "2125550101", "reports": 1}, {"number": "2125550102", "reports": 2}]""", minReports = 3)

        assertEquals(emptyList<String>(), parsed.numbers.map { it.number })
        assertEquals(2, parsed.belowFloor)
        assertThrows(ExternalBlocklistValidationException::class.java) { parseJson("""[{"number": "nothing", "reports": 1}]""", minReports = 3) }
    }

    private fun parseJson(
        body: String,
        minReports: Int = 1,
    ) = ExternalBlocklistParser.parse(
        rawUrl = "https://lists.example.test/block.json",
        rawLabel = "",
        body = body,
        minReports = minReports,
        normalizeNumber = ::canonicalizeUs,
    )

    @Test
    fun parseTextFeed_capsSchemesAndDeduplicatesNumbers() {
        val parsed =
            ExternalBlocklistParser.parse(
                rawUrl = "https://lists.example.test/block.txt#ignored",
                rawLabel = "Community list",
                body =
                    """
                    # comment
                    (212) 555-0101
                    +1 212 555 0101
                    not a phone number
                    508-555-0102
                    """.trimIndent(),
                normalizeNumber = ::canonicalizeUs,
            )

        assertEquals("https://lists.example.test/block.txt", parsed.url)
        assertEquals("txt", parsed.format)
        assertEquals("subscription:c09effef4063e625", parsed.source)
        assertEquals(listOf("+12125550101", "+15085550102"), parsed.numbers.map { it.number })
        assertEquals(2, parsed.skippedRows)
    }

    @Test
    fun parseCsvFeedUsesNumberTypeAndDescriptionColumns() {
        val parsed =
            ExternalBlocklistParser.parse(
                rawUrl = "https://lists.example.test/block.csv",
                rawLabel = "",
                body =
                    """
                    phone,type,description
                    "212,555,0101",robocall,"Known campaign"
                    508-555-0102,scam,
                    """.trimIndent(),
                normalizeNumber = ::canonicalizeUs,
            )

        assertEquals("csv", parsed.format)
        assertEquals("lists.example.test", parsed.label)
        assertEquals("robocall", parsed.numbers.first().type)
        assertEquals("Known campaign", parsed.numbers.first().description)
        assertEquals("lists.example.test", parsed.numbers.last().description)
    }

    @Test
    fun parseJsonFeedAcceptsEnvelopeObjectsAndStrings() {
        val parsed =
            ExternalBlocklistParser.parse(
                rawUrl = "https://lists.example.test/block.json",
                rawLabel = "JSON Feed",
                body =
                    """
                    {
                      "numbers": [
                        {"number": "+1 212 555 0101", "category": "fraud", "comment": "IRS spoof"},
                        "508-555-0102"
                      ]
                    }
                    """.trimIndent(),
                normalizeNumber = ::canonicalizeUs,
            )

        assertEquals("json", parsed.format)
        assertEquals(listOf("+12125550101", "+15085550102"), parsed.numbers.map { it.number })
        assertEquals("fraud", parsed.numbers.first().type)
        assertEquals("IRS spoof", parsed.numbers.first().description)
    }

    @Test
    fun parseReadsListaHuSpanishFieldNames() {
        val paraguay = ListNumberPlan("PY", "595", "0", listOf(8, 9))
        val json =
            ExternalBlocklistParser.parse(
                rawUrl = "https://listahu.org/api/v1/lista/?added_from=2025-01-01",
                rawLabel = "Lista Hũ",
                body =
                    """
                    [
                      {"id": 22601, "numero": "595992856745", "tipo": "Estafa", "screenshot": "https://listahu.org/media/x.jpg",
                       "desc": "Se hace pasar por un banco", "check": false, "added": "2026-10-09T11:17:41-03:00", "votsi": 0, "votno": 0},
                      {"id": 22600, "numero": "0981234567", "tipo": "SPAM", "desc": ""}
                    ]
                    """.trimIndent(),
                normalizeNumber = { paraguay.toInternational(it) ?: it },
            )
        val csv =
            ExternalBlocklistParser.parse(
                rawUrl = "https://listahu.org/descargar/csv/",
                rawLabel = "Lista Hũ",
                body =
                    "\"#\",\"Numero\",\"Tipo\",\"Comentarios\",\"Captura\",\"Fecha_Denuncia\"\n" +
                        "1,\"595985843100\",\"SPAM\",\"Llamadas grabadas\",\"https://listahu.org/media/d2.jpg\",\"2015-02-16 09:37\"\n",
                normalizeNumber = { paraguay.toInternational(it) ?: it },
            )

        assertEquals(listOf("+595992856745", "+595981234567"), json.numbers.map { it.number })
        assertEquals("Estafa", json.numbers.first().type)
        assertEquals("Se hace pasar por un banco", json.numbers.first().description)
        assertEquals(listOf("+595985843100"), csv.numbers.map { it.number })
        assertEquals("Llamadas grabadas", csv.numbers.single().description)
    }

    @Test
    fun parseRejectsUnsupportedUrlsAndOversizedBodies() {
        val badScheme =
            runCatching {
                ExternalBlocklistParser.parse(
                    rawUrl = "file:///sdcard/block.txt",
                    rawLabel = "",
                    body = "2125550101",
                    normalizeNumber = ::canonicalizeUs,
                )
            }.exceptionOrNull()
        assertTrue(badScheme is ExternalBlocklistValidationException)
        assertEquals(
            ExternalBlocklistFailureReason.UNSUPPORTED_URL,
            (badScheme as ExternalBlocklistValidationException).reason,
        )

        val cleartext =
            runCatching { ExternalBlocklistParser.validateHttpUrl("http://lists.example.test/block.txt") }
                .exceptionOrNull()
        assertTrue(cleartext is ExternalBlocklistValidationException)
        assertEquals(
            ExternalBlocklistFailureReason.UNSUPPORTED_URL,
            (cleartext as ExternalBlocklistValidationException).reason,
        )
        assertTrue(cleartext.message.orEmpty().contains("HTTPS"))

        val oversized =
            runCatching {
                ExternalBlocklistParser.parse(
                    rawUrl = "https://lists.example.test/block.txt",
                    rawLabel = "",
                    body = "1".repeat(ExternalBlocklistParser.MAX_SUBSCRIPTION_BYTES.toInt() + 1),
                    normalizeNumber = ::canonicalizeUs,
                )
            }.exceptionOrNull()
        assertTrue(oversized is ExternalBlocklistValidationException)
        assertEquals(
            ExternalBlocklistFailureReason.OVERSIZE,
            (oversized as ExternalBlocklistValidationException).reason,
        )
    }

    @Test
    fun parseRejectsRowsPastTheCapBeforeNormalizing() {
        val body =
            buildString {
                repeat(ExternalBlocklistParser.MAX_SUBSCRIPTION_ROWS + 1) {
                    appendLine("2125550101")
                }
            }

        val error =
            runCatching {
                ExternalBlocklistParser.parse(
                    rawUrl = "https://lists.example.test/block.txt",
                    rawLabel = "",
                    body = body,
                    normalizeNumber = ::canonicalizeUs,
                )
            }.exceptionOrNull()

        assertTrue(error is ExternalBlocklistValidationException)
        assertEquals(
            ExternalBlocklistFailureReason.ROW_LIMIT,
            (error as ExternalBlocklistValidationException).reason,
        )
    }

    @Test
    fun aListDeclaresItsOwnRefreshIntervalInItsHeader() {
        assertEquals(12, declaredHours("# Expires: 12 hours\n212-555-0101"))
        assertEquals(96, declaredHours("// Title: Example\n// Expires: 4 days (update frequency)\n212-555-0101"))
        // A bare number means days, as in uBlock Origin.
        assertEquals(48, declaredHours("# expires: 2\n212-555-0101"))
        assertEquals(12, declaredHours("# Expires: 12 hours\nphone,type\n212-555-0101,scam", "block.csv"))
        assertEquals(6, declaredHours("""{"expires": "6h", "numbers": ["212-555-0101"]}""", "block.json"))
    }

    @Test
    fun anExpiresLineOutsideTheHeaderOrInAnUnknownUnitDeclaresNothing() {
        // Past the first data row it's an ordinary comment, not list metadata.
        assertEquals(0, declaredHours("212-555-0101\n# Expires: 1 hour\n508-555-0102"))
        assertEquals(0, declaredHours("# Expires: 2 weeks\n212-555-0101"))
        assertEquals(0, declaredHours("# Expires: 0 days\n212-555-0101"))
        assertEquals(0, declaredHours("# Expires: 123456 days\n212-555-0101"))
        assertEquals(0, declaredHours("212-555-0101"))
        // Not "1" with no unit, which would mean a day.
        assertEquals(0, declaredHours("# Expires: 1.5 hours\n212-555-0101"))
    }

    @Test
    fun aByteOrderMarkDoesNotHideTheHeader() {
        assertEquals(12, declaredHours("\uFEFF# Expires: 12 hours\n212-555-0101"))
        // The JSON reader stopped at the mark, so the list's own interval was lost.
        assertEquals(6, declaredHours("\uFEFF{\"expires\": \"6h\", \"numbers\": [\"212-555-0101\"]}", "feed"))
    }

    @Test
    fun aCommaInsideATrailingCommentDoesNotMakeATextListCsv() {
        val parsed =
            ExternalBlocklistParser.parse(
                rawUrl = "https://lists.example.test/block",
                rawLabel = "",
                body = "212-555-0101 # spam, robocall\n508-555-0102\n",
                normalizeNumber = ::canonicalizeUs,
            )

        assertEquals("txt", parsed.format)
        assertEquals(listOf("+12125550101", "+15085550102"), parsed.numbers.map { it.number })
    }

    @Test
    fun anInlineCommentIsNotReadAsPartOfTheNumber() {
        val parsed =
            ExternalBlocklistParser.parse(
                rawUrl = "https://lists.example.test/block.txt",
                rawLabel = "",
                body = "# full-line comment\n+1 212 555 0101 # 3 reports\n508-555-0102 // robocall\n",
                normalizeNumber = ::canonicalizeUs,
            )

        assertEquals("txt", parsed.format)
        assertEquals(listOf("+12125550101", "+15085550102"), parsed.numbers.map { it.number })
        assertEquals(0, parsed.skippedRows)
    }

    @Test
    fun aByteOrderMarkDoesNotHideJsonOrACsvHeader() {
        val json =
            ExternalBlocklistParser.parse(
                rawUrl = "https://lists.example.test/feed",
                rawLabel = "",
                body = "\uFEFF{\"numbers\": [\"212-555-0101\"]}",
                normalizeNumber = ::canonicalizeUs,
            )
        // The BOM sat on the first header cell, so the type column went unread.
        val csv =
            ExternalBlocklistParser.parse(
                rawUrl = "https://lists.example.test/block.csv",
                rawLabel = "",
                body = "\uFEFFtype,phone\nscam,508-555-0102\n",
                normalizeNumber = ::canonicalizeUs,
            )

        assertEquals("json", json.format)
        assertEquals(listOf("+12125550101"), json.numbers.map { it.number })
        assertEquals(listOf("+15085550102"), csv.numbers.map { it.number })
        assertEquals("scam", csv.numbers.single().type)
    }

    private fun declaredHours(
        body: String,
        file: String = "block.txt",
    ): Int =
        ExternalBlocklistParser
            .parse(
                rawUrl = "https://lists.example.test/$file",
                rawLabel = "",
                body = body,
                normalizeNumber = ::canonicalizeUs,
            ).declaredRefreshHours

    private fun canonicalizeUs(raw: String): String {
        val digits = raw.filter { it in '0'..'9' }
        return when {
            digits.length == 10 -> "+1$digits"
            digits.length == 11 && digits.startsWith("1") -> "+$digits"
            else -> digits
        }
    }
}
