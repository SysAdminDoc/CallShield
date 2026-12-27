package com.sysadmindoc.callshield.data.remote

private val SKIP_CALLS_VERDICT = Regex(""""is_spam"\s*:\s*(true|false)""")
private val SKIP_CALLS_DESCRIPTION = Regex(""""status_description"\s*:\s*"([^"]*)"""")

/**
 * SkipCalls answers `{"number":"…","is_spam":true,"status_code":110,"status_description":"scam"}`
 * (shape checked 2026-09-21).
 *
 * The `is_spam` field is the marker that this is a lookup result at all. A body
 * without it (a parking page, a login wall, an error page served with 200) is
 * UNAVAILABLE, never CLEAN: reading "no match found" as "clean" is how a dead
 * source kept telling people their callers were safe.
 */
internal fun parseSkipCallsBody(body: String): ExternalLookup.SourceResult {
    if (body.isMalformedJsonObject()) {
        return ExternalLookup.SourceResult("SkipCalls", isSpam = false, status = RemoteLookupStatus.PARSE_ERROR)
    }
    val verdict =
        SKIP_CALLS_VERDICT.find(body)?.groupValues?.get(1)
            ?: return ExternalLookup.SourceResult("SkipCalls", isSpam = false, status = RemoteLookupStatus.UNAVAILABLE)
    if (verdict == "false") {
        return ExternalLookup.SourceResult("SkipCalls", isSpam = false, status = RemoteLookupStatus.CLEAN)
    }
    val description =
        SKIP_CALLS_DESCRIPTION
            .find(body)
            ?.groupValues
            ?.get(1)
            ?.trim()
            ?.lowercase()
    // SkipCalls also sets is_spam for "unknown" on legitimate support numbers.
    val category =
        SpamLookupCategory.entries.firstOrNull { it.name.lowercase() == description }
            ?: return ExternalLookup.SourceResult("SkipCalls", isSpam = false, status = RemoteLookupStatus.UNCATEGORIZED)
    // SkipCalls gives a verdict and a category, never a count. Reporting one
    // report would put a made-up "1 report" on the overlay and detail page.
    return ExternalLookup.SourceResult(
        source = "SkipCalls",
        isSpam = true,
        reports = 0,
        category = category,
        status = RemoteLookupStatus.FOUND,
    )
}

private val PHONEBLOCK_VOTES = Regex(""""votes"\s*:\s*(\d+)""")
private val PHONEBLOCK_CONFIDENCE = Regex(""""spamConfidence"\s*:\s*(\d+)""")
private val PHONEBLOCK_WHITELISTED = Regex(""""whiteListed"\s*:\s*true""")
private val PHONEBLOCK_RATING = Regex(""""rating"\s*:\s*"([A-Z_]+)"""")

/** Votes a number needs before PhoneBlock's answer flags it, when it gives no confidence. */
private const val PHONEBLOCK_MIN_VOTES = 4

/** PhoneBlock's confidence (0 to 100) that a number is spam, from which its answer flags it. */
private const val PHONEBLOCK_MIN_CONFIDENCE = 50

/**
 * PhoneBlock answers `{"phone":"+49…","votes":70,"rating":"C_PING",
 * "whiteListed":false,…,"spamConfidence":94}` (API 1.7.0, checked 2026-12-27).
 *
 * `votes` marks a lookup result, as `is_spam` does for SkipCalls: a body
 * without it is UNAVAILABLE, never CLEAN. A number on PhoneBlock's allow list,
 * or rated legitimate, is clean whatever its votes, as PhoneBlock asks of
 * every client. Otherwise it's flagged when PhoneBlock's confidence reaches
 * half, which weighs the votes against the "legitimate" ones, or, from an
 * older server without it, at four votes. The votes count as reports only
 * for a flagged number, so a disputed one can't tip the three-report rule.
 */
internal fun parsePhoneBlockBody(body: String): ExternalLookup.SourceResult {
    val source = ExternalLookup.PHONEBLOCK
    if (body.isMalformedJsonObject()) {
        return ExternalLookup.SourceResult(source, isSpam = false, status = RemoteLookupStatus.PARSE_ERROR)
    }
    val votes =
        PHONEBLOCK_VOTES.firstNumber(body)
            ?: return ExternalLookup.SourceResult(source, isSpam = false, status = RemoteLookupStatus.UNAVAILABLE)
    val rating = PHONEBLOCK_RATING.find(body)?.groupValues?.get(1)
    val confidence = PHONEBLOCK_CONFIDENCE.firstNumber(body)
    val flagged =
        !PHONEBLOCK_WHITELISTED.containsMatchIn(body) &&
            rating != "A_LEGITIMATE" &&
            if (confidence != null) confidence >= PHONEBLOCK_MIN_CONFIDENCE else votes >= PHONEBLOCK_MIN_VOTES
    if (!flagged) return ExternalLookup.SourceResult(source, isSpam = false, status = RemoteLookupStatus.CLEAN)
    return ExternalLookup.SourceResult(
        source = source,
        isSpam = true,
        reports = votes,
        category = phoneBlockCategory(rating),
        status = RemoteLookupStatus.FOUND,
    )
}

private fun Regex.firstNumber(body: String): Int? = find(body)?.groupValues?.get(1)?.toIntOrNull()

/** PhoneBlock's ratings in the words the app already has; a missed call or an unknown rating has none. */
private fun phoneBlockCategory(rating: String?): SpamLookupCategory? =
    when (rating) {
        "G_FRAUD" -> SpamLookupCategory.FRAUD
        "C_PING", "F_GAMBLE" -> SpamLookupCategory.SCAM
        "D_POLL", "E_ADVERTISING" -> SpamLookupCategory.TELEMARKETER
        else -> null
    }

/**
 * The SkipCalls categories that flag a number. The screen words each one in
 * the app's language, so the parser keeps the category and no English text.
 */
enum class SpamLookupCategory {
    SCAM,
    ROBOCALL,
    TELEMARKETER,
    FRAUD,
}

internal fun String.isMalformedJsonObject(): Boolean {
    val trimmed = trim()
    return trimmed.startsWith("{") && !trimmed.endsWith("}")
}
