package com.sysadmindoc.callshield.data

import com.sysadmindoc.callshield.util.filterAsciiDigits
import com.sysadmindoc.callshield.util.isAsciiDigit
import java.util.Locale

/**
 * Which calls come from another country, for the "Block international calls"
 * switch. A number is read the way the region rules read it: one in national
 * form is from home, and one with a "+" or an international prefix is from the
 * country its calling code belongs to.
 *
 * North America shares +1, so there the area code decides. The US with its
 * territories and Canada count as one home; Jamaica or the Dominican Republic
 * is abroad for them, and they are abroad for Jamaica. A +1 code with no place
 * behind it (toll-free, non-geographic, not listed) is home on any +1 phone.
 * Elsewhere, regions that share a calling code (+44 for the UK and Jersey, +7
 * for Russia and Kazakhstan) are one home.
 */
internal object InternationalCalls {
    /** A call from abroad: its number as calling code and digits, and its country when the number says which. */
    data class Abroad(
        val digits: String,
        val countryIso: String?,
    )

    /**
     * [number]'s country when it isn't [homeRegionIso]'s, or null for a call
     * from home. Null as well when home isn't known, or when the number can't
     * be read (a hidden caller, a prefix that leads nowhere).
     */
    fun abroad(
        number: String,
        homeRegionIso: String?,
    ): Abroad? {
        val home = homeRegionIso?.uppercase(Locale.ROOT) ?: return null
        val homeCode = RegionCallingCodes.forRegion(home) ?: return null
        val digits = internationalDigits(number, home) ?: return null
        val code = RegionCallingCodes.callingCodeOf(digits)
        return when {
            code == NANP_CODE -> northAmerican(digits, home.takeIf { homeCode == NANP_CODE })
            code == homeCode -> null
            else -> Abroad(digits, code?.let { countryOf(it, digits) })
        }
    }

    /** Whether [call] comes from one of the [allowed] countries (see [normalizeAllowed]). */
    fun isAllowed(
        call: Abroad,
        allowed: Set<String>,
    ): Boolean =
        normalizeAllowed(allowed).any { entry ->
            if (entry == NANP_ENTRY) {
                call.digits.startsWith(NANP_CODE) && (call.countryIso == null || homeOf(call.countryIso) == US)
            } else {
                "+${call.digits}".startsWith(entry)
            }
        }

    /**
     * The countries in [entries] as calling codes: `+44`, or `+1` and an area
     * code for a Caribbean country that shares +1. Two-letter codes are left
     * out, since the region rules read those as US states and Canadian
     * provinces, and so is a code no country has. A bare `+1` is the US and
     * Canada, `+7` is Russia and Kazakhstan, and `+77` is Kazakhstan alone.
     */
    fun normalizeAllowed(entries: Iterable<String>): Set<String> =
        entries
            .mapNotNull(::normalizeEntry)
            .distinct()
            .take(RegionRules.MAX_ALLOWED_REGIONS)
            .toCollection(linkedSetOf())

    private fun normalizeEntry(entry: String): String? {
        val typed = entry.trim()
        val code = if (typed.isNotEmpty() && typed.all { it.isAsciiDigit() }) "+$typed" else typed
        val entered = if (code == NANP_ENTRY || code == KZ_ENTRY) code else RegionRules.normalizeDialingCode(code)
        return entered?.takeIf { countriesOf(it).isNotEmpty() }
    }

    /** What the person typed, split into countries and the parts that name none. */
    data class Typed(
        val allowed: Set<String>,
        val unknown: List<String>,
    )

    fun parse(raw: String): Typed {
        val (known, unknown) =
            RegionRules
                .splitRegionCodes(raw)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .partition { normalizeEntry(it) != null }
        return Typed(normalizeAllowed(known), unknown)
    }

    /** The [allowed] countries' names in [locale], each once. */
    fun countryNames(
        allowed: Set<String>,
        locale: Locale,
    ): List<String> =
        normalizeAllowed(allowed)
            .flatMap(::countriesOf)
            .distinct()
            .map { CallerCountry.displayName(it, locale) }

    private fun countriesOf(entry: String): List<String> {
        if (entry == NANP_ENTRY) return listOf(US, CANADA)
        if (entry == RU_KZ_ENTRY) return listOf(RUSSIA, KAZAKHSTAN)
        val digits = entry.substring(1)
        val country =
            when {
                // An area code entry has no line behind it, so a made-up one completes the number.
                digits.startsWith(NANP_CODE) -> CallerCountry.northAmericanCountry(digits + SAMPLE_LINE)

                digits == KZ_PREFIX -> KAZAKHSTAN

                else -> RegionCallingCodes.mainRegionFor(digits)
            }
        return listOfNotNull(country)
    }

    /** The digits after the "+" or the international prefix, or null for a national or unreadable number. */
    private fun internationalDigits(
        number: String,
        home: String,
    ): String? {
        val digits = filterAsciiDigits(number)
        val international =
            if (number.trimStart().startsWith("+")) {
                digits
            } else {
                (RegionCallingCodes.readBareNumber(digits, home) as? RegionCallingCodes.BareNumber.International)?.digits
            }
        // A calling code never starts with 0.
        return international?.takeIf { it.isNotEmpty() && it[0] != '0' }
    }

    /** [nanpHome] is the phone's home when it is in +1 too. */
    private fun northAmerican(
        digits: String,
        nanpHome: String?,
    ): Abroad? {
        val country = CallerCountry.northAmericanCountry(digits)
        val home = nanpHome ?: return Abroad(digits, country)
        return if (country == null || homeOf(country) == homeOf(home)) null else Abroad(digits, country)
    }

    private fun countryOf(
        code: String,
        digits: String,
    ): String? = if (digits.startsWith(KZ_PREFIX)) KAZAKHSTAN else RegionCallingCodes.mainRegionFor(code)

    private fun homeOf(iso: String): String = if (iso == CANADA || iso in CallerCountry.US_TERRITORIES) US else iso

    private const val NANP_CODE = "1"
    private const val NANP_ENTRY = "+1"

    /** Russia and Kazakhstan share +7; Kazakhstan's numbers go on with another 7. */
    private const val KZ_PREFIX = "77"
    private const val KZ_ENTRY = "+77"
    private const val RU_KZ_ENTRY = "+7"
    private const val KAZAKHSTAN = "KZ"
    private const val RUSSIA = "RU"
    private const val US = "US"
    private const val CANADA = "CA"
    private const val SAMPLE_LINE = "2345678"
}
