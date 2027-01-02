package com.sysadmindoc.callshield.ui

import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.adaptive.Posture
import androidx.compose.material3.adaptive.currentWindowAdaptiveInfo
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.paging.compose.itemKey
import com.sysadmindoc.callshield.R
import com.sysadmindoc.callshield.data.PhoneIdentityCanonicalizer
import com.sysadmindoc.callshield.i18n.LanguageFileResourcesSlot
import com.sysadmindoc.callshield.i18n.LanguageFiles
import com.sysadmindoc.callshield.service.LockScreenCall
import com.sysadmindoc.callshield.service.NotificationHelper
import com.sysadmindoc.callshield.service.ProtectionHealthWorker
import com.sysadmindoc.callshield.ui.screens.activity.ActivityScreen
import com.sysadmindoc.callshield.ui.screens.details.NumberDetailScreen
import com.sysadmindoc.callshield.ui.screens.lookup.LookupScreen
import com.sysadmindoc.callshield.ui.screens.lookup.MAX_PASTED_MESSAGE_CHARS
import com.sysadmindoc.callshield.ui.screens.main.BlocklistScreen
import com.sysadmindoc.callshield.ui.screens.main.DashboardScreen
import com.sysadmindoc.callshield.ui.screens.more.MY_REPORTS_VIEW
import com.sysadmindoc.callshield.ui.screens.more.MoreScreen
import com.sysadmindoc.callshield.ui.screens.more.PROTECTION_TEST_VIEW
import com.sysadmindoc.callshield.ui.screens.onboarding.OnboardingScreen
import com.sysadmindoc.callshield.ui.theme.*
import com.sysadmindoc.callshield.util.hasMinAsciiDigits
import com.sysadmindoc.callshield.util.normalizePhoneNumberInput
import dagger.hilt.android.AndroidEntryPoint

data class LaunchRequest(
    val id: Int,
    val deepLinkNumber: String? = null,
    val shortcutAction: String? = null,
    /** Show how to report to the operator, which an Indian phone's Report button on an alert asks for. */
    val operatorReport: Boolean = false,
    /** A text shared from another app, for Lookup to check. */
    val sharedText: String? = null,
)

@AndroidEntryPoint
class MainActivity : AppCompatActivity() {
    private var launchRequest by mutableStateOf(LaunchRequest(id = 0))
    private val languageFileResources = LanguageFileResourcesSlot()

    override fun attachBaseContext(newBase: Context) {
        AppLanguage.keepSystemChosenLanguage(newBase)
        super.attachBaseContext(LanguageFiles.wrapActivityBaseContext(newBase))
    }

    // Compose's stringResource reads these through LocalContext.
    override fun getResources(): Resources = languageFileResources.wrap(super.getResources())

    override fun onCreate(savedInstanceState: Bundle?) {
        // The manifest theme pins a black WINDOW background; Compose's cached-
        // theme first frame (v1.7.26) doesn't cover the window itself, so
        // Light/Graphite users still saw black flashes on IME resize and
        // transitions. Swap the window theme from the synchronous mirror
        // before any view is created.
        applyCachedWindowTheme(this)
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // The framework re-attaches the ORIGINAL launch intent on every
        // recreation (rotation, theme change, split-screen) — replacing
        // `intent` via setIntent cannot prevent the replay, because
        // ActivityThread re-attaches from its own record. A saved-state flag
        // is the only reliable "already consumed" signal: when present, the
        // deep link / shortcut was handled in a previous incarnation and must
        // not re-run a scan, re-open a closed detail screen, or yank the
        // user's tab back to the shortcut target.
        launchRequest = launchRequestFor(intent, savedInstanceState)
        dismissReportedAlert(launchRequest, intent)
        consumeLaunchIntent()

        setContent { CallShieldRoot(launchRequest = launchRequest) }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLaunchState(launchRequest)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        launchRequest = intent.toLaunchRequest(nextId = launchRequest.id + 1)
        dismissReportedAlert(launchRequest, intent)
        consumeLaunchIntent()
    }

    /**
     * An alert's action button doesn't close the alert, and only a number's own
     * page does that later, so a text from a lettered sender, which has no page,
     * would keep its alert after Report.
     */
    private fun dismissReportedAlert(
        request: LaunchRequest,
        intent: Intent,
    ) {
        if (!request.operatorReport) return
        intent.getStringExtra("open_number")?.let { NotificationHelper.cancelBlockedNotificationForNumber(this, it) }
    }

    /**
     * Strip the consumed launch payload (deep-link number, shortcut action)
     * after it has been folded into [launchRequest]. Defense-in-depth next to
     * the saved-state flag (which is what actually survives recreation, see
     * [launchRequestFor]).
     */
    private fun consumeLaunchIntent() {
        intent = Intent(this, MainActivity::class.java)
    }

    override fun onResume() {
        super.onResume()
        // Re-evaluate protection health whenever the user returns to the app —
        // this is the moment they come back from the role-request dialog or OS
        // settings, and it clears the "Call screening is off" alert immediately
        // instead of leaving it in the shade until the daily periodic check.
        ProtectionHealthWorker.checkNow(this)
        // Android can refuse the service that holds the emergency contacts on the lock
        // screen while CallShield is in the background, never with this screen open.
        LockScreenCall.refresh(applicationContext)
    }

    companion object {
        /** Opens Home and asks for the call screening role. The widget and the tile send it while another app has the role. */
        internal fun screeningRoleIntent(context: Context): Intent =
            Intent(context, MainActivity::class.java)
                .setAction(ACTION_REQUEST_SCREENING_ROLE)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }
}

@Composable
fun CallShieldRoot(
    viewModel: MainViewModel = viewModel(),
    launchRequest: LaunchRequest = LaunchRequest(id = 0),
    posture: Posture = currentWindowAdaptiveInfo().windowPosture,
) {
    val onboardingDone by viewModel.onboardingDone.collectAsStateWithLifecycle()
    val reviewingSetup by viewModel.reviewingSetup.collectAsStateWithLifecycle()
    val selectedNumber by viewModel.selectedNumber.collectAsStateWithLifecycle()
    val appTheme by viewModel.appTheme.collectAsStateWithLifecycle()

    // Handle deep link and shortcuts. The target tab is derived synchronously
    // from the request — computing it inside the effect raced the child's
    // LaunchedEffect(tabRequestId), which captured the pre-update startTab and
    // never re-ran, so the Lookup shortcut landed on Home.
    val initialTab = launchTab(launchRequest.shortcutAction)
    LaunchedEffect(launchRequest.id) {
        launchRequest.deepLinkNumber?.let { viewModel.openNumberDetail(it) }
        if (launchRequest.operatorReport) viewModel.showOperatorReport()
        launchRequest.sharedText?.let { viewModel.openSharedMessage(it) }
        when (launchRequest.shortcutAction) {
            "com.sysadmindoc.callshield.SCAN" -> viewModel.scanCallLog()

            "com.sysadmindoc.callshield.SCAN_SMS" -> viewModel.scanSmsInbox()

            // An open number detail replaces the tab shell, which would hide the log.
            ACTION_OPEN_BLOCKED_LOG, ACTION_OPEN_PRIVATE_CONTACTS, ACTION_REQUEST_SCREENING_ROLE -> viewModel.closeNumberDetail()
        }
    }

    // In one pane, opening a number detail replaces the tab shell rather than
    // stacking on top of it, so CallShieldApp leaves composition entirely. rememberSaveable
    // only survives host recreation, not leaving composition, which meant every
    // detail visit reset the selected tab, search state, and all per-tab state.
    // Holding both branches in a SaveableStateHolder preserves each subtree's
    // saveable state across the switch (the same mechanism the tab row uses).
    val rootStateHolder = rememberSaveableStateHolder()
    val operatorReport by viewModel.operatorReport.collectAsStateWithLifecycle()

    CallShieldTheme(themeMode = appTheme) {
        // Report on an Indian phone, from whichever screen or alert asked.
        operatorReport?.let { report ->
            OperatorReportSheet(
                blocked = report.blockUndos.isNotEmpty(),
                onUndo = viewModel::undoOperatorReportBlock,
                onDismiss = viewModel::dismissOperatorReport,
            )
        }
        when {
            onboardingDone == null -> {
                // First DataStore emission not yet resolved — neutral surface,
                // no wrong-content flash in either direction.
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {}
            }

            onboardingDone == false || reviewingSetup -> {
                OnboardingScreen(
                    viewModel = viewModel,
                    onComplete = viewModel::completeOnboarding,
                    reviewing = reviewingSetup,
                    onLeaveReview = viewModel::leaveSetupReview,
                )
            }

            else -> {
                val number = selectedNumber
                val shell: @Composable () -> Unit = {
                    rootStateHolder.SaveableStateProvider(ROOT_STATE_APP) {
                        // Every tab's App info and Default apps hints show here,
                        // above the navigation bar (CallShieldApp's snackbar slot),
                        // so a tab change or a rotation doesn't drop them.
                        val permissionHints = rememberPermissionHints()
                        CompositionLocalProvider(LocalPermissionHints provides permissionHints) {
                            CallShieldApp(
                                viewModel = viewModel,
                                startTab = initialTab,
                                tabRequestId = launchRequest.id.takeIf { launchRequest.shortcutAction != null },
                                blockedLogRequestId = launchRequest.blockedLogRequestId(),
                                trustedListRequestId = launchRequest.trustedListRequestId(),
                                screeningRoleRequestId = launchRequest.screeningRoleRequestId(),
                            )
                        }
                    }
                }
                val detail: @Composable () -> Unit = {
                    if (number == null) {
                        DetailPanePlaceholder()
                    } else {
                        rootStateHolder.SaveableStateProvider(ROOT_STATE_DETAIL) {
                            NumberDetailScreen(
                                number = number,
                                viewModel = viewModel,
                                onBack = { viewModel.closeNumberDetail() },
                            )
                        }
                    }
                }
                // Hinge bounds come in window pixels, so the layout needs to
                // know where the root sits in the window.
                var origin by remember { mutableStateOf(Offset.Zero) }
                BoxWithConstraints(Modifier.fillMaxSize().onPlaced { origin = it.positionInWindow() }) {
                    when (val layout = rootLayoutFor(maxWidth, maxHeight, posture, LocalDensity.current, origin)) {
                        is RootLayout.TwoPane -> RootPanes(layout, maxWidth, shell, detail)
                        RootLayout.OnePane -> if (number != null) detail() else shell()
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("CyclomaticComplexMethod", "LongMethod")
@Composable
fun CallShieldApp(
    viewModel: MainViewModel,
    startTab: Int = 0,
    tabRequestId: Int? = null,
    blockedLogRequestId: Int? = null,
    trustedListRequestId: Int? = null,
    screeningRoleRequestId: Int? = null,
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(startTab) }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var moreView by rememberSaveable { mutableIntStateOf(0) }
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val searchResults = viewModel.searchResults.collectAsLazyPagingItems()
    val searchResultCount by viewModel.searchResultCount.collectAsStateWithLifecycle()

    // Apply a shortcut's target tab once per request. Without the handled-id
    // guard this re-fires whenever CallShieldApp re-enters composition (e.g.
    // returning from a number detail) and drags the user back to the shortcut's
    // tab after they had navigated away.
    var handledTabRequest by rememberSaveable { mutableStateOf<Int?>(null) }
    LaunchedEffect(tabRequestId) {
        if (tabRequestId != null && tabRequestId != handledTabRequest) {
            handledTabRequest = tabRequestId
            selectedTab = startTab
            // A search left open would cover the tab this request asked for,
            // and switching to the tab already selected doesn't close it.
            if (showSearch) {
                showSearch = false
                viewModel.setSearchQuery("")
            }
        }
    }

    // A Statistics row opens the Blocked log, which lives on the Activity tab.
    val logDrillDown by viewModel.logDrillDown.collectAsStateWithLifecycle()
    LaunchedEffect(logDrillDown?.id) {
        if (logDrillDown != null) selectedTab = 1
    }

    // Close search when switching tabs
    LaunchedEffect(selectedTab) {
        if (showSearch) {
            showSearch = false
            viewModel.setSearchQuery("")
        }
    }

    val currentTitle =
        when (selectedTab) {
            0 -> {
                stringResource(R.string.app_name)
            }

            1 -> {
                stringResource(R.string.nav_activity)
            }

            2 -> {
                stringResource(R.string.nav_lookup)
            }

            3 -> {
                stringResource(R.string.nav_blocklist)
            }

            else -> {
                when (moreView) {
                    1 -> stringResource(R.string.more_statistics)
                    2 -> stringResource(R.string.more_settings)
                    3 -> stringResource(R.string.more_whats_new)
                    4 -> stringResource(R.string.more_protection_test)
                    MY_REPORTS_VIEW -> stringResource(R.string.more_my_reports)
                    else -> stringResource(R.string.nav_more)
                }
            }
        }
    val selectTab: (Int) -> Unit = { index ->
        // Tapping More while inside one of its pages goes back to the More
        // list, as reselecting a tab does in Android apps.
        if (index == 4 && selectedTab == 4) moreView = 0
        selectedTab = index
    }
    val closeSearch: () -> Unit = {
        showSearch = false
        viewModel.setSearchQuery("")
    }
    val searchBack = rememberPredictiveBack(enabled = showSearch, onBack = closeSearch)
    // Keep the shell unmistakably CallShield. Screen content can still use
    // semantic warning/error colours, but navigation should not become a
    // six-colour rainbow as users move through the app.
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // The shell's own width decides, so a narrow pane beside a number's
        // details keeps the bottom bar.
        val useRail = maxWidth >= NAV_RAIL_MIN_WIDTH
        Row(Modifier.fillMaxSize()) {
            if (useRail) ShellNavRail(selectedTab, selectTab)
            Scaffold(
                modifier =
                    Modifier.weight(1f).then(
                        // The rail pads for the bars on its side.
                        if (useRail) Modifier.consumeWindowInsets(WindowInsets.systemBars.only(WindowInsetsSides.Start)) else Modifier,
                    ),
                topBar = {
                    AppChrome(
                        showSearch = showSearch,
                        showSearchAction = selectedTab != 4 || moreView != 2,
                        title = currentTitle,
                        accentColor = CatGreen,
                        searchQuery = searchQuery,
                        onSearchQueryChange = viewModel::setSearchQuery,
                        onOpenSearch = { showSearch = true },
                        onCloseSearch = closeSearch,
                        onBack = if (selectedTab == 4 && moreView != 0) ({ moreView = 0 }) else null,
                    )
                },
                bottomBar = { if (!useRail) ShellNavBar(selectedTab, selectTab) },
                snackbarHost = { LocalPermissionHints.current?.let { PermissionHintsHost(it) } },
                containerColor = Black,
            ) { padding ->
                ShellContent(
                    viewModel = viewModel,
                    padding = padding,
                    showSearch = showSearch,
                    searchBack = searchBack,
                    searchQuery = searchQuery,
                    searchResults = searchResults,
                    searchResultCount = searchResultCount,
                    closeSearch = closeSearch,
                    selectedTab = selectedTab,
                    onSelectTab = { selectedTab = it },
                    moreView = moreView,
                    onMoreViewChange = { moreView = it },
                    blockedLogRequestId = blockedLogRequestId,
                    trustedListRequestId = trustedListRequestId,
                    screeningRoleRequestId = screeningRoleRequestId,
                )
            }
        }
    }
}

@Suppress("LongParameterList", "LongMethod")
@Composable
private fun ShellContent(
    viewModel: MainViewModel,
    padding: PaddingValues,
    showSearch: Boolean,
    searchBack: Modifier,
    searchQuery: String,
    searchResults: LazyPagingItems<com.sysadmindoc.callshield.data.model.SpamNumber>,
    searchResultCount: Int,
    closeSearch: () -> Unit,
    selectedTab: Int,
    onSelectTab: (Int) -> Unit,
    moreView: Int,
    onMoreViewChange: (Int) -> Unit,
    blockedLogRequestId: Int?,
    trustedListRequestId: Int?,
    screeningRoleRequestId: Int?,
) {
    Box(modifier = Modifier.padding(padding)) {
        if (showSearch) {
            Box(Modifier.fillMaxSize().then(searchBack).background(Black)) {
                if (searchQuery.trim().length >= 2) {
                    SearchResultsView(
                        results = searchResults,
                        total = searchResultCount,
                        onTap = {
                            closeSearch()
                            viewModel.openNumberDetail(it.number)
                        },
                    )
                } else {
                    SearchIdleView()
                }
            }
        } else {
            // Each tab's composition state (scroll positions, filter
            // toggles, typed lookup input, rememberSaveable values) lives
            // in the SaveableStateHolder keyed by tab index. Without it,
            // AnimatedContent discards a tab's whole saveable registry
            // the moment it animates out — so switching Home → Recent →
            // Home reset scroll, replayed entrance animations, and wiped
            // filters/typed input on every revisit.
            val tabStateHolder = rememberSaveableStateHolder()
            AnimatedContent(targetState = selectedTab, transitionSpec = {
                val direction = if (targetState > initialState) 1 else -1
                (slideInHorizontally { direction * it / 6 } + fadeIn(tween(200)))
                    .togetherWith(slideOutHorizontally { -direction * it / 6 } + fadeOut(tween(150)))
            }, label = "tabs") { tab ->
                tabStateHolder.SaveableStateProvider(tab) {
                    when (tab) {
                        0 -> {
                            DashboardScreen(
                                viewModel,
                                onOpenSettings = {
                                    onSelectTab(4)
                                    onMoreViewChange(2)
                                },
                                onOpenProtectionTest = {
                                    onSelectTab(4)
                                    onMoreViewChange(PROTECTION_TEST_VIEW)
                                },
                                screeningRoleRequestId = screeningRoleRequestId,
                            )
                        }

                        1 -> {
                            ActivityScreen(viewModel, blockedLogRequestId = blockedLogRequestId)
                        }

                        2 -> {
                            LookupScreen(viewModel)
                        }

                        3 -> {
                            BlocklistScreen(viewModel, trustedListRequestId = trustedListRequestId)
                        }

                        4 -> {
                            MoreScreen(
                                viewModel,
                                currentView = moreView,
                                onViewChange = onMoreViewChange,
                                onOpenLookup = {
                                    viewModel.requestLookupNumberField()
                                    onSelectTab(2)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The five tabs, in the order the bottom bar and the rail show them. */
private data class ShellTab(
    val icon: ImageVector,
    @StringRes val label: Int,
)

private val SHELL_TABS =
    listOf(
        ShellTab(Icons.Default.Home, R.string.nav_home),
        ShellTab(Icons.Default.History, R.string.nav_activity),
        ShellTab(Icons.Default.Search, R.string.nav_lookup),
        ShellTab(Icons.Default.Tune, R.string.nav_blocklist),
        ShellTab(Icons.Default.MoreHoriz, R.string.nav_more),
    )

@Composable
private fun ShellNavBar(
    selectedTab: Int,
    onSelect: (Int) -> Unit,
) {
    Column(Modifier.testTag(NAV_BAR_TAG)) {
        HorizontalDivider(color = DividerColor)
        Row(
            modifier = Modifier.fillMaxWidth().background(Black),
            horizontalArrangement = Arrangement.SpaceAround,
        ) {
            repeat(SHELL_TABS.size) { index ->
                Box(
                    modifier = Modifier.weight(1f).height(4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (selectedTab == index) {
                        Box(
                            modifier =
                                Modifier
                                    .width(24.dp)
                                    .height(3.dp)
                                    .background(CatGreen),
                        )
                    }
                }
            }
        }
        NavigationBar(containerColor = Black, tonalElevation = 0.dp) {
            SHELL_TABS.forEachIndexed { index, tab ->
                NavItem(selectedTab == index, { onSelect(index) }, tab.icon, stringResource(tab.label), CatGreen)
            }
        }
    }
}

/** The tabs down the side, for a shell at least [NAV_RAIL_MIN_WIDTH] wide. */
@Composable
private fun ShellNavRail(
    selectedTab: Int,
    onSelect: (Int) -> Unit,
) {
    Row(Modifier.fillMaxHeight().testTag(NAV_RAIL_TAG)) {
        NavigationRail(containerColor = Black) {
            // Scrolls when the window is too short for all five, as in a
            // half-open fold's top half at a large font size.
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SHELL_TABS.forEachIndexed { index, tab ->
                    RailItem(selectedTab == index, { onSelect(index) }, tab.icon, stringResource(tab.label), CatGreen)
                }
            }
        }
        VerticalDivider(color = DividerColor)
    }
}

@Composable
private fun RailItem(
    selected: Boolean,
    onClick: () -> Unit,
    icon: ImageVector,
    label: String,
    color: Color,
) {
    val iconTint = selectedNavTint(color)
    Box(contentAlignment = Alignment.CenterStart) {
        NavigationRailItem(
            selected = selected,
            onClick = onClick,
            // As in the bottom bar, Material hides the icon from screen readers
            // while the label shows; with the label hidden the icon names the tab.
            icon = { Icon(icon, contentDescription = label, tint = if (selected) iconTint else LocalContentColor.current) },
            label = {
                Text(
                    label,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                )
            },
            colors =
                NavigationRailItemDefaults.colors(
                    selectedIconColor = iconTint,
                    selectedTextColor = color,
                    indicatorColor = Color.Transparent,
                    unselectedIconColor = CatSubtext,
                    unselectedTextColor = CatSubtext,
                ),
            alwaysShowLabel = LocalDensity.current.fontScale < 1.5f,
        )
        // The bottom bar marks the selected tab with a line above it; the
        // rail marks it with a line at its side.
        if (selected) {
            Box(
                Modifier
                    .width(3.dp)
                    .height(24.dp)
                    .background(color),
            )
        }
    }
}

/**
 * Search results, paged from Room so a broad search keeps loading as it
 * scrolls. [total] counts every match, not just the pages loaded so far.
 */
@Composable
fun SearchResultsView(
    results: LazyPagingItems<com.sysadmindoc.callshield.data.model.SpamNumber>,
    total: Int,
    onTap: (com.sysadmindoc.callshield.data.model.SpamNumber) -> Unit,
) {
    if (results.itemCount == 0 && results.loadState.refresh is LoadState.Loading) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = CatBlue)
        }
    } else if (firstPageFailed(results.loadState.refresh, stale = false, itemCount = results.itemCount)) {
        // A query that failed found nothing because it never ran, not because
        // nothing matched, so say that and offer Retry like the other lists.
        Box(modifier = Modifier.fillMaxSize().padding(16.dp)) {
            PremiumStateCard(
                icon = Icons.Default.PriorityHigh,
                title = stringResource(R.string.blocklist_load_error),
                body = stringResource(R.string.blocklist_load_error_sub),
                accentColor = CatRed,
                modifier = Modifier.fillMaxWidth(),
                actionLabel = stringResource(R.string.blocklist_retry),
                onAction = { results.retry() },
            )
        }
    } else if (results.itemCount == 0) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            PremiumStateCard(
                icon = Icons.Default.SearchOff,
                title = stringResource(R.string.search_no_results),
                body = stringResource(R.string.search_try_different),
                accentColor = CatPeach,
                modifier = Modifier.fillMaxWidth(),
            )
            PremiumCard(accentColor = CatPeach, modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SectionHeader(stringResource(R.string.search_idle_title), CatPeach)
                    SearchHintRow(
                        icon = Icons.Default.Phone,
                        title = stringResource(R.string.search_idle_hint_exact_title),
                        subtitle = stringResource(R.string.search_idle_hint_exact_body),
                        accentColor = CatGreen,
                    )
                    SearchHintRow(
                        icon = Icons.Default.Description,
                        title = stringResource(R.string.search_idle_hint_reason_title),
                        subtitle = stringResource(R.string.search_idle_hint_reason_body),
                        accentColor = CatPeach,
                    )
                }
            }
        }
    } else {
        androidx.compose.foundation.lazy.LazyColumn(
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                StatusPill(
                    text =
                        pluralStringResource(
                            R.plurals.search_results_count,
                            total,
                            total,
                        ),
                    color = CatBlue,
                    modifier = Modifier.padding(bottom = 4.dp),
                )
            }
            items(
                count = results.itemCount,
                key = results.itemKey { it.number },
            ) { index ->
                val number = results[index] ?: return@items
                PremiumCard(
                    onClick = { onTap(number) },
                    cornerRadius = 12.dp,
                    modifier = Modifier.padding(vertical = 2.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    ) {
                        PremiumIconTile(
                            icon = Icons.Default.Warning,
                            contentDescription = stringResource(R.string.cd_search_result_spam),
                            color = CatRed,
                            size = 42.dp,
                            iconSize = 20.dp,
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                com.sysadmindoc.callshield.data.PhoneFormatter
                                    .formatIsolated(number.number),
                                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold,
                            )
                            Text(
                                pluralStringResource(
                                    R.plurals.search_result_type_reports,
                                    number.reports,
                                    number.type,
                                    number.reports,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = CatSubtext,
                            )
                            if (number.description.isNotEmpty()) {
                                Text(
                                    readableNumberDescription(number),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = CatSubtext,
                                    maxLines = 1,
                                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Suppress("LongMethod", "LongParameterList")
@Composable
private fun AppChrome(
    showSearch: Boolean,
    showSearchAction: Boolean,
    title: String,
    accentColor: Color,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    onOpenSearch: () -> Unit,
    onCloseSearch: () -> Unit,
    onBack: (() -> Unit)? = null,
) {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current

    Surface(color = Black) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 20.dp),
        ) {
            if (showSearch) {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IconButton(onClick = {
                        focusManager.clearFocus(force = true)
                        keyboard?.hide()
                        onCloseSearch()
                    }) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.cd_close_search),
                            tint = CatText,
                        )
                    }
                    SearchField(
                        query = searchQuery,
                        accentColor = accentColor,
                        onValueChange = onSearchQueryChange,
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.cd_back),
                                tint = CatText,
                            )
                        }
                    } else {
                        Image(
                            painter = painterResource(R.drawable.ic_callshield_brand_art),
                            contentDescription = null,
                            modifier = Modifier.size(38.dp),
                        )
                        Spacer(Modifier.width(12.dp))
                    }
                    Text(
                        title,
                        modifier = Modifier.weight(1f),
                        color = CatText,
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    if (showSearchAction) {
                        IconButton(onClick = onOpenSearch) {
                            Icon(
                                Icons.Default.Search,
                                contentDescription = stringResource(R.string.cd_search),
                                tint = CatText,
                                modifier = Modifier.size(28.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchField(
    query: String,
    accentColor: Color,
    onValueChange: (String) -> Unit,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current

    TextField(
        value = query,
        onValueChange = onValueChange,
        placeholder = {
            Text(
                stringResource(R.string.search_placeholder),
                color = CatOverlay,
            )
        },
        singleLine = true,
        leadingIcon = {
            Icon(
                Icons.Default.Search,
                contentDescription = stringResource(R.string.cd_search),
                tint = accentColor,
            )
        },
        trailingIcon = {
            if (query.isNotBlank()) {
                IconButton(onClick = {
                    onValueChange("")
                    focusManager.clearFocus(force = false)
                    keyboard?.show()
                }) {
                    Icon(
                        Icons.Default.Close,
                        contentDescription = stringResource(R.string.cd_close),
                        tint = CatOverlay,
                    )
                }
            }
        },
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(ShapeXl),
        colors =
            TextFieldDefaults.colors(
                focusedContainerColor = SurfaceVariant,
                unfocusedContainerColor = SurfaceVariant,
                focusedTextColor = CatText,
                unfocusedTextColor = CatText,
                unfocusedLeadingIconColor = CatOverlay,
                unfocusedTrailingIconColor = CatOverlay,
                focusedIndicatorColor = Color.Transparent,
                unfocusedIndicatorColor = Color.Transparent,
                disabledIndicatorColor = Color.Transparent,
                cursorColor = accentColor,
            ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
    )
}

@Composable
private fun SearchIdleView() {
    Column(
        modifier =
            Modifier
                .fillMaxSize()
                .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        PremiumCard(accentColor = CatBlue, modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PremiumIconTile(
                        icon = Icons.Default.Search,
                        color = CatBlue,
                        size = 42.dp,
                        iconSize = 20.dp,
                    )
                    Column {
                        Text(
                            stringResource(R.string.search_idle_title),
                            style = MaterialTheme.typography.titleMedium,
                            color = CatText,
                        )
                        Text(
                            stringResource(R.string.search_idle_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = CatSubtext,
                        )
                    }
                }
                GradientDivider(color = CatBlue)
                SearchHintRow(
                    icon = Icons.Default.Phone,
                    title = stringResource(R.string.search_idle_hint_exact_title),
                    subtitle = stringResource(R.string.search_idle_hint_exact_body),
                    accentColor = CatGreen,
                )
                SearchHintRow(
                    icon = Icons.Default.Description,
                    title = stringResource(R.string.search_idle_hint_reason_title),
                    subtitle = stringResource(R.string.search_idle_hint_reason_body),
                    accentColor = CatPeach,
                )
                SearchHintRow(
                    icon = Icons.Default.AutoAwesome,
                    title = stringResource(R.string.search_idle_hint_partial_title),
                    subtitle = stringResource(R.string.search_idle_hint_partial_body),
                    accentColor = CatMauve,
                )
            }
        }
    }
}

@Composable
private fun SearchHintRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    accentColor: Color,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        PremiumIconTile(icon = icon, color = accentColor, size = 40.dp, iconSize = 18.dp)
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                color = CatText,
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = CatSubtext,
            )
        }
    }
}

@Composable
fun RowScope.NavItem(
    selected: Boolean,
    onClick: () -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    color: androidx.compose.ui.graphics.Color,
) {
    val iconTint = if (selected) selectedNavTint(color) else color

    NavigationBarItem(
        selected = selected,
        onClick = onClick,
        // Material clears the icon's semantics while the label shows, so the
        // label is read once; with the label hidden the icon names the tab.
        icon = { Icon(icon, contentDescription = label, tint = if (selected) iconTint else LocalContentColor.current) },
        label = {
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            )
        },
        colors =
            NavigationBarItemDefaults.colors(
                selectedIconColor = iconTint,
                selectedTextColor = color,
                indicatorColor = Color.Transparent,
                unselectedIconColor = CatSubtext,
                unselectedTextColor = CatSubtext,
            ),
        // Five 200%-scaled labels cannot fit a compact phone navigation bar,
        // so large font scales show only the selected tab's label.
        alwaysShowLabel = LocalDensity.current.fontScale < 1.5f,
    )
}

/** A selected tab's icon, a little brighter than the accent. */
private fun selectedNavTint(color: Color): Color =
    color.copy(alpha = 1f).let {
        Color(
            red = (it.red * 1.12f).coerceAtMost(1f),
            green = (it.green * 1.12f).coerceAtMost(1f),
            blue = (it.blue * 1.12f).coerceAtMost(1f),
            alpha = it.alpha,
        )
    }

/**
 * Swap the window theme to match the user's cached app theme so the window
 * behind Compose (visible during IME resize, transitions, overscroll) isn't
 * hard-black for Light/Graphite users. Must run before super.onCreate.
 */
internal fun applyCachedWindowTheme(activity: android.app.Activity) {
    val mode =
        com.sysadmindoc.callshield.ui.theme.AppThemeMode
            .fromStorage(
                com.sysadmindoc.callshield.data.SpamRepository
                    .cachedAppTheme(activity),
            )
    val useDark =
        com.sysadmindoc.callshield.ui.theme.syncApplicationNightMode(
            activity,
            mode,
        )
    when (mode) {
        com.sysadmindoc.callshield.ui.theme.AppThemeMode.Light -> {
            activity.setTheme(R.style.Theme_CallShield_Light)
        }

        com.sysadmindoc.callshield.ui.theme.AppThemeMode.Graphite -> {
            activity.setTheme(R.style.Theme_CallShield_Graphite)
        }

        com.sysadmindoc.callshield.ui.theme.AppThemeMode.System -> {
            activity.setTheme(
                if (useDark) R.style.Theme_CallShield_Graphite else R.style.Theme_CallShield_Light,
            )
        }

        com.sysadmindoc.callshield.ui.theme.AppThemeMode.Amoled -> {
            activity.setTheme(R.style.Theme_CallShield_Amoled)
        }
    }
}

internal fun Intent?.toLaunchRequest(nextId: Int): LaunchRequest {
    if (this == null) {
        return LaunchRequest(id = nextId)
    }

    val rawDeepLinkNumber =
        getStringExtra("open_number")?.takeIf(PhoneIdentityCanonicalizer::isPhoneSender)
            ?: data?.schemeSpecificPart?.takeIf {
                action == Intent.ACTION_VIEW && data?.scheme == "tel"
            }
    val deepLinkNumber =
        rawDeepLinkNumber
            ?.let(::normalizePhoneNumberInput)
            ?.takeIf(::hasMinAsciiDigits)

    // Opening CallShield again from the recent apps list replays the share, which was checked the first time.
    val sharedText =
        if (action == Intent.ACTION_SEND && flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
            getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()?.take(MAX_PASTED_MESSAGE_CHARS)?.takeIf(String::isNotBlank)
        } else {
            null
        }

    return LaunchRequest(
        id = nextId,
        deepLinkNumber = deepLinkNumber,
        // Only CallShield's own shortcut actions are launch requests. Carrying
        // the raw action meant a plain launcher start (ACTION_MAIN) produced a
        // non-null shortcutAction — so every recreation force-reset the
        // selected tab to the "shortcut target" (Home), defeating the tab's
        // rememberSaveable. A shared text opens Lookup, as its own shortcut does.
        shortcutAction = if (sharedText != null) ACTION_LOOKUP else action?.takeIf { it in KNOWN_SHORTCUT_ACTIONS },
        operatorReport = getBooleanExtra(EXTRA_OPERATOR_REPORT, false),
        sharedText = sharedText,
    )
}

/** On an alert's Report button in India, next to the number's own extra. */
internal const val EXTRA_OPERATOR_REPORT = "operator_report"

/** Opens Lookup. The Lookup launcher shortcut sends it. */
private const val ACTION_LOOKUP = "com.sysadmindoc.callshield.LOOKUP"

/** Opens Activity on its Blocked tab. The blocked-summary notification sends it. */
internal const val ACTION_OPEN_BLOCKED_LOG = "com.sysadmindoc.callshield.BLOCKED_LOG"

/** Opens Home and asks for the call screening role, see [MainActivity.screeningRoleIntent]. */
internal const val ACTION_REQUEST_SCREENING_ROLE = "com.sysadmindoc.callshield.SCREENING_ROLE"

/** The bottom-bar tab a launch opens on: Lookup, Activity for the blocked log, Rules for private contacts, else Home. */
internal fun launchTab(shortcutAction: String?): Int =
    when (shortcutAction) {
        ACTION_LOOKUP -> 2
        ACTION_OPEN_BLOCKED_LOG -> 1
        ACTION_OPEN_PRIVATE_CONTACTS -> 3
        else -> 0
    }

/** Opens Rules on the trusted list. The Private contacts launcher shortcut sends it. */
internal const val ACTION_OPEN_PRIVATE_CONTACTS = "com.sysadmindoc.callshield.PRIVATE_CONTACTS"

/** This request's id when it asks for private contacts, so Rules can switch to the trusted list once. */
internal fun LaunchRequest.trustedListRequestId(): Int? = id.takeIf { shortcutAction == ACTION_OPEN_PRIVATE_CONTACTS }

/** This request's id when it asks for the blocked log, so Activity can switch to it once. */
internal fun LaunchRequest.blockedLogRequestId(): Int? = id.takeIf { shortcutAction == ACTION_OPEN_BLOCKED_LOG }

/** This request's id when it asks for the screening role, so Home can ask Android for it once. */
internal fun LaunchRequest.screeningRoleRequestId(): Int? = id.takeIf { shortcutAction == ACTION_REQUEST_SCREENING_ROLE }

private const val KEY_LAUNCH_CONSUMED = "callshield_launch_consumed"
private const val KEY_LAUNCH_REQUEST_ID = "callshield_launch_request_id"

/**
 * The request a (re)created activity starts with. A recreation keeps the id
 * it had instead of restarting the count: the tab and Blocked-log guards saved
 * the ids they already handled, and a later tap numbered from scratch could
 * land on one of those and be ignored.
 */
internal fun launchRequestFor(
    intent: Intent?,
    savedInstanceState: Bundle?,
): LaunchRequest =
    if (savedInstanceState?.getBoolean(KEY_LAUNCH_CONSUMED) == true) {
        LaunchRequest(id = savedInstanceState.getInt(KEY_LAUNCH_REQUEST_ID))
    } else {
        intent.toLaunchRequest(nextId = 1)
    }

internal fun Bundle.putLaunchState(request: LaunchRequest) {
    putBoolean(KEY_LAUNCH_CONSUMED, true)
    putInt(KEY_LAUNCH_REQUEST_ID, request.id)
}

private val KNOWN_SHORTCUT_ACTIONS =
    setOf(
        ACTION_LOOKUP,
        "com.sysadmindoc.callshield.SCAN",
        "com.sysadmindoc.callshield.SCAN_SMS",
        ACTION_OPEN_BLOCKED_LOG,
        ACTION_REQUEST_SCREENING_ROLE,
        ACTION_OPEN_PRIVATE_CONTACTS,
    )

// Stable SaveableStateHolder keys for the two top-level branches. They must not
// change: the holder maps saved subtree state by these strings.
private const val ROOT_STATE_APP = "root_tabs"
private const val ROOT_STATE_DETAIL = "root_number_detail"
