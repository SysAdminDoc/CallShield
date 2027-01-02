package com.sysadmindoc.callshield.data

import android.content.res.Resources
import androidx.annotation.StringRes
import com.sysadmindoc.callshield.R

/**
 * Why a subscribed list kept its previous copy. It's saved as a code such as
 * "problem/http/404" rather than a sentence, so the list's row reads in the
 * language the app is in when it's looked at, not when the refresh failed.
 */
internal enum class ListRefreshProblem(
    private val code: String,
    @param:StringRes private val sentence: Int,
    /** How many numbers the sentence has room for. */
    private val numbers: Int = 0,
) {
    HTTP("http", R.string.external_blocklist_refresh_http, numbers = 1),
    TOO_LARGE("too_large", R.string.external_blocklist_refresh_too_large),
    TOO_MANY_ROWS("too_many_rows", R.string.external_blocklist_refresh_too_many_rows),
    LABELS_TOO_LARGE("labels_too_large", R.string.caller_label_list_refresh_too_large, numbers = 1),
    UNREADABLE("unreadable", R.string.external_blocklist_refresh_unreadable),
    CERTIFICATE("certificate", R.string.external_blocklist_refresh_certificate),
    HELD("held", R.string.external_blocklist_refresh_held, numbers = 2),
    HELD_GROWTH("held_growth", R.string.external_blocklist_refresh_held_growth, numbers = 2),
    FAILED("failed", R.string.external_blocklist_refresh_failed),
    ;

    /** What to save for it, with the [values] its sentence names. */
    fun saved(vararg values: Int): String {
        require(values.size == numbers) { "$name takes $numbers numbers" }
        return (listOf(PREFIX, code) + values.map(Int::toString)).joinToString(SEPARATOR)
    }

    companion object {
        private const val PREFIX = "problem"
        private const val SEPARATOR = "/"

        /** The sentence for what [saved] returned. Versions before this saved the sentence itself, which is returned as it is. */
        fun text(
            resources: Resources,
            saved: String,
        ): String {
            val parts = saved.split(SEPARATOR)
            if (parts.first() != PREFIX) return saved
            val values = parts.drop(2).mapNotNull(String::toIntOrNull)
            val problem = entries.firstOrNull { it.code == parts.getOrNull(1) && it.numbers == values.size } ?: FAILED
            return when (problem.numbers) {
                0 -> resources.getString(problem.sentence)
                1 -> resources.getString(problem.sentence, values[0])
                else -> resources.getString(problem.sentence, values[0], values[1])
            }
        }
    }
}
