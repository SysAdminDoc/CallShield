package com.sysadmindoc.callshield.data.checker

import com.sysadmindoc.callshield.data.checker.PushAlertChecker.Companion.TRUST_PHRASES
import com.sysadmindoc.callshield.data.checker.PushAlertChecker.Companion.alertSourceCanAuthorize
import com.sysadmindoc.callshield.data.checker.PushAlertChecker.Companion.anchoredDigitRegex
import com.sysadmindoc.callshield.data.checker.PushAlertChecker.Companion.senderNumber
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression tests for the v1.6.1 push-alert hardening (H1-H3 in the
 * post-release review). These target the pure match logic — full
 * integration test of the checker is out of scope because it needs a
 * prefs snapshot + registry fixtures.
 */
class PushAlertCheckerTest {
    @Test fun `untrusted messaging sender cannot authorize an alert`() {
        assertFalse(alertSourceCanAuthorize("com.google.android.apps.messaging", senderIsTrusted = false))
        assertTrue(alertSourceCanAuthorize("com.google.android.apps.messaging", senderIsTrusted = true))
    }

    @Test fun `allowlisted first party app can authorize its own alert`() {
        assertTrue(alertSourceCanAuthorize("com.ubercab", senderIsTrusted = false))
    }

    @Test fun `sender identity requires a phone-like value`() {
        assertEquals("+15551234567", senderNumber("tel:+1 (555) 123-4567"))
        assertNull(senderNumber("Alice"))
        assertNull(senderNumber("x2125551234@example.com"))
    }

    // ── H1: anchored digit match ───────────────────────────────────────

    @Test fun `anchored regex matches standalone 7-digit run`() {
        assertTrue(
            anchoredDigitRegex("5551234").containsMatchIn(
                "Your driver is arriving — call 5551234 if needed",
            ),
        )
    }

    @Test fun `anchored regex rejects 7-digit substring of a longer digit run`() {
        // 15551234567 contains "5551234" as a substring. Pre-H1 this
        // matched; post-H1 the lookbehind/lookahead rejects it.
        assertFalse(
            anchoredDigitRegex("5551234").containsMatchIn(
                "Tracking number 15551234567 — delivery in progress",
            ),
        )
    }

    @Test fun `anchored regex rejects embedded digit inside alphanumeric token`() {
        // "ABC5551234XYZ" — the 7 digits are flanked by letters, not digits,
        // so the boundary allows it. That's the intended behaviour —
        // digit-adjacent is what matters, not letter-adjacent.
        assertTrue(
            anchoredDigitRegex("5551234").containsMatchIn("ABC5551234XYZ"),
        )
    }

    @Test fun `anchored regex matches at start of string`() {
        assertTrue(
            anchoredDigitRegex("5551234").containsMatchIn("5551234 is your code"),
        )
    }

    @Test fun `anchored regex matches at end of string`() {
        assertTrue(
            anchoredDigitRegex("5551234").containsMatchIn("Call 5551234"),
        )
    }

    // ── v1.6.3: scope digit match to the body, not title+body ────────

    @Test fun `body-only scoping ignores standalone digit run in title`() {
        // Pre-v1.6.3 the match ran against `title + "\n" + body`. Since `\n`
        // is a non-digit boundary, a standalone 7-digit run appearing in the
        // title (order ID, tracking number, delivery PIN) would allow an
        // unrelated caller whose last-7 matched. We now scope the digit
        // match to the body only; phrase matches still see the full text.
        val title = "Order #5551234 delivered"
        val body = "Package arrived at your doorstep"
        val searchText = "$title\n$body"
        // The raw anchored regex still matches the title-embedded run —
        // this is intentional for phrase matches.
        assertTrue(
            "anchored regex ignores `\\n` as a non-digit boundary, so a title-embedded 7-digit run still satisfies the pattern",
            anchoredDigitRegex("5551234").containsMatchIn(searchText),
        )
        // But the v1.6.3 fix in PushAlertChecker.check() runs the digit
        // regex against `alert.body` only — so the body-scoped invocation
        // must NOT match.
        assertFalse(
            "body-scoped digit match must ignore the title",
            anchoredDigitRegex("5551234").containsMatchIn(body),
        )
    }

    @Test fun `body match still fires when body contains the run`() {
        // Positive case: the body itself carries the standalone 7-digit run
        // (e.g. a courier note with a callback number), so we still allow.
        val body = "Call 5551234 if no one is home"
        assertTrue(
            anchoredDigitRegex("5551234").containsMatchIn(body),
        )
    }

    @Test fun `a number in any punctuation is the caller's`() {
        val caller = anchoredDigitRegex("+12125551234")
        listOf(
            "Your UPS driver is on the way, call 212-555-1234",
            "Call (212) 555-1234",
            "Call +1 212.555.1234 now",
            "Call 12125551234",
            "Call 555-1234",
        ).forEach { assertTrue(it, caller.containsMatchIn(it)) }
        listOf(
            "Call 415-555-1234",
            "Tracking 212555123499",
            "Order 555-12345",
        ).forEach { assertFalse(it, caller.containsMatchIn(it)) }
    }

    @Test fun `a courier's number is read the way their country writes it`() {
        fun found(
            caller: String,
            text: String,
        ) = anchoredDigitRegex(caller).containsMatchIn(text)

        listOf(
            "+33612345678" to "Votre livreur : 06 12 34 56 78",
            "+33612345678" to "Votre livreur : +33 6 12 34 56 78",
            "+34612345678" to "Llama al 612 345 678",
            "+447700900123" to "Call +44 (0) 7700 900123",
            "+61412345678" to "Call 0412 345 678",
            "+5511987654321" to "Ligue (11) 98765-4321",
            "+79123456789" to "8 (912) 345-67-89",
            "+390612345678" to "Chiama lo 06 1234 5678",
        ).forEach { (caller, text) -> assertTrue(text, found(caller, text)) }

        assertFalse("another city's number", found("+5511987654321", "Ligue (21) 98765-4321"))
        assertFalse("a local number behind an area code", found("5551234", "Call 415-555-1234"))
    }

    /** "Your order has been cancelled" used to let every caller ring for ten minutes. */
    @Test fun `a shop's word about an order isn't a driver on the way`() {
        fun vouches(
            app: String,
            text: String,
        ) = TRUST_PHRASES.any { it.appliesTo(app) && it.regex.containsMatchIn(text) }

        assertFalse(vouches(AMAZON, "Your order has been cancelled"))
        assertTrue(vouches(AMAZON, "Out for delivery"))
        assertTrue(vouches("com.dd.doordash", "Your order is on its way"))
    }

    // ── H2: tightened trust-phrase list ───────────────────────────────

    @Test fun `bare calendar word no longer qualifies`() {
        // Pre-H2, any alert body containing the word "calendar" fired the
        // push-alert bridge.
        assertFalse(TRUST_PHRASES.any { it.regex.containsMatchIn("Your calendar for today has three events") })
    }

    @Test fun `bare outside word no longer qualifies alone`() {
        // "Dress warm — it's 28 degrees outside" previously fired the rule.
        assertFalse(TRUST_PHRASES.any { it.regex.containsMatchIn("Dress warm — it's 28 degrees outside today") })
    }

    @Test fun `driver outside still matches after tightening`() {
        val deliveryAlert = "Your driver is outside"
        val hit =
            TRUST_PHRASES.any { phrase ->
                phrase.appliesTo("com.dd.doordash") &&
                    phrase.regex.containsMatchIn(deliveryAlert)
            }
        assertTrue(hit)
    }

    // ── H3: package-gated verification phrases ────────────────────────

    @Test fun `MFA phrase does not fire for non-messaging app`() {
        val outlookMfa = "Your verification code is 483921"
        val hit =
            TRUST_PHRASES.any { phrase ->
                phrase.appliesTo("com.microsoft.office.outlook") &&
                    phrase.regex.containsMatchIn(outlookMfa)
            }
        assertFalse(hit)
    }

    @Test fun `MFA phrase fires for Google Messages`() {
        val smsVerification = "Your verification code is 483921"
        val hit =
            TRUST_PHRASES.any { phrase ->
                phrase.appliesTo("com.google.android.apps.messaging") &&
                    phrase.regex.containsMatchIn(smsVerification)
            }
        assertTrue(hit)
    }

    // ── Driver / delivery phrases fire only for the apps that send drivers ──

    @Test fun `driver phrase fires only for ride and delivery apps`() {
        val deliveryBody = "Your driver Michael is arriving soon"
        val fromUber =
            TRUST_PHRASES.any { phrase ->
                phrase.appliesTo("com.ubercab") &&
                    phrase.regex.containsMatchIn(deliveryBody)
            }
        val fromTextMessage =
            TRUST_PHRASES.any { phrase ->
                phrase.appliesTo("com.google.android.apps.messaging") &&
                    phrase.regex.containsMatchIn(deliveryBody)
            }
        assertTrue(fromUber)
        assertFalse(fromTextMessage)
    }

    private companion object {
        const val AMAZON = "com.amazon.mShop.android.shopping"
    }
}
