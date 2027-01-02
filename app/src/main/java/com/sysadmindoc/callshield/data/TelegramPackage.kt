package com.sysadmindoc.callshield.data

import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager

/**
 * Telegram comes under two package names: the download on telegram.org is a
 * package of its own. It's the same app, with the same contacts account, links
 * and call notifications. The catalogs, switches and saved choices all use
 * [NAME], and the two functions here find whichever copy the phone has.
 */
internal object TelegramPackage {
    const val NAME = "org.telegram.messenger"
    const val DIRECT_DOWNLOAD = "org.telegram.messenger.web"

    /** The name the catalogs know [packageName] by. */
    fun catalogName(packageName: String): String = if (packageName == DIRECT_DOWNLOAD) NAME else packageName

    /** The installed app for a catalog's [packageName], or null without one. */
    fun installed(
        packageManager: PackageManager,
        packageName: String,
    ): ApplicationInfo? =
        listOfNotNull(packageName, DIRECT_DOWNLOAD.takeIf { packageName == NAME }).firstNotNullOfOrNull { name ->
            try {
                packageManager.getApplicationInfo(name, 0)
            } catch (_: PackageManager.NameNotFoundException) {
                null
            }
        }
}
