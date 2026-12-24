package com.sysadmindoc.callshield.ui

import android.os.SystemClock
import android.text.format.DateUtils
import android.util.Log
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDataType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.SettingsPin
import com.sysadmindoc.callshield.ui.theme.CatGreen
import com.sysadmindoc.callshield.ui.theme.CatText
import com.sysadmindoc.callshield.ui.theme.PremiumActionButton
import com.sysadmindoc.callshield.ui.theme.SheetDragHandle
import com.sysadmindoc.callshield.ui.theme.SurfaceBright
import com.sysadmindoc.callshield.ui.theme.underSheetDragHandle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal const val PIN_ENTRY_FIELD_TAG = "pin_entry_field"
internal const val PIN_ENTRY_SUBMIT_TAG = "pin_entry_submit"

/** Settings locks again after this long with the app in the background. */
internal const val SETTINGS_RELOCK_AFTER_MS = 5 * 60_000L

private const val PIN_LOG_TAG = "SettingsPin"

/**
 * Asks for the Settings PIN. [check] counts wrong tries and locks entry for a
 * while after too many; [lockedUntil] reads a lockout left from an earlier try.
 * The typed PIN lives only in memory, never in saved state.
 */
@Composable
internal fun SettingsPinEntry(
    title: String,
    check: suspend (String) -> SettingsPin.Check,
    lockedUntil: suspend () -> Long,
    onUnlocked: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }
    var pin by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var checking by remember { mutableStateOf(false) }
    var lockedUntilMs by remember { mutableLongStateOf(0L) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(Unit) {
        lockedUntilMs =
            try {
                lockedUntil()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(PIN_LOG_TAG, "Couldn't read the PIN lockout", e)
                0L
            }
    }
    // Ticks while entry is locked, so the countdown moves and the field opens by itself.
    LaunchedEffect(lockedUntilMs) {
        now = System.currentTimeMillis()
        while (lockedUntilMs > now) {
            delay(500L)
            now = System.currentTimeMillis()
        }
    }
    val locked = lockedUntilMs > now
    LaunchedEffect(locked) {
        if (!locked) {
            try {
                focusRequester.requestFocus()
            } catch (_: IllegalStateException) {
                // Not laid out yet; the field still takes a tap.
            }
        }
    }

    fun submit() {
        if (checking || locked || !SettingsPin.isValid(pin)) return
        val attempt = pin
        checking = true
        failed = false
        scope.launch {
            val result =
                try {
                    check(attempt)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(PIN_LOG_TAG, "Couldn't check the PIN", e)
                    null
                }
            checking = false
            pin = ""
            when (result) {
                SettingsPin.Check.Accepted -> {
                    onUnlocked()
                }

                is SettingsPin.Check.Wrong -> {
                    wrong = true
                    lockedUntilMs = result.lockedUntil
                }

                is SettingsPin.Check.LockedOut -> {
                    wrong = false
                    lockedUntilMs = result.until
                }

                null -> {
                    failed = true
                }
            }
        }
    }

    val message =
        when {
            locked -> stringResource(R.string.pin_entry_locked, DateUtils.formatElapsedTime((lockedUntilMs - now + 999L) / 1000L))
            failed -> stringResource(R.string.action_failed)
            wrong -> stringResource(R.string.pin_entry_wrong)
            else -> null
        }

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(Icons.Default.Lock, contentDescription = null, tint = CatGreen, modifier = Modifier.size(40.dp))
        Text(
            title,
            style = MaterialTheme.typography.titleMedium,
            color = CatText,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        OutlinedTextField(
            value = pin,
            onValueChange = { typed ->
                pin = typed.filter { it in '0'..'9' }.take(SettingsPin.MAX_LENGTH)
                wrong = false
                failed = false
            },
            label = { Text(stringResource(R.string.pin_entry_label)) },
            singleLine = true,
            enabled = !locked && !checking,
            isError = message != null,
            supportingText = message?.let { text -> { Text(text) } },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .noAutofill()
                    .focusRequester(focusRequester)
                    .testTag(PIN_ENTRY_FIELD_TAG),
        )
        PremiumActionButton(
            label = stringResource(R.string.onboarding_continue),
            icon = Icons.Default.LockOpen,
            color = CatGreen,
            onClick = { submit() },
            modifier = Modifier.fillMaxWidth().testTag(PIN_ENTRY_SUBMIT_TAG),
            enabled = !locked && !checking && SettingsPin.isValid(pin),
            loading = checking,
        )
    }
}

/**
 * Shows [content] (Settings) only once the Settings PIN has been entered, when
 * one is set. Leaving Settings locks it again, and so does the app spending
 * [SETTINGS_RELOCK_AFTER_MS] in the background; a rotation doesn't.
 */
@Composable
internal fun SettingsPinGate(
    viewModel: MainViewModel,
    content: @Composable () -> Unit,
) {
    val pinSet by viewModel.settingsPinSet.collectAsStateWithLifecycle()
    val unlocked by viewModel.settingsUnlocked.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    val lifecycleOwner = LocalLifecycleOwner.current

    DisposableEffect(viewModel) {
        onDispose { if (activity?.isChangingConfigurations != true) viewModel.lockSettings() }
    }
    DisposableEffect(lifecycleOwner, viewModel) {
        var stoppedAt = 0L
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_STOP -> {
                        stoppedAt = SystemClock.elapsedRealtime()
                    }

                    Lifecycle.Event.ON_START -> {
                        if (stoppedAt != 0L && SystemClock.elapsedRealtime() - stoppedAt >= SETTINGS_RELOCK_AFTER_MS) viewModel.lockSettings()
                        stoppedAt = 0L
                    }

                    else -> {}
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    when {
        // Still reading the private store: neither Settings nor the PIN shows yet.
        pinSet == null -> {
            Box(Modifier.fillMaxSize())
        }

        pinSet == false || unlocked -> {
            content()
        }

        else -> {
            SecureWindow()
            Box(
                modifier = Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()),
                contentAlignment = Alignment.Center,
            ) {
                SettingsPinEntry(
                    title = stringResource(R.string.pin_entry_settings),
                    check = viewModel::checkSettingsPin,
                    lockedUntil = viewModel::settingsPinLockedUntil,
                    onUnlocked = viewModel::unlockSettings,
                    modifier = Modifier.widthIn(max = 420.dp).padding(24.dp),
                )
            }
        }
    }
}

/**
 * Wraps an action that lowers protection: with a Settings PIN set, a sheet asks
 * for it first and the action runs once it's right; without one the action runs
 * at once. Turning protection on never goes through this, and neither does an
 * Undo, which only puts back what was there.
 */
@Composable
internal fun rememberSettingsPinGuard(viewModel: MainViewModel): (action: () -> Unit) -> Unit {
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<(() -> Unit)?>(null) }

    pending?.let { action ->
        SettingsPinSheet(
            viewModel = viewModel,
            onUnlocked = {
                pending = null
                action()
            },
            onDismiss = { pending = null },
        )
    }

    return remember(viewModel, scope) {
        val guard: (() -> Unit) -> Unit = { action ->
            scope.launch {
                if (viewModel.isSettingsPinSet()) {
                    pending = action
                } else {
                    action()
                }
            }
        }
        guard
    }
}

/**
 * Wraps a block. Blocking a trusted caller deletes their entry, and with it a
 * question, photo or ring sound the Settings PIN guards, so those ask for the
 * PIN first (see [MainViewModel.blockNeedsPin]). Null numbers stand for a file
 * still to be picked, which could name anyone.
 *
 * With no PIN set the action runs inside the tap, so a rotation right after it
 * can't come between the two. With one, a block still goes through when the
 * screen is left during the check, while a file picker doesn't: opened for a
 * screen that's gone, it throws.
 */
@Composable
internal fun rememberBlockGuard(viewModel: MainViewModel): (numbers: Collection<String>?, action: () -> Unit) -> Unit {
    val scope = rememberCoroutineScope()
    val pinSet by viewModel.settingsPinSet.collectAsStateWithLifecycle()
    val pinGuard = rememberSettingsPinGuard(viewModel)
    return remember(viewModel, scope, pinGuard) {
        val guard: (Collection<String>?, () -> Unit) -> Unit = { numbers, action ->
            if (pinSet == false) {
                action()
            } else {
                val checking = if (numbers == null) scope else viewModel.viewModelScope
                checking.launch { if (viewModel.blockNeedsPin(numbers)) pinGuard(action) else action() }
            }
        }
        guard
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsPinSheet(
    viewModel: MainViewModel,
    onUnlocked: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = SurfaceBright,
        dragHandle = { SheetDragHandle() },
        properties = SecureSheetProperties,
    ) {
        SettingsPinEntry(
            title = stringResource(R.string.pin_entry_protection),
            check = viewModel::checkSettingsPin,
            lockedUntil = viewModel::settingsPinLockedUntil,
            onUnlocked = onUnlocked,
            modifier =
                Modifier
                    .underSheetDragHandle()
                    .fillMaxWidth()
                    .imePadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
        )
    }
}

/**
 * Keeps autofill off a PIN field. A password manager would otherwise offer to
 * save the PIN, and to fill it in for whoever is holding the phone, which is
 * the person it's meant to stop.
 */
internal fun Modifier.noAutofill(): Modifier = semantics { contentDataType = ContentDataType.None }
