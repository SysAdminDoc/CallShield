package com.sysadmindoc.callshield.ui.screens.details

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.BlockReasoning
import com.sysadmindoc.callshield.data.CallerDisplayName
import com.sysadmindoc.callshield.data.CallerLabelText
import com.sysadmindoc.callshield.data.CommunityReportHistory
import com.sysadmindoc.callshield.data.PhoneFormatter
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.data.SmsBodyRedactor
import com.sysadmindoc.callshield.data.SourceDescriptions
import com.sysadmindoc.callshield.data.SpamRepository
import com.sysadmindoc.callshield.data.areacodes.AreaCodeLookup
import com.sysadmindoc.callshield.data.model.BlockedCall
import com.sysadmindoc.callshield.data.model.InboundOnlyNumber
import com.sysadmindoc.callshield.data.model.SpamNumber
import com.sysadmindoc.callshield.data.remote.ExternalLookup
import com.sysadmindoc.callshield.data.remote.RemoteLookupStatus
import com.sysadmindoc.callshield.data.remote.SpamLookupCategory
import com.sysadmindoc.callshield.domain.model.BlockReasonCode
import com.sysadmindoc.callshield.domain.model.SpamCheckResult
import com.sysadmindoc.callshield.service.NotificationHelper
import com.sysadmindoc.callshield.ui.MainViewModel
import com.sysadmindoc.callshield.ui.MessengerCallButton
import com.sysadmindoc.callshield.ui.MessengerCallOption
import com.sysadmindoc.callshield.ui.MessengerDefaultChooser
import com.sysadmindoc.callshield.ui.SecureWindow
import com.sysadmindoc.callshield.ui.ShowBlockButtonsButton
import com.sysadmindoc.callshield.ui.areaCodeBlock
import com.sysadmindoc.callshield.ui.blockAreaCodeWithUndo
import com.sysadmindoc.callshield.ui.friendlyMatchReasonLabel
import com.sysadmindoc.callshield.ui.rememberBlockButtons
import com.sysadmindoc.callshield.ui.rememberBlockGuard
import com.sysadmindoc.callshield.ui.rememberHomeRegion
import com.sysadmindoc.callshield.ui.rememberMessengerCallOptions
import com.sysadmindoc.callshield.ui.rememberNumberPlace
import com.sysadmindoc.callshield.ui.rememberPredictiveBack
import com.sysadmindoc.callshield.ui.rememberReportsToOperator
import com.sysadmindoc.callshield.ui.screens.lookup.SpamScoreGauge
import com.sysadmindoc.callshield.ui.screens.lookup.detectionIcon
import com.sysadmindoc.callshield.ui.screens.main.TrustedPhotoAvatar
import com.sysadmindoc.callshield.ui.showReportOutcome
import com.sysadmindoc.callshield.ui.startMessengerCall
import com.sysadmindoc.callshield.ui.theme.*
import com.sysadmindoc.callshield.util.copyToClipboard
import com.sysadmindoc.callshield.util.launchViewUrlSafely
import com.sysadmindoc.callshield.util.localizedDateTimeFormat
import com.sysadmindoc.callshield.util.startActivitySafely
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.*

private val NANP_REGIONS = setOf("US", "CA", "PR", "VI", "GU", "AS", "MP")

@Composable
fun NumberDetailScreen(
    number: String,
    viewModel: MainViewModel,
    onBack: () -> Unit,
) {
    val backGesture = rememberPredictiveBack(onBack = onBack)
    val context = LocalContext.current
    val numberCalls by
        remember(number) { viewModel.observeBlockedCallsForNumber(number) }
            .collectAsStateWithLifecycle(initialValue = emptyList<BlockedCall>())
    val dbEntry by
        remember(number) { viewModel.observeSpamNumber(number) }
            .collectAsStateWithLifecycle(initialValue = null)
    val userBlocked by viewModel.userBlockedNumbers.collectAsStateWithLifecycle()
    val hidesBlockButtons by viewModel.hidesBlockButtons.collectAsStateWithLifecycle()
    val blockButtons = rememberBlockButtons(hidesBlockButtons)
    val blockGuard = rememberBlockGuard(viewModel)
    // Online-only actions (reports, the web lookup) are hidden in strict offline mode.
    val strictOffline by viewModel.strictOfflineEnabled.collectAsStateWithLifecycle()
    // Call buttons for the messengers installed and switched on (#57).
    val messengersOff by viewModel.messengerCallsOff.collectAsStateWithLifecycle()
    val messengers = rememberMessengerCallOptions(messengersOff)
    val messengerDefaults by viewModel.messengerCallDefaults.collectAsStateWithLifecycle()
    val messengerKey = remember(number) { viewModel.messengerCallKey(number) }

    val forms = remember(number) { viewModel.lookupForms(number) }
    // Counts up once "Keep private" copied the contact and on each return after
    // that, so the private name takes over when the contact is gone.
    var keptPrivate by remember(number) { mutableIntStateOf(0) }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, context, number, forms) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    if (keptPrivate > 0) keptPrivate++
                    NotificationHelper.cancelBlockedNotificationForNumber(
                        context = context.applicationContext,
                        number = number,
                        equivalentForms = forms,
                    )
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val isBlocked = userBlocked.any { it.number in forms }
    val inboundOnly by viewModel.inboundOnlyNumbers.collectAsStateWithLifecycle()
    val inboundOnlyMark = inboundOnly.firstOrNull { it.number in forms }
    val canMarkInboundOnly = remember(number) { InboundOnlyNumber.canMark(number) }
    val callCount = numberCalls.count { it.isCall }
    val smsCount = numberCalls.count { !it.isCall }
    val firstSeen = numberCalls.minByOrNull { it.timestamp }?.timestamp
    val lastSeen = numberCalls.maxByOrNull { it.timestamp }?.timestamp
    val dateFormat = remember(context) { localizedDateTimeFormat(context, withYear = true) }
    val homeRegion = rememberHomeRegion()
    val location = remember(number, homeRegion) { AreaCodeLookup.lookup(number, homeRegion) }
    val numberPlace = rememberNumberPlace(number, homeRegion)
    val blockableAreaCode = remember(number, homeRegion) { areaCodeBlock(number, homeRegion) }
    val areaCode = blockableAreaCode?.label
    val copiedMessage = stringResource(R.string.detail_copied)
    val numberBlockedMessage = stringResource(R.string.detail_number_blocked)
    val numberUnblockedMessage = stringResource(R.string.detail_number_unblocked)
    val clipLabelPhone = stringResource(R.string.clip_label_phone)
    val blockedFromDetail = stringResource(R.string.detail_blocked_from_detail)
    val whitelistedFromDetail = stringResource(R.string.detail_whitelisted_from_detail)
    val blockAreaCodeDescription =
        areaCode?.let { code ->
            if (location != null) {
                stringResource(R.string.detail_block_area_code_description_location, code, location)
            } else {
                stringResource(R.string.detail_block_area_code_description, code)
            }
        }
    val reportIssueUrl = reportIssueUrl(context.resources, number, numberCalls.size)
    val myReports by viewModel.communityReports.collectAsStateWithLifecycle()
    val lastReport = remember(myReports, forms) { CommunityReportHistory.lastSpamReport(myReports, forms) }
    val reportsToOperator = rememberReportsToOperator()
    val reportNote =
        when {
            // Both notes are about CallShield's own reports, which India doesn't send.
            reportsToOperator -> {
                null
            }

            isListedInSharedDatabase(dbEntry, System.currentTimeMillis()) -> {
                stringResource(R.string.detail_report_note_listed)
            }

            lastReport != null -> {
                stringResource(R.string.detail_report_note_reported, dateFormat.format(Date(lastReport.reportedAt)))
            }

            else -> {
                null
            }
        }

    // The caller's name: a saved contact's first, then the private name the user
    // gave the number on the trusted list (see CallerDisplayName).
    var contactName by remember(number) { mutableStateOf<String?>(null) }
    var privateName by remember(number) { mutableStateOf<String?>(null) }
    var trustedExtras by remember(number) { mutableStateOf<com.sysadmindoc.callshield.data.model.WhitelistEntry?>(null) }
    // What an imported caller label list says about the number.
    var callerLabel by remember(number) { mutableStateOf<String?>(null) }
    LaunchedEffect(context.applicationContext, number, keptPrivate) {
        contactName =
            withContext(Dispatchers.IO) {
                CallerDisplayName.contactName(context.applicationContext, number)
            }
        privateName = lookupIoOrNull { SpamRepository.getInstance(context).privateNameFor(number) }
        // The trusted entry's question to ask (#53) and photo (#60).
        trustedExtras = lookupIoOrNull { SpamRepository.getInstance(context).trustedEntryFor(number) }
        callerLabel =
            lookupIoOrNull {
                CallerLabelText.line(context.applicationContext, SpamRepository.getInstance(context).callerLabelFor(number))
            }
    }

    // Live spam check result — keyed on number so a deep link that changes the
    // number in place (tapping a notification while another detail is open)
    // doesn't show the previous number's gauge/reputation.
    var liveResult by remember(number) { mutableStateOf<SpamCheckResult?>(null) }
    // Asked again when the never-calls mark changes, since it decides the verdict.
    LaunchedEffect(number, inboundOnlyMark != null) {
        try {
            liveResult = withContext(Dispatchers.IO) { SpamRepository.getInstance(context).isSpam(number, realtimeCall = false) }
        } catch (_: Exception) {
            liveResult = null
        }
    }

    // Multi-source lookup
    var webResult by remember(number) { mutableStateOf<ExternalLookup.MultiLookupResult?>(null) }
    var webLoading by remember(number) { mutableStateOf(false) }
    var webFailed by remember(number) { mutableStateOf(false) }
    val phoneBlock by viewModel.phoneBlockLookupEnabled.collectAsStateWithLifecycle()
    // PhoneBlock wants the country code, which the phone's region supplies (#77).
    val international =
        remember(number, phoneBlock) {
            if (phoneBlock) PhoneIdentityCanonicalizer.fromContext(context).canonicalizePhone(number) else null
        }
    val asksPhoneBlock = ExternalLookup.asksPhoneBlock(phoneBlock, number, international)
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val undoLabel = stringResource(R.string.detail_undo)
    // Saved, so a tap's result still shows after a rotation.
    var reportRequestId by rememberSaveable(number) { mutableStateOf<Long?>(null) }
    // A second Not spam here restarts the first one's wait, so the last tap is the only one to show.
    var notSpamRequestId by rememberSaveable(number) { mutableStateOf<Long?>(null) }
    val notSpamPending = stringResource(R.string.detail_not_spam_pending)
    val inboundOnlyMarkedMessage = stringResource(R.string.inbound_only_marked)
    val inboundOnlyRemovedMessage = stringResource(R.string.inbound_only_removed)
    val trustedMessage = stringResource(R.string.detail_trusted)
    val alreadyTrustedMessage = stringResource(R.string.detail_already_trusted)

    // The detail replaces the tab shell, so no Scaffold pads it for the edge-to-edge
    // window: without this the header ran under the status bar and the Undo
    // snackbar sat under the navigation bar, where a tap on Undo hit the bar.
    Box(
        modifier =
            Modifier
                .fillMaxSize()
                .then(backGesture)
                .background(Black)
                .safeDrawingPadding(),
    ) {
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.cd_back), tint = CatText)
                }
                Spacer(Modifier.width(4.dp))
                Text(
                    stringResource(R.string.detail_number_details),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = CatText,
                )
                // Copy button
                IconButton(onClick = {
                    context.copyToClipboard(clipLabelPhone, number, copiedMessage)
                }) { Icon(Icons.Default.ContentCopy, stringResource(R.string.cd_copy), tint = CatSubtext) }
            }
            SectionHeader(stringResource(R.string.detail_phone_number), CatSubtext)
            trustedExtras?.photoFile?.takeIf { it.isNotBlank() }?.let { photo -> TrustedPhotoAvatar(photo, 72.dp) }
            CallerDisplayName.pick(contactName, privateName)?.let { name ->
                Text(name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, color = CatGreen)
                if (contactName == null) {
                    SecureWindow()
                    Text(stringResource(R.string.caller_private_name_caption), style = MaterialTheme.typography.labelSmall, color = CatSubtext)
                }
            }
            trustedExtras?.reminder?.takeIf { it.isNotBlank() }?.let { question ->
                SecureWindow()
                Text(stringResource(R.string.trusted_reminder_line, question), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = CatText)
            }
            Text(
                PhoneFormatter.formatIsolated(number),
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold,
                color = CatText,
            )
            Text(
                numberPlace?.place ?: PhoneFormatter.formatWithCountryCodeIsolated(number),
                style = MaterialTheme.typography.bodyLarge,
                color = CatSubtext,
            )
            numberPlace?.carrier?.let { firstCarrier ->
                Text(stringResource(R.string.detail_original_carrier, firstCarrier), style = MaterialTheme.typography.bodyMedium, color = CatSubtext)
                Text(stringResource(R.string.detail_original_carrier_note), style = MaterialTheme.typography.labelSmall, color = CatOverlay)
            }
            callerLabel?.let { line ->
                Text(line, style = MaterialTheme.typography.bodyMedium, color = CatMauve)
            }

            // Lead with a concise verdict. The score remains secondary evidence.
            liveResult?.let { r ->
                val reasoning =
                    remember(context, r.reasonCode, r.matchSource, r.description, r.confidence) {
                        BlockReasoning.explain(
                            context = context,
                            reasonCode = r.reasonCode,
                            matchSource = r.matchSource,
                            description = r.description,
                            confidence = r.confidence,
                        )
                    }
                val accent = if (r.isSpam) CatRed else CatGreen
                PremiumCard(accentColor = accent) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            if (r.isSpam) {
                                SpamScoreGauge(score = r.confidence, isSpam = true)
                            } else {
                                Icon(
                                    imageVector = Icons.Default.VerifiedUser,
                                    contentDescription = null,
                                    tint = accent,
                                    modifier = Modifier.size(72.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    stringResource(
                                        if (r.isSpam) R.string.detail_high_risk else R.string.detail_no_risk,
                                    ),
                                    style = MaterialTheme.typography.headlineSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = accent,
                                )
                                if (r.isSpam) {
                                    val categoryPolicy =
                                        remember(r.matchSource) {
                                            com.sysadmindoc.callshield.data.CategoryCallPolicy
                                                .parseMatchSource(r.matchSource)
                                        }
                                    val sourceLabel =
                                        if (categoryPolicy == null) {
                                            friendlyMatchReasonLabel(r.reasonCode.wireValue)
                                        } else {
                                            stringResource(
                                                R.string.detail_category_action_source,
                                                stringResource(categoryPolicy.category.stringResId),
                                                stringResource(categoryPolicy.action.labelResId),
                                            )
                                        }
                                    Text(sourceLabel, style = MaterialTheme.typography.bodyMedium, color = CatSubtext)
                                }
                                if (isBlocked) {
                                    Text(
                                        stringResource(R.string.detail_currently_blocked).uppercase(),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = CatRed,
                                    )
                                }
                            }
                        }
                        if (r.stoppedByContactsOnly) {
                            Text(
                                stringResource(R.string.contacts_only_would_block),
                                style = MaterialTheme.typography.bodyMedium,
                                color = CatText,
                            )
                        }
                        if (reasoning.bullets.isNotEmpty()) {
                            GradientDivider(color = accent)
                            reasoning.bullets.take(3).forEach { bullet ->
                                Row(modifier = Modifier.padding(vertical = 2.dp)) {
                                    Icon(
                                        Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = accent,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(bullet, style = MaterialTheme.typography.bodySmall, color = CatSubtext)
                                }
                            }
                        }
                    }
                }
            }

            PremiumCard {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    SectionHeader(stringResource(R.string.detail_take_action), CatGreen)
                    Text(stringResource(R.string.detail_take_action_desc), style = MaterialTheme.typography.bodySmall, color = CatSubtext)
                    // Block gets a row of its own: three weighted buttons broke "Report"
                    // and "Unblock" mid-word on 360dp phones. Unblock never hides.
                    if (isBlocked || blockButtons.visible) {
                        PremiumActionButton(
                            label = stringResource(if (isBlocked) R.string.detail_unblock else R.string.detail_block),
                            icon = if (isBlocked) Icons.Default.CheckCircle else Icons.Default.Block,
                            color = CatRed,
                            onClick = {
                                if (isBlocked) {
                                    // By number, so a block saved in another spelling of it goes too.
                                    viewModel.unblockByNumber(number)
                                    hapticTick(context)
                                    Toast.makeText(context, numberUnblockedMessage, Toast.LENGTH_SHORT).show()
                                } else {
                                    blockGuard(listOf(number)) {
                                        viewModel.blockNumber(number, "spam", blockedFromDetail)
                                        hapticConfirm(context)
                                        Toast.makeText(context, numberBlockedMessage, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        ShowBlockButtonsButton(blockButtons, CatRed, Modifier.fillMaxWidth())
                    }
                    NumberReportActions(
                        note = reportNote,
                        onReport = {
                            hapticTick(context)
                            val report = {
                                viewModel.reportSpam(number, dbEntry?.type ?: liveResult?.type ?: "spam", blockHere = !isBlocked)?.let {
                                    reportRequestId = it
                                }
                                Unit
                            }
                            if (isBlocked) report() else blockGuard(listOf(number), report)
                        },
                        onCall = {
                            context.startActivitySafely(
                                Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number")).apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) },
                            )
                        },
                        onReportOnGitHub = { context.launchViewUrlSafely(reportIssueUrl) },
                        online = !strictOffline,
                        reportsToOperator = reportsToOperator,
                        messengers = messengers,
                        preferredMessenger = messengerDefaults[messengerKey],
                        onMessengerCall = { option -> context.startMessengerCall(coroutineScope, option.app, option.label, number) },
                        onChooseDefault = { packageName -> viewModel.setMessengerCallDefault(number, packageName) },
                    )
                    if (blockableAreaCode != null && blockButtons.visible) {
                        PremiumActionButton(
                            label = stringResource(R.string.detail_block_area_code, blockableAreaCode.label),
                            icon = Icons.Default.FilterAlt,
                            color = CatYellow,
                            onClick = {
                                coroutineScope.launch {
                                    blockAreaCodeWithUndo(
                                        viewModel,
                                        snackbarHostState,
                                        context.resources,
                                        blockableAreaCode,
                                        blockAreaCodeDescription.orEmpty(),
                                    )
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            outlined = true,
                        )
                    } else if (blockableAreaCode != null && isBlocked) {
                        // Unblock took Block's place above, so the area code block needs its own way back.
                        ShowBlockButtonsButton(blockButtons, CatYellow, Modifier.fillMaxWidth())
                    }
                    if (canMarkInboundOnly || inboundOnlyMark != null) {
                        PremiumActionButton(
                            label = stringResource(if (inboundOnlyMark != null) R.string.inbound_only_unmark else R.string.inbound_only_mark),
                            icon = if (inboundOnlyMark != null) Icons.Default.Call else Icons.Default.PhoneDisabled,
                            color = CatPeach,
                            onClick = {
                                val removed = inboundOnlyMark
                                coroutineScope.launch {
                                    if (removed != null) {
                                        viewModel.unmarkInboundOnly(number)
                                        hapticTick(context)
                                        val result =
                                            snackbarHostState.showSnackbar(
                                                message = inboundOnlyRemovedMessage,
                                                actionLabel = undoLabel,
                                                duration = SnackbarDuration.Short,
                                            )
                                        if (result == SnackbarResult.ActionPerformed) viewModel.restoreInboundOnly(removed)
                                    } else if (viewModel.markInboundOnly(number) != null) {
                                        hapticConfirm(context)
                                        val result =
                                            snackbarHostState.showSnackbar(
                                                message = inboundOnlyMarkedMessage,
                                                actionLabel = undoLabel,
                                                duration = SnackbarDuration.Short,
                                            )
                                        if (result == SnackbarResult.ActionPerformed) viewModel.unmarkInboundOnly(number)
                                    }
                                }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            outlined = true,
                        )
                        Text(
                            stringResource(R.string.inbound_only_mark_desc),
                            style = MaterialTheme.typography.bodySmall,
                            color = CatSubtext,
                        )
                    }
                }
            }

            // Stats
            PremiumCard {
                Column(modifier = Modifier.padding(16.dp)) {
                    SectionHeader(stringResource(R.string.detail_statistics), color = CatBlue)
                    Spacer(Modifier.height(8.dp))
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        StatChip(stringResource(R.string.detail_calls), callCount.toString(), CatRed)
                        StatChip(stringResource(R.string.detail_sms), smsCount.toString(), CatMauve)
                        StatChip(stringResource(R.string.detail_total), numberCalls.size.toString(), CatBlue)
                    }
                    dbEntry?.let { databaseEntry ->
                        Spacer(Modifier.height(12.dp))
                        GradientDivider()
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            StatusPill(
                                text = databaseEntry.type.replaceFirstChar { it.uppercase() },
                                color = CatRed,
                                horizontalPadding = 10.dp,
                                verticalPadding = 6.dp,
                                textStyle = MaterialTheme.typography.labelSmall,
                            )
                            StatusPill(
                                text =
                                    pluralStringResource(
                                        R.plurals.detail_reports_count_plural,
                                        databaseEntry.reports,
                                        databaseEntry.reports,
                                    ),
                                color = CatPeach,
                                horizontalPadding = 10.dp,
                                verticalPadding = 6.dp,
                                textStyle = MaterialTheme.typography.labelSmall,
                            )
                        }
                        if (databaseEntry.description.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                SourceDescriptions.readable(context, databaseEntry.description),
                                color = CatSubtext,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }

            // Timeline
            if (firstSeen != null) {
                PremiumCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        SectionHeader(stringResource(R.string.detail_timeline), color = CatLavender)
                        Spacer(Modifier.height(8.dp))
                        TimelineRow(stringResource(R.string.detail_first_seen), dateFormat.format(Date(firstSeen)))
                        if (lastSeen != null && lastSeen != firstSeen) {
                            TimelineRow(stringResource(R.string.detail_last_seen), dateFormat.format(Date(lastSeen)))
                        }
                        val reasons = numberCalls.map { it.reasonCode }.filterNot { it == com.sysadmindoc.callshield.domain.model.BlockReasonCode.UNKNOWN }.distinct()
                        if (reasons.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            GradientDivider()
                            Spacer(Modifier.height(8.dp))
                            Text(stringResource(R.string.detail_match_reasons), style = MaterialTheme.typography.labelMedium, color = CatOverlay)
                            reasons.forEach { reasonCode ->
                                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 1.dp)) {
                                    Icon(detectionIcon(reasonCode.wireValue), null, tint = CatPeach, modifier = Modifier.size(14.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(friendlyMatchReasonLabel(reasonCode.wireValue), style = MaterialTheme.typography.bodySmall, color = CatPeach)
                                }
                            }
                        }
                    }
                }
            }

            // Recent activity
            if (numberCalls.isNotEmpty()) {
                PremiumCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        SectionHeader(stringResource(R.string.detail_recent_activity), color = CatTeal)
                        Spacer(Modifier.height(8.dp))
                        numberCalls.take(10).forEach { call ->
                            Row(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    if (call.isCall) Icons.Default.Phone else Icons.Default.Sms,
                                    null,
                                    tint = if (call.isCall) CatRed else CatMauve,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(dateFormat.format(Date(call.timestamp)), style = MaterialTheme.typography.bodySmall, color = CatSubtext, modifier = Modifier.weight(1f))
                                if (call.confidence < 100) Text("${call.confidence}%", style = MaterialTheme.typography.labelSmall, color = CatOverlay)
                            }
                            val redactedSmsBody =
                                remember(call.smsBody) {
                                    SmsBodyRedactor.redactForPreview(call.smsBody)
                                }
                            if (redactedSmsBody != null) {
                                Text(
                                    redactedSmsBody,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CatSubtext.copy(alpha = 0.7f),
                                    maxLines = 2,
                                    modifier = Modifier.padding(start = 24.dp),
                                )
                            }
                        }
                    }
                }
            }

            // Multi-source online lookup
            if (!strictOffline) {
                PremiumCard {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SectionHeader(stringResource(R.string.detail_online_lookup), color = CatBlue)
                            Spacer(Modifier.weight(1f))
                            if (webResult == null) {
                                PremiumActionButton(
                                    label = stringResource(R.string.detail_check_sources),
                                    icon = Icons.Default.Search,
                                    color = CatBlue,
                                    onClick = {
                                        webLoading = true
                                        webFailed = false
                                        coroutineScope.launch {
                                            // Leaving the page cancels this, and that ends it here: it isn't a failure to show.
                                            val result = lookupIoOrNull { ExternalLookup.lookupAll(number, phoneBlock, international) }
                                            // Offline / DNS failure used to leave the
                                            // card looking like it had never run.
                                            if (result == null) webFailed = true else webResult = result
                                            webLoading = false
                                        }
                                    },
                                    enabled = !webLoading,
                                    loading = webLoading,
                                    outlined = true,
                                )
                            }
                        }
                        if (webFailed) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                stringResource(R.string.detail_check_sources_failed),
                                style = MaterialTheme.typography.labelSmall,
                                color = CatPeach,
                            )
                        }
                        if (webLoading) {
                            Spacer(Modifier.height(8.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = CatBlue)
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    stringResource(if (asksPhoneBlock) R.string.detail_checking_sources_both else R.string.detail_checking_sources),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = CatSubtext,
                                )
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            stringResource(R.string.detail_lookup_privacy_note),
                            style = MaterialTheme.typography.labelSmall,
                            color = CatOverlay,
                        )
                        webResult?.let { wr ->
                            Spacer(Modifier.height(8.dp))
                            if (wr.totalReports > 0) {
                                val reportCount =
                                    pluralStringResource(
                                        R.plurals.detail_reports_count_plural,
                                        wr.totalReports,
                                        wr.totalReports,
                                    )
                                val sourceCount =
                                    pluralStringResource(
                                        R.plurals.detail_sources_count_plural,
                                        wr.reportingSources,
                                        wr.reportingSources,
                                    )
                                Text(
                                    stringResource(R.string.detail_reports_across_sources, reportCount, sourceCount),
                                    color = CatRed,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            } else if (wr.isSpam) {
                                // A verdict without a count, which is what SkipCalls gives.
                                val flaggingSources = wr.sources.count { src -> src.isSpam }
                                Text(
                                    stringResource(
                                        R.string.detail_flagged_by_sources,
                                        pluralStringResource(R.plurals.detail_sources_count_plural, flaggingSources, flaggingSources),
                                    ),
                                    color = CatRed,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            } else {
                                val hasUncategorizedSource = wr.sources.any { src -> src.status == RemoteLookupStatus.UNCATEGORIZED }
                                val hasCleanSource = wr.sources.any { src -> src.status == RemoteLookupStatus.CLEAN }
                                Text(
                                    stringResource(
                                        if (hasUncategorizedSource) {
                                            R.string.remote_lookup_status_uncategorized
                                        } else if (hasCleanSource) {
                                            R.string.detail_clean_all_sources
                                        } else {
                                            R.string.detail_no_definitive_source_result
                                        },
                                    ),
                                    // A lookup that failed everywhere isn't a clean result.
                                    color = if (hasCleanSource && !hasUncategorizedSource) CatGreen else CatSubtext,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            Spacer(Modifier.height(4.dp))
                            wr.sources.forEach { src ->
                                val isFallback = src.status.isFallback
                                Row(modifier = Modifier.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        when {
                                            src.isSpam -> Icons.Default.Warning
                                            src.status == RemoteLookupStatus.UNCATEGORIZED -> Icons.Default.Info
                                            isFallback -> Icons.Default.Info
                                            else -> Icons.Default.CheckCircle
                                        },
                                        null,
                                        tint =
                                            when {
                                                src.isSpam -> CatRed
                                                src.status == RemoteLookupStatus.UNCATEGORIZED -> CatSubtext
                                                isFallback -> CatSubtext
                                                else -> CatGreen
                                            },
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(src.source, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(90.dp))
                                    Text(
                                        when {
                                            src.reports > 0 -> {
                                                pluralStringResource(
                                                    R.plurals.detail_reports_count_label,
                                                    src.reports,
                                                    src.reports,
                                                )
                                            }

                                            src.isSpam -> {
                                                stringResource(R.string.detail_flagged)
                                            }

                                            else -> {
                                                remoteLookupStatusLabel(src)
                                            }
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = CatSubtext,
                                    )
                                }
                            }
                            WebLookupNotes(wr)
                        }
                    }
                }
            }

            CompanyLookupLink(number)

            // The spam report is the Report button up top. Its result, and this
            // one's, shows as a snackbar, which stays in view wherever the
            // screen is scrolled.
            val notSpamOutcome by viewModel.notSpamOutcome.collectAsStateWithLifecycle()
            PremiumActionButton(
                label = stringResource(R.string.detail_not_spam),
                icon = Icons.Default.ThumbUp,
                color = CatGreen,
                onClick = {
                    hapticTick(context)
                    val requestId = viewModel.scheduleNotSpam(number)
                    notSpamRequestId = requestId
                    // Snackbars queue, and the not-spam report goes out five
                    // seconds after this tap, so Undo can't wait behind a
                    // report result. Clearing the result cancels one still
                    // waiting for its turn; dismissing ends the one showing.
                    viewModel.clearNotSpamOutcome()
                    viewModel.clearReportOutcome()
                    snackbarHostState.currentSnackbarData?.dismiss()
                    coroutineScope.launch {
                        val result =
                            snackbarHostState.showSnackbar(
                                message = notSpamPending,
                                actionLabel = undoLabel,
                                duration = SnackbarDuration.Short,
                            )
                        if (result == SnackbarResult.ActionPerformed) {
                            viewModel.undoNotSpam(requestId)
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                outlined = true,
            )
            LaunchedEffect(notSpamOutcome, notSpamRequestId) {
                notSpamOutcome?.let { outcome ->
                    if (outcome.requestId == notSpamRequestId) {
                        // A long accessibility timeout can keep the Undo snackbar up
                        // past the wait. The tap has gone out, so end it first.
                        snackbarHostState.currentSnackbarData?.takeIf { it.visuals.message == notSpamPending }?.dismiss()
                        snackbarHostState.showSnackbar(viewModel.contributeMessage(outcome.result))
                    }
                    viewModel.clearNotSpamOutcome(outcome)
                }
            }
            // Report's result, with Undo for the block it added on this phone.
            // One from another visit (the user went back before it arrived,
            // or while its message showed) is dropped, not shown here.
            val reportOutcome by viewModel.reportOutcome.collectAsStateWithLifecycle()
            LaunchedEffect(reportOutcome, reportRequestId) {
                reportOutcome?.let { outcome ->
                    if (outcome.requestId == reportRequestId) showReportOutcome(viewModel, snackbarHostState, context.resources, outcome)
                    viewModel.clearReportOutcome(outcome)
                }
            }

            val homeRegion =
                remember {
                    com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
                        .cachedFromContext(context)
                        .homeRegionIso
                }
            val nanpRegion = homeRegion != null && homeRegion in NANP_REGIONS

            if (nanpRegion) {
                PremiumActionButton(
                    label = stringResource(R.string.detail_report_carrier),
                    icon = Icons.Default.Sms,
                    color = CatBlue,
                    onClick = {
                        hapticTick(context)
                        context.startActivitySafely(
                            Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:7726")).apply {
                                putExtra("sms_body", number)
                            },
                        )
                    },
                    modifier = Modifier.fillMaxWidth(),
                    outlined = true,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PremiumActionButton(
                    label = stringResource(R.string.detail_ftc_complaint),
                    icon = Icons.Default.Gavel,
                    color = CatPeach,
                    onClick = {
                        hapticTick(context)
                        com.sysadmindoc.callshield.data.ReportFraudHelper
                            .report(context, number)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    outlined = true,
                )
                // Android 13 and later confirm the copy with their own card, and a
                // toast with this over the FTC page landed on top of it.
                Text(
                    stringResource(R.string.detail_ftc_complaint_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = CatSubtext,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }

            // Whitelist and share actions
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PremiumActionButton(
                    label = stringResource(R.string.detail_whitelist),
                    icon = Icons.Default.CheckCircle,
                    color = CatGreen,
                    onClick = {
                        coroutineScope.launch {
                            val before = viewModel.trustUndoable(number, whitelistedFromDetail) ?: return@launch
                            hapticConfirm(context)
                            if (before.trusted) {
                                snackbarHostState.showSnackbar(alreadyTrustedMessage)
                                return@launch
                            }
                            val result = snackbarHostState.showSnackbar(trustedMessage, actionLabel = undoLabel, duration = SnackbarDuration.Long)
                            if (result == SnackbarResult.ActionPerformed) viewModel.undoDecision(before)
                        }
                    },
                    modifier = Modifier.weight(1f),
                    outlined = true,
                )
                PremiumActionButton(
                    label = stringResource(R.string.detail_share),
                    icon = Icons.Default.Share,
                    color = CatYellow,
                    onClick = {
                        viewModel.shareAsSpam(number, dbEntry?.type ?: liveResult?.type ?: "")
                    },
                    modifier = Modifier.weight(1f),
                    outlined = true,
                )
            }

            if (contactName != null && !isBlocked) {
                KeepPrivateRow(number, keep = viewModel::keepPrivate, onKept = { keptPrivate++ })
            }

            // A wrongly flagged number, shared without an account and without
            // anything from messages, contacts or the call log (FalsePositiveReport).
            liveResult?.takeIf { it.isSpam }?.let { flagged ->
                PremiumActionButton(
                    label = stringResource(R.string.detail_share_false_alarm),
                    icon = Icons.Default.ReportGmailerrorred,
                    color = CatBlue,
                    onClick = {
                        hapticTick(context)
                        coroutineScope.launch {
                            val text = viewModel.falsePositiveReportText(number, flagged)
                            val send =
                                Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, text)
                                }
                            context.startActivitySafely(Intent.createChooser(send, null))
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    outlined = true,
                )
            }
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
        )
    }
}

/**
 * Whether [row] is a live row of the shared database, which a report only
 * adds to. The user's own blocks, subscribed lists and the unverified hot
 * list don't count, and neither does a row whose evidence has run out, since
 * screening no longer uses it and a report is what brings it back.
 */
internal fun isListedInSharedDatabase(
    row: SpamNumber?,
    now: Long,
): Boolean =
    row != null &&
        NotificationHelper.isSharedDatabaseRow(row.source) &&
        row.source != BlockReasonCode.HOT_LIST.wireValue &&
        (row.evidenceExpiresAt == null || row.evidenceExpiresAt > now)

/**
 * The report row under Take action. Report sends the anonymous community
 * report. GitHub is the smaller choice under it, because it files a public
 * issue under the user's own account and nothing reads those into the
 * database. [note] says what's already known about the number before either
 * runs.
 *
 * Call sits beside Report. With messenger buttons (#57) it's filled, and the
 * messengers follow it; a number set to call in one of them gets that app's
 * button in Call's place, with Call moved down among the others.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NumberReportActions(
    note: String?,
    onReport: () -> Unit,
    onCall: () -> Unit,
    onReportOnGitHub: () -> Unit,
    // False in strict offline mode: both reports go over the network, so they're hidden (#62).
    online: Boolean = true,
    // In India Report opens a sheet about the operator instead of sending, so it needs no
    // network, and the public GitHub report goes away (OperatorReporting).
    reportsToOperator: Boolean = false,
    messengers: List<MessengerCallOption> = emptyList(),
    preferredMessenger: String? = null,
    onMessengerCall: (MessengerCallOption) -> Unit = {},
    onChooseDefault: (packageName: String?) -> Unit = {},
) {
    note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = CatSubtext) }
    val first = messengers.firstOrNull { it.app.packageName == preferredMessenger }
    val callButton: @Composable (Modifier, Boolean) -> Unit = { modifier, primary ->
        PremiumActionButton(
            label = stringResource(R.string.detail_call),
            icon = Icons.Default.Phone,
            color = if (messengers.isEmpty()) CatText else CatGreen,
            onClick = onCall,
            modifier = modifier,
            outlined = !primary,
        )
    }
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (online || reportsToOperator) {
            PremiumActionButton(
                label = stringResource(R.string.detail_report),
                icon = Icons.Default.Flag,
                color = CatRed,
                onClick = onReport,
                modifier = Modifier.weight(1f),
                outlined = true,
            )
        }
        if (first != null) {
            MessengerCallButton(first, onClick = { onMessengerCall(first) }, modifier = Modifier.weight(1f), primary = true)
        } else {
            callButton(Modifier.weight(1f), messengers.isNotEmpty())
        }
    }
    if (messengers.isNotEmpty()) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (first != null) callButton(Modifier, false)
            messengers.filter { it != first }.forEach { option ->
                MessengerCallButton(option, onClick = { onMessengerCall(option) })
            }
        }
        MessengerDefaultChooser(messengers, preferredMessenger, onChooseDefault)
    }
    if (online && !reportsToOperator) {
        TextButton(onClick = onReportOnGitHub) {
            Text(stringResource(R.string.detail_report_github), style = MaterialTheme.typography.labelMedium, color = CatSubtext)
        }
    }
}

/** A line for each source that flagged the number with a category, such as "SkipCalls: Flagged as scam". */
@Composable
internal fun WebLookupNotes(result: ExternalLookup.MultiLookupResult) {
    val flagged = result.sources.mapNotNull { src -> src.category?.let { category -> src.source to category } }
    if (flagged.isEmpty()) return
    Spacer(Modifier.height(4.dp))
    flagged.take(3).forEach { (source, category) ->
        Text(
            stringResource(webLookupNoteRes(category), source),
            style = MaterialTheme.typography.labelSmall,
            color = CatOverlay,
            maxLines = 1,
        )
    }
}

private fun webLookupNoteRes(category: SpamLookupCategory): Int =
    when (category) {
        SpamLookupCategory.SCAM -> R.string.detail_web_note_scam
        SpamLookupCategory.ROBOCALL -> R.string.detail_web_note_robocall
        SpamLookupCategory.TELEMARKETER -> R.string.detail_web_note_telemarketer
        SpamLookupCategory.FRAUD -> R.string.detail_web_note_fraud
    }

@Composable
private fun remoteLookupStatusLabel(source: ExternalLookup.SourceResult): String = stringResource(remoteLookupStatusStringRes(source.status))

private fun remoteLookupStatusStringRes(status: RemoteLookupStatus): Int =
    when (status) {
        RemoteLookupStatus.FOUND -> {
            R.string.remote_lookup_status_found
        }

        RemoteLookupStatus.CLEAN -> {
            R.string.remote_lookup_status_clean
        }

        RemoteLookupStatus.UNCATEGORIZED -> {
            R.string.remote_lookup_status_uncategorized
        }

        RemoteLookupStatus.DISABLED -> {
            R.string.remote_lookup_status_disabled
        }

        RemoteLookupStatus.INVALID_INPUT -> {
            R.string.remote_lookup_status_invalid_input
        }

        RemoteLookupStatus.TIMEOUT -> {
            R.string.remote_lookup_status_timeout
        }

        RemoteLookupStatus.RATE_LIMITED -> {
            R.string.remote_lookup_status_rate_limited
        }

        RemoteLookupStatus.HTTP_ERROR -> {
            R.string.remote_lookup_status_http_error
        }

        RemoteLookupStatus.EMPTY_BODY -> {
            R.string.remote_lookup_status_empty_body
        }

        RemoteLookupStatus.BODY_TOO_LARGE -> {
            R.string.remote_lookup_status_body_too_large
        }

        RemoteLookupStatus.UNREADABLE_BODY -> {
            R.string.remote_lookup_status_unreadable_body
        }

        RemoteLookupStatus.PARSE_ERROR -> {
            R.string.remote_lookup_status_parse_error
        }

        RemoteLookupStatus.UNAVAILABLE -> {
            R.string.remote_lookup_status_unavailable
        }

        RemoteLookupStatus.OFFLINE_MODE -> {
            R.string.remote_lookup_status_offline_mode
        }
    }

@Composable
fun StatChip(
    label: String,
    value: String,
    color: androidx.compose.ui.graphics.Color,
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(value, style = MaterialTheme.typography.titleLarge.copy(letterSpacing = 0.sp), fontWeight = FontWeight.Bold, color = color)
        Text(label, style = MaterialTheme.typography.labelSmall, color = CatSubtext)
    }
}

@Composable
fun TimelineRow(
    label: String,
    value: String,
) {
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = CatOverlay, modifier = Modifier.width(80.dp))
        Text(value, style = MaterialTheme.typography.bodySmall, color = CatText)
    }
}

/** [block]'s result off the main thread, or null when it failed. Cancellation isn't a failure: it's passed on. */
internal suspend inline fun <T> lookupIoOrNull(crossinline block: suspend () -> T): T? =
    try {
        withContext(Dispatchers.IO) { block() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
