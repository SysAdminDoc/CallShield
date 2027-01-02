package com.sysadmindoc.callshield.data

import androidx.datastore.preferences.core.Preferences
import com.sysadmindoc.callshield.R

/**
 * A number series a telecom regulator set aside, each behind its own setting.
 * A range either blocks (sales-call ranges) or rings through (a protected
 * series). Each is opt-in, except that two kinds start on for a phone in the
 * range's country: a series the regulator bars call apps from flagging, and a
 * code the regulator set aside for telemarketing (Brazil's 0303, Chile's 809,
 * Peru's 500, Italy's 0844). A person can still turn either off.
 *
 * India is a case of its own: TRAI bars call apps from blocking or flagging
 * 140, 1600 and 1601 calls by themselves (its section 34A direction), while a
 * person may still block what they like. [ringsPastAutomatic] is that rule.
 *
 * Matched in E.164 form and in the national form a caller ID keeps when
 * Android can't put it in E.164, which happens for a range newer than the
 * phone's numbering data (Spain's 400 range dates from 2026, and
 * libphonenumber has no Italian 0843 or 0844). E.164 drops a national trunk
 * 0, so Brazil's 0303 is +55 303, but Italy's leading 0 isn't a trunk prefix
 * and stays: +39 0844. The national
 * form only means that country when the phone's home region is that
 * country: on a US phone a malformed caller ID shaped like 1600xxxxxx is
 * not an Indian bank. A phone with two SIMs is at home in both countries.
 */
enum class RegulatoryPrefix(
    val key: Preferences.Key<Boolean>,
    val allows: Boolean,
    /** ISO region whose national numbering the national form belongs to. */
    val regionIso: String,
    val e164Prefix: String,
    val nationalPrefix: String,
    val nationalLength: Int,
    /** The range's name, shown with the decision as the range that matched. */
    val descriptionRes: Int,
    val titleRes: Int,
    val summaryRes: Int,
    /** On for a phone whose home region is [regionIso] until the person sets it. */
    val onByDefaultAtHome: Boolean = false,
) {
    SPAIN_400(
        key = SpamRepository.KEY_REG_SPAIN_400,
        allows = false,
        regionIso = "ES",
        e164Prefix = "+34400",
        nationalPrefix = "400",
        nationalLength = 9,
        descriptionRes = R.string.reg_prefix_spain_400_match,
        titleRes = R.string.reg_prefix_spain_400,
        summaryRes = R.string.reg_prefix_spain_400_desc,
    ),
    INDIA_140(
        key = SpamRepository.KEY_REG_INDIA_140,
        allows = false,
        regionIso = "IN",
        e164Prefix = "+91140",
        nationalPrefix = "140",
        nationalLength = 10,
        descriptionRes = R.string.reg_prefix_india_140_match,
        titleRes = R.string.reg_prefix_india_140,
        summaryRes = R.string.reg_prefix_india_140_desc,
        // Never on by itself: blocking 140 has to be the person's own choice.
    ),
    BRAZIL_0303(
        key = SpamRepository.KEY_REG_BRAZIL_0303,
        allows = false,
        regionIso = "BR",
        e164Prefix = "+55303",
        nationalPrefix = "0303",
        nationalLength = 11,
        descriptionRes = R.string.reg_prefix_brazil_0303_match,
        titleRes = R.string.reg_prefix_brazil_0303,
        summaryRes = R.string.reg_prefix_brazil_0303_desc,
        // Many telemarketing calls in Brazil use 0303, the code ANATEL
        // assigned to them, and few found the switch (#52). Debt collection
        // isn't required to use it, and callers that sign their calls
        // ("Origem Verificada") are exempt.
        onByDefaultAtHome = true,
    ),
    CHILE_809(
        key = SpamRepository.KEY_REG_CHILE_809,
        allows = false,
        regionIso = "CL",
        e164Prefix = "+56809",
        nationalPrefix = "809",
        // Nine digits in Android's own numbering data. +1 809 is the
        // Dominican Republic: ten digits, and never this.
        nationalLength = 9,
        descriptionRes = R.string.reg_prefix_chile_809_match,
        titleRes = R.string.reg_prefix_chile_809,
        summaryRes = R.string.reg_prefix_chile_809_desc,
        // Subtel keeps 809 for mass calls nobody asked for. 600 is for a
        // service the person has and 702 for public bodies, so those ring:
        // https://www.subtel.gob.cl/prefijos-unicos/
        onByDefaultAtHome = true,
    ),
    PERU_500(
        key = SpamRepository.KEY_REG_PERU_500,
        allows = false,
        regionIso = "PE",
        e164Prefix = "+51500",
        nationalPrefix = "500",
        nationalLength = 9,
        descriptionRes = R.string.reg_prefix_peru_500_match,
        titleRes = R.string.reg_prefix_peru_500,
        summaryRes = R.string.reg_prefix_peru_500_desc,
        // Decreto Supremo 018-2026-MTC (September 15, 2026): 500 XXX XXX is
        // for commercial calls and texts alone, and companies have 180 days
        // to move to it.
        onByDefaultAtHome = true,
    ),
    ITALY_0844(
        key = SpamRepository.KEY_REG_ITALY_0844,
        allows = false,
        regionIso = "IT",
        e164Prefix = "+390844",
        nationalPrefix = "0844",
        nationalLength = 10,
        descriptionRes = R.string.reg_prefix_italy_0844_match,
        titleRes = R.string.reg_prefix_italy_0844,
        summaryRes = R.string.reg_prefix_italy_0844_desc,
        // AGCOM's delibera 156/18/CIR reserves the dummy district 0844,
        // valid nationwide, for market research, advertising, sales and
        // commercial calls (#61): https://www.agcom.it/provvedimenti/delibera-156-18-cir
        onByDefaultAtHome = true,
    ),
    ITALY_0843(
        key = SpamRepository.KEY_REG_ITALY_0843,
        allows = false,
        regionIso = "IT",
        e164Prefix = "+390843",
        nationalPrefix = "0843",
        nationalLength = 10,
        descriptionRes = R.string.reg_prefix_italy_0843_match,
        titleRes = R.string.reg_prefix_italy_0843,
        summaryRes = R.string.reg_prefix_italy_0843_desc,
        // The same delibera's code for statistical surveys, some of them
        // official statistics, so it stays opt-in.
    ),
    INDIA_1600(
        key = SpamRepository.KEY_REG_INDIA_1600_ALLOW,
        allows = true,
        regionIso = "IN",
        e164Prefix = "+911600",
        nationalPrefix = "1600",
        nationalLength = 10,
        descriptionRes = R.string.reg_prefix_india_1600_allow_match,
        titleRes = R.string.reg_prefix_india_1600_allow,
        summaryRes = R.string.reg_prefix_india_1600_allow_desc,
        onByDefaultAtHome = true,
    ),
    INDIA_1601(
        key = SpamRepository.KEY_REG_INDIA_1601_ALLOW,
        allows = true,
        regionIso = "IN",
        e164Prefix = "+911601",
        nationalPrefix = "1601",
        nationalLength = 10,
        descriptionRes = R.string.reg_prefix_india_1601_allow_match,
        titleRes = R.string.reg_prefix_india_1601_allow,
        summaryRes = R.string.reg_prefix_india_1601_allow_desc,
        onByDefaultAtHome = true,
    ),
    ;

    /** The person's own setting, or else the range's default for this phone. */
    fun isOn(
        prefs: Preferences,
        homeRegions: () -> Collection<String?>,
    ): Boolean = prefs[key] ?: (onByDefaultAtHome && regionIso in homeRegions())

    /** [homeRegions] is read only for a number in national form. */
    fun matches(
        number: String,
        homeRegions: () -> Collection<String?>,
    ): Boolean {
        // Indian networks also deliver the national form with the trunk 0 in front.
        val national = if (regionIso == INDIA) number.removePrefix("0") else number
        return number.startsWith(e164Prefix) ||
            (
                !number.startsWith("+") &&
                    national.length == nationalLength &&
                    national.startsWith(nationalPrefix) &&
                    regionIso in homeRegions()
            )
    }

    companion object {
        private const val INDIA = "IN"

        /** The enabled range of the given kind that [number] falls in, if any. */
        fun enabledMatch(
            prefs: Preferences,
            number: String,
            allows: Boolean,
            homeRegions: () -> Collection<String?>,
        ): RegulatoryPrefix? =
            entries.firstOrNull {
                it.allows == allows && it.isOn(prefs, homeRegions) && it.matches(number, homeRegions)
            }

        /**
         * The series [number] is in when nothing automatic may stop it: a
         * protected series that's on, or for a call on an Indian phone, 140.
         * The 140 switch doesn't change that. It adds the person's own block,
         * which comes first in the checker order.
         */
        fun ringsPastAutomatic(
            prefs: Preferences,
            number: String,
            isCall: Boolean,
            homeRegions: () -> Collection<String?>,
        ): RegulatoryPrefix? =
            enabledMatch(prefs, number, allows = true, homeRegions)
                ?: INDIA_140.takeIf { isCall && it.regionIso in homeRegions() && it.matches(number, homeRegions) }
    }
}
