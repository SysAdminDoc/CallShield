package com.sysadmindoc.callshield.service

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.checker.CheckerPriority
import com.sysadmindoc.callshield.data.model.ExternalBlocklistSubscription
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A blocked call's alert offered "Block forever" for a number that was already
 * blocked, and nothing to let a real caller through.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BlockedAlertActionsTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    @Before
    fun setUp() {
        shadowOf(context.applicationContext as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        NotificationHelper.createChannels(context)
        NotificationHelper.clearBlockedSummaryCount()
        NotificationHelper.resetRateLimitForTest()
        notificationManager.cancelAll()
    }

    @After
    fun tearDown() {
        NotificationHelper.clearBlockedSummaryCount()
        notificationManager.cancelAll()
    }

    private fun postedAlert(): Notification = shadowOf(notificationManager).allNotifications.single { it.flags and Notification.FLAG_GROUP_SUMMARY == 0 }

    @Test
    fun `a blocked call's alert offers Not spam instead of Block forever`() {
        NotificationHelper.notifyBlocked(context, "+12125550111", "database", isCall = true)

        val alert = postedAlert()
        assertEquals(listOf("Not spam", "Report"), alert.actions.map { it.title.toString() })
        val notSpam = shadowOf(alert.actions[0].actionIntent).savedIntent
        assertEquals(NotificationHelper.ACTION_NOT_SPAM, notSpam.action)
        assertEquals("database", notSpam.getStringExtra(NotificationHelper.EXTRA_REASON_CODE))
    }

    @Test
    fun `a flagged text's alert still offers Block forever`() {
        NotificationHelper.notifyBlocked(context, "+12125550112", "sms_content", isCall = false, smsBody = "Claim your prize")

        val titles = postedAlert().actions.map { it.title.toString() }
        assertTrue(titles.toString(), "Block forever" in titles)
        assertFalse(titles.toString(), "Not spam" in titles)
    }

    /** The digits in the name are somebody else's number, which Block forever used to block and Report to report. */
    @Test
    fun `a flagged text from a name that holds a number offers nothing to do to that number`() {
        NotificationHelper.notifyBlocked(context, "BANK2125550112", "sms_content", isCall = false, smsBody = "Claim your prize")

        assertEquals(null, postedAlert().actions)
    }

    @Test
    fun `Not spam reaches the community database only for a shared-data block`() {
        assertTrue(NotificationHelper.notSpamReachesCommunity(BlockReasonCode.DATABASE, "github"))
        assertTrue(NotificationHelper.notSpamReachesCommunity(BlockReasonCode.DATABASE, "hot_list"))
        assertTrue(NotificationHelper.notSpamReachesCommunity(BlockReasonCode.HOT_LIST, null))
        assertTrue(NotificationHelper.notSpamReachesCommunity(BlockReasonCode.DB_PREFIX_EXPANSION, "github"))
        // A list the user subscribed to matches as database, but the shared data never held it.
        assertFalse(NotificationHelper.notSpamReachesCommunity(BlockReasonCode.DATABASE, ExternalBlocklistSubscription.sourceFor("list")))
        assertFalse(NotificationHelper.notSpamReachesCommunity(BlockReasonCode.DATABASE, "user"))
        assertFalse(NotificationHelper.notSpamReachesCommunity(BlockReasonCode.DATABASE, null))
        // A prefix match counts the same way: only a sibling from the shared data makes it the community's call.
        assertFalse(NotificationHelper.notSpamReachesCommunity(BlockReasonCode.DB_PREFIX_EXPANSION, ExternalBlocklistSubscription.sourceFor("list")))
        assertFalse(NotificationHelper.notSpamReachesCommunity(BlockReasonCode.DB_PREFIX_EXPANSION, null))
        assertFalse(NotificationHelper.notSpamReachesCommunity(BlockReasonCode.HEURISTIC, null))
        assertFalse(NotificationHelper.notSpamReachesCommunity(BlockReasonCode.USER_BLOCKLIST, null))
        assertFalse(NotificationHelper.notSpamReachesCommunity(BlockReasonCode.ML_SCORER, null))
    }

    @Test
    fun `a database block's alert carries whose row matched, under a category policy too`() {
        val subscribed = "+12125550116"
        val shared = "+12125550117"
        IsolatedRepositoryFixture(context).use { fixture ->
            runBlocking {
                fixture.dao.insertNumbers(
                    listOf(
                        SpamNumber(number = subscribed, type = "robocall", source = ExternalBlocklistSubscription.sourceFor("list")),
                        SpamNumber(number = shared, type = "scam", source = "github"),
                    ),
                )
                fixture.repository.logBlockedCall(subscribed, matchReason = "database")
                NotificationHelper.resetRateLimitForTest()
                fixture.repository.logBlockedCall(shared, matchReason = "category_policy:scam:block:database")
            }
        }

        val fromSubscription = notSpamIntent(subscribed)
        assertEquals("database", fromSubscription.getStringExtra(NotificationHelper.EXTRA_REASON_CODE))
        assertEquals(ExternalBlocklistSubscription.sourceFor("list"), fromSubscription.getStringExtra(NotificationHelper.EXTRA_ROW_SOURCE))
        assertFalse("the user's own list sends no community correction", reachesCommunity(fromSubscription))

        val fromSharedData = notSpamIntent(shared)
        assertEquals("database", fromSharedData.getStringExtra(NotificationHelper.EXTRA_REASON_CODE))
        assertEquals("github", fromSharedData.getStringExtra(NotificationHelper.EXTRA_ROW_SOURCE))
        assertTrue("the shared data was wrong, whatever policy handled the call", reachesCommunity(fromSharedData))
    }

    @Test
    fun `a prefix-expansion block reaches the community only when shared rows made the match`() {
        val subscribedOnly = "+13035550129"
        val sharedOnly = "+14155550129"
        val both = "+16175550139"
        IsolatedRepositoryFixture(context).use { fixture ->
            runBlocking {
                fixture.dao.insertNumbers(
                    listOf(
                        SpamNumber(number = "+13035550120", type = "robocall", source = ExternalBlocklistSubscription.sourceFor("list")),
                        SpamNumber(number = "+14155550120", type = "scam", source = "github"),
                        SpamNumber(number = "+16175550130", type = "robocall", source = ExternalBlocklistSubscription.sourceFor("list")),
                        SpamNumber(number = "+16175550131", type = "scam", source = "github"),
                    ),
                )
                for (number in listOf(subscribedOnly, sharedOnly, both)) {
                    NotificationHelper.resetRateLimitForTest()
                    fixture.repository.logBlockedCall(number, matchReason = "db_prefix_expansion")
                }
            }
        }

        val fromSubscription = notSpamIntent(subscribedOnly)
        assertEquals("db_prefix_expansion", fromSubscription.getStringExtra(NotificationHelper.EXTRA_REASON_CODE))
        assertFalse("siblings from the user's own list send no community correction", reachesCommunity(fromSubscription))
        assertTrue(reachesCommunity(notSpamIntent(sharedOnly)))
        assertEquals("github", notSpamIntent(both).getStringExtra(NotificationHelper.EXTRA_ROW_SOURCE))
        assertTrue("a shared sibling made the match too", reachesCommunity(notSpamIntent(both)))
    }

    @Test
    fun `a category policy over an on-device signal still sends nothing`() {
        NotificationHelper.notifyBlocked(context, "+12125550118", "category_policy:scam:block:heuristic", isCall = true)

        val notSpam = notSpamIntent("+12125550118")
        assertEquals("heuristic", notSpam.getStringExtra(NotificationHelper.EXTRA_REASON_CODE))
        assertFalse(reachesCommunity(notSpam))
    }

    /** The receiver's own reading of a Not spam intent. */
    private fun reachesCommunity(notSpam: Intent): Boolean =
        NotificationHelper.notSpamReachesCommunity(
            BlockReasonCode.fromStored(notSpam.getStringExtra(NotificationHelper.EXTRA_REASON_CODE)),
            notSpam.getStringExtra(NotificationHelper.EXTRA_ROW_SOURCE),
        )

    private fun notSpamIntent(number: String): Intent =
        shadowOf(notificationManager)
            .allNotifications
            .flatMap { it.actions?.toList().orEmpty() }
            .map { shadowOf(it.actionIntent).savedIntent }
            .single { it.action == NotificationHelper.ACTION_NOT_SPAM && it.getStringExtra(NotificationHelper.EXTRA_NUMBER) == number }

    @Test
    fun `Not spam is offered only when a day's allow can make the call ring`() {
        // The allow runs below these checks, so it could never override them.
        listOf(
            CheckerPriority.CONTACTS_ONLY,
            CheckerPriority.STIR_SHAKEN,
            CheckerPriority.USER_BLOCKLIST,
            CheckerPriority.SYSTEM_BLOCK_LIST,
            CheckerPriority.WILDCARD_RULE,
            CheckerPriority.HASH_WILDCARD_RULE,
        ).forEach { assertTrue(it > CheckerPriority.TEMPORARY_ALLOW) }
        listOf(
            BlockReasonCode.CONTACTS_ONLY,
            BlockReasonCode.STIR_SHAKEN_FAILED,
            BlockReasonCode.USER_BLOCKLIST,
            BlockReasonCode.SYSTEM_BLOCK_LIST,
            BlockReasonCode.WILDCARD,
            BlockReasonCode.HASH_WILDCARD,
            // Screening checks the mark before any allow.
            BlockReasonCode.INBOUND_ONLY,
        ).forEach { assertFalse(it.name, NotificationHelper.notSpamCanAllow("+12125550113", it)) }
        listOf(
            BlockReasonCode.DATABASE,
            BlockReasonCode.PREFIX,
            BlockReasonCode.HOT_LIST,
            BlockReasonCode.HEURISTIC,
            BlockReasonCode.TEMPORARY_BLOCK,
            BlockReasonCode.TIME_BLOCK,
        ).forEach { assertTrue(it.name, NotificationHelper.notSpamCanAllow("+12125550113", it)) }
        // A hidden caller has no number to allow.
        assertFalse(NotificationHelper.notSpamCanAllow("", BlockReasonCode.DATABASE))
    }

    @Test
    fun `a call blocked by the user's own wildcard gets Report only`() {
        NotificationHelper.notifyBlocked(context, "+12125550114", "wildcard", isCall = true)

        assertEquals(listOf("Report"), postedAlert().actions.map { it.title.toString() })
    }

    /**
     * More digits than E.164 holds normalize to nothing, so the allow is
     * refused and the receiver used to blame a block the user never made.
     */
    @Test
    fun `a caller whose number can't be normalized gets Report only`() {
        val tooLong = "+1212555011912345"
        assertFalse(NotificationHelper.notSpamCanAllow(tooLong, BlockReasonCode.DATABASE))

        NotificationHelper.notifyBlocked(context, tooLong, "database", isCall = true)

        assertEquals(listOf("Report"), postedAlert().actions.map { it.title.toString() })
    }

    @Test
    fun `a Not spam refusal leaves a newer alert for the same caller in place`() {
        val number = "+12125550115"
        NotificationHelper.notifyBlocked(context, number, "database", isCall = true)

        NotificationHelper.notifyNotSpamRefused(context, number)

        val children = shadowOf(notificationManager).allNotifications.filter { it.flags and Notification.FLAG_GROUP_SUMMARY == 0 }
        assertEquals(2, children.size)
        assertTrue(children.any { alert -> alert.actions?.any { it.title.toString() == "Not spam" } == true })
        assertTrue(shadowOf(notificationManager).getNotification(NotificationHelper.notSpamRefusedNotificationId(number)) != null)
    }
}
