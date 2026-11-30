package com.sysadmindoc.callshield.data.repository

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.CallerLabelListParser
import com.sysadmindoc.callshield.data.ExternalBlocklistParser
import com.sysadmindoc.callshield.data.ExternalBlocklistRefreshPolicy
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.YacbArchives
import com.sysadmindoc.callshield.data.model.CallerLabelCategory
import com.sysadmindoc.callshield.data.model.CallerLabelMatch
import com.sysadmindoc.callshield.data.model.ExternalBlocklistSubscription
import com.sysadmindoc.callshield.data.remote.ExternalBlocklistDataSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A caller label list names numbers. Every number in it gets its label on the
 * overlay and its page; only the ones it marks as spam, a scam, a
 * telemarketer or a debt collector are blocked as well.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CallerLabelListsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val feed = CountingFeed()
    private val fixture = IsolatedRepositoryFixture(context, externalBlocklistDataSource = feed)
    private val repository = fixture.repository

    @After
    fun tearDown() = fixture.close()

    @Test
    fun `a label list labels every number and blocks only the spam-type ones`() {
        val list = subscribe(LIST_URL, "Neighborhood", MIXED)

        assertEquals(ExternalBlocklistSubscription.KIND_LABELS, list.kind)
        assertEquals("csv", list.format)
        assertEquals(4, list.lastLabelCount)
        assertEquals(2, list.lastNumberCount)
        assertEquals(setOf(SCAM, COLLECTOR), blockingRows(list).keys)
        assertEquals("scam", blockingRows(list)[SCAM])
        assertEquals("debt_collector", blockingRows(list)[COLLECTOR])
        assertEquals(
            CallerLabelMatch("Acme Pharmacy", CallerLabelCategory.BUSINESS, "Neighborhood"),
            labelFor(PHARMACY),
        )
        assertEquals(CallerLabelMatch("Dr. Lee's office", CallerLabelCategory.NEUTRAL, "Neighborhood"), labelFor(DOCTOR))
        assertNull(labelFor("+12125550199"))
    }

    @Test
    fun `a preview counts the labels and changes nothing`() {
        feed.body = MIXED
        val preview = runBlocking { repository.previewExternalBlocklistSubscription(LIST_URL, "Neighborhood", ExternalBlocklistSubscription.KIND_LABELS) }

        assertTrue(preview.message, preview.success)
        val counts = requireNotNull(preview.preview)
        assertEquals(4, counts.labelCount)
        assertEquals(2, counts.numberCount)
        assertEquals(4, counts.added)
        assertTrue(subscriptions().isEmpty())
        assertNull(labelFor(PHARMACY))
    }

    @Test
    fun `a refresh replaces the labels and blocking rows with the list's new ones`() {
        val list = subscribe(LIST_URL, "Neighborhood", MIXED)
        feed.body = "number,label,category\n$PHARMACY,Acme Pharmacy and Clinic,business\n$SCAM,Card services,scam\n$DOCTOR,Dr. Lee,\n"

        val outcomes = runBlocking { repository.refreshDueExternalBlocklists(list.lastSyncedAt + ExternalBlocklistRefreshPolicy.MAX_INTERVAL_MILLIS) }

        assertEquals(1, outcomes.size)
        assertEquals("Acme Pharmacy and Clinic", labelFor(PHARMACY)?.label)
        assertNull("a collector the list dropped", labelFor(COLLECTOR))
        assertEquals(setOf(SCAM), blockingRows(list).keys)
        assertEquals(3, subscriptions().single().lastLabelCount)
    }

    @Test
    fun `switching a label list off takes its labels and its blocking rows away`() {
        val list = subscribe(LIST_URL, "Neighborhood", MIXED)

        val off = runBlocking { repository.setExternalBlocklistSubscriptionEnabled(list.id, false) }

        assertTrue(off.message, off.success)
        assertNull(labelFor(PHARMACY))
        assertTrue(blockingRows(list).isEmpty())
        assertEquals(0, subscriptions().single().lastLabelCount)
    }

    @Test
    fun `undo after removing a label list puts its labels back without downloading it`() {
        val list = subscribe(LIST_URL, "Neighborhood", MIXED)
        val fetches = feed.fetches

        assertTrue(runBlocking { repository.removeExternalBlocklistSubscription(list.id) }.success)
        assertNull(labelFor(PHARMACY))
        assertTrue(blockingRows(list).isEmpty())

        val undone = runBlocking { repository.undoRemoveExternalBlocklistSubscription(list.id) }

        assertTrue(undone.message, undone.success)
        assertEquals("Acme Pharmacy", labelFor(PHARMACY)?.label)
        assertEquals(setOf(SCAM, COLLECTOR), blockingRows(list).keys)
        assertEquals("no download", fetches, feed.fetches)
    }

    @Test
    fun `a picked file adds a list, and the same file name again replaces it`() {
        val first = runBlocking { repository.importCallerLabelFile("Clinic numbers.csv", MIXED.toByteArray()) }

        assertTrue(first.message, first.success)
        val list = subscriptions().single()
        assertEquals("Clinic numbers", list.label)
        assertTrue(list.isFromFile)
        assertTrue(list.isLabelList)
        assertFalse("a file list is never due", ExternalBlocklistRefreshPolicy.isDue(list, Long.MAX_VALUE / 2))
        assertEquals("Clinic numbers", labelFor(PHARMACY)?.listName)

        val again = runBlocking { repository.importCallerLabelFile("Clinic numbers.csv", "$DOCTOR,Dr. Lee\n".toByteArray()) }

        assertTrue(again.message, again.success)
        assertEquals(list.id, subscriptions().single().id)
        assertEquals("Dr. Lee", labelFor(DOCTOR)?.label)
        assertNull(labelFor(PHARMACY))
        assertTrue(blockingRows(list).isEmpty())
        assertEquals(0, feed.fetches)
    }

    @Test
    fun `a file list can't be switched back on, since only the file has its labels`() {
        runBlocking { repository.importCallerLabelFile("Clinic numbers.csv", MIXED.toByteArray()) }
        val list = subscriptions().single()
        runBlocking { repository.setExternalBlocklistSubscriptionEnabled(list.id, false) }

        val on = runBlocking { repository.setExternalBlocklistSubscriptionEnabled(list.id, true) }

        assertFalse(on.success)
        assertTrue(on.message, on.message.contains("Clinic numbers"))
        assertEquals(0, feed.fetches)
    }

    @Test
    fun `a file that isn't a label list is refused by name and adds nothing`() {
        val refused = runBlocking { repository.importCallerLabelFile("notes.txt", "call the plumber back\n".toByteArray()) }

        assertFalse(refused.success)
        assertTrue(refused.message, refused.message.contains("notes.txt"))
        assertTrue(subscriptions().isEmpty())
    }

    @Test
    fun `a number two lists label takes the label from the first list in the settings order`() {
        subscribe(LIST_URL, "Neighborhood", MIXED)
        subscribe(OTHER_URL, "Area businesses", "$PHARMACY,Acme Drugstore,business\n")

        assertEquals(CallerLabelMatch("Acme Drugstore", CallerLabelCategory.BUSINESS, "Area businesses"), labelFor(PHARMACY))
        assertEquals("Neighborhood", labelFor(DOCTOR)?.listName)
    }

    @Test
    fun `a blocklist added by its link still blocks every number in it`() {
        feed.body = MIXED
        val applied = runBlocking { repository.applyExternalBlocklistSubscription(OTHER_URL, "Plain") }

        assertTrue(applied.message, applied.success)
        val list = subscriptions().single()
        assertEquals(ExternalBlocklistSubscription.KIND_BLOCKLIST, list.kind)
        assertEquals(setOf(PHARMACY, SCAM, COLLECTOR, DOCTOR), blockingRows(list).keys)
        assertNull(labelFor(PHARMACY))
    }

    @Test
    fun `a YACB database file adds a label list where voted-down numbers block and featured names label`() {
        val archive =
            YacbArchives.zip(
                "data_slice_0.dat" to
                    YacbArchives.community(
                        YacbArchives.Item(12125550102, 0, 9, 0, 0, 10),
                        YacbArchives.Item(12125550105, 8, 0, 0, 0, 100),
                    ),
                "featured_slice_0.dat" to YacbArchives.featured(12125550101 to "Acme Pharmacy"),
            )

        val imported = runBlocking { repository.importCallerLabelFile("sia.zip", archive) }

        assertTrue(imported.message, imported.success)
        val list = subscriptions().single()
        assertEquals("sia", list.label)
        assertEquals(ExternalBlocklistSubscription.FORMAT_YACB, list.format)
        assertEquals(mapOf(SCAM to "scam"), blockingRows(list))
        assertEquals(CallerLabelMatch("Acme Pharmacy", CallerLabelCategory.BUSINESS, "sia"), labelFor(PHARMACY))
        assertEquals(CallerLabelCategory.SAFE, labelFor("+12125550105")?.category)
        assertEquals(0, feed.fetches)
    }

    @Test
    fun `a YACB database from a link the user typed reads the same way, under the archive size cap`() {
        feed.bytes = YacbArchives.zip("data_slice_0.dat" to YacbArchives.community(YacbArchives.Item(12125550103, 0, 6, 0, 0, 2)))

        val applied = runBlocking { repository.applyExternalBlocklistSubscription(YACB_URL, "YACB", ExternalBlocklistSubscription.KIND_LABELS) }

        assertTrue(applied.message, applied.success)
        assertEquals(CallerLabelListParser.MAX_ARCHIVE_BYTES, feed.maxBytes)
        val list = subscriptions().single()
        assertEquals(ExternalBlocklistSubscription.FORMAT_YACB, list.format)
        assertEquals(mapOf(COLLECTOR to "debt_collector"), blockingRows(list))
    }

    private fun subscribe(
        url: String,
        label: String,
        body: String,
    ): ExternalBlocklistSubscription {
        feed.body = body
        val applied = runBlocking { repository.applyExternalBlocklistSubscription(url, label, ExternalBlocklistSubscription.KIND_LABELS) }
        assertTrue(applied.message, applied.success)
        return subscriptions().single { it.id == ExternalBlocklistParser.idForUrl(url) }
    }

    private fun subscriptions() = runBlocking { repository.externalBlocklistSubscriptions.first() }

    private fun labelFor(number: String) = runBlocking { repository.callerLabelFor(number) }

    private fun blockingRows(list: ExternalBlocklistSubscription): Map<String, String> =
        runBlocking {
            fixture.dao
                .getNumbersBySource(list.source)
                .associate { it.number to it.type }
        }

    private class CountingFeed : ExternalBlocklistDataSource {
        var body = ""
        var bytes: ByteArray? = null
        var fetches = 0
        var maxBytes = 0L

        override suspend fun fetchText(url: String): Result<String> {
            fetches++
            return Result.success(body)
        }

        override suspend fun fetchBytes(
            url: String,
            maxBytes: Long,
        ): Result<ByteArray> {
            fetches++
            this.maxBytes = maxBytes
            return Result.success(bytes ?: body.toByteArray())
        }
    }

    private companion object {
        const val LIST_URL = "https://lists.example.test/labels.csv"
        const val OTHER_URL = "https://lists.example.test/other.csv"
        const val YACB_URL = "https://lists.example.test/sia.zip"
        const val PHARMACY = "+12125550101"
        const val SCAM = "+12125550102"
        const val COLLECTOR = "+12125550103"
        const val DOCTOR = "+12125550104"
        const val MIXED =
            "number,label,category\n" +
                "$PHARMACY,Acme Pharmacy,business\n" +
                "$SCAM,Card services,scam\n" +
                "$COLLECTOR,Debt Partners,debt collector\n" +
                "$DOCTOR,Dr. Lee's office,\n"
    }
}
