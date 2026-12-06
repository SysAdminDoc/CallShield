package com.sysadmindoc.callshield.service.senior

import com.sysadmindoc.callshield.data.model.WhitelistEntry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SeniorCareCallNotesTest {
    @After
    fun tearDown() = SeniorCareCallNotes.clear()

    @Test
    fun `a flagged call is found by the number the ring reports in another format`() {
        SeniorCareCallNotes.flagged("+15551234567", now = 1_000)

        val note = SeniorCareCallNotes.find("(555) 123-4567", now = 2_000)

        assertTrue(note!!.flagged)
    }

    @Test
    fun `a silenced and flagged call keeps both`() {
        SeniorCareCallNotes.flagged("5551234567", now = 1_000)
        SeniorCareCallNotes.silenced("5551234567", now = 1_100)

        val note = SeniorCareCallNotes.find("5551234567", now = 1_200)!!

        assertTrue(note.flagged)
        assertTrue(note.silenced)
    }

    @Test
    fun `without a number the one call screened just now counts`() {
        SeniorCareCallNotes.silenced("5551234567", now = 1_000)

        assertTrue(SeniorCareCallNotes.find(null, now = 2_000)!!.silenced)
    }

    @Test
    fun `without a number two screened calls are too many to guess between`() {
        SeniorCareCallNotes.flagged("5551234567", now = 1_000)
        SeniorCareCallNotes.flagged("5559876543", now = 1_000)

        assertNull(SeniorCareCallNotes.find("", now = 2_000))
    }

    @Test
    fun `an old note no longer counts`() {
        SeniorCareCallNotes.flagged("5551234567", now = 1_000)

        assertNull(SeniorCareCallNotes.find("5551234567", now = 70_000))
    }

    @Test
    fun `a different number gets nothing`() {
        SeniorCareCallNotes.flagged("5551234567", now = 1_000)

        assertNull(SeniorCareCallNotes.find("5559876543", now = 2_000))
    }

    @Test
    fun `the caller is named by contact, then the trusted number's private name, then the verdict`() {
        val trusted = WhitelistEntry(number = "5551234567", name = " Daughter ", description = "Tuesdays")
        val noteOnly = WhitelistEntry(number = "5551234567", description = "Tuesdays")
        val bare = WhitelistEntry(number = "5551234567")

        assertEquals(SeniorCaller.Named("Mom"), SeniorCaller.pick("Mom", trusted, flagged = true))
        assertEquals(SeniorCaller.Named("Daughter"), SeniorCaller.pick(null, trusted, flagged = true))
        // The note is private and never read out.
        assertEquals(SeniorCaller.Trusted, SeniorCaller.pick(null, noteOnly, flagged = false))
        assertEquals(SeniorCaller.Trusted, SeniorCaller.pick(" ", bare, flagged = false))
        assertEquals(SeniorCaller.PossibleSpam, SeniorCaller.pick(null, null, flagged = true))
        assertEquals(SeniorCaller.Unknown, SeniorCaller.pick(null, null, flagged = false))
    }

    @Test
    fun `only contacts and allow-listed numbers get a missed-call reminder`() {
        val trusted = WhitelistEntry(number = "5551234567", name = "Pharmacy", description = "Refills on Fridays")
        val noteOnly = WhitelistEntry(number = "5551234567", description = "Refills on Fridays")
        val bare = WhitelistEntry(number = "5551234567")

        assertEquals("Mom", SeniorCaller.forReminder("Mom", null, "555-123-4567"))
        assertEquals("Pharmacy", SeniorCaller.forReminder(null, trusted, "555-123-4567"))
        assertEquals("555-123-4567", SeniorCaller.forReminder(null, noteOnly, "555-123-4567"))
        assertEquals("555-123-4567", SeniorCaller.forReminder(null, bare, "555-123-4567"))
        assertNull(SeniorCaller.forReminder(null, null, "555-123-4567"))
    }
}
