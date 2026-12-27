package com.sysadmindoc.callshield.service

import com.sysadmindoc.callshield.data.StirShakenSemantics
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactVerificationWarningTest {
    @Test
    fun `only a contact call whose caller ID failed the carrier's check gets the notice, and the switch turns it off`() {
        val contact = "contact_whitelist"
        assertTrue(ContactVerificationWarning.shouldWarn(contact, StirShakenSemantics.VERIFICATION_STATUS_FAILED, enabled = true))
        // Most networks don't sign every call, so passed and not verified say nothing.
        assertFalse(ContactVerificationWarning.shouldWarn(contact, StirShakenSemantics.VERIFICATION_STATUS_PASSED, enabled = true))
        assertFalse(ContactVerificationWarning.shouldWarn(contact, StirShakenSemantics.VERIFICATION_STATUS_NOT_VERIFIED, enabled = true))
        assertFalse(ContactVerificationWarning.shouldWarn(contact, null, enabled = true))
        assertFalse(ContactVerificationWarning.shouldWarn(contact, StirShakenSemantics.VERIFICATION_STATUS_FAILED, enabled = false))
        // Other allowed calls have their own paths; a failed unknown caller is StirShakenChecker's to block.
        assertFalse(ContactVerificationWarning.shouldWarn("manual_whitelist", StirShakenSemantics.VERIFICATION_STATUS_FAILED, enabled = true))
        assertFalse(ContactVerificationWarning.shouldWarn("", StirShakenSemantics.VERIFICATION_STATUS_FAILED, enabled = true))
    }
}
