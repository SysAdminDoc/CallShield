package com.sysadmindoc.callshield.data

import com.sysadmindoc.callshield.data.YacbArchives.COUNT_OFFSET
import com.sysadmindoc.callshield.data.YacbArchives.Item
import com.sysadmindoc.callshield.data.YacbArchives.community
import com.sysadmindoc.callshield.data.YacbArchives.featured
import com.sysadmindoc.callshield.data.YacbArchives.putInt
import com.sysadmindoc.callshield.data.YacbArchives.zip
import com.sysadmindoc.callshield.data.model.CallerLabelCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.ByteArrayInputStream

/**
 * A YACB database export becomes caller labels. Every archive here is built
 * byte by byte ([YacbArchives]) from the format the parser documents.
 */
class YacbDatabaseParserTest {
    @Test
    fun `numbers voted down block under their category, and others label only when there's something to say`() {
        val archive =
            zip(
                "data_slice_0.dat" to
                    community(
                        // positive, negative, neutral, unknown, category
                        Item(12125550101, 0, 9, 1, 0, 1),
                        Item(12125550102, 1, 5, 0, 0, 2),
                        Item(12125550103, 0, 3, 0, 0, 10),
                        Item(12125550104, 0, 4, 1, 0, 18),
                        Item(12125550105, 7, 0, 1, 0, 100),
                        Item(12125550106, 2, 1, 3, 0, 16),
                        Item(12125550107, 6, 0, 0, 0, 0),
                        Item(12125550108, 1, 1, 5, 0, 0),
                        // Voted down, but not by more than the rest together.
                        Item(12125550109, 2, 3, 1, 0, 1),
                    ),
            )

        val rows = YacbDatabaseParser.parse(ByteArrayInputStream(archive), maxRows = 100)

        assertEquals(
            listOf(
                row(12125550101, CallerLabelCategory.TELEMARKETER),
                row(12125550102, CallerLabelCategory.DEBT_COLLECTOR),
                row(12125550103, CallerLabelCategory.SCAM),
                row(12125550104, CallerLabelCategory.SPAM),
                row(12125550105, CallerLabelCategory.SAFE),
                row(12125550106, CallerLabelCategory.BUSINESS),
                row(12125550107, CallerLabelCategory.SAFE),
            ),
            rows,
        )
    }

    @Test
    fun `a featured name labels its number, and a voted-down number keeps blocking under its name`() {
        val archive =
            zip(
                "sia/data_slice_0.dat" to community(Item(12125550101, 0, 9, 0, 0, 10)),
                "sia/featured_slice_0.dat" to featured(12125550101 to "Fake Bank Support", 13105550123 to "City Pharmacy"),
            )

        val rows = YacbDatabaseParser.parse(ByteArrayInputStream(archive), maxRows = 100)

        assertEquals(
            listOf(
                Triple("+12125550101", "Fake Bank Support", CallerLabelCategory.SCAM),
                Triple("+13105550123", "City Pharmacy", CallerLabelCategory.BUSINESS),
            ),
            rows,
        )
    }

    @Test
    fun `a slice's deletions take numbers back out, and numbers too short or long are dropped`() {
        val archive =
            zip(
                "data_slice_0.dat" to community(Item(12125550101, 0, 9, 0, 0, 1), Item(12125550102, 0, 9, 0, 0, 1)),
                "data_slice_1.dat" to community(Item(123456, 0, 9, 0, 0, 1), Item(1234567890123456, 0, 9, 0, 0, 1), deletes = listOf(12125550101)),
            )

        val rows = YacbDatabaseParser.parse(ByteArrayInputStream(archive), maxRows = 100)

        assertEquals(listOf(row(12125550102, CallerLabelCategory.TELEMARKETER)), rows)
    }

    @Test
    fun `past the row cap, blocking numbers are kept ahead of the rest`() {
        val archive =
            zip(
                "data_slice_0.dat" to
                    community(
                        Item(12125550201, 7, 0, 0, 0, 100),
                        Item(12125550202, 0, 7, 0, 0, 1),
                        Item(12125550203, 0, 7, 0, 0, 10),
                        Item(12125550204, 0, 7, 0, 0, 2),
                    ),
            )

        val rows = YacbDatabaseParser.parse(ByteArrayInputStream(archive), maxRows = 2)

        assertEquals(listOf("+12125550202", "+12125550203"), rows.map { it.first })
    }

    @Test
    fun `past the row cap, the phone's own country comes first and the rest is counted as left out`() {
        val archive =
            zip(
                "data_slice_0.dat" to
                    community(
                        Item(442071230001, 0, 7, 0, 0, 1),
                        Item(442071230002, 0, 7, 0, 0, 1),
                        Item(12125550301, 0, 7, 0, 0, 10),
                        Item(442071230003, 0, 7, 0, 0, 1),
                        Item(12125550302, 0, 7, 0, 0, 10),
                        Item(12125550303, 7, 0, 0, 0, 100),
                    ),
            )

        val read = YacbDatabaseParser.read(ByteArrayInputStream(archive), maxRows = 3, preferredCallingCode = "1")

        assertEquals(listOf("+12125550301", "+12125550302", "+442071230002"), read.rows.map { it.first })
        // Two UK numbers pushed out or refused, and the safe number that didn't fit after the spam ones.
        assertEquals(3, read.leftOut)
        assertEquals(0, YacbDatabaseParser.read(ByteArrayInputStream(archive), maxRows = 100).leftOut)
    }

    @Test
    fun `a slice may claim as many items as the byte cap can hold`() {
        val claimed = (YacbDatabaseParser.MAX_TOTAL_BYTES / 13).toInt()
        assertEquals(claimed, YacbDatabaseParser.MAX_ITEMS)
        // Claimed but not there: read until the slice runs out, not refused for its count.
        val error =
            assertThrows(ExternalBlocklistValidationException::class.java) {
                YacbDatabaseParser.parse(ByteArrayInputStream(zip("data_slice_0.dat" to community().also { putInt(it, COUNT_OFFSET, claimed) })), 100)
            }
        assertEquals("YACB database: a slice ends early", error.message)
    }

    @Test
    fun `counts and lengths the file can't back up are refused`() {
        // Claims three items and holds one.
        val short = community(Item(12125550101, 0, 9, 0, 0, 1)).also { putInt(it, COUNT_OFFSET, 3) }
        assertRefused(zip("data_slice_0.dat" to short))
        // A count past what any export holds is refused before reading.
        val huge = community().also { putInt(it, COUNT_OFFSET, Int.MAX_VALUE) }
        assertRefused(zip("data_slice_0.dat" to huge))
        assertRefused(zip("data_slice_0.dat" to community().also { putInt(it, COUNT_OFFSET, -1) }))
        // A featured name longer than any real one.
        val longName = featured(12125550101 to "x".repeat(YacbDatabaseParser.MAX_NAME_BYTES + 1))
        assertRefused(zip("featured_slice_0.dat" to longName))
        // No end mark, a foreign header, nothing YACB at all.
        val community = community(Item(12125550101, 0, 9, 0, 0, 1))
        assertRefused(zip("data_slice_0.dat" to community.copyOf(community.size - 6)))
        assertRefused(zip("data_slice_0.dat" to community.copyOf().also { "ABCD".toByteArray().copyInto(it) }))
        assertRefused(zip("readme.txt" to "hello".toByteArray()))
        assertRefused("number,label\n+12125550101,Spam\n".toByteArray())
    }

    @Test
    fun `an archive that inflates past its caps or holds too many files is refused`() {
        val limits = YacbDatabaseParser.Limits(entries = 3, entryBytes = 4_096, totalBytes = 8_192)
        val padded = community(Item(12125550101, 0, 9, 0, 0, 1)) + ByteArray(5_000)
        assertRefused(zip("data_slice_0.dat" to padded), limits, ExternalBlocklistFailureReason.OVERSIZE)
        val slices = (0 until 3).map { "data_slice_$it.dat" to (community(Item(12125550101 + it, 0, 9, 0, 0, 1)) + ByteArray(2_900)) }
        assertRefused(zip(*slices.toTypedArray()), limits, ExternalBlocklistFailureReason.OVERSIZE)
        val many = (0 until 4).map { "data_slice_$it.dat" to community(Item(12125550101 + it, 0, 9, 0, 0, 1)) }
        assertRefused(zip(*many.toTypedArray()), limits)
        // Inside the caps, the same archive reads.
        assertEquals(3, YacbDatabaseParser.parse(ByteArrayInputStream(zip(*many.take(3).toTypedArray())), 100, limits).size)
    }

    private fun assertRefused(
        archive: ByteArray,
        limits: YacbDatabaseParser.Limits = YacbDatabaseParser.Limits(),
        reason: ExternalBlocklistFailureReason = ExternalBlocklistFailureReason.INVALID_FORMAT,
    ) {
        val error =
            assertThrows(ExternalBlocklistValidationException::class.java) {
                YacbDatabaseParser.parse(ByteArrayInputStream(archive), 100, limits)
            }
        assertEquals(error.message, reason, error.reason)
    }

    private fun row(
        number: Long,
        category: String,
    ) = Triple("+$number", "", category)
}
