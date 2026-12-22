package com.sysadmindoc.callshield.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** #53: which attention sound a ring gets, and how the user's own ones are stored. */
class AttentionSoundsTest {
    private val picks = listOf("twin_bell", "horn", "sonar")

    private fun pick(
        rotation: AttentionRotation,
        last: String? = null,
        since: Long = 20_000,
        today: Long = 20_000,
        from: List<String> = picks,
    ) = AttentionRotation.pick(from, rotation, last, since, today)

    @Test
    fun `the same sound stays the first one picked`() {
        assertEquals("twin_bell", pick(AttentionRotation.SAME, last = "sonar", today = 20_400))
    }

    @Test
    fun `a different one each call goes round and never repeats the last`() {
        var last: String? = null
        val played =
            List(7) {
                val next = pick(AttentionRotation.EACH_CALL, last)
                assertNotEquals("twice running", last, next)
                last = next
                next
            }

        assertEquals(listOf("twin_bell", "horn", "sonar", "twin_bell", "horn", "sonar", "twin_bell"), played)
    }

    @Test
    fun `each call starts over when the last one was taken off the list`() {
        assertEquals("twin_bell", pick(AttentionRotation.EACH_CALL, last = "two_tone"))
        assertEquals("twin_bell", pick(AttentionRotation.EACH_CALL, last = "twin_bell", from = listOf("twin_bell")))
    }

    @Test
    fun `a 7-day turn changes on the seventh day and comes round again`() {
        assertEquals("twin_bell", pick(AttentionRotation.WEEK, today = 20_000))
        assertEquals("twin_bell", pick(AttentionRotation.WEEK, today = 20_006))
        assertEquals("horn", pick(AttentionRotation.WEEK, today = 20_007))
        assertEquals("sonar", pick(AttentionRotation.WEEK, today = 20_014))
        assertEquals("twin_bell", pick(AttentionRotation.WEEK, today = 20_021))
    }

    @Test
    fun `a 14-day turn takes twice as long`() {
        assertEquals("twin_bell", pick(AttentionRotation.TWO_WEEKS, today = 20_013))
        assertEquals("horn", pick(AttentionRotation.TWO_WEEKS, today = 20_014))
        assertEquals("sonar", pick(AttentionRotation.TWO_WEEKS, today = 20_041))
    }

    @Test
    fun `a clock set back still lands on a picked sound`() {
        assertEquals("sonar", pick(AttentionRotation.WEEK, today = 19_999))
        assertEquals("horn", pick(AttentionRotation.WEEK, today = 19_990))
    }

    @Test
    fun `nothing picked is nothing to play`() {
        AttentionRotation.entries.forEach { rotation -> assertNull(pick(rotation, from = emptyList())) }
    }

    @Test
    fun `a rotation or sound this version doesn't know is passed over`() {
        assertEquals(AttentionRotation.SAME, AttentionRotation.of("hourly"))
        assertEquals(AttentionRotation.SAME, AttentionRotation.of(null))
        assertNull(AttentionSound.of("foghorn"))
        AttentionSound.entries.forEach { assertEquals(it, AttentionSound.of(it.id)) }
        AttentionRotation.entries.forEach { assertEquals(it, AttentionRotation.of(it.id)) }
    }

    @Test
    fun `own sounds come back as they were stored`() {
        val sounds = listOf(OwnSound("ring-a.mp3", "Grandma's bell, loud", picked = false), OwnSound("ring-b.ogg", ""))

        assertEquals(sounds, OwnSound.decode(OwnSound.encode(sounds)))
        assertEquals(emptyList<OwnSound>(), OwnSound.decode(null))
        assertEquals(emptyList<OwnSound>(), OwnSound.decode("ring-a.mp3"))
    }

    @Test
    fun `a file name holding the list's own marks can't add a sound`() {
        val tricky = "Bell" + Char(0x1E) + "ring-x.mp3" + Char(0x1F) + "X"

        assertEquals(
            listOf(OwnSound("ring-a.mp3", "Bell ring-x.mp3 X")),
            OwnSound.decode(OwnSound.encode(listOf(OwnSound("ring-a.mp3", tricky)))),
        )
    }
}
