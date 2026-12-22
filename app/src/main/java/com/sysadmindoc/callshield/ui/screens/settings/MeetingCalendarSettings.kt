package com.sysadmindoc.callshield.ui.screens.settings

import android.Manifest
import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Event
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.CalendarMeetings
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.rememberPermissionRequest

internal const val MEETING_CALENDAR_TAG = "meeting_mode_calendar_toggle"

/** Meeting mode's "During calendar events" switch: [on] only while it's saved and Android lets CallShield read the calendar. */
internal class MeetingCalendar(
    val on: Boolean = false,
    @param:StringRes val note: Int? = null,
    val onChange: (Boolean) -> Unit = {},
)

/**
 * Turning the switch on asks for calendar access right there, and it's saved
 * only once Android grants it. Refused, it stays off and says why; when Android
 * won't ask again, the request's own hint opens App info, and access given
 * there finishes turning it on.
 */
@Composable
internal fun rememberMeetingCalendar(viewModel: MainViewModel): MeetingCalendar {
    val context = LocalContext.current
    val saved by viewModel.meetingModeCalendar.collectAsStateWithLifecycle()
    var allowed by remember { mutableStateOf(CalendarMeetings.canRead(context)) }
    var refused by rememberSaveable { mutableStateOf(false) }
    val request =
        rememberPermissionRequest(R.string.settings_meeting_mode_calendar_in_app_info) { grants ->
            allowed = grants[Manifest.permission.READ_CALENDAR] == true
            refused = !allowed
            if (allowed) viewModel.setMeetingModeCalendar(true)
        }
    LifecycleResumeEffect(context) {
        allowed = CalendarMeetings.canRead(context)
        if (allowed && refused) {
            refused = false
            viewModel.setMeetingModeCalendar(true)
        }
        onPauseOrDispose { }
    }
    return MeetingCalendar(
        on = saved && allowed,
        note =
            when {
                allowed -> null
                saved -> R.string.settings_meeting_mode_calendar_access_off
                refused -> R.string.settings_meeting_mode_calendar_refused
                else -> null
            },
        onChange = { enable ->
            when {
                !enable -> viewModel.setMeetingModeCalendar(false)
                CalendarMeetings.canRead(context) -> viewModel.setMeetingModeCalendar(true)
                else -> request(listOf(Manifest.permission.READ_CALENDAR))
            }
        },
    )
}

@Composable
internal fun MeetingCalendarToggle(calendar: MeetingCalendar) {
    SettingsToggle(
        stringResource(R.string.settings_meeting_mode_calendar),
        stringResource(R.string.settings_meeting_mode_calendar_desc),
        Icons.Default.Event,
        calendar.on,
        toggleTag = MEETING_CALENDAR_TAG,
        note = calendar.note?.let { stringResource(it) },
        onCheckedChange = calendar.onChange,
    )
}
