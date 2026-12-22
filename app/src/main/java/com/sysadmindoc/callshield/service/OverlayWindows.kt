package com.sysadmindoc.callshield.service

import android.view.WindowManager

/**
 * Keeps an overlay up over the call screen on a locked phone. Without it
 * Android hides app overlays while the keyguard is up, even when a call covers
 * it. The replacements for this flag only work for activities.
 */
@Suppress("DEPRECATION")
internal const val SHOW_OVER_LOCKED_CALL: Int = WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED
