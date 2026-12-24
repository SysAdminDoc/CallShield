package com.sysadmindoc.callshield.data

import android.provider.Telephony
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SmsContextCheckerTest {
    @Test
    fun `buildRecentIncomingSmsQuery targets recent inbox rows`() {
        val query =
            SmsContextChecker.buildRecentIncomingSmsQuery(
                nowMillis = 1_800_000L,
                windowMinutes = 30,
            )

        assertEquals("${Telephony.Sms.Inbox.DATE} > ?", query.selection)
        assertArrayEquals(arrayOf("0"), query.selectionArgs)
    }

    @Test
    fun `Android 17 delayed otp broadcast counts current message when provider has only prior rows`() {
        val signal =
            SmsContextChecker.evaluateSmsBurst(
                observations =
                    listOf(
                        SmsBurstObservation("2125550199", timestamp = 1_700_000L),
                        SmsBurstObservation("2125550199", timestamp = 1_200_000L),
                    ),
                sender = "2125550199",
                nowMillis = 1_800_000L,
                config =
                    SmsBurstConfig(
                        windowMinutes = 30,
                    ),
            )

        assertEquals(SmsBurstKind.SENDER, signal?.kind)
        assertEquals(3, signal?.count)
    }

    @Test
    fun `current provider row is not double counted`() {
        val signal =
            SmsContextChecker.evaluateSmsBurst(
                observations =
                    listOf(
                        SmsBurstObservation("2125550199", timestamp = 1_798_000L),
                        SmsBurstObservation("2125550199", timestamp = 1_200_000L),
                    ),
                sender = "2125550199",
                nowMillis = 1_800_000L,
                config =
                    SmsBurstConfig(
                        windowMinutes = 30,
                    ),
            )

        assertNull(signal)
    }

    @Test
    fun `historical scan does not phantom-count the scanned message`() {
        // The message being re-scored by an inbox scan is already a provider
        // row with an OLD timestamp (outside the near-now grace). With only
        // two real messages, threshold 3 must NOT fire on the scan path.
        val signal =
            SmsContextChecker.evaluateSmsBurst(
                observations =
                    listOf(
                        SmsBurstObservation("2125550199", timestamp = 1_700_000L),
                        SmsBurstObservation("2125550199", timestamp = 1_200_000L),
                    ),
                sender = "2125550199",
                nowMillis = 1_800_000L,
                config =
                    SmsBurstConfig(
                        windowMinutes = 30,
                    ),
                countCurrentMessage = false,
            )

        assertNull(signal)
    }

    @Test
    fun `distinct same-prefix senders trigger prefix burst`() {
        val signal =
            SmsContextChecker.evaluateSmsBurst(
                observations =
                    listOf(
                        SmsBurstObservation("+1 212-555-0101", timestamp = 1_700_000L),
                        SmsBurstObservation("+1 212-555-0102", timestamp = 1_600_000L),
                        SmsBurstObservation("+1 212-555-0103", timestamp = 1_500_000L),
                        SmsBurstObservation("+1 212-555-0104", timestamp = 1_400_000L),
                    ),
                sender = "+1 212-555-0105",
                nowMillis = 1_800_000L,
                config =
                    SmsBurstConfig(
                        windowMinutes = 30,
                    ),
            )

        assertEquals(SmsBurstKind.PREFIX, signal?.kind)
        assertEquals(5, signal?.count)
        assertEquals("212555", signal?.prefix)
    }

    @Test
    fun `stale observations do not trigger burst`() {
        val signal =
            SmsContextChecker.evaluateSmsBurst(
                observations =
                    listOf(
                        SmsBurstObservation("2125550199", timestamp = 1L),
                        SmsBurstObservation("2125550199", timestamp = 2L),
                    ),
                sender = "2125550199",
                nowMillis = 1_800_000L,
                config =
                    SmsBurstConfig(
                        windowMinutes = 10,
                    ),
            )

        assertNull(signal)
    }

    @Test
    fun `three login codes from a short code give no burst`() {
        // A bank or app sends a new code each time the person asks for one.
        assertNull(burstFrom("22395"))
    }

    @Test
    fun `an inbox scan of three texts from a short code gives no burst`() {
        assertNull(burstFrom("22395", earlierTexts = 3, countCurrentMessage = false))
    }

    @Test
    fun `a six digit short code gives no burst`() {
        assertNull(burstFrom("123456"))
    }

    @Test
    fun `a named sender with a few digits gives no burst`() {
        assertNull(burstFrom("BANK24"))
    }

    @Test
    fun `a named sender gives no burst`() {
        assertNull(burstFrom("HSBC"))
    }

    @Test
    fun `three texts from a seven digit local number still give a sender burst`() {
        assertEquals(SmsBurstKind.SENDER, burstFrom("5550123")?.kind)
    }

    @Test
    fun `three texts from a ten digit number still give a sender burst`() {
        val signal = burstFrom("+1 212-555-0199")

        assertEquals(SmsBurstKind.SENDER, signal?.kind)
        assertEquals(3, signal?.count)
    }

    /** [earlierTexts] texts from [sender] in the last few minutes, plus the arriving one when [countCurrentMessage]. */
    private fun burstFrom(
        sender: String,
        earlierTexts: Int = 2,
        countCurrentMessage: Boolean = true,
    ): SmsBurstSignal? =
        SmsContextChecker.evaluateSmsBurst(
            observations = List(earlierTexts) { index -> SmsBurstObservation(sender, timestamp = NOW - (index + 1) * MINUTE) },
            sender = sender,
            nowMillis = NOW,
            countCurrentMessage = countCurrentMessage,
        )

    private companion object {
        const val NOW = 1_800_000L
        const val MINUTE = 60_000L
    }
}
