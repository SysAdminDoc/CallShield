package com.sysadmindoc.callshield.service

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.telephony.SubscriptionManager
import androidx.test.core.app.ApplicationProvider
import com.sysadmindoc.callshield.data.IsolatedRepositoryFixture
import com.sysadmindoc.callshield.data.SmsContentAnalyzer
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.UnknownCallWindow
import com.sysadmindoc.callshield.data.remote.UrlSafetyChecker
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import org.robolectric.util.ReflectionHelpers
import java.nio.charset.StandardCharsets
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SmsReceiverRobolectricTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val coroutineFailure = AtomicReference<Throwable?>()
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable -> coroutineFailure.set(throwable) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + exceptionHandler)
    private val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
    private lateinit var fixture: IsolatedRepositoryFixture
    private lateinit var repository: SpamRepository

    @Before
    fun setUp() {
        fixture = IsolatedRepositoryFixture(context)
        repository = fixture.repository
        shadowOf(context.applicationContext as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        NotificationHelper.createChannels(context)
        notificationManager.cancelAll()
        runBlocking { repository.setBlockSms(false) }
    }

    @After
    fun tearDown() {
        UnknownCallWindow.shared.clear()
        SmsContentAnalyzer.updateSpamDomains(emptySet())
        scope.cancel()
        notificationManager.cancelAll()
        fixture.close()
    }

    @Test
    fun `onReceive warns about phishing URLs even when SMS blocking is disabled`() {
        val receiver = receiver()
        val body = "Review your account at https://evil.test/login"
        SmsContentAnalyzer.updateSpamDomains(setOf("evil.test"))
        assertTrue(runBlocking { UrlSafetyChecker.checkSmsBody(body).isNotEmpty() })
        val intent =
            Intent(Telephony.Sms.Intents.SMS_RECEIVED_ACTION).apply {
                putExtra("format", "3gpp")
                putExtra("pdus", arrayOf(buildDeliverPdu("15551234567", body)))
            }

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        assertEquals(1, messages.size)
        assertEquals(body, messages.single().messageBody)

        receiver.onReceive(context, intent)

        val notification = awaitPhishingNotification()
        assertEquals(
            context.getString(com.sysadmindoc.callshield.R.string.notif_phishing_title),
            notification.extras.getString(Notification.EXTRA_TITLE),
        )
        // Named by kind in the app language, never by the feed's own code.
        val text = notification.extras.getString(Notification.EXTRA_TEXT).orEmpty()
        assertTrue(text, text.contains(context.getString(com.sysadmindoc.callshield.R.string.url_threat_spam)))
        assertFalse(text, text.contains("known_spam_domain"))
        // Expanded, it also says what to do if the link was already opened.
        val bigText =
            notification.extras
                .getCharSequence(Notification.EXTRA_BIG_TEXT)
                ?.toString()
                .orEmpty()
        assertTrue(bigText, bigText.contains(context.getString(com.sysadmindoc.callshield.R.string.link_opened_title)))
        assertTrue(bigText, bigText.contains(context.getString(com.sysadmindoc.callshield.R.string.link_opened_steps)))
    }

    @Test
    fun `a code texted during an unknown call warns even when SMS blocking is disabled`() {
        val receiver = receiver()
        UnknownCallWindow.shared.callStarted("+12025550143")
        val intent =
            Intent(Telephony.Sms.Intents.SMS_RECEIVED_ACTION).apply {
                putExtra("format", "3gpp")
                putExtra("pdus", arrayOf(buildDeliverPdu("15551234567", "Your Chase verification code is 482913")))
            }

        receiver.onReceive(context, intent)

        val warning = awaitNotification(context.getString(com.sysadmindoc.callshield.R.string.notif_code_during_call_title))
        assertEquals(NotificationHelper.CHANNEL_CODE_DURING_CALL, warning.channelId)
    }

    @Test
    fun `a code texted three hours before Android 17 hands it over doesn't warn`() {
        val receiver = receiver()
        UnknownCallWindow.shared.callStarted("+12025550143")
        // The forwarding code in the same text still warns, so its alert says the text was read.
        val intent =
            Intent(Telephony.Sms.Intents.SMS_RECEIVED_ACTION).apply {
                putExtra("format", "3gpp")
                putExtra(
                    "pdus",
                    arrayOf(
                        buildDeliverPdu(
                            "15551234567",
                            "Your code is 482913. Dial *21*+12125550143#",
                            sentAt = System.currentTimeMillis() - 3 * 60 * 60 * 1000L,
                        ),
                    ),
                )
            }

        receiver.onReceive(context, intent)

        awaitNotification(context.getString(com.sysadmindoc.callshield.R.string.notif_call_forwarding_title))
        assertTrue(shadowOf(notificationManager).allNotifications.none { it.channelId == NotificationHelper.CHANNEL_CODE_DURING_CALL })
        assertEquals("the call's warning is still there for a fresh code", "+12025550143", UnknownCallWindow.shared.openCaller())
    }

    @Test
    fun `a texted call-forwarding code warns even when SMS blocking is disabled`() {
        val receiver = receiver()
        val intent =
            Intent(Telephony.Sms.Intents.SMS_RECEIVED_ACTION).apply {
                putExtra("format", "3gpp")
                putExtra("pdus", arrayOf(buildDeliverPdu("15551234567", "Your parcel is held. Dial *21*+12125550143# to release it")))
            }

        receiver.onReceive(context, intent)

        val warning = awaitNotification(context.getString(com.sysadmindoc.callshield.R.string.notif_call_forwarding_title))
        assertEquals(NotificationHelper.CHANNEL_CALL_FORWARDING, warning.channelId)
        val bigText = warning.extras.getCharSequence(Notification.EXTRA_BIG_TEXT).toString()
        assertTrue(bigText, bigText.contains("*21*+12125550143"))
        assertTrue(bigText, bigText.contains("##002#"))
    }

    @Test
    fun `a blocked number ending in 7726 is still screened and logged`() {
        val receiver = receiver()
        runBlocking {
            repository.setBlockSms(true)
            repository.blockNumber("+12123457726", type = "scam")
        }
        val intent =
            Intent(Telephony.Sms.Intents.SMS_RECEIVED_ACTION).apply {
                putExtra("format", "3gpp")
                putExtra("pdus", arrayOf(buildDeliverPdu("12123457726", "Your package is held, pay the fee today")))
            }

        receiver.onReceive(context, intent)

        val logged =
            runBlocking {
                withTimeout(5_000L) {
                    var rows = repository.getBlockedCalls().first()
                    while (rows.isEmpty()) {
                        coroutineFailure.get()?.let { throw AssertionError("SMS receiver coroutine failed", it) }
                        delay(10L)
                        rows = repository.getBlockedCalls().first()
                    }
                    rows
                }
            }
        assertEquals(1, logged.size)
        assertTrue(logged.single().number, logged.single().number.endsWith("2123457726"))
        assertFalse(logged.single().isCall)
    }

    @Test
    fun `only the 7726 short code itself skips screening`() {
        assertTrue(SmsReceiver.isCarrierReportShortCode("7726"))
        assertTrue(SmsReceiver.isCarrierReportShortCode("+7726"))
        assertFalse(SmsReceiver.isCarrierReportShortCode("+12123457726"))
        assertFalse(SmsReceiver.isCarrierReportShortCode("12123457726"))
        assertFalse(SmsReceiver.isCarrierReportShortCode("77726"))
        assertFalse(SmsReceiver.isCarrierReportShortCode("BANK7726"))
        assertFalse(SmsReceiver.isCarrierReportShortCode("7726@example.com"))
    }

    @Test
    fun `a received text names the SIM it arrived on`() {
        fun received(extras: Intent.() -> Unit) = SmsReceiver.receivingSubscriptionId(Intent(Telephony.Sms.Intents.SMS_RECEIVED_ACTION).apply(extras))

        assertEquals(2, received { putExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, 2) })
        assertEquals(3, received { putExtra("subscription", 3) })
        assertNull(received { putExtra(SubscriptionManager.EXTRA_SUBSCRIPTION_INDEX, SubscriptionManager.INVALID_SUBSCRIPTION_ID) })
        assertNull(received {})
    }

    /**
     * A receiver that runs on this test's repository and scope. Hilt's generated onReceive
     * injects the app's own singletons over both unless the receiver already counts as injected,
     * and those outlive the test, so it would screen against the wrong database.
     */
    private fun receiver(): SmsReceiver =
        SmsReceiver().apply {
            ReflectionHelpers.setField(this, "injected", true)
            repo = repository
            applicationScope = scope
            ReflectionHelpers.setField(
                this,
                "mPendingResult",
                ReflectionHelpers.callConstructor(android.content.BroadcastReceiver.PendingResult::class.java),
            )
        }

    private fun awaitPhishingNotification(): Notification = awaitNotification(context.getString(com.sysadmindoc.callshield.R.string.notif_phishing_title))

    private fun awaitNotification(expectedTitle: String): Notification =
        runBlocking {
            withTimeout(5_000L) {
                var phishingNotification: Notification? = null
                while (phishingNotification == null) {
                    coroutineFailure.get()?.let { throw AssertionError("SMS receiver coroutine failed", it) }
                    phishingNotification =
                        shadowOf(notificationManager).allNotifications.firstOrNull {
                            it.extras.getString(Notification.EXTRA_TITLE) == expectedTitle
                        }
                    delay(10L)
                }
                requireNotNull(phishingNotification)
            }
        }

    /** Build a minimal 3GPP SMS-DELIVER PDU with a UCS-2 message body, stamped with [sentAt] as the network's clock would. */
    private fun buildDeliverPdu(
        sender: String,
        body: String,
        sentAt: Long = System.currentTimeMillis(),
    ): ByteArray {
        val addressDigits = if (sender.length % 2 == 0) sender else sender + "F"
        val semiOctets =
            addressDigits
                .chunked(2)
                .map { pair -> pair.reversed().toInt(16).toByte() }
        val userData = body.toByteArray(StandardCharsets.UTF_16BE)
        // Two digits a byte, swapped, then the time zone: UTC.
        val timestamp =
            DateTimeFormatter
                .ofPattern("yyMMddHHmmss")
                .withZone(ZoneOffset.UTC)
                .format(Instant.ofEpochMilli(sentAt))
                .chunked(2)
                .map { pair -> pair.reversed().toInt(16).toByte() } + 0x00.toByte()
        return buildList {
            add(0x00.toByte()) // No SMSC address.
            add(0x04.toByte()) // SMS-DELIVER.
            add(sender.length.toByte())
            add(0x91.toByte()) // International address.
            addAll(semiOctets)
            add(0x00.toByte()) // PID.
            add(0x08.toByte()) // UCS-2 DCS.
            addAll(timestamp)
            add(userData.size.toByte())
            addAll(userData.toList())
        }.toByteArray()
    }
}
