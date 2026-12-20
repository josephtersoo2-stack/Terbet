package com.terbet.app

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.terbet.core.background.BotEngineService
import com.terbet.core.background.BotServiceStateHolder
import com.terbet.core.background.CloudSyncWorker
import com.terbet.core.database.BetLedgerEntity
import com.terbet.core.database.BotRuntimeStateEntity
import com.terbet.core.database.BrowserTabEntity
import com.terbet.core.database.DomLobbyFingerprintEntity
import com.terbet.core.database.InFlightBetJournalEntity
import com.terbet.core.database.OrchestratorConfigEntity
import com.terbet.core.database.SportsbookSiteEntity
import com.terbet.core.database.StrategyEntity
import com.terbet.core.database.TargetSplitEntity
import com.terbet.core.database.TargetWithSplitsRelation
import com.terbet.core.datastore.AppPreferences
import com.terbet.core.diagnostics.AppCrashReporter
import com.terbet.core.diagnostics.CrashReport
import com.terbet.core.model.ArbitrationMode
import com.terbet.core.model.CeilingOverrideProposal
import com.terbet.core.model.CeilingViolationItem
import com.terbet.core.model.ExecutionMode
import com.terbet.core.model.HeatmapDay
import com.terbet.core.model.HeatmapOutcome
import com.terbet.core.model.MaxStepLossAction
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.OrchestratorConfig
import com.terbet.core.model.OrchestratorMode
import com.terbet.core.model.PanelAssignment
import com.terbet.core.model.PortfolioMetrics
import com.terbet.core.model.ProgressionMode
import com.terbet.core.model.ServiceRuntimeSnapshot
import com.terbet.core.model.SplitStatus
import com.terbet.core.model.StrategyConfig
import com.terbet.core.model.StrategyType
import com.terbet.core.model.SystemHealthSnapshot
import com.terbet.core.model.TabExecutionState
import com.terbet.core.model.TabFleetSummary
import com.terbet.core.model.TargetGoal
import com.terbet.core.model.TargetSplit
import com.terbet.core.model.TargetStatus
import com.terbet.core.model.TargetTimeframe
import com.terbet.core.model.ThemeMode
import com.terbet.core.model.browser.LiveTabTelemetry
import com.terbet.core.model.browser.TabNavigationSnapshot
import android.content.Intent
import android.net.Uri
import com.terbet.core.browser.gameui.GameUiControlRegistry
import com.terbet.core.browser.vision.HybridLobbyNavigator
import com.terbet.core.browser.vision.LobbyNavStrategy
import com.terbet.core.browser.vision.ProviderPlaybookRegistry
import com.terbet.core.browser.vision.VisionNavBannerState
import com.terbet.core.browser.vision.VisionNavResult
import com.terbet.core.model.browser.GameCommand
import com.terbet.core.model.browser.GameEvent
import com.terbet.core.network.AgentChatRequestDto
import com.terbet.core.network.AgentQuotaDto
import com.terbet.core.network.ApkDownloadOutcome
import com.terbet.core.network.AutonomousStepDto
import com.terbet.core.network.ClientProviderContextDto
import com.terbet.core.network.ClientStrategyContextDto
import com.terbet.core.network.ClientTabContextDto
import com.terbet.core.network.ClientTargetContextDto
import com.terbet.core.network.CloudRestoreOutcome
import com.terbet.core.network.CloudSyncOutcome
import com.terbet.core.network.GoalPlanRequestDto
import com.terbet.core.network.LoginOutcome
import com.terbet.core.realtime.RealtimeConnectionState
import com.terbet.core.security.AuthState
import com.terbet.core.security.BiometricAvailability
import com.terbet.core.security.EntitlementCheckResult
import com.terbet.core.security.LockState
import com.terbet.core.security.PinVerifyResult
import com.terbet.core.security.SavedLoginVault
import com.terbet.feature.agent.AgentFeedItem
import com.terbet.feature.agent.ProposalDecisionStatus
import com.terbet.feature.targets.export.LedgerExporter
import com.terbet.strategy.PaperModeSimulator
import com.terbet.strategy.PaperSimulationSummary
import com.terbet.strategy.autopilot.AutonomousMissionExecutor
import com.terbet.strategy.autopilot.AutonomousMissionState
import com.terbet.strategy.autopilot.AutonomyMode
import com.terbet.strategy.autopilot.AutopilotSnapshot
import com.terbet.strategy.autopilot.GameMarketSummary
import com.terbet.strategy.autopilot.HardRiskValidator
import com.terbet.strategy.autopilot.LocalRiskValidationContext
import com.terbet.strategy.autopilot.LocalRiskVerdict
import com.terbet.strategy.engine.DomSelfTestGateResult
import com.terbet.strategy.model.ExtraStrategyConfig
import com.terbet.strategy.model.TabRuntimeSnapshot
import com.terbet.strategy.scout.TabTemperatureMetrics
import com.terbet.strategy.target.SplitAllocationInput
import com.terbet.strategy.target.TargetTimeframeHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.UUID

data class CalibrationTestFeedback(
    val targetKey: String,
    val passed: Boolean,
    val detail: String,
    val timestampMs: Long = System.currentTimeMillis()
)

data class SpatialInspectionHint(
    val targetKey: String,
    val cssSelector: String,
    val textMatch: String,
    val xNorm: Int,
    val yNorm: Int
)

data class SavedLoginUiModel(
    val id: String,
    val providerId: String,
    val domain: String,
    val label: String,
    val username: String,
    val updatedAt: Long
)

data class PendingSaveLoginPrompt(
    val tabId: String,
    val providerId: String,
    val domain: String,
    val label: String,
    val username: String,
    val password: String
)

data class TerBetUiState(
    val preferences: AppPreferences = AppPreferences(),
    val lockState: LockState = LockState.UNLOCKED,
    val authState: AuthState = AuthState.Unauthenticated,
    val loginLoading: Boolean = false,
    val loginError: String? = null,
    val realtimeState: RealtimeConnectionState = RealtimeConnectionState.Disconnected,
    val agentQuota: AgentQuotaDto? = null,
    val agentFeed: List<AgentFeedItem> = emptyList(),
    val agentSending: Boolean = false,
    val activeMission: AutonomousMissionState? = null,
    val visionBanner: VisionNavBannerState? = null,
    val tabTemperatures: Map<String, TabTemperatureMetrics> = emptyMap(),
    val uploadingCloudCsv: Boolean = false,
    val serviceSnapshot: ServiceRuntimeSnapshot = ServiceRuntimeSnapshot(),
    val health: SystemHealthSnapshot = SystemHealthSnapshot(),
    val strategies: List<StrategyConfig> = emptyList(),
    val targets: List<TargetGoal> = emptyList(),
    val tabs: List<BrowserTabEntity> = emptyList(),
    val runtimeStates: List<BotRuntimeStateEntity> = emptyList(),
    val sportsbooks: List<SportsbookSiteEntity> = emptyList(),
    val ledger: List<BetLedgerEntity> = emptyList(),
    val unsyncedCount: Int = 0,
    val otaSelectorVersion: String = "v2.4",
    val metrics: PortfolioMetrics = PortfolioMetrics(
        totalBets = 0,
        wins = 0,
        winRatePercent = 0,
        maxDrawdown = MoneyMath.ZERO,
        avgCashout = MoneyMath.ZERO,
        turnover = MoneyMath.ZERO,
        netPnl = MoneyMath.ZERO,
        netRoiPercent = MoneyMath.ZERO,
        deepestStep = 0
    ),
    val currentMonthLabel: String = "",
    val monthlyHeatmap: List<HeatmapDay> = emptyList(),
    val oledDimActive: Boolean = false,
    val syncFeedbackMessage: String? = null,
    val paperSimulation: PaperSimulationSummary? = null,
    val extensionConnected: Boolean = false,
    val tabTelemetry: Map<String, LiveTabTelemetry> = emptyMap(),
    val engineSnapshots: Map<String, TabRuntimeSnapshot> = emptyMap(),
    val tabNavigation: Map<String, TabNavigationSnapshot> = emptyMap(),
    val biometricAvailability: BiometricAvailability = BiometricAvailability.Unavailable,
    val updateDownloadProgress: Int? = null,
    val selectedTargetByTab: Map<String, String> = emptyMap(),
    val calibratedFingerprints: List<DomLobbyFingerprintEntity> = emptyList(),
    val calibrationTestFeedback: CalibrationTestFeedback? = null,
    val lastInspectedSpatialHint: SpatialInspectionHint? = null,
    val isConfiguringGameUi: Boolean = false,
    val savedLogins: List<SavedLoginUiModel> = emptyList(),
    val pendingSaveLogin: PendingSaveLoginPrompt? = null,
    val showSavedLoginsPicker: Boolean = false,
    val orchestratorConfig: OrchestratorConfig = OrchestratorConfig(),
    val fleetTabSummaries: List<TabFleetSummary> = emptyList(),
    val pendingCeilingProposal: CeilingOverrideProposal? = null,
    val browserRuntimeError: String? = null,
    val hasActivatedBrowserThisRun: Boolean = false,
    val browserRetryNonce: Int = 0,
    val latestCrashReport: CrashReport? = null,
    val showDiagnosticsScreen: Boolean = false,
    val cloudSyncNeedsReauth: Boolean = false
)

class TerBetViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as TerBetApplication
    val container: TerBetAppContainer = app.container

    private val _oledDimActive = MutableStateFlow(false)
    private val _syncFeedback = MutableStateFlow<String?>(null)
    private val _paperSimulation = MutableStateFlow<PaperSimulationSummary?>(null)
    private val _health = MutableStateFlow(container.systemHealthManager.checkHealth())
    private val _updateDownloadProgress = MutableStateFlow<Int?>(null)
    private val _selectedTargetByTab = MutableStateFlow<Map<String, String>>(emptyMap())
    private val _loginLoading = MutableStateFlow(false)
    private val _loginError = MutableStateFlow<String?>(null)
    private val _agentQuota = MutableStateFlow<AgentQuotaDto?>(null)
    private val _agentFeed = MutableStateFlow<List<AgentFeedItem>>(emptyList())
    private val _agentSending = MutableStateFlow(false)
    private val _uploadingCloudCsv = MutableStateFlow(false)
    private val _calibrationTestFeedback = MutableStateFlow<CalibrationTestFeedback?>(null)
    private val _lastInspectedSpatialHint = MutableStateFlow<SpatialInspectionHint?>(null)
    private val _isConfiguringGameUi = MutableStateFlow(false)
    private val _pendingSaveLogin = MutableStateFlow<PendingSaveLoginPrompt?>(null)
    private val _showSavedLoginsPicker = MutableStateFlow(false)
    private val _pendingCeilingProposal = MutableStateFlow<CeilingOverrideProposal?>(null)
    private val _hasActivatedBrowserThisRun = MutableStateFlow(false)
    private val _browserRetryNonce = MutableStateFlow(0)
    private val _showDiagnosticsScreen = MutableStateFlow(
        AppCrashReporter.latestReport.value?.let { !it.acknowledged } == true
    )
    private var lastLoginPickerDismissKey: String = ""
    private var lastLoginPickerDismissAtMs: Long = 0L
    private val _navigationRequests = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val navigationRequests: SharedFlow<String> = _navigationRequests.asSharedFlow()

    private val db = container.database
    private val engine = container.strategyEngineManager

    private val autonomousMissionExecutor = AutonomousMissionExecutor(
        database = db,
        targetPortfolioManager = container.targetPortfolioManager,
        tabManager = container.tabManager,
        frameCapturer = container.geckoFrameCapturer,
        hybridLobbyNavigator = container.hybridLobbyNavigator,
        engine = engine,
        localHardRiskValidator = container.localHardRiskValidator,
        onOpenBrowser = { _navigationRequests.tryEmit("browser") },
        onStartEngineService = { startEngineService() },
        onEnqueueCloudSync = { CloudSyncWorker.enqueueImmediate(app) },
        onFeedback = { msg -> _syncFeedback.value = msg },
        preferredCrashGamesProvider = { container.preferencesRepository.getSnapshot().selectedCrashGames },
        navOrderOverridesProvider = { container.preferencesRepository.getSnapshot().providerNavOrderOverrides },
        onCeilingProposal = { proposal -> _pendingCeilingProposal.value = proposal }
    )

    private val coreDataFlow = combine(
        db.strategyDao().observeAllStrategies(),
        db.targetDao().observeCurrentTargetsWithSplits(),
        db.workspaceDao().observeTabs(),
        db.workspaceDao().observeRuntimeStates(),
        db.sportsbookDao().observeEnabledSites()
    ) { strategies, targets, tabs, runtime, sites ->
        CoreDbBundle(strategies, targets, tabs, runtime, sites)
    }.catch {
        emit(CoreDbBundle(emptyList(), emptyList(), emptyList(), emptyList(), emptyList()))
    }

    private val secondaryDataFlow = combine(
        db.ledgerDao().observeAllLedger(),
        db.ledgerDao().observeUnsyncedCount(),
        db.otaSelectorDao().observeActiveSelectors(),
        container.preferencesRepository.preferencesFlow,
        container.appLockCoordinator.lockState
    ) { ledger, unsynced, ota, prefs, lock ->
        SecondaryBundle(ledger, unsynced, ota?.configVersion ?: "v2.4", prefs, lock)
    }.catch {
        emit(SecondaryBundle(emptyList(), 0, "v2.4", AppPreferences(), LockState.UNLOCKED))
    }

    private val overlayFlow = combine(
        BotServiceStateHolder.snapshot,
        _health,
        _oledDimActive,
        _syncFeedback,
        _paperSimulation
    ) { service, health, oled, feedback, sim ->
        OverlayBundle(service, health, oled, feedback, sim)
    }

    private val diagnosticsFlow = combine(
        container.tabManager.browserError,
        _hasActivatedBrowserThisRun,
        _browserRetryNonce,
        AppCrashReporter.latestReport,
        _showDiagnosticsScreen
    ) { runtimeError, activated, retryNonce, crashReport, showDiag ->
        DiagnosticsBundle(runtimeError, activated, retryNonce, crashReport, showDiag)
    }

    private val browserBridgeFlow = combine(
        container.geckoBridgeManager.extensionConnected,
        engine.liveTelemetry,
        engine.snapshots,
        container.tabManager.navigationStates,
        combine(_updateDownloadProgress, diagnosticsFlow) { pct, diag -> pct to diag }
    ) { extConnected, telemetry, snapshots, nav, pctAndDiag ->
        BrowserBridgeBundle(extConnected, telemetry, snapshots, nav, pctAndDiag.first, pctAndDiag.second)
    }

    private val authRealtimeFlow = combine(
        container.tokenVault.authState,
        _loginLoading,
        _loginError,
        container.realtimeManager.connectionState,
        _agentQuota
    ) { authState, loginLoading, loginError, realtimeState, quota ->
        AuthRealtimeBundle(authState, loginLoading, loginError, realtimeState, quota)
    }

    private val agentVisionFlow = combine(
        _agentFeed,
        _agentSending,
        container.hybridLobbyNavigator.bannerState,
        engine.tabTemperatures,
        _uploadingCloudCsv
    ) { feed, sending, banner, temps, uploadingCsv ->
        AgentVisionBundle(feed, sending, banner, temps, uploadingCsv)
    }

    private val savedLoginFlow = combine(
        container.savedLoginVault.observeAll(),
        _pendingSaveLogin,
        _showSavedLoginsPicker,
        engine.observeOrchestratorConfig(),
        _pendingCeilingProposal
    ) { entities, pendingSave, showPicker, orchEntity, ceilingProposal ->
        SavedLoginBundle(
            savedLogins = entities.map {
                SavedLoginUiModel(
                    id = it.id,
                    providerId = it.providerId,
                    domain = it.domain,
                    label = it.label,
                    username = it.username,
                    updatedAt = it.updatedAt
                )
            },
            pendingSave = pendingSave,
            showPicker = showPicker,
            orchestratorConfig = orchEntity?.toDomain() ?: OrchestratorConfig(),
            pendingCeilingProposal = ceilingProposal
        )
    }.catch {
        emit(SavedLoginBundle(emptyList(), null, false, OrchestratorConfig(), null))
    }

    private val calibrationFlow = combine(
        db.domFingerprintDao().observeAllFingerprints(),
        _calibrationTestFeedback,
        _lastInspectedSpatialHint,
        _isConfiguringGameUi,
        savedLoginFlow
    ) { fingerprints, testFeedback, inspectedHint, configuringGameUi, savedLoginBundle ->
        CalibrationBundle(
            fingerprints = fingerprints,
            testFeedback = testFeedback,
            inspectedHint = inspectedHint,
            isConfiguringGameUi = configuringGameUi,
            savedLogins = savedLoginBundle.savedLogins,
            pendingSaveLogin = savedLoginBundle.pendingSave,
            showSavedLoginsPicker = savedLoginBundle.showPicker,
            orchestratorConfig = savedLoginBundle.orchestratorConfig,
            pendingCeilingProposal = savedLoginBundle.pendingCeilingProposal
        )
    }.catch {
        emit(
            CalibrationBundle(
                fingerprints = emptyList(),
                testFeedback = null,
                inspectedHint = null,
                isConfiguringGameUi = false,
                savedLogins = emptyList(),
                pendingSaveLogin = null,
                showSavedLoginsPicker = false,
                orchestratorConfig = OrchestratorConfig(),
                pendingCeilingProposal = null
            )
        )
    }

    private val phase6dCombinedFlow = combine(
        authRealtimeFlow,
        agentVisionFlow,
        _selectedTargetByTab,
        autonomousMissionExecutor.missionState,
        calibrationFlow
    ) { authRt, agentVis, selectedTargets, activeMission, calibration ->
        Phase6dBundle(authRt, agentVis, selectedTargets, activeMission, calibration)
    }

    val uiState: StateFlow<TerBetUiState> = combine(
        coreDataFlow,
        secondaryDataFlow,
        overlayFlow,
        browserBridgeFlow,
        phase6dCombinedFlow
    ) { core, sec, overlay, bridge, phase6d ->
        val authRt = phase6d.authRt
        val agentVis = phase6d.agentVis
        val selectedTargets = phase6d.selectedTargets
        val domainStrategies = core.strategies.map { it.toDomain() }
        val domainTargets = core.targets.map { it.toDomain() }
        val metrics = computeMetrics(sec.ledger, core.runtime)
        val dailyTargetGoal = domainTargets.firstOrNull { it.timeframe == TargetTimeframe.DAILY }?.targetAmount
            ?: MoneyMath.ngn(10000)
        val (monthLabel, heatmap) = buildMonthlyHeatmap(sec.ledger, dailyTargetGoal)
        val splitsById = domainTargets.flatMap { it.splits }.associateBy { it.id }
        val stratsById = domainStrategies.associateBy { it.id }
        val runtimeByTab = core.runtime.associateBy { it.tabId }
        val fleetSummaries = core.tabs.map { tab ->
            val rt = runtimeByTab[tab.tabId]
            val snap = bridge.engineSnapshots[tab.tabId]
            val strat = rt?.strategyId?.let { stratsById[it] }
            val split = rt?.targetSplitId?.let { splitsById[it] }
            val rawState = snap?.tabState ?: rt?.tabState ?: if (rt?.isRunning == 1) "ACTIVE_CYCLE" else "IDLE"
            val tabState = runCatching { TabExecutionState.valueOf(rawState) }.getOrDefault(TabExecutionState.IDLE)
            val cooloffText = when (tabState) {
                TabExecutionState.PARKED_COOLOFF -> {
                    val roundsLeft = snap?.cooloffRoundsRemaining ?: rt?.cooloffRoundsRemaining ?: 0
                    val clears = snap?.consecutiveClears ?: rt?.consecutiveClears ?: 0
                    val req = snap?.coldClearsRequired ?: 2
                    if (roundsLeft > 0) "${roundsLeft}r" else "$clears/$req"
                }
                TabExecutionState.READY_TO_RESUME -> "RDY"
                else -> ""
            }
            TabFleetSummary(
                tabId = tab.tabId,
                providerId = tab.providerId,
                gameId = tab.gameId,
                tabState = tabState,
                martingaleStep = snap?.currentStep ?: rt?.currentStep ?: 1,
                maxSteps = strat?.maxSteps ?: snap?.maxSteps ?: 6,
                currentStake = snap?.nextStake ?: rt?.currentStake ?: MoneyMath.ngn(100),
                slicePnl = split?.currentAmount ?: snap?.sessionProfit ?: rt?.sessionProfit ?: MoneyMath.ZERO,
                sliceTarget = split?.allocatedAmount ?: snap?.sliceTarget ?: MoneyMath.ngn(1700),
                cooloffProgress = cooloffText,
                liveBalance = snap?.activeBalance ?: rt?.lastKnownBalance ?: MoneyMath.ZERO
            )
        }

        TerBetUiState(
            preferences = sec.prefs,
            lockState = sec.lockState,
            authState = authRt.authState,
            loginLoading = authRt.loginLoading,
            loginError = authRt.loginError,
            realtimeState = authRt.realtimeState,
            agentQuota = authRt.agentQuota,
            agentFeed = agentVis.agentFeed,
            agentSending = agentVis.agentSending,
            activeMission = phase6d.activeMission,
            visionBanner = agentVis.visionBanner,
            tabTemperatures = agentVis.tabTemperatures,
            uploadingCloudCsv = agentVis.uploadingCloudCsv,
            serviceSnapshot = overlay.service,
            health = overlay.health,
            strategies = domainStrategies,
            targets = domainTargets,
            tabs = core.tabs,
            runtimeStates = core.runtime,
            sportsbooks = core.sites,
            ledger = sec.ledger,
            unsyncedCount = sec.unsyncedCount,
            otaSelectorVersion = sec.otaVersion,
            metrics = metrics,
            currentMonthLabel = monthLabel,
            monthlyHeatmap = heatmap,
            oledDimActive = overlay.oledDimActive,
            syncFeedbackMessage = overlay.syncFeedback,
            paperSimulation = overlay.paperSimulation,
            extensionConnected = bridge.extensionConnected,
            tabTelemetry = bridge.tabTelemetry,
            engineSnapshots = bridge.engineSnapshots,
            tabNavigation = bridge.tabNavigation,
            biometricAvailability = container.biometricAuthManager.checkAvailability(),
            updateDownloadProgress = bridge.updateDownloadProgress,
            selectedTargetByTab = selectedTargets,
            calibratedFingerprints = phase6d.calibration.fingerprints,
            calibrationTestFeedback = phase6d.calibration.testFeedback,
            lastInspectedSpatialHint = phase6d.calibration.inspectedHint,
            isConfiguringGameUi = phase6d.calibration.isConfiguringGameUi,
            savedLogins = phase6d.calibration.savedLogins,
            pendingSaveLogin = phase6d.calibration.pendingSaveLogin,
            showSavedLoginsPicker = phase6d.calibration.showSavedLoginsPicker,
            orchestratorConfig = phase6d.calibration.orchestratorConfig,
            fleetTabSummaries = fleetSummaries,
            pendingCeilingProposal = phase6d.calibration.pendingCeilingProposal,
            browserRuntimeError = bridge.diagnostics.browserRuntimeError,
            hasActivatedBrowserThisRun = bridge.diagnostics.hasActivatedBrowserThisRun,
            browserRetryNonce = bridge.diagnostics.browserRetryNonce,
            latestCrashReport = bridge.diagnostics.latestCrashReport,
            showDiagnosticsScreen = bridge.diagnostics.showDiagnosticsScreen,
            cloudSyncNeedsReauth = container.tokenVault.cloudSyncNeedsReauth.value
        )
    }.catch {
        emit(
            TerBetUiState(
                preferences = AppPreferences(themeMode = container.initialThemeMode),
                authState = container.tokenVault.authState.value,
                health = container.systemHealthManager.checkHealth(),
                currentMonthLabel = SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(Calendar.getInstance().time),
                biometricAvailability = container.biometricAuthManager.checkAvailability()
            )
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = TerBetUiState(
            preferences = AppPreferences(themeMode = container.initialThemeMode),
            authState = container.tokenVault.authState.value,
            health = container.systemHealthManager.checkHealth(),
            currentMonthLabel = SimpleDateFormat("MMMM yyyy", Locale.getDefault()).format(Calendar.getInstance().time),
            biometricAvailability = container.biometricAuthManager.checkAvailability()
        )
    )

    init {
        // Persist real GeckoView URL changes into Room browser_tabs
        container.tabManager.setOnLocationChanged { tabId, newUrl ->
            viewModelScope.launch(Dispatchers.IO) {
                runCatching {
                    db.workspaceDao().updateTabUrl(tabId, newUrl, System.currentTimeMillis())
                }
            }
        }

        // Sync live Daily profit progress to Foreground Service notification holder cleanly
        viewModelScope.launch(Dispatchers.IO) {
            db.targetDao().observeActiveTargetForTimeframe(TargetTimeframe.DAILY.name)
                .catch { /* keep service alive if DB resets */ }
                .collect { rel ->
                    val target = rel?.target ?: return@collect
                    BotServiceStateHolder.updateTodayProgress(target.currentAmount, target.targetAmount)
                }
        }

        // Sync active & up to 3 passive scout tabs in TabManager strictly on the Main thread
        viewModelScope.launch(Dispatchers.Main.immediate) {
            db.workspaceDao().observeTabs()
                .flowOn(Dispatchers.IO)
                .catch { /* ignore transient DB errors */ }
                .collect { tabs ->
                    val activeId = tabs.firstOrNull { it.isActiveTab == 1 }?.tabId ?: tabs.firstOrNull()?.tabId
                    container.tabManager.updateActiveAndScoutTabs(activeId, tabs.map { it.tabId })
                }
        }

        // Surface autonomous mid-game agent decisions & Co-Pilot approval cards into the Mission Feed
        viewModelScope.launch {
            engine.agentDecisionEvents.collect { notif ->
                val entry: AgentFeedItem = if (notif.requiresUserApproval) {
                    AgentFeedItem.CoPilotActionCard(
                        id = "act_${UUID.randomUUID().toString().take(8)}",
                        action = notif.action,
                        modelUsed = notif.modelUsed,
                        gateReason = notif.note
                    )
                } else {
                    AgentFeedItem.AgentMessage(
                        id = "auto_${UUID.randomUUID().toString().take(8)}",
                        text = notif.action.reason.ifBlank { notif.note.ifBlank { "Executed ${notif.action.command}" } },
                        modelUsed = notif.modelUsed,
                        actionBadge = notif.action.command
                    )
                }
                _agentFeed.update { it + entry }
            }
        }

        // Capture DOM inspection hints + sportsbook login focus/submission events
        viewModelScope.launch(Dispatchers.IO) {
            container.geckoBridgeManager.incomingEvents.collect { ev ->
                when (ev) {
                    is GameEvent.CalibrationCaptured -> {
                        val normalizedKey = HybridLobbyNavigator.normalizeGameId(ev.targetKey)
                        _lastInspectedSpatialHint.value = SpatialInspectionHint(
                            targetKey = normalizedKey,
                            cssSelector = ev.cssSelector,
                            textMatch = ev.textMatch,
                            xNorm = ev.xNorm,
                            yNorm = ev.yNorm
                        )
                    }
                    is GameEvent.LoginFormFocused -> {
                        val domain = SavedLoginVault.normalizeDomain(ev.domain.ifBlank { ev.pageUrl })
                        if (domain.isNotBlank()) {
                            val hasMatch = uiState.value.savedLogins.any {
                                SavedLoginVault.domainsMatch(it.domain, domain)
                            }
                            val dismissKey = "${ev.tabId}|$domain"
                            val recentlyDismissed = dismissKey == lastLoginPickerDismissKey &&
                                (System.currentTimeMillis() - lastLoginPickerDismissAtMs) < 2_500L
                            if (hasMatch && !recentlyDismissed) {
                                _showSavedLoginsPicker.value = true
                            }
                        }
                    }
                    is GameEvent.LoginFormSubmitted -> {
                        val domain = SavedLoginVault.normalizeDomain(ev.domain.ifBlank { ev.pageUrl })
                        val cleanUser = ev.username.trim()
                        if (domain.isNotBlank() && cleanUser.isNotBlank() && ev.password.isNotEmpty()) {
                            val alreadySaved = container.savedLoginVault.isExactCredentialAlreadySaved(
                                urlOrDomain = domain,
                                username = cleanUser,
                                rawPassword = ev.password
                            )
                            if (!alreadySaved) {
                                val tab = uiState.value.tabs.firstOrNull { it.tabId == ev.tabId }
                                val site = uiState.value.sportsbooks.firstOrNull { it.providerId == tab?.providerId }
                                _pendingSaveLogin.value = PendingSaveLoginPrompt(
                                    tabId = ev.tabId,
                                    providerId = tab?.providerId ?: "CUSTOM",
                                    domain = domain,
                                    label = site?.displayName ?: domain,
                                    username = cleanUser,
                                    password = ev.password
                                )
                            }
                        }
                    }
                    else -> Unit
                }
            }
        }

        // Refresh AI quota on startup when authenticated, and fetch remote homepage visibility config
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                container.cloudRepository.fetchAppClientConfig()
                if (container.tokenVault.authState.value is AuthState.Authenticated) {
                    container.cloudRepository.fetchAgentQuota().onSuccess { _agentQuota.value = it }
                }
            }
        }
    }

    fun refreshAppClientConfig() {
        viewModelScope.launch(Dispatchers.IO) {
            container.cloudRepository.fetchAppClientConfig()
        }
    }

    fun refreshSystemHealth() {
        _health.value = container.systemHealthManager.checkHealth()
    }

    fun clearFeedback() {
        _syncFeedback.value = null
    }

    // --- Theme & Preferences ---
    fun cycleThemeQuick() {
        val current = uiState.value.preferences.themeMode
        val next = if (current == ThemeMode.LIGHT) ThemeMode.DARK else ThemeMode.LIGHT
        setThemeMode(next)
    }

    fun setThemeMode(mode: ThemeMode) = viewModelScope.launch {
        container.preferencesRepository.setThemeMode(mode)
    }

    fun setKeepScreenAwake(enabled: Boolean) = viewModelScope.launch {
        container.preferencesRepository.setKeepScreenAwake(enabled)
    }

    fun setOledDimEnabled(enabled: Boolean) = viewModelScope.launch {
        container.preferencesRepository.setOledDimEnabled(enabled)
    }

    fun setAutoRotateOnTargetHit(enabled: Boolean) = viewModelScope.launch {
        container.preferencesRepository.setAutoRotateOnTargetHit(enabled)
    }

    fun setColdStreakVolatilityPause(enabled: Boolean) = viewModelScope.launch {
        container.preferencesRepository.setColdStreakVolatilityPause(enabled)
    }

    fun setBalanceDesyncGuard(enabled: Boolean) = viewModelScope.launch {
        container.preferencesRepository.setBalanceDesyncGuard(enabled)
    }

    fun setAutoResumeOnCleanRecovery(enabled: Boolean) = viewModelScope.launch {
        container.preferencesRepository.setAutoResumeOnCleanRecovery(enabled)
    }

    fun setNaturalBreakEnabled(enabled: Boolean) = viewModelScope.launch {
        container.preferencesRepository.setNaturalBreakEnabled(enabled)
    }

    fun setHideInRecents(enabled: Boolean) = viewModelScope.launch {
        container.preferencesRepository.setHideInRecents(enabled)
    }

    fun setShowLiveProfitOnLockScreen(enabled: Boolean) = viewModelScope.launch {
        container.preferencesRepository.setShowLiveProfitOnLockScreen(enabled)
    }

    fun setOrchestratorMode(mode: OrchestratorMode) = viewModelScope.launch {
        container.preferencesRepository.setOrchestratorMode(mode)
    }

    fun setGlobalDailyStopLoss(amount: BigDecimal) = viewModelScope.launch {
        val clamped = amount.max(MoneyMath.ngn(100))
        container.preferencesRepository.setGlobalDailyStopLoss(clamped)
        db.targetDao().updateActiveDailyGlobalStopLoss(clamped, System.currentTimeMillis())
    }

    fun setAutoLockTimeoutMs(timeoutMs: Long) = viewModelScope.launch {
        container.preferencesRepository.setAutoLockTimeoutMs(timeoutMs)
    }

    fun setOledDimOverlayActive(active: Boolean) {
        _oledDimActive.value = active
    }

    // --- Security (PIN & Biometrics) ---
    suspend fun configurePin(pin: String): Result<Unit> {
        return container.pinSecurityManager.setPin(pin)
    }

    fun disablePinSecurity() = viewModelScope.launch {
        container.pinSecurityManager.clearPin()
        container.appLockCoordinator.unlock()
        _syncFeedback.value = "PIN & Biometric lock disabled"
    }

    fun setBiometricEnabled(enabled: Boolean) = viewModelScope.launch {
        if (enabled && !uiState.value.preferences.pinEnabled) {
            _syncFeedback.value = "Set a 4 or 6-digit PIN first to enable Face ID & Fingerprint Unlock"
            return@launch
        }
        if (enabled) {
            runCatching { container.cryptoManager.regenerateBiometricKey() }
        }
        container.preferencesRepository.setBiometricEnabled(enabled)
    }

    suspend fun verifyPin(pin: String): PinVerifyResult {
        val res = container.pinSecurityManager.verifyPin(pin)
        if (res is PinVerifyResult.Success) {
            container.appLockCoordinator.unlock()
        }
        return res
    }

    suspend fun getRemainingLockoutMs(): Long =
        container.pinSecurityManager.getRemainingLockoutMs()

    fun unlockFromBiometric() = viewModelScope.launch {
        container.pinSecurityManager.resetBruteForceCounter()
        container.appLockCoordinator.unlock()
    }

    fun lockNow() {
        if (uiState.value.preferences.pinEnabled) {
            container.appLockCoordinator.lockNow()
        } else {
            _syncFeedback.value = "Configure a PIN in Security & Privacy before locking"
        }
    }

    // --- Foreground Service & Emergency Controls ---
    fun startEngineService() {
        BotEngineService.start(app)
        refreshSystemHealth()
        _syncFeedback.value = "TerBet Engine Foreground Service active"
    }

    fun pauseAllBots() {
        val now = System.currentTimeMillis()
        viewModelScope.launch(Dispatchers.IO) {
            db.workspaceDao().pauseAllBots(now)
        }
        BotEngineService.sendPauseAll(app)
        engine.onAllBotsPaused(uiState.value.tabs.map { it.tabId })
    }

    fun triggerEmergencyStop() {
        val now = System.currentTimeMillis()
        // 1. Dispatch immediate CASH_OUT across every connected GeckoView frame first
        val dispatched = container.tabManager.broadcastEmergencyCashout()

        // 2. Halt DB states & pending bets atomically
        viewModelScope.launch(Dispatchers.IO) {
            db.workspaceDao().pauseAllBots(now)
            db.workspaceDao().cancelAllPendingBets(now)
        }
        _oledDimActive.value = false
        BotEngineService.sendEmergencyStop(app)

        val msg = if (dispatched > 0) {
            "EMERGENCY STOP • Dispatched $dispatched cash-out signal(s) & halted engine"
        } else {
            "EMERGENCY STOP • All sessions halted & wake lock released"
        }
        engine.onEmergencyStop(uiState.value.tabs.map { it.tabId }, msg)
        _syncFeedback.value = msg
    }

    fun resumeInterruptedSession(tabId: String) = viewModelScope.launch {
        _hasActivatedBrowserThisRun.value = true
        val now = System.currentTimeMillis()
        db.workspaceDao().clearResumeConfirmation(tabId, now)
        db.workspaceDao().setActiveTab(tabId)
        val runtime = db.workspaceDao().getRuntimeState(tabId)
        if (runtime != null) {
            db.workspaceDao().checkpointRuntimeState(
                runtime.copy(isRunning = 1, needsResumeConfirmation = 0, updatedAt = now)
            )
        }
        BotEngineService.start(app)
        engine.onBotArmed(tabId, "Desync/checkpoint verified — Bot resumed")
        _syncFeedback.value = "Checkpoint verified and session resumed"
    }

    // --- Browser Lifecycle & Crash Diagnostics Recovery ---
    fun activateBrowserSession() {
        _hasActivatedBrowserThisRun.value = true
    }

    fun retryBrowserEngine() {
        container.tabManager.clearRuntimeError()
        _hasActivatedBrowserThisRun.value = true
        _browserRetryNonce.update { it + 1 }
    }

    fun openDiagnosticsScreen() {
        AppCrashReporter.reloadFromDisk(app)
        _showDiagnosticsScreen.value = true
    }

    fun dismissDiagnosticsScreen() {
        AppCrashReporter.acknowledgeCurrent(app)
        _showDiagnosticsScreen.value = false
    }

    fun clearCrashLog() {
        AppCrashReporter.clearAll(app)
        _showDiagnosticsScreen.value = false
        _syncFeedback.value = "Crash report cleared"
    }

    fun clearAllSavedTabsAndOpenDashboard() = viewModelScope.launch {
        runCatching { container.tabManager.closeAllTabs() }
        val openIds = uiState.value.tabs.map { it.tabId }
        openIds.forEach { id -> runCatching { engine.onTabClosed(id) } }
        _selectedTargetByTab.value = emptyMap()
        runCatching { db.workspaceDao().deleteAllTabs() }
        _hasActivatedBrowserThisRun.value = false
        container.tabManager.clearRuntimeError()
        AppCrashReporter.acknowledgeCurrent(app)
        _showDiagnosticsScreen.value = false
        _navigationRequests.tryEmit("home")
        _syncFeedback.value = "Saved browser tabs cleared safely"
    }

    // --- Sportsbooks & Multi-Tab GeckoView Browser ---
    fun addCustomSportsbook(displayName: String, url: String): String? {
        val cleanName = displayName.trim()
        val cleanUrl = url.trim()
        if (cleanName.length < 2) return "Enter a valid sportsbook name"
        if (!cleanUrl.startsWith("https://", ignoreCase = true) || cleanUrl.length < 12) {
            return "URL must start with https://"
        }
        viewModelScope.launch {
            val id = "CUSTOM_${UUID.randomUUID().toString().take(8).uppercase()}"
            val order = uiState.value.sportsbooks.size
            db.sportsbookDao().upsert(
                SportsbookSiteEntity(
                    providerId = id,
                    displayName = cleanName,
                    baseUrl = cleanUrl,
                    logoKey = cleanName.first().uppercase(),
                    isCustom = 1,
                    sortOrder = order,
                    isEnabled = 1
                )
            )
            _syncFeedback.value = "Added $cleanName to Sportsbook Launcher"
        }
        return null
    }

    private fun resolveDefaultStrategyForProvider(providerId: String? = null): StrategyConfig? {
        val currentState = uiState.value
        val activeDaily = currentState.targets.firstOrNull { it.timeframe == TargetTimeframe.DAILY }
            ?: currentState.targets.firstOrNull()
        val matchingSplit = if (providerId != null) {
            activeDaily?.splits?.firstOrNull {
                it.providerId.equals(providerId, ignoreCase = true) && it.status != SplitStatus.COMPLETED
            }
        } else {
            null
        }
        val preferredStratId = matchingSplit?.strategyId ?: activeDaily?.strategyId
        return preferredStratId?.let { id -> currentState.strategies.firstOrNull { it.id == id } }
            ?: currentState.strategies.firstOrNull()
    }

    fun openSportsbookTab(site: SportsbookSiteEntity) = viewModelScope.launch {
        _hasActivatedBrowserThisRun.value = true
        container.tabManager.clearRuntimeError()
        val currentState = uiState.value
        val existing = currentState.tabs.firstOrNull { it.providerId == site.providerId }
        if (existing != null) {
            db.workspaceDao().setActiveTab(existing.tabId)
            return@launch
        }
        val now = System.currentTimeMillis()
        val newTabId = "tab_${UUID.randomUUID().toString().take(8)}"
        val activeDaily = currentState.targets.firstOrNull { it.timeframe == TargetTimeframe.DAILY }
            ?: currentState.targets.firstOrNull()
        val matchingSplit = activeDaily?.splits?.firstOrNull {
            it.providerId.equals(site.providerId, ignoreCase = true) && it.status != SplitStatus.COMPLETED
        }
        val gamePair = if (matchingSplit != null) {
            matchingSplit.gameId to formatGameDisplayTitle(matchingSplit.gameId)
        } else {
            "LOBBY" to "${site.displayName} Lobby"
        }
        db.workspaceDao().upsertTab(
            BrowserTabEntity(
                tabId = newTabId,
                providerId = site.providerId,
                gameId = gamePair.first,
                title = gamePair.second,
                currentUrl = site.baseUrl,
                iframeUrl = null,
                sortOrder = currentState.tabs.size,
                isActiveTab = 1,
                executionMode = "PAPER",
                updatedAt = now
            )
        )
        db.workspaceDao().setActiveTab(newTabId)
        val chosenStrategy = resolveDefaultStrategyForProvider(site.providerId)
        if (chosenStrategy != null) {
            db.workspaceDao().upsertRuntimeState(
                BotRuntimeStateEntity(
                    tabId = newTabId,
                    providerId = site.providerId,
                    gameId = gamePair.first,
                    strategyId = chosenStrategy.id,
                    targetSplitId = matchingSplit?.id,
                    currentStep = 1,
                    currentStake = MoneyMath.clampStake(chosenStrategy.baseStake),
                    triggerStreakCount = 0,
                    cooldownRemaining = 0,
                    recentMultipliersJson = "[]",
                    sessionProfit = MoneyMath.ZERO,
                    sessionMaxDrawdown = MoneyMath.ZERO,
                    deepestStepReached = 0,
                    isRunning = 0,
                    needsResumeConfirmation = 0,
                    lastKnownBalance = MoneyMath.ZERO,
                    updatedAt = now
                )
            )
        }
    }

    fun addGameTabForActiveProvider(gameTitle: String) = viewModelScope.launch {
        _hasActivatedBrowserThisRun.value = true
        val currentState = uiState.value
        val activeTab = currentState.tabs.firstOrNull { it.isActiveTab == 1 }
            ?: currentState.tabs.firstOrNull()
        val providerId = activeTab?.providerId
            ?: currentState.sportsbooks.firstOrNull()?.providerId
            ?: "FOOTBALL_COM"
        val site = currentState.sportsbooks.firstOrNull { it.providerId == providerId }
        val baseUrl = site?.baseUrl ?: activeTab?.currentUrl ?: "https://www.football.com/ng/games"

        val cleanTitle = gameTitle.trim().ifBlank { "Game ${currentState.tabs.count { it.providerId == providerId } + 1}" }
        val cleanGameId = cleanTitle.uppercase().replace(Regex("[^A-Z0-9]+"), "_").ifBlank { "CRASH" }
        val now = System.currentTimeMillis()
        val newTabId = "tab_${UUID.randomUUID().toString().take(8)}"

        val activeDaily = currentState.targets.firstOrNull { it.timeframe == TargetTimeframe.DAILY }
            ?: currentState.targets.firstOrNull()
        val matchingSplit = activeDaily?.splits?.firstOrNull {
            it.providerId.equals(providerId, ignoreCase = true) && it.gameId.equals(cleanGameId, ignoreCase = true)
        }
        val chosenStrategy = matchingSplit?.strategyId?.let { id -> currentState.strategies.firstOrNull { it.id == id } }
            ?: resolveDefaultStrategyForProvider(providerId)

        db.workspaceDao().upsertTab(
            BrowserTabEntity(
                tabId = newTabId,
                providerId = providerId,
                gameId = cleanGameId,
                title = cleanTitle,
                currentUrl = baseUrl,
                iframeUrl = null,
                sortOrder = currentState.tabs.size,
                isActiveTab = 1,
                executionMode = "PAPER",
                updatedAt = now
            )
        )
        db.workspaceDao().setActiveTab(newTabId)

        if (chosenStrategy != null) {
            db.workspaceDao().upsertRuntimeState(
                BotRuntimeStateEntity(
                    tabId = newTabId,
                    providerId = providerId,
                    gameId = cleanGameId,
                    strategyId = chosenStrategy.id,
                    targetSplitId = matchingSplit?.id,
                    currentStep = 1,
                    currentStake = MoneyMath.clampStake(chosenStrategy.baseStake),
                    triggerStreakCount = 0,
                    cooldownRemaining = 0,
                    recentMultipliersJson = "[]",
                    sessionProfit = MoneyMath.ZERO,
                    sessionMaxDrawdown = MoneyMath.ZERO,
                    deepestStepReached = 0,
                    isRunning = 0,
                    needsResumeConfirmation = 0,
                    lastKnownBalance = MoneyMath.ZERO,
                    updatedAt = now
                )
            )
        }
    }

    fun selectTab(tabId: String) = viewModelScope.launch {
        _hasActivatedBrowserThisRun.value = true
        db.workspaceDao().setActiveTab(tabId)
    }

    fun selectGameForActiveTab(gameIdOrTitle: String) {
        val activeTab = uiState.value.tabs.firstOrNull { it.isActiveTab == 1 }
            ?: uiState.value.tabs.firstOrNull()
            ?: return
        selectGameForTab(activeTab.tabId, gameIdOrTitle)
    }

    fun selectGameForTab(tabId: String, gameIdOrTitle: String) = viewModelScope.launch {
        val tab = db.workspaceDao().getTabById(tabId) ?: return@launch
        val site = uiState.value.sportsbooks.firstOrNull { it.providerId == tab.providerId }
        val now = System.currentTimeMillis()
        val raw = gameIdOrTitle.trim()
        val isLobbyReset = raw.equals("LOBBY", ignoreCase = true) || raw.isBlank()

        val nextGameId: String
        val nextTitle: String
        if (isLobbyReset) {
            engine.clearTabGamePin(tabId)
            nextGameId = "LOBBY"
            nextTitle = "${site?.displayName ?: tab.providerId} Lobby"
        } else {
            nextGameId = ProviderPlaybookRegistry.normalizeGameId(raw)
            nextTitle = ProviderPlaybookRegistry.resolveDisplayName(nextGameId)
            engine.pinTabGame(tabId, nextGameId)
        }

        db.workspaceDao().upsertTab(
            tab.copy(
                gameId = nextGameId,
                title = nextTitle,
                updatedAt = now
            )
        )
        db.workspaceDao().getRuntimeState(tabId)?.let { rt ->
            db.workspaceDao().upsertRuntimeState(
                rt.copy(
                    gameId = nextGameId,
                    updatedAt = now
                )
            )
        }
        engine.pushActiveOtaSelectorsToTab(tabId)
        engine.onStrategyAssigned(
            tabId,
            if (isLobbyReset) "Reset tab to Lobby (Auto-detect enabled)" else "Active game set to $nextTitle"
        )
        _syncFeedback.value = if (isLobbyReset) {
            "Tab set to Lobby (auto-detect enabled)"
        } else {
            "Active game: $nextTitle"
        }
    }

    fun closeTab(tabId: String) = viewModelScope.launch {
        val targetTab = uiState.value.tabs.firstOrNull { it.tabId == tabId } ?: return@launch
        val remaining = uiState.value.tabs.filter { it.tabId != tabId }

        container.tabManager.closeTab(tabId)
        engine.onTabClosed(tabId)
        _selectedTargetByTab.value = _selectedTargetByTab.value - tabId
        db.workspaceDao().deleteTab(tabId)

        val fallback = remaining.firstOrNull { it.providerId == targetTab.providerId }
            ?: remaining.firstOrNull()
        if (fallback != null) {
            db.workspaceDao().setActiveTab(fallback.tabId)
        } else {
            _hasActivatedBrowserThisRun.value = false
            container.tabManager.clearRuntimeError()
        }
    }

    private fun formatGameDisplayTitle(gameId: String): String {
        return gameId.replace("_", " ").lowercase()
            .split(" ")
            .filter { it.isNotBlank() }
            .joinToString(" ") { word -> word.replaceFirstChar { it.uppercase() } }
            .ifBlank { "Crash Game" }
    }

    fun navigateActiveTab(rawUrl: String) {
        val activeTab = uiState.value.tabs.firstOrNull { it.isActiveTab == 1 }
            ?: uiState.value.tabs.firstOrNull() ?: return
        val loaded = container.tabManager.loadUrl(activeTab.tabId, rawUrl)
        if (loaded == null) {
            _syncFeedback.value = "Enter a valid HTTPS sportsbook URL"
        } else {
            viewModelScope.launch(Dispatchers.IO) {
                db.workspaceDao().updateTabUrl(activeTab.tabId, loaded, System.currentTimeMillis())
                db.workspaceDao().updateTabIframe(activeTab.tabId, null, System.currentTimeMillis())
            }
            engine.onNavigationStarted(activeTab.tabId, loaded)
        }
    }

    fun reloadActiveTab() {
        val activeTab = uiState.value.tabs.firstOrNull { it.isActiveTab == 1 }
            ?: uiState.value.tabs.firstOrNull() ?: return
        val fallbackUrl = uiState.value.sportsbooks
            .firstOrNull { it.providerId == activeTab.providerId }?.baseUrl
            ?: activeTab.currentUrl
        engine.resetStaleConnectionWatchdog(activeTab.tabId)
        container.tabManager.reload(activeTab.tabId, fallbackUrl = fallbackUrl)
    }

    fun recoverActiveTabToLobby() {
        val activeTab = uiState.value.tabs.firstOrNull { it.isActiveTab == 1 }
            ?: uiState.value.tabs.firstOrNull() ?: return
        val lobbyUrl = uiState.value.sportsbooks
            .firstOrNull { it.providerId == activeTab.providerId }?.baseUrl
            ?.takeIf { it.isNotBlank() }
            ?: "https://www.football.com/ng/games"
        navigateActiveTab(lobbyUrl)
    }

    // --- Saved Sportsbook Logins & Autofill ---
    fun confirmSavePendingLogin() = viewModelScope.launch(Dispatchers.IO) {
        val pending = _pendingSaveLogin.value ?: return@launch
        container.savedLoginVault.saveOrUpdate(
            providerId = pending.providerId,
            urlOrDomain = pending.domain,
            label = pending.label,
            username = pending.username,
            rawPassword = pending.password
        )
        _pendingSaveLogin.value = null
        _syncFeedback.value = "Saved login for ${pending.label}"
    }

    fun dismissSavePendingLogin() {
        _pendingSaveLogin.value = null
    }

    fun openSavedLoginsPicker() {
        _showSavedLoginsPicker.value = true
    }

    fun dismissSavedLoginsPicker() {
        val activeTab = uiState.value.tabs.firstOrNull { it.isActiveTab == 1 }
            ?: uiState.value.tabs.firstOrNull()
        val activeUrl = activeTab?.let { uiState.value.tabNavigation[it.tabId]?.currentUrl }
            ?.ifBlank { activeTab.currentUrl }
            .orEmpty()
        val domain = SavedLoginVault.normalizeDomain(activeUrl)
        if (activeTab != null && domain.isNotBlank()) {
            lastLoginPickerDismissKey = "${activeTab.tabId}|$domain"
            lastLoginPickerDismissAtMs = System.currentTimeMillis()
        }
        _showSavedLoginsPicker.value = false
    }

    fun autofillSavedLogin(loginId: String) = viewModelScope.launch(Dispatchers.IO) {
        val activeTab = uiState.value.tabs.firstOrNull { it.isActiveTab == 1 }
            ?: uiState.value.tabs.firstOrNull()
        if (activeTab == null) {
            _syncFeedback.value = "Open a sportsbook tab before autofilling"
            return@launch
        }
        val decrypted = container.savedLoginVault.decryptById(loginId)
        if (decrypted == null) {
            _syncFeedback.value = "Unable to decrypt saved login"
            return@launch
        }
        val dispatched = container.tabManager.executeAutomation(
            GameCommand(
                tabId = activeTab.tabId,
                command = "AUTOFILL_LOGIN",
                username = decrypted.username,
                password = decrypted.password
            )
        )
        _showSavedLoginsPicker.value = false
        _syncFeedback.value = if (dispatched) {
            "Filled login for ${decrypted.username}"
        } else {
            "Open the site's Login form first, then tap Autofill"
        }
    }

    fun saveManualLogin(
        providerId: String,
        domain: String,
        label: String,
        username: String,
        password: String
    ) = viewModelScope.launch(Dispatchers.IO) {
        val saved = container.savedLoginVault.saveOrUpdate(
            providerId = providerId,
            urlOrDomain = domain,
            label = label,
            username = username,
            rawPassword = password
        )
        _syncFeedback.value = if (saved != null) {
            "Saved login for ${saved.label}"
        } else {
            "Enter domain, username/phone, and password"
        }
    }

    fun deleteSavedLogin(loginId: String) = viewModelScope.launch(Dispatchers.IO) {
        container.savedLoginVault.deleteById(loginId)
        _syncFeedback.value = "Removed saved login"
    }

    fun goBackActiveTab() {
        val activeTab = uiState.value.tabs.firstOrNull { it.isActiveTab == 1 }
            ?: uiState.value.tabs.firstOrNull() ?: return
        container.tabManager.goBack(activeTab.tabId)
    }

    fun goForwardActiveTab() {
        val activeTab = uiState.value.tabs.firstOrNull { it.isActiveTab == 1 }
            ?: uiState.value.tabs.firstOrNull() ?: return
        container.tabManager.goForward(activeTab.tabId)
    }

    fun setTabExecutionMode(tabId: String, mode: ExecutionMode) = viewModelScope.launch {
        val tab = uiState.value.tabs.firstOrNull { it.tabId == tabId } ?: return@launch
        engine.setUserPaperModePin(tabId, pinnedToPaper = (mode == ExecutionMode.PAPER))
        db.workspaceDao().upsertTab(tab.copy(executionMode = mode.name, updatedAt = System.currentTimeMillis()))
        val msg = if (mode == ExecutionMode.REAL) {
            "REAL mode armed for ${tab.title} — DOM clicks enabled when Bot is Running"
        } else {
            "PAPER mode active for ${tab.title} — live ₦50,000 dry-run with zero DOM clicks"
        }
        engine.onExecutionModeChanged(tabId, mode, msg)
        _syncFeedback.value = msg
    }

    /**
     * Manual 1-tap Game UI Activation:
     * Configures the open crash game's UI (Auto tab, Auto Bet OFF, Auto Cash Out ON, target odds)
     * according to the tab's currently selected strategy — WITHOUT arming the bot so the user
     * can inspect the settings and tap Arm whenever ready.
     */
    fun configureActiveTabGameUi() = viewModelScope.launch {
        if (_isConfiguringGameUi.value) return@launch
        val activeTab = uiState.value.tabs.firstOrNull { it.isActiveTab == 1 }
            ?: uiState.value.tabs.firstOrNull()
        if (activeTab == null) {
            _syncFeedback.value = "Open a crash game tab first"
            return@launch
        }
        val runtime = db.workspaceDao().getRuntimeState(activeTab.tabId)
        val strategyName = uiState.value.strategies.firstOrNull { it.id == runtime?.strategyId }?.name
            ?: "Selected Strategy"

        _isConfiguringGameUi.value = true
        try {
            when (val outcome = engine.configureGameUiForTab(activeTab.tabId, allowWhenDisarmed = true)) {
                is com.terbet.strategy.engine.GameUiSetupOutcome.Configured -> {
                    val oddsText = MoneyMath.formatMultiplier(outcome.targetOdds)
                    val via = if (outcome.usedCalibratedFallback) "Calibrated Controls" else outcome.profileLabel
                    _syncFeedback.value = "$strategyName UI applied ($via) • Auto Cash Out $oddsText ON — tap Arm when ready"
                }
                is com.terbet.strategy.engine.GameUiSetupOutcome.Partial -> {
                    _syncFeedback.value = outcome.message
                }
                is com.terbet.strategy.engine.GameUiSetupOutcome.Unavailable -> {
                    _syncFeedback.value = outcome.reason
                }
            }
        } finally {
            _isConfiguringGameUi.value = false
        }
    }

    fun resetActivePaperWallet() {
        val activeTab = uiState.value.tabs.firstOrNull { it.isActiveTab == 1 }
            ?: uiState.value.tabs.firstOrNull() ?: return
        engine.resetPaperBalance(activeTab.tabId)
        _syncFeedback.value = "Reset ${activeTab.title} paper wallet to ₦50,000"
    }

    fun assignStrategyToActiveTab(strategyId: String) = viewModelScope.launch {
        val activeTab = uiState.value.tabs.firstOrNull { it.isActiveTab == 1 }
            ?: uiState.value.tabs.firstOrNull() ?: return@launch
        assignStrategyToTab(activeTab.tabId, strategyId)
    }

    fun assignStrategyToTab(tabId: String, strategyId: String) = viewModelScope.launch {
        val tab = uiState.value.tabs.firstOrNull { it.tabId == tabId } ?: return@launch
        val strategy = uiState.value.strategies.firstOrNull { it.id == strategyId } ?: return@launch
        val runtime = db.workspaceDao().getRuntimeState(tabId) ?: return@launch
        db.workspaceDao().upsertRuntimeState(
            runtime.copy(
                strategyId = strategy.id,
                currentStep = 1,
                currentStake = MoneyMath.clampStake(strategy.baseStake),
                triggerStreakCount = 0,
                cooldownRemaining = 0,
                pendingConfigEditsJson = null,
                updatedAt = System.currentTimeMillis()
            )
        )
        val msg = "Assigned '${strategy.name}' to ${tab.title}"
        engine.onStrategyAssigned(tabId, msg)
        _syncFeedback.value = msg
    }

    fun updateOrchestratorConfig(config: OrchestratorConfig) = viewModelScope.launch {
        engine.updateOrchestratorConfig(config.toEntity())
        CloudSyncWorker.enqueueImmediate(app)
        _syncFeedback.value = "Saved Multi-Tab Fleet rules (${config.arbitrationMode.shortLabel})"
    }

    fun applyLiveTabStrategyEdit(
        tabId: String,
        baseStake: BigDecimal?,
        progressionMode: ProgressionMode?,
        targetOdds: BigDecimal?,
        maxSteps: Int?,
        coldPauseEnabled: Boolean?,
        sliceTarget: BigDecimal?,
        betPanelIndex: Int?
    ) = viewModelScope.launch {
        val outcome = engine.applyLiveTabStrategyEdit(
            tabId = tabId,
            baseStake = baseStake,
            progressionMode = progressionMode,
            targetOdds = targetOdds,
            maxSteps = maxSteps,
            coldPauseEnabled = coldPauseEnabled,
            sliceTarget = sliceTarget,
            betPanelIndex = betPanelIndex
        )
        CloudSyncWorker.enqueueImmediate(app)
        _syncFeedback.value = when (outcome) {
            is com.terbet.strategy.engine.LiveEditOutcome.AppliedImmediately -> outcome.summary
            is com.terbet.strategy.engine.LiveEditOutcome.QueuedForNextCycle -> outcome.summary
            is com.terbet.strategy.engine.LiveEditOutcome.DeferredUntilRoundSettles -> outcome.summary
        }
    }

    fun controlTabLifecycle(tabId: String, action: String) = viewModelScope.launch {
        val msg = engine.controlTabLifecycle(tabId, action)
        CloudSyncWorker.enqueueImmediate(app)
        _syncFeedback.value = msg
    }

    fun approveCeilingOverride() = viewModelScope.launch {
        val proposal = _pendingCeilingProposal.value ?: return@launch
        val current = engine.getOrInitOrchestratorConfig()
        val updated = current.copy(
            maxStepsCeiling = proposal.proposedMaxSteps?.coerceIn(current.maxStepsCeiling, 10)
                ?: current.maxStepsCeiling,
            maxBaseStake = proposal.proposedMaxBaseStake?.let { MoneyMath.clampStake(it).max(current.maxBaseStake) }
                ?: current.maxBaseStake,
            maxAccountDailyStopLoss = proposal.proposedAccountStopLoss?.max(current.maxAccountDailyStopLoss)
                ?: current.maxAccountDailyStopLoss,
            maxFleetDailyStopLoss = proposal.proposedFleetStopLoss?.max(current.maxFleetDailyStopLoss)
                ?: current.maxFleetDailyStopLoss,
            maxSingleBetCap = proposal.proposedSingleBetCap?.let { MoneyMath.clampStake(it) }
                ?: current.maxSingleBetCap
        )
        engine.updateOrchestratorConfig(updated)
        CloudSyncWorker.enqueueImmediate(app)
        _pendingCeilingProposal.value = null
        _syncFeedback.value = "Hard Risk ceilings raised with Co-Pilot approval"
        autonomousMissionExecutor.resumePausedMission(viewModelScope)
    }

    fun dismissCeilingOverride() {
        _pendingCeilingProposal.value = null
        _syncFeedback.value = "Kept existing Hard Risk ceilings"
    }

    /**
     * Binds a selected Target (and optional Split) directly to the active Browser tab
     * without leaving the browser, automatically syncing its linked Strategy rule.
     */
    fun assignTargetToActiveTab(targetId: String, splitId: String? = null) = viewModelScope.launch {
        val currentState = uiState.value
        val activeTab = currentState.tabs.firstOrNull { it.isActiveTab == 1 }
            ?: currentState.tabs.firstOrNull() ?: return@launch
        val target = db.targetDao().getTargetById(targetId) ?: return@launch
        val runtime = db.workspaceDao().getRuntimeState(activeTab.tabId) ?: return@launch

        val splits = db.targetDao().getSplitsForTarget(targetId)
        val resolvedSplit = splitId?.let { sid -> splits.firstOrNull { it.id == sid } }
            ?: splits.firstOrNull {
                it.providerId.equals(activeTab.providerId, true) &&
                    it.gameId.equals(activeTab.gameId, true) &&
                    it.status != SplitStatus.COMPLETED.name
            }
            ?: splits.firstOrNull {
                it.providerId.equals(activeTab.providerId, true) &&
                    it.status != SplitStatus.COMPLETED.name
            }

        val resolvedStrategyId = resolvedSplit?.strategyId?.takeIf { it.isNotBlank() }
            ?: target.strategyId?.takeIf { it.isNotBlank() }
            ?: runtime.strategyId
        val strategy = currentState.strategies.firstOrNull { it.id == resolvedStrategyId }
            ?: currentState.strategies.firstOrNull { it.id == runtime.strategyId }
        val strategyChanged = strategy != null && strategy.id != runtime.strategyId

        _selectedTargetByTab.value = _selectedTargetByTab.value + (activeTab.tabId to target.id)

        db.workspaceDao().upsertRuntimeState(
            runtime.copy(
                strategyId = strategy?.id ?: runtime.strategyId,
                targetSplitId = resolvedSplit?.id,
                currentStep = if (strategyChanged) 1 else runtime.currentStep,
                currentStake = if (strategyChanged && strategy != null) {
                    MoneyMath.clampStake(strategy.baseStake)
                } else {
                    runtime.currentStake
                },
                triggerStreakCount = if (strategyChanged) 0 else runtime.triggerStreakCount,
                cooldownRemaining = if (strategyChanged) 0 else runtime.cooldownRemaining,
                updatedAt = System.currentTimeMillis()
            )
        )

        val targetTitle = target.title.ifBlank { "${target.timeframe} Target" }
        val strategySuffix = strategy?.let { " • ${it.name}" }.orEmpty()
        val msg = "Target set: $targetTitle$strategySuffix"
        engine.onStrategyAssigned(activeTab.tabId, msg)
        _syncFeedback.value = msg
    }

    fun toggleActiveTabBot() = viewModelScope.launch {
        val activeTab = uiState.value.tabs.firstOrNull { it.isActiveTab == 1 }
            ?: uiState.value.tabs.firstOrNull() ?: return@launch
        val runtime = db.workspaceDao().getRuntimeState(activeTab.tabId) ?: return@launch
        val strategy = uiState.value.strategies.firstOrNull { it.id == runtime.strategyId }
            ?: uiState.value.strategies.firstOrNull() ?: return@launch
        val now = System.currentTimeMillis()

        if (runtime.isRunning == 1) {
            db.workspaceDao().checkpointRuntimeState(
                runtime.copy(isRunning = 0, updatedAt = now)
            )
            engine.onBotPaused(activeTab.tabId, "Paused ${activeTab.title} bot")
        } else {
            // Phase 6D Entitlement Guard: Verify active subscription or 24h offline grace before arming
            when (val entitlement = container.entitlementGuard.checkBotArmEntitlement()) {
                is EntitlementCheckResult.Allowed -> Unit
                is EntitlementCheckResult.Blocked -> {
                    _syncFeedback.value = entitlement.message
                    return@launch
                }
            }

            // Phase 5 Pre-Arm DOM Self-Test Gate: Mandatory in REAL mode before arming
            if (activeTab.executionMode == ExecutionMode.REAL.name) {
                when (val selfTest = engine.verifyDomBeforeRealArm(activeTab.tabId)) {
                    is DomSelfTestGateResult.Passed -> Unit
                    is DomSelfTestGateResult.NoGameFrameAttached -> {
                        _syncFeedback.value = "Cannot arm REAL mode — open a live crash game frame first"
                        return@launch
                    }
                    is DomSelfTestGateResult.Failed -> {
                        val missing = selfTest.missingKeys.joinToString(", ")
                        _syncFeedback.value = "DOM Self-Test failed — missing: $missing (DOM_BREAK reported)"
                        return@launch
                    }
                }
            }

            BotEngineService.start(app)
            db.workspaceDao().checkpointRuntimeState(
                runtime.copy(
                    isRunning = 1,
                    needsResumeConfirmation = 0,
                    currentStake = if (runtime.currentStep <= 1 || runtime.currentStake <= MoneyMath.ZERO) {
                        MoneyMath.clampStake(strategy.baseStake)
                    } else {
                        runtime.currentStake
                    },
                    updatedAt = now
                )
            )
            engine.pushActiveOtaSelectorsToTab(activeTab.tabId)
            val modeLabel = activeTab.executionMode
            val extra = container.progressionCalculator.parseExtra(strategy.extraConfigJson)
            val dirSymbol = if (extra.triggerDirection.equals("ABOVE", true)) "≥" else "<"
            val msg = "Armed ($modeLabel) • Watching ${activeTab.title} for ${strategy.consecutiveRounds}x $dirSymbol${MoneyMath.formatMultiplier(strategy.waitBelowOdds)}"
            engine.onBotArmed(activeTab.tabId, msg)
        }
    }

    // --- Strategy Studio ---
    private fun sanitizeStrategy(config: StrategyConfig): StrategyConfig = config.copy(
        targetOdds = config.targetOdds.max(MoneyMath.MIN_ODDS),
        waitBelowOdds = config.waitBelowOdds.max(MoneyMath.MIN_ODDS),
        baseStake = MoneyMath.clampStake(config.baseStake),
        lossMultiplier = config.lossMultiplier.max(MoneyMath.ONE),
        maxSteps = config.maxSteps.coerceIn(1, 20),
        consecutiveRounds = config.consecutiveRounds.coerceIn(0, 20),
        lossCooldownRounds = config.lossCooldownRounds.coerceIn(0, 10),
        takeProfit = config.takeProfit.max(MoneyMath.ngn(50)),
        stopLoss = config.stopLoss.max(MoneyMath.ngn(50)),
        betPanelIndex = config.betPanelIndex.coerceIn(1, 3),
        coldPauseAfterStep = config.coldPauseAfterStep.coerceIn(1, 10),
        maxSingleBetCap = MoneyMath.clampStake(config.maxSingleBetCap),
        maxSequenceRiskPctWallet = config.maxSequenceRiskPctWallet.max(MoneyMath.ngn(1)).min(MoneyMath.ngn(100)),
        syncedToCloud = false,
        updatedAt = System.currentTimeMillis()
    )

    fun saveStrategyAndSync(config: StrategyConfig) = viewModelScope.launch {
        val sanitized = sanitizeStrategy(config)
        db.strategyDao().upsert(sanitized.toEntity())
        CloudSyncWorker.enqueueImmediate(app)
        engine.onStrategyUpdated(sanitized.id, sanitized.baseStake)
        _syncFeedback.value = "Strategy '${sanitized.name}' saved & synced (${MoneyMath.formatNaira(sanitized.baseStake)})"
    }

    /**
     * Phase 3 Live Paper Test: saves the edited strategy, forces the active Browser tab
     * into zero-DOM-click PAPER mode, assigns the strategy cleanly at Step 1, and arms the bot.
     */
    fun launchPaperTestInBrowser(config: StrategyConfig) = viewModelScope.launch {
        val sanitized = sanitizeStrategy(config)
        val now = System.currentTimeMillis()
        db.strategyDao().upsert(sanitized.toEntity())

        val currentState = uiState.value
        val existingTab = currentState.tabs.firstOrNull { it.isActiveTab == 1 }
            ?: currentState.tabs.firstOrNull()

        val targetTab = if (existingTab != null) {
            val updated = existingTab.copy(executionMode = ExecutionMode.PAPER.name, updatedAt = now)
            db.workspaceDao().upsertTab(updated)
            updated
        } else {
            val defaultSite = currentState.sportsbooks.firstOrNull()
            val newTabId = "tab_${UUID.randomUUID().toString().take(8)}"
            val created = BrowserTabEntity(
                tabId = newTabId,
                providerId = defaultSite?.providerId ?: "FOOTBALL_COM",
                gameId = "PAPER_TEST",
                title = "${defaultSite?.displayName ?: "Sportsbook"} Paper",
                currentUrl = defaultSite?.baseUrl ?: "https://www.football.com/ng/games",
                iframeUrl = null,
                sortOrder = 0,
                isActiveTab = 1,
                executionMode = ExecutionMode.PAPER.name,
                updatedAt = now
            )
            db.workspaceDao().upsertTab(created)
            db.workspaceDao().setActiveTab(newTabId)
            created
        }

        engine.setUserPaperModePin(targetTab.tabId, pinnedToPaper = true)

        val existingRuntime = db.workspaceDao().getRuntimeState(targetTab.tabId)
        val nextRuntime = existingRuntime?.copy(
            strategyId = sanitized.id,
            currentStep = 1,
            currentStake = sanitized.baseStake,
            triggerStreakCount = 0,
            cooldownRemaining = 0,
            isRunning = 1,
            needsResumeConfirmation = 0,
            updatedAt = now
        ) ?: BotRuntimeStateEntity(
            tabId = targetTab.tabId,
            providerId = targetTab.providerId,
            gameId = targetTab.gameId,
            strategyId = sanitized.id,
            targetSplitId = null,
            currentStep = 1,
            currentStake = sanitized.baseStake,
            triggerStreakCount = 0,
            cooldownRemaining = 0,
            recentMultipliersJson = "[]",
            sessionProfit = MoneyMath.ZERO,
            sessionMaxDrawdown = MoneyMath.ZERO,
            deepestStepReached = 0,
            isRunning = 1,
            needsResumeConfirmation = 0,
            lastKnownBalance = MoneyMath.ZERO,
            updatedAt = now
        )
        db.workspaceDao().checkpointRuntimeState(nextRuntime)

        BotEngineService.start(app)
        engine.pushActiveOtaSelectorsToTab(targetTab.tabId)
        engine.onExecutionModeChanged(
            targetTab.tabId,
            ExecutionMode.PAPER,
            "PAPER Test Armed • ${sanitized.name} (${MoneyMath.formatNaira(sanitized.baseStake)} @ ${MoneyMath.formatMultiplier(sanitized.targetOdds)})"
        )
        _syncFeedback.value = "Live Paper Test armed for '${sanitized.name}' on ${targetTab.title}"
    }

    fun createNewStrategy(name: String, type: StrategyType) = viewModelScope.launch {
        val now = System.currentTimeMillis()
        val calc = container.progressionCalculator
        val defaultBase = MoneyMath.ngn(100)
        val defaultOdds = MoneyMath.ngn("1.50")
        val customLadderJson = if (type == StrategyType.RECOVERY_LADDER) {
            calc.encodeLadder(calc.defaultRecoveryLadder(defaultBase, defaultOdds))
        } else {
            null
        }
        val extraConfigJson = when (type) {
            StrategyType.DUAL_HEDGE -> calc.encodeExtra(ExtraStrategyConfig(panel2Stake = 100.0, panel2TargetOdds = 3.0))
            StrategyType.PAROLI -> calc.encodeExtra(ExtraStrategyConfig(paroliWinMultiplier = 2.0, paroliTargetStreak = 3))
            StrategyType.D_ALEMBERT -> calc.encodeExtra(ExtraStrategyConfig(dAlembertLossUnit = 50.0, dAlembertWinUnit = 50.0, dAlembertMaxCeiling = 2000.0))
            StrategyType.VOLATILITY_PAUSE -> calc.encodeExtra(ExtraStrategyConfig(volatilityLookbackRounds = 20, volatilityMinHitRatePercent = 45, enableVolatilityFilter = true))
            else -> null
        }
        val entity = StrategyEntity(
            id = "strat_${UUID.randomUUID().toString().take(10)}",
            name = name.trim().ifBlank { "${type.label} Custom" },
            type = type.name,
            targetOdds = defaultOdds,
            waitBelowOdds = defaultOdds,
            consecutiveRounds = 3,
            lossCooldownRounds = 1,
            skipInstantCrash = 1,
            baseStake = defaultBase,
            lossMultiplier = if (type == StrategyType.FLAT) MoneyMath.ONE else MoneyMath.ngn("2.20"),
            maxSteps = if (type == StrategyType.FLAT) 1 else 6,
            panelAssignment = if (type == StrategyType.DUAL_HEDGE) PanelAssignment.DUAL.name else PanelAssignment.PANEL_1.name,
            takeProfit = MoneyMath.ngn(4000),
            stopLoss = MoneyMath.ngn(3000),
            customLadderJson = customLadderJson,
            extraConfigJson = extraConfigJson,
            isTemplate = 0,
            syncedToCloud = 0,
            updatedAt = now
        )
        db.strategyDao().upsert(entity)
        _syncFeedback.value = "Created strategy '${entity.name}'"
    }

    fun runPaperTest(config: StrategyConfig) {
        _paperSimulation.value = PaperModeSimulator.runSimulation(sanitizeStrategy(config))
    }

    fun dismissPaperSimulation() {
        _paperSimulation.value = null
    }

    // --- Targets, Splits & Linked Session Launch ---
    fun updateTargetGoal(
        targetId: String,
        newTitle: String,
        newAmount: BigDecimal,
        newStrategyId: String? = null
    ) = viewModelScope.launch {
        val current = db.targetDao().getTargetById(targetId) ?: return@launch
        val cleanTitle = newTitle.trim().ifBlank { current.title }
        val cleanAmount = newAmount.max(MoneyMath.ngn(50))
        val resolvedStrategyId = newStrategyId?.takeIf { it.isNotBlank() } ?: current.strategyId
        db.targetDao().updateTarget(
            current.copy(
                title = cleanTitle,
                strategyId = resolvedStrategyId,
                targetAmount = cleanAmount,
                syncedToCloud = 0,
                updatedAt = System.currentTimeMillis()
            )
        )
        CloudSyncWorker.enqueueImmediate(app)
        _syncFeedback.value = "Updated target '${cleanTitle.ifBlank { current.timeframe }}' (${MoneyMath.formatNaira(cleanAmount)})"
    }

    fun assignStrategyToTarget(targetId: String, strategyId: String) = viewModelScope.launch {
        val current = db.targetDao().getTargetById(targetId) ?: return@launch
        val strat = uiState.value.strategies.firstOrNull { it.id == strategyId } ?: return@launch
        db.targetDao().updateTarget(
            current.copy(
                strategyId = strat.id,
                syncedToCloud = 0,
                updatedAt = System.currentTimeMillis()
            )
        )
        CloudSyncWorker.enqueueImmediate(app)
        _syncFeedback.value = "Linked '${strat.name}' to target '${current.title.ifBlank { current.timeframe }}'"
    }

    fun deleteTarget(targetId: String) = viewModelScope.launch {
        val current = db.targetDao().getTargetById(targetId) ?: return@launch
        db.targetDao().deleteTarget(targetId)
        CloudSyncWorker.enqueueImmediate(app)
        _syncFeedback.value = "Deleted target '${current.title.ifBlank { current.timeframe }}'"
    }

    fun updateSplitAllocation(
        splitId: String,
        newAllocated: BigDecimal,
        newStatus: SplitStatus,
        newStrategyId: String? = null
    ) = viewModelScope.launch {
        val current = db.targetDao().getSplitById(splitId) ?: return@launch
        db.targetDao().updateSplit(
            current.copy(
                allocatedAmount = newAllocated.max(MoneyMath.ngn(50)),
                status = newStatus.name,
                strategyId = newStrategyId?.takeIf { it.isNotBlank() } ?: current.strategyId,
                updatedAt = System.currentTimeMillis()
            )
        )
        _syncFeedback.value = "Updated target split"
    }

    fun deleteTargetSplit(splitId: String) = viewModelScope.launch {
        db.targetDao().deleteSplit(splitId)
        _syncFeedback.value = "Deleted target split"
    }

    fun addTargetSplit(
        targetId: String,
        providerId: String,
        gameName: String,
        allocatedAmount: BigDecimal,
        strategyId: String
    ) = viewModelScope.launch {
        val resolvedTargetId = targetId.takeIf { it.isNotBlank() }
            ?: uiState.value.targets.firstOrNull { it.timeframe == TargetTimeframe.DAILY }?.id
            ?: "target_daily_current"
        val cleanGameId = gameName.trim().uppercase().replace(Regex("[^A-Z0-9]+"), "_").ifBlank { "CRASH" }
        db.targetDao().upsertSplit(
            TargetSplitEntity(
                id = "split_${UUID.randomUUID().toString().take(8)}",
                targetId = resolvedTargetId,
                providerId = providerId,
                gameId = cleanGameId,
                allocatedAmount = allocatedAmount.max(MoneyMath.ngn(100)),
                currentAmount = MoneyMath.ZERO,
                strategyId = strategyId,
                status = SplitStatus.WAITING.name,
                autoLockOnHit = 1,
                updatedAt = System.currentTimeMillis()
            )
        )
        _syncFeedback.value = "Added multi-game target split"
    }

    fun createTargetWithSplits(
        title: String,
        timeframe: TargetTimeframe,
        targetAmount: BigDecimal,
        globalStopLoss: BigDecimal,
        strategyId: String?,
        splits: List<SplitAllocationInput>,
        onCreated: (String) -> Unit = {}
    ) = viewModelScope.launch(Dispatchers.IO) {
        val created = container.targetPortfolioManager.createTargetWithSplits(
            timeframe = timeframe,
            targetAmount = targetAmount,
            globalStopLoss = globalStopLoss,
            splits = splits,
            title = title,
            strategyId = strategyId,
            archivePrevious = false
        )
        if (timeframe == TargetTimeframe.DAILY) {
            container.preferencesRepository.setGlobalDailyStopLoss(globalStopLoss.max(MoneyMath.ngn(100)))
        }
        CloudSyncWorker.enqueueImmediate(app)
        withContext(Dispatchers.Main) {
            onCreated(created.id)
        }
        _syncFeedback.value = "Created '${created.title}' (${MoneyMath.formatNaira(created.targetAmount)})"
    }

    /**
     * Launches a linked live Browser session directly from a Multi-Game Target Split:
     * opens/activates the exact Sportsbook + Game tab, binds the split ID and strategy,
     * and prepares the bot HUD for immediate play.
     */
    fun launchTargetSplitSession(splitId: String, onReady: () -> Unit = {}) = viewModelScope.launch {
        _hasActivatedBrowserThisRun.value = true
        container.tabManager.clearRuntimeError()
        val split = db.targetDao().getSplitById(splitId) ?: return@launch
        val parentTarget = db.targetDao().getTargetById(split.targetId)
        val currentState = uiState.value
        val site = currentState.sportsbooks.firstOrNull { it.providerId.equals(split.providerId, true) }
            ?: currentState.sportsbooks.firstOrNull()
        val strategy = currentState.strategies.firstOrNull { it.id == split.strategyId }
            ?: parentTarget?.strategyId?.let { sid -> currentState.strategies.firstOrNull { it.id == sid } }
            ?: currentState.strategies.firstOrNull()
            ?: return@launch

        val now = System.currentTimeMillis()
        val existingTab = db.workspaceDao().findTabByProviderAndGame(split.providerId, split.gameId)
        val tabId = if (existingTab != null) {
            existingTab.tabId
        } else {
            val newTabId = "tab_${UUID.randomUUID().toString().take(8)}"
            db.workspaceDao().upsertTab(
                BrowserTabEntity(
                    tabId = newTabId,
                    providerId = split.providerId,
                    gameId = split.gameId,
                    title = formatGameDisplayTitle(split.gameId),
                    currentUrl = site?.baseUrl ?: "https://www.football.com/ng/games",
                    iframeUrl = null,
                    sortOrder = currentState.tabs.size,
                    isActiveTab = 1,
                    executionMode = "PAPER",
                    updatedAt = now
                )
            )
            newTabId
        }
        db.workspaceDao().setActiveTab(tabId)

        val existingRuntime = db.workspaceDao().getRuntimeState(tabId)
        val nextRuntime = existingRuntime?.copy(
            strategyId = strategy.id,
            targetSplitId = split.id,
            currentStep = if (existingRuntime.strategyId == strategy.id) existingRuntime.currentStep else 1,
            currentStake = if (existingRuntime.strategyId == strategy.id && existingRuntime.currentStake > MoneyMath.ZERO) {
                existingRuntime.currentStake
            } else {
                MoneyMath.clampStake(strategy.baseStake)
            },
            updatedAt = now
        ) ?: BotRuntimeStateEntity(
            tabId = tabId,
            providerId = split.providerId,
            gameId = split.gameId,
            strategyId = strategy.id,
            targetSplitId = split.id,
            currentStep = 1,
            currentStake = MoneyMath.clampStake(strategy.baseStake),
            triggerStreakCount = 0,
            cooldownRemaining = 0,
            recentMultipliersJson = "[]",
            sessionProfit = MoneyMath.ZERO,
            sessionMaxDrawdown = MoneyMath.ZERO,
            deepestStepReached = 0,
            isRunning = 0,
            needsResumeConfirmation = 0,
            lastKnownBalance = MoneyMath.ZERO,
            updatedAt = now
        )
        db.workspaceDao().upsertRuntimeState(nextRuntime)
        _selectedTargetByTab.value = _selectedTargetByTab.value + (tabId to split.targetId)

        val targetTitle = parentTarget?.title?.ifBlank { parentTarget.timeframe } ?: "Target"
        val gameTitle = formatGameDisplayTitle(split.gameId)
        engine.onStrategyAssigned(tabId, "Linked '$targetTitle' • $gameTitle (${strategy.name})")
        _syncFeedback.value = "Ready: $gameTitle linked to '$targetTitle' with ${strategy.name}"
        onReady()
    }

    /**
     * Launches a Browser session directly from a Target Goal:
     * prefers its next active/waiting split if configured, or opens a sportsbook tab
     * bound to that Target's chosen strategy.
     */
    fun launchTargetSession(
        targetId: String,
        preferredProviderId: String? = null,
        preferredGameId: String? = null,
        onReady: () -> Unit = {}
    ) = viewModelScope.launch {
        _hasActivatedBrowserThisRun.value = true
        container.tabManager.clearRuntimeError()
        val target = db.targetDao().getTargetById(targetId) ?: return@launch
        val splits = db.targetDao().getSplitsForTarget(targetId)
        val nextSplit = if (preferredGameId.isNullOrBlank()) {
            splits.firstOrNull { it.status == SplitStatus.RUNNING.name }
                ?: splits.firstOrNull { it.status == SplitStatus.WAITING.name }
                ?: splits.firstOrNull { it.status != SplitStatus.COMPLETED.name }
        } else {
            splits.firstOrNull {
                ProviderPlaybookRegistry.normalizeGameId(it.gameId) ==
                    ProviderPlaybookRegistry.normalizeGameId(preferredGameId)
            }
        }

        if (nextSplit != null) {
            launchTargetSplitSession(nextSplit.id, onReady)
            return@launch
        }

        val currentState = uiState.value
        val activeTab = currentState.tabs.firstOrNull { it.isActiveTab == 1 }
        val chosenSite = preferredProviderId?.let { pid ->
            currentState.sportsbooks.firstOrNull { it.providerId.equals(pid, true) }
        } ?: activeTab?.let { tab ->
            currentState.sportsbooks.firstOrNull { it.providerId == tab.providerId }
        } ?: currentState.sportsbooks.firstOrNull()
        val strategy = target.strategyId?.let { sid ->
            currentState.strategies.firstOrNull { it.id == sid }
        } ?: currentState.strategies.firstOrNull() ?: return@launch

        val now = System.currentTimeMillis()
        val providerId = chosenSite?.providerId ?: "FOOTBALL_COM"
        val normalizedPreferredGame = preferredGameId
            ?.trim()
            ?.takeIf { it.isNotBlank() && !it.equals("LOBBY", ignoreCase = true) }
            ?.let { ProviderPlaybookRegistry.normalizeGameId(it) }
        val resolvedGameId = normalizedPreferredGame ?: "LOBBY"
        val resolvedTitle = if (normalizedPreferredGame != null) {
            ProviderPlaybookRegistry.resolveDisplayName(normalizedPreferredGame)
        } else {
            "${chosenSite?.displayName ?: "Sportsbook"} Lobby"
        }

        val existingProviderTab = currentState.tabs.firstOrNull { it.providerId == providerId }
        val tabId = if (existingProviderTab != null) {
            if (normalizedPreferredGame != null) {
                db.workspaceDao().upsertTab(
                    existingProviderTab.copy(
                        gameId = resolvedGameId,
                        title = resolvedTitle,
                        updatedAt = now
                    )
                )
            }
            existingProviderTab.tabId
        } else {
            val newTabId = "tab_${UUID.randomUUID().toString().take(8)}"
            db.workspaceDao().upsertTab(
                BrowserTabEntity(
                    tabId = newTabId,
                    providerId = providerId,
                    gameId = resolvedGameId,
                    title = resolvedTitle,
                    currentUrl = chosenSite?.baseUrl ?: "https://www.football.com/ng/games",
                    iframeUrl = null,
                    sortOrder = currentState.tabs.size,
                    isActiveTab = 1,
                    executionMode = "PAPER",
                    updatedAt = now
                )
            )
            newTabId
        }
        db.workspaceDao().setActiveTab(tabId)
        if (normalizedPreferredGame != null) {
            engine.pinTabGame(tabId, normalizedPreferredGame)
        } else {
            engine.clearTabGamePin(tabId)
        }

        val existingRuntime = db.workspaceDao().getRuntimeState(tabId)
        val nextRuntime = existingRuntime?.copy(
            gameId = if (normalizedPreferredGame != null) resolvedGameId else existingRuntime.gameId,
            strategyId = strategy.id,
            currentStep = 1,
            currentStake = MoneyMath.clampStake(strategy.baseStake),
            updatedAt = now
        ) ?: BotRuntimeStateEntity(
            tabId = tabId,
            providerId = providerId,
            gameId = existingProviderTab?.gameId?.takeIf { normalizedPreferredGame == null } ?: resolvedGameId,
            strategyId = strategy.id,
            targetSplitId = null,
            currentStep = 1,
            currentStake = MoneyMath.clampStake(strategy.baseStake),
            triggerStreakCount = 0,
            cooldownRemaining = 0,
            recentMultipliersJson = "[]",
            sessionProfit = MoneyMath.ZERO,
            sessionMaxDrawdown = MoneyMath.ZERO,
            deepestStepReached = 0,
            isRunning = 0,
            needsResumeConfirmation = 0,
            lastKnownBalance = MoneyMath.ZERO,
            updatedAt = now
        )
        db.workspaceDao().upsertRuntimeState(nextRuntime)
        _selectedTargetByTab.value = _selectedTargetByTab.value + (tabId to target.id)

        val targetTitle = target.title.ifBlank { "${target.timeframe} Target" }
        engine.onStrategyAssigned(tabId, "Linked '$targetTitle' • ${strategy.name}")
        _syncFeedback.value = "Launched '$targetTitle' with ${strategy.name}"
        onReady()
    }

    fun exportLedgerToUri(uri: Uri) = viewModelScope.launch(Dispatchers.IO) {
        val rows = db.ledgerDao().getAllLedgerSnapshot()
        val result = LedgerExporter.exportToCsv(app, uri, rows)
        _syncFeedback.value = result.fold(
            onSuccess = { count -> "Exported $count ledger row(s) to CSV (WAT)" },
            onFailure = { err -> "CSV export failed: ${err.message ?: "Unable to write file"}" }
        )
    }

    fun buildLedgerCsv(): String {
        return LedgerExporter.buildCsvString(uiState.value.ledger)
    }

    // --- Phase 6D: Multi-User JWT Auth, Cloud CSV Backup, Vision Navigator & AI Agent Console ---

    fun signIn(identifier: String, password: String, customBaseUrl: String?) = viewModelScope.launch {
        _loginLoading.value = true
        _loginError.value = null
        if (!customBaseUrl.isNullOrBlank()) {
            val currentKey = uiState.value.preferences.provisioningKey
            container.preferencesRepository.setCloudConfig(customBaseUrl, currentKey)
        }
        when (val outcome = container.cloudRepository.login(identifier, password)) {
            is LoginOutcome.Success -> {
                _loginLoading.value = false
                _loginError.value = null
                container.realtimeManager.connectIfAuthenticated()
                container.cloudRepository.fetchAgentQuota().onSuccess { _agentQuota.value = it }
                CloudSyncWorker.enqueueImmediate(app)
                _syncFeedback.value = "Welcome back, ${outcome.session.username}"
            }
            is LoginOutcome.DeviceLimitBlocked -> {
                _loginLoading.value = false
                _loginError.value = outcome.detail
            }
            is LoginOutcome.SubscriptionRequired -> {
                _loginLoading.value = false
                _loginError.value = outcome.detail
            }
            is LoginOutcome.InvalidCredentials -> {
                _loginLoading.value = false
                _loginError.value = outcome.detail
            }
            is LoginOutcome.NetworkError -> {
                _loginLoading.value = false
                _loginError.value = outcome.detail
            }
        }
    }

    fun register(
        username: String,
        email: String,
        password: String,
        phoneNumber: String
    ) = viewModelScope.launch {
        _loginLoading.value = true
        _loginError.value = null
        when (val outcome = container.cloudRepository.register(username, email, password, phoneNumber)) {
            is LoginOutcome.Success -> {
                _loginLoading.value = false
                _loginError.value = null
                container.realtimeManager.connectIfAuthenticated()
                container.cloudRepository.fetchAgentQuota().onSuccess { _agentQuota.value = it }
                CloudSyncWorker.enqueueImmediate(app)
                _syncFeedback.value = "Account created! Welcome, ${outcome.session.username}"
            }
            is LoginOutcome.DeviceLimitBlocked -> {
                _loginLoading.value = false
                _loginError.value = outcome.detail
            }
            is LoginOutcome.SubscriptionRequired -> {
                _loginLoading.value = false
                _loginError.value = outcome.detail
            }
            is LoginOutcome.InvalidCredentials -> {
                _loginLoading.value = false
                _loginError.value = outcome.detail
            }
            is LoginOutcome.NetworkError -> {
                _loginLoading.value = false
                _loginError.value = outcome.detail
            }
        }
    }

    fun clearAuthError() {
        _loginError.value = null
    }

    fun clearDeviceLimitState() {
        container.tokenVault.clearSession()
        _loginError.value = null
    }

    fun signOut() = viewModelScope.launch {
        pauseAllBots()
        container.realtimeManager.disconnect()
        container.tokenVault.clearSession()
        _pendingSaveLogin.value = null
        _showSavedLoginsPicker.value = false
        _agentFeed.value = emptyList()
        _agentQuota.value = null
        _syncFeedback.value = "Signed out of TerBet Cloud"
    }

    fun setAutonomyMode(mode: AutonomyMode) = viewModelScope.launch {
        container.preferencesRepository.setAutonomyMode(mode.name)
        _syncFeedback.value = "Autonomy Mode set to ${mode.name.replace("_", " ")}"
    }

    fun backupCsvToCloud() = viewModelScope.launch {
        if (_uploadingCloudCsv.value) return@launch
        _uploadingCloudCsv.value = true
        val csvContent = withContext(Dispatchers.IO) {
            LedgerExporter.buildCsvString(db.ledgerDao().getAllLedgerSnapshot())
        }
        val filename = LedgerExporter.suggestedFilename("csv")
        val result = container.cloudRepository.uploadPrivateFile(
            filename = filename,
            mimeType = "text/csv",
            category = "CSV_EXPORT",
            bytes = csvContent.toByteArray(Charsets.UTF_8)
        )
        _uploadingCloudCsv.value = false
        _syncFeedback.value = result.fold(
            onSuccess = { dto -> "Backed up ${dto.originalFilename} to TerBet Cloud Vault" },
            onFailure = { err -> "Cloud backup failed: ${err.message ?: "Unable to upload"}" }
        )
    }

    fun toggleCrashGameSelection(gameIdOrName: String) = viewModelScope.launch {
        val updated = container.preferencesRepository.toggleCrashGameSelection(gameIdOrName)
        val label = ProviderPlaybookRegistry.resolveDisplayName(gameIdOrName)
        val enabled = ProviderPlaybookRegistry.normalizeGameId(gameIdOrName) in updated
        _syncFeedback.value = if (enabled) {
            "Added $label to bot crash roster (${updated.size} active)"
        } else {
            "Removed $label from bot crash roster (${updated.size} active)"
        }
    }

    fun setSelectedCrashGames(gameIds: List<String>) = viewModelScope.launch {
        container.preferencesRepository.setSelectedCrashGames(gameIds)
        _syncFeedback.value = "Updated bot crash roster (${gameIds.distinct().size.coerceAtLeast(1)} games)"
    }

    fun toggleAutoUiTargetPanel(panel: Int) = viewModelScope.launch {
        val updated = container.preferencesRepository.toggleAutoUiTargetPanel(panel)
        val summary = updated.joinToString(", ") { "Panel $it" }
        _syncFeedback.value = "Auto UI Setup targets: $summary"
    }

    fun clearBrowserCache() {
        container.geckoRuntimeProvider.clearBrowserCache { ok ->
            _syncFeedback.value = if (ok) {
                "Browser cache cleared (logins preserved)"
            } else {
                "Could not clear browser cache — try reloading"
            }
        }
    }

    fun setAutoSwitchToActiveGameEnabled(enabled: Boolean) = viewModelScope.launch {
        container.preferencesRepository.setAutoSwitchToActiveGameEnabled(enabled)
        _syncFeedback.value = if (enabled) {
            "Auto-switch to active game enabled"
        } else {
            "Auto-switch to active game disabled"
        }
    }

    fun setAutoSwitchIdleSeconds(seconds: Int) = viewModelScope.launch {
        container.preferencesRepository.setAutoSwitchIdleSeconds(seconds)
        _syncFeedback.value = "Auto-switch idle timer set to ${seconds}s"
    }

    fun setAutoSwitchTargetTabId(tabId: String) = viewModelScope.launch {
        container.preferencesRepository.setAutoSwitchTargetTabId(tabId)
        val label = uiState.value.tabs.firstOrNull { it.tabId == tabId }?.title ?: "Active game"
        _syncFeedback.value = "Auto-switch target set to $label"
    }

    fun setProviderNavOrder(providerId: String, strategies: List<LobbyNavStrategy>) = viewModelScope.launch {
        container.preferencesRepository.setProviderNavOrder(providerId, strategies)
        val preview = strategies.joinToString(" → ") { it.shortLabel }
        _syncFeedback.value = "Saved navigation order for $providerId: $preview"
    }

    fun resetProviderNavOrder(providerId: String) = viewModelScope.launch {
        container.preferencesRepository.resetProviderNavOrder(providerId)
        _syncFeedback.value = "Restored default navigation order for $providerId"
    }

    fun launchHybridVisionForActiveTab(overrideGameId: String? = null) = viewModelScope.launch {
        val activeTab = uiState.value.tabs.firstOrNull { it.isActiveTab == 1 }
            ?: uiState.value.tabs.firstOrNull() ?: return@launch
        val prefsSnapshot = container.preferencesRepository.getSnapshot()
        val preferredRoster = prefsSnapshot.selectedCrashGames
        val navOverrides = prefsSnapshot.providerNavOrderOverrides
        val targetGameId = overrideGameId?.takeIf { it.isNotBlank() } ?: activeTab.gameId
        val liveUrl = uiState.value.tabNavigation[activeTab.tabId]?.currentUrl?.takeIf { it.isNotBlank() }
            ?: activeTab.currentUrl
        val result = container.hybridLobbyNavigator.navigateToGame(
            tabId = activeTab.tabId,
            providerId = activeTab.providerId,
            gameId = targetGameId,
            lobbyUrl = liveUrl,
            preferredCrashGames = preferredRoster,
            customNavOrderOverrides = navOverrides
        )
        when (result) {
            is VisionNavResult.Success -> {
                val chosenTitle = result.selectedGameName?.takeIf { it.isNotBlank() } ?: activeTab.title
                if (!result.selectedGameName.isNullOrBlank()) {
                    val normalizedGameId = HybridLobbyNavigator.normalizeGameId(result.selectedGameName)
                    withContext(Dispatchers.IO) {
                        db.workspaceDao().upsertTab(
                            activeTab.copy(
                                gameId = normalizedGameId,
                                title = chosenTitle,
                                iframeUrl = result.iframeUrl ?: activeTab.iframeUrl,
                                updatedAt = System.currentTimeMillis()
                            )
                        )
                    }
                }
                _syncFeedback.value = if (result.usedVision) {
                    "Gemini Vision entered $chosenTitle and saved $0 shortcut"
                } else {
                    "Opened $chosenTitle via calibrated navigation"
                }
            }
            is VisionNavResult.NeedsUserIntervention -> {
                _syncFeedback.value = "Action Required (${result.blocker}): ${result.reason}"
            }
            is VisionNavResult.Failed -> {
                _syncFeedback.value = result.reason
            }
        }
    }

    fun testCalibratedSearchFlow(
        providerId: String,
        targetGameId: String,
        lobbyUrl: String
    ) = viewModelScope.launch {
        val activeTab = uiState.value.tabs.firstOrNull { it.isActiveTab == 1 }
            ?: uiState.value.tabs.firstOrNull()
        if (activeTab == null) {
            _syncFeedback.value = "Open Football.com in the Browser first to test search"
            return@launch
        }
        val queryLabel = ProviderPlaybookRegistry.resolveExactSearchQuery(targetGameId)
        _syncFeedback.value = "Testing calibrated Search for \"$queryLabel\"..."
        val outcome = container.hybridLobbyNavigator.testCalibratedSearchFlow(
            tabId = activeTab.tabId,
            providerId = providerId,
            targetGameId = targetGameId,
            lobbyUrl = lobbyUrl
        )
        _calibrationTestFeedback.value = CalibrationTestFeedback(
            targetKey = ProviderPlaybookRegistry.ANCHOR_SEARCH_FIRST_RESULT,
            passed = outcome.succeeded,
            detail = outcome.detail
        )
        _syncFeedback.value = outcome.detail
    }

    fun inspectSpatialPoint(xNorm: Int, yNorm: Int, targetKey: String) {
        val activeTab = uiState.value.tabs.firstOrNull { it.isActiveTab == 1 }
            ?: uiState.value.tabs.firstOrNull() ?: return
        val normalized = HybridLobbyNavigator.normalizeGameId(targetKey)
        if (_lastInspectedSpatialHint.value?.targetKey != normalized) {
            _lastInspectedSpatialHint.value = null
        }
        container.geckoBridgeManager.sendCommand(
            GameCommand(
                tabId = activeTab.tabId,
                command = "INSPECT_POINT",
                xNorm = xNorm.coerceIn(0, 1000),
                yNorm = yNorm.coerceIn(0, 1000),
                calibrationTarget = normalized
            )
        )
    }

    fun saveSpatialCalibration(
        providerId: String,
        targetKey: String,
        lobbyUrl: String,
        xNorm: Int,
        yNorm: Int,
        cssSelector: String = "",
        textMatch: String = ""
    ) = viewModelScope.launch(Dispatchers.IO) {
        val normalized = HybridLobbyNavigator.normalizeGameId(targetKey)
        val clampedX = xNorm.coerceIn(0, 1000)
        val clampedY = yNorm.coerceIn(0, 1000)
        val hint = _lastInspectedSpatialHint.value?.takeIf {
            it.targetKey == normalized &&
                kotlin.math.abs(it.xNorm - clampedX) <= 15 &&
                kotlin.math.abs(it.yNorm - clampedY) <= 15
        }
        val resolvedCss = cssSelector.ifBlank { hint?.cssSelector.orEmpty() }
        val resolvedText = textMatch.ifBlank { hint?.textMatch.orEmpty() }
        val safeUrl = lobbyUrl.takeIf { it.isNotBlank() } ?: "https://www.football.com/ng/games"

        container.hybridLobbyNavigator.saveCalibratedTarget(
            providerId = providerId,
            targetKey = normalized,
            lobbyUrl = safeUrl,
            cssSelector = resolvedCss,
            textMatch = resolvedText,
            xNorm = clampedX,
            yNorm = clampedY
        )
        val label = if (GameUiControlRegistry.isGameControlAnchorKey(normalized)) {
            GameUiControlRegistry.displayLabelForAnchorKey(normalized)
        } else {
            HybridLobbyNavigator.prettyGameTitle(normalized)
        }
        val detail = "Saved at ($clampedX, $clampedY)" +
            resolvedText.takeIf { it.isNotBlank() }?.let { " • \"$it\"" }.orEmpty()
        _calibrationTestFeedback.value = CalibrationTestFeedback(
            targetKey = normalized,
            passed = true,
            detail = detail
        )
        _syncFeedback.value = "Saved $label ($clampedX, $clampedY)"
    }

    fun testSpatialTap(xNorm: Int, yNorm: Int, targetKey: String) = viewModelScope.launch {
        val normalized = HybridLobbyNavigator.normalizeGameId(targetKey)
        val clampedX = xNorm.coerceIn(0, 1000)
        val clampedY = yNorm.coerceIn(0, 1000)
        val label = if (GameUiControlRegistry.isGameControlAnchorKey(normalized)) {
            GameUiControlRegistry.displayLabelForAnchorKey(normalized)
        } else {
            HybridLobbyNavigator.prettyGameTitle(normalized)
        }
        val tapped = container.geckoFrameCapturer.dispatchNativeTap(clampedX, clampedY)
        val detail = if (tapped) {
            "Test tap sent on $label at ($clampedX, $clampedY)"
        } else {
            "Browser viewport not ready — keep the webpage visible and retry"
        }
        _calibrationTestFeedback.value = CalibrationTestFeedback(
            targetKey = normalized,
            passed = tapped,
            detail = detail
        )
        _syncFeedback.value = detail
    }

    fun deleteCalibratedTarget(providerId: String, targetKey: String) = viewModelScope.launch(Dispatchers.IO) {
        val normalized = HybridLobbyNavigator.normalizeGameId(targetKey)
        db.domFingerprintDao().delete(providerId, normalized)
        if (_calibrationTestFeedback.value?.targetKey == normalized) {
            _calibrationTestFeedback.value = null
        }
        if (_lastInspectedSpatialHint.value?.targetKey == normalized) {
            _lastInspectedSpatialHint.value = null
        }
        val label = if (GameUiControlRegistry.isGameControlAnchorKey(normalized)) {
            GameUiControlRegistry.displayLabelForAnchorKey(normalized)
        } else {
            HybridLobbyNavigator.prettyGameTitle(normalized)
        }
        _syncFeedback.value = "Cleared calibration for $label"
    }

    fun clearAllCalibrationsForProvider(providerId: String) = viewModelScope.launch(Dispatchers.IO) {
        db.domFingerprintDao().deleteAllForProvider(providerId)
        _calibrationTestFeedback.value = null
        _lastInspectedSpatialHint.value = null
        _syncFeedback.value = "Cleared all saved calibration spots for $providerId"
    }

    fun clearCalibrationTestFeedback() {
        _calibrationTestFeedback.value = null
    }

    fun dismissVisionBanner() {
        container.hybridLobbyNavigator.dismissBanner()
    }

    fun sendAgentMessage(rawPrompt: String) = viewModelScope.launch {
        val prompt = rawPrompt.trim()
        if (prompt.isEmpty() || _agentSending.value) return@launch

        _agentFeed.update {
            it + AgentFeedItem.UserMessage(
                id = "usr_${UUID.randomUUID().toString().take(8)}",
                text = prompt
            )
        }
        _agentSending.value = true

        val stateSnapshot = uiState.value
        val autonomyMode = AutonomyMode.fromRaw(stateSnapshot.preferences.autonomyMode)
        val activeTabId = stateSnapshot.tabs.firstOrNull { it.isActiveTab == 1 }?.tabId
            ?: stateSnapshot.tabs.firstOrNull()?.tabId

        val clientStrategies = stateSnapshot.strategies.map { s ->
            ClientStrategyContextDto(
                id = s.id,
                name = s.name,
                type = s.type.name,
                baseStakeNgn = s.baseStake.toDouble(),
                targetOdds = s.targetOdds.toDouble(),
                waitBelowOdds = s.waitBelowOdds.toDouble(),
                consecutiveRounds = s.consecutiveRounds,
                lossCooldownRounds = s.lossCooldownRounds,
                maxSteps = s.maxSteps,
                lossMultiplier = s.lossMultiplier.toDouble(),
                takeProfitNgn = s.takeProfit.toDouble(),
                stopLossNgn = s.stopLoss.toDouble()
            )
        }

        val clientTabs = stateSnapshot.tabs.map { tab ->
            val rt = stateSnapshot.runtimeStates.firstOrNull { it.tabId == tab.tabId }
            val tel = stateSnapshot.tabTelemetry[tab.tabId]
            val snap = stateSnapshot.engineSnapshots[tab.tabId]
            val realBal = tel?.realWalletBalance?.takeIf { it > MoneyMath.ZERO }
                ?: rt?.lastKnownBalance?.takeIf { it > MoneyMath.ZERO }
                ?: (if (tab.executionMode.equals("REAL", ignoreCase = true)) {
                    snap?.activeBalance?.takeIf { it > MoneyMath.ZERO }
                } else {
                    null
                })
                ?: MoneyMath.ZERO
            val activeBal = when {
                realBal > MoneyMath.ZERO && tab.executionMode.equals("REAL", ignoreCase = true) -> realBal
                snap?.activeBalance != null && snap.activeBalance > MoneyMath.ZERO -> snap.activeBalance
                tel?.liveBalance != null && tel.liveBalance > MoneyMath.ZERO -> tel.liveBalance
                realBal > MoneyMath.ZERO -> realBal
                else -> MoneyMath.ZERO
            }
            ClientTabContextDto(
                tabId = tab.tabId,
                providerId = tab.providerId,
                gameId = tab.gameId,
                title = tab.title,
                currentUrl = stateSnapshot.tabNavigation[tab.tabId]?.currentUrl?.ifBlank { tab.currentUrl } ?: tab.currentUrl,
                isActive = tab.isActiveTab == 1,
                isRunning = rt?.isRunning == 1,
                iframeConnected = tel?.iframeConnected == true,
                executionMode = tab.executionMode,
                liveBalanceNgn = activeBal.toDouble(),
                realWalletBalanceNgn = realBal.toDouble(),
                isLoggedIn = realBal > MoneyMath.ZERO,
                assignedStrategyId = rt?.strategyId.orEmpty()
            )
        }

        val clientTargets = stateSnapshot.targets.map { t ->
            ClientTargetContextDto(
                id = t.id,
                title = t.title,
                timeframe = t.timeframe.name,
                targetAmountNgn = t.targetAmount.toDouble(),
                currentAmountNgn = t.currentAmount.toDouble(),
                globalStopLossNgn = t.globalStopLoss.toDouble(),
                strategyId = t.strategyId
            )
        }

        // Prioritize Football.com as the primary supported provider
        val orderedProviders = stateSnapshot.sportsbooks
            .sortedBy { if (it.providerId.equals("FOOTBALL_COM", ignoreCase = true)) 0 else 1 }
            .map { site ->
                ClientProviderContextDto(
                    providerId = site.providerId,
                    displayName = site.displayName,
                    baseUrl = site.baseUrl
                )
            }
            .ifEmpty {
                listOf(
                    ClientProviderContextDto(
                        providerId = "FOOTBALL_COM",
                        displayName = "Football.com",
                        baseUrl = "https://www.football.com/ng/games"
                    )
                )
            }

        val walletBalances = clientTabs
            .groupBy { it.providerId }
            .mapValues { (_, tabsForProvider) ->
                tabsForProvider.maxOfOrNull { it.realWalletBalanceNgn } ?: 0.0
            }

        val selectedGamesNote = stateSnapshot.preferences.selectedCrashGames
            .map { ProviderPlaybookRegistry.resolveExactSearchQuery(it) }
            .joinToString(", ")
        val enrichedPrompt = if (selectedGamesNote.isNotBlank()) {
            "$prompt\n[User Preferred Football.com Crash Games: $selectedGamesNote]"
        } else {
            prompt
        }

        val chatResult = container.cloudRepository.requestAgentChat(
            AgentChatRequestDto(
                message = enrichedPrompt,
                tabId = activeTabId,
                autonomyMode = autonomyMode.name,
                clientStrategies = clientStrategies,
                clientTabs = clientTabs,
                clientTargets = clientTargets,
                availableProviders = orderedProviders,
                walletBalances = walletBalances,
                clientOrchestratorConfig = container.cloudRepository.encodeOrchestratorConfigDto(
                    stateSnapshot.orchestratorConfig.toEntity()
                )
            )
        )
        _agentSending.value = false
        chatResult.fold(
            onSuccess = { resp ->
                resp.quota?.let { _agentQuota.value = it }
                val executableSteps = resp.executionPlan.filterNot {
                    it.command.equals("HOLD", ignoreCase = true)
                }
                val actionBadge = when {
                    executableSteps.isNotEmpty() -> "${executableSteps.size} ACTIONS"
                    else -> resp.suggestedAction?.command?.takeIf { c -> !c.equals("HOLD", ignoreCase = true) }
                }
                _agentFeed.update {
                    it + AgentFeedItem.AgentMessage(
                        id = "rep_${UUID.randomUUID().toString().take(8)}",
                        text = resp.reply,
                        modelUsed = resp.modelUsed,
                        actionBadge = actionBadge
                    )
                }

                if (resp.requiresCopilotConfirmation || resp.ceilingViolations.isNotEmpty()) {
                    val orchCfg = stateSnapshot.orchestratorConfig.toEntity()
                    val proposedMaxSteps = executableSteps.mapNotNull { it.maxSteps }.maxOrNull()
                    val proposedBaseStake = executableSteps.mapNotNull { it.baseStakeNgn?.let { v -> MoneyMath.ngn(v) } }.maxOrNull()
                    val proposedAcctSl = executableSteps.mapNotNull { it.accountDailyStopLossNgn?.let { v -> MoneyMath.ngn(v) } }.maxOrNull()
                    val proposedFleetSl = executableSteps.mapNotNull { it.fleetDailyStopLossNgn?.let { v -> MoneyMath.ngn(v) } }.maxOrNull()
                    val detectedProposal = container.localHardRiskValidator.checkOrchestratorCeilings(
                        config = orchCfg,
                        proposedMaxSteps = proposedMaxSteps,
                        proposedBaseStake = proposedBaseStake,
                        proposedAccountStopLoss = proposedAcctSl,
                        proposedFleetStopLoss = proposedFleetSl,
                        proposalSummary = resp.reply.take(180)
                    ) ?: CeilingOverrideProposal(
                        proposalId = "cop_${System.currentTimeMillis()}",
                        title = "Co-Pilot Risk Ceiling Approval",
                        summary = resp.ceilingViolations.joinToString(" • ").ifBlank { resp.reply.take(180) },
                        violations = resp.ceilingViolations.mapIndexed { idx, label ->
                            CeilingViolationItem(
                                field = "ceiling_$idx",
                                label = label,
                                currentCeiling = orchCfg.maxBaseStake,
                                proposedValue = proposedBaseStake ?: orchCfg.maxBaseStake
                            )
                        },
                        proposedMaxSteps = proposedMaxSteps,
                        proposedMaxBaseStake = proposedBaseStake,
                        proposedAccountStopLoss = proposedAcctSl,
                        proposedFleetStopLoss = proposedFleetSl
                    )
                    _pendingCeilingProposal.value = detectedProposal
                }

                if (executableSteps.isNotEmpty()) {
                    val cardId = "msn_${UUID.randomUUID().toString().take(8)}"
                    val missionId = "exec_${UUID.randomUUID().toString().take(8)}"
                    val missionTitle = prompt.take(48)
                    val autoExecute = autonomyMode == AutonomyMode.FULL_AUTOPILOT
                    _agentFeed.update {
                        it + AgentFeedItem.AutonomousMissionCard(
                            id = cardId,
                            missionId = missionId,
                            title = missionTitle,
                            steps = executableSteps,
                            modelUsed = resp.modelUsed,
                            wasAdjustedByRisk = resp.wasAdjustedByRiskPolicy,
                            riskAdjustmentReason = resp.riskAdjustmentReason,
                            status = if (autoExecute) ProposalDecisionStatus.APPROVED else ProposalDecisionStatus.PENDING
                        )
                    }
                    if (autoExecute) {
                        autonomousMissionExecutor.launchMission(
                            scope = viewModelScope,
                            missionId = missionId,
                            title = missionTitle,
                            steps = executableSteps,
                            autonomyMode = autonomyMode,
                            martingaleSwitchPolicy = stateSnapshot.preferences.martingaleSwitchPolicy,
                            initialActiveTabId = activeTabId
                        )
                    }
                } else {
                    val suggested = resp.suggestedAction
                    if (suggested != null && !suggested.command.equals("HOLD", ignoreCase = true)) {
                        handleSuggestedChatAction(suggested, resp.modelUsed, autonomyMode)
                    }
                }
            },
            onFailure = { err ->
                _agentFeed.update {
                    it + AgentFeedItem.AgentMessage(
                        id = "err_${UUID.randomUUID().toString().take(8)}",
                        text = err.message ?: "Unable to reach TerBet AI Agent",
                        isError = true
                    )
                }
            }
        )
    }

    fun approveAutonomousMission(cardId: String) = viewModelScope.launch {
        val card = _agentFeed.value.filterIsInstance<AgentFeedItem.AutonomousMissionCard>()
            .firstOrNull { it.id == cardId && it.status == ProposalDecisionStatus.PENDING } ?: return@launch
        val stateSnapshot = uiState.value
        val activeTabId = stateSnapshot.tabs.firstOrNull { it.isActiveTab == 1 }?.tabId
            ?: stateSnapshot.tabs.firstOrNull()?.tabId
        _agentFeed.update { list ->
            list.map { item ->
                if (item is AgentFeedItem.AutonomousMissionCard && item.id == cardId) {
                    item.copy(status = ProposalDecisionStatus.APPROVED)
                } else {
                    item
                }
            }
        }
        autonomousMissionExecutor.launchMission(
            scope = viewModelScope,
            missionId = card.missionId,
            title = card.title,
            steps = card.steps,
            autonomyMode = AutonomyMode.fromRaw(stateSnapshot.preferences.autonomyMode),
            martingaleSwitchPolicy = stateSnapshot.preferences.martingaleSwitchPolicy,
            initialActiveTabId = activeTabId
        )
    }

    fun rejectAutonomousMission(cardId: String) {
        _agentFeed.update { list ->
            list.map { item ->
                if (item is AgentFeedItem.AutonomousMissionCard && item.id == cardId) {
                    item.copy(status = ProposalDecisionStatus.REJECTED)
                } else {
                    item
                }
            }
        }
    }

    fun resumeAutonomousMission() {
        autonomousMissionExecutor.resumePausedMission(viewModelScope)
    }

    fun cancelAutonomousMission() {
        autonomousMissionExecutor.cancelMission()
    }

    fun dismissMissionBanner() {
        autonomousMissionExecutor.dismissMissionBanner()
    }

    private suspend fun handleSuggestedChatAction(
        action: com.terbet.core.network.MidGameActionDto,
        modelUsed: String,
        autonomyMode: AutonomyMode
    ) {
        val fromTabId = action.fromTabId ?: action.tabId
        val fromRt = fromTabId?.let { db.workspaceDao().getRuntimeState(it) }
        val fromPending = fromTabId?.let { db.workspaceDao().getPendingBetsForTab(it).isNotEmpty() } ?: false

        when (
            val verdict = container.localHardRiskValidator.validate(
                action = action,
                context = LocalRiskValidationContext(
                    autonomyMode = autonomyMode,
                    martingaleSwitchPolicy = uiState.value.preferences.martingaleSwitchPolicy,
                    fromTabHasInFlightBet = fromPending,
                    fromTabCurrentStep = fromRt?.currentStep ?: 1,
                    knownOpenTabIds = uiState.value.tabs.map { it.tabId }.toSet()
                )
            )
        ) {
            is LocalRiskVerdict.Rejected -> {
                _agentFeed.update {
                    it + AgentFeedItem.AgentMessage(
                        id = "blk_${UUID.randomUUID().toString().take(8)}",
                        text = verdict.reason,
                        actionBadge = "BLOCKED",
                        isError = true
                    )
                }
            }
            is LocalRiskVerdict.RequireUserApproval -> {
                _agentFeed.update {
                    it + AgentFeedItem.CoPilotActionCard(
                        id = "cop_${UUID.randomUUID().toString().take(8)}",
                        action = verdict.sanitizedAction,
                        modelUsed = modelUsed,
                        gateReason = verdict.reason
                    )
                }
            }
            is LocalRiskVerdict.ExecuteAuto -> {
                engine.executeValidatedMidGameAction(verdict.sanitizedAction)
            }
        }
    }

    fun approveTargetPlanProposal(cardId: String) = viewModelScope.launch {
        val card = _agentFeed.value.filterIsInstance<AgentFeedItem.TargetPlanCard>()
            .firstOrNull { it.id == cardId && it.status == ProposalDecisionStatus.PENDING } ?: return@launch
        applyTargetPlanProposalToRoom(card.proposal)
        _agentFeed.update { list ->
            list.map { item ->
                if (item is AgentFeedItem.TargetPlanCard && item.id == cardId) {
                    item.copy(status = ProposalDecisionStatus.APPROVED)
                } else {
                    item
                }
            }
        }
    }

    fun rejectTargetPlanProposal(cardId: String) {
        _agentFeed.update { list ->
            list.map { item ->
                if (item is AgentFeedItem.TargetPlanCard && item.id == cardId) {
                    item.copy(status = ProposalDecisionStatus.REJECTED)
                } else {
                    item
                }
            }
        }
    }

    fun approveCoPilotAction(cardId: String) = viewModelScope.launch {
        val card = _agentFeed.value.filterIsInstance<AgentFeedItem.CoPilotActionCard>()
            .firstOrNull { it.id == cardId && it.status == ProposalDecisionStatus.PENDING } ?: return@launch
        engine.executeValidatedMidGameAction(card.action)
        _agentFeed.update { list ->
            list.map { item ->
                if (item is AgentFeedItem.CoPilotActionCard && item.id == cardId) {
                    item.copy(status = ProposalDecisionStatus.APPROVED)
                } else {
                    item
                }
            }
        }
        _syncFeedback.value = "Executed ${card.action.command}"
    }

    fun dismissCoPilotAction(cardId: String) {
        _agentFeed.update { list ->
            list.map { item ->
                if (item is AgentFeedItem.CoPilotActionCard && item.id == cardId) {
                    item.copy(status = ProposalDecisionStatus.REJECTED)
                } else {
                    item
                }
            }
        }
    }

    private suspend fun applyTargetPlanProposalToRoom(proposal: com.terbet.core.network.TargetPlanProposalDto) {
        val splitInputs = proposal.splits.map { sp ->
            SplitAllocationInput(
                providerId = sp.providerId,
                gameId = sp.gameId,
                allocatedAmount = MoneyMath.ngn(sp.allocatedAmountNgn),
                strategyId = sp.strategyId
            )
        }
        val timeframe = when {
            proposal.days <= 1 -> TargetTimeframe.DAILY
            proposal.days <= 7 -> TargetTimeframe.WEEKLY
            else -> TargetTimeframe.MONTHLY
        }
        container.targetPortfolioManager.createTargetWithSplits(
            timeframe = timeframe,
            targetAmount = MoneyMath.ngn(proposal.dailyTargetNgn),
            globalStopLoss = MoneyMath.ngn(proposal.recommendedDailyStopLossNgn),
            splits = splitInputs,
            title = "AI Plan (${MoneyMath.formatCompactNaira(MoneyMath.ngn(proposal.totalTargetNgn))})",
            strategyId = proposal.splits.firstOrNull()?.strategyId,
            archivePrevious = false
        )
        CloudSyncWorker.enqueueImmediate(app)
        _syncFeedback.value = "AI Target Plan applied (${splitInputs.size} game split(s))"
    }

    private fun looksLikeGoalPlanPrompt(prompt: String): Boolean {
        val lower = prompt.lowercase()
        val hasMoneyOrDay = lower.contains("₦") || lower.contains("ngn") || lower.contains("naira") ||
            lower.contains("day") || lower.contains("week") || lower.contains("target") || lower.contains("make ")
        return hasMoneyOrDay && (lower.contains("make") || lower.contains("plan") || lower.contains("target") || lower.contains("goal") || lower.contains("days"))
    }

    // --- Cloud Sync Configuration & Restore ---
    fun saveCloudSettings(baseUrl: String, provisioningKey: String) = viewModelScope.launch {
        container.preferencesRepository.setCloudConfig(baseUrl, provisioningKey)
        _syncFeedback.value = "Saved /terbet-api/v1/ server configuration"
    }

    fun triggerManualCloudSync() = viewModelScope.launch {
        _syncFeedback.value = "Syncing with TerBet Control Plane..."
        when (val result = container.cloudRepository.runFullSyncCycle()) {
            is CloudSyncOutcome.Success -> {
                val otaNote = result.updatedSelectorVersion?.let { " • OTA $it verified" }.orEmpty()
                if (result.updatedSelectorVersion != null) {
                    uiState.value.tabs.forEach { tab -> engine.pushActiveOtaSelectorsToTab(tab.tabId) }
                }
                _syncFeedback.value = "Synced ${result.syncedStrategies} strategies, ${result.syncedTargets} targets, ${result.syncedLedgerRows} ledger rows$otaNote"
            }
            is CloudSyncOutcome.Skipped -> _syncFeedback.value = result.reason
            is CloudSyncOutcome.Failed -> _syncFeedback.value = "Sync failed: ${result.reason}"
        }
    }

    fun triggerCloudRestore() = viewModelScope.launch {
        _syncFeedback.value = "Restoring strategies & targets from TerBet Cloud..."
        when (val result = container.cloudRepository.restoreFromCloud()) {
            is CloudRestoreOutcome.Success -> {
                _syncFeedback.value = "Restored ${result.restoredStrategies} strategies & ${result.restoredTargets} targets (${result.cloudLedgerCount} cloud ledger rows archived)"
            }
            is CloudRestoreOutcome.Skipped -> _syncFeedback.value = result.reason
            is CloudRestoreOutcome.Failed -> _syncFeedback.value = "Cloud restore failed: ${result.reason}"
        }
    }

    // --- Phase 5 Autopilot Orchestrator & Self-Hosted APK Updater ---

    fun runAutopilotEvaluationNow() = viewModelScope.launch(Dispatchers.IO) {
        val state = uiState.value
        val activeTab = state.tabs.firstOrNull { it.isActiveTab == 1 } ?: state.tabs.firstOrNull()
        if (activeTab == null) {
            _syncFeedback.value = "Open at least one sportsbook tab to run Autopilot check"
            return@launch
        }

        val dailyTarget = state.targets.firstOrNull { it.timeframe == TargetTimeframe.DAILY }
        val activeRuntime = db.workspaceDao().getRuntimeState(activeTab.tabId)
        val activePending = db.workspaceDao().getPendingBetsForTab(activeTab.tabId)

        val openSummaries = state.tabs.map { tab ->
            val rt = db.workspaceDao().getRuntimeState(tab.tabId)
            val pending = db.workspaceDao().getPendingBetsForTab(tab.tabId)
            val matchingSplit = dailyTarget?.splits?.firstOrNull {
                it.providerId.equals(tab.providerId, true) && it.gameId.equals(tab.gameId, true)
            }
            val tel = state.tabTelemetry[tab.tabId]
            val recent = tel?.recentMultipliers.orEmpty()
            val strat = state.strategies.firstOrNull { it.id == rt?.strategyId }
            val threshold = strat?.targetOdds ?: MoneyMath.ngn("1.50")
            val hitRate = if (recent.isNotEmpty()) {
                ((recent.count { it >= threshold }.toDouble() / recent.size.toDouble()) * 100.0).toInt()
            } else {
                50
            }
            GameMarketSummary(
                tabId = tab.tabId,
                providerId = tab.providerId,
                gameId = tab.gameId,
                splitStatus = matchingSplit?.status?.name ?: "ACTIVE",
                isRunning = rt?.isRunning == 1,
                currentStep = rt?.currentStep ?: 1,
                hasPendingBet = pending.isNotEmpty(),
                recentHitRatePercent = hitRate,
                recentSampleCount = recent.size,
                sessionProfitNgn = (rt?.sessionProfit ?: MoneyMath.ZERO).toPlainString()
            )
        }

        val snapshot = AutopilotSnapshot(
            activeTabId = activeTab.tabId,
            activeCurrentStep = activeRuntime?.currentStep ?: 1,
            activeHasPendingBet = activePending.isNotEmpty(),
            dailyTargetAmountNgn = (dailyTarget?.targetAmount ?: MoneyMath.ngn(10000)).toPlainString(),
            dailyCurrentProfitNgn = (dailyTarget?.currentAmount ?: MoneyMath.ZERO).toPlainString(),
            globalDailyStopLossNgn = state.preferences.globalDailyStopLossNgn.toPlainString(),
            openGames = openSummaries
        )

        val provider = if (state.preferences.orchestratorMode == OrchestratorMode.LLM_AGENT) {
            container.llmOrchestrator
        } else {
            container.ruleBasedOrchestrator
        }

        val validated = provider.evaluate(snapshot)
        val action = validated.action
        val now = System.currentTimeMillis()

        when (action.command) {
            HardRiskValidator.CMD_SWITCH_TAB -> {
                val targetId = action.targetTabId
                if (!targetId.isNullOrBlank() && targetId != activeTab.tabId) {
                    if (activeRuntime != null && activeRuntime.isRunning == 1) {
                        db.workspaceDao().checkpointRuntimeState(activeRuntime.copy(isRunning = 0, updatedAt = now))
                        engine.onBotPaused(activeTab.tabId, "Autopilot rotated away: ${action.reason}")
                    }
                    db.workspaceDao().setActiveTab(targetId)
                }
            }
            HardRiskValidator.CMD_PAUSE_GAME -> {
                val targetId = action.targetTabId ?: activeTab.tabId
                val rt = db.workspaceDao().getRuntimeState(targetId)
                if (rt != null && rt.isRunning == 1) {
                    db.workspaceDao().checkpointRuntimeState(rt.copy(isRunning = 0, updatedAt = now))
                    engine.onBotPaused(targetId, "Autopilot paused: ${action.reason}")
                }
            }
            else -> Unit
        }

        val sandboxSuffix = validated.sandboxNote?.let { " [$it]" }.orEmpty()
        _syncFeedback.value = "Autopilot (${action.command}): ${action.reason}$sandboxSuffix"
    }

    fun checkAppUpdateNow() = viewModelScope.launch {
        _syncFeedback.value = "Checking TerBet server for APK updates..."
        container.cloudRepository.checkAppVersionNow().fold(
            onSuccess = { resp ->
                _syncFeedback.value = if (resp.hasUpdate) {
                    "Update available: TerBet v${resp.versionName}"
                } else {
                    "TerBet is up to date (v${resp.versionName})"
                }
            },
            onFailure = { err ->
                _syncFeedback.value = err.message ?: "Update check failed"
            }
        )
    }

    fun downloadAndInstallApkUpdate(onLaunchInstaller: (Intent) -> Unit) = viewModelScope.launch {
        val prefs = uiState.value.preferences
        val url = prefs.latestApkDownloadUrl
        val sha = prefs.latestApkSha256
        if (url.isNullOrBlank() || sha.isNullOrBlank()) {
            _syncFeedback.value = "No verified APK download metadata available"
            return@launch
        }
        _updateDownloadProgress.value = 0
        val outcome = container.appUpdateManager.downloadAndVerifyApk(
            downloadUrl = url,
            expectedSha256 = sha,
            onProgress = { pct -> _updateDownloadProgress.value = pct }
        )
        _updateDownloadProgress.value = null
        when (outcome) {
            is ApkDownloadOutcome.Verified -> {
                _syncFeedback.value = "APK SHA-256 verified — opening Android installer"
                onLaunchInstaller(container.appUpdateManager.buildInstallIntent(outcome.apkFile))
            }
            is ApkDownloadOutcome.Failed -> {
                _syncFeedback.value = "Update blocked: ${outcome.reason}"
            }
        }
    }

    // --- Real-Time Portfolio Metrics & Live Calendar Heatmap ---
    private fun computeMetrics(
        ledger: List<BetLedgerEntity>,
        runtimes: List<BotRuntimeStateEntity>
    ): PortfolioMetrics {
        if (ledger.isEmpty()) {
            return PortfolioMetrics(
                totalBets = 0,
                wins = 0,
                winRatePercent = 0,
                maxDrawdown = MoneyMath.ZERO,
                avgCashout = MoneyMath.ZERO,
                turnover = MoneyMath.ZERO,
                netPnl = MoneyMath.ZERO,
                netRoiPercent = MoneyMath.ZERO,
                deepestStep = 0
            )
        }
        var wins = 0
        var turnover = MoneyMath.ZERO
        var netPnl = MoneyMath.ZERO
        var runningPnl = MoneyMath.ZERO
        var peakPnl = MoneyMath.ZERO
        var maxDrawdown = MoneyMath.ZERO
        var winningOddsSum = MoneyMath.ZERO
        var deepestStep = runtimes.maxOfOrNull { it.deepestStepReached } ?: 0

        for (entry in ledger.asReversed()) {
            turnover = turnover.add(entry.stake)
            netPnl = netPnl.add(entry.pnl)
            runningPnl = runningPnl.add(entry.pnl)
            if (runningPnl > peakPnl) peakPnl = runningPnl
            val dd = runningPnl.subtract(peakPnl)
            if (dd < maxDrawdown) maxDrawdown = dd
            deepestStep = maxOf(deepestStep, entry.martingaleStep)
            if (entry.result == "WIN") {
                wins += 1
                winningOddsSum = winningOddsSum.add(entry.targetOdds)
            }
        }
        val winRate = ((wins.toDouble() / ledger.size.toDouble()) * 100.0).toInt()
        val avgCashout = if (wins > 0) {
            winningOddsSum.divide(BigDecimal(wins), 2, MoneyMath.ROUNDING)
        } else {
            MoneyMath.ZERO
        }
        val roi = MoneyMath.computeRoiPercent(netPnl, turnover)
        val runtimeDd = runtimes.minOfOrNull { it.sessionMaxDrawdown } ?: MoneyMath.ZERO

        return PortfolioMetrics(
            totalBets = ledger.size,
            wins = wins,
            winRatePercent = winRate,
            maxDrawdown = minOf(maxDrawdown, runtimeDd),
            avgCashout = avgCashout,
            turnover = turnover,
            netPnl = netPnl,
            netRoiPercent = roi,
            deepestStep = deepestStep
        )
    }

    private fun buildMonthlyHeatmap(
        ledger: List<BetLedgerEntity>,
        dailyTargetGoal: BigDecimal
    ): Pair<String, List<HeatmapDay>> {
        val watTz = TargetTimeframeHelper.WAT_TIME_ZONE
        val nowCal = Calendar.getInstance(watTz)
        val currentYear = nowCal.get(Calendar.YEAR)
        val currentMonth = nowCal.get(Calendar.MONTH)
        val todayDom = nowCal.get(Calendar.DAY_OF_MONTH)
        val daysInMonth = nowCal.getActualMaximum(Calendar.DAY_OF_MONTH)
        val monthLabel = SimpleDateFormat("MMMM yyyy", Locale.getDefault()).apply {
            timeZone = watTz
        }.format(nowCal.time)

        // Isolate REAL target hit/miss history from PAPER simulations
        val realLedger = ledger.filter { it.executionMode == ExecutionMode.REAL.name }
        val pnlByDay = HashMap<Int, BigDecimal>()
        val entryCal = Calendar.getInstance(watTz)
        for (entry in realLedger) {
            entryCal.timeInMillis = entry.timestamp
            if (entryCal.get(Calendar.YEAR) == currentYear && entryCal.get(Calendar.MONTH) == currentMonth) {
                val dom = entryCal.get(Calendar.DAY_OF_MONTH)
                pnlByDay[dom] = (pnlByDay[dom] ?: MoneyMath.ZERO).add(entry.pnl)
            }
        }

        val days = (1..daysInMonth).map { day ->
            val outcome = when {
                day > todayDom -> HeatmapOutcome.UPCOMING
                !pnlByDay.containsKey(day) -> HeatmapOutcome.NO_DATA
                pnlByDay[day]!! >= dailyTargetGoal -> HeatmapOutcome.HIT
                pnlByDay[day]!! > MoneyMath.ZERO && day == todayDom -> HeatmapOutcome.HIT
                else -> HeatmapOutcome.MISS
            }
            HeatmapDay(dayOfMonth = day, outcome = outcome)
        }
        return monthLabel to days
    }

    private data class CoreDbBundle(
        val strategies: List<StrategyEntity>,
        val targets: List<TargetWithSplitsRelation>,
        val tabs: List<BrowserTabEntity>,
        val runtime: List<BotRuntimeStateEntity>,
        val sites: List<SportsbookSiteEntity>
    )

    private data class SecondaryBundle(
        val ledger: List<BetLedgerEntity>,
        val unsyncedCount: Int,
        val otaVersion: String,
        val prefs: AppPreferences,
        val lockState: LockState
    )

    private data class OverlayBundle(
        val service: ServiceRuntimeSnapshot,
        val health: SystemHealthSnapshot,
        val oledDimActive: Boolean,
        val syncFeedback: String?,
        val paperSimulation: PaperSimulationSummary?
    )

    private data class DiagnosticsBundle(
        val browserRuntimeError: String?,
        val hasActivatedBrowserThisRun: Boolean,
        val browserRetryNonce: Int,
        val latestCrashReport: CrashReport?,
        val showDiagnosticsScreen: Boolean
    )

    private data class BrowserBridgeBundle(
        val extensionConnected: Boolean,
        val tabTelemetry: Map<String, LiveTabTelemetry>,
        val engineSnapshots: Map<String, TabRuntimeSnapshot>,
        val tabNavigation: Map<String, TabNavigationSnapshot>,
        val updateDownloadProgress: Int?,
        val diagnostics: DiagnosticsBundle
    )

    private data class AuthRealtimeBundle(
        val authState: AuthState,
        val loginLoading: Boolean,
        val loginError: String?,
        val realtimeState: RealtimeConnectionState,
        val agentQuota: AgentQuotaDto?
    )

    private data class AgentVisionBundle(
        val agentFeed: List<AgentFeedItem>,
        val agentSending: Boolean,
        val visionBanner: VisionNavBannerState?,
        val tabTemperatures: Map<String, TabTemperatureMetrics>,
        val uploadingCloudCsv: Boolean
    )

    private data class SavedLoginBundle(
        val savedLogins: List<SavedLoginUiModel>,
        val pendingSave: PendingSaveLoginPrompt?,
        val showPicker: Boolean,
        val orchestratorConfig: OrchestratorConfig,
        val pendingCeilingProposal: CeilingOverrideProposal?
    )

    private data class CalibrationBundle(
        val fingerprints: List<DomLobbyFingerprintEntity>,
        val testFeedback: CalibrationTestFeedback?,
        val inspectedHint: SpatialInspectionHint?,
        val isConfiguringGameUi: Boolean,
        val savedLogins: List<SavedLoginUiModel>,
        val pendingSaveLogin: PendingSaveLoginPrompt?,
        val showSavedLoginsPicker: Boolean,
        val orchestratorConfig: OrchestratorConfig,
        val pendingCeilingProposal: CeilingOverrideProposal?
    )

    private data class Phase6dBundle(
        val authRt: AuthRealtimeBundle,
        val agentVis: AgentVisionBundle,
        val selectedTargets: Map<String, String>,
        val activeMission: AutonomousMissionState?,
        val calibration: CalibrationBundle
    )
}

private fun StrategyEntity.toDomain(): StrategyConfig = StrategyConfig(
    id = id,
    name = name,
    type = runCatching { StrategyType.valueOf(type) }.getOrDefault(StrategyType.MARTINGALE),
    targetOdds = targetOdds,
    waitBelowOdds = waitBelowOdds,
    consecutiveRounds = consecutiveRounds,
    lossCooldownRounds = lossCooldownRounds,
    skipInstantCrash = skipInstantCrash == 1,
    baseStake = baseStake,
    lossMultiplier = lossMultiplier,
    maxSteps = maxSteps,
    panelAssignment = runCatching { PanelAssignment.valueOf(panelAssignment) }.getOrDefault(PanelAssignment.PANEL_1),
    takeProfit = takeProfit,
    stopLoss = stopLoss,
    customLadderJson = customLadderJson,
    extraConfigJson = extraConfigJson,
    progressionMode = runCatching { ProgressionMode.valueOf(progressionMode) }.getOrDefault(ProgressionMode.UNIFORM_MULTIPLIER),
    betPanelIndex = betPanelIndex.coerceIn(1, 3),
    coldPauseEnabled = coldPauseEnabled == 1,
    coldPauseAfterStep = coldPauseAfterStep.coerceIn(1, 10),
    maxSingleBetCap = maxSingleBetCap,
    maxSequenceRiskPctWallet = maxSequenceRiskPctWallet,
    onMaxStepLossAction = runCatching { MaxStepLossAction.valueOf(onMaxStepLossAction) }.getOrDefault(MaxStepLossAction.STOP_AND_ALERT),
    isTemplate = isTemplate == 1,
    syncedToCloud = syncedToCloud == 1,
    updatedAt = updatedAt
)

private fun StrategyConfig.toEntity(): StrategyEntity = StrategyEntity(
    id = id,
    name = name,
    type = type.name,
    targetOdds = targetOdds,
    waitBelowOdds = waitBelowOdds,
    consecutiveRounds = consecutiveRounds,
    lossCooldownRounds = lossCooldownRounds,
    skipInstantCrash = if (skipInstantCrash) 1 else 0,
    baseStake = baseStake,
    lossMultiplier = lossMultiplier,
    maxSteps = maxSteps,
    panelAssignment = panelAssignment.name,
    takeProfit = takeProfit,
    stopLoss = stopLoss,
    customLadderJson = customLadderJson,
    extraConfigJson = extraConfigJson,
    progressionMode = progressionMode.name,
    betPanelIndex = betPanelIndex.coerceIn(1, 3),
    coldPauseEnabled = if (coldPauseEnabled) 1 else 0,
    coldPauseAfterStep = coldPauseAfterStep.coerceIn(1, 10),
    maxSingleBetCap = maxSingleBetCap,
    maxSequenceRiskPctWallet = maxSequenceRiskPctWallet,
    onMaxStepLossAction = onMaxStepLossAction.name,
    isTemplate = if (isTemplate) 1 else 0,
    syncedToCloud = if (syncedToCloud) 1 else 0,
    updatedAt = updatedAt
)

private fun TargetWithSplitsRelation.toDomain(): TargetGoal = TargetGoal(
    id = target.id,
    title = target.title,
    timeframe = runCatching { TargetTimeframe.valueOf(target.timeframe) }.getOrDefault(TargetTimeframe.DAILY),
    strategyId = target.strategyId,
    targetAmount = target.targetAmount,
    currentAmount = target.currentAmount,
    globalStopLoss = target.globalStopLoss,
    sliceLockEnabled = target.sliceLockEnabled == 1,
    rebalanceOnAccountStop = target.rebalanceOnAccountStop == 1,
    sessionPacingEnabled = target.sessionPacingEnabled == 1,
    interSessionCooldownMinutes = target.interSessionCooldownMinutes,
    startTime = target.startTime,
    endTime = target.endTime,
    status = runCatching { TargetStatus.valueOf(target.status) }.getOrDefault(TargetStatus.ACTIVE),
    syncedToCloud = target.syncedToCloud == 1,
    updatedAt = target.updatedAt,
    splits = splits.map { sp ->
        TargetSplit(
            id = sp.id,
            targetId = sp.targetId,
            providerId = sp.providerId,
            gameId = sp.gameId,
            allocatedAmount = sp.allocatedAmount,
            currentAmount = sp.currentAmount,
            referenceWallet = sp.referenceWallet,
            accountDailyStopLoss = sp.accountDailyStopLoss,
            strategyId = sp.strategyId,
            status = runCatching { SplitStatus.valueOf(sp.status) }.getOrDefault(SplitStatus.WAITING),
            autoLockOnHit = sp.autoLockOnHit == 1,
            isSliceLocked = sp.isSliceLocked == 1,
            updatedAt = sp.updatedAt
        )
    }
)

private fun OrchestratorConfigEntity.toDomain(): OrchestratorConfig = OrchestratorConfig(
    id = id,
    arbitrationMode = runCatching { ArbitrationMode.valueOf(arbitrationMode) }.getOrDefault(ArbitrationMode.PARALLEL_PER_WALLET),
    maxConcurrentActiveTabs = maxConcurrentActiveTabs,
    deepLadderSafetyEnabled = deepLadderSafetyEnabled == 1,
    maxConcurrentDeepLadders = maxConcurrentDeepLadders,
    deepLadderStepThreshold = deepLadderStepThreshold,
    dispatchJitterMinMs = dispatchJitterMinMs,
    dispatchJitterMaxMs = dispatchJitterMaxMs,
    signalExpiryRounds = signalExpiryRounds,
    fleetDailyProfitTarget = fleetDailyProfitTarget,
    fleetDailyStopLoss = fleetDailyStopLoss,
    sliceLockEnabled = sliceLockEnabled == 1,
    rebalanceOnAccountStop = rebalanceOnAccountStop == 1,
    sessionPacingEnabled = sessionPacingEnabled == 1,
    sessionPacingSplitsJson = sessionPacingSplitsJson,
    interSessionCooldownMinutes = interSessionCooldownMinutes,
    maxStepsCeiling = maxStepsCeiling,
    maxBaseStake = maxBaseStake,
    maxAccountDailyStopLoss = maxAccountDailyStopLoss,
    maxFleetDailyStopLoss = maxFleetDailyStopLoss,
    maxSingleBetCap = maxSingleBetCap,
    syncedToCloud = syncedToCloud == 1,
    updatedAtMs = updatedAtMs
)

private fun OrchestratorConfig.toEntity(): OrchestratorConfigEntity = OrchestratorConfigEntity(
    id = id,
    arbitrationMode = arbitrationMode.name,
    maxConcurrentActiveTabs = maxConcurrentActiveTabs.coerceIn(1, 6),
    deepLadderSafetyEnabled = if (deepLadderSafetyEnabled) 1 else 0,
    maxConcurrentDeepLadders = maxConcurrentDeepLadders.coerceIn(1, 6),
    deepLadderStepThreshold = deepLadderStepThreshold.coerceIn(2, 10),
    dispatchJitterMinMs = dispatchJitterMinMs.coerceIn(0, 500),
    dispatchJitterMaxMs = dispatchJitterMaxMs.coerceIn(dispatchJitterMinMs.coerceAtLeast(50), 1500),
    signalExpiryRounds = signalExpiryRounds.coerceIn(1, 3),
    fleetDailyProfitTarget = fleetDailyProfitTarget,
    fleetDailyStopLoss = fleetDailyStopLoss,
    sliceLockEnabled = if (sliceLockEnabled) 1 else 0,
    rebalanceOnAccountStop = if (rebalanceOnAccountStop) 1 else 0,
    sessionPacingEnabled = if (sessionPacingEnabled) 1 else 0,
    sessionPacingSplitsJson = sessionPacingSplitsJson,
    interSessionCooldownMinutes = interSessionCooldownMinutes.coerceIn(1, 720),
    maxStepsCeiling = maxStepsCeiling.coerceIn(1, 10),
    maxBaseStake = MoneyMath.clampStake(maxBaseStake),
    maxAccountDailyStopLoss = maxAccountDailyStopLoss,
    maxFleetDailyStopLoss = maxFleetDailyStopLoss,
    maxSingleBetCap = maxSingleBetCap,
    syncedToCloud = if (syncedToCloud) 1 else 0,
    updatedAtMs = System.currentTimeMillis()
)
