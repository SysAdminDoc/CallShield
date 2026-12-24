package com.sysadmindoc.callshield.data

import android.content.Context
import android.provider.Telephony
import com.sysadmindoc.callshield.util.filterAsciiDigits
import javax.inject.Inject

/**
 * SMS Conversation Context Checker
 *
 * Determines whether a given number is a trusted sender by inspecting
 * the device's local SMS history. This catches cases that neither the
 * spam database nor heuristics can: a number that has exchanged real
 * messages with the user is almost never spam.
 *
 * Trust requires strong evidence of user intent: the user must previously
 * have SENT at least one SMS to this number. Inbound-only history is never a
 * trust signal because a remote sender can create it without user action.
 *
 * Requires READ_SMS permission (already declared in AndroidManifest).
 * All queries are local — no network access.
 */
class SmsContextChecker
    @Inject
    constructor() {
        /**
         * Returns true if the user has ever sent an SMS to this number.
         * A sent message is strong evidence of a known, legitimate contact.
         *
         * Uses a LIKE pre-filter on the last 7 digits so the content provider
         * only returns candidate rows instead of the entire sent folder.
         * Normalizes in Kotlin afterward to handle +1 / leading-country-code
         * variants that LIKE can't express.
         */
        fun hasSentMessageTo(
            context: Context,
            number: String,
        ): Boolean {
            val normalized = normalize(number)
            if (normalized.isEmpty()) return false
            val likeSuffix = normalized.takeLast(7)

            return try {
                context.contentResolver
                    .query(
                        Telephony.Sms.Sent.CONTENT_URI,
                        arrayOf(Telephony.Sms.Sent.ADDRESS),
                        "${Telephony.Sms.Sent.ADDRESS} LIKE ?",
                        arrayOf("%$likeSuffix"),
                        null,
                    )?.use { cursor ->
                        while (cursor.moveToNext()) {
                            val address = cursor.getString(0) ?: continue
                            if (normalize(address) == normalized) return true
                        }
                        false
                    } ?: false
            } catch (_: Exception) {
                false
            }
        }

        /**
         * True when [number] is a full phone number (not a short code) with no
         * inbox message older than a two-minute grace, so the one arriving is
         * its first. The grace keeps the arriving message itself from counting
         * when the SMS app has already stored it. False when the inbox can't
         * be read, so an unreadable inbox never makes a sender a stranger.
         */
        fun isFirstMessageFrom(
            context: Context,
            number: String,
            nowMillis: Long = System.currentTimeMillis(),
        ): Boolean {
            val normalized = normalize(number)
            if (normalized.length < MIN_FIRST_CONTACT_DIGITS) return false

            return try {
                context.contentResolver
                    .query(
                        Telephony.Sms.Inbox.CONTENT_URI,
                        arrayOf(Telephony.Sms.Inbox.ADDRESS),
                        "${Telephony.Sms.Inbox.ADDRESS} LIKE ? AND ${Telephony.Sms.Inbox.DATE} < ?",
                        arrayOf("%${normalized.takeLast(7)}", (nowMillis - FIRST_CONTACT_GRACE_MS).toString()),
                        null,
                    )?.use { cursor ->
                        while (cursor.moveToNext()) {
                            val address = cursor.getString(0) ?: continue
                            if (normalize(address) == normalized) return false
                        }
                        true
                    } ?: false
            } catch (_: Exception) {
                false
            }
        }

        /**
         * Strong trust check backed exclusively by prior outbound history.
         * Called from SpamRepository before keyword/content analysis.
         */
        fun isTrustedSender(
            context: Context,
            number: String,
        ): Boolean = hasSentMessageTo(context, number)

        /**
         * Detect short-window SMS floods from unknown senders. Short codes and
         * named senders are never counted.
         *
         * The current incoming message may not be visible in Telephony yet,
         * especially on newer Android releases that can delay OTP-related SMS
         * broadcasts. Count it explicitly, but avoid double-counting if the inbox
         * provider already exposed a near-now row for the same sender.
         */
        fun findRecentBurst(
            context: Context,
            number: String,
            nowMillis: Long = System.currentTimeMillis(),
            config: SmsBurstConfig = SmsBurstConfig(),
            countCurrentMessage: Boolean = true,
        ): SmsBurstSignal? {
            val query = buildRecentIncomingSmsQuery(nowMillis, config.windowMinutes)
            val observations = mutableListOf<SmsBurstObservation>()

            return try {
                context.contentResolver
                    .query(
                        Telephony.Sms.Inbox.CONTENT_URI,
                        arrayOf(Telephony.Sms.Inbox.ADDRESS, Telephony.Sms.Inbox.DATE),
                        query.selection,
                        query.selectionArgs,
                        "${Telephony.Sms.Inbox.DATE} DESC",
                    )?.use { cursor ->
                        val addressIndex = cursor.getColumnIndex(Telephony.Sms.Inbox.ADDRESS)
                        val dateIndex = cursor.getColumnIndex(Telephony.Sms.Inbox.DATE)
                        if (addressIndex < 0 || dateIndex < 0) {
                            return null
                        }
                        while (cursor.moveToNext() && observations.size < MAX_SMS_BURST_ROWS) {
                            observations +=
                                SmsBurstObservation(
                                    address = cursor.getString(addressIndex) ?: "",
                                    timestamp = cursor.getLong(dateIndex),
                                )
                        }
                    }
                evaluateSmsBurst(
                    observations = observations,
                    sender = number,
                    nowMillis = nowMillis,
                    config = config,
                    countCurrentMessage = countCurrentMessage,
                )
            } catch (_: Exception) {
                null
            }
        }

        internal fun buildRecentIncomingSmsQuery(
            nowMillis: Long,
            windowMinutes: Int,
        ): SmsInboxQuery {
            val safeWindowMinutes = windowMinutes.coerceAtLeast(1)
            val cutoff = (nowMillis - safeWindowMinutes * MILLIS_PER_MINUTE).toString()
            return SmsInboxQuery(
                selection = "${Telephony.Sms.Inbox.DATE} > ?",
                selectionArgs = arrayOf(cutoff),
            )
        }

        internal fun evaluateSmsBurst(
            observations: List<SmsBurstObservation>,
            sender: String,
            nowMillis: Long,
            config: SmsBurstConfig = SmsBurstConfig(),
            countCurrentMessage: Boolean = true,
        ): SmsBurstSignal? {
            val normalizedSender = normalize(sender)
            // Named senders strip to no digits and short codes keep only a few:
            // neither is a phone number a flood can come from.
            if (normalizedSender.length <= SMS_BURST_SHORT_CODE_MAX_DIGITS) return null

            val safeWindowMinutes = config.windowMinutes.coerceAtLeast(1)
            val cutoff = nowMillis - safeWindowMinutes * MILLIS_PER_MINUTE
            val recent =
                observations.mapNotNull { observation ->
                    val normalized = normalize(observation.address)
                    if (normalized.isNotEmpty() && observation.timestamp > cutoff) {
                        normalized to observation.timestamp
                    } else {
                        null
                    }
                }

            val providerAlreadyContainsCurrent =
                recent.any { (normalized, timestamp) ->
                    normalized == normalizedSender &&
                        kotlin.math.abs(nowMillis - timestamp) <= CURRENT_SMS_DUPLICATE_GRACE_MS
                }
            // The "+1 for the current message" only applies on the realtime
            // path, where the just-received SMS may not be in the provider
            // yet. On a historical inbox scan the scanned message IS a
            // provider row (with an old timestamp, outside the near-now
            // grace), so adding one would double-count it — flagging a
            // sender at threshold-minus-one real messages.
            val senderCount =
                recent.count { (normalized, _) -> normalized == normalizedSender } +
                    if (countCurrentMessage && !providerAlreadyContainsCurrent) 1 else 0
            val senderSignal =
                if (senderCount >= config.senderThreshold.coerceAtLeast(2)) {
                    SmsBurstSignal(
                        kind = SmsBurstKind.SENDER,
                        count = senderCount,
                        windowMinutes = safeWindowMinutes,
                    )
                } else {
                    null
                }
            val prefixSignal =
                if (senderSignal == null) {
                    evaluatePrefixBurst(
                        normalizedSender = normalizedSender,
                        recent = recent,
                        windowMinutes = safeWindowMinutes,
                        prefixThreshold = config.prefixThreshold,
                    )
                } else {
                    null
                }

            return senderSignal ?: prefixSignal
        }

        private fun evaluatePrefixBurst(
            normalizedSender: String,
            recent: List<Pair<String, Long>>,
            windowMinutes: Int,
            prefixThreshold: Int,
        ): SmsBurstSignal? {
            val prefix = smsBurstPrefix(normalizedSender) ?: return null
            val prefixSenders =
                recent
                    .asSequence()
                    .map { (normalized, _) -> normalized }
                    .filter { smsBurstPrefix(it) == prefix }
                    .toMutableSet()
                    .apply { add(normalizedSender) }
            return if (prefixSenders.size >= prefixThreshold.coerceAtLeast(2)) {
                SmsBurstSignal(
                    kind = SmsBurstKind.PREFIX,
                    count = prefixSenders.size,
                    windowMinutes = windowMinutes,
                    prefix = prefix,
                )
            } else {
                null
            }
        }

        /** Strip non-digits, drop leading country code, return last 10 digits. */
        private fun normalize(number: String): String {
            val digits = filterAsciiDigits(number)
            return when {
                digits.length == 11 && digits.startsWith("1") -> digits.drop(1)
                digits.length >= 10 -> digits.takeLast(10)
                else -> digits
            }
        }

        private fun smsBurstPrefix(normalizedNumber: String): String? =
            if (normalizedNumber.length == SMS_BURST_PHONE_DIGITS) {
                normalizedNumber.take(SMS_BURST_PREFIX_DIGITS)
            } else {
                null
            }

        companion object {
            val shared: SmsContextChecker = SmsContextChecker()

            const val DEFAULT_SMS_BURST_WINDOW_MINUTES = 30
            const val DEFAULT_SMS_BURST_SENDER_THRESHOLD = 3
            const val DEFAULT_SMS_BURST_PREFIX_THRESHOLD = 5
            private const val MILLIS_PER_MINUTE = 60_000L
            private const val CURRENT_SMS_DUPLICATE_GRACE_MS = 5_000L
            private const val MAX_SMS_BURST_ROWS = 500
            private const val SMS_BURST_PHONE_DIGITS = 10
            private const val SMS_BURST_PREFIX_DIGITS = 6

            // A short code is a vetted business sender: asking a bank for a new login code twice isn't a flood.
            private const val SMS_BURST_SHORT_CODE_MAX_DIGITS = 6

            private const val MIN_FIRST_CONTACT_DIGITS = 8
            private const val FIRST_CONTACT_GRACE_MS = 2 * MILLIS_PER_MINUTE

            fun hasSentMessageTo(
                context: Context,
                number: String,
            ): Boolean = shared.hasSentMessageTo(context, number)

            fun isTrustedSender(
                context: Context,
                number: String,
            ): Boolean = shared.isTrustedSender(context, number)

            fun findRecentBurst(
                context: Context,
                number: String,
                nowMillis: Long = System.currentTimeMillis(),
                config: SmsBurstConfig = SmsBurstConfig(),
                countCurrentMessage: Boolean = true,
            ): SmsBurstSignal? =
                shared.findRecentBurst(
                    context = context,
                    number = number,
                    nowMillis = nowMillis,
                    config = config,
                    countCurrentMessage = countCurrentMessage,
                )

            internal fun buildRecentIncomingSmsQuery(
                nowMillis: Long,
                windowMinutes: Int,
            ): SmsInboxQuery = shared.buildRecentIncomingSmsQuery(nowMillis, windowMinutes)

            internal fun evaluateSmsBurst(
                observations: List<SmsBurstObservation>,
                sender: String,
                nowMillis: Long,
                config: SmsBurstConfig = SmsBurstConfig(),
                countCurrentMessage: Boolean = true,
            ): SmsBurstSignal? =
                shared.evaluateSmsBurst(
                    observations = observations,
                    sender = sender,
                    nowMillis = nowMillis,
                    config = config,
                    countCurrentMessage = countCurrentMessage,
                )
        }
    }

data class SmsBurstConfig(
    val windowMinutes: Int = SmsContextChecker.DEFAULT_SMS_BURST_WINDOW_MINUTES,
    val senderThreshold: Int = SmsContextChecker.DEFAULT_SMS_BURST_SENDER_THRESHOLD,
    val prefixThreshold: Int = SmsContextChecker.DEFAULT_SMS_BURST_PREFIX_THRESHOLD,
)

data class SmsBurstSignal(
    val kind: SmsBurstKind,
    val count: Int,
    val windowMinutes: Int,
    val prefix: String? = null,
) {
    val description: String
        get() =
            when (kind) {
                SmsBurstKind.SENDER -> "$count messages from this sender in $windowMinutes minutes"
                SmsBurstKind.PREFIX -> "$count senders from prefix $prefix in $windowMinutes minutes"
            }
}

enum class SmsBurstKind {
    SENDER,
    PREFIX,
}

internal data class SmsBurstObservation(
    val address: String,
    val timestamp: Long,
)

internal data class SmsInboxQuery(
    val selection: String,
    val selectionArgs: Array<String>,
)
