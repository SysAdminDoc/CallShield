package com.sysadmindoc.callshield.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer

/**
 * The phone's home region, for reading numbers without a `+` (see
 * AreaCodeLookup.lookup): on a phone from China, 130 1234 5678 is a mobile
 * number, not a Maryland area code.
 */
@Composable
fun rememberHomeRegion(): String? {
    val context = LocalContext.current
    return remember(context) { PhoneIdentityCanonicalizer.cachedFromContext(context).homeRegionIso }
}

/** Every country the phone is at home in, one for each SIM, for telling a call from abroad. */
@Composable
fun rememberHomeRegions(): List<String> {
    val context = LocalContext.current
    return remember(context) { PhoneIdentityCanonicalizer.cachedHomeRegions(context) }
}

/**
 * [input] as the key the app matches and stores it under, the same one a
 * call from that number gets: on a Russian phone "8 (861) 991-33-78" and
 * "+7 861 991-33-78" both read as +78619913378. Empty when it holds no
 * digits.
 */
@Composable
fun rememberCanonicalNumber(input: String): String {
    val context = LocalContext.current
    return remember(context, input) { PhoneIdentityCanonicalizer.cachedFromContext(context).canonicalizePhone(input) }
}
