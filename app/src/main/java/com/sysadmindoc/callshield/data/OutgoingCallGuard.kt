package com.sysadmindoc.callshield.data

import androidx.annotation.StringRes
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * Decides whether an outgoing call is held until the user confirms it.
 *
 * Callback scams (wangiri, premium-rate lines) only pay when the victim dials
 * out, so a number CallShield already flags gets one warning before it rings.
 * Everything else goes through untouched, and so does a flagged number the
 * user has chosen to call anyway.
 */
internal object OutgoingCallGuard {
    /**
     * Telecom cancels the call when the redirection app hasn't answered within
     * five seconds, so the lookup gets a small share of that and the call goes
     * through untouched when it runs over.
     */
    const val DECISION_BUDGET_MS = 1_500L

    /** How long a "Call anyway" tap lets the same number through. */
    const val BYPASS_WINDOW_MS = 120_000L

    /** How far back a call or text CallShield blocked holds a call back to its number. */
    const val RECENT_BLOCK_MS = 30L * 24 * 60 * 60 * 1000

    enum class Reason(
        @param:StringRes val textRes: Int,
    ) {
        USER_BLOCKLIST(R.string.outgoing_hold_reason_blocklist),
        DATABASE(R.string.outgoing_hold_reason_database),
        PREMIUM_RATE(R.string.outgoing_hold_reason_premium),
        WANGIRI(R.string.outgoing_hold_reason_wangiri),

        /** Takes the date of the flagged text, [Decision.Hold.seenAt]. */
        FLAGGED_TEXT(R.string.outgoing_hold_reason_flagged_text),

        /** Takes the date of the blocked call, [Decision.Hold.seenAt], and what blocked it, [Decision.Hold.blockedBy]. */
        BLOCKED_CALL(R.string.outgoing_hold_reason_blocked_call),

        /** The same for a blocked text from the number. */
        BLOCKED_TEXT(R.string.outgoing_hold_reason_blocked_text),

        /** A call-forwarding code dialed during or just after a call from someone unknown, see [decideForwardingCode]. */
        FORWARDING_CODE(R.string.outgoing_hold_reason_forwarding),
    }

    /** CallShield's latest block of a call or text from a number: when, which, and the checker that blocked it. */
    data class RecentBlock(
        val at: Long,
        val isCall: Boolean,
        val reason: BlockReasonCode,
    )

    sealed interface Decision {
        data object Proceed : Decision

        data class Hold(
            val reason: Reason,
            /** When the flagged text naming the number arrived, or the blocked call or text came in. */
            val seenAt: Long? = null,
            /** What blocked the call or text, for [Reason.BLOCKED_CALL] and [Reason.BLOCKED_TEXT]. */
            val blockedBy: BlockReasonCode? = null,
        ) : Decision
    }

    private val bypassUntil = ConcurrentHashMap<String, Long>()

    /**
     * Premium-rate ranges abroad, from the numbering data Android's own dialer
     * uses (libphonenumber 9.0.46). Portugal's audiotext and flat-fee lines are
     * nine digits; its 800, 808 and 707 lines aren't premium. Brazil's 0900 has
     * six or seven digits after the code, and 0800 is free. Only a call placed
     * to one is held: nobody calls from them, so screening doesn't score them.
     */
    private val premiumAbroad = Regex("\\+(?:351(?:60[178]|64[68]|76[012])\\d{6}|55900\\d{6,7})")

    /** Premium-rate and callback-scam country codes, which need no lookup. */
    fun ruleReason(number: String): Reason? =
        when {
            SpamHeuristics.isInternationalPremium(number) || premiumAbroad.matches(number) -> Reason.PREMIUM_RATE
            SpamHeuristics.isWangiriCountryCode(number) -> Reason.WANGIRI
            else -> null
        }

    /**
     * [trusted] covers the user's allow list and contacts they haven't blocked
     * themselves, which outrank every flag the way they do for incoming calls.
     * [listed] reports a blocklist or
     * database row, [mentioned] when the number last appeared in a text
     * CallShield flagged, and [blocked] CallShield's latest block of a call or
     * text from it within [RECENT_BLOCK_MS], whatever checker blocked it, so a
     * missed scam call isn't called back from Recents. All run inside [budgetMs]. Running over places the call,
     * unless the number matches a premium-rate or callback-scam rule: those
     * need no lookup, so a slow contacts query can't wave one through, and
     * the user still has Call anyway. [bypassKey] is where a Call anyway pass
     * for this number would be stored (see [bypassKey]).
     */
    suspend fun decide(
        number: String,
        nowElapsed: Long,
        trusted: suspend (String) -> Boolean,
        listed: suspend (String) -> Reason?,
        mentioned: suspend (String) -> Long? = { null },
        blocked: suspend (String) -> RecentBlock? = { null },
        budgetMs: Long = DECISION_BUDGET_MS,
        bypassKey: String = number,
    ): Decision {
        if (number.isBlank() || EmergencyNumberFloor.isProtected(number) || isBypassed(bypassKey, nowElapsed)) {
            return Decision.Proceed
        }
        val rule = ruleReason(number)?.let { Decision.Hold(it) }
        return withTimeoutOrNull(budgetMs) {
            if (trusted(number)) {
                Decision.Proceed
            } else {
                listed(number)?.let { Decision.Hold(it) }
                    ?: mentioned(number)?.let { Decision.Hold(Reason.FLAGGED_TEXT, seenAt = it) }
                    ?: blocked(number)?.let {
                        Decision.Hold(if (it.isCall) Reason.BLOCKED_CALL else Reason.BLOCKED_TEXT, seenAt = it.at, blockedBy = it.reason)
                    }
                    ?: rule
                    ?: Decision.Proceed
            }
        } ?: rule ?: Decision.Proceed
    }

    /**
     * A call-forwarding code ([CallForwardingCode]) dialed while a call from
     * someone the user doesn't know is going on, or in the ten minutes after
     * it, is held: scammers read one out so the user's calls, and the codes
     * banks send by voice call, ring their phone. Any other time it goes
     * through, and so does one the user chose to dial anyway. Null when
     * [dialed] isn't such a code; [unknownCallOpen] is asked only when it is.
     */
    fun decideForwardingCode(
        dialed: String,
        nowElapsed: Long,
        unknownCallOpen: () -> Boolean,
    ): Decision? {
        if (CallForwardingCode.find(dialed) == null) return null
        return if (!isBypassed(dialed, nowElapsed) && unknownCallOpen()) Decision.Hold(Reason.FORWARDING_CODE) else Decision.Proceed
    }

    /**
     * One key for every spelling of a number, so a Call anyway pass for
     * 649 555 0123 also covers +1 649 555 0123. The hold matches both
     * forms (see [PhoneIdentityCanonicalizer.nanpE164Fallback]), and a pass
     * that covered only one sent the redial into another hold.
     */
    fun bypassKey(
        canonical: String,
        homeRegionIso: String?,
    ): String = PhoneIdentityCanonicalizer.nanpE164Fallback(canonical, homeRegionIso) ?: canonical

    /** The user chose "Call anyway": the next calls under [key] go straight through for a while. */
    fun allow(
        key: String,
        nowElapsed: Long,
    ) {
        bypassUntil[key] = nowElapsed + BYPASS_WINDOW_MS
    }

    fun isBypassed(
        key: String,
        nowElapsed: Long,
    ): Boolean {
        val until = bypassUntil[key] ?: return false
        if (until > nowElapsed) return true
        bypassUntil.remove(key, until)
        return false
    }

    internal fun resetForTests() {
        bypassUntil.clear()
    }
}
