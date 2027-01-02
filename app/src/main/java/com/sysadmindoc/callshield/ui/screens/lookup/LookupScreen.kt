package com.sysadmindoc.callshield.ui.screens.lookup

import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Block
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Handshake
import androidx.compose.material.icons.filled.MarkChatRead
import androidx.compose.material.icons.filled.NearMe
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.BlockReasoning
import com.sysadmindoc.callshield.data.CommunityContributor
import com.sysadmindoc.callshield.data.PhoneFormatter
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.areacodes.AreaCodeLookup
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import com.sysadmindoc.callshield.domain.model.SpamCheckResult
import com.sysadmindoc.callshield.service.BlockedCallEnder
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.ShowBlockButtonsButton
import com.sysadmindoc.callshield.ui.areaCodeBlock
import com.sysadmindoc.callshield.ui.blockAreaCodeWithUndo
import com.sysadmindoc.callshield.ui.friendlyMatchReasonLabel
import com.sysadmindoc.callshield.ui.friendlyPipelineCheckerLabel
import com.sysadmindoc.callshield.ui.friendlySpamTypeLabel
import com.sysadmindoc.callshield.ui.rememberBlockButtons
import com.sysadmindoc.callshield.ui.rememberBlockGuard
import com.sysadmindoc.callshield.ui.rememberCanonicalNumber
import com.sysadmindoc.callshield.ui.rememberHomeRegion
import com.sysadmindoc.callshield.ui.rememberNumberPlaceLine
import com.sysadmindoc.callshield.ui.rememberReportsToOperator
import com.sysadmindoc.callshield.ui.showReportOutcome
import com.sysadmindoc.callshield.ui.theme.CatBlue
import com.sysadmindoc.callshield.ui.theme.CatGreen
import com.sysadmindoc.callshield.ui.theme.CatOverlay
import com.sysadmindoc.callshield.ui.theme.CatPeach
import com.sysadmindoc.callshield.ui.theme.CatRed
import com.sysadmindoc.callshield.ui.theme.CatSubtext
import com.sysadmindoc.callshield.ui.theme.CatText
import com.sysadmindoc.callshield.ui.theme.CatYellow
import com.sysadmindoc.callshield.ui.theme.GradientDivider
import com.sysadmindoc.callshield.ui.theme.PremiumActionButton
import com.sysadmindoc.callshield.ui.theme.PremiumCard
import com.sysadmindoc.callshield.ui.theme.PremiumIconTile
import com.sysadmindoc.callshield.ui.theme.SectionHeader
import com.sysadmindoc.callshield.ui.theme.StatusPill
import com.sysadmindoc.callshield.ui.theme.SurfaceElevated
import com.sysadmindoc.callshield.ui.theme.SurfaceVariant
import com.sysadmindoc.callshield.ui.theme.accentGlow
import com.sysadmindoc.callshield.ui.theme.hapticConfirm
import com.sysadmindoc.callshield.ui.theme.hapticTick
import com.sysadmindoc.callshield.util.filterAsciiDigits
import com.sysadmindoc.callshield.util.hasMinAsciiDigits
import com.sysadmindoc.callshield.util.normalizePhoneNumberInput
import com.sysadmindoc.callshield.util.sanitizePhoneNumberInput
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val REQUEST_IDS_SAVER = Saver<MutableSet<Long>, LongArray>(save = { it.toLongArray() }, restore = { it.toMutableSet() })

@Composable
fun LookupScreen(viewModel: MainViewModel) {
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var numberInput by rememberSaveable { mutableStateOf("") }
    var mode by rememberSaveable { mutableStateOf(LookupMode.NUMBER) }
    // Only *check for* a text clip here — reading clipboard content fires the
    // system "app pasted from clipboard" toast on Android 12+, and doing that
    // as a side effect of merely opening the tab reads as surveillance for a
    // privacy app. The actual read happens on the explicit Paste tap below.
    val clipboardHasText = remember(context) { clipboardHasText(context) }
    // The key the check runs on, the same one a call from this number gets.
    val normalizedNumber = rememberCanonicalNumber(numberInput)
    val homeRegion = rememberHomeRegion()
    val previewLocation = rememberNumberPlaceLine(normalizedNumber, homeRegion)
    // Lookup outcomes live in the ViewModel so they survive tab switches and
    // rotation, and so the verdict stays bound to the number that was actually
    // checked rather than to whatever is currently typed in the field.
    val outcome by viewModel.lookupOutcome.collectAsStateWithLifecycle()
    val hidesBlockButtons by viewModel.hidesBlockButtons.collectAsStateWithLifecycle()
    // Report goes over the network, so strict offline mode hides it (#62).
    val strictOffline by viewModel.strictOfflineEnabled.collectAsStateWithLifecycle()
    val blockButtons = rememberBlockButtons(hidesBlockButtons)
    val blockGuard = rememberBlockGuard(viewModel)
    val result = outcome?.result
    val trace = outcome?.trace
    val checkedNumber = outcome?.number
    var checking by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    val canLookup = hasMinAsciiDigits(normalizedNumber)
    val numberBlockedMessage = stringResource(R.string.lookup_number_blocked)
    val markedSafeReportedMessage = stringResource(R.string.lookup_marked_safe_reported)
    // Says what happened to the not-spam report too: sent, queued, or already made today.
    val markedSafeMessage: (CommunityContributor.ContributeResult) -> String = { report ->
        if (report.outcome == CommunityContributor.ContributeOutcome.REPORTED_NOT_SPAM) {
            markedSafeReportedMessage
        } else {
            resources.getString(R.string.lookup_marked_safe_with_status, viewModel.contributeMessage(report))
        }
    }
    val markedSafeDescription = stringResource(R.string.desc_marked_safe_from_lookup)

    fun clearLookup() {
        numberInput = ""
        viewModel.clearLookupOutcome()
        errorMessage = null
    }

    fun runLookup() {
        if (!canLookup || checking) return

        focusManager.clearFocus(force = true)
        keyboard?.hide()
        checking = true
        viewModel.clearLookupOutcome()
        errorMessage = null
        val requestedNumber = normalizedNumber
        scope.launch {
            try {
                val repo = SpamRepository.getInstance(context)
                val lookupResult =
                    withContext(Dispatchers.IO) {
                        repo.isSpam(requestedNumber, realtimeCall = false)
                    }
                val traceResult =
                    withContext(Dispatchers.IO) {
                        repo.traceRules(requestedNumber)
                    }
                viewModel.recordLookupOutcome(requestedNumber, lookupResult, traceResult)
                haptic(context, lookupResult.isSpam)
            } catch (_: Exception) {
                // Show a localized generic message — never the raw exception text
                // (SQLite constraint names, OkHttp internals) which isn't localized.
                errorMessage = resources.getString(R.string.lookup_failed)
            } finally {
                checking = false
            }
        }
    }

    val scrollState = rememberScrollState()
    val numberFieldFocus = remember { FocusRequester() }
    var focusNumberField by remember { mutableStateOf(false) }
    val numberFieldRequested by viewModel.lookupNumberFieldRequested.collectAsStateWithLifecycle()
    LaunchedEffect(numberFieldRequested) {
        if (numberFieldRequested) {
            clearLookup()
            mode = LookupMode.NUMBER
            scrollState.scrollTo(0)
            focusNumberField = true
            // Last: consuming changes this effect's key, which cancels it at
            // the next recomposition, so a scroll that suspended would never focus.
            viewModel.consumeLookupNumberFieldRequest()
        }
    }

    // A text shared from another app. The message panel checks it and consumes the request.
    val sharedMessageWaiting by viewModel.sharedMessageWaiting.collectAsStateWithLifecycle()
    LaunchedEffect(sharedMessageWaiting) {
        if (sharedMessageWaiting) {
            mode = LookupMode.MESSAGE
            scrollState.scrollTo(0)
        }
    }

    // Report works here as on a number's screen: it blocks the number on this
    // phone too, with Undo. An outcome another screen asked for is dropped. The
    // request ids are saved, so a tap's result still shows after a rotation.
    var reportRequestId by rememberSaveable { mutableStateOf<Long?>(null) }
    val reportsToOperator = rememberReportsToOperator()
    val reportOutcome by viewModel.reportOutcome.collectAsStateWithLifecycle()
    LaunchedEffect(reportOutcome, reportRequestId) {
        reportOutcome?.let { outcome ->
            if (outcome.requestId == reportRequestId) showReportOutcome(viewModel, snackbarHostState, resources, outcome)
            viewModel.clearReportOutcome(outcome)
        }
    }

    // Not spam and Mark trusted wait five seconds before the allow and the
    // report go out, as on a number's screen, so Undo can take them back. Each
    // checked number is held on its own, so every tap made here gets its result.
    val notSpamRequests = rememberSaveable(saver = REQUEST_IDS_SAVER) { mutableSetOf<Long>() }
    val notSpamPending = stringResource(R.string.detail_not_spam_pending)
    val undoLabel = stringResource(R.string.detail_undo)

    fun markNotSpam(number: String) {
        hapticTick(context)
        val requestId = viewModel.scheduleNotSpam(number, markedSafeDescription)
        notSpamRequests += requestId
        // Clearing the outcomes cancels a result still waiting for its turn, so
        // Undo doesn't queue behind it; dismissing ends the one showing.
        viewModel.clearNotSpamOutcome()
        viewModel.clearReportOutcome()
        snackbarHostState.currentSnackbarData?.dismiss()
        scope.launch {
            val choice = snackbarHostState.showSnackbar(notSpamPending, actionLabel = undoLabel, duration = SnackbarDuration.Short)
            if (choice == SnackbarResult.ActionPerformed) viewModel.undoNotSpam(requestId)
        }
    }

    val notSpamOutcome by viewModel.notSpamOutcome.collectAsStateWithLifecycle()
    LaunchedEffect(notSpamOutcome) {
        notSpamOutcome?.let { outcome ->
            if (outcome.requestId in notSpamRequests) {
                // A long accessibility timeout can keep the Undo snackbar up past
                // the wait. The tap has gone out, so end it before its result shows.
                snackbarHostState.currentSnackbarData?.takeIf { it.visuals.message == notSpamPending }?.dismiss()
                snackbarHostState.showSnackbar(markedSafeMessage(outcome.result))
            }
            viewModel.clearNotSpamOutcome(outcome)
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 20.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    stringResource(R.string.lookup_page_title),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = CatText,
                )
                Text(
                    stringResource(R.string.lookup_page_intro),
                    style = MaterialTheme.typography.bodyMedium,
                    color = CatSubtext,
                )
            }
            LookupModeRow(mode) { mode = it }
            if (mode == LookupMode.NUMBER) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TextField(
                        value = numberInput,
                        onValueChange = {
                            numberInput = sanitizeLookupInput(it)
                            errorMessage = null
                        },
                        placeholder = { Text(stringResource(R.string.lookup_phone_number)) },
                        leadingIcon = {
                            Icon(
                                Icons.Default.Phone,
                                contentDescription = stringResource(R.string.cd_phone_input),
                                tint = CatSubtext,
                            )
                        },
                        trailingIcon = {
                            if (numberInput.isNotBlank()) {
                                IconButton(onClick = { clearLookup() }) {
                                    Icon(
                                        Icons.Default.Close,
                                        contentDescription = stringResource(R.string.cd_close),
                                        tint = CatOverlay,
                                    )
                                }
                            } else if (clipboardHasText) {
                                androidx.compose.material3.TextButton(
                                    onClick = {
                                        clipboardPhoneNumber(context)?.let {
                                            numberInput = it
                                            errorMessage = null
                                        }
                                    },
                                    contentPadding = PaddingValues(horizontal = 8.dp),
                                ) {
                                    Icon(
                                        Icons.Default.ContentPaste,
                                        contentDescription = null,
                                        modifier = Modifier.size(17.dp),
                                    )
                                    Spacer(Modifier.width(5.dp))
                                    Text(stringResource(R.string.lookup_paste_clipboard))
                                }
                            }
                        },
                        keyboardOptions =
                            KeyboardOptions(
                                keyboardType = KeyboardType.Phone,
                                imeAction = ImeAction.Search,
                            ),
                        keyboardActions = KeyboardActions(onSearch = { runLookup() }),
                        singleLine = true,
                        supportingText = {
                            if (normalizedNumber.isNotBlank()) {
                                Text(
                                    if (previewLocation != null) {
                                        stringResource(
                                            R.string.lookup_supporting_location,
                                            PhoneFormatter.formatIsolated(normalizedNumber),
                                            previewLocation,
                                        )
                                    } else {
                                        stringResource(
                                            R.string.lookup_supporting_number,
                                            PhoneFormatter.formatIsolated(normalizedNumber),
                                        )
                                    },
                                    color = CatOverlay,
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth().focusRequester(numberFieldFocus),
                        shape = RoundedCornerShape(12.dp),
                        colors =
                            TextFieldDefaults.colors(
                                focusedContainerColor = SurfaceVariant,
                                unfocusedContainerColor = SurfaceVariant,
                                focusedTextColor = CatText,
                                unfocusedTextColor = CatText,
                                focusedIndicatorColor = Color.Transparent,
                                unfocusedIndicatorColor = Color.Transparent,
                                disabledIndicatorColor = Color.Transparent,
                                cursorColor = CatGreen,
                            ),
                    )
                    // Here beside the field, so the field is attached when it's asked to take focus.
                    LaunchedEffect(focusNumberField) {
                        if (focusNumberField) {
                            focusNumberField = false
                            numberFieldFocus.requestFocus()
                            keyboard?.show()
                        }
                    }

                    PremiumActionButton(
                        label = stringResource(R.string.lookup_check_number),
                        icon = Icons.Default.Search,
                        color = CatGreen,
                        onClick = { runLookup() },
                        enabled = canLookup && !checking,
                        loading = checking,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            when {
                mode == LookupMode.MESSAGE -> {
                    PastedMessagePanel(viewModel)
                }

                checking -> {
                    LookupProgressCard(normalizedNumber, previewLocation)
                }

                errorMessage != null -> {
                    LookupMessageCard(
                        title = stringResource(R.string.lookup_error_title),
                        body = errorMessage!!,
                        accentColor = CatRed,
                        icon = Icons.Default.ErrorOutline,
                    )
                }

                result != null -> {
                    val lookupResult = result
                    // This branch describes the number that was checked,
                    // which is not necessarily what is typed in the field now.
                    val resultNumber = checkedNumber ?: normalizedNumber
                    val resultAccent = if (lookupResult.isSpam) CatRed else CatGreen
                    val reasoning =
                        remember(context, lookupResult.reasonCode, lookupResult.matchSource, lookupResult.description, lookupResult.confidence) {
                            BlockReasoning.explain(
                                context = context,
                                reasonCode = lookupResult.reasonCode,
                                matchSource = lookupResult.matchSource,
                                description = lookupResult.description,
                                confidence = lookupResult.confidence,
                            )
                        }
                    val probabilistic = lookupResult.isSpam && BlockReasoning.isProbabilistic(lookupResult.reasonCode)
                    val userRule = BlockReasoning.isUserRule(lookupResult.reasonCode)

                    // Full width so the header starts at the left edge like every
                    // other section header, not centered by this column.
                    Box(modifier = Modifier.fillMaxWidth()) {
                        SectionHeader(
                            stringResource(R.string.lookup_risk_assessment),
                            if (lookupResult.isSpam) CatRed else CatGreen,
                        )
                    }
                    PremiumCard(accentColor = resultAccent, modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            horizontalAlignment = Alignment.Start,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                if (lookupResult.isSpam) {
                                    SpamScoreGauge(score = lookupResult.confidence, isSpam = true)
                                } else {
                                    Icon(
                                        Icons.Default.VerifiedUser,
                                        contentDescription = stringResource(R.string.cd_number_clean),
                                        tint = CatGreen,
                                        modifier = Modifier.size(72.dp),
                                    )
                                }
                                Column(
                                    // Spoken as it appears: the check ends with focus still on its button.
                                    modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        stringResource(
                                            if (lookupResult.isSpam) {
                                                R.string.lookup_verdict_suspected_spam
                                            } else {
                                                R.string.lookup_verdict_no_risk
                                            },
                                        ),
                                        style = MaterialTheme.typography.headlineSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        color = CatText,
                                    )
                                    Text(
                                        PhoneFormatter.formatIsolated(resultNumber),
                                        style = MaterialTheme.typography.bodyLarge,
                                        color = CatText,
                                    )
                                    rememberNumberPlaceLine(resultNumber, homeRegion)?.let {
                                        Text(it, style = MaterialTheme.typography.bodyMedium, color = CatSubtext)
                                    }
                                }
                            }
                            // With no rule or list behind it the verdict says it all: nothing called, so nothing was let through.
                            if (lookupResult.isSpam || lookupResult.matchSource.isNotBlank()) {
                                Text(
                                    reasoning.headline,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = CatSubtext,
                                )
                            }
                            if (probabilistic) {
                                Text(
                                    stringResource(R.string.lookup_verdict_probabilistic_note),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CatSubtext,
                                )
                            }
                            if (lookupResult.stoppedByContactsOnly) {
                                Text(
                                    stringResource(R.string.contacts_only_would_block),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = CatText,
                                )
                            }

                            GradientDivider(color = resultAccent)

                            if (lookupResult.isSpam) {
                                SectionHeader(stringResource(R.string.lookup_evidence), CatRed)
                                DetailRow(
                                    label = stringResource(R.string.lookup_detection),
                                    value = friendlyMatchReasonLabel(lookupResult.reasonCode.wireValue),
                                    icon = detectionIcon(lookupResult.matchSource),
                                )
                                DetailRow(
                                    label = stringResource(R.string.lookup_type),
                                    value = friendlySpamTypeLabel(lookupResult.type),
                                )
                                if (lookupResult.description.isNotEmpty()) {
                                    DetailRow(
                                        label = stringResource(R.string.lookup_details),
                                        value =
                                            if (lookupResult.reasonCode == com.sysadmindoc.callshield.domain.model.BlockReasonCode.DATABASE) {
                                                com.sysadmindoc.callshield.data.SourceDescriptions
                                                    .readable(context, lookupResult.description)
                                            } else {
                                                lookupResult.description
                                            },
                                    )
                                }
                                if (probabilistic) {
                                    DetailRow(
                                        label = stringResource(R.string.lookup_confidence),
                                        value = stringResource(R.string.lookup_confidence_value, lookupResult.confidence),
                                    )
                                }
                            } else {
                                LookupHintRow(
                                    icon = Icons.Default.VerifiedUser,
                                    title = stringResource(R.string.lookup_mark_trusted),
                                    subtitle = stringResource(R.string.lookup_idle_trusted_body),
                                    accentColor = CatGreen,
                                )
                            }
                            GradientDivider(color = resultAccent)
                            // Remove my rule and Not spam stay; only Block this number hides.
                            if (!userRule && !lookupResult.isSpam && !blockButtons.visible) {
                                ShowBlockButtonsButton(blockButtons, CatRed, Modifier.fillMaxWidth())
                            } else {
                                PremiumActionButton(
                                    label =
                                        when {
                                            userRule -> stringResource(R.string.lookup_remove_my_rule)
                                            lookupResult.isSpam -> stringResource(R.string.lookup_not_spam)
                                            else -> stringResource(R.string.lookup_block_this_number)
                                        },
                                    icon =
                                        when {
                                            userRule -> Icons.Default.Remove
                                            lookupResult.isSpam -> Icons.Default.ThumbUp
                                            else -> Icons.Default.Block
                                        },
                                    color = if (lookupResult.isSpam) CatGreen else CatRed,
                                    onClick = {
                                        when {
                                            userRule -> {
                                                // By number, so a block saved in another spelling of it goes too.
                                                if (lookupResult.reasonCode == BlockReasonCode.INBOUND_ONLY) {
                                                    viewModel.unmarkInboundOnly(resultNumber)
                                                } else {
                                                    viewModel.unblockByNumber(resultNumber)
                                                }
                                                hapticTick(context)
                                                scope.launch {
                                                    snackbarHostState.showSnackbar(resources.getString(R.string.lookup_rule_removed))
                                                }
                                            }

                                            lookupResult.isSpam -> {
                                                markNotSpam(resultNumber)
                                            }

                                            else -> {
                                                blockGuard(listOf(resultNumber)) {
                                                    viewModel.blockNumber(resultNumber, lookupResult.type.ifEmpty { "spam" }, lookupBlockNote(lookupResult))
                                                    hapticConfirm(context)
                                                    scope.launch { snackbarHostState.showSnackbar(numberBlockedMessage) }
                                                }
                                            }
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    outlined = true,
                                )
                            }
                            // The same offer as the number's screen, which sat two
                            // scrolls down behind Open full detail.
                            val location = remember(resultNumber, homeRegion) { AreaCodeLookup.lookup(resultNumber, homeRegion) }
                            val blockableAreaCode = remember(resultNumber, homeRegion) { areaCodeBlock(resultNumber, homeRegion) }
                            if (blockableAreaCode != null && !blockButtons.visible && userRule && !lookupResult.isSpam) {
                                ShowBlockButtonsButton(blockButtons, CatYellow, Modifier.fillMaxWidth())
                            }
                            blockableAreaCode?.takeIf { blockButtons.visible }?.let { areaCode ->
                                val description =
                                    if (location != null) {
                                        stringResource(R.string.detail_block_area_code_description_location, areaCode.label, location)
                                    } else {
                                        stringResource(R.string.detail_block_area_code_description, areaCode.label)
                                    }
                                PremiumActionButton(
                                    label = stringResource(R.string.detail_block_area_code, areaCode.label),
                                    icon = Icons.Default.FilterAlt,
                                    color = CatYellow,
                                    onClick = {
                                        scope.launch {
                                            blockAreaCodeWithUndo(viewModel, snackbarHostState, resources, areaCode, description)
                                        }
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    outlined = true,
                                )
                            }
                        }
                    }

                    trace?.let { pipelineTrace ->
                        PipelineTraceSection(pipelineTrace)
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (lookupResult.isSpam && !blockButtons.visible) {
                            ShowBlockButtonsButton(blockButtons, CatRed, Modifier.weight(1f))
                        } else if (lookupResult.isSpam) {
                            PremiumActionButton(
                                label = stringResource(R.string.lookup_block),
                                icon = Icons.Default.Block,
                                color = CatRed,
                                onClick = {
                                    val repo = SpamRepository.getInstance(context)
                                    blockGuard(listOf(resultNumber)) {
                                        scope.launch {
                                            val message =
                                                try {
                                                    val blocked =
                                                        withContext(Dispatchers.IO) {
                                                            // The description becomes the block's note, which Lookup and
                                                            // the block log show; see lookupBlockNote for what isn't one.
                                                            repo
                                                                .blockNumber(resultNumber, lookupResult.type.ifEmpty { "spam" }, lookupBlockNote(lookupResult))
                                                                .also { if (it) BlockedCallEnder.afterBlock(context, resultNumber) }
                                                        }
                                                    if (blocked) {
                                                        hapticConfirm(context)
                                                        numberBlockedMessage
                                                    } else {
                                                        resources.getString(R.string.emergency_number_block_refused)
                                                    }
                                                } catch (_: Exception) {
                                                    resources.getString(R.string.lookup_block_failed)
                                                }
                                            snackbarHostState.showSnackbar(message)
                                        }
                                    }
                                },
                                modifier = Modifier.weight(1f),
                            )
                        }
                        // Report on every result: a number nothing flags yet is the one
                        // worth reporting, and More's Report spam number lands here.
                        // In India it sends nothing, so strict offline mode keeps it too.
                        if (!strictOffline || reportsToOperator) {
                            PremiumActionButton(
                                label = stringResource(R.string.lookup_report),
                                icon = Icons.Default.Flag,
                                color = CatGreen,
                                onClick = {
                                    hapticTick(context)
                                    // A number the user's own rule blocks keeps that rule as it is.
                                    val blockHere = !(userRule && lookupResult.isSpam)
                                    val report = {
                                        viewModel.reportSpam(resultNumber, lookupResult.type, blockHere = blockHere)?.let { reportRequestId = it }
                                        Unit
                                    }
                                    if (blockHere) blockGuard(listOf(resultNumber), report) else report()
                                },
                                modifier = Modifier.weight(1f),
                                outlined = true,
                            )
                        }
                        if (!lookupResult.isSpam) {
                            PremiumActionButton(
                                label = stringResource(R.string.lookup_mark_trusted),
                                icon = Icons.Default.VerifiedUser,
                                color = CatGreen,
                                onClick = { markNotSpam(resultNumber) },
                                modifier = Modifier.weight(1f),
                                outlined = true,
                            )
                        }
                    }

                    PremiumActionButton(
                        label = stringResource(R.string.lookup_open_detail),
                        icon = Icons.AutoMirrored.Filled.OpenInNew,
                        color = CatYellow,
                        onClick = { viewModel.openNumberDetail(resultNumber) },
                        modifier = Modifier.fillMaxWidth(),
                        outlined = true,
                    )
                }

                else -> {
                    LookupIdleCard()
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(16.dp),
        )
    }
}

@Composable
private fun LookupIdleCard() {
    PremiumCard(modifier = Modifier.fillMaxWidth(), accentColor = CatGreen) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.VerifiedUser,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = CatGreen,
                )
                Text(
                    text = stringResource(R.string.lookup_idle_title),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    color = CatText,
                )
            }
            LookupHintRow(
                icon = Icons.Default.Psychology,
                title = stringResource(R.string.lookup_idle_signal_title),
                subtitle = stringResource(R.string.lookup_idle_signal_body),
                accentColor = CatSubtext,
            )
            LookupHintRow(
                icon = Icons.Default.VerifiedUser,
                title = stringResource(R.string.lookup_idle_trusted_title),
                subtitle = stringResource(R.string.lookup_idle_trusted_body),
                accentColor = CatGreen,
            )
        }
    }
}

@Composable
private fun LookupProgressCard(
    number: String,
    location: String?,
) {
    PremiumCard(accentColor = CatYellow, modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(24.dp),
                    strokeWidth = 2.5.dp,
                    color = CatYellow,
                )
                Column {
                    Text(
                        stringResource(R.string.lookup_progress_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = CatText,
                    )
                    Text(
                        stringResource(R.string.lookup_progress_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = CatSubtext,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (number.isNotBlank()) {
                    StatusPill(text = PhoneFormatter.formatIsolated(number), color = CatYellow)
                }
                if (location != null) {
                    StatusPill(text = location, color = CatBlue)
                }
            }
        }
    }
}

@Composable
private fun LookupMessageCard(
    title: String,
    body: String,
    accentColor: Color,
    icon: ImageVector,
) {
    PremiumCard(accentColor = accentColor, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.padding(18.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            PremiumIconTile(icon = icon, color = accentColor)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = CatText)
                Text(body, style = MaterialTheme.typography.bodySmall, color = CatSubtext)
            }
        }
    }
}

@Composable
private fun LookupHintRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    accentColor: Color,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        PremiumIconTile(icon = icon, color = accentColor, size = 38.dp, iconSize = 18.dp)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium, color = CatText, fontWeight = FontWeight.SemiBold)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = CatSubtext)
        }
    }
}

@Composable
fun SpamScoreGauge(
    score: Int,
    isSpam: Boolean,
) {
    val animatedScore by animateFloatAsState(
        targetValue = score / 100f,
        animationSpec = tween(1000, easing = FastOutSlowInEasing),
        label = "gauge",
    )
    val color =
        when {
            score >= 70 -> CatRed
            score >= 40 -> CatPeach
            score > 0 -> CatYellow
            else -> CatGreen
        }
    val glowColor = if (isSpam) CatRed else CatGreen

    Box(
        modifier =
            Modifier
                .size(120.dp)
                .accentGlow(glowColor, 200f, 0.07f),
        contentAlignment = Alignment.Center,
    ) {
        val bgColor = CatOverlay.copy(alpha = 0.2f)
        Box(
            modifier =
                Modifier
                    .size(120.dp)
                    .drawBehind {
                        val stroke = Stroke(width = 12.dp.toPx(), cap = StrokeCap.Round)
                        drawArc(
                            color = bgColor,
                            startAngle = 135f,
                            sweepAngle = 270f,
                            useCenter = false,
                            style = stroke,
                            topLeft = Offset(6.dp.toPx(), 6.dp.toPx()),
                            size = Size(size.width - 12.dp.toPx(), size.height - 12.dp.toPx()),
                        )
                        drawArc(
                            color = color,
                            startAngle = 135f,
                            sweepAngle = 270f * animatedScore,
                            useCenter = false,
                            style = stroke,
                            topLeft = Offset(6.dp.toPx(), 6.dp.toPx()),
                            size = Size(size.width - 12.dp.toPx(), size.height - 12.dp.toPx()),
                        )
                    },
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("$score", fontSize = 28.sp, fontWeight = FontWeight.Bold, color = color)
            Text(
                if (isSpam) stringResource(R.string.lookup_spam) else stringResource(R.string.lookup_safe),
                style = MaterialTheme.typography.labelSmall,
                color = color,
            )
        }
    }
}

@Composable
fun DetailRow(
    label: String,
    value: String,
    icon: ImageVector? = null,
) {
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(vertical = 2.dp)
                .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodySmall,
            color = CatOverlay,
            modifier = Modifier.width(90.dp),
        )
        // The icon belongs to the value, so every row's label and value columns line up.
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = CatSubtext, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(value, style = MaterialTheme.typography.bodySmall, color = CatText)
    }
}

fun detectionIcon(source: String): ImageVector =
    when {
        "database" in source || "hot_list" in source -> Icons.Default.Storage
        "heuristic" in source || "hot_campaign" in source -> Icons.Default.Psychology
        "sms_content" in source || "spam_domain" in source -> Icons.Default.Sms
        "ml_scorer" in source -> Icons.Default.SmartToy
        "rcs_" in source -> Icons.Default.MarkChatRead
        "prefix" in source || "wildcard" in source -> Icons.Default.FilterAlt
        "stir" in source || "time" in source -> Icons.Default.VerifiedUser
        "neighbor" in source -> Icons.Default.NearMe
        "frequency" in source -> Icons.Default.Repeat
        "user" in source -> Icons.Default.Person
        "keyword" in source -> Icons.Default.TextFields
        "context_trust" in source -> Icons.Default.Handshake
        else -> Icons.Default.Warning
    }

@Suppress("DEPRECATION")
private fun haptic(
    context: android.content.Context,
    isSpam: Boolean,
) {
    // Honor the system "Touch feedback" setting.
    if (android.provider.Settings.System.getInt(
            context.contentResolver,
            android.provider.Settings.System.HAPTIC_FEEDBACK_ENABLED,
            1,
        ) == 0
    ) {
        return
    }
    try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(android.content.Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            val v = vm?.defaultVibrator
            v?.vibrate(VibrationEffect.createOneShot(if (isSpam) 100 else 30, if (isSpam) 200 else 50))
        } else {
            val v = context.getSystemService(android.content.Context.VIBRATOR_SERVICE) as? Vibrator
            v?.vibrate(VibrationEffect.createOneShot(if (isSpam) 100 else 30, if (isSpam) 200 else 50))
        }
    } catch (_: Exception) {
    }
}

private fun sanitizeLookupInput(input: String): String = sanitizePhoneNumberInput(input)

private fun normalizeLookupNumber(input: String): String = normalizePhoneNumberInput(input)

@Composable
private fun PipelineTraceSection(trace: com.sysadmindoc.callshield.data.checker.PipelineTrace) {
    var expanded by remember { mutableStateOf(false) }
    val activeEntries =
        trace.entries.filter {
            it.verdict != com.sysadmindoc.callshield.data.checker.PipelineTraceVerdict.PASS &&
                it.verdict != com.sysadmindoc.callshield.data.checker.PipelineTraceVerdict.DISABLED
        }

    Surface(
        shape = RoundedCornerShape(12.dp),
        color = SurfaceElevated,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Default.FilterAlt,
                        contentDescription = null,
                        tint = if (trace.hasConflict) CatYellow else CatBlue,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        stringResource(R.string.lookup_pipeline_trace),
                        style = MaterialTheme.typography.labelLarge,
                        color = CatText,
                    )
                    if (trace.hasConflict) {
                        Spacer(Modifier.width(6.dp))
                        StatusPill(stringResource(R.string.lookup_conflict), CatYellow)
                    }
                }
                androidx.compose.material3.TextButton(onClick = { expanded = !expanded }) {
                    Text(
                        if (expanded) {
                            stringResource(R.string.lookup_trace_hide)
                        } else {
                            stringResource(R.string.lookup_trace_show, activeEntries.size)
                        },
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
            if (expanded) {
                Spacer(Modifier.height(4.dp))
                trace.entries.forEach { entry ->
                    val (icon, tint, label) =
                        when (entry.verdict) {
                            com.sysadmindoc.callshield.data.checker.PipelineTraceVerdict.BLOCK -> {
                                Triple(Icons.Default.Block, CatRed, stringResource(R.string.lookup_trace_block))
                            }

                            com.sysadmindoc.callshield.data.checker.PipelineTraceVerdict.ALLOW -> {
                                Triple(Icons.Default.CheckCircle, CatGreen, stringResource(R.string.lookup_trace_allow))
                            }

                            com.sysadmindoc.callshield.data.checker.PipelineTraceVerdict.DISABLED -> {
                                Triple(Icons.Default.Close, CatOverlay, stringResource(R.string.lookup_trace_off))
                            }

                            com.sysadmindoc.callshield.data.checker.PipelineTraceVerdict.PASS -> {
                                Triple(Icons.Default.Remove, CatSubtext, stringResource(R.string.lookup_trace_pass))
                            }

                            com.sysadmindoc.callshield.data.checker.PipelineTraceVerdict.ERROR -> {
                                Triple(Icons.Default.Warning, CatRed, stringResource(R.string.lookup_trace_error))
                            }
                        }
                    Row(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(14.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            friendlyPipelineCheckerLabel(entry.checkerName),
                            style = MaterialTheme.typography.bodySmall,
                            color = tint,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            label,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = tint,
                        )
                    }
                }
            }
        }
    }
}

/** Toast-free presence check: ClipDescription can be inspected without reading clip data. */
internal fun clipboardHasText(context: android.content.Context): Boolean =
    try {
        val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        clipboard.hasPrimaryClip() &&
            clipboard.primaryClipDescription?.hasMimeType(android.content.ClipDescription.MIMETYPE_TEXT_PLAIN) == true
    } catch (_: Exception) {
        false
    }

private fun clipboardPhoneNumber(context: android.content.Context): String? {
    return try {
        val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        val clip =
            clipboard.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString() ?: return null
        val normalized = normalizeLookupNumber(clip)
        normalized.takeIf { filterAsciiDigits(it).length in 7..15 }
    } catch (_: Exception) {
        null
    }
}
