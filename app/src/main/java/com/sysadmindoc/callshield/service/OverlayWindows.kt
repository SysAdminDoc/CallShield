package com.sysadmindoc.callshield.service

import android.view.WindowManager

/**
 * Keeps an overlay up over the call screen on a locked phone. Without it
 * Android hides app overlays while the keyguard is up, even when a call covers
 * it. The replacements for this flag only work for activities.
 */
@Suppress("DEPRECATION")
internal const val SHOW_OVER_LOCKED_CALL: Int = WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED

/**
 * Keeps an overlay out of screenshots, recordings and screen sharing when it
 * [showsPrivate] text, such as the question that proves a trusted caller is
 * who they say. 0 leaves the overlay as it is.
 */
internal fun secureFlag(showsPrivate: Boolean): Int = if (showsPrivate) WindowManager.LayoutParams.FLAG_SECURE else 0
