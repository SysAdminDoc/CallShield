package com.sysadmindoc.callshield.data

import com.sysadmindoc.callshield.data.model.WhitelistEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A saved contact's name comes first, then the private name from the trusted list, then the number. */
class CallerDisplayNameTest {
    @Test
    fun `a contact name wins over a private name`() {
        assertEquals("Ana Ruiz", CallerDisplayName.pick("Ana Ruiz", "Mom's caregiver"))
    }

    @Test
    fun `a private name shows when there's no contact, and a blank one counts as none`() {
        assertEquals("Mom's caregiver", CallerDisplayName.pick(null, " Mom's caregiver "))
        assertEquals("Mom's caregiver", CallerDisplayName.pick("  ", "Mom's caregiver"))
        assertNull(CallerDisplayName.pick(null, ""))
        assertNull(CallerDisplayName.pick("", "   "))
    }

    @Test
    fun `a name is kept to one plain line of at most 80 characters`() {
        assertEquals("Dr. Lee front desk", CallerDisplayName.sanitize("  Dr. Lee\n\tfront   desk "))
        assertEquals("Plumber", CallerDisplayName.sanitize("Plu${Char(0x07)}mber${Char(0x1B)}"))
        assertEquals(CallerDisplayName.MAX_NAME_LENGTH, CallerDisplayName.sanitize("x".repeat(200)).length)
        // Cutting at the limit never leaves a trailing space.
        assertEquals("a".repeat(79), CallerDisplayName.sanitize("a".repeat(79) + " b"))
    }

    @Test
    fun `only entries with a name go into the lookup`() {
        val names =
            CallerDisplayName.namesByNumber(
                listOf(
                    WhitelistEntry(id = 1, number = "+15552345678", name = "Dr. Lee"),
                    WhitelistEntry(id = 2, number = "+15553335678"),
                    WhitelistEntry(id = 3, number = "+15554445678", name = " "),
                ),
            )

        assertEquals(mapOf("+15552345678" to "Dr. Lee"), names)
    }
}
