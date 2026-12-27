package com.sysadmindoc.callshield.ui.screens.settings

import com.sysadmindoc.callshield.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * From 15 July 2027 UK networks withhold the number of some calls from UK
 * mobiles abroad, which Block unknown numbers would then block. Only a UK SIM
 * gets the note; the default stays as it is.
 */
class HiddenCallerUkNoteTest {
    @Test
    fun `only a UK SIM gets the note about contacts calling from abroad`() {
        assertEquals(R.string.settings_block_unknown_uk_note, hiddenCallerNoteRes("GB"))
        assertNull(hiddenCallerNoteRes("US"))
        assertNull(hiddenCallerNoteRes("FR"))
        assertNull(hiddenCallerNoteRes(null))
    }
}
