package com.sysadmindoc.callshield.util

import android.os.Build

/**
 * A carrier's STIR/SHAKEN verdict reaches apps as the caller number
 * verification status on a call, which Android added in 11 (API 30). Below
 * that no call carries one, so neither STIR/SHAKEN setting can do anything
 * and nothing should say caller ID verification is working.
 */
internal object CallerVerification {
    fun supported(sdkInt: Int = Build.VERSION.SDK_INT): Boolean = sdkInt >= Build.VERSION_CODES.R
}
