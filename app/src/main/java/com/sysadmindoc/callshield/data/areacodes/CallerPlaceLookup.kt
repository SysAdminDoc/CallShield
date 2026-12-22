package com.sysadmindoc.callshield.data.areacodes

import android.content.Context
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer

/**
 * The place and original carrier screens show for a number: the bundled
 * geocoder data ([NumberGeodata]) for any country, with the North American
 * area code table ([AreaCodeLookup]) kept for +1 unless the geocoder names a
 * city inside the area code, and the register's region
 * ([RussianMobileRegions]) for a Russian mobile number the geocoder places
 * only in the country. Reads the disk, so call it off the main thread, and
 * never from call screening.
 */
object CallerPlaceLookup {
    fun describe(
        context: Context,
        number: String,
        language: String,
    ): NumberPlace? {
        val canonicalizer = PhoneIdentityCanonicalizer.cachedFromContext(context)
        return describe(
            NumberGeodata.get(context),
            canonicalizer.canonicalizePhone(number),
            canonicalizer.homeRegionIso,
            language,
            RussianMobileRegions.get(context),
        )
    }

    internal fun describe(
        geodata: NumberGeodata,
        canonical: String,
        homeRegionIso: String?,
        language: String,
        mobileRegions: RussianMobileRegions? = null,
    ): NumberPlace? {
        val areaCode = AreaCodeLookup.lookup(canonical, homeRegionIso)
        // A number left without a + didn't read as a real line in the home
        // region; only the area code table may still know it.
        if (!canonical.startsWith("+")) return areaCode?.let { NumberPlace(it, null) }
        val found = geodata.lookup(canonical, language)
        if (found?.place == null) {
            // Only +7 9xx numbers have a register region; the call is free for anything else.
            mobileRegions?.region(canonical)?.let { return NumberPlace(it, found?.carrier, RUSSIAN_NATIONAL_DIGITS) }
        }
        if (areaCode == null) return found
        // The geocoder names most +1 area codes, and some longer prefixes, by
        // state or province alone ("California"). Only a "City, ST" name for a
        // prefix past the area code says more than the table does.
        val city = found?.takeIf { it.placeDigits > NANP_AREA_CODE_DIGITS && it.place?.contains(", ") == true }
        return NumberPlace(city?.place ?: areaCode, found?.carrier, city?.placeDigits ?: NANP_AREA_CODE_DIGITS)
    }

    private const val NANP_AREA_CODE_DIGITS = 3

    // The register lists whole numbers, so its region holds for all ten national digits.
    private const val RUSSIAN_NATIONAL_DIGITS = 10
}
