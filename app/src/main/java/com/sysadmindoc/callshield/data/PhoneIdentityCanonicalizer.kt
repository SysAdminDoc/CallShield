package com.sysadmindoc.callshield.data

import android.annotation.SuppressLint
import android.content.Context
import android.telephony.PhoneNumberUtils
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import com.sysadmindoc.callshield.util.cleanPhoneText
import java.util.Locale

/** Region-aware canonical identity contract for phone numbers and SMS sender IDs. */
class PhoneIdentityCanonicalizer internal constructor(
    regionIso: String?,
    private val formatToE164: (String, String) -> String?,
) {
    internal val homeRegionIso = normalizeRegion(regionIso)

    constructor(regionIso: String?) : this(regionIso, PhoneNumberUtils::formatNumberToE164)

    /**
     * The one key [raw] is matched and stored under, however it was typed,
     * pasted or received: a `tel:` link, invisible marks, no-break spaces
     * and fullwidth digits all read as the plain number (see
     * [cleanPhoneText]). A number without a `+` becomes E.164 when
     * libphonenumber accepts it in the home region; with no home region
     * known it stays as digits, since no country is guessed.
     */
    fun canonicalizePhone(raw: String): String {
        val normalized = normalizePhoneNumber(cleanPhoneText(raw))
        val digitCount = normalized.count { it in '0'..'9' }
        val shouldFormat =
            normalized.isNotBlank() &&
                !normalized.startsWith("+") &&
                digitCount > MAX_SHORT_CODE_DIGITS &&
                homeRegionIso != null
        val formatted =
            if (shouldFormat) {
                runCatching { formatToE164(normalized, requireNotNull(homeRegionIso)) }.getOrNull()
            } else {
                null
            }
        return formatted
            ?.let(::normalizePhoneNumber)
            ?.takeIf { it.startsWith("+") }
            ?: trunkPrefixFallback(normalized)
            ?: normalized
    }

    /**
     * In Russia and Kazakhstan, 8 or 7 and then ten digits is a +7 number
     * even where libphonenumber doesn't list the range (an unassigned or
     * newer code, or a spoofed caller ID), and a call from it still arrives
     * as +7. Anywhere else the digits stay as typed.
     */
    private fun trunkPrefixFallback(normalized: String): String? {
        if (homeRegionIso !in TRUNK_EIGHT_REGIONS || !TRUNK_EIGHT_NATIONAL.matches(normalized)) return null
        return "+7${normalized.substring(1)}"
    }

    /** [raw], written the way people write a number at home, as E.164 when it's a valid line in the home region, else null. */
    fun nationalToE164(raw: String): String? {
        val region = homeRegionIso ?: return null
        return runCatching { formatToE164(raw, region) }.getOrNull()?.let(::normalizePhoneNumber)?.takeIf { it.startsWith("+") }
    }

    /**
     * Every spelling under which this phone may have stored the line behind
     * [canonical], [canonical] first. For a NANP number on a NANP home region
     * that's its +1 form plus whichever national spellings canonicalization
     * leaves without a "+" (only numbers libphonenumber rejects stay
     * national, so a valid number has just the one form). On a Russian or
     * Kazakh phone a +7 number libphonenumber rejects also has the 8 and 7
     * spellings rows were saved under before [trunkPrefixFallback] existed.
     * Lookups and edits both go through this, so a block, an allow and its
     * removal all see the same set of rows.
     */
    fun equivalentForms(canonical: String): List<String> {
        legacyTrunkForms(canonical)?.let { return listOf(canonical) + it }
        val national = nanpNational(canonical, homeRegionIso) ?: return listOf(canonical)
        val storedNational = listOf(national, "1$national").filter { canonicalizePhone(it) == it }
        return (listOf(canonical, "+1$national") + storedNational).distinct()
    }

    /**
     * The national spellings of a +7 [canonical] that this phone stored as
     * typed before 8 and 7 plus ten digits read as +7: only ranges
     * libphonenumber rejects stayed national, so a valid number gets none and
     * costs no extra lookups. Null when the home region isn't Russia or
     * Kazakhstan or [canonical] isn't such a number.
     */
    private fun legacyTrunkForms(canonical: String): List<String>? {
        if (homeRegionIso !in TRUNK_EIGHT_REGIONS || !TRUNK_EIGHT_E164.matches(canonical)) return null
        val national = canonical.substring(2)
        return listOf("8$national", "7$national").filter { nationalToE164(it) == null }
    }

    fun canonicalizeIdentity(raw: String): String {
        val trimmed = raw.trim()
        if (!isPhoneSender(trimmed)) {
            val opaque =
                trimmed
                    .takeIf { it.length <= MAX_OPAQUE_SENDER_LENGTH && OPAQUE_SENDER_PATTERN.matches(it) }
                    ?.uppercase(Locale.ROOT)
            // Never collapse a lettered sender to "": a blank identity makes
            // isSpamSms skip keyword/content screening entirely, so a spammer
            // could opt out of analysis by using a decorated or non-Latin
            // sender ID. Unrepresentable senders get a stable hashed token
            // instead — deterministic per sender, so burst detection still
            // aggregates correctly.
            return opaque ?: hashedOpaqueIdentity(trimmed)
        }
        return canonicalizePhone(trimmed)
    }

    private fun hashedOpaqueIdentity(raw: String): String {
        val digest =
            java.security.MessageDigest
                .getInstance("SHA-256")
                .digest(raw.toByteArray(Charsets.UTF_8))
        return "OPAQUE:" + digest.take(HASHED_SENDER_BYTES).joinToString("") { "%02x".format(it) }
    }

    companion object {
        /**
         * Whether a text's sender is a phone number, so its digits may be
         * looked up. A name or an email address can hold someone else's number
         * (`x2125551234@example.com`), and cut down to its digits it would get
         * that person's trust or their blocks. Only what software adds to a
         * number passes: a `tel:` scheme and a `/TYPE=PLMN` ending.
         */
        fun isPhoneSender(raw: String): Boolean = cleanPhoneText(raw).replace(PLMN_SUFFIX, "").none { it.isLetter() || it == '@' }

        private val PLMN_SUFFIX = Regex("(?i)/TYPE=PLMN\\s*$")
        private const val MAX_SHORT_CODE_DIGITS = 6
        private const val MAX_OPAQUE_SENDER_LENGTH = 64
        private const val HASHED_SENDER_BYTES = 8

        // Unicode letters/digits, not just ASCII — legitimate sender IDs in
        // non-Latin scripts must keep a readable canonical form.
        private val OPAQUE_SENDER_PATTERN = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N} ._-]*")

        private const val REGION_CACHE_TTL_MS = 60_000L

        @Volatile
        private var cachedInstance: Pair<Long, PhoneIdentityCanonicalizer>? = null

        fun fromContext(context: Context): PhoneIdentityCanonicalizer = PhoneIdentityCanonicalizer(resolveRegion(context))

        /**
         * TTL-cached variant for hot paths: [resolveRegion] costs two
         * TelephonyManager binder round-trips, which the 5-second screening
         * budget should not pay on every contact lookup. The short TTL still
         * picks up SIM swaps and locale changes.
         */
        fun cachedFromContext(context: Context): PhoneIdentityCanonicalizer {
            val now = System.currentTimeMillis()
            cachedInstance?.let { (createdAt, instance) ->
                if (now - createdAt < REGION_CACHE_TTL_MS) return instance
            }
            return fromContext(context.applicationContext).also { cachedInstance = now to it }
        }

        /** When the region was read and what it was, for [cachedCarrierRegion]. */
        @Volatile
        private var cachedCarrier: Pair<Long, String?>? = null

        /**
         * [carrierRegion], cached the way [cachedFromContext] is. A rule that
         * blocks by country reads this one: the app language can stand in for
         * the country when a number only needs reading, but a phone set to
         * American English isn't always in the US.
         */
        internal fun cachedCarrierRegion(context: Context): String? {
            val now = System.currentTimeMillis()
            cachedCarrier?.let { (readAt, region) ->
                if (now - readAt < REGION_CACHE_TTL_MS) return region
            }
            return carrierRegion(context.applicationContext).also { cachedCarrier = now to it }
        }

        /** When the other SIMs were read and their countries, for [cachedOtherSimRegions]. */
        @Volatile
        private var cachedOtherSims: Pair<Long, List<String>>? = null

        /**
         * The countries of the phone's other SIMs: with two SIMs a call can come
         * in on either, so a rule about calls from home counts both. Empty without
         * the phone permission, which Android wants for the list. Numbers are still
         * read by the default SIM alone.
         */
        internal fun cachedOtherSimRegions(context: Context): List<String> {
            val now = System.currentTimeMillis()
            cachedOtherSims?.let { (readAt, regions) ->
                if (now - readAt < REGION_CACHE_TTL_MS) return regions
            }
            return otherSimRegions(context.applicationContext).also { cachedOtherSims = now to it }
        }

        /** Every country this phone is at home in, the one its numbers are read by first. */
        internal fun cachedHomeRegions(context: Context): List<String> = (listOfNotNull(cachedFromContext(context).homeRegionIso) + cachedOtherSimRegions(context)).distinct()

        internal fun resetCacheForTests() {
            cachedInstance = null
            cachedCarrier = null
            cachedOtherSims = null
        }

        internal fun resolveRegion(context: Context): String? = carrierRegion(context) ?: normalizeRegion(Locale.getDefault().country)

        /** The region the SIM or the mobile network reports, or null when neither does. */
        internal fun carrierRegion(context: Context): String? {
            val telephony = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            // SIM region first: it is the user's home region for interpreting
            // national-format numbers (libphonenumber convention). The network
            // region is the *visited* network while roaming — preferring it
            // would canonicalize a roaming user's national numbers under the
            // wrong country and, worse, bake that into the one-time v12
            // identity migration.
            val candidates =
                listOf(
                    runCatching { telephony?.simCountryIso }.getOrNull(),
                    runCatching { telephony?.networkCountryIso }.getOrNull(),
                )
            return candidates.firstNotNullOfOrNull(::normalizeRegion)
        }

        @SuppressLint("MissingPermission") // Without the permission Android throws, and that reads as no other SIM.
        internal fun otherSimRegions(context: Context): List<String> {
            val sims =
                runCatching { context.getSystemService(SubscriptionManager::class.java)?.activeSubscriptionInfoList }
                    .getOrNull()
                    .orEmpty()
            val default = carrierRegion(context)
            return sims.mapNotNull { normalizeRegion(it.countryIso) }.distinct().filter { it != default }
        }

        private fun normalizeRegion(value: String?): String? =
            value
                ?.trim()
                ?.uppercase(Locale.ROOT)
                ?.takeIf { it.length == 2 && it.all { character -> character in 'A'..'Z' } }

        /**
         * The +1 form of a national-format NANP number on a phone whose home
         * region is in the NANP, or null. [canonicalizePhone] leaves such a
         * number without "+" whenever libphonenumber rejects it (a fictional
         * exchange, an unassigned area code, or one newer than the phone's
         * metadata), while the spam database and prefix list are keyed by
         * E.164. It names one key for every spelling (the outgoing hold's
         * Call anyway pass); lookups use [equivalentForms].
         */
        fun nanpE164Fallback(
            canonical: String,
            homeRegionIso: String?,
        ): String? =
            when {
                normalizeRegion(homeRegionIso) !in NANP_REGIONS -> null
                NANP_NATIONAL.matches(canonical) -> "+1$canonical"
                NANP_WITH_TRUNK_PREFIX.matches(canonical) -> "+$canonical"
                else -> null
            }

        /** Whether bare ten-digit numbers read as North American here: a NANP home region, or none known. */
        fun readsBareDigitsAsNanp(homeRegionIso: String?): Boolean = homeRegionIso == null || normalizeRegion(homeRegionIso) in NANP_REGIONS

        /** The ten national digits of a NANP number on a NANP home region, whichever way it's spelled. */
        private fun nanpNational(
            canonical: String,
            homeRegionIso: String?,
        ): String? =
            when {
                normalizeRegion(homeRegionIso) !in NANP_REGIONS -> null
                NANP_E164.matches(canonical) -> canonical.substring(2)
                NANP_NATIONAL.matches(canonical) -> canonical
                NANP_WITH_TRUNK_PREFIX.matches(canonical) -> canonical.substring(1)
                else -> null
            }

        // Every region that shares country code 1.
        private val NANP_REGIONS =
            setOf("US", "CA", "AG", "AI", "AS", "BB", "BM", "BS", "DM", "DO", "GD", "GU", "JM", "KN", "KY", "LC", "MP", "MS", "PR", "SX", "TC", "TT", "VC", "VG", "VI")
        private val NANP_E164 = Regex("\\+1[2-9][0-9]{9}")
        private val NANP_NATIONAL = Regex("[2-9][0-9]{9}")
        private val NANP_WITH_TRUNK_PREFIX = Regex("1[2-9][0-9]{9}")

        // Country code 7: trunk prefix 8, or the 7 itself without its "+".
        private val TRUNK_EIGHT_REGIONS = setOf("RU", "KZ")
        private val TRUNK_EIGHT_NATIONAL = Regex("[78][2-9][0-9]{9}")
        private val TRUNK_EIGHT_E164 = Regex("\\+7[2-9][0-9]{9}")
    }
}
