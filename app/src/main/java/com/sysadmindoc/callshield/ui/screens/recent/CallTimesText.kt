package com.sysadmindoc.callshield.ui.screens.recent

import android.content.res.Resources
import com.sysadmindoc.callshield.R

/** One time on a Recent row, as shown ("Rang 4s") and as TalkBack says it ("Rang for 4 seconds"). */
internal data class CallTimeText(
    val shown: String,
    val spoken: String,
)

/**
 * How long a call rang and how long it was connected, in that order. The ring
 * time is left out when CallShield didn't see the call, and the talk time when
 * nobody picked up.
 */
internal fun recentCallTimes(
    resources: Resources,
    ringSeconds: Int?,
    talkSeconds: Int,
): List<CallTimeText> =
    buildList {
        if (ringSeconds != null && ringSeconds > 0) {
            add(
                CallTimeText(
                    resources.getString(R.string.recent_ring_time, shortCallDuration(resources, ringSeconds)),
                    resources.getString(R.string.recent_ring_time_spoken, spokenCallDuration(resources, ringSeconds)),
                ),
            )
        }
        if (talkSeconds > 0) {
            add(
                CallTimeText(
                    resources.getString(R.string.recent_talk_time, shortCallDuration(resources, talkSeconds)),
                    resources.getString(R.string.recent_talk_time_spoken, spokenCallDuration(resources, talkSeconds)),
                ),
            )
        }
    }

/** "45s" under a minute, "2m 5s" from there on. */
internal fun shortCallDuration(
    resources: Resources,
    seconds: Int,
): String =
    if (seconds < 60) {
        resources.getString(R.string.recent_duration, seconds)
    } else {
        resources.getString(R.string.recent_duration_minutes, seconds / 60, seconds % 60)
    }

/** "45 seconds", "2 minutes" or "2 minutes and 5 seconds". */
internal fun spokenCallDuration(
    resources: Resources,
    seconds: Int,
): String {
    val minutes = seconds / 60
    val rest = seconds % 60
    val minutesText = resources.getQuantityString(R.plurals.recent_duration_spoken_minutes, minutes, minutes)
    val secondsText = resources.getQuantityString(R.plurals.recent_duration_spoken_seconds, rest, rest)
    return when {
        minutes == 0 -> secondsText
        rest == 0 -> minutesText
        else -> resources.getString(R.string.recent_duration_spoken, minutesText, secondsText)
    }
}
