package com.sysadmindoc.callshield.util

import android.content.Intent
import android.content.pm.PackageManager
import android.provider.Settings

/**
 * Android settings pages a help row opens, each with the pages to try when
 * a phone doesn't have the first. Each action is named in the manifest's
 * queries block, so Android 11+ lets the app see whether the page exists
 * before showing a button for it.
 */
object SettingsPages {
    /** Mobile network settings (#68): the operator page, then roaming, then wireless. */
    val MOBILE_NETWORK =
        listOf(
            Settings.ACTION_NETWORK_OPERATOR_SETTINGS,
            Settings.ACTION_DATA_ROAMING_SETTINGS,
            Settings.ACTION_WIRELESS_SETTINGS,
        )

    /** Where an app's call log and SMS access shows (#62): Privacy, then the app list. */
    val PRIVACY =
        listOf(
            Settings.ACTION_PRIVACY_SETTINGS,
            Settings.ACTION_APPLICATION_SETTINGS,
        )

    /** The first of [actions] that [opens], as an intent to start, or null when none does. */
    fun firstThatOpens(
        actions: List<String>,
        opens: (Intent) -> Boolean,
    ): Intent? =
        actions
            .asSequence()
            .map { Intent(it).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
            .firstOrNull(opens)

    /** The first of [actions] this phone has a page for. */
    fun firstThatOpens(
        packageManager: PackageManager,
        actions: List<String>,
    ): Intent? = firstThatOpens(actions) { packageManager.resolveActivity(it, PackageManager.MATCH_DEFAULT_ONLY) != null }
}
