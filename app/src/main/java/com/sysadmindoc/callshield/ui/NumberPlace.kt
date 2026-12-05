package com.sysadmindoc.callshield.ui

import android.content.res.Resources
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.areacodes.AreaCodeLookup
import com.sysadmindoc.callshield.data.areacodes.CallerPlaceLookup
import com.sysadmindoc.callshield.data.areacodes.NumberPlace
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Where [number] is and the carrier its range was first given to. It starts
 * as the area code table's answer, which needs no disk, and fills in from the
 * bundled place data off the main thread, in the app's language when the data
 * has it and English otherwise.
 */
@Composable
fun rememberNumberPlace(
    number: String,
    homeRegion: String?,
): NumberPlace? {
    val context = LocalContext.current
    val language = LocalConfiguration.current.locales[0].language
    val quick = remember(number, homeRegion) { AreaCodeLookup.lookup(number, homeRegion)?.let { NumberPlace(it, null) } }
    val place by produceState(quick, number, homeRegion, language) {
        value = quick
        value = withContext(Dispatchers.IO) { CallerPlaceLookup.describe(context, number, language) } ?: quick
    }
    return place
}

/** [rememberNumberPlace] as one line of text, or null when nothing is known. */
@Composable
fun rememberNumberPlaceLine(
    number: String,
    homeRegion: String?,
): String? = rememberNumberPlace(number, homeRegion)?.oneLine(LocalResources.current)

/** The place and the original carrier on one line, or whichever of them is known. */
fun NumberPlace.oneLine(resources: Resources): String? {
    val name = place
    val firstCarrier = carrier
    return if (name != null && firstCarrier != null) resources.getString(R.string.caller_place_and_carrier, name, firstCarrier) else name ?: firstCarrier
}
