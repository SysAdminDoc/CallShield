package com.sysadmindoc.callshield.ui.screens.lookup

import android.Manifest
import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.domain.model.SpamCheckResult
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LookupBlockNoteTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var fixture: IsolatedRepositoryFixture
    private val number = "+12125550142"

    @Before
    fun setUp() {
        fixture = IsolatedRepositoryFixture(context)
    }

    @After
    fun tearDown() {
        fixture.close()
    }

    /** What Lookup's Block button does with a result. */
    private suspend fun blockFromLookup(result: SpamCheckResult) {
        fixture.repository.blockNumber(number, result.type.ifEmpty { "spam" }, lookupBlockNote(result))
    }

    @Test
    fun `making a temporary block permanent saves no stand-in note`() =
        runBlocking {
            fixture.repository.temporaryBlockNumber(number, System.currentTimeMillis() + 3_600_000L)
            val result = fixture.repository.isSpam(number)
            // Lookup shows the label in place of a note the block doesn't have.
            assertEquals("temporary_block", result.matchSource)
            assertEquals(context.getString(R.string.block_reason_temporary_block), result.description)

            blockFromLookup(result)

            val row = requireNotNull(fixture.dao.findByNumber(number))
            assertEquals("", row.description)
            assertNull(row.expiresAt)
        }

    @Test
    fun `a block's own note is kept`() =
        runBlocking {
            fixture.repository.blockNumber(number, "spam", "landlord's old line")

            blockFromLookup(fixture.repository.isSpam(number))

            assertEquals("landlord's old line", fixture.dao.findByNumber(number)?.description)
        }

    @Test
    fun `a label from a check above the user's own rule doesn't replace their note`() =
        runBlocking {
            // Contacts-only mode only has a say with the permission granted; without
            // it the mode stays out of the decision instead of blocking everyone.
            Shadows.shadowOf(context as Application).grantPermissions(Manifest.permission.READ_CONTACTS)
            fixture.repository.blockNumber(number, "spam", "landlord's old line")
            fixture.repository.setContactsOnly(true)
            val result = fixture.repository.isSpam(number)
            // Contacts-only mode answers before the user's block does.
            assertEquals("contacts_only", result.matchSource)

            blockFromLookup(result)

            assertEquals("landlord's old line", fixture.dao.findByNumber(number)?.description)
        }

    @Test
    fun `Contacts only is a note beside a lookup's verdict, never the verdict`() =
        runBlocking {
            Shadows.shadowOf(context as Application).grantPermissions(Manifest.permission.READ_CONTACTS)
            fixture.repository.setContactsOnly(true)

            // Recent and the call log scan read the same answer.
            val looked = fixture.repository.isSpam(number, realtimeCall = false)
            assertFalse(looked.isSpam)
            assertTrue(looked.stoppedByContactsOnly)
            assertEquals("contacts_only", fixture.repository.isSpam(number).matchSource)

            fixture.repository.addToWhitelist(number)
            assertFalse(fixture.repository.isSpam(number, realtimeCall = false).stoppedByContactsOnly)
        }

    @Test
    fun `app-written labels are never saved as a note`() {
        listOf("contacts_only", "region_block", "international", "heuristic", "ml_scorer", "campaign_burst", "frequency", "db_prefix_expansion").forEach { source ->
            assertEquals(source, "", lookupBlockNote(SpamCheckResult(isSpam = true, matchSource = source, description = "a label")))
        }
    }

    @Test
    fun `a match describes the number, an allowed result does not`() {
        assertEquals(
            "IRS impersonation",
            lookupBlockNote(SpamCheckResult(isSpam = true, matchSource = "database", type = "scam", description = "IRS impersonation")),
        )
        assertEquals("", lookupBlockNote(SpamCheckResult(isSpam = false, matchSource = "manual_whitelist", description = "pharmacy")))
        assertEquals("", lookupBlockNote(SpamCheckResult(isSpam = false, matchSource = "regulatory_allow", description = "India 1600 series")))
    }
}
