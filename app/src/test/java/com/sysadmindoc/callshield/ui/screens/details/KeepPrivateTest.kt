package com.sysadmindoc.callshield.ui.screens.details

import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Looper
import android.provider.ContactsContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.KeepPrivate
import com.sysadmindoc.callshield.data.SavedContact
import com.sysadmindoc.callshield.ui.theme.CallShieldTheme
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** "Keep private" copies a contact to the trusted list before the contact opens, and overwrites nothing (#60). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34], qualifiers = "en-rUS")
class KeepPrivateTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val mobile = "+12125550141"
    private val work = "+12125550142"
    private lateinit var fixture: IsolatedRepositoryFixture

    @Before
    fun setUp() {
        Robolectric.setupContentProvider(OneContact::class.java, ContactsContract.AUTHORITY)
        fixture = IsolatedRepositoryFixture(context)
    }

    @After
    fun tearDown() = fixture.close()

    private fun contact(): SavedContact = checkNotNull(KeepPrivate.contactFor(context, mobile))

    private suspend fun nameOf(number: String) = fixture.repository.privateNameFor(number)

    @Test
    fun `every number of the contact is saved under its name before the contact opens`() {
        val opened = mutableListOf<Intent>()
        val namesWhenOpened = mutableListOf<String?>()
        var kept = 0
        val recording =
            object : ContextWrapper(context) {
                override fun startActivity(intent: Intent) {
                    opened += intent
                    namesWhenOpened += runBlocking { listOf(nameOf(mobile), nameOf(work)) }
                }
            }
        composeRule.setContent {
            CompositionLocalProvider(LocalContext provides recording) {
                CallShieldTheme { KeepPrivateRow(mobile, keep = { KeepPrivate.copy(fixture.repository, it) }, onKept = { kept++ }) }
            }
        }
        waitUntil { composeRule.onAllNodes(hasText("Keep private")).fetchSemanticsNodes().isNotEmpty() }

        composeRule.onNode(hasText("Keep private") and hasClickAction()).performClick()
        waitUntil { opened.isNotEmpty() }

        assertEquals(listOf<String?>("Ana Diaz", "Ana Diaz"), namesWhenOpened)
        assertEquals(1, kept)
        assertEquals(Intent.ACTION_VIEW, opened.single().action)
        assertEquals(ContactsContract.Contacts.getLookupUri(7L, "ana-key"), opened.single().data)
        assertEquals(emptyList<String>(), OneContact.writes)
    }

    /** The contact opens so it can be deleted, which would take the name off the number that wasn't saved. */
    @Test
    fun `a contact with a number left out isn't opened, and the row says to keep it`() {
        runBlocking { fixture.repository.blockNumber("212-555-0142") }
        val opened = mutableListOf<Intent>()
        val recording =
            object : ContextWrapper(context) {
                override fun startActivity(intent: Intent) {
                    opened += intent
                }
            }
        composeRule.setContent {
            CompositionLocalProvider(LocalContext provides recording) {
                CallShieldTheme { KeepPrivateRow(mobile, keep = { KeepPrivate.copy(fixture.repository, it) }, onKept = {}) }
            }
        }
        waitUntil { composeRule.onAllNodes(hasText("Keep private")).fetchSemanticsNodes().isNotEmpty() }

        composeRule.onNode(hasText("Keep private") and hasClickAction()).performClick()
        waitUntil { composeRule.onAllNodes(hasText("Only 1 of 2 numbers", substring = true)).fetchSemanticsNodes().isNotEmpty() || opened.isNotEmpty() }

        assertEquals(emptyList<Intent>(), opened)
        assertEquals("Ana Diaz", runBlocking { nameOf(mobile) })
    }

    @Test
    fun `a number that isn't a contact doesn't offer it`() {
        composeRule.setContent { CallShieldTheme { KeepPrivateRow("+12125550199", keep = { KeepPrivate.Copied(1, 1) }, onKept = {}) } }
        shadowOf(Looper.getMainLooper()).idle()
        Thread.sleep(300)
        composeRule.waitForIdle()

        assertNull(KeepPrivate.contactFor(context, "+12125550199"))
        composeRule.onNodeWithText("Keep private").assertDoesNotExist()
    }

    @Test
    fun `an entry already on the trusted list keeps its own name, note and emergency mark`() =
        runBlocking {
            fixture.repository.addToWhitelist("212-555-0141", "Night nurse", isEmergency = true, name = "Aunt")
            fixture.repository.addToWhitelist(work, "Front desk")

            assertEquals(KeepPrivate.Copied(saved = 2, total = 2), KeepPrivate.copy(fixture.repository, contact()))

            val aunt = checkNotNull(fixture.repository.trustedEntryFor(mobile))
            assertEquals(listOf("Aunt", "Night nurse", true), listOf(aunt.name, aunt.description, aunt.isEmergency))
            val desk = checkNotNull(fixture.repository.trustedEntryFor(work))
            assertEquals(listOf("Ana Diaz", "Front desk"), listOf(desk.name, desk.description))
        }

    @Test
    fun `a temporary allow becomes permanent and keeps its note`() =
        runBlocking {
            fixture.repository.addToWhitelist(mobile, "Until Friday", expiresAt = System.currentTimeMillis() + 60_000L, name = "Aunt")

            KeepPrivate.copy(fixture.repository, contact())

            val entry = checkNotNull(fixture.repository.trustedEntryFor(mobile))
            assertNull(entry.expiresAt)
            assertEquals(listOf("Aunt", "Until Friday"), listOf(entry.name, entry.description))
        }

    @Test
    fun `a number of the contact's the user blocked stays blocked`() =
        runBlocking {
            fixture.repository.blockNumber("212-555-0142")

            assertEquals(KeepPrivate.Copied(saved = 1, total = 2), KeepPrivate.copy(fixture.repository, contact()))

            assertNotNull(fixture.repository.trustedEntryFor(mobile))
            assertNull(fixture.repository.trustedEntryFor(work))
            assertEquals(
                1,
                fixture.repository
                    .getUserBlockedNumbers()
                    .first()
                    .size,
            )
        }

    private fun waitUntil(condition: () -> Boolean) =
        composeRule.waitUntil(10_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            condition()
        }

    /** Contacts with one person in it, "Ana Diaz", who has two numbers; the second has no E.164 form saved. */
    class OneContact : ContentProvider() {
        override fun onCreate(): Boolean {
            writes.clear()
            return true
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val columns = projection.orEmpty()
            val rows =
                when {
                    uri.pathSegments.firstOrNull() == "phone_lookup" && uri.lastPathSegment == "+12125550141" -> {
                        listOf(mapOf("contact_id" to 7L, "lookup" to "ana-key", "display_name" to "Ana Diaz"))
                    }

                    uri.path == "/data/phones" && selectionArgs?.singleOrNull() == "7" -> {
                        listOf(
                            mapOf("data4" to "+12125550141", "data1" to "(212) 555-0141"),
                            mapOf("data4" to null, "data1" to "(212) 555-0142"),
                        )
                    }

                    else -> {
                        emptyList()
                    }
                }
            return MatrixCursor(columns).apply { rows.forEach { row -> addRow(columns.map { row[it] }) } }
        }

        override fun getType(uri: Uri): String? = null

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null.also { writes += "insert" }

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0.also { writes += "delete" }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0.also { writes += "update" }

        companion object {
            val writes = mutableListOf<String>()
        }
    }
}
