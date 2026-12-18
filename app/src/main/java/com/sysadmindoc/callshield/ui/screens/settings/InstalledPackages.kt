package com.sysadmindoc.callshield.ui.screens.settings

import android.content.pm.PackageManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The packages in [packages] that are installed. Each one must be named in
 * the manifest's queries block, or Android 11+ hides it (ManifestQueriesTest).
 */
internal fun installedAmong(
    packageManager: PackageManager,
    packages: Collection<String>,
): Set<String> =
    packages.filterTo(linkedSetOf()) { packageName ->
        try {
            packageManager.getApplicationInfo(packageName, 0)
            true
        } catch (_: PackageManager.NameNotFoundException) {
            false
        }
    }

/**
 * Which of [packages] are installed, looked up off the main thread; null
 * until the first lookup finishes. A new [refreshKey] (a source sheet
 * opening or closing) looks again, so an app added or removed meanwhile
 * shows up in the count.
 */
@Composable
internal fun rememberInstalledPackages(
    packages: Collection<String>,
    refreshKey: Any? = null,
): Set<String>? {
    val context = LocalContext.current
    val installed by produceState<Set<String>?>(initialValue = null, packages, refreshKey) {
        value = withContext(Dispatchers.IO) { installedAmong(context.packageManager, packages) }
    }
    return installed
}
