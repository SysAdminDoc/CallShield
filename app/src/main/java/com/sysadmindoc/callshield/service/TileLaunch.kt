package com.sysadmindoc.callshield.service

import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.TileService

/**
 * Opens [intent] from a tile and closes the shade, after the phone's own unlock
 * when it's locked. Android 14 and later only take a PendingIntent here.
 */
internal fun TileService.openAfterUnlock(intent: Intent) {
    val open =
        Runnable {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                startActivityAndCollapse(
                    PendingIntent.getActivity(this, intent.action.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT),
                )
            } else {
                // Before Android 14 the Intent overload is the only one.
                @Suppress("DEPRECATION", "StartActivityAndCollapseDeprecated")
                startActivityAndCollapse(intent)
            }
        }
    if (isLocked) unlockAndRun(open) else open.run()
}
