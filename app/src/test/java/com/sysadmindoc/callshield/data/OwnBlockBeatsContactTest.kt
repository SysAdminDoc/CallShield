package com.sysadmindoc.callshield.data

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.ContactsContract
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.checker.CheckerDependencies
import com.sysadmindoc.callshield.data.model.SpamNumber
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A number the user blocked themselves beats the device-contacts allow, for
 * calls, texts and the lookup that explains a verdict (#59). Every number is
 * a saved contact here: the fake Contacts provider finds one for any lookup.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class OwnBlockBeatsContactTest {
    private lateinit var fixture: IsolatedRepositoryFixture
    private val number = "+12125550194"

    @Before
    fun setUp() {
        Robolectric.setupContentProvider(EveryoneIsAContact::class.java, ContactsContract.AUTHORITY)
        // Its own contact cache, so no earlier test's answer stands in.
        fixture =
            IsolatedRepositoryFixture(
                ApplicationProvider.getApplicationContext(),
                checkerDependencies = CheckerDependencies(spamHeuristics = SpamHeuristics(), spamMLScorer = SpamMLScorer(), campaignDetector = CampaignDetector()),
            )
        runBlocking {
            fixture.repository.setContactWhitelist(true)
            fixture.repository.setHeuristics(false)
            fixture.repository.setMlScorer(false)
        }
    }

    @After
    fun tearDown() = fixture.close()

    @Test
    fun `a saved contact the user didn't block is let through as a contact`() =
        runBlocking {
            val result = fixture.repository.isSpam(number, realtimeCall = false)

            assertFalse(result.isSpam)
            assertEquals("contact_whitelist", result.matchSource)
        }

    @Test
    fun `looking up a saved contact the user blocked explains it as their block`() =
        runBlocking {
            fixture.repository.blockNumber("212-555-0194")

            val result = fixture.repository.isSpam(number, realtimeCall = false)

            assertTrue(result.isSpam)
            assertEquals("user_blocklist", result.matchSource)
        }

    @Test
    fun `a text from a saved contact the user blocked is caught as their block`() =
        runBlocking {
            fixture.repository.blockNumber(number)

            val result = fixture.repository.isSpamSms(number, "Are we still on for lunch tomorrow?")

            assertTrue(result.isSpam)
            assertEquals("user_blocklist", result.matchSource)
        }

    @Test
    fun `a block made after the contact was screened counts on the next call`() =
        runBlocking {
            assertFalse(fixture.repository.isSpam(number).isSpam)

            fixture.repository.blockNumber(number)

            assertEquals("user_blocklist", fixture.repository.isSpam(number).matchSource)
        }

    @Test
    fun `a downloaded row or a block that ran out doesn't hold a contact back`() =
        runBlocking {
            fixture.dao.insertNumber(SpamNumber(number = number, type = "robocall", source = "github"))
            fixture.dao.insertNumber(
                SpamNumber(
                    number = "+12125550195",
                    type = "unknown",
                    source = "user",
                    isUserBlocked = true,
                    expiresAt = System.currentTimeMillis() - 60_000L,
                ),
            )

            assertEquals("contact_whitelist", fixture.repository.isSpam(number).matchSource)
            assertEquals("contact_whitelist", fixture.repository.isSpam("+12125550195").matchSource)
        }

    /** A Contacts provider that finds a saved contact for every phone lookup. */
    class EveryoneIsAContact : ContentProvider() {
        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor =
            MatrixCursor(arrayOf(ContactsContract.PhoneLookup._ID)).apply {
                if (uri.pathSegments.firstOrNull() == "phone_lookup") addRow(arrayOf<Any>(1L))
            }

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0
    }
}
