package com.sysadmindoc.callshield.data.checker

import android.Manifest
import android.app.Application
import android.telecom.Connection
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.CallbackDetector
import com.sysadmindoc.callshield.data.EmergencyCallMemory
import com.sysadmindoc.callshield.data.ExpectingCall
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.domain.model.CallerIdentity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * After a call to 911 the dispatcher may call back from any number, or from
 * none. The call log stays empty here, as it does on most phones.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class EmergencyCallGraceTest {
    private val context: Application = ApplicationProvider.getApplicationContext()
    private val fixture = IsolatedRepositoryFixture(context)
    private val repo = fixture.repository

    @Before
    fun setUp() {
        shadowOf(context).grantPermissions(Manifest.permission.READ_CONTACTS)
        runBlocking {
            repo.setContactsOnly(true)
            repo.setBlockUnknown(true)
            repo.setStirShaken(true)
            repo.setHeuristics(false)
            repo.setMlScorer(false)
            fixture.dao.insertNumber(SpamNumber(number = LISTED, type = "robocall", source = "github"))
            repo.blockNumber(OWN_BLOCK)
            repo.addWildcardRule("+1646*")
        }
    }

    @After
    fun tearDown() {
        EmergencyCallMemory.clear(context)
        fixture.close()
    }

    @Test
    fun `for four hours after an emergency call unknown callers ring, except the user's own blocks`() =
        runBlocking {
            emergencyCall(minutesAgo = 10)

            assertFalse(repo.isSpam(STRANGER).isSpam)
            assertFalse("a failed caller ID check", repo.isSpam(STRANGER, callerIdentity = FAILED).isSpam)
            assertEquals("emergency_callback", repo.isSpam(LISTED).matchSource)
            assertNull("a hidden number", withheld())
            assertEquals("user_blocklist", repo.isSpam(OWN_BLOCK).matchSource)
            assertTrue("the user's wildcard rule", repo.isSpam(OWN_RULE).isSpam)
        }

    @Test
    fun `after four hours, and without an emergency call, they're all blocked again`() =
        runBlocking {
            listOf(null, 241).forEach { minutesAgo ->
                minutesAgo?.let { emergencyCall(it) }

                assertEquals("contacts_only", repo.isSpam(STRANGER).matchSource)
                assertTrue(repo.isSpam(STRANGER, callerIdentity = FAILED).isSpam)
                assertTrue(repo.isSpam(LISTED).isSpam)
                assertEquals("hidden_number", withheld())
            }
        }

    @Test
    fun `switched off, an emergency call changes nothing, and a lookup never reads it`() =
        runBlocking {
            emergencyCall(minutesAgo = 10)
            assertTrue("a lookup is about the number", repo.isSpam(LISTED, realtimeCall = false).isSpam)

            repo.setEmergencyCallbackGrace(false)
            assertEquals("contacts_only", repo.isSpam(STRANGER).matchSource)
            assertEquals("hidden_number", withheld())
        }

    private fun emergencyCall(minutesAgo: Int) = EmergencyCallMemory.note(context, System.currentTimeMillis() - minutesAgo * 60_000L)

    /** What the screening service asks for a call with no number. */
    private suspend fun withheld(): String? {
        val prefs = repo.readPrefsSnapshot()
        return ExpectingCall.withheldCallBlockSource(
            prefs,
            System.currentTimeMillis(),
            meeting = null,
            afterEmergencyCall = CallbackDetector.inEmergencyGrace(context, prefs),
        )
    }

    private companion object {
        const val STRANGER = "+12125550142"
        const val LISTED = "+13125550143"
        const val OWN_BLOCK = "+14155550144"
        const val OWN_RULE = "+16465550145"
        val FAILED = CallerIdentity(verificationStatus = Connection.VERIFICATION_STATUS_FAILED)
    }
}
