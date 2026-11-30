package com.sysadmindoc.callshield.data

import android.content.Context
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.model.CallerLabelCategory
import com.sysadmindoc.callshield.data.model.CallerLabelMatch

/** How a caller label list's label for a number reads on screen. */
internal object CallerLabelText {
    /** The label the list gave, or its category's name when the row had only a category. */
    fun shown(
        context: Context,
        match: CallerLabelMatch,
    ): String = match.label.ifBlank { categoryName(context, match.category).orEmpty() }

    /** "Label: X, from list Y", or null when there's nothing to show. */
    fun line(
        context: Context,
        match: CallerLabelMatch?,
    ): String? {
        val label = match?.let { shown(context, it) }.orEmpty()
        if (label.isBlank()) return null
        return context.getString(R.string.caller_label_line, label, match?.listName.orEmpty())
    }

    fun categoryName(
        context: Context,
        category: String,
    ): String? =
        when (category) {
            CallerLabelCategory.SPAM -> R.string.caller_label_category_spam
            CallerLabelCategory.SCAM -> R.string.call_category_scam
            CallerLabelCategory.TELEMARKETER -> R.string.call_category_telemarketer
            CallerLabelCategory.DEBT_COLLECTOR -> R.string.call_category_debt_collector
            CallerLabelCategory.BUSINESS -> R.string.call_category_business
            CallerLabelCategory.SAFE -> R.string.caller_label_category_safe
            else -> null
        }?.let(context::getString)
}
