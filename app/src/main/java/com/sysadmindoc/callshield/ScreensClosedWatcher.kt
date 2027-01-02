package com.sysadmindoc.callshield

import android.app.Activity
import android.app.Application
import android.os.Bundle

/**
 * Calls [onScreensClosed] when the last of the app's screens leaves view.
 * Android 18 doesn't send `TRIM_MEMORY_UI_HIDDEN` while a service the system
 * binds keeps the process running, and call screening is one, so the app has
 * to notice for itself. A rotation closes a screen only to open it again, and
 * doesn't count.
 */
internal class ScreensClosedWatcher(
    private val onScreensClosed: () -> Unit,
) : Application.ActivityLifecycleCallbacks {
    private var open = 0

    override fun onActivityStarted(activity: Activity) {
        open++
    }

    override fun onActivityStopped(activity: Activity) {
        open = (open - 1).coerceAtLeast(0)
        if (open == 0 && !activity.isChangingConfigurations) onScreensClosed()
    }

    override fun onActivityCreated(
        activity: Activity,
        savedInstanceState: Bundle?,
    ) = Unit

    override fun onActivityResumed(activity: Activity) = Unit

    override fun onActivityPaused(activity: Activity) = Unit

    override fun onActivitySaveInstanceState(
        activity: Activity,
        outState: Bundle,
    ) = Unit

    override fun onActivityDestroyed(activity: Activity) = Unit
}
