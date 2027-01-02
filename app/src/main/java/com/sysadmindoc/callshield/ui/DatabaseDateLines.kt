package com.sysadmindoc.callshield.ui

import android.text.format.DateFormat
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.CatYellow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Older than this, the list gets a line of its own saying so. */
private const val OLD_DATA_DAYS = 14L

/** From here on a day without its year could be either of two. */
private const val NEEDS_YEAR_DAYS = 180L
private const val ISO_DAY_LENGTH = 10

/**
 * The day the spam data was made, apart from when this phone last checked for
 * newer data. When the data itself stops coming, no sync can help, so the line
 * says that and offers no button. Nothing shows without a date.
 */
@Composable
internal fun DatabaseDateLines(
    databaseUpdated: String,
    now: Long,
) {
    val day = databaseDay(databaseUpdated) ?: return
    val age = ChronoUnit.DAYS.between(day, Instant.ofEpochMilli(now).atZone(ZoneId.systemDefault()).toLocalDate())
    val shown = localizedDay(day, withYear = age >= NEEDS_YEAR_DAYS)
    Text(
        stringResource(R.string.dashboard_data_from, shown),
        style = MaterialTheme.typography.bodyMedium,
        color = CatSubtext,
    )
    if (age > OLD_DATA_DAYS) {
        Text(
            stringResource(R.string.dashboard_data_old),
            style = MaterialTheme.typography.bodyMedium,
            color = CatYellow,
        )
    }
}

/** [day] the way the phone's language writes a short date. */
internal fun localizedDay(
    day: LocalDate,
    withYear: Boolean,
): String {
    val locale = Locale.getDefault()
    val skeleton = if (withYear) "yMMMd" else "MMMd"
    return DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale).format(day)
}

private fun databaseDay(updated: String): LocalDate? =
    try {
        LocalDate.parse(updated.take(ISO_DAY_LENGTH))
    } catch (_: DateTimeParseException) {
        null
    }
