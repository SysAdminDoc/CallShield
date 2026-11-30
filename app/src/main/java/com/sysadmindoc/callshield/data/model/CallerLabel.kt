package com.sysadmindoc.callshield.data.model

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * What an imported caller label list says about a number: a [label] ("Acme
 * Pharmacy", "IRS impersonator") and a [category]. It's someone else's
 * description of the number, so it's shown as "Label: X, from list Y" and
 * never as the caller's name.
 *
 * [source] is the list's subscription source, the same one its blocking rows
 * carry in spam_numbers, so turning the list off or removing it takes both.
 * Schema added in DB v24.
 */
@Entity(
    tableName = "caller_labels",
    indices = [
        Index(value = ["source", "number"], unique = true),
        Index(value = ["number"]),
    ],
)
data class CallerLabel(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val number: String,
    val label: String,
    val category: String = CallerLabelCategory.NEUTRAL,
    val source: String,
)

/**
 * The categories a label list can give a number. The spam-type ones also
 * block, like a subscribed blocklist; neutral, business and safe only label.
 */
object CallerLabelCategory {
    const val NEUTRAL = ""
    const val SPAM = "spam"
    const val SCAM = "scam"
    const val TELEMARKETER = "telemarketer"
    const val DEBT_COLLECTOR = "debt_collector"
    const val BUSINESS = "business"
    const val SAFE = "safe"

    private val blocking = setOf(SPAM, SCAM, TELEMARKETER, DEBT_COLLECTOR)

    private val aliases =
        mapOf(
            "spam" to SPAM,
            "robocall" to SPAM,
            "nuisance" to SPAM,
            "junk" to SPAM,
            "scam" to SCAM,
            "fraud" to SCAM,
            "phishing" to SCAM,
            "telemarketer" to TELEMARKETER,
            "telemarketing" to TELEMARKETER,
            "sales" to TELEMARKETER,
            "marketing" to TELEMARKETER,
            "debt_collector" to DEBT_COLLECTOR,
            "debt collector" to DEBT_COLLECTOR,
            "debt-collector" to DEBT_COLLECTOR,
            "debt" to DEBT_COLLECTOR,
            "collections" to DEBT_COLLECTOR,
            "business" to BUSINESS,
            "company" to BUSINESS,
            "service" to BUSINESS,
            "safe" to SAFE,
            "trusted" to SAFE,
            "legit" to SAFE,
            "ok" to SAFE,
            "neutral" to NEUTRAL,
        )

    /** The category [raw] names, or [NEUTRAL] for anything unknown. */
    fun fromRaw(raw: String): String = aliases[raw.trim().lowercase()] ?: NEUTRAL

    /** Whether a number with [category] is blocked as well as labeled. */
    fun blocks(category: String): Boolean = category in blocking

    /** The spam_numbers type a blocking [category] is stored under, matching the call categories. */
    fun spamType(category: String): String =
        when (category) {
            SCAM -> "scam"
            TELEMARKETER -> "telemarketer"
            DEBT_COLLECTOR -> "debt_collector"
            else -> "spam"
        }
}

/** A label to show for a caller, with the name of the list it came from. */
data class CallerLabelMatch(
    val label: String,
    val category: String,
    val listName: String,
)
