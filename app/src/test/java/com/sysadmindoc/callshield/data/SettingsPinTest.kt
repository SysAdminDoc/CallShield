package com.sysadmindoc.callshield.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Settings PIN's hash and its wrong-try schedule. Hashes here use few iterations to stay quick. */
class SettingsPinTest {
    private val fewIterations = 1_000
    private val fixedSalt = ByteArray(16) { it.toByte() }

    @Test
    fun `a PIN is 4 to 8 plain digits`() {
        listOf("1234", "00000", "12345678").forEach { assertTrue(it, SettingsPin.isValid(it)) }
        val arabicIndic = String(CharArray(4) { Char(ARABIC_INDIC_ONE + it) })
        listOf("", "123", "123456789", "12a4", "12 34", "-123", arabicIndic).forEach { assertFalse(it, SettingsPin.isValid(it)) }
    }

    @Test
    fun `a hash matches its own PIN and no other, and doesn't hold the PIN`() {
        val stored = SettingsPin.hash("2468", fixedSalt, fewIterations)

        assertTrue(SettingsPin.matches("2468", stored))
        listOf("2469", "24680", "8642", "0000").forEach { assertFalse(it, SettingsPin.matches(it, stored)) }
        assertFalse(stored.contains("2468"))
        assertTrue(stored.startsWith("v1:$fewIterations:"))
    }

    @Test
    fun `the same PIN gets a new salt every time it's set`() {
        val first = SettingsPin.hash("2468", iterations = fewIterations)
        val second = SettingsPin.hash("2468", iterations = fewIterations)

        assertNotEquals(first, second)
        assertTrue(SettingsPin.matches("2468", first))
        assertTrue(SettingsPin.matches("2468", second))
    }

    @Test
    fun `a damaged or foreign stored value matches nothing`() {
        val good = SettingsPin.hash("2468", fixedSalt, fewIterations)
        val parts = good.split(':')
        val damaged =
            listOf(
                "",
                "2468",
                good.dropLast(4),
                "v2:" + parts.drop(1).joinToString(":"),
                listOf(parts[0], "0", parts[2], parts[3]).joinToString(":"),
                listOf(parts[0], "lots", parts[2], parts[3]).joinToString(":"),
                listOf(parts[0], parts[1], "", parts[3]).joinToString(":"),
                listOf(parts[0], parts[1], parts[2], "not base64!").joinToString(":"),
                "$good:extra",
            )
        damaged.forEach { assertFalse(it, SettingsPin.matches("2468", it)) }
    }

    @Test
    fun `four wrong tries are free, then each locks entry twice as long up to an hour`() {
        (0..4).forEach { assertEquals("after $it", 0L, SettingsPin.lockoutMs(it)) }
        assertEquals(30_000L, SettingsPin.lockoutMs(5))
        assertEquals(60_000L, SettingsPin.lockoutMs(6))
        assertEquals(120_000L, SettingsPin.lockoutMs(7))
        assertEquals(1_920_000L, SettingsPin.lockoutMs(11))
        assertEquals(SettingsPin.MAX_LOCKOUT_MS, SettingsPin.lockoutMs(12))
        assertEquals(SettingsPin.MAX_LOCKOUT_MS, SettingsPin.lockoutMs(Int.MAX_VALUE))
    }

    @Test
    fun `a saved lockout is over once passed and never more than an hour off`() {
        val now = 1_800_000_000_000L

        assertEquals(0L, SettingsPin.effectiveLockout(null, now))
        assertEquals(0L, SettingsPin.effectiveLockout(now - 1, now))
        assertEquals(0L, SettingsPin.effectiveLockout(now, now))
        assertEquals(now + 30_000L, SettingsPin.effectiveLockout(now + 30_000L, now))
        // The clock went back five hours after an hour's lockout began.
        assertEquals(now + SettingsPin.MAX_LOCKOUT_MS, SettingsPin.effectiveLockout(now + 5 * 3_600_000L, now))
    }

    private companion object {
        const val ARABIC_INDIC_ONE = 0x0661
    }
}
