package com.sysadmindoc.callshield.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OfficialLinesTest {
    @Test
    fun `a published line matches in every form a call or a lookup carries`() {
        for (form in listOf("+18002752273", "18002752273", "8002752273", "(800) 275-2273", "+1 800-275-2273")) {
            assertEquals(form, "Apple Support", OfficialLines.organization(form))
        }
    }

    @Test
    fun `the FBI and Portugal's Polícia Judiciária are known`() {
        assertEquals("FBI", OfficialLines.organization("1-800-225-5324"))
        assertEquals("FBI", OfficialLines.organization("+12023243000"))
        assertEquals("Polícia Judiciária", OfficialLines.organization("+351 211 967 222"))
        assertEquals("Polícia Judiciária", OfficialLines.organization("+351211967000"))
        assertNull("no country code", OfficialLines.organization("211967222"))
    }

    @Test
    fun `the same digits in another country or a near miss match nothing`() {
        assertNull(OfficialLines.organization("+448002752273"))
        assertNull(OfficialLines.organization("+8002752273"))
        assertNull(OfficialLines.organization("8002752274"))
        assertNull(OfficialLines.organization("28002752273"))
        assertNull(OfficialLines.organization(""))
    }
}
