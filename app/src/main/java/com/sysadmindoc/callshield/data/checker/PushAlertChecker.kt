package com.sysadmindoc.callshield.data.checker

import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.data.PushAlertRegistry
import com.sysadmindoc.callshield.data.SmsContextChecker
import com.sysadmindoc.callshield.data.SpamHeuristics
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.util.countryCallingCodeOf
import com.sysadmindoc.callshield.util.filterAsciiDigits

/**
 * Trust-allows an unknown caller when a messaging / delivery / rideshare
 * app has recently posted a notification that mentions the incoming
 * number (or a trust phrase that implies they'll call).
 *
 * Sits above the weaker detection layers (time block, heuristic, ML) but
 * below explicit user blocks (user blocklist, wildcard) so a number the
 * user intentionally blocked stays blocked even when Uber just posted
 * "Your driver is arriving".
 *
 * Inspired by SpamBlocker's `NotificationListenerService` push-alert bridge.
 *
 * ## Match rules (tightened after v1.6.0 review, body-scoped in v1.6.3)
 *
 * All alert lookups use [TRUST_WINDOW_MS] (10 min) — a longer window on
 * direct-number matches was found to be too permissive. Each alert in
 * the window gets two chances to allow:
 *
 *   1. **Anchored digit match against the body**: the caller's number
 *      appears in the alert *body*, in any punctuation ("212-555-1234"),
 *      or its last 7 digits do AS A WHOLE NUMBER. The anchor prevents a
 *      7-digit order ID / tracking number / PIN inside a longer digit
 *      sequence from accidentally unblocking a completely unrelated
 *      caller.
 *
 *      v1.6.3: restricted to the body only. Previously the match ran
 *      against `title + "\n" + body`, and since `\n` counts as a
 *      non-digit boundary, a standalone 7-digit run in a notification
 *      title (order ID "Order #5551234", delivery PIN, tracking
 *      number) could allow an unrelated caller whose last-7 happened
 *      to match. Trust phrases are still evaluated against the full
 *      searchText — a phrase like "Your driver" in the title is a
 *      legitimate signal.
 *
 *   2. **Package-gated phrase match**: the alert title or body contains
 *      a trust phrase (`your driver`, `out for delivery`, …) AND the
 *      phrase is allowed to fire for the alert's package. Ride and
 *      delivery phrases only match for the ride and delivery apps.
 *      Verification/MFA phrases only match for messaging apps that
 *      actually send SMS codes.
 */
internal class PushAlertChecker(
    private val spamHeuristics: SpamHeuristics,
    private val smsContextChecker: SmsContextChecker,
) : IChecker {
    override val priority = CheckerPriority.PUSH_ALERT_BRIDGE
    override val name = "push_alert"

    override suspend fun isEnabled(ctx: CheckContext): Boolean = ctx.prefs[SpamRepository.KEY_PUSH_ALERT] ?: true

    companion object {
        /** Shared TTL for both match paths — 10 minutes. */
        private const val TRUST_WINDOW_MS = 10L * 60L * 1000L

        /**
         * Packages that legitimately send SMS verification / OTP codes
         * that sometimes get followed by a human callback. Verification
         * phrases only fire for these.
         */
        private val VERIFICATION_SENDERS =
            setOf(
                "com.google.android.apps.messaging",
                "com.samsung.android.messaging",
                "com.android.mms",
                "com.microsoft.android.smsorganizer",
            )

        /** Messaging notification text is written by the remote sender. */
        internal val USER_AUTHORED_MESSAGE_PACKAGES = VERIFICATION_SENDERS

        /** A trust phrase, and the packages whose alerts can fire it. */
        internal data class TrustPhrase(
            val regex: Regex,
            val allowedFromPackages: Set<String>,
        ) {
            fun appliesTo(pkg: String): Boolean = pkg in allowedFromPackages
        }

        /** A shop's app says "your order" about a receipt, a refund or a cancellation too, with no driver on the way. */
        private val SHOP_PACKAGES = setOf("com.amazon.mShop.android.shopping")

        private fun rideOrDelivery(
            pattern: String,
            except: Set<String> = emptySet(),
        ) = TrustPhrase(Regex(pattern), PushAlertRegistry.DELIVERY_AND_RIDE_PACKAGES - except)

        /**
         * Phrases that imply "this app is about to cause an unknown call
         * to ring". Loosened forms that matched too widely in v1.6.0 —
         * bare "outside", bare "calendar" — have been dropped.
         */
        val TRUST_PHRASES: List<TrustPhrase> =
            listOf(
                // Rideshare / delivery — only from those apps
                rideOrDelivery("(?i)your driver"),
                rideOrDelivery("(?i)your (ride|trip) is (arriving|nearby|close)"),
                rideOrDelivery("(?i)arriving (in |now|soon)"),
                rideOrDelivery("(?i)(is |has |arriving |i'?m |we'?re )outside"),
                rideOrDelivery("(?i)your (order|package|delivery|shipment)", except = SHOP_PACKAGES),
                rideOrDelivery("(?i)delivery (driver|partner|courier)"),
                rideOrDelivery("(?i)out for delivery"),
                // Verification — only from messaging apps that actually send SMS codes
                TrustPhrase(
                    Regex("(?i)(verify|verification) (code|pin)"),
                    allowedFromPackages = VERIFICATION_SENDERS,
                ),
                TrustPhrase(
                    Regex("(?i)(one-?time|otp) (passcode|password|pin|code)"),
                    allowedFromPackages = VERIFICATION_SENDERS,
                ),
            )

        private const val LOCAL_DIGITS = 7

        /** What people put between the digits of a phone number. */
        private const val SEPARATORS = "[\\s\\p{Z}\\p{Pd}()./]{0,3}"

        /**
         * Finds the caller's [number] (7 digits or more) written as a whole
         * phone number in any punctuation: with its country code, the way it's
         * dialed at home, with or without the leading 0 (8 in Russia and
         * Kazakhstan), or the last seven digits alone. Adjacent digits are
         * rejected — prevents "5551234" from matching inside "15551234567" —
         * and so are seven that follow another area code.
         */
        internal fun anchoredDigitRegex(number: String): Regex {
            val digits = filterAsciiDigits(number)
            val code = if (number.startsWith("+")) countryCallingCodeOf(digits).orEmpty() else ""
            val national = digits.removePrefix(code)
            val local = "(?<!\\d$SEPARATORS)" + spelled(digits.takeLast(LOCAL_DIGITS))
            if (national.length <= LOCAL_DIGITS) return Regex("$local(?!\\d)")
            val trunk = (if (code == "7") "8" else "0") + SEPARATORS
            val prefix = if (code.isEmpty()) "\\d{1,3}$SEPARATORS" else "(?:00$SEPARATORS)?$code$SEPARATORS(?:$trunk)?|$trunk"
            return Regex("(?:(?<!\\d)(?:$prefix)?${spelled(national)}|$local)(?!\\d)")
        }

        private fun spelled(digits: String): String = digits.toList().joinToString(SEPARATORS)

        internal fun senderNumber(identity: String): String? {
            val sender = identity.substringBefore('?')
            if (!PhoneIdentityCanonicalizer.isPhoneSender(sender)) return null
            val digits = filterAsciiDigits(sender)
            return digits.takeIf { it.length >= LOCAL_DIGITS }?.let { "+$it" }
        }

        internal fun alertSourceCanAuthorize(
            packageName: String,
            senderIsTrusted: Boolean,
        ): Boolean = packageName !in USER_AUTHORED_MESSAGE_PACKAGES || senderIsTrusted
    }

    override suspend fun check(ctx: CheckContext): BlockResult? {
        val alerts = PushAlertRegistry.snapshot(ttlMs = TRUST_WINDOW_MS)
        if (alerts.isEmpty()) return null

        val digitMatcher = ctx.number.takeIf { filterAsciiDigits(it).length >= LOCAL_DIGITS }?.let(::anchoredDigitRegex)

        for (alert in alerts) {
            // A messaging notification's title/body is controlled by the
            // remote sender. It cannot create trust for itself: the structured
            // conversation sender must already be a contact or have outbound
            // history. First-party rideshare/delivery notifications
            // remain trusted by their explicit package allowlist.
            val trustedSender =
                senderNumber(alert.senderIdentity)?.let { sender ->
                    spamHeuristics.isInContacts(ctx.appContext, sender) ||
                        smsContextChecker.hasSentMessageTo(ctx.appContext, sender)
                } == true
            if (!alertSourceCanAuthorize(alert.packageName, trustedSender)) continue

            // Anchored direct-number match — body only (see class docs).
            // Titles often carry short standalone digit runs (order IDs,
            // tracking numbers, delivery PINs) that would otherwise allow
            // an unrelated caller whose last-7 happened to match.
            if (digitMatcher != null && digitMatcher.containsMatchIn(alert.body)) {
                return BlockResult.allow("push_alert")
            }
            // Package-gated phrase match — full searchText (title+body).
            // Phrases like "Your driver" legitimately appear in titles.
            val matched =
                TRUST_PHRASES.any { phrase ->
                    phrase.appliesTo(alert.packageName) && phrase.regex.containsMatchIn(alert.searchText)
                }
            if (matched) {
                return BlockResult.allow("push_alert")
            }
        }
        return null
    }
}
