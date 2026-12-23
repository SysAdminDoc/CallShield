@file:Suppress("ktlint:standard:function-naming")

package com.sysadmindoc.callshield.ui.screens.settings

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Language
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.InternationalCalls
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.ui.ContactsOnlyPausedNote
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.theme.CatGreen
import com.sysadmindoc.callshield.ui.theme.CatPeach
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.CatText
import com.sysadmindoc.callshield.ui.theme.PremiumActionButton
import com.sysadmindoc.callshield.ui.theme.SheetDragHandle
import com.sysadmindoc.callshield.ui.theme.SurfaceBright
import com.sysadmindoc.callshield.ui.theme.underSheetDragHandle

internal const val BLOCK_INTERNATIONAL_TAG = "block_international_toggle"
internal const val INTERNATIONAL_ALLOWED_TAG = "international_allowed_field"

/**
 * The "Block international calls" switch and the countries that still ring.
 * What counts as international depends on the country the SIM or the network
 * reports, so the switch doesn't turn on while neither does: it would start
 * blocking later, when a SIM goes in, with nobody looking at it. Without
 * Contacts access it blocks nothing and says so.
 */
@Composable
internal fun InternationalCallsSettings(
    viewModel: MainViewModel,
    contactsPermissionGranted: Boolean,
    allowContacts: () -> Unit,
) {
    val context = LocalContext.current
    val enabled by viewModel.blockInternationalEnabled.collectAsStateWithLifecycle()
    val allowed by viewModel.internationalAllowed.collectAsStateWithLifecycle()
    var homeCountry by remember { mutableStateOf(phoneCountry(context)) }
    var refused by rememberSaveable { mutableStateOf(false) }
    var showCountries by rememberSaveable { mutableStateOf(false) }
    LifecycleResumeEffect(context) {
        homeCountry = phoneCountry(context)
        onPauseOrDispose { }
    }

    SettingsToggle(
        stringResource(R.string.settings_block_international),
        stringResource(R.string.settings_block_international_desc),
        Icons.Default.Language,
        enabled,
        toggleTag = BLOCK_INTERNATIONAL_TAG,
        onCheckedChange = { enable ->
            homeCountry = phoneCountry(context)
            refused = enable && homeCountry == null
            if (!refused) viewModel.setBlockInternational(enable)
        },
    )
    if (homeCountry == null && (enabled || refused)) {
        Text(
            stringResource(if (enabled) R.string.settings_block_international_no_home else R.string.settings_block_international_needs_home),
            style = MaterialTheme.typography.labelSmall,
            color = CatPeach,
            modifier =
                Modifier
                    .padding(start = 44.dp, end = 4.dp, bottom = 4.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
    if (enabled && !contactsPermissionGranted) {
        ContactsOnlyPausedNote(
            onAllow = allowContacts,
            modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
            text = R.string.settings_block_international_paused,
        )
    }
    if (enabled) {
        val locale = LocalConfiguration.current.locales[0]
        SettingsLinkRow(
            title = stringResource(R.string.settings_international_allowed),
            value =
                InternationalCalls
                    .countryNames(allowed, locale)
                    .joinToString(", ")
                    .ifEmpty { stringResource(R.string.settings_international_allowed_none) },
            icon = Icons.Default.Flag,
            stackValue = true,
            onClick = { showCountries = true },
        )
    }

    if (showCountries) {
        InternationalAllowedSheet(
            allowed = allowed,
            onSave = viewModel::setInternationalAllowed,
            onDismiss = { showCountries = false },
        )
    }
}

/** A country to go by, from any SIM or the network. */
private fun phoneCountry(context: Context): String? = PhoneIdentityCanonicalizer.carrierRegion(context) ?: PhoneIdentityCanonicalizer.otherSimRegions(context).firstOrNull()

/** Typed the way the region rules take a country: its calling code, or +1 and an area code. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InternationalAllowedSheet(
    allowed: Set<String>,
    onSave: (Set<String>) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val locale = LocalConfiguration.current.locales[0]
    var text by rememberSaveable { mutableStateOf(allowed.sorted().joinToString(", ")) }
    val typed = InternationalCalls.parse(text)
    val names = InternationalCalls.countryNames(typed.allowed, locale)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SurfaceBright,
        dragHandle = { SheetDragHandle() },
    ) {
        Column(
            modifier =
                Modifier
                    .underSheetDragHandle()
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                stringResource(R.string.settings_international_allowed),
                style = MaterialTheme.typography.titleMedium,
                color = CatText,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                stringResource(R.string.international_allowed_body),
                style = MaterialTheme.typography.bodySmall,
                color = CatSubtext,
            )
            OutlinedTextField(
                value = text,
                onValueChange = { text = it },
                modifier = Modifier.fillMaxWidth().testTag(INTERNATIONAL_ALLOWED_TAG),
                label = { Text(stringResource(R.string.international_allowed_codes)) },
                supportingText = {
                    Text(
                        if (typed.unknown.isEmpty()) {
                            stringResource(R.string.international_allowed_hint)
                        } else {
                            stringResource(R.string.international_allowed_unknown, typed.unknown.joinToString(", "))
                        },
                    )
                },
                isError = typed.unknown.isNotEmpty(),
                singleLine = true,
            )
            if (names.isNotEmpty()) {
                Text(
                    stringResource(R.string.international_allowed_names, names.joinToString(", ")),
                    style = MaterialTheme.typography.bodyMedium,
                    color = CatText,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                PremiumActionButton(
                    label = stringResource(R.string.dialog_cancel),
                    icon = Icons.Default.Close,
                    color = CatSubtext,
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    outlined = true,
                )
                PremiumActionButton(
                    label = stringResource(R.string.settings_save),
                    icon = Icons.Default.Check,
                    color = CatGreen,
                    onClick = {
                        onSave(typed.allowed)
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f),
                    enabled = typed.unknown.isEmpty(),
                )
            }
        }
    }
}
