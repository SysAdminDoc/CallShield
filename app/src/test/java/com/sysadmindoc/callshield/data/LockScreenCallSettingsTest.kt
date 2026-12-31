package com.sysadmindoc.callshield.data

import androidx.datastore.preferences.core.mutablePreferencesOf
import com.sysadmindoc.callshield.data.CallTimeLimitPolicy.TrustedPerson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #80: who the lock screen's emergency buttons call, and how that is stored. */
class LockScreenCallSettingsTest {
    @Test
    fun `it's off with nobody picked, and shows nothing until both are there`() {
        val fresh = LockScreenCallSettings.from(mutablePreferencesOf())

        assertFalse(fresh.enabled)
        assertEquals(emptyList<TrustedPerson>(), fresh.people)
        assertFalse(fresh.copy(enabled = true).active)
        assertFalse(LockScreenCallSettings(people = listOf(ANN)).active)
        assertTrue(LockScreenCallSettings(enabled = true, people = listOf(ANN)).active)
    }

    @Test
    fun `the people come back as they were stored, in order`() {
        val preferences = mutablePreferencesOf()
        val tricky = TrustedPerson("Bob = work, #2", "5559876543")

        LockScreenCallSettings(enabled = true, people = listOf(tricky, ANN)).writeTo(preferences)

        assertEquals(LockScreenCallSettings(enabled = true, people = listOf(tricky, ANN)), LockScreenCallSettings.from(preferences))
    }

    @Test
    fun `taking the last person off leaves no number behind`() {
        val preferences = mutablePreferencesOf()
        LockScreenCallSettings(enabled = true, people = listOf(ANN)).writeTo(preferences)

        LockScreenCallSettings.from(preferences).withPerson(0, null).writeTo(preferences)

        assertNull(preferences[SpamRepository.KEY_LOCK_SCREEN_CALL_PEOPLE])
        assertTrue("the switch stays where it was", LockScreenCallSettings.from(preferences).enabled)
    }

    @Test
    fun `a name with a line break can't add a person of its own`() {
        val preferences = mutablePreferencesOf()

        LockScreenCallSettings(enabled = true, people = listOf(TrustedPerson("Ann\n5550001111=Mallory", ANN.number))).writeTo(preferences)

        assertEquals(listOf(TrustedPerson("Ann 5550001111=Mallory", ANN.number)), LockScreenCallSettings.from(preferences).people)
    }

    @Test
    fun `a stored line nobody could call, a repeat and a third person are left out`() {
        assertEquals(listOf(ANN, BEN), LockScreenCallSettings.decode("=Nobody\nnot a number=Eve\n+15551234567=Ann\n555-123-4567=Ann again\n5559876543=Ben\n5550001111=Cy"))
        assertEquals(emptyList<TrustedPerson>(), LockScreenCallSettings.decode(null))
    }

    @Test
    fun `a person is added, swapped and taken off by their place`() {
        val one = LockScreenCallSettings(enabled = true).withPerson(0, ANN)
        val two = one.withPerson(1, BEN)

        assertEquals(listOf(ANN), one.people)
        assertEquals(listOf(ANN, BEN), two.people)
        assertEquals(listOf(CY, BEN), two.withPerson(0, CY).people)
        assertEquals("the second moves up", listOf(BEN), two.withPerson(0, null).people)
        assertEquals("nobody there to remove", two, two.withPerson(5, null))
    }

    private companion object {
        val ANN = TrustedPerson("Ann", "+15551234567")
        val BEN = TrustedPerson("Ben", "5559876543")
        val CY = TrustedPerson("Cy", "5550001111")
    }
}
