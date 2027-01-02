package com.sysadmindoc.callshield.data

import com.sysadmindoc.callshield.data.KeywordListParser.FileKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

/** #79: what an import file may look like, and what each kind turns into. */
class KeywordListParserTest {
    @Test
    fun `a text file is one keyword per line, without its comments`() {
        val parsed = parse("# Burlas em Portugal\n\n  alfândega  \nOlá, sou eu, mãe\n#sem isto\n\\#promo\n\\\\#x1\n[Urgente] pague já\n", FileKind.TXT)

        assertEquals(listOf("alfândega", "Olá, sou eu, mãe", "#promo", "\\#x1", "[Urgente] pague já"), parsed.entries.map { it.keyword })
        assertEquals(0, parsed.skipped)
        assertTrue(parsed.entries.none { it.caseSensitive || it.description.isNotEmpty() })
    }

    @Test
    fun `with no word from the file accents are ignored for a keyword that has some`() {
        val expected = mapOf("operação" to true, "ano" to false, "señal" to true, "łódź" to true, "ışık" to true, "Straße" to true, "мой код" to false, "세관" to false)

        assertEquals(expected, accents(parse(expected.keys.joinToString("\n"), FileKind.TXT)))
        assertEquals(expected, accents(parse("keyword\n" + expected.keys.joinToString("\n"), FileKind.CSV)))
        assertEquals(expected, accents(parse(expected.keys.joinToString(prefix = "[", postfix = "]") { "\"$it\"" }, FileKind.JSON)))
        // A blank cell doesn't say either, and one that does is taken at its word.
        assertEquals(
            mapOf("operação" to false, "alfândega" to true, "taxas" to true),
            accents(parse("keyword,ignore_accents\noperação,no\nalfândega,\ntaxas,yes", FileKind.CSV)),
        )
    }

    @Test
    fun `a short word keeps its accents unless the file says otherwise`() {
        assertEquals(
            mapOf("año" to false, "bán" to false, "nợ" to false, "alfândega" to true, "trúng thưởng" to true),
            accents(parse("año\nbán\nnợ\nalfândega\ntrúng thưởng", FileKind.TXT)),
        )
        assertEquals(mapOf("año" to true, "alfândega" to false), accents(parse("keyword,ignore_accents\naño,yes\nalfândega,no", FileKind.CSV)))
    }

    @Test
    fun `a CSV with no header reads its columns in the written order`() {
        val parsed = parse("alfândega,\"Fake customs, usually DHL\",false,true\nMB WAY,Payment scam,1,0\npremio\n", FileKind.CSV)

        assertEquals(
            listOf(
                KeywordTransferEntry("alfândega", "Fake customs, usually DHL", caseSensitive = false, ignoreAccents = true),
                KeywordTransferEntry("MB WAY", "Payment scam", caseSensitive = true, ignoreAccents = false),
                KeywordTransferEntry("premio"),
            ),
            parsed.entries,
        )
    }

    @Test
    fun `a header may name the columns in other words, languages and orders`() {
        val expected = listOf(KeywordTransferEntry("alfândega", "Burla", caseSensitive = true, ignoreAccents = false))
        listOf(
            "Description,Accents,Case,Word\nBurla,no,yes,alfândega",
            "Palavra-chave;Descrição;Maiúsculas;Ignorar acentos\nalfândega;Burla;sim;não",
            "nota,palabra clave,case_sensitive,ignoreAccents\nBurla,alfândega,VERDADERO,FALSO",
            "Anahtar kelime;Açıklama;Case-sensitive;Aksanları yok say\nalfândega;Burla;DOĞRU;YANLIŞ",
            "关键词,说明,区分大小写,忽略变音符号\nalfândega,Burla,是,否",
            // Its keyword column has a name this doesn't know, but the others give the header away.
            "Mot-clé;description;case_sensitive;ignore_accents\nalfândega;Burla;1;0",
        ).forEach { assertEquals(it, expected, parse(it, FileKind.CSV).entries) }
    }

    @Test
    fun `semicolons are the separator when the header or the first rows use them`() {
        assertEquals(listOf("Ganhe 50,00 euros" to "prémio"), pairs("Ganhe 50,00 euros;prémio;0;1\n"))
        assertEquals(listOf("alfândega" to "burla, comum"), pairs("keyword;description\nalfândega;burla, comum"))
        assertEquals(listOf("Olá, sou eu, mãe" to "familiar"), pairs("Olá, sou eu, mãe;familiar"))
        assertEquals(listOf("alfândega" to "Fake; do not click"), pairs("alfândega,\"Fake; do not click\"\n"))
        assertEquals(listOf("alfândega" to "Fake; do not click"), pairs("alfândega,Fake; do not click\n"))
        assertEquals(listOf("alfândega" to "burla"), pairs("keyword\tdescription\nalfândega\tburla"))
    }

    @Test
    fun `a text file is a table only when it has a header`() {
        val table = "keyword;description;ignore_accents\nalfândega;burla;0"
        listOf(FileKind.TXT, null).forEach { kind ->
            assertEquals(listOf(KeywordTransferEntry("alfândega", "burla")), parse(table, kind).entries)
            // Cut at its commas this would become "Responda", which half of all texts have in them.
            assertEquals(listOf("Responda, já, sim"), parse("Responda, já, sim", kind).entries.map { it.keyword })
        }
    }

    @Test
    fun `JSON is read as the app writes it, or as a bare array`() {
        val alfandega = KeywordTransferEntry("alfândega", "Burla", caseSensitive = true, ignoreAccents = true)
        val full = """{"keyword":"alfândega","description":"Burla","case_sensitive":true,"ignore_accents":true}"""
        listOf(
            """{"format":"callshield-keywords","version":1,"entries":[$full]}""",
            """{"extra":{"entries":1},"keywords":[$full],"more":[1,2]}""",
            "[$full]",
            """[{"palavra":"alfândega","note":"Burla","caseSensitive":"sim","ignoreAccents":1,"since":null}]""",
        ).forEach { json ->
            assertEquals(json, listOf(alfandega), parse(json, FileKind.JSON).entries)
            assertEquals("found without the name's help", listOf(alfandega), parse(json).entries)
        }
        assertEquals(listOf("taxa", "404"), parse("""["taxa", 404, null, ["x"], ""]""").entries.map { it.keyword })
        assertEquals(3, parse("""["taxa", 404, null, ["x"], ""]""").skipped)
        assertEquals(emptyList<KeywordTransferEntry>(), parse("[]").entries)
    }

    @Test
    fun `broken JSON and another kind of file are refused`() {
        listOf("""{"entries":[{"keyword":"taxa"}""", """{"format":"callshield-keywords"}""", """["taxa"] ["x"]""", "taxa", "\"taxa\"", "").forEach { json ->
            assertThrows(json, KeywordListFormatException::class.java) { parse(json, FileKind.JSON) }
        }
        // The blocked and trusted lists' own files, picked here by mistake.
        assertThrows(KeywordListFormatException::class.java) { parse("number,name,note\n+12125550101,Rosa,\n", FileKind.CSV) }
        assertEquals(emptyList<KeywordTransferEntry>(), parse("""{"format":"callshield-trusted","entries":[{"number":"+12125550101"}]}""").entries)
    }

    @Test
    fun `keywords too short or too long to use are skipped and counted`() {
        val long = "x".repeat(200)
        val parsed = parse("a\né\n関\n세\n1️⃣\n\u200B\u200Bb\na b\n関税\n$long\n${long}x\ncaf\uFFFD\n", FileKind.TXT)

        assertEquals(listOf("a b", "関税", long), parsed.entries.map { it.keyword })
        assertEquals(8, parsed.skipped)
        val csv = parse("keyword,description\n,no keyword\nx,too short\ntaxa,ok\n,\n,,,\n", FileKind.CSV)
        assertEquals(listOf("taxa"), csv.entries.map { it.keyword })
        assertEquals(2, csv.skipped)
    }

    @Test
    fun `the first of two rows with the same keyword is kept`() {
        val parsed = parse("Alfândega,first,1\n alfândega ,second,0\nalfandega,third,0\n", FileKind.CSV)

        assertEquals(listOf("Alfândega" to "first", "alfandega" to "third"), parsed.entries.map { it.keyword to it.description })
        assertEquals(1, parsed.repeated)
        assertEquals(0, parsed.skipped)
    }

    @Test
    fun `control characters become spaces and a description is kept short`() {
        val entry = parse("""[{"keyword":"taxa\nde\u0007entrega ","description":"${"é".repeat(300)}"}]""").entries.single()

        assertEquals("taxa de entrega", entry.keyword)
        assertEquals("é".repeat(200), entry.description)
    }

    @Test
    fun `a list over the limit is refused whole`() {
        val most = List(KeywordListParser.MAX_KEYWORDS) { "taxa $it" }
        val quoted = { keywords: List<String> -> keywords.joinToString(prefix = "[", postfix = "]") { "\"$it\"" } }
        assertEquals(most.size, parse(most.joinToString("\n")).entries.size)
        assertEquals(most.size, parse("keyword\n" + most.joinToString("\n"), FileKind.CSV).entries.size)
        assertEquals(most.size, parse(quoted(most)).entries.size)
        val over = most + "taxa a mais"
        assertThrows(KeywordListTooLongException::class.java) { parse(over.joinToString("\n")) }
        assertThrows(KeywordListTooLongException::class.java) { parse(over.joinToString("\n"), FileKind.CSV) }
        assertThrows(KeywordListTooLongException::class.java) { parse(quoted(over)) }
    }

    @Test
    fun `UTF-8 with or without its mark and Excel's windows-1252 decode the same`() {
        val text = "keyword;description\nalfândega;Operação falsa – 50 €\n"
        val utf8 = text.toByteArray()
        val mark = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        listOf(utf8, mark + utf8, text.toByteArray(WINDOWS_1252), text.replace("\n", "\r\n").toByteArray(WINDOWS_1252)).forEach { bytes ->
            assertEquals(text, KeywordListParser.decode(bytes))
        }
        assertEquals("operação\nalfândega", KeywordListParser.decode("operação\ralfândega".toByteArray(WINDOWS_1252)))
    }

    @Test
    fun `a spreadsheet, a picture, UTF-16 and a web page aren't text lists`() {
        val workbook = byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14, 0x00, 0x06, 0x00, 0xE2.toByte(), 0x9A.toByte())
        val picture = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x01, 0x02)
        listOf(
            workbook,
            picture,
            byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "alfândega".toByteArray(Charsets.UTF_16LE),
            "taxa\n".toByteArray(Charsets.UTF_16LE),
            byteArrayOf(0x81.toByte(), 0x41, 0x42),
            "\n <!DOCTYPE html>\n<html lang=\"pt\">".toByteArray(),
            "{\\rtf1\\ansi taxa}".toByteArray(),
        ).forEach { bytes ->
            assertThrows(bytes.toString(Charsets.ISO_8859_1), KeywordListFormatException::class.java) { KeywordListParser.decode(bytes) }
        }
    }

    private fun parse(
        text: String,
        kind: FileKind? = null,
    ) = KeywordListParser.parse(text, kind)

    private fun pairs(csv: String) = parse(csv, FileKind.CSV).entries.map { it.keyword to it.description }

    private fun accents(parsed: KeywordTransferParse) = parsed.entries.associate { it.keyword to it.ignoreAccents }

    private companion object {
        val WINDOWS_1252: Charset = Charset.forName("windows-1252")
    }
}
