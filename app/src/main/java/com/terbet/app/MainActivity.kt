package com.terbet.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.SmartToy
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.TrackChanges
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.R
import com.terbet.core.browser.AutoSwitchPolicy
import com.terbet.core.designsystem.BottomNavDestination
import com.terbet.core.designsystem.TerBetBottomNavBar
import com.terbet.core.designsystem.TerBetTheme
import com.terbet.core.designsystem.TerBetThemeTokens
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.TargetTimeframe
import com.terbet.core.security.AuthState
import com.terbet.core.security.BiometricAuthOutcome
import com.terbet.core.security.LockState
import com.terbet.feature.agent.AgentChatScreen
import com.terbet.feature.auth.LoginScreen
import com.terbet.feature.autopilot.AutopilotSettingsScreen
import com.terbet.feature.browser.BrowserScreen
import com.terbet.feature.dashboard.DashboardScreen
import com.terbet.feature.diagnostics.DiagnosticsRecoveryScreen
import com.terbet.feature.home.HomepageScreen
import com.terbet.feature.security.AppLockScreen
import com.terbet.feature.security.OledShieldOverlay
import com.terbet.feature.strategy.StrategyStudioScreen
import com.terbet.feature.targets.TargetsAnalyticsScreen
import com.terbet.feature.targets.export.LedgerExporter
import kotlinx.serialization.Serializable

@Serializable data object RouteDashboard
@Serializable data object RouteBrowser
@Serializable data object RouteStrategies
@Serializable data object RouteTargets
@Serializable data object RouteAutopilot
@Serializable data object RouteAgentChat

class MainActivity : FragmentActivity() {

    private val viewModel: TerBetViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        runCatching { installSplashScreen() }
        super.onCreate(savedInstanceState)
        runCatching { enableEdgeToEdge() }

        setContent {
            val state by viewModel.uiState.collectAsStateWithLifecycle()

            // Dynamically apply FLAG_SECURE (opt-in Privacy Shield), FLAG_KEEP_SCREEN_ON, and OLED 1% brightness
            LaunchedEffect(state.preferences.hideInRecents) {
                runCatching {
                    if (state.preferences.hideInRecents) {
                        window.setFlags(
                            WindowManager.LayoutParams.FLAG_SECURE,
                            WindowManager.LayoutParams.FLAG_SECURE
                        )
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                    }
                }
            }

            LaunchedEffect(state.preferences.keepScreenAwake, state.oledDimActive) {
                runCatching {
                    if (state.preferences.keepScreenAwake || state.oledDimActive) {
                        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                }
            }

            LaunchedEffect(state.oledDimActive) {
                runCatching {
                    val lp = window.attributes
                    lp.screenBrightness = if (state.oledDimActive) {
                        0.01f
                    } else {
                        WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                    }
                    window.attributes = lp
                }
            }

            // Runtime POST_NOTIFICATIONS request on Android 13+
            val notificationPermissionLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission()
            ) { _ ->
                viewModel.refreshSystemHealth()
            }

            LaunchedEffect(Unit) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    val granted = runCatching {
                        ContextCompat.checkSelfPermission(
                            this@MainActivity,
                            Manifest.permission.POST_NOTIFICATIONS
                        ) == PackageManager.PERMISSION_GRANTED
                    }.getOrDefault(true)
                    if (!granted) {
                        runCatching {
                            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                    }
                }
            }

            // Zero-permission Storage Access Framework (SAF) CSV export launcher
            val safCsvExportLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.CreateDocument("text/csv")
            ) { uri ->
                if (uri != null) {
                    viewModel.exportLedgerToUri(uri)
                }
            }

            val isDarkTheme = when (state.preferences.themeMode) {
                com.terbet.core.model.ThemeMode.DARK -> true
                com.terbet.core.model.ThemeMode.LIGHT -> false
                com.terbet.core.model.ThemeMode.SYSTEM -> androidx.compose.foundation.isSystemInDarkTheme()
            }

            LaunchedEffect(isDarkTheme) {
                runCatching {
                    val controller = WindowCompat.getInsetsController(window, window.decorView)
                    controller.isAppearanceLightStatusBars = !isDarkTheme
                    controller.isAppearanceLightNavigationBars = !isDarkTheme
                }
            }

            TerBetTheme(themeMode = state.preferences.themeMode) {
                TerBetRootHost(
                    state = state,
                    viewModel = viewModel,
                    onTriggerBiometric = {
                        viewModel.container.biometricAuthManager.authenticate(this@MainActivity) { outcome ->
                            when (outcome) {
                                BiometricAuthOutcome.Succeeded -> viewModel.unlockFromBiometric()
                                BiometricAuthOutcome.KeyInvalidatedRequirePin -> {
                                    // Require PIN first, then regenerate biometric key on next enable
                                    viewModel.container.biometricAuthManager.regenerateKeyAfterPinUnlock()
                                }
                                is BiometricAuthOutcome.FailedOrCancelled -> Unit
                            }
                        }
                    },
                    onRequestBatteryWhitelist = {
                        runCatching { startActivity(viewModel.container.systemHealthManager.buildBatteryWhitelistIntent()) }
                    },
                    onOpenOemAutoStart = {
                        runCatching { startActivity(viewModel.container.systemHealthManager.buildOemAutoStartIntent()) }
                    },
                    onExportCsvSaf = {
                        safCsvExportLauncher.launch(LedgerExporter.suggestedFilename("csv"))
                    },
                    onLaunchApkInstaller = { installIntent ->
                        runCatching { startActivity(installIntent) }
                    }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.refreshSystemHealth()
        viewModel.refreshAppClientConfig()
    }
}

@Composable
private fun TerBetRootHost(
    state: TerBetUiState,
    viewModel: TerBetViewModel,
    onTriggerBiometric: () -> Unit,
    onRequestBatteryWhitelist: () -> Unit,
    onOpenOemAutoStart: () -> Unit,
    onExportCsvSaf: () -> Unit,
    onLaunchApkInstaller: (Intent) -> Unit
) {
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }
    var openAntiKillWizardOnSettings by remember { mutableStateOf(false) }
    var focusedStrategyId by remember { mutableStateOf<String?>(null) }

    // Backend-controlled Homepage state:
    // - When showHomepageOnApp == true: starts on Homepage (unless coming straight out of Login/Register)
    // - When showHomepageOnApp == false: Homepage is completely hidden everywhere
    val isUnauthenticated = state.authState is AuthState.Unauthenticated
    val isDeviceLimitBlocked = state.authState is AuthState.DeviceLimitBlocked
    val homepageAllowed = state.preferences.showHomepageOnApp
    var showGuestAuthForm by remember { mutableStateOf(false) }
    var guestAuthRegisterInitially by remember { mutableStateOf(false) }
    var viewingMemberHomepage by remember { mutableStateOf(true) }
    var pendingMemberDestination by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(state.authState) {
        if (state.authState is AuthState.Authenticated || state.authState is AuthState.SubscriptionExpired) {
            // If user just completed sign-in/registration from LoginScreen, land straight in Workspace
            if (showGuestAuthForm) {
                viewingMemberHomepage = false
                showGuestAuthForm = false
            }
        } else if (state.authState is AuthState.Unauthenticated) {
            // Reset member homepage flag for next login & return guest to Homepage if allowed
            viewingMemberHomepage = true
        }
    }

    LaunchedEffect(state.syncFeedbackMessage) {
        state.syncFeedbackMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.clearFeedback()
        }
    }

    val navItems = listOf(
        BottomNavDestination("home", stringResource(R.string.nav_home), Icons.Filled.Home, "nav_home"),
        BottomNavDestination("browser", stringResource(R.string.nav_browser), Icons.Filled.Explore, "nav_browser"),
        BottomNavDestination("strategies", stringResource(R.string.nav_strategies), Icons.Filled.Tune, "nav_strategies"),
        BottomNavDestination("targets", stringResource(R.string.nav_targets), Icons.Filled.TrackChanges, "nav_targets"),
        BottomNavDestination("autopilot", stringResource(R.string.nav_autopilot), Icons.Filled.SmartToy, "nav_autopilot")
    )

    val currentBackStack by navController.currentBackStackEntryAsState()
    val currentRouteName = currentBackStack?.destination?.route.orEmpty()
    val selectedTabId = when {
        currentRouteName.contains("RouteBrowser") -> "browser"
        currentRouteName.contains("RouteStrategies") -> "strategies"
        currentRouteName.contains("RouteTargets") -> "targets"
        currentRouteName.contains("RouteAutopilot") -> "autopilot"
        else -> "home"
    }

    fun navigateToTab(tabId: String) {
        if (tabId == "browser") {
            viewModel.activateBrowserSession()
        }
        val route: Any = when (tabId) {
            "browser" -> RouteBrowser
            "strategies" -> RouteStrategies
            "targets" -> RouteTargets
            "autopilot" -> RouteAutopilot
            else -> RouteDashboard
        }
        navController.navigate(route) {
            popUpTo(RouteDashboard) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    // 0. Copyable Crash Diagnostics & Safe Recovery screen (shown BEFORE mounting any browser tab)
    if (state.showDiagnosticsScreen) {
        DiagnosticsRecoveryScreen(
            report = state.latestCrashReport,
            savedTabCount = state.tabs.size,
            onDismissKeepTabsPaused = viewModel::dismissDiagnosticsScreen,
            onClearTabsAndOpenDashboard = viewModel::clearAllSavedTabsAndOpenDashboard,
            onClearReport = viewModel::clearCrashLog
        )
        return
    }

    // 1. Device-limit blocked state always shows the resolution screen
    if (isDeviceLimitBlocked) {
        val blockedMsg = (state.authState as? AuthState.DeviceLimitBlocked)?.message
        LoginScreen(
            isLoading = state.loginLoading,
            errorMessage = state.loginError,
            deviceLimitMessage = blockedMsg,
            serverBaseUrl = state.preferences.cloudBaseUrl,
            onSignIn = { identifier, password -> viewModel.signIn(identifier, password, null) },
            onRegister = viewModel::register,
            onClearError = viewModel::clearAuthError,
            onRetryAfterDeviceLimit = viewModel::clearDeviceLimitState,
            onUpdateServerUrl = { newUrl ->
                viewModel.saveCloudSettings(newUrl, state.preferences.provisioningKey)
            }
        )
        return
    }

    // 2. Unauthenticated flow: show Homepage if enabled by backend and user hasn't opened Sign In / Register yet
    if (isUnauthenticated) {
        if (homepageAllowed && !showGuestAuthForm) {
            HomepageScreen(
                state = state,
                onToggleTheme = viewModel::cycleThemeQuick,
                onOpenSignIn = {
                    guestAuthRegisterInitially = false
                    showGuestAuthForm = true
                },
                onOpenRegister = {
                    guestAuthRegisterInitially = true
                    showGuestAuthForm = true
                },
                onEnterWorkspace = {
                    guestAuthRegisterInitially = false
                    showGuestAuthForm = true
                },
                onOpenBrowser = {
                    guestAuthRegisterInitially = false
                    showGuestAuthForm = true
                },
                onOpenStrategies = {
                    guestAuthRegisterInitially = false
                    showGuestAuthForm = true
                },
                onOpenTargets = {
                    guestAuthRegisterInitially = false
                    showGuestAuthForm = true
                },
                onOpenAgentConsole = {
                    guestAuthRegisterInitially = false
                    showGuestAuthForm = true
                },
                onSignOut = {}
            )
            return
        }

        LoginScreen(
            isLoading = state.loginLoading,
            errorMessage = state.loginError,
            deviceLimitMessage = null,
            serverBaseUrl = state.preferences.cloudBaseUrl,
            initialRegisterMode = guestAuthRegisterInitially,
            onBackToHomepage = if (homepageAllowed) {
                { showGuestAuthForm = false }
            } else {
                null
            },
            onSignIn = { identifier, password -> viewModel.signIn(identifier, password, null) },
            onRegister = viewModel::register,
            onClearError = viewModel::clearAuthError,
            onRetryAfterDeviceLimit = viewModel::clearDeviceLimitState,
            onUpdateServerUrl = { newUrl ->
                viewModel.saveCloudSettings(newUrl, state.preferences.provisioningKey)
            }
        )
        return
    }

    val showMemberHomepage = homepageAllowed &&
        viewingMemberHomepage &&
        state.lockState != LockState.LOCKED &&
        !state.oledDimActive

    // 3. Authenticated flow: only early-return Member Homepage if no live browser tabs exist yet
    if (showMemberHomepage && state.tabs.isEmpty()) {
        BackHandler {
            viewingMemberHomepage = false
        }
        HomepageScreen(
            state = state,
            onToggleTheme = viewModel::cycleThemeQuick,
            onOpenSignIn = {},
            onOpenRegister = {},
            onEnterWorkspace = {
                pendingMemberDestination = "home"
                viewingMemberHomepage = false
            },
            onOpenBrowser = {
                pendingMemberDestination = "browser"
                viewingMemberHomepage = false
            },
            onOpenStrategies = {
                pendingMemberDestination = "strategies"
                viewingMemberHomepage = false
            },
            onOpenTargets = {
                pendingMemberDestination = "targets"
                viewingMemberHomepage = false
            },
            onOpenAgentConsole = {
                pendingMemberDestination = "agent_chat"
                viewingMemberHomepage = false
            },
            onSignOut = {
                showGuestAuthForm = false
                pendingMemberDestination = null
                viewModel.signOut()
            }
        )
        return
    }

    LaunchedEffect(pendingMemberDestination) {
        val target = pendingMemberDestination ?: return@LaunchedEffect
        if (target == "agent_chat") {
            navController.navigate(RouteAgentChat)
        } else {
            navigateToTab(target)
        }
        pendingMemberDestination = null
    }

    LaunchedEffect(viewModel) {
        viewModel.navigationRequests.collect { dest ->
            if (dest == "agent_chat") {
                navController.navigate(RouteAgentChat)
            } else {
                navigateToTab(dest)
            }
        }
    }

    val isAgentChatRoute = currentRouteName.contains("RouteAgentChat")
    val isBrowserSelected = selectedTabId == "browser" && !isAgentChatRoute
    val isBrowserVisible = isBrowserSelected &&
        !showMemberHomepage &&
        state.lockState != LockState.LOCKED &&
        !state.oledDimActive
    val keepBrowserMounted = isBrowserSelected || (state.hasActivatedBrowserThisRun && state.tabs.isNotEmpty())
    var browserFocusMode by remember { mutableStateOf(false) }

    // Exit Focus Mode automatically if user navigates away or closes the last browser tab
    LaunchedEffect(isBrowserVisible, state.tabs.isEmpty()) {
        if (!isBrowserVisible || state.tabs.isEmpty()) {
            browserFocusMode = false
        }
    }

    // Optional Auto-Switch to Active Game tab with 10s floating countdown banner & Abort button
    val runningTabIds = remember(state.runtimeStates) {
        state.runtimeStates.filter { it.isRunning == 1 }.map { it.tabId }.toSet()
    }
    val activeBrowserTabId = state.tabs.firstOrNull { it.isActiveTab == 1 }?.tabId
    val autoSwitchTarget = remember(state.preferences, state.tabs, runningTabIds) {
        AutoSwitchPolicy.resolveTarget(state.preferences, state.tabs, runningTabIds)
    }
    val isAwayFromAutoSwitchTarget = autoSwitchTarget != null && AutoSwitchPolicy.isAwayFromTarget(
        isBrowserVisible = isBrowserVisible,
        activeTabId = activeBrowserTabId,
        targetTabId = autoSwitchTarget.tabId,
        isLocked = state.lockState == LockState.LOCKED,
        isOledDim = state.oledDimActive
    )
    var autoSwitchCountdownSec by remember { mutableStateOf<Int?>(null) }
    var autoSwitchAbortNonce by remember { mutableIntStateOf(0) }

    LaunchedEffect(
        isAwayFromAutoSwitchTarget,
        autoSwitchTarget?.tabId,
        state.preferences.autoSwitchIdleSeconds,
        autoSwitchAbortNonce
    ) {
        autoSwitchCountdownSec = null
        val target = autoSwitchTarget ?: return@LaunchedEffect
        if (!isAwayFromAutoSwitchTarget) return@LaunchedEffect

        kotlinx.coroutines.delay(state.preferences.autoSwitchIdleSeconds * 1000L)
        for (remaining in AutoSwitchPolicy.COUNTDOWN_SECONDS downTo 1) {
            autoSwitchCountdownSec = remaining
            kotlinx.coroutines.delay(1000L)
        }
        autoSwitchCountdownSec = null
        viewModel.selectTab(target.tabId)
        navigateToTab("browser")
    }

    val ext = TerBetThemeTokens.colors

    Box(modifier = Modifier.fillMaxSize()) {
        Scaffold(
            snackbarHost = { SnackbarHost(snackbarHostState) },
            bottomBar = {
                val hideNavForFocus = browserFocusMode && isBrowserVisible
                if (state.lockState != LockState.LOCKED && !state.oledDimActive && !isAgentChatRoute && !hideNavForFocus) {
                    TerBetBottomNavBar(
                        items = navItems,
                        selectedId = selectedTabId,
                        onSelect = ::navigateToTab
                    )
                }
            }
        ) { innerPadding ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .padding(bottom = innerPadding.calculateBottomPadding())
            ) {
                if (keepBrowserMounted) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .zIndex(if (isBrowserSelected) 2f else 0f)
                    ) {
                        BrowserScreen(
                            state = state,
                            tabManager = viewModel.container.tabManager,
                            frameCapturer = viewModel.container.geckoFrameCapturer,
                            onSelectTab = viewModel::selectTab,
                            onSelectActiveTabGame = viewModel::selectGameForActiveTab,
                            onCloseTab = viewModel::closeTab,
                            onAddGameTab = viewModel::addGameTabForActiveProvider,
                            onOpenSportsbook = viewModel::openSportsbookTab,
                            onLaunchTarget = { targetId ->
                                viewModel.launchTargetSession(targetId)
                            },
                            onOpenTargets = { navigateToTab("targets") },
                            onAssignTarget = viewModel::assignTargetToActiveTab,
                            onNavigateUrl = viewModel::navigateActiveTab,
                            onGoBack = viewModel::goBackActiveTab,
                            onGoForward = viewModel::goForwardActiveTab,
                            onReload = viewModel::reloadActiveTab,
                            onSetExecutionMode = viewModel::setTabExecutionMode,
                            onAssignStrategy = viewModel::assignStrategyToActiveTab,
                            onToggleBot = viewModel::toggleActiveTabBot,
                            onConfigureGameUi = viewModel::configureActiveTabGameUi,
                            onResumeDesync = viewModel::resumeInterruptedSession,
                            onResetPaperWallet = viewModel::resetActivePaperWallet,
                            onActivateOledDim = { viewModel.setOledDimOverlayActive(true) },
                            onEmergencyStop = viewModel::triggerEmergencyStop,
                            onLaunchVisionNavigator = { viewModel.launchHybridVisionForActiveTab() },
                            onDismissVisionBanner = viewModel::dismissVisionBanner,
                            onDeleteCalibration = viewModel::deleteCalibratedTarget,
                            onClearAllCalibrations = viewModel::clearAllCalibrationsForProvider,
                            onClearCalibrationFeedback = viewModel::clearCalibrationTestFeedback,
                            onInspectSpatialPoint = viewModel::inspectSpatialPoint,
                            onSaveSpatialCalibration = viewModel::saveSpatialCalibration,
                            onTestSpatialTap = viewModel::testSpatialTap,
                            onTestSearchFlow = viewModel::testCalibratedSearchFlow,
                            onLaunchCrashGame = { gameId -> viewModel.launchHybridVisionForActiveTab(gameId) },
                            onToggleCrashGame = viewModel::toggleCrashGameSelection,
                            onSetSelectedCrashGames = viewModel::setSelectedCrashGames,
                            onSaveProviderNavOrder = viewModel::setProviderNavOrder,
                            onResetProviderNavOrder = viewModel::resetProviderNavOrder,
                            onResumeMission = viewModel::resumeAutonomousMission,
                            onCancelMission = viewModel::cancelAutonomousMission,
                            onDismissMissionBanner = viewModel::dismissMissionBanner,
                            isBrowserVisible = isBrowserVisible,
                            focusMode = browserFocusMode,
                            onToggleFocusMode = { browserFocusMode = !browserFocusMode },
                            onRecoverLobby = viewModel::recoverActiveTabToLobby,
                            onOpenSavedLogins = viewModel::openSavedLoginsPicker,
                            onDismissSavedLogins = viewModel::dismissSavedLoginsPicker,
                            onAutofillSavedLogin = viewModel::autofillSavedLogin,
                            onSaveManualLogin = viewModel::saveManualLogin,
                            onDeleteSavedLogin = viewModel::deleteSavedLogin,
                            onConfirmSavePendingLogin = viewModel::confirmSavePendingLogin,
                            onDismissSavePendingLogin = viewModel::dismissSavePendingLogin,
                            onSaveOrchestratorConfig = viewModel::updateOrchestratorConfig,
                            onControlTabLifecycle = viewModel::controlTabLifecycle,
                            onAssignTabStrategy = viewModel::assignStrategyToTab,
                            onApplyLiveTabStrategyEdit = viewModel::applyLiveTabStrategyEdit,
                            onApproveCeilingOverride = viewModel::approveCeilingOverride,
                            onDismissCeilingOverride = viewModel::dismissCeilingOverride,
                            onRetryBrowserEngine = viewModel::retryBrowserEngine,
                            onOpenDiagnostics = viewModel::openDiagnosticsScreen
                        )
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = RouteDashboard,
                    modifier = Modifier
                        .fillMaxSize()
                        .zIndex(if (isBrowserSelected) 0f else 1f)
                        .then(
                            if (!isBrowserSelected) {
                                Modifier
                                    .background(MaterialTheme.colorScheme.background)
                                    .clickable(
                                        interactionSource = remember { MutableInteractionSource() },
                                        indication = null,
                                        onClick = {}
                                    )
                            } else {
                                Modifier
                            }
                        )
                ) {
                    composable<RouteDashboard> {
                        DashboardScreen(
                            state = state,
                            onToggleTheme = viewModel::cycleThemeQuick,
                            onOpenSettings = { navigateToTab("autopilot") },
                            onOpenAgentConsole = { navController.navigate(RouteAgentChat) },
                            onOpenAntiKillWizard = {
                                openAntiKillWizardOnSettings = true
                                navigateToTab("autopilot")
                            },
                            onOpenTargets = { navigateToTab("targets") },
                            onResumeSession = { tabId ->
                                viewModel.resumeInterruptedSession(tabId)
                                navigateToTab("browser")
                            },
                            onOpenSportsbook = { site ->
                                viewModel.openSportsbookTab(site)
                                navigateToTab("browser")
                            },
                            onAddCustomSite = viewModel::addCustomSportsbook,
                            onOpenBrowserTab = { tabId ->
                                viewModel.selectTab(tabId)
                                navigateToTab("browser")
                            },
                            onDownloadAndInstallUpdate = {
                                viewModel.downloadAndInstallApkUpdate(onLaunchApkInstaller)
                            },
                            onOpenHomepage = if (homepageAllowed) {
                                { viewingMemberHomepage = true }
                            } else {
                                null
                            }
                        )
                    }

                    composable<RouteBrowser> {
                        // BrowserScreen is persistently mounted in the parent Box above so games keep running
                        Box(modifier = Modifier.fillMaxSize())
                    }

                composable<RouteStrategies> {
                    StrategyStudioScreen(
                        state = state,
                        progressionCalculator = viewModel.container.progressionCalculator,
                        initialStrategyId = focusedStrategyId,
                        onConsumeInitialStrategyId = { focusedStrategyId = null },
                        onSaveAndSync = viewModel::saveStrategyAndSync,
                        onCreateNewStrategy = viewModel::createNewStrategy,
                        onAssignToTarget = viewModel::assignStrategyToTarget,
                        onOpenTargets = { navigateToTab("targets") },
                        onLaunchPaperTest = { config ->
                            viewModel.launchPaperTestInBrowser(config)
                            navigateToTab("browser")
                        },
                        onRunBacktest = viewModel::runPaperTest,
                        onDismissSimulation = viewModel::dismissPaperSimulation
                    )
                }

                composable<RouteTargets> {
                    TargetsAnalyticsScreen(
                        state = state,
                        onExportCsv = onExportCsvSaf,
                        onBackupCsvToCloud = viewModel::backupCsvToCloud,
                        onUpdateTargetGoal = viewModel::updateTargetGoal,
                        onDeleteTarget = viewModel::deleteTarget,
                        onCreateTargetWithSplits = viewModel::createTargetWithSplits,
                        onUpdateSplit = viewModel::updateSplitAllocation,
                        onDeleteSplit = viewModel::deleteTargetSplit,
                        onAddSplit = viewModel::addTargetSplit,
                        onLaunchTarget = { targetId, gameId ->
                            viewModel.launchTargetSession(targetId = targetId, preferredGameId = gameId) {
                                navigateToTab("browser")
                            }
                        },
                        onLaunchSplit = { splitId ->
                            viewModel.launchTargetSplitSession(splitId) {
                                navigateToTab("browser")
                            }
                        },
                        onOpenStrategy = { stratId ->
                            focusedStrategyId = stratId
                            navigateToTab("strategies")
                        }
                    )
                }

                composable<RouteAutopilot> {
                    AutopilotSettingsScreen(
                        state = state,
                        openAntiKillDialogInitially = openAntiKillWizardOnSettings,
                        onConsumeInitialAntiKillDialog = { openAntiKillWizardOnSettings = false },
                        onOpenAgentConsole = { navController.navigate(RouteAgentChat) },
                        onSignOut = viewModel::signOut,
                        onSetOrchestratorMode = viewModel::setOrchestratorMode,
                        onSetAutoRotate = viewModel::setAutoRotateOnTargetHit,
                        onSetVolatilityPause = viewModel::setColdStreakVolatilityPause,
                        onSetKeepScreenAwake = viewModel::setKeepScreenAwake,
                        onSetOledDimEnabled = viewModel::setOledDimEnabled,
                        onLaunchOledDimNow = { viewModel.setOledDimOverlayActive(true) },
                        onStartForegroundService = viewModel::startEngineService,
                        onRequestBatteryWhitelist = onRequestBatteryWhitelist,
                        onOpenOemAutoStart = onOpenOemAutoStart,
                        onSetThemeMode = viewModel::setThemeMode,
                        onSetPin = viewModel::configurePin,
                        onDisablePin = viewModel::disablePinSecurity,
                        onSetBiometricEnabled = viewModel::setBiometricEnabled,
                        onSetAutoLockTimeoutMs = viewModel::setAutoLockTimeoutMs,
                        onSetHideInRecents = viewModel::setHideInRecents,
                        onSetShowLiveProfitOnLockScreen = viewModel::setShowLiveProfitOnLockScreen,
                        onLockNow = viewModel::lockNow,
                        onSetGlobalStopLoss = viewModel::setGlobalDailyStopLoss,
                        onSetBalanceDesyncGuard = viewModel::setBalanceDesyncGuard,
                        onSetAutoResumeOnCleanRecovery = viewModel::setAutoResumeOnCleanRecovery,
                        onSetNaturalBreakEnabled = viewModel::setNaturalBreakEnabled,
                        onRunAutopilotCheck = viewModel::runAutopilotEvaluationNow,
                        onCheckAppUpdate = viewModel::checkAppUpdateNow,
                        onToggleCrashGame = viewModel::toggleCrashGameSelection,
                        onSetSelectedCrashGames = viewModel::setSelectedCrashGames,
                        onToggleAutoUiPanel = viewModel::toggleAutoUiTargetPanel,
                        onClearBrowserCache = viewModel::clearBrowserCache,
                        onSetAutoSwitchEnabled = viewModel::setAutoSwitchToActiveGameEnabled,
                        onSetAutoSwitchIdleSeconds = viewModel::setAutoSwitchIdleSeconds,
                        onSetAutoSwitchTargetTabId = viewModel::setAutoSwitchTargetTabId,
                        onSaveProviderNavOrder = viewModel::setProviderNavOrder,
                        onResetProviderNavOrder = viewModel::resetProviderNavOrder,
                        onSaveCloudConfig = viewModel::saveCloudSettings,
                        onSyncNow = viewModel::triggerManualCloudSync,
                        onRestoreFromCloud = viewModel::triggerCloudRestore
                    )
                }

                    composable<RouteAgentChat> {
                        AgentChatScreen(
                            state = state,
                            onBack = { navController.popBackStack() },
                            onSetAutonomyMode = viewModel::setAutonomyMode,
                            onSendPrompt = viewModel::sendAgentMessage,
                            onApproveTargetPlan = viewModel::approveTargetPlanProposal,
                            onRejectTargetPlan = viewModel::rejectTargetPlanProposal,
                            onApproveCoPilotAction = viewModel::approveCoPilotAction,
                            onDismissCoPilotAction = viewModel::dismissCoPilotAction,
                            onApproveMission = viewModel::approveAutonomousMission,
                            onRejectMission = viewModel::rejectAutonomousMission,
                            onResumeMission = viewModel::resumeAutonomousMission,
                            onCancelMission = viewModel::cancelAutonomousMission,
                            onWatchInBrowser = { navigateToTab("browser") }
                        )
                    }
                }
            }
        }

        // Overlay Member Homepage cleanly without unmounting live GeckoView tabs
        if (showMemberHomepage) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(3f)
                    .background(MaterialTheme.colorScheme.background)
            ) {
                BackHandler {
                    viewingMemberHomepage = false
                }
                HomepageScreen(
                    state = state,
                    onToggleTheme = viewModel::cycleThemeQuick,
                    onOpenSignIn = {},
                    onOpenRegister = {},
                    onEnterWorkspace = {
                        pendingMemberDestination = "home"
                        viewingMemberHomepage = false
                    },
                    onOpenBrowser = {
                        pendingMemberDestination = "browser"
                        viewingMemberHomepage = false
                    },
                    onOpenStrategies = {
                        pendingMemberDestination = "strategies"
                        viewingMemberHomepage = false
                    },
                    onOpenTargets = {
                        pendingMemberDestination = "targets"
                        viewingMemberHomepage = false
                    },
                    onOpenAgentConsole = {
                        pendingMemberDestination = "agent_chat"
                        viewingMemberHomepage = false
                    },
                    onSignOut = {
                        showGuestAuthForm = false
                        pendingMemberDestination = null
                        viewModel.signOut()
                    }
                )
            }
        }

        // Pure #000000 OLED Blackout Dim Shield overlay (sits over tabs, below Lock Screen)
        if (state.oledDimActive && state.lockState != LockState.LOCKED) {
            val daily = state.targets.firstOrNull { it.timeframe == TargetTimeframe.DAILY }
            Box(modifier = Modifier.fillMaxSize().zIndex(4f)) {
                OledShieldOverlay(
                    activeBotCount = state.runtimeStates.count { it.isRunning == 1 },
                    todayProfit = daily?.currentAmount ?: MoneyMath.ZERO,
                    todayTarget = daily?.targetAmount ?: MoneyMath.ngn(10000),
                    onExitDimMode = { viewModel.setOledDimOverlayActive(false) },
                    onEmergencyStop = viewModel::triggerEmergencyStop
                )
            }
        }

        // Non-blocking floating countdown banner before optional Auto-Switch back to active game tab
        val countdownSec = autoSwitchCountdownSec
        val targetForBanner = autoSwitchTarget
        if (countdownSec != null && targetForBanner != null && state.lockState != LockState.LOCKED && !state.oledDimActive) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(3.5f)
                    .padding(horizontal = 14.dp, vertical = 18.dp)
                    .statusBarsPadding(),
                contentAlignment = Alignment.TopCenter
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, ext.profitEmerald.copy(alpha = 0.75f)),
                    shadowElevation = 6.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("auto_switch_countdown_banner")
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.SwapHoriz,
                            contentDescription = null,
                            tint = ext.profitEmerald,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "Switching to ${targetForBanner.tabTitle} in ${countdownSec}s…",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = ext.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = {
                                autoSwitchCountdownSec = null
                                autoSwitchAbortNonce++
                            },
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("auto_switch_abort_button")
                        ) {
                            Text("Abort", color = ext.dangerCrimson, fontWeight = FontWeight.Bold)
                        }
                        Button(
                            onClick = {
                                autoSwitchCountdownSec = null
                                viewModel.selectTab(targetForBanner.tabId)
                                navigateToTab("browser")
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = ext.profitEmerald,
                                contentColor = Color.White
                            ),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("auto_switch_now_button")
                        ) {
                            Text("Switch", maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }

        // Non-blocking App Locked security overlay (BotEngineService stays active!)
        if (state.lockState == LockState.LOCKED) {
            Box(modifier = Modifier.fillMaxSize().zIndex(5f)) {
                AppLockScreen(
                    activeBotCount = state.runtimeStates.count { it.isRunning == 1 },
                    pinLength = state.preferences.pinLength,
                    biometricEnabled = state.preferences.biometricEnabled,
                    onVerifyPin = viewModel::verifyPin,
                    onGetRemainingLockoutMs = viewModel::getRemainingLockoutMs,
                    onTriggerBiometric = onTriggerBiometric
                )
            }
        }
    }
}
