package com.sysadmindoc.callshield.data

import com.sysadmindoc.callshield.data.OutgoingCallGuard.Decision
import com.sysadmindoc.callshield.data.OutgoingCallGuard.Reason
import com.sysadmindoc.callshield.data.OutgoingCallGuard.RecentBlock
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OutgoingCallGuardTest {
    private val now = 1_000_000L
    private val lookups = mutableListOf<String>()

    private fun decide(
        number: String,
        trusted: Boolean = false,
        listed: Reason? = null,
        at: Long = now,
        mentioned: Long? = null,
        blocked: RecentBlock? = null,
    ): Decision =
        runBlocking {
            OutgoingCallGuard.decide(
                number = number,
                nowElapsed = at,
                trusted = {
                    lookups += "trusted:$it"
                    trusted
                },
                listed = {
                    lookups += "listed:$it"
                    listed
                },
                mentioned = { mentioned },
                blocked = { blocked },
            )
        }

    @Before
    fun setUp() {
        OutgoingCallGuard.resetForTests()
    }

    @After
    fun tearDown() {
        OutgoingCallGuard.resetForTests()
    }

    @Test
    fun `an unflagged number is called straight through`() {
        assertEquals(Decision.Proceed, decide("+12125550101"))
    }

    @Test
    fun `blocklist and database numbers are held with their reason`() {
        assertEquals(Decision.Hold(Reason.USER_BLOCKLIST), decide("+12125550101", listed = Reason.USER_BLOCKLIST))
        assertEquals(Decision.Hold(Reason.DATABASE), decide("+12125550102", listed = Reason.DATABASE))
    }

    @Test
    fun `premium-rate and callback-scam codes are held without a database row`() {
        assertEquals(Decision.Hold(Reason.PREMIUM_RATE), decide("+19005550123"))
        assertEquals(Decision.Hold(Reason.WANGIRI), decide("+23276123456"))
        assertEquals(Decision.Hold(Reason.WANGIRI), decide("+18095550123"))
    }

    @Test
    fun `premium lines in Portugal and Brazil are held, and their free and shared ones aren't`() {
        listOf("+351760300100", "+351761300100", "+351601300100", "+351646300100", "+559001234567", "+55900123456")
            .forEach { assertEquals(it, Decision.Hold(Reason.PREMIUM_RATE), decide(it)) }
        listOf("+351800300100", "+351808300100", "+351707300100", "+351912345678", "+558001234567", "+5511900123456", "+90055501234")
            .forEach { assertEquals(it, Decision.Proceed, decide(it)) }
    }

    @Test
    fun `a number from a flagged text is held with the text's date`() {
        assertEquals(Decision.Hold(Reason.FLAGGED_TEXT, seenAt = SEEN_AT), decide("+18003451234", mentioned = SEEN_AT))
    }

    @Test
    fun `a listed number keeps its own reason and a flagged text outranks a premium code`() {
        assertEquals(Decision.Hold(Reason.DATABASE), decide("+18003451234", listed = Reason.DATABASE, mentioned = SEEN_AT))
        assertEquals(Decision.Hold(Reason.FLAGGED_TEXT, seenAt = SEEN_AT), decide("+19005550123", mentioned = SEEN_AT))
    }

    @Test
    fun `a number CallShield blocked lately is held with the date and what blocked it`() {
        val call = RecentBlock(at = 42L, isCall = true, reason = BlockReasonCode.HEURISTIC)
        assertEquals(Decision.Hold(Reason.BLOCKED_CALL, seenAt = 42L, blockedBy = BlockReasonCode.HEURISTIC), decide("+12125550101", blocked = call))
        val text = RecentBlock(at = 43L, isCall = false, reason = BlockReasonCode.SMS_CONTENT)
        assertEquals(Decision.Hold(Reason.BLOCKED_TEXT, seenAt = 43L, blockedBy = BlockReasonCode.SMS_CONTENT), decide("+12125550102", blocked = text))
        // The list row and the flagged text say more, and a contact or trusted number still rings.
        assertEquals(Decision.Hold(Reason.DATABASE), decide("+12125550103", listed = Reason.DATABASE, blocked = call))
        assertEquals(Decision.Hold(Reason.FLAGGED_TEXT, seenAt = 7L), decide("+12125550104", mentioned = 7L, blocked = call))
        assertEquals(Decision.Proceed, decide("+12125550105", trusted = true, blocked = call))
        assertEquals(Decision.Proceed, decide("911", blocked = call))
    }

    @Test
    fun `a contact named in a flagged text still rings through`() {
        assertEquals(Decision.Proceed, decide("+18003451234", trusted = true, mentioned = SEEN_AT))
    }

    @Test
    fun `contacts and trusted numbers ring through even when flagged`() {
        assertEquals(Decision.Proceed, decide("+18095550123", trusted = true))
        assertEquals(Decision.Proceed, decide("+12125550101", trusted = true, listed = Reason.USER_BLOCKLIST))
    }

    @Test
    fun `emergency numbers are never held or looked up`() {
        assertEquals(Decision.Proceed, decide("911", listed = Reason.DATABASE))
        assertEquals(Decision.Proceed, decide("112", listed = Reason.DATABASE))
        assertTrue("an emergency call must not wait on a lookup", lookups.isEmpty())
    }

    @Test
    fun `call anyway lets the number through for its window and no longer`() {
        OutgoingCallGuard.allow("+19005550123", nowElapsed = now)

        assertEquals(Decision.Proceed, decide("+19005550123", at = now + 60_000L))
        assertTrue(OutgoingCallGuard.isBypassed("+19005550123", now + OutgoingCallGuard.BYPASS_WINDOW_MS - 1))
        assertFalse(OutgoingCallGuard.isBypassed("+19005550123", now + OutgoingCallGuard.BYPASS_WINDOW_MS))
        assertEquals(
            Decision.Hold(Reason.PREMIUM_RATE),
            decide("+19005550123", at = now + OutgoingCallGuard.BYPASS_WINDOW_MS + 1),
        )
        assertEquals("a bypass covers one number only", Decision.Hold(Reason.PREMIUM_RATE), decide("+19005550124"))
    }

    @Test
    fun `a lookup that runs over the budget places the call on time`() =
        runBlocking {
            val started = System.nanoTime()
            val decision =
                OutgoingCallGuard.decide(
                    number = "+12125550101",
                    nowElapsed = now,
                    trusted = { false },
                    listed = {
                        delay(10_000L)
                        Reason.DATABASE
                    },
                    budgetMs = 100L,
                )
            val elapsedMs = (System.nanoTime() - started) / 1_000_000

            assertEquals(Decision.Proceed, decision)
            assertTrue("gave up after ${elapsedMs}ms", elapsedMs < 2_000L)
        }

    @Test
    fun `a premium or callback-scam number is held even when the lookups run over`() =
        runBlocking {
            // Its rule needs no lookup, so a slow contacts query must not wave it through.
            val slowContacts =
                OutgoingCallGuard.decide(
                    number = "+18765550199",
                    nowElapsed = now,
                    trusted = {
                        delay(10_000L)
                        false
                    },
                    listed = { null },
                    budgetMs = 100L,
                )
            val slowDatabase =
                OutgoingCallGuard.decide(
                    number = "+19005550124",
                    nowElapsed = now,
                    trusted = { false },
                    listed = {
                        delay(10_000L)
                        null
                    },
                    budgetMs = 100L,
                )

            assertEquals(Decision.Hold(Reason.WANGIRI), slowContacts)
            assertEquals(Decision.Hold(Reason.PREMIUM_RATE), slowDatabase)
        }

    @Test
    fun `one call anyway pass covers every spelling of a NANP number`() {
        val key = OutgoingCallGuard.bypassKey("6495550123", "US")
        assertEquals("+16495550123", key)
        assertEquals(key, OutgoingCallGuard.bypassKey("16495550123", "US"))
        assertEquals(key, OutgoingCallGuard.bypassKey("+16495550123", "US"))
        assertEquals("6495550123", OutgoingCallGuard.bypassKey("6495550123", "GB"))

        OutgoingCallGuard.allow(key, nowElapsed = now)
        val redial =
            runBlocking {
                OutgoingCallGuard.decide(
                    number = "+16495550123",
                    nowElapsed = now + 1_000L,
                    trusted = { false },
                    listed = { Reason.USER_BLOCKLIST },
                    bypassKey = OutgoingCallGuard.bypassKey("+16495550123", "US"),
                )
            }

        assertEquals(Decision.Proceed, redial)
    }

    @Test
    fun `the lookup budget leaves room inside Telecom's five seconds`() {
        assertTrue(OutgoingCallGuard.DECISION_BUDGET_MS < 5_000L)
    }

    private companion object {
        const val SEEN_AT = 1_790_000_000_000L
    }
}
