package com.sysadmindoc.callshield.data

import android.annotation.SuppressLint
import android.provider.CallLog

/**
 * CallLog's MISSED_REASON mark on a call that was turned away as unwanted
 * before anyone could pick up. It came with Android 17's second quarterly
 * release, and a phone without it never sets the bit.
 */
@SuppressLint("InlinedApi")
internal const val MISSED_AS_UNWANTED = CallLog.Calls.AUTO_MISSED_UNWANTED
