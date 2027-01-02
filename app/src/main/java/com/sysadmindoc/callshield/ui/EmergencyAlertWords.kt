package com.sysadmindoc.callshield.ui

import android.content.Context
import android.text.format.DateUtils
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.EmergencyAlertLog
import com.sysadmindoc.callshield.data.EmergencyAlertLog.Level
import com.sysadmindoc.callshield.data.EmergencyAlertText.Danger

/** Home's card and the notification say the same thing. */
internal data class EmergencyAlertWords(
    val title: String,
    val body: String,
    /** The other alerts that are on or not confirmed over. */
    val others: String?,
    /** The text itself, so the reader can see which place it names. */
    val quote: String?,
)

internal fun emergencyAlertWords(
    context: Context,
    view: EmergencyAlertLog.View,
): EmergencyAlertWords {
    val alert = view.alert
    if (alert == null || view.level == Level.NONE) {
        return EmergencyAlertWords(context.getString(R.string.emergency_alert_none), context.getString(R.string.emergency_alert_none_body), null, null)
    }
    val name = context.getString(alert.danger.label())
    val time = alertTime(context, alert.seen.wall)
    val (title, body) =
        when (view.level) {
            Level.CALLED_OFF -> context.getString(R.string.emergency_alert_called_off, name) to context.getString(R.string.emergency_alert_called_off_body, time)
            Level.NOT_CONFIRMED -> context.getString(R.string.emergency_alert_not_confirmed, name) to context.getString(R.string.emergency_alert_not_confirmed_body, time)
            else -> name to context.getString(R.string.emergency_alert_on_body, time)
        }
    return EmergencyAlertWords(
        title = title,
        body = body,
        others = view.others.takeIf { it.isNotEmpty() }?.let { others -> context.getString(R.string.emergency_alert_others, others.joinToString { context.getString(it.label()) }) },
        quote = "${alert.shownSender}: ${alert.text}",
    )
}

private fun Danger.label(): Int =
    when (this) {
        Danger.MISSILE -> R.string.emergency_alert_missile
        Danger.AIR_RAID -> R.string.emergency_alert_air_raid
        Danger.AIRCRAFT -> R.string.emergency_alert_aircraft
        Danger.DRONE_STRIKE -> R.string.emergency_alert_drone_strike
        Danger.DRONE -> R.string.emergency_alert_drone
    }

/** The time alone today, with the date for one from yesterday. */
private fun alertTime(
    context: Context,
    at: Long,
): String {
    val date = if (DateUtils.isToday(at)) 0 else DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH
    return DateUtils.formatDateTime(context, at, DateUtils.FORMAT_SHOW_TIME or date)
}
