package com.sysadmindoc.callshield.service

import android.Manifest
import android.app.Application
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.domain.model.SpamCheckResult
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A rescan reads each text the way it was read when it arrived, SIM included. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SmsInboxScannerTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `each text is checked with the SIM it arrived on`() {
        shadowOf(context.applicationContext as Application).grantPermissions(Manifest.permission.READ_SMS)
        val inbox = Robolectric.setupContentProvider(FakeSmsInbox::class.java, "sms")
        inbox.rows =
            listOf(
                InboxRow("Unverified", "Your appointment is on Tuesday", date = 3L, subscriptionId = 2),
                InboxRow("+15550100001", "See you at 6", date = 2L, subscriptionId = 1),
                InboxRow("+15550100002", "Running late", date = 1L, subscriptionId = -1),
                InboxRow("+15550100003", "Lunch?", date = 0L, subscriptionId = null),
            )
        val asked = mutableListOf<Pair<String, Int?>>()

        val result =
            runBlocking {
                SmsInboxScanner.scan(context, limit = 10) { address, _, subscriptionId ->
                    asked += address to subscriptionId
                    SpamCheckResult(isSpam = address == "Unverified", matchSource = "carrier_label")
                }
            }

        assertEquals(
            listOf("Unverified" to 2, "+15550100001" to 1, "+15550100002" to null, "+15550100003" to null),
            asked,
        )
        assertEquals(listOf("Unverified"), result.spamMessages.map { it.number })
    }

    /** Home lists the flagged texts, and a caller watching a shared screen could read a code there (#75). */
    @Test
    fun `a flagged text reaches the screen with its code hidden`() {
        shadowOf(context.applicationContext as Application).grantPermissions(Manifest.permission.READ_SMS)
        val inbox = Robolectric.setupContentProvider(FakeSmsInbox::class.java, "sms")
        val padding = "x".repeat(95)
        inbox.rows =
            listOf(
                InboxRow("Unverified", "Your bank code is 482913. Never share it. https://bank.example", date = 2L, subscriptionId = 1),
                // The list shows the first 100 characters, and the cut falls inside this code.
                InboxRow("Unverified2", "$padding 7731 05", date = 1L, subscriptionId = 1),
            )

        val result =
            runBlocking {
                SmsInboxScanner.scan(context, limit = 10) { _, _, _ -> SpamCheckResult(isSpam = true, matchSource = "keyword") }
            }

        val shown = result.spamMessages.map { it.body }
        assertEquals("Your bank code is ••••••. Never share it. https://bank.example", shown[0])
        assertEquals(100, shown[1].length)
        assertFalse(shown[1], shown[1].any { it.isDigit() })
    }

    /** The per-message catch skipped the cancel too, so a scan whose screen had gone kept checking every text. */
    @Test
    fun `a scan whose screen goes away stops instead of checking the rest`() {
        shadowOf(context.applicationContext as Application).grantPermissions(Manifest.permission.READ_SMS)
        val inbox = Robolectric.setupContentProvider(FakeSmsInbox::class.java, "sms")
        inbox.rows =
            listOf(
                InboxRow("+15550100001", "See you at 6", date = 3L, subscriptionId = 1),
                InboxRow("+15550100002", "Running late", date = 2L, subscriptionId = 1),
                InboxRow("+15550100003", "Lunch?", date = 1L, subscriptionId = 1),
                InboxRow("+15550100004", "On my way", date = 0L, subscriptionId = 1),
            )
        val screen = Job()
        val asked = mutableListOf<String>()
        var result: SmsInboxScanner.ScanResult? = null

        runBlocking {
            launch(screen) {
                result =
                    SmsInboxScanner.scan(context, limit = 10) { address, _, _ ->
                        asked += address
                        screen.cancel()
                        // A real check suspends on the database here.
                        yield()
                        SpamCheckResult(isSpam = false)
                    }
            }.join()
        }

        assertEquals(listOf("+15550100001"), asked)
        assertNull(result)
    }

    data class InboxRow(
        val address: String,
        val body: String,
        val date: Long,
        val subscriptionId: Int?,
    )

    class FakeSmsInbox : ContentProvider() {
        var rows: List<InboxRow> = emptyList()

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor {
            val columns = projection ?: emptyArray()
            val result = MatrixCursor(columns)
            for (row in rows.sortedByDescending { it.date }) {
                result.addRow(
                    Array<Any?>(columns.size) { index ->
                        when (columns[index]) {
                            "address" -> row.address
                            "body" -> row.body
                            "date" -> row.date
                            Telephony.Sms.SUBSCRIPTION_ID -> row.subscriptionId
                            else -> null
                        }
                    },
                )
            }
            return result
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
