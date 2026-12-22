package com.sysadmindoc.callshield.data

import androidx.annotation.StringRes
import com.sysadmindoc.callshield.R

/** The strong vibration's rhythm (#53). The settings store the [id]; StrongVibration holds the timings. */
enum class VibrationPattern(
    val id: String,
    @param:StringRes val label: Int,
) {
    LONG_PULSES("long", R.string.settings_senior_vibration_long),
    QUICK_TAPS("quick", R.string.settings_senior_vibration_quick),
    SOS("sos", R.string.settings_senior_vibration_sos),
    ;

    companion object {
        fun of(id: String?): VibrationPattern = entries.firstOrNull { it.id == id } ?: LONG_PULSES
    }
}
