package com.terbet.feature.browser

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CloseFullscreen
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.SportsEsports
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.TrackChanges
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.terbet.app.SavedLoginUiModel
import com.terbet.app.TerBetUiState
import com.terbet.core.browser.TabManager
import com.terbet.core.browser.vision.GeckoFrameCapturer
import com.terbet.core.browser.vision.HybridLobbyNavigator
import com.terbet.core.browser.vision.LobbyNavStrategy
import com.terbet.core.browser.vision.ProviderPlaybookRegistry
import com.terbet.core.database.SportsbookSiteEntity
import com.terbet.core.designsystem.PillTone
import com.terbet.core.designsystem.StatusPill
import com.terbet.core.designsystem.TerBetCard
import com.terbet.core.designsystem.TerBetThemeTokens
import com.terbet.core.diagnostics.AppCrashReporter
import com.terbet.core.model.ExecutionMode
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.OrchestratorConfig
import com.terbet.core.model.ProgressionMode
import com.terbet.core.model.TargetTimeframe
import com.terbet.core.model.browser.LiveTabTelemetry
import com.terbet.core.model.browser.TabNavigationSnapshot
import com.terbet.core.security.SavedLoginVault
import com.terbet.feature.diagnostics.BrowserRecoveryCard
import org.mozilla.geckoview.GeckoView
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BrowserScreen(
    state: TerBetUiState,
    tabManager: TabManager,
    frameCapturer: GeckoFrameCapturer? = null,
    onSelectTab: (String) -> Unit,
    onSelectActiveTabGame: (String) -> Unit = {},
    onCloseTab: (String) -> Unit,
    onAddGameTab: (String) -> Unit,
    onOpenSportsbook: (SportsbookSiteEntity) -> Unit,
    onLaunchTarget: (String) -> Unit,
    onOpenTargets: () -> Unit,
    onAssignTarget: (targetId: String, splitId: String?) -> Unit,
    onNavigateUrl: (String) -> Unit,
    onGoBack: () -> Unit,
    onGoForward: () -> Unit,
    onReload: () -> Unit,
    onSetExecutionMode: (String, ExecutionMode) -> Unit,
    onAssignStrategy: (String) -> Unit,
    onToggleBot: () -> Unit,
    onConfigureGameUi: () -> Unit = {},
    onResumeDesync: (String) -> Unit,
    onResetPaperWallet: () -> Unit,
    onActivateOledDim: () -> Unit,
    onEmergencyStop: () -> Unit,
    onLaunchVisionNavigator: () -> Unit = {},
    onDismissVisionBanner: () -> Unit = {},
    onDeleteCalibration: (providerId: String, targetKey: String) -> Unit = { _, _ -> },
    onClearAllCalibrations: (providerId: String) -> Unit = {},
    onClearCalibrationFeedback: () -> Unit = {},
    onInspectSpatialPoint: (xNorm: Int, yNorm: Int, targetKey: String) -> Unit = { _, _, _ -> },
    onSaveSpatialCalibration: (
        providerId: String,
        targetKey: String,
        lobbyUrl: String,
        xNorm: Int,
        yNorm: Int,
        cssSelector: String,
        textMatch: String
    ) -> Unit = { _, _, _, _, _, _, _ -> },
    onTestSpatialTap: (xNorm: Int, yNorm: Int, targetKey: String) -> Unit = { _, _, _ -> },
    onTestSearchFlow: (providerId: String, targetGameId: String, lobbyUrl: String) -> Unit = { _, _, _ -> },
    onLaunchCrashGame: (String) -> Unit = {},
    onToggleCrashGame: (String) -> Unit = {},
    onSetSelectedCrashGames: (List<String>) -> Unit = {},
    onSaveProviderNavOrder: (String, List<LobbyNavStrategy>) -> Unit = { _, _ -> },
    onResetProviderNavOrder: (String) -> Unit = {},
    onResumeMission: () -> Unit = {},
    onCancelMission: () -> Unit = {},
    onDismissMissionBanner: () -> Unit = {},
    isBrowserVisible: Boolean = true,
    focusMode: Boolean = false,
    onToggleFocusMode: () -> Unit = {},
    onRecoverLobby: () -> Unit = {},
    onOpenSavedLogins: () -> Unit = {},
    onDismissSavedLogins: () -> Unit = {},
    onAutofillSavedLogin: (String) -> Unit = {},
    onSaveManualLogin: (providerId: String, domain: String, label: String, username: String, password: String) -> Unit = { _, _, _, _, _ -> },
    onDeleteSavedLogin: (String) -> Unit = {},
    onConfirmSavePendingLogin: () -> Unit = {},
    onDismissSavePendingLogin: () -> Unit = {},
    onSaveOrchestratorConfig: (OrchestratorConfig) -> Unit = {},
    onControlTabLifecycle: (String, String) -> Unit = { _, _ -> },
    onAssignTabStrategy: (String, String) -> Unit = { _, _ -> },
    onApplyLiveTabStrategyEdit: (String, BigDecimal?, ProgressionMode?, BigDecimal?, Int?, Boolean?, BigDecimal?, Int?) -> Unit = { _, _, _, _, _, _, _, _ -> },
    onApproveCeilingOverride: () -> Unit = {},
    onDismissCeilingOverride: () -> Unit = {},
    onRetryBrowserEngine: () -> Unit = {},
    onOpenDiagnostics: () -> Unit = {}
) {
    val ext = TerBetThemeTokens.colors
    val focusManager = LocalFocusManager.current
    val activeTab = state.tabs.firstOrNull { it.isActiveTab == 1 } ?: state.tabs.firstOrNull()
    val activeProviderId = activeTab?.providerId
        ?: state.sportsbooks.firstOrNull()?.providerId
        ?: "FOOTBALL_COM"
    val activeSite = state.sportsbooks.firstOrNull { it.providerId == activeProviderId }
    val providerTabs = remember(state.tabs, activeProviderId) {
        state.tabs.filter { it.providerId == activeProviderId }
    }
    val activeRuntime = activeTab?.let { tab ->
        state.runtimeStates.firstOrNull { it.tabId == tab.tabId }
    }
    val activeStrategy = activeRuntime?.let { rt ->
        state.strategies.firstOrNull { it.id == rt.strategyId }
    } ?: state.strategies.firstOrNull()

    val telemetry: LiveTabTelemetry = activeTab?.let { state.tabTelemetry[it.tabId] }
        ?: LiveTabTelemetry(tabId = activeTab?.tabId ?: "")
    val engineSnapshot = activeTab?.let { state.engineSnapshots[it.tabId] }
    val navSnapshot: TabNavigationSnapshot = activeTab?.let { state.tabNavigation[it.tabId] }
        ?: TabNavigationSnapshot(tabId = activeTab?.tabId ?: "", currentUrl = activeTab?.currentUrl.orEmpty())

    val displayUrl = navSnapshot.currentUrl.ifBlank { activeTab?.currentUrl ?: activeSite?.baseUrl ?: "https://www.football.com/ng/games" }
    var urlInput by remember(activeTab?.tabId) { mutableStateOf(TextFieldValue(displayUrl)) }
    var isUrlEditing by remember(activeTab?.tabId) { mutableStateOf(false) }
    var wasUrlFocused by remember(activeTab?.tabId) { mutableStateOf(false) }
    val urlScrollState = rememberScrollState()
    var hudMode by remember { mutableStateOf(BotHudMode.COMPACT) }
    val hudExpanded = hudMode == BotHudMode.EXPANDED
    var strategyMenuExpanded by remember { mutableStateOf(false) }
    var showTargetPickerDialog by remember { mutableStateOf(false) }
    var showAddGameTabDialog by remember { mutableStateOf(false) }
    var showActiveGamePickerDialog by remember { mutableStateOf(false) }
    var showSpatialCalibrator by remember { mutableStateOf(false) }
    var calibratorOpenInGameControls by remember { mutableStateOf(false) }
    var showCrashRosterDialog by remember { mutableStateOf(false) }
    var showNavOrderDialog by remember { mutableStateOf(false) }
    var showFleetSettingsSheet by remember { mutableStateOf(false) }
    var showToolsSheet by remember { mutableStateOf(false) }
    var showTabSwitcherMenu by remember { mutableStateOf(false) }
    var dismissedAbnormalAlertForMsg by remember(activeTab?.tabId) { mutableStateOf<String?>(null) }
    var liveTabControlTargetId by remember { mutableStateOf<String?>(null) }
    val providerCalibrations = remember(state.calibratedFingerprints, activeProviderId) {
        state.calibratedFingerprints.filter { it.providerId.equals(activeProviderId, ignoreCase = true) }
    }

    BackHandler(enabled = focusMode && isBrowserVisible) {
        onToggleFocusMode()
    }

    LaunchedEffect(displayUrl, isUrlEditing) {
        if (!isUrlEditing && urlInput.text != displayUrl) {
            urlInput = TextFieldValue(displayUrl)
        }
    }

    val currentMode = activeTab?.executionMode?.let {
        runCatching { ExecutionMode.valueOf(it) }.getOrDefault(ExecutionMode.PAPER)
    } ?: ExecutionMode.PAPER
    val iframeAttached = telemetry.iframeConnected
    val isBotRunning = engineSnapshot?.isRunning ?: (activeRuntime?.isRunning == 1)
    val anyBotRunning = state.runtimeStates.any { it.isRunning == 1 } || isBotRunning
    val isDesyncPaused = (engineSnapshot?.isPausedForDesync == true) || (activeRuntime?.needsResumeConfirmation == 1)
    val explicitTargetId = activeTab?.let { state.selectedTargetByTab[it.tabId] }
    val linkedSplit = activeRuntime?.targetSplitId?.let { splitId ->
        state.targets.flatMap { it.splits }.firstOrNull { it.id == splitId }
    }
    val linkedTarget = explicitTargetId?.let { tid -> state.targets.firstOrNull { it.id == tid } }
        ?: linkedSplit?.let { sp -> state.targets.firstOrNull { it.id == sp.targetId } }
        ?: state.targets.firstOrNull { it.timeframe == TargetTimeframe.DAILY }
        ?: state.targets.firstOrNull()
    val recentMultipliers = remember(telemetry.recentMultipliers, activeRuntime?.recentMultipliersJson) {
        if (telemetry.recentMultipliers.isNotEmpty()) {
            telemetry.recentMultipliers
        } else {
            parseRecentMultipliers(activeRuntime?.recentMultipliersJson)
        }
    }
    val liveBalance: BigDecimal? = when {
        currentMode == ExecutionMode.REAL -> {
            telemetry.realWalletBalance?.takeIf { it > MoneyMath.ZERO }
                ?: telemetry.liveBalance?.takeIf { it > MoneyMath.ZERO }
                ?: activeRuntime?.lastKnownBalance?.takeIf { it > MoneyMath.ZERO }
                ?: engineSnapshot?.activeBalance?.takeIf { it > MoneyMath.ZERO }
        }
        engineSnapshot != null && engineSnapshot.activeBalance > MoneyMath.ZERO -> engineSnapshot.activeBalance
        else -> MoneyMath.ngn(50000)
    }
    val sessionProfit: BigDecimal = engineSnapshot?.sessionProfit ?: activeRuntime?.sessionProfit ?: MoneyMath.ZERO
    val cooldownRemaining = engineSnapshot?.cooldownRemaining ?: activeRuntime?.cooldownRemaining ?: 0
    val triggerStreak = engineSnapshot?.triggerStreak ?: activeRuntime?.triggerStreakCount ?: 0
    val triggerRequired = engineSnapshot?.triggerRequired ?: activeStrategy?.consecutiveRounds ?: 0
    val waitOdds = engineSnapshot?.waitBelowOdds ?: activeStrategy?.waitBelowOdds ?: MoneyMath.ngn("1.50")
    val triggerDirSymbol = if (engineSnapshot?.triggerDirection.equals("ABOVE", true)) "≥" else "<"
    val nextStake = engineSnapshot?.nextStake ?: activeRuntime?.currentStake ?: activeStrategy?.baseStake ?: MoneyMath.ngn(100)
    val currentStep = engineSnapshot?.currentStep ?: activeRuntime?.currentStep ?: 1
    val maxSteps = engineSnapshot?.maxSteps ?: activeStrategy?.maxSteps ?: 6
    val isInRecovery = engineSnapshot?.isInRecovery ?: (currentStep > 1)
    val autoCashoutVerified = engineSnapshot?.autoCashoutVerified ?: telemetry.autoCashoutVerified
    val configuredCashoutOdds = engineSnapshot?.configuredAutoCashoutOdds ?: telemetry.configuredAutoCashoutOdds
    val gameUiProfileLabel = engineSnapshot?.gameUiProfileLabel ?: telemetry.gameUiProfileLabel
    val statusLogText = engineSnapshot?.statusLog?.takeIf { it.isNotBlank() } ?: telemetry.lastEventMessage
    val isAbortedStatus = statusLogText.startsWith("ABORTED", ignoreCase = true) ||
        statusLogText.contains("STOP LOSS", ignoreCase = true) ||
        statusLogText.contains("STOP-LOSS", ignoreCase = true)

    val geckoViewHolder = remember { mutableStateOf<GeckoView?>(null) }
    val lastRealUserTouchAtMs = remember { mutableStateOf(System.currentTimeMillis()) }
    val viewportBgArgb = MaterialTheme.colorScheme.background.toArgb()
    var localBrowserError by remember(activeTab?.tabId, state.browserRetryNonce) { mutableStateOf<String?>(null) }
    val activeBrowserError = state.browserRuntimeError ?: localBrowserError

    // Keep-alive is handled safely inside content_script.js using gentle scroll-and-return
    // plus passive pointermove (no synthetic TouchEvent or native MotionEvent tapping) so
    // anti-tamper overlays like iLotBet "The game appears abnormal" are never triggered.

    LaunchedEffect(isBrowserVisible, activeTab?.tabId, state.browserRetryNonce, activeBrowserError) {
        val tab = activeTab ?: return@LaunchedEffect
        val tabId = tab.tabId
        if (isBrowserVisible && activeBrowserError == null) {
            runCatching {
                tabManager.reactivateSession(tabId)
                geckoViewHolder.value?.let { view ->
                    val targetSession = tabManager.getOrCreateSessionSafe(tabId, tab.currentUrl)
                        ?: run {
                            localBrowserError = tabManager.browserError.value
                                ?: "Unable to open browser session for ${tab.title}."
                            return@LaunchedEffect
                        }
                    if (view.session !== targetSession) {
                        runCatching { view.releaseSession() }
                        view.setSession(targetSession)
                    }
                    runCatching { view.requestNewSurface() }
                    runCatching { frameCapturer?.attachView(view) }
                }
            }.onFailure { err ->
                AppCrashReporter.recordThrowable(
                    origin = AppCrashReporter.ORIGIN_GECKO_SESSION,
                    throwable = err,
                    summaryPrefix = "Failed attaching GeckoView session (tab=$tabId)"
                )
                localBrowserError = "${err::class.java.simpleName}: ${err.message ?: "Browser session attach failed"}"
            }
        }
    }

    // Release session only when BrowserScreen itself is genuinely disposed (e.g., all tabs closed or sign-out)
    DisposableEffect(Unit) {
        onDispose {
            geckoViewHolder.value?.let { view ->
                frameCapturer?.detachView(view)
                runCatching { view.releaseSession() }
            }
            geckoViewHolder.value = null
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .then(if (!isBrowserVisible) Modifier.clearAndSetSemantics {} else Modifier)
    ) {
        // 1. Single Slim Compact Header Row (frees 75-85% of viewport for live gameplay!)
        if (!focusMode) {
            val statusDotColor = when {
                telemetry.isAbnormalGame -> ext.dangerCrimson
                telemetry.isReconnecting -> ext.warningAmber
                iframeAttached -> ext.profitEmerald
                state.extensionConnected -> ext.warningAmber
                else -> ext.textSecondary
            }
            val activeIsLobby = activeTab?.gameId?.equals("LOBBY", ignoreCase = true) == true
            val activeTitleLabel = when {
                activeTab == null -> "No Tab"
                activeIsLobby -> "${activeTab.title} • Pick"
                else -> activeTab.title
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .padding(start = 8.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, statusDotColor.copy(alpha = 0.5f)),
                    modifier = Modifier.testTag("browser_active_provider_badge")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(statusDotColor)
                        )
                        Text(
                            text = activeSite?.displayName ?: activeProviderId,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                            color = ext.textPrimary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                // Compact Tab Switcher Dropdown Pill
                Box(modifier = Modifier.weight(1f)) {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, ext.borderSubtle),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 40.dp)
                            .minimumInteractiveComponentSize()
                            .clickable {
                                if (providerTabs.isNotEmpty()) {
                                    showTabSwitcherMenu = true
                                } else {
                                    showAddGameTabDialog = true
                                }
                            }
                            .testTag("browser_tab_switcher_button")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(7.dp)
                                        .clip(CircleShape)
                                        .background(if (isBotRunning) ext.profitEmerald else statusDotColor)
                                )
                                Text(
                                    text = activeTitleLabel,
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                    color = ext.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Icon(
                                imageVector = Icons.Filled.ExpandMore,
                                contentDescription = "Switch browser tab",
                                tint = ext.textSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }

                    DropdownMenu(
                        expanded = showTabSwitcherMenu,
                        onDismissRequest = { showTabSwitcherMenu = false }
                    ) {
                        providerTabs.forEach { tab ->
                            val isSelected = tab.tabId == activeTab?.tabId
                            val rt = state.runtimeStates.firstOrNull { it.tabId == tab.tabId }
                            val dot = when {
                                rt?.isRunning == 1 -> ext.profitEmerald
                                !tab.iframeUrl.isNullOrBlank() -> ext.warningAmber
                                else -> ext.textSecondary
                            }
                            DropdownMenuItem(
                                text = {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(dot)
                                        )
                                        Text(
                                            text = tab.title,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                            color = if (isSelected) ext.profitEmerald else ext.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                },
                                trailingIcon = {
                                    IconButton(
                                        onClick = {
                                            showTabSwitcherMenu = false
                                            onCloseTab(tab.tabId)
                                        }
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Close,
                                            contentDescription = "Close tab ${tab.title}",
                                            tint = ext.textSecondary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                },
                                onClick = {
                                    showTabSwitcherMenu = false
                                    if (isSelected) {
                                        showActiveGamePickerDialog = true
                                    } else {
                                        onSelectTab(tab.tabId)
                                    }
                                }
                            )
                        }
                        if (activeTab != null) {
                            DropdownMenuItem(
                                text = { Text("Pick Active Game", color = ext.textPrimary) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Filled.SportsEsports,
                                        contentDescription = null,
                                        tint = ext.profitEmerald,
                                        modifier = Modifier.size(18.dp)
                                    )
                                },
                                onClick = {
                                    showTabSwitcherMenu = false
                                    showActiveGamePickerDialog = true
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("New Tab on ${activeSite?.displayName ?: activeProviderId}", color = ext.profitEmerald) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Filled.Add,
                                    contentDescription = null,
                                    tint = ext.profitEmerald,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            onClick = {
                                showTabSwitcherMenu = false
                                showAddGameTabDialog = true
                            }
                        )
                    }
                }

                // Tools Sheet Button (URL bar, Back/Forward/Reload, Lobby, Calibrator, Games, Nav Order, Fleet)
                IconButton(
                    onClick = { showToolsSheet = true },
                    modifier = Modifier.testTag("browser_tools_button")
                ) {
                    Box {
                        Icon(
                            imageVector = Icons.Filled.Tune,
                            contentDescription = "Open browser tools",
                            tint = ext.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                        if (telemetry.isAbnormalGame) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(ext.dangerCrimson)
                                    .align(Alignment.TopEnd)
                            )
                        } else if (providerCalibrations.isNotEmpty()) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(ext.profitEmerald)
                                    .align(Alignment.TopEnd)
                            )
                        }
                    }
                }

                // Focus Mode Toggle (hides bottom nav & shrinks top bar for 80%+ live game view)
                IconButton(
                    onClick = onToggleFocusMode,
                    modifier = Modifier.testTag("browser_focus_toggle_button")
                ) {
                    Icon(
                        imageVector = Icons.Filled.Fullscreen,
                        contentDescription = "Enter Focus Mode",
                        tint = ext.profitEmerald,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }

        // Real-time GeckoView page load progress bar
        if (navSnapshot.isLoading) {
            LinearProgressIndicator(
                progress = { (navSnapshot.loadingProgress / 100f).coerceIn(0.05f, 1f) },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.5.dp),
                color = ext.profitEmerald,
                trackColor = Color.Transparent
            )
        } else {
            Spacer(modifier = Modifier.height(2.5.dp))
        }

        // 3. Full-Viewport Live Mozilla GeckoView + Collapsible Floating Bot HUD (or Clean Linked Launcher when no tab open)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            if (activeTab == null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 20.dp, vertical = 24.dp),
                    contentAlignment = Alignment.Center
                ) {
                    TerBetCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("browser_empty_launcher_card"),
                        contentPadding = PaddingValues(18.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.TrackChanges,
                                contentDescription = null,
                                tint = ext.profitEmerald,
                                modifier = Modifier.size(24.dp)
                            )
                            Text(
                                text = "Start a Linked Session",
                                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                                color = ext.textPrimary
                            )
                        }
                        Spacer(modifier = Modifier.height(8.dp))
                        Text(
                            text = "Launch from your active Target (carrying its linked strategy & game splits) or open a sportsbook tab directly.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = ext.textSecondary
                        )
                        Spacer(modifier = Modifier.height(14.dp))
                        if (linkedTarget != null) {
                            val targetTitle = linkedTarget.title.ifBlank { "${linkedTarget.timeframe.label} Target" }
                            Button(
                                onClick = { onLaunchTarget(linkedTarget.id) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = ext.profitEmerald,
                                    contentColor = Color.White
                                ),
                                shape = RoundedCornerShape(12.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(48.dp)
                                    .testTag("browser_launch_target_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "Launch \"$targetTitle\"",
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                        }
                        OutlinedButton(
                            onClick = onOpenTargets,
                            shape = RoundedCornerShape(12.dp),
                            border = BorderStroke(1.dp, ext.borderSubtle),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(44.dp)
                                .testTag("browser_manage_targets_button")
                        ) {
                            Text(
                                text = "Configure Targets & Splits",
                                style = MaterialTheme.typography.labelLarge,
                                color = ext.textPrimary
                            )
                        }
                        if (state.sportsbooks.isNotEmpty()) {
                            Spacer(modifier = Modifier.height(14.dp))
                            Text(
                                text = "OR OPEN SPORTSBOOK DIRECTLY",
                                style = MaterialTheme.typography.labelSmall,
                                color = ext.textSecondary
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                state.sportsbooks.forEach { site ->
                                    OutlinedButton(
                                        onClick = { onOpenSportsbook(site) },
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(1.dp, ext.borderSubtle),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                        modifier = Modifier.testTag("browser_quick_site_${site.providerId}")
                                    ) {
                                        Text(
                                            text = site.displayName,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = ext.textPrimary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else if (activeBrowserError != null) {
                BrowserRecoveryCard(
                    errorMessage = activeBrowserError,
                    onRetry = {
                        localBrowserError = null
                        onRetryBrowserEngine()
                    },
                    onViewCrashLog = onOpenDiagnostics,
                    onCloseProblemTab = {
                        localBrowserError = null
                        onCloseTab(activeTab.tabId)
                    }
                )
            } else {
                AndroidView(
                    factory = { context ->
                        try {
                            GeckoView(context).also { view ->
                                view.setBackgroundColor(viewportBgArgb)
                                runCatching { view.coverUntilFirstPaint(viewportBgArgb) }
                                view.setOnTouchListener { _, event ->
                                    if (event != null && (event.actionMasked == android.view.MotionEvent.ACTION_DOWN || event.actionMasked == android.view.MotionEvent.ACTION_MOVE)) {
                                        lastRealUserTouchAtMs.value = System.currentTimeMillis()
                                    }
                                    false
                                }
                                geckoViewHolder.value = view
                                runCatching { frameCapturer?.attachView(view) }
                                val session = tabManager.getOrCreateSessionSafe(activeTab.tabId, activeTab.currentUrl)
                                if (session != null) {
                                    tabManager.releaseOffscreenDisplay(activeTab.tabId)
                                    view.setSession(session)
                                } else {
                                    localBrowserError = tabManager.browserError.value
                                        ?: "Embedded browser engine could not initialize on this device."
                                }
                            }
                        } catch (err: Throwable) {
                            AppCrashReporter.recordThrowable(
                                origin = AppCrashReporter.ORIGIN_GECKO_RUNTIME,
                                throwable = err,
                                summaryPrefix = "Failed creating GeckoView host"
                            )
                            localBrowserError = "${err::class.java.simpleName}: ${err.message ?: "Failed creating GeckoView"}"
                            android.widget.FrameLayout(context).apply {
                                setBackgroundColor(viewportBgArgb)
                            }
                        }
                    },
                    update = { hostView ->
                        val view = hostView as? GeckoView ?: return@AndroidView
                        geckoViewHolder.value = view
                        if (activeBrowserError != null) return@AndroidView
                        try {
                            val targetSession = tabManager.getOrCreateSessionSafe(activeTab.tabId, activeTab.currentUrl)
                            if (targetSession == null) {
                                localBrowserError = tabManager.browserError.value
                                    ?: "Embedded browser session unavailable."
                                return@AndroidView
                            }
                            if (view.session !== targetSession) {
                                val previousSession = view.session
                                val previousTabId = tabManager.findTabIdForSession(previousSession)
                                runCatching { view.releaseSession() }
                                if (previousTabId != null && previousSession != null) {
                                    tabManager.attachOffscreenIfKeptAlive(previousTabId, previousSession)
                                }
                                tabManager.releaseOffscreenDisplay(activeTab.tabId)
                                view.setSession(targetSession)
                                if (isBrowserVisible) {
                                    runCatching { view.requestNewSurface() }
                                }
                            }
                            if (isBrowserVisible) {
                                runCatching { frameCapturer?.attachView(view) }
                            }
                        } catch (err: Throwable) {
                            AppCrashReporter.recordThrowable(
                                origin = AppCrashReporter.ORIGIN_GECKO_SESSION,
                                throwable = err,
                                summaryPrefix = "Failed updating GeckoView host (tab=${activeTab.tabId})"
                            )
                            localBrowserError = "${err::class.java.simpleName}: ${err.message ?: "Failed updating browser view"}"
                        }
                    },
                    onRelease = { hostView ->
                        (hostView as? GeckoView)?.let { view ->
                            val previousSession = view.session
                            val previousTabId = tabManager.findTabIdForSession(previousSession)
                            runCatching { frameCapturer?.detachView(view) }
                            runCatching { view.releaseSession() }
                            if (previousTabId != null && previousSession != null) {
                                tabManager.attachOffscreenIfKeptAlive(previousTabId, previousSession)
                            }
                            if (geckoViewHolder.value === view) {
                                geckoViewHolder.value = null
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag("geckoview_host")
                )

                // Minimal floating Focus Mode exit pill so live gameplay owns 80%+ of screen height
                if (focusMode) {
                    Surface(
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
                        border = BorderStroke(1.dp, ext.profitEmerald.copy(alpha = 0.65f)),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 8.dp, end = 8.dp)
                            .minimumInteractiveComponentSize()
                            .heightIn(min = 48.dp)
                            .clickable { onToggleFocusMode() }
                            .testTag("browser_focus_exit_pill")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (iframeAttached) ext.profitEmerald else ext.warningAmber)
                            )
                            Text(
                                text = "${activeTab.title} • Exit",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = ext.textPrimary,
                                maxLines = 1,
                                softWrap = false
                            )
                            Icon(
                                imageVector = Icons.Filled.FullscreenExit,
                                contentDescription = "Exit Focus Mode",
                                tint = ext.profitEmerald,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                // Calm non-blocking notice if the game displays an abnormal state modal (e.g. iLotBet anti-tamper popup)
                if (telemetry.isAbnormalGame && telemetry.gameAlertMessage != dismissedAbnormalAlertForMsg) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                        border = BorderStroke(1.dp, ext.warningAmber.copy(alpha = 0.8f)),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = if (focusMode) 60.dp else 8.dp)
                            .testTag("browser_abnormal_game_banner")
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Warning,
                                contentDescription = null,
                                tint = ext.warningAmber,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = "Game alert detected — keep-alive paused. Tap OK inside the game, then relaunch.",
                                style = MaterialTheme.typography.bodySmall,
                                color = ext.textPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            TextButton(
                                onClick = {
                                    dismissedAbnormalAlertForMsg = telemetry.gameAlertMessage
                                    onRecoverLobby()
                                }
                            ) {
                                Text("Lobby", color = ext.profitEmerald)
                            }
                            IconButton(
                                onClick = { dismissedAbnormalAlertForMsg = telemetry.gameAlertMessage }
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Dismiss game alert banner",
                                    tint = ext.textSecondary,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }

                if (showSpatialCalibrator) {
                    LiveSpatialCalibratorOverlay(
                        providerId = activeProviderId,
                        providerDisplayName = activeSite?.displayName ?: activeProviderId,
                        currentUrl = displayUrl,
                        selectedCrashGames = state.preferences.selectedCrashGames,
                        calibratedEntries = providerCalibrations,
                        testFeedback = state.calibrationTestFeedback,
                        inspectedHint = state.lastInspectedSpatialHint,
                        onInspectPoint = onInspectSpatialPoint,
                        onSaveSpatialCalibration = onSaveSpatialCalibration,
                        onTestSpatialTap = onTestSpatialTap,
                        onTestSearchFlow = onTestSearchFlow,
                        onDeleteCalibration = onDeleteCalibration,
                        onClearAllCalibrations = onClearAllCalibrations,
                        onClose = {
                            showSpatialCalibrator = false
                            calibratorOpenInGameControls = false
                            onClearCalibrationFeedback()
                        },
                        navOrderOverrides = state.preferences.providerNavOrderOverrides,
                        activeGameId = activeTab.gameId,
                        initialGameControlsMode = calibratorOpenInGameControls,
                        onSelectGameForTab = onSelectActiveTabGame,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                // 3b. Live Autonomous Mission & Hybrid Vision Navigator overlay stack
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    val activeMission = state.activeMission
                    if (activeMission != null) {
                        val currentStep = activeMission.steps.firstOrNull {
                            it.status == com.terbet.strategy.autopilot.MissionStepStatus.RUNNING ||
                                it.status == com.terbet.strategy.autopilot.MissionStepStatus.PAUSED_NEEDS_USER ||
                                it.status == com.terbet.strategy.autopilot.MissionStepStatus.FAILED
                        } ?: activeMission.steps.lastOrNull()
                        val completedCount = activeMission.steps.count {
                            it.status == com.terbet.strategy.autopilot.MissionStepStatus.COMPLETED
                        }
                        val totalSteps = activeMission.steps.size.coerceAtLeast(1)
                        val isAttention = activeMission.isPausedForUser ||
                            activeMission.steps.any { it.status == com.terbet.strategy.autopilot.MissionStepStatus.FAILED }
                        val isMonitoringLive = activeMission.isRunning &&
                            currentStep?.step?.command.equals("MONITOR_SESSION", ignoreCase = true)

                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("browser_autonomous_mission_banner"),
                            shape = RoundedCornerShape(12.dp),
                            color = if (isAttention) {
                                ext.dangerCrimson.copy(alpha = 0.94f)
                            } else {
                                MaterialTheme.colorScheme.surface.copy(alpha = 0.96f)
                            },
                            border = BorderStroke(
                                1.dp,
                                if (isAttention) ext.dangerCrimson else ext.profitEmerald.copy(alpha = if (isMonitoringLive) 0.9f else 0.7f)
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box {
                                    Icon(
                                        imageVector = if (isAttention) Icons.Filled.Warning else Icons.Filled.SmartToy,
                                        contentDescription = "Autonomous mission status",
                                        tint = if (isAttention) Color.White else ext.profitEmerald,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    if (isMonitoringLive) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .size(7.dp)
                                                .clip(CircleShape)
                                                .background(ext.profitEmerald)
                                        )
                                    }
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = when {
                                            activeMission.isPausedForUser -> "AI Mission Paused • Action Needed"
                                            isMonitoringLive -> "AI Mission Live • Monitoring Session"
                                            activeMission.isRunning -> "AI Mission ($completedCount/$totalSteps) • ${currentStep?.label ?: "Running"}"
                                            activeMission.isFinished -> "AI Mission ($completedCount/$totalSteps) • Finished"
                                            else -> "AI Mission ($completedCount/$totalSteps)"
                                        },
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                        color = if (isAttention) Color.White else ext.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val liveNavMessage = state.visionBanner
                                        ?.takeIf { activeMission.isRunning && it.isRunning && it.message.isNotBlank() }
                                        ?.message
                                    val sub = activeMission.blockerMessage?.takeIf { it.isNotBlank() }
                                        ?: liveNavMessage
                                        ?: currentStep?.detail?.takeIf { it.isNotBlank() }
                                        ?: activeMission.title
                                    if (sub.isNotBlank()) {
                                        Text(
                                            text = sub,
                                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                            color = if (isAttention) Color.White.copy(alpha = 0.92f) else ext.textSecondary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                if (activeMission.isPausedForUser) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = Color.White,
                                        modifier = Modifier
                                            .clickable(onClick = onResumeMission)
                                            .testTag("browser_mission_resume_button")
                                    ) {
                                        Text(
                                            text = "Resume",
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                            color = ext.dangerCrimson,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                        )
                                    }
                                } else if (activeMission.isRunning) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = ext.dangerCrimson.copy(alpha = 0.16f),
                                        border = BorderStroke(1.dp, ext.dangerCrimson.copy(alpha = 0.55f)),
                                        modifier = Modifier
                                            .clickable(onClick = onCancelMission)
                                            .testTag("browser_mission_stop_button")
                                    ) {
                                        Text(
                                            text = "Stop",
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                            color = ext.dangerCrimson,
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                        )
                                    }
                                } else {
                                    IconButton(
                                        onClick = onDismissMissionBanner,
                                        modifier = Modifier.size(32.dp).testTag("browser_mission_dismiss_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Close,
                                            contentDescription = "Dismiss mission banner",
                                            tint = if (isAttention) Color.White else ext.textSecondary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    val visionBanner = state.visionBanner
                    if (visionBanner != null && activeMission == null) {
                        val isBlocker = visionBanner.needsUserIntervention
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("browser_vision_banner"),
                            shape = RoundedCornerShape(12.dp),
                            color = if (isBlocker) ext.dangerCrimson.copy(alpha = 0.94f) else MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
                            border = BorderStroke(
                                1.dp,
                                if (isBlocker) ext.dangerCrimson else ext.profitEmerald.copy(alpha = 0.65f)
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Icon(
                                    imageVector = if (isBlocker) Icons.Filled.Warning else Icons.Filled.AutoAwesome,
                                    contentDescription = if (isBlocker) "User action required" else "Vision navigator active",
                                    tint = if (isBlocker) Color.White else ext.profitEmerald,
                                    modifier = Modifier.size(18.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = if (isBlocker) {
                                            "Action Required: ${visionBanner.blocker ?: "Complete Login / CAPTCHA"}"
                                        } else {
                                            "Hybrid Vision Navigator"
                                        },
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                        color = if (isBlocker) Color.White else ext.textPrimary
                                    )
                                    if (visionBanner.message.isNotBlank()) {
                                        Text(
                                            text = visionBanner.message,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = if (isBlocker) Color.White.copy(alpha = 0.92f) else ext.textSecondary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                IconButton(
                                    onClick = onDismissVisionBanner,
                                    modifier = Modifier.size(32.dp).testTag("browser_vision_banner_dismiss")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Close,
                                        contentDescription = "Dismiss Vision banner",
                                        tint = if (isBlocker) Color.White else ext.textSecondary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }

                    val pendingSaveLogin = state.pendingSaveLogin
                    if (pendingSaveLogin != null) {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("browser_save_login_banner"),
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.97f),
                            border = BorderStroke(1.dp, ext.profitEmerald.copy(alpha = 0.7f)),
                            shadowElevation = 6.dp
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Key,
                                        contentDescription = null,
                                        tint = ext.profitEmerald,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "Save login info for ${pendingSaveLogin.label}?",
                                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                            color = ext.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${pendingSaveLogin.username} • ${pendingSaveLogin.domain}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = ext.textSecondary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedButton(
                                        onClick = onDismissSavePendingLogin,
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(1.dp, ext.borderSubtle),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .testTag("browser_save_login_dismiss")
                                    ) {
                                        Text("Not Now", color = ext.textSecondary)
                                    }
                                    Button(
                                        onClick = onConfirmSavePendingLogin,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = ext.profitEmerald,
                                            contentColor = Color.White
                                        ),
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(48.dp)
                                            .testTag("browser_save_login_confirm")
                                    ) {
                                        Text("Save Login")
                                    }
                                }
                            }
                        }
                    }
                }

                // 4. 3-State Floating Bot HUD Overlay:
                //    MINIMIZED (tiny floating icon above site nav bar) -> COMPACT (normal bar) -> EXPANDED (full controls)
                if (hudMode == BotHudMode.MINIMIZED) {
                    val badgeBorder = when {
                        isDesyncPaused -> ext.dangerCrimson
                        isBotRunning -> ext.profitEmerald
                        else -> ext.borderSubtle
                    }
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
                        border = BorderStroke(1.5.dp, badgeBorder),
                        shadowElevation = 6.dp,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 12.dp, bottom = 62.dp)
                            .clickable { hudMode = BotHudMode.COMPACT }
                            .testTag("hud_minimized_bubble")
                    ) {
                        Row(
                            modifier = Modifier.padding(
                                horizontal = if (isBotRunning && telemetry.liveMultiplier != null) 12.dp else 13.dp,
                                vertical = 12.dp
                            ),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box {
                                Icon(
                                    imageVector = Icons.Filled.SmartToy,
                                    contentDescription = "Restore Bot HUD",
                                    tint = when {
                                        isDesyncPaused -> ext.dangerCrimson
                                        isBotRunning -> ext.profitEmerald
                                        else -> ext.textPrimary
                                    },
                                    modifier = Modifier.size(24.dp)
                                )
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(
                                            when {
                                                isDesyncPaused -> ext.dangerCrimson
                                                isBotRunning -> ext.profitEmerald
                                                else -> ext.textSecondary
                                            }
                                        )
                                )
                            }
                            if (isBotRunning && telemetry.liveMultiplier != null) {
                                Text(
                                    text = MoneyMath.formatMultiplier(telemetry.liveMultiplier),
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontFeatureSettings = "tnum"
                                    ),
                                    color = if (telemetry.phase == "CRASHED") ext.dangerCrimson else ext.profitEmerald,
                                    maxLines = 1
                                )
                            }
                        }
                    }
                } else {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 8.dp)
                ) {
                    TerBetCard(
                        modifier = Modifier.testTag("browser_bot_hud"),
                        backgroundColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
                        borderColor = if (isBotRunning) ext.profitEmerald.copy(alpha = 0.7f) else ext.borderSubtle,
                        contentPadding = PaddingValues(12.dp)
                    ) {
                        // Always-visible Compact HUD Header Bar
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable {
                                        hudMode = if (hudMode == BotHudMode.EXPANDED) {
                                            BotHudMode.COMPACT
                                        } else {
                                            BotHudMode.EXPANDED
                                        }
                                    }
                                    .testTag("hud_expand_toggle")
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.SmartToy,
                                    contentDescription = null,
                                    tint = if (isBotRunning) ext.profitEmerald else ext.textSecondary,
                                    modifier = Modifier.size(19.dp)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(
                                            text = telemetry.liveMultiplier?.let { MoneyMath.formatMultiplier(it) } ?: telemetry.phase,
                                            style = MaterialTheme.typography.titleMedium.copy(
                                                fontWeight = FontWeight.Bold,
                                                fontFeatureSettings = "tnum"
                                            ),
                                            color = if (telemetry.phase == "CRASHED") ext.dangerCrimson else ext.profitEmerald,
                                            maxLines = 1
                                        )
                                        Text(
                                            text = "• ${engineSnapshot?.strategyName ?: activeStrategy?.name ?: "Strategy"}",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = ext.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false)
                                        )
                                        StatusPill(
                                            text = when {
                                                isBotRunning && isInRecovery -> "RECOVERY"
                                                isBotRunning -> "RUNNING"
                                                isAbortedStatus -> "ABORTED"
                                                else -> "STOPPED"
                                            },
                                            tone = when {
                                                isBotRunning && isInRecovery -> PillTone.AMBER
                                                isBotRunning -> PillTone.EMERALD
                                                isAbortedStatus -> PillTone.CRIMSON
                                                else -> PillTone.NEUTRAL
                                            },
                                            showDot = isBotRunning,
                                            modifier = Modifier.testTag("hud_status_pill")
                                        )
                                    }
                                    val walletPrefix = if (currentMode == ExecutionMode.PAPER) "Paper" else "Wallet"
                                    val pnlSuffix = if (sessionProfit.compareTo(MoneyMath.ZERO) != 0) {
                                        " • P&L ${MoneyMath.formatNaira(sessionProfit, includePlusSign = true)}"
                                    } else {
                                        ""
                                    }
                                    Text(
                                        text = liveBalance?.let { "$walletPrefix: ${MoneyMath.formatNaira(it)}$pnlSuffix • ${currentMode.label}" }
                                            ?: "$walletPrefix: — • ${currentMode.label} • Tap to ${if (hudExpanded) "collapse" else "expand"}",
                                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                        color = if (isDesyncPaused) ext.dangerCrimson else ext.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                Icon(
                                    imageVector = if (hudExpanded) Icons.Filled.ExpandMore else Icons.Filled.ExpandLess,
                                    contentDescription = if (hudExpanded) "Collapse Bot HUD" else "Expand Bot HUD",
                                    tint = ext.textSecondary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                            if (!hudExpanded) {
                                if (!isBotRunning && (iframeAttached || telemetry.betPanelReady || currentMode == ExecutionMode.REAL)) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    OutlinedButton(
                                        onClick = onConfigureGameUi,
                                        enabled = !state.isConfiguringGameUi,
                                        shape = RoundedCornerShape(10.dp),
                                        border = BorderStroke(
                                            1.dp,
                                            if (autoCashoutVerified) ext.profitEmerald.copy(alpha = 0.7f) else ext.warningAmber.copy(alpha = 0.7f)
                                        ),
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                                        modifier = Modifier
                                            .height(38.dp)
                                            .testTag("hud_compact_setup_ui_button")
                                    ) {
                                        Icon(
                                            imageVector = if (autoCashoutVerified) Icons.Filled.CheckCircle else Icons.Filled.Tune,
                                            contentDescription = "Apply strategy settings to live game UI",
                                            tint = if (autoCashoutVerified) ext.profitEmerald else ext.warningAmber,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Spacer(modifier = Modifier.width(3.dp))
                                        Text(
                                            text = when {
                                                state.isConfiguringGameUi -> "…"
                                                autoCashoutVerified -> "UI ✓"
                                                else -> "Setup UI"
                                            },
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = if (autoCashoutVerified) ext.profitEmerald else ext.textPrimary,
                                            maxLines = 1
                                        )
                                    }
                                }
                                Spacer(modifier = Modifier.width(6.dp))
                                OutlinedButton(
                                    onClick = onToggleBot,
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, if (isBotRunning) ext.profitEmerald else ext.borderSubtle),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                    modifier = Modifier.height(38.dp).testTag("hud_compact_run_button")
                                ) {
                                    Icon(
                                        imageVector = if (isBotRunning) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                        contentDescription = if (isBotRunning) "Pause bot" else "Arm bot",
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text(if (isBotRunning) "Pause" else "Arm", style = MaterialTheme.typography.labelMedium)
                                }
                                if (anyBotRunning) {
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Button(
                                        onClick = onEmergencyStop,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = ext.dangerCrimson,
                                            contentColor = Color.White
                                        ),
                                        shape = RoundedCornerShape(10.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                        modifier = Modifier.height(38.dp).testTag("hud_compact_stop_button")
                                    ) {
                                        Text("STOP", style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold))
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.width(4.dp))
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = ext.surfaceInput,
                                border = BorderStroke(1.dp, ext.borderSubtle),
                                modifier = Modifier
                                    .size(38.dp)
                                    .clickable { hudMode = BotHudMode.MINIMIZED }
                                    .testTag("hud_minimize_button")
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = Icons.Filled.CloseFullscreen,
                                        contentDescription = "Minimize bot panel to floating icon",
                                        tint = ext.textSecondary,
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                            }
                        }

                        // Expanded Full Telemetry & Automation Controls
                        AnimatedVisibility(visible = hudExpanded) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            // Balance Desync / Interruption Alert Banner
                            if (isDesyncPaused && activeTab != null) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth().testTag("hud_desync_alert_banner"),
                                    shape = RoundedCornerShape(10.dp),
                                    color = ext.dangerCrimson.copy(alpha = 0.16f),
                                    border = BorderStroke(1.dp, ext.dangerCrimson.copy(alpha = 0.6f))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.Warning,
                                                contentDescription = "Balance Desync Guard Alert",
                                                tint = ext.dangerCrimson,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Text(
                                                text = "Balance Desync / Pause Guard active",
                                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                                color = ext.dangerCrimson
                                            )
                                        }
                                        TextButton(
                                            onClick = { onResumeDesync(activeTab.tabId) },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                            modifier = Modifier.testTag("hud_desync_resume_button")
                                        ) {
                                            Text("Verify & Resume", color = ext.profitEmerald, style = MaterialTheme.typography.labelMedium)
                                        }
                                    }
                                }
                            }

                            // Linked Target & Split selector strip (tapping pops up target selector dialog)
                            if (state.targets.isNotEmpty()) {
                                val targetLabel = linkedTarget?.title?.ifBlank { "${linkedTarget.timeframe.label} Target" }
                                    ?: "Select Target"
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = ext.surfaceInput,
                                    border = BorderStroke(1.dp, ext.borderSubtle),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { showTargetPickerDialog = true }
                                        .testTag("hud_target_link_strip")
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 10.dp, vertical = 7.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.TrackChanges,
                                                contentDescription = null,
                                                tint = ext.profitEmerald,
                                                modifier = Modifier.size(15.dp)
                                            )
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = if (linkedTarget != null) {
                                                        "$targetLabel • ${MoneyMath.formatCompactNaira(linkedTarget.currentAmount)} / ${MoneyMath.formatCompactNaira(linkedTarget.targetAmount)}"
                                                    } else {
                                                        "Select Target"
                                                    },
                                                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                                                    color = ext.textPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                if (linkedSplit != null) {
                                                    val splitGameLabel = linkedSplit.gameId.replace("_", " ").lowercase()
                                                        .split(" ").joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
                                                    Text(
                                                        text = "Split: $splitGameLabel (${MoneyMath.formatCompactNaira(linkedSplit.currentAmount)} / ${MoneyMath.formatCompactNaira(linkedSplit.allocatedAmount)})",
                                                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                                        color = ext.textSecondary,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis
                                                    )
                                                }
                                            }
                                        }
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = "Select ▾",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = ext.profitEmerald
                                        )
                                    }
                                }
                            }

                            // Strategy selector + REAL/PAPER toggle & Paper Reset (responsive 2-row layout)
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Box(modifier = Modifier.fillMaxWidth()) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = ext.surfaceInput,
                                        border = BorderStroke(1.dp, ext.borderSubtle),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable { strategyMenuExpanded = true }
                                            .testTag("hud_strategy_selector")
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 10.dp, vertical = 7.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "Rule: ${activeStrategy?.name ?: "Select"}",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = ext.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = "▾",
                                                style = MaterialTheme.typography.labelMedium,
                                                color = ext.textSecondary
                                            )
                                        }
                                    }
                                    DropdownMenu(
                                        expanded = strategyMenuExpanded,
                                        onDismissRequest = { strategyMenuExpanded = false }
                                    ) {
                                        state.strategies.forEach { strat ->
                                            DropdownMenuItem(
                                                text = { Text("${strat.name} (${MoneyMath.formatMultiplier(strat.targetOdds)})") },
                                                onClick = {
                                                    strategyMenuExpanded = false
                                                    onAssignStrategy(strat.id)
                                                }
                                            )
                                        }
                                    }
                                }

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(50))
                                            .background(ext.surfaceInput)
                                            .border(1.dp, ext.borderSubtle, RoundedCornerShape(50))
                                            .padding(3.dp)
                                    ) {
                                        listOf(ExecutionMode.REAL, ExecutionMode.PAPER).forEach { mode ->
                                            val selected = mode == currentMode
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(50))
                                                    .background(
                                                        when {
                                                            selected && mode == ExecutionMode.REAL -> ext.warningAmber
                                                            selected -> ext.profitEmerald
                                                            else -> Color.Transparent
                                                        }
                                                    )
                                                    .clickable {
                                                        if (activeTab != null) onSetExecutionMode(activeTab.tabId, mode)
                                                    }
                                                    .padding(horizontal = 14.dp, vertical = 6.dp)
                                                    .testTag("hud_mode_${mode.name.lowercase()}"),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Text(
                                                    text = mode.label,
                                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                    color = if (selected) Color.White else ext.textSecondary,
                                                    maxLines = 1,
                                                    softWrap = false
                                                )
                                            }
                                        }
                                    }

                                    if (currentMode == ExecutionMode.PAPER) {
                                        Surface(
                                            shape = RoundedCornerShape(50),
                                            color = ext.surfaceInput,
                                            border = BorderStroke(1.dp, ext.borderSubtle),
                                            modifier = Modifier
                                                .clickable { onResetPaperWallet() }
                                                .testTag("hud_reset_paper_wallet")
                                        ) {
                                            Text(
                                                text = "Reset ₦50k ↺",
                                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                                color = ext.textSecondary,
                                                maxLines = 1,
                                                softWrap = false,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            // Live Observed Crash Multipliers Strip (strictly real DOM data, hidden when none yet)
                            if (recentMultipliers.isNotEmpty()) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState())
                                ) {
                                    recentMultipliers.take(8).forEach { mult ->
                                        val chipColor = when {
                                            mult >= MoneyMath.ngn("4.00") -> Color(0xFF10B981)
                                            mult < MoneyMath.ngn("1.25") -> Color(0xFF8B5CF6)
                                            else -> Color(0xFF2563EB)
                                        }
                                        Box(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(50))
                                                .background(chipColor.copy(alpha = 0.85f))
                                                .padding(horizontal = 8.dp, vertical = 3.dp)
                                        ) {
                                            Text(
                                                text = MoneyMath.formatMultiplier(mult),
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontWeight = FontWeight.Bold,
                                                    fontFeatureSettings = "tnum"
                                                ),
                                                color = Color.White
                                            )
                                        }
                                    }
                                }
                            }

                            // Game UI Controller & Active Recovery Status Strip
                            if (iframeAttached || telemetry.betPanelReady || currentMode == ExecutionMode.REAL || isInRecovery) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = when {
                                        isInRecovery -> ext.warningAmber.copy(alpha = 0.14f)
                                        autoCashoutVerified -> ext.profitEmerald.copy(alpha = 0.12f)
                                        else -> ext.surfaceInput
                                    },
                                    border = BorderStroke(
                                        1.dp,
                                        when {
                                            isInRecovery -> ext.warningAmber.copy(alpha = 0.55f)
                                            autoCashoutVerified -> ext.profitEmerald.copy(alpha = 0.45f)
                                            else -> ext.borderSubtle
                                        }
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("hud_game_ui_status_strip")
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 10.dp, vertical = 7.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            modifier = Modifier.weight(1f),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Icon(
                                                imageVector = if (isInRecovery) Icons.Filled.Warning else Icons.Filled.GpsFixed,
                                                contentDescription = null,
                                                tint = when {
                                                    isInRecovery -> ext.warningAmber
                                                    autoCashoutVerified -> ext.profitEmerald
                                                    else -> ext.textSecondary
                                                },
                                                modifier = Modifier.size(15.dp)
                                            )
                                            val controllerStatusText = when {
                                                isInRecovery -> "Recovery Step $currentStep/$maxSteps • Next ${MoneyMath.formatNaira(nextStake)}"
                                                autoCashoutVerified -> {
                                                    val profilePrefix = gameUiProfileLabel?.let { "$it • " }.orEmpty()
                                                    val oddsStr = configuredCashoutOdds?.let { MoneyMath.formatMultiplier(it) }
                                                        ?: activeStrategy?.let { MoneyMath.formatMultiplier(it.targetOdds) }
                                                        ?: "—"
                                                    "${profilePrefix}Auto Cash Out $oddsStr ON"
                                                }
                                                else -> {
                                                    val oddsStr = activeStrategy?.let { MoneyMath.formatMultiplier(it.targetOdds) } ?: "—"
                                                    "Game UI • Tap Setup UI for Auto $oddsStr"
                                                }
                                            }
                                            Text(
                                                text = controllerStatusText,
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    fontWeight = FontWeight.SemiBold,
                                                    fontFeatureSettings = "tnum"
                                                ),
                                                color = when {
                                                    isInRecovery -> ext.warningAmber
                                                    autoCashoutVerified -> ext.profitEmerald
                                                    else -> ext.textSecondary
                                                },
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Row(
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Surface(
                                                shape = RoundedCornerShape(8.dp),
                                                color = if (autoCashoutVerified) {
                                                    ext.profitEmerald.copy(alpha = 0.16f)
                                                } else {
                                                    ext.profitEmerald
                                                },
                                                border = BorderStroke(1.dp, ext.profitEmerald.copy(alpha = 0.7f)),
                                                modifier = Modifier
                                                    .clickable(enabled = !state.isConfiguringGameUi) {
                                                        onConfigureGameUi()
                                                    }
                                                    .testTag("hud_setup_game_ui_button")
                                            ) {
                                                Text(
                                                    text = when {
                                                        state.isConfiguringGameUi -> "Applying…"
                                                        autoCashoutVerified -> "Re-apply"
                                                        else -> "Setup UI"
                                                    },
                                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                    color = if (autoCashoutVerified) ext.profitEmerald else Color.White,
                                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                                                )
                                            }
                                            Surface(
                                                shape = RoundedCornerShape(8.dp),
                                                color = MaterialTheme.colorScheme.surface,
                                                border = BorderStroke(1.dp, ext.borderSubtle),
                                                modifier = Modifier
                                                    .clickable {
                                                        calibratorOpenInGameControls = true
                                                        showSpatialCalibrator = true
                                                    }
                                                    .testTag("hud_calibrate_game_controls_button")
                                            ) {
                                                Text(
                                                    text = "Controls",
                                                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                                    color = ext.textPrimary,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            // 3 Live Telemetry Tiles: Trigger/Cooldown | Next Stake | Step
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                HudMetricTile(
                                    label = if (cooldownRemaining > 0 && !isInRecovery) "Cooldown" else "Trigger",
                                    value = if (cooldownRemaining > 0 && !isInRecovery) {
                                        "$cooldownRemaining rnd"
                                    } else if (isInRecovery) {
                                        "Immediate"
                                    } else {
                                        "$triggerStreak/$triggerRequired $triggerDirSymbol${MoneyMath.formatMultiplier(waitOdds)}"
                                    },
                                    valueColor = when {
                                        isInRecovery -> ext.warningAmber
                                        cooldownRemaining > 0 -> ext.warningAmber
                                        else -> ext.profitEmerald
                                    },
                                    modifier = Modifier.weight(1f)
                                )
                                HudMetricTile(
                                    label = "Next Stake",
                                    value = MoneyMath.formatNaira(nextStake),
                                    valueColor = if (isInRecovery) ext.warningAmber else ext.textPrimary,
                                    modifier = Modifier.weight(1f)
                                )
                                HudMetricTile(
                                    label = "Step",
                                    value = "$currentStep / $maxSteps",
                                    valueColor = if (isInRecovery) ext.warningAmber else ext.textPrimary,
                                    modifier = Modifier.weight(1f)
                                )
                            }

                            // Live Strategy Engine Status Log Strip
                            val latestLog = telemetry.logs.firstOrNull()
                            val isAlertLog = latestLog?.isError == true || isDesyncPaused || isAbortedStatus
                            val timePrefix = latestLog?.let {
                                SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date(it.timestampMs)) + " • "
                            }.orEmpty()
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(10.dp),
                                color = if (isAlertLog) ext.dangerCrimson.copy(alpha = 0.14f) else ext.profitPillBg,
                                border = BorderStroke(
                                    1.dp,
                                    if (isAlertLog) ext.dangerCrimson.copy(alpha = 0.45f) else ext.profitEmerald.copy(alpha = 0.35f)
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .clip(CircleShape)
                                            .background(if (isAlertLog) ext.dangerCrimson else ext.profitEmerald)
                                    )
                                    Text(
                                        text = "$timePrefix$statusLogText",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = if (isAbortedStatus) ext.dangerCrimson else ext.textPrimary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            // HUD Action Bar: Arm/Pause | OLED Dim | EMERGENCY STOP
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                OutlinedButton(
                                    onClick = onToggleBot,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, if (isBotRunning) ext.profitEmerald else ext.borderSubtle),
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                                    modifier = Modifier
                                        .weight(0.95f)
                                        .height(48.dp)
                                        .testTag("hud_run_pause_button")
                                ) {
                                    Icon(
                                        imageVector = if (isBotRunning) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text(
                                        text = if (isBotRunning) "Pause" else "Arm",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                OutlinedButton(
                                    onClick = onActivateOledDim,
                                    shape = RoundedCornerShape(12.dp),
                                    border = BorderStroke(1.dp, ext.borderSubtle),
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                                    modifier = Modifier
                                        .weight(1.15f)
                                        .height(48.dp)
                                        .testTag("hud_oled_dim_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Filled.Bedtime,
                                        contentDescription = null,
                                        modifier = Modifier.size(15.dp)
                                    )
                                    Spacer(modifier = Modifier.width(3.dp))
                                    Text(
                                        text = "OLED Dim",
                                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                if (anyBotRunning) {
                                    Button(
                                        onClick = onEmergencyStop,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = ext.dangerCrimson,
                                            contentColor = Color.White
                                        ),
                                        shape = RoundedCornerShape(12.dp),
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                                        modifier = Modifier
                                            .weight(1.05f)
                                            .height(48.dp)
                                            .testTag("hud_emergency_stop_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Warning,
                                            contentDescription = null,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Spacer(modifier = Modifier.width(3.dp))
                                        Text(
                                            text = "STOP",
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                } else {
                                    Button(
                                        onClick = {},
                                        enabled = false,
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = ext.surfaceInput,
                                            contentColor = ext.textSecondary,
                                            disabledContainerColor = ext.surfaceInput,
                                            disabledContentColor = ext.textSecondary
                                        ),
                                        border = BorderStroke(1.dp, ext.borderSubtle),
                                        shape = RoundedCornerShape(12.dp),
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                                        modifier = Modifier
                                            .weight(1.05f)
                                            .height(48.dp)
                                            .testTag("hud_stopped_state_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.StopCircle,
                                            contentDescription = null,
                                            modifier = Modifier.size(15.dp)
                                        )
                                        Spacer(modifier = Modifier.width(3.dp))
                                        Text(
                                            text = "Stopped",
                                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                }
                }
                }
            }
        }
    }

    if (showAddGameTabDialog) {
        val providerLabel = activeSite?.displayName ?: activeProviderId
        var customGameName by remember { mutableStateOf("") }
        val presets = remember(state.preferences.selectedCrashGames) {
            val selectedNames = state.preferences.selectedCrashGames.map {
                ProviderPlaybookRegistry.resolveDisplayName(it)
            }
            val extras = ProviderPlaybookRegistry.FOOTBALL_COM_CRASH_GAMES
                .map { it.displayName }
                .filterNot { it in selectedNames }
                .take(10)
            (selectedNames + extras).distinct()
        }
        AlertDialog(
            onDismissRequest = { showAddGameTabDialog = false },
            title = { Text("New Game Tab • $providerLabel") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Opens another game tab inside your active $providerLabel session.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = ext.textSecondary
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        presets.forEach { preset ->
                            Surface(
                                shape = RoundedCornerShape(50),
                                color = ext.surfaceInput,
                                border = BorderStroke(1.dp, ext.borderSubtle),
                                modifier = Modifier
                                    .clickable {
                                        onAddGameTab(preset)
                                        showAddGameTabDialog = false
                                    }
                                    .testTag("new_game_preset_${preset.lowercase().replace(" ", "_")}")
                            ) {
                                Text(
                                    text = preset,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = ext.textPrimary,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = customGameName,
                        onValueChange = { customGameName = it },
                        label = { Text("Or enter game name") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("new_game_custom_input")
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onAddGameTab(customGameName.ifBlank { "Game ${providerTabs.size + 1}" })
                        showAddGameTabDialog = false
                    },
                    modifier = Modifier.testTag("new_game_confirm_button")
                ) {
                    Text("Open Tab")
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddGameTabDialog = false }) { Text("Cancel") }
            }
        )
    }

    if (showActiveGamePickerDialog && activeTab != null) {
        val providerLabel = activeSite?.displayName ?: activeProviderId
        val providerGames = remember(activeProviderId, state.preferences.selectedCrashGames) {
            ProviderPlaybookRegistry.gamesForProvider(
                providerId = activeProviderId,
                priorityGameIds = state.preferences.selectedCrashGames
            )
        }
        var searchQuery by remember { mutableStateOf("") }
        var customGameInput by remember { mutableStateOf("") }
        val filteredGames = remember(providerGames, searchQuery) {
            val q = searchQuery.trim().lowercase()
            if (q.isEmpty()) providerGames
            else providerGames.filter {
                it.displayName.lowercase().contains(q) || it.gameId.lowercase().contains(q)
            }
        }
        val currentGameNorm = remember(activeTab.gameId) {
            HybridLobbyNavigator.normalizeGameId(activeTab.gameId)
        }

        AlertDialog(
            onDismissRequest = { showActiveGamePickerDialog = false },
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.SportsEsports,
                        contentDescription = null,
                        tint = ext.profitEmerald,
                        modifier = Modifier.size(20.dp)
                    )
                    Text("Active Game • $providerLabel")
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Tag which crash game is open in this tab so Setup UI, DOM checks, and per-game calibrations match automatically.",
                        style = MaterialTheme.typography.bodySmall,
                        color = ext.textSecondary
                    )
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        placeholder = { Text("Search $providerLabel crash games...") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("active_game_picker_search")
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        // Reset to Auto-detect Lobby
                        Surface(
                            shape = RoundedCornerShape(10.dp),
                            color = if (currentGameNorm == "LOBBY") ext.profitEmerald.copy(alpha = 0.14f) else ext.surfaceInput,
                            border = BorderStroke(
                                1.dp,
                                if (currentGameNorm == "LOBBY") ext.profitEmerald else ext.borderSubtle
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    onSelectActiveTabGame("LOBBY")
                                    showActiveGamePickerDialog = false
                                }
                                .testTag("active_game_picker_lobby")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "$providerLabel Lobby (Auto-detect)",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (currentGameNorm == "LOBBY") ext.profitEmerald else ext.textPrimary
                                )
                                if (currentGameNorm == "LOBBY") {
                                    Icon(
                                        imageVector = Icons.Filled.Check,
                                        contentDescription = "Selected",
                                        tint = ext.profitEmerald,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }

                        filteredGames.forEach { entry ->
                            val isCurrent = currentGameNorm == entry.gameId
                            val calibratedSet = remember(providerCalibrations, entry.gameId) {
                                com.terbet.core.browser.gameui.GameUiControlRegistry.extractCalibratedControls(
                                    gameId = entry.gameId,
                                    entries = providerCalibrations
                                )
                            }
                            val savedControlsCount = calibratedSet.points.size
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (isCurrent) ext.profitEmerald.copy(alpha = 0.14f) else ext.surfaceInput,
                                border = BorderStroke(
                                    1.dp,
                                    if (isCurrent) ext.profitEmerald else ext.borderSubtle
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onSelectActiveTabGame(entry.gameId)
                                        showActiveGamePickerDialog = false
                                    }
                                    .testTag("active_game_picker_item_${entry.gameId.lowercase()}")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 9.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = entry.displayName,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            color = if (isCurrent) ext.profitEmerald else ext.textPrimary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = if (savedControlsCount > 0) {
                                                "${entry.group} • $savedControlsCount/5 controls saved"
                                            } else {
                                                entry.group
                                            },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (savedControlsCount > 0) ext.profitEmerald else ext.textSecondary
                                        )
                                    }
                                    if (isCurrent) {
                                        Icon(
                                            imageVector = Icons.Filled.CheckCircle,
                                            contentDescription = "Active game",
                                            tint = ext.profitEmerald,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                    OutlinedTextField(
                        value = customGameInput,
                        onValueChange = { customGameInput = it },
                        label = { Text("Or type custom game name") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("active_game_picker_custom_input")
                    )
                }
            },
            confirmButton = {
                if (customGameInput.isNotBlank()) {
                    Button(
                        onClick = {
                            onSelectActiveTabGame(customGameInput.trim())
                            showActiveGamePickerDialog = false
                        },
                        modifier = Modifier.testTag("active_game_picker_custom_confirm")
                    ) {
                        Text("Use Custom")
                    }
                }
            },
            dismissButton = {
                TextButton(onClick = { showActiveGamePickerDialog = false }) { Text("Close") }
            }
        )
    }

    if (showTargetPickerDialog) {
        AlertDialog(
            onDismissRequest = { showTargetPickerDialog = false },
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Filled.TrackChanges,
                        contentDescription = null,
                        tint = ext.profitEmerald,
                        modifier = Modifier.size(20.dp)
                    )
                    Text("Select Target")
                }
            },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (state.targets.isEmpty()) {
                        Text(
                            text = "No targets created yet. Open Targets to create one.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = ext.textSecondary
                        )
                    } else {
                        state.targets.forEach { goal ->
                            val isSelected = goal.id == linkedTarget?.id
                            val goalTitle = goal.title.ifBlank { "${goal.timeframe.label} Profit Target" }
                            val goalStrategyName = state.strategies.firstOrNull { it.id == goal.strategyId }?.name
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected) ext.profitPillBg else ext.surfaceInput,
                                border = BorderStroke(
                                    1.dp,
                                    if (isSelected) ext.profitEmerald else ext.borderSubtle
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        onAssignTarget(goal.id, null)
                                        showTargetPickerDialog = false
                                    }
                                    .testTag("hud_pick_target_${goal.id}")
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Text(
                                                text = goalTitle,
                                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                                                color = if (isSelected) ext.profitEmerald else ext.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            StatusPill(
                                                text = goal.timeframe.label,
                                                tone = if (isSelected) PillTone.EMERALD else PillTone.NEUTRAL
                                            )
                                        }
                                        if (isSelected) {
                                            Icon(
                                                imageVector = Icons.Filled.Check,
                                                contentDescription = "Selected target",
                                                tint = ext.profitEmerald,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = "${MoneyMath.formatNaira(goal.currentAmount)} / ${MoneyMath.formatNaira(goal.targetAmount)}" +
                                            (goalStrategyName?.let { " • $it" }.orEmpty()),
                                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                        color = ext.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (goal.splits.isNotEmpty()) {
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            goal.splits.forEach { sp ->
                                                val splitSelected = sp.id == linkedSplit?.id
                                                val splitGame = sp.gameId.replace("_", " ").lowercase()
                                                    .split(" ").joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
                                                Surface(
                                                    shape = RoundedCornerShape(50),
                                                    color = if (splitSelected) ext.profitEmerald else MaterialTheme.colorScheme.surface,
                                                    border = BorderStroke(
                                                        1.dp,
                                                        if (splitSelected) ext.profitEmerald else ext.borderSubtle
                                                    ),
                                                    modifier = Modifier
                                                        .clickable {
                                                            onAssignTarget(goal.id, sp.id)
                                                            showTargetPickerDialog = false
                                                        }
                                                        .testTag("hud_pick_split_${sp.id}")
                                                ) {
                                                    Text(
                                                        text = "$splitGame (${MoneyMath.formatCompactNaira(sp.allocatedAmount)})",
                                                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                                        color = if (splitSelected) Color.White else ext.textPrimary,
                                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showTargetPickerDialog = false
                        onOpenTargets()
                    },
                    modifier = Modifier.testTag("hud_picker_manage_targets_button")
                ) {
                    Text("Manage Targets", color = ext.profitEmerald)
                }
            },
            dismissButton = {
                TextButton(onClick = { showTargetPickerDialog = false }) { Text("Close") }
            }
        )
    }

    if (showCrashRosterDialog) {
        CrashGameRosterDialog(
            selectedGameIds = state.preferences.selectedCrashGames,
            initialProviderFilter = activeProviderId,
            onToggleGame = onToggleCrashGame,
            onSetSelectedGames = onSetSelectedCrashGames,
            onLaunchGame = { gameId ->
                showCrashRosterDialog = false
                onLaunchCrashGame(gameId)
            },
            onDismiss = { showCrashRosterDialog = false }
        )
    }

    if (showNavOrderDialog) {
        NavigationOrderDialog(
            sportsbooks = state.sportsbooks,
            initialProviderId = activeProviderId,
            navOrderOverrides = state.preferences.providerNavOrderOverrides,
            calibrations = state.calibratedFingerprints,
            onSaveProviderOrder = onSaveProviderNavOrder,
            onResetProviderOrder = onResetProviderNavOrder,
            onDismiss = { showNavOrderDialog = false }
        )
    }

    if (state.showSavedLoginsPicker) {
        SavedLoginsPickerDialog(
            savedLogins = state.savedLogins,
            currentUrl = displayUrl,
            providerId = activeProviderId,
            siteLabel = activeSite?.displayName ?: SavedLoginVault.normalizeDomain(displayUrl),
            onAutofill = onAutofillSavedLogin,
            onSaveManual = onSaveManualLogin,
            onDelete = onDeleteSavedLogin,
            onDismiss = onDismissSavedLogins
        )
    }

    liveTabControlTargetId?.let { targetTabId ->
        LiveTabControlSheet(
            state = state,
            tabId = targetTabId,
            onDismiss = { liveTabControlTargetId = null },
            onControlLifecycle = onControlTabLifecycle,
            onAssignStrategy = onAssignTabStrategy,
            onApplyLiveEdit = onApplyLiveTabStrategyEdit
        )
    }

    if (showToolsSheet) {
        val toolsSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        val hasMatchingLogin = remember(state.savedLogins, displayUrl) {
            state.savedLogins.any { SavedLoginVault.domainsMatch(it.domain, displayUrl) }
        }
        val activePlaybook = remember(activeProviderId, displayUrl, state.preferences.providerNavOrderOverrides) {
            ProviderPlaybookRegistry.resolvePlaybook(
                providerId = activeProviderId,
                currentUrl = displayUrl,
                customOrderOverrides = state.preferences.providerNavOrderOverrides
            )
        }
        val primaryNavLabel = activePlaybook.orderedStrategies.firstOrNull()?.shortLabel ?: "Search"
        ModalBottomSheet(
            onDismissRequest = { showToolsSheet = false },
            sheetState = toolsSheetState,
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Browser Tools",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = ext.textPrimary
                    )
                    StatusPill(
                        text = when {
                            telemetry.isAbnormalGame -> "GAME ALERT"
                            telemetry.isReconnecting -> "RECONNECTING"
                            iframeAttached -> "IFRAME OK"
                            state.extensionConnected -> "BRIDGE OK"
                            else -> "LOADING"
                        },
                        tone = when {
                            telemetry.isAbnormalGame -> PillTone.CRIMSON
                            telemetry.isReconnecting -> PillTone.AMBER
                            iframeAttached -> PillTone.EMERALD
                            state.extensionConnected -> PillTone.AMBER
                            else -> PillTone.NEUTRAL
                        }
                    )
                }

                // Address bar & Navigation controls
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.background,
                    border = BorderStroke(1.dp, if (isUrlEditing) ext.profitEmerald else ext.borderSubtle)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Lock,
                            contentDescription = "HTTPS",
                            tint = if (displayUrl.startsWith("https://")) ext.profitEmerald else ext.warningAmber,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        BasicTextField(
                            value = urlInput,
                            onValueChange = { urlInput = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyMedium.copy(color = ext.textPrimary),
                            cursorBrush = SolidColor(ext.profitEmerald),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(
                                onGo = {
                                    isUrlEditing = false
                                    wasUrlFocused = false
                                    focusManager.clearFocus()
                                    showToolsSheet = false
                                    onNavigateUrl(urlInput.text)
                                }
                            ),
                            modifier = Modifier
                                .weight(1f)
                                .horizontalScroll(urlScrollState)
                                .padding(vertical = 12.dp)
                                .onFocusChanged { focusState ->
                                    if (focusState.isFocused && !wasUrlFocused) {
                                        urlInput = urlInput.copy(selection = TextRange(0, urlInput.text.length))
                                    }
                                    wasUrlFocused = focusState.isFocused
                                    isUrlEditing = focusState.isFocused
                                }
                                .testTag("browser_url_input")
                        )
                        if (urlInput.text.isNotEmpty() && isUrlEditing) {
                            IconButton(
                                onClick = { urlInput = TextFieldValue("") },
                                modifier = Modifier.testTag("browser_url_clear_button")
                            ) {
                                Icon(Icons.Filled.Clear, contentDescription = "Clear URL", tint = ext.textSecondary, modifier = Modifier.size(18.dp))
                            }
                        }
                        IconButton(
                            onClick = {
                                isUrlEditing = false
                                wasUrlFocused = false
                                focusManager.clearFocus()
                                showToolsSheet = false
                                onNavigateUrl(urlInput.text)
                            },
                            modifier = Modifier.testTag("browser_url_go_button")
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Open URL", tint = ext.profitEmerald, modifier = Modifier.size(18.dp))
                        }
                    }
                }

                // Back / Forward / Reload / Saved Logins row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { onGoBack() },
                        enabled = navSnapshot.canGoBack,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        modifier = Modifier.weight(1f).height(48.dp).testTag("browser_back_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", modifier = Modifier.size(18.dp))
                    }
                    OutlinedButton(
                        onClick = { onGoForward() },
                        enabled = navSnapshot.canGoForward,
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        modifier = Modifier.weight(1f).height(48.dp).testTag("browser_forward_button")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Forward", modifier = Modifier.size(18.dp))
                    }
                    OutlinedButton(
                        onClick = {
                            showToolsSheet = false
                            geckoViewHolder.value?.let { v -> runCatching { v.requestNewSurface() } }
                            onReload()
                        },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        modifier = Modifier.weight(1f).height(48.dp).testTag("browser_reload_button")
                    ) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Reload page", modifier = Modifier.size(18.dp))
                    }
                    OutlinedButton(
                        onClick = {
                            showToolsSheet = false
                            onOpenSavedLogins()
                        },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        border = BorderStroke(1.dp, if (hasMatchingLogin) ext.profitEmerald else ext.borderSubtle),
                        modifier = Modifier.weight(1f).height(48.dp).testTag("browser_saved_logins_button")
                    ) {
                        Icon(
                            Icons.Filled.Key,
                            contentDescription = "Saved sportsbook logins",
                            tint = if (hasMatchingLogin) ext.profitEmerald else ext.textPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                // Smart Tools actions
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            showToolsSheet = false
                            geckoViewHolder.value?.let { v -> runCatching { v.requestNewSurface() } }
                            onRecoverLobby()
                        },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier.weight(1f).height(48.dp).testTag("browser_recover_lobby_button")
                    ) {
                        Icon(Icons.Filled.Home, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Lobby", maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        onClick = {
                            showToolsSheet = false
                            if (!showSpatialCalibrator) {
                                calibratorOpenInGameControls = iframeAttached
                                showSpatialCalibrator = true
                            } else {
                                showSpatialCalibrator = false
                                onClearCalibrationFeedback()
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        border = BorderStroke(1.dp, if (providerCalibrations.isNotEmpty() || showSpatialCalibrator) ext.profitEmerald else ext.borderSubtle),
                        modifier = Modifier.weight(1f).height(48.dp).testTag("browser_calibrate_button")
                    ) {
                        Icon(
                            if (providerCalibrations.isNotEmpty()) Icons.Filled.CheckCircle else Icons.Filled.TrackChanges,
                            contentDescription = null,
                            tint = if (providerCalibrations.isNotEmpty()) ext.profitEmerald else ext.textPrimary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            if (showSpatialCalibrator) "Close" else "Calibrate (${providerCalibrations.size})",
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = {
                            showToolsSheet = false
                            showCrashRosterDialog = true
                        },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier.weight(1f).height(48.dp).testTag("browser_crash_roster_button")
                    ) {
                        Icon(Icons.Filled.SportsEsports, contentDescription = null, tint = ext.profitEmerald, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Games (${state.preferences.selectedCrashGames.size})", maxLines = 1, softWrap = false)
                    }
                    OutlinedButton(
                        onClick = {
                            showToolsSheet = false
                            showNavOrderDialog = true
                        },
                        shape = RoundedCornerShape(10.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier.weight(1f).height(48.dp).testTag("browser_nav_order_button")
                    ) {
                        Icon(Icons.Filled.Route, contentDescription = null, tint = ext.profitEmerald, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("1st: $primaryNavLabel", maxLines = 1, softWrap = false)
                    }
                }

                if (!iframeAttached) {
                    Button(
                        onClick = {
                            showToolsSheet = false
                            onLaunchVisionNavigator()
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = ext.profitEmerald, contentColor = Color.White),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().height(48.dp).testTag("browser_vision_autofind_button")
                    ) {
                        Icon(Icons.Filled.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Auto-Find Game Lobby")
                    }
                }

                // Multi-Tab Fleet Status Strip inside Tools sheet so it never steals live game height
                FleetStatusStrip(
                    state = state,
                    onOpenTabControl = { targetTabId ->
                        showToolsSheet = false
                        liveTabControlTargetId = targetTabId
                    },
                    onOpenFleetSettings = {
                        showToolsSheet = false
                        showFleetSettingsSheet = true
                    }
                )
            }
        }
    }

    if (showFleetSettingsSheet) {
        OrchestratorFleetSettingsSheet(
            config = state.orchestratorConfig,
            onDismiss = { showFleetSettingsSheet = false },
            onSaveConfig = onSaveOrchestratorConfig
        )
    }

    state.pendingCeilingProposal?.let { proposal ->
        CopilotCeilingApprovalSheet(
            proposal = proposal,
            onApprove = onApproveCeilingOverride,
            onReject = onDismissCeilingOverride
        )
    }

}

@Composable
private fun SavedLoginsPickerDialog(
    savedLogins: List<SavedLoginUiModel>,
    currentUrl: String,
    providerId: String,
    siteLabel: String,
    onAutofill: (String) -> Unit,
    onSaveManual: (providerId: String, domain: String, label: String, username: String, password: String) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val ext = TerBetThemeTokens.colors
    val currentDomain = remember(currentUrl) { SavedLoginVault.normalizeDomain(currentUrl) }
    val matching = remember(savedLogins, currentDomain) {
        savedLogins.filter { SavedLoginVault.domainsMatch(it.domain, currentDomain) }
    }
    val others = remember(savedLogins, matching) {
        val matchIds = matching.map { it.id }.toSet()
        savedLogins.filterNot { it.id in matchIds }
    }
    var showAddForm by remember { mutableStateOf(savedLogins.isEmpty()) }
    var usernameInput by remember { mutableStateOf("") }
    var passwordInput by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.Key,
                    contentDescription = null,
                    tint = ext.profitEmerald,
                    modifier = Modifier.size(20.dp)
                )
                Text("Saved Logins")
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "Tap an account to fill the open login form on ${siteLabel.ifBlank { currentDomain }}. Passwords are Keystore-encrypted.",
                    style = MaterialTheme.typography.bodySmall,
                    color = ext.textSecondary
                )

                if (matching.isNotEmpty()) {
                    Text(
                        text = "THIS SITE (${currentDomain.ifBlank { siteLabel }})",
                        style = MaterialTheme.typography.labelSmall,
                        color = ext.profitEmerald
                    )
                    matching.forEach { entry ->
                        SavedLoginAccountRow(
                            entry = entry,
                            isCurrentSite = true,
                            onAutofill = { onAutofill(entry.id) },
                            onDelete = { onDelete(entry.id) }
                        )
                    }
                }

                if (others.isNotEmpty()) {
                    Text(
                        text = "OTHER SAVED ACCOUNTS",
                        style = MaterialTheme.typography.labelSmall,
                        color = ext.textSecondary
                    )
                    others.forEach { entry ->
                        SavedLoginAccountRow(
                            entry = entry,
                            isCurrentSite = false,
                            onAutofill = { onAutofill(entry.id) },
                            onDelete = { onDelete(entry.id) }
                        )
                    }
                }

                if (savedLogins.isEmpty()) {
                    Text(
                        text = "No saved sportsbook accounts yet. Sign in on any site or add an account below.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = ext.textSecondary
                    )
                }

                TextButton(
                    onClick = { showAddForm = !showAddForm },
                    modifier = Modifier.testTag("saved_logins_toggle_add_button")
                ) {
                    Text(
                        text = if (showAddForm) "Hide Add Account" else "+ Add Account for ${currentDomain.ifBlank { siteLabel }}",
                        color = ext.profitEmerald
                    )
                }

                if (showAddForm) {
                    OutlinedTextField(
                        value = usernameInput,
                        onValueChange = { usernameInput = it },
                        label = { Text("Phone, Email, or Username") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("saved_login_add_username")
                    )
                    OutlinedTextField(
                        value = passwordInput,
                        onValueChange = { passwordInput = it },
                        label = { Text("Password") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("saved_login_add_password")
                    )
                    Button(
                        onClick = {
                            onSaveManual(
                                providerId,
                                currentDomain.ifBlank { "football.com" },
                                siteLabel.ifBlank { currentDomain },
                                usernameInput,
                                passwordInput
                            )
                            usernameInput = ""
                            passwordInput = ""
                            showAddForm = false
                        },
                        enabled = usernameInput.isNotBlank() && passwordInput.isNotBlank(),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = ext.profitEmerald,
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .testTag("saved_login_add_save_button")
                    ) {
                        Text("Save Encrypted Login")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}

@Composable
private fun SavedLoginAccountRow(
    entry: SavedLoginUiModel,
    isCurrentSite: Boolean,
    onAutofill: () -> Unit,
    onDelete: () -> Unit
) {
    val ext = TerBetThemeTokens.colors
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = if (isCurrentSite) ext.profitPillBg else ext.surfaceInput,
        border = BorderStroke(
            1.dp,
            if (isCurrentSite) ext.profitEmerald.copy(alpha = 0.65f) else ext.borderSubtle
        ),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onAutofill)
            .testTag("saved_login_pick_${entry.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = entry.username,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = if (isCurrentSite) ext.profitEmerald else ext.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${entry.label} • ${entry.domain} • Tap to fill",
                    style = MaterialTheme.typography.labelSmall,
                    color = ext.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            IconButton(
                onClick = onDelete,
                modifier = Modifier.testTag("saved_login_delete_${entry.id}")
            ) {
                Icon(
                    imageVector = Icons.Filled.DeleteOutline,
                    contentDescription = "Delete saved login ${entry.username}",
                    tint = ext.textSecondary,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

private enum class BotHudMode {
    MINIMIZED,
    COMPACT,
    EXPANDED
}

@Composable
private fun HudMetricTile(
    label: String,
    value: String,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    val ext = TerBetThemeTokens.colors
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(ext.surfaceInput)
            .border(1.dp, ext.borderSubtle, RoundedCornerShape(12.dp))
            .padding(horizontal = 8.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(text = label, style = MaterialTheme.typography.labelSmall, color = ext.textSecondary)
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium.copy(
                fontWeight = FontWeight.Bold,
                fontFeatureSettings = "tnum"
            ),
            color = valueColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private fun parseRecentMultipliers(rawJson: String?): List<BigDecimal> {
    if (rawJson.isNullOrBlank() || rawJson == "[]") return emptyList()
    return rawJson.removePrefix("[").removeSuffix("]")
        .split(",")
        .mapNotNull { it.trim().toBigDecimalOrNull()?.setScale(2, MoneyMath.ROUNDING) }
}
