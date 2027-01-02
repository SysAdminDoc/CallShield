package com.sysadmindoc.callshield.data

import android.app.Application
import androidx.datastore.preferences.core.mutablePreferencesOf
import com.sysadmindoc.callshield.data.BackupRestore.BackupCallTimeLimit
import com.sysadmindoc.callshield.data.BackupRestore.BackupSettings
import com.sysadmindoc.callshield.data.CallTimeLimitPolicy.Scope
import com.sysadmindoc.callshield.data.CallTimeLimitPolicy.TrustedPerson
import com.sysadmindoc.callshield.data.repository.callTimeLimitSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** On Android's own number reading: the plain JVM has none, so every national number would look like a local one. */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class CallTimeLimitPolicyTest {
    @Test
    fun `a length that isn't one of the choices reads as ten minutes`() {
        assertEquals(10, CallTimeLimitPolicy.clampMinutes(null))
        assertEquals(10, CallTimeLimitPolicy.clampMinutes(7))
        assertEquals(10, CallTimeLimitPolicy.clampMinutes(0))
        CallTimeLimitPolicy.MINUTE_CHOICES.forEach { assertEquals(it, CallTimeLimitPolicy.clampMinutes(it)) }
    }

    @Test
    fun `a trusted person needs a number a dialer can call`() {
        assertNull(CallTimeLimitPolicy.trustedPerson("Ann", ""))
        assertNull(CallTimeLimitPolicy.trustedPerson("Ann", "12"))
        assertNull(CallTimeLimitPolicy.trustedPerson("Ann", "call me"))
        assertEquals(TrustedPerson("Ann", "5551234567"), CallTimeLimitPolicy.trustedPerson("  Ann ", "(555) 123-4567"))
        assertEquals(TrustedPerson("", "+15551234567"), CallTimeLimitPolicy.trustedPerson(null, " +1 555-123-4567"))
        assertEquals("+15551234567", TrustedPerson("", "+15551234567").label)
        assertEquals("Ann", TrustedPerson("Ann", "+15551234567").label)
        assertEquals(CallTimeLimitPolicy.MAX_NAME_LENGTH, CallTimeLimitPolicy.trustedPerson("A".repeat(200), "5551234567")!!.name.length)
    }

    @Test
    fun `known callers talk freely only when the limit is for numbers not in contacts`() {
        assertFalse(CallTimeLimitPolicy.applies(Scope.NOT_IN_CONTACTS, known = true))
        assertTrue(CallTimeLimitPolicy.applies(Scope.NOT_IN_CONTACTS, known = false))
        assertTrue(CallTimeLimitPolicy.applies(Scope.ALL_CALLS, known = true))
        assertTrue(CallTimeLimitPolicy.applies(Scope.ALL_CALLS, known = false))
    }

    @Test
    fun `with no extending for unknown callers only a known caller can get more time`() {
        val strict = CallTimeLimitPolicy.Settings(enabled = true, strictUnknown = true)
        assertFalse(CallTimeLimitPolicy.canExtend(strict, known = false))
        assertTrue(CallTimeLimitPolicy.canExtend(strict, known = true))
        assertTrue(CallTimeLimitPolicy.canExtend(strict.copy(strictUnknown = false), known = false))
    }

    @Test
    fun `no extending for unknown callers is read back and carried by a backup`() {
        val phone = mutablePreferencesOf()
        assertFalse(phone.callTimeLimitSettings().strictUnknown)

        BackupSettings(callTimeLimit = BackupCallTimeLimit(enabled = true, strictUnknown = true)).sanitized().writeTo(phone)

        assertTrue(phone.callTimeLimitSettings().strictUnknown)
        assertTrue(phone.toBackupSettings().callTimeLimit!!.strictUnknown)
    }

    @Test
    fun `numbers match across a country code but not on a short tail`() {
        assertTrue(CallTimeLimitPolicy.sameNumber("5551234567", "+15551234567"))
        assertTrue(CallTimeLimitPolicy.sameNumber("+1 (555) 123-4567", "5551234567"))
        assertFalse(CallTimeLimitPolicy.sameNumber("4567", "5551234567"))
        assertFalse(CallTimeLimitPolicy.sameNumber("5551234568", "5551234567"))
        assertFalse(CallTimeLimitPolicy.sameNumber("", "5551234567"))
        assertFalse(CallTimeLimitPolicy.sameNumber(null, null))
    }

    @Test
    fun `a national number is read by the phone's own country`() {
        fun same(
            first: String,
            second: String,
            vararg homes: String,
        ): Boolean {
            val result = CallTimeLimitPolicy.sameNumber(first, second, homes.toList())
            assertEquals("either way round", result, CallTimeLimitPolicy.sameNumber(second, first, homes.toList()))
            return result
        }

        assertTrue(same("0612345678", "+33612345678", "FR"))
        assertTrue(same("07700 900123", "+44 7700 900123", "GB"))
        assertTrue(same("912 345 678", "+351 912 345 678", "PT"))
        assertTrue("Italy keeps its 0", same("06 1234 5678", "+39 06 1234 5678", "IT"))
        assertTrue("dialed with the 00 prefix", same("0033612345678", "06 12 34 56 78", "FR"))
        assertTrue("the second SIM's country", same("0612345678", "+33612345678", "US", "FR"))
        assertTrue(same("2125551234", "+1 212-555-1234", "US"))
        assertTrue("an area code that ends in 0", same("555-1234", "+1 310-555-1234", "US"))

        assertFalse("Rome isn't a French mobile", same("0612345678", "+390612345678", "FR"))
        assertFalse("also without the 0", same("612345678", "+390612345678", "FR"))
        assertFalse(same("+33 6 12 34 56 78", "+39 06 1234 5678", "FR"))
        assertFalse(same("+33 6 12 34 56 78", "+39 06 1234 5678", "IT"))
        assertFalse(same("+1 212-555-1234", "+1 646-555-1234", "US"))
        assertFalse(same("0612345679", "+33612345678", "FR"))
        assertFalse(same("0712345678", "+33612345678", "FR"))
    }

    @Test
    fun `call instead isn't offered when the trusted person is the one on the line`() {
        val ann = TrustedPerson("Ann", "5551234567")
        assertFalse(CallTimeLimitPolicy.offersCallInstead(null, "+12025550143"))
        assertFalse(CallTimeLimitPolicy.offersCallInstead(ann, "+15551234567"))
        assertTrue(CallTimeLimitPolicy.offersCallInstead(ann, "+12025550143"))
        assertTrue("a hidden caller still gets the offer", CallTimeLimitPolicy.offersCallInstead(ann, ""))
    }

    @Test
    fun `stored settings read back with anything out of range at its default`() {
        assertEquals(CallTimeLimitPolicy.Settings(), mutablePreferencesOf().callTimeLimitSettings())
        val stored =
            mutablePreferencesOf(
                SpamRepository.KEY_CALL_TIME_LIMIT to true,
                SpamRepository.KEY_CALL_TIME_LIMIT_MINUTES to 7,
                SpamRepository.KEY_CALL_TIME_LIMIT_SCOPE to "everyone",
                SpamRepository.KEY_TRUSTED_PERSON_NAME to "Ann",
                SpamRepository.KEY_TRUSTED_PERSON_NUMBER to "12",
            )
        assertEquals(
            CallTimeLimitPolicy.Settings(enabled = true, minutes = 10, scope = Scope.NOT_IN_CONTACTS, trustedPerson = null),
            stored.callTimeLimitSettings(),
        )
        stored[SpamRepository.KEY_CALL_TIME_LIMIT_SCOPE] = Scope.ALL_CALLS.storageKey
        stored[SpamRepository.KEY_TRUSTED_PERSON_NUMBER] = "+15551234567"
        assertEquals(Scope.ALL_CALLS, stored.callTimeLimitSettings().scope)
        assertEquals(TrustedPerson("Ann", "+15551234567"), stored.callTimeLimitSettings().trustedPerson)
    }

    @Test
    fun `a backup from before the call time limit leaves the phone's alone`() {
        val phone =
            mutablePreferencesOf(
                SpamRepository.KEY_CALL_TIME_LIMIT to true,
                SpamRepository.KEY_CALL_TIME_LIMIT_MINUTES to 30,
                SpamRepository.KEY_TRUSTED_PERSON_NAME to "Ann",
                SpamRepository.KEY_TRUSTED_PERSON_NUMBER to "+15551234567",
            )

        BackupSettings().sanitized().writeTo(phone)

        assertEquals(true, phone[SpamRepository.KEY_CALL_TIME_LIMIT])
        assertEquals(30, phone[SpamRepository.KEY_CALL_TIME_LIMIT_MINUTES])
        assertEquals("+15551234567", phone[SpamRepository.KEY_TRUSTED_PERSON_NUMBER])
    }

    @Test
    fun `a backup with nobody trusted clears the phone's trusted person and its bad values are fixed`() {
        val phone =
            mutablePreferencesOf(
                SpamRepository.KEY_TRUSTED_PERSON_NAME to "Ann",
                SpamRepository.KEY_TRUSTED_PERSON_NUMBER to "+15551234567",
            )

        BackupSettings(callTimeLimit = BackupCallTimeLimit(enabled = true, minutes = 45, scope = "everyone", trustedPersonName = "Bo", trustedPersonNumber = "1"))
            .sanitized()
            .writeTo(phone)

        assertEquals(true, phone[SpamRepository.KEY_CALL_TIME_LIMIT])
        assertEquals(10, phone[SpamRepository.KEY_CALL_TIME_LIMIT_MINUTES])
        assertEquals(Scope.NOT_IN_CONTACTS.storageKey, phone[SpamRepository.KEY_CALL_TIME_LIMIT_SCOPE])
        assertNull(phone[SpamRepository.KEY_TRUSTED_PERSON_NAME])
        assertNull(phone[SpamRepository.KEY_TRUSTED_PERSON_NUMBER])
    }
}
