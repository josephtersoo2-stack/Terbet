package com.terbet.strategy.engine

import android.util.Log
import com.terbet.adapter.OtaSelectorRepository
import com.terbet.core.browser.GeckoBridgeManager
import com.terbet.core.browser.TabHeartbeatWatchdog
import com.terbet.core.browser.TabManager
import com.terbet.core.browser.gameui.CalibratedBetDispatchResult
import com.terbet.core.browser.gameui.CalibratedGameUiFallback
import com.terbet.core.browser.gameui.GameUiControlRegistry
import com.terbet.core.browser.gameui.HumanBetTimingPlan
import com.terbet.core.database.BetLedgerEntity
import com.terbet.core.database.BotRuntimeStateEntity
import com.terbet.core.database.InFlightBetJournalEntity
import com.terbet.core.database.StrategyEntity
import com.terbet.core.database.TerBetDatabase
import com.terbet.core.datastore.AppPreferencesRepository
import com.terbet.core.model.ExecutionMode
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.TabExecutionState
import com.terbet.core.model.TargetTimeframe
import com.terbet.core.model.browser.GameCommand
import com.terbet.core.model.browser.GameEvent
import com.terbet.core.model.browser.HudLogEntry
import com.terbet.core.model.browser.LiveTabTelemetry
import com.terbet.core.network.CloudRepository
import com.terbet.core.network.MidGameActionDto
import com.terbet.core.network.TabScoutStateDto
import com.terbet.core.network.WorldStateSnapshotDto
import com.terbet.core.realtime.TerBetRealtimeManager
import com.terbet.strategy.autopilot.AgentDecisionScheduler
import com.terbet.strategy.autopilot.AutonomyMode
import com.terbet.strategy.autopilot.LocalHardRiskValidator
import com.terbet.strategy.autopilot.LocalRiskValidationContext
import com.terbet.strategy.autopilot.LocalRiskVerdict
import com.terbet.strategy.model.ExtraStrategyConfig
import com.terbet.strategy.model.TabRuntimeSnapshot
import com.terbet.strategy.recovery.BalanceDesyncGuard
import com.terbet.strategy.recovery.CrashRecoveryReconciler
import com.terbet.strategy.recovery.DesyncCheckResult
import com.terbet.strategy.recovery.RecoveryOutcome
import com.terbet.strategy.scout.GameTemperatureScorer
import com.terbet.strategy.scout.TabTemperatureMetrics
import com.terbet.strategy.target.PortfolioEvaluation
import com.terbet.strategy.target.TargetPortfolioManager
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.math.BigDecimal
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

sealed interface DomSelfTestGateResult {
    data object Passed : DomSelfTestGateResult
    data object NoGameFrameAttached : DomSelfTestGateResult
    data class Failed(val missingKeys: List<String>) : DomSelfTestGateResult
}

sealed interface GameUiSetupOutcome {
    data class Configured(
        val profileLabel: String,
        val targetOdds: BigDecimal,
        val usedCalibratedFallback: Boolean = false
    ) : GameUiSetupOutcome

    data class Partial(val message: String) : GameUiSetupOutcome
    data class Unavailable(val reason: String) : GameUiSetupOutcome
}

data class AgentDecisionNotification(
    val action: MidGameActionDto,
    val modelUsed: String,
    val requiresUserApproval: Boolean,
    val note: String
)

/**
 * Live Strategy Engine Coordinator for TerBet (Phases 3–6D).
 *
 * Consumes real-time GeckoView telemetry from GeckoBridgeManager, enforces entry triggers,
 * Pre-Arm DOM Self-Test for REAL mode, TabHeartbeatWatchdog 15s stall recovery, Natural Break Rule,
 * 1.00x instant-crash skips, loss cooldowns, rolling volatility meta-filters, and the
 * BalanceDesyncGuard, writes in_flight_bet_journal PENDING rows BEFORE dispatching real
 * DOM PLACE_BET commands, supports zero-DOM-click PAPER dry-run mode (₦50,000 virtual
 * bankroll), computes zero-token local tab temperature metrics, emits discrete Ably state
 * events, and settles rounds atomically in Room via settleRoundAtomically().
 */
class StrategyEngineManager(
    private val database: TerBetDatabase,
    private val preferencesRepository: AppPreferencesRepository,
    private val bridgeManager: GeckoBridgeManager,
    private val tabManager: TabManager,
    private val otaSelectorRepository: OtaSelectorRepository,
    private val heartbeatWatchdog: TabHeartbeatWatchdog,
    val progressionCalculator: ProgressionCalculator,
    private val triggerEvaluator: TriggerEvaluator,
    private val desyncGuard: BalanceDesyncGuard,
    private val targetPortfolioManager: TargetPortfolioManager,
    private val crashRecoveryReconciler: CrashRecoveryReconciler,
    private val cloudRepository: CloudRepository,
    private val externalScope: CoroutineScope,
    private val realtimeManager: TerBetRealtimeManager? = null,
    private val gameTemperatureScorer: GameTemperatureScorer = GameTemperatureScorer(),
    private val agentDecisionScheduler: AgentDecisionScheduler = AgentDecisionScheduler(),
    private val localHardRiskValidator: LocalHardRiskValidator = LocalHardRiskValidator(),
    private val calibratedGameUiFallback: CalibratedGameUiFallback? = null,
    private val multiTabOrchestrator: MultiTabOrchestrator = MultiTabOrchestrator(database, progressionCalculator)
) {
    private val tabMutexes = ConcurrentHashMap<String, Mutex>()
    private val lastPhaseByTab = ConcurrentHashMap<String, String>()
    private val lastCrashByTab = ConcurrentHashMap<String, BigDecimal>()
    private val winStreakByTab = ConcurrentHashMap<String, Int>()
    private val lossStreakByTab = ConcurrentHashMap<String, Int>()
    private val paperBalanceByTab = ConcurrentHashMap<String, BigDecimal>()
    private val rollingHistoryByTab = ConcurrentHashMap<String, MutableList<BigDecimal>>()
    private val dispatchedThisRound = ConcurrentHashMap<String, Boolean>()
    private val domBetSubmittedThisRound = ConcurrentHashMap<String, Boolean>()
    private val reconciledTabs = ConcurrentHashMap<String, Boolean>()
    private val pendingDomSelfTests = ConcurrentHashMap<String, CompletableDeferred<GameEvent.DomSelfTestResult>>()
    private val pendingDomSelfTestLastFailure = ConcurrentHashMap<String, GameEvent.DomSelfTestResult>()
    private val watchdogPausedTabs = ConcurrentHashMap<String, Boolean>()
    private val roundsPlayedByTab = ConcurrentHashMap<String, Int>()
    private val naturalBreakUntilMs = ConcurrentHashMap<String, Long>()
    private val lastEntryDelayMsByTab = ConcurrentHashMap<String, Int>()
    private val configuredAutoCashoutByTab = ConcurrentHashMap<String, BigDecimal>()
    private val configuredStakeByTab = ConcurrentHashMap<String, BigDecimal>()
    private val gameUiProfileByTab = ConcurrentHashMap<String, String>()
    private val autoCashoutVerifiedByTab = ConcurrentHashMap<String, Boolean>()
    private val lastDispatchedStakeByTab = ConcurrentHashMap<String, Pair<BigDecimal, HumanBetTimingPlan>>()
    private val userPinnedPaperTabs = ConcurrentHashMap<String, Boolean>()
    private val userPinnedGameTabs = ConcurrentHashMap<String, String>()
    private val autoConfiguredOnReadyTabs = ConcurrentHashMap<String, Boolean>()
    private val pendingGameUiSetup = ConcurrentHashMap<String, CompletableDeferred<GameEvent.GameUiConfigured>>()

    fun setUserPaperModePin(tabId: String, pinnedToPaper: Boolean) {
        if (pinnedToPaper) {
            userPinnedPaperTabs[tabId] = true
        } else {
            userPinnedPaperTabs.remove(tabId)
        }
    }

    fun isUserPinnedToPaper(tabId: String): Boolean = userPinnedPaperTabs[tabId] == true

    fun pinTabGame(tabId: String, gameId: String) {
        val normalized = com.terbet.core.browser.vision.ProviderPlaybookRegistry.normalizeGameId(gameId)
        userPinnedGameTabs[tabId] = normalized
        autoConfiguredOnReadyTabs.remove(tabId)
        autoCashoutVerifiedByTab.remove(tabId)
    }

    fun clearTabGamePin(tabId: String) {
        userPinnedGameTabs.remove(tabId)
    }

    private val _snapshots = MutableStateFlow<Map<String, TabRuntimeSnapshot>>(emptyMap())
    val snapshots: StateFlow<Map<String, TabRuntimeSnapshot>> = _snapshots.asStateFlow()

    private val _liveTelemetry = MutableStateFlow<Map<String, LiveTabTelemetry>>(emptyMap())
    val liveTelemetry: StateFlow<Map<String, LiveTabTelemetry>> = _liveTelemetry.asStateFlow()

    private val _tabTemperatures = MutableStateFlow<Map<String, TabTemperatureMetrics>>(emptyMap())
    val tabTemperatures: StateFlow<Map<String, TabTemperatureMetrics>> = _tabTemperatures.asStateFlow()

    private val _agentDecisionEvents = MutableSharedFlow<AgentDecisionNotification>(extraBufferCapacity = 16)
    val agentDecisionEvents: SharedFlow<AgentDecisionNotification> = _agentDecisionEvents.asSharedFlow()

    init {
        externalScope.launch {
            bridgeManager.incomingEvents.collect { event ->
                val mutex = tabMutexes.computeIfAbsent(event.tabId) { Mutex() }
                mutex.withLock {
                    runCatching { handleGameEvent(event) }
                        .onFailure { err ->
                            Log.e(TAG, "Error processing bridge event for tab=${event.tabId}", err)
                        }
                }
            }
        }

        // Automatic watchdog reloads are disabled so active game sessions are never interrupted.
        if (AUTO_RELOAD_ENABLED) {
            heartbeatWatchdog.start(
                scope = externalScope,
                onTabStalled = { tabId, stalledForMs ->
                    val tel = _liveTelemetry.value[tabId]
                    val nav = tabManager.navigationStates.value[tabId]
                    val hasActiveGameStream = tel != null && tel.iframeConnected && tel.lastTelemetryAtMs > 0L
                    if (!hasActiveGameStream || nav?.isLoading == true) {
                        return@start
                    }
                    val now = System.currentTimeMillis()
                    watchdogPausedTabs[tabId] = true
                    dispatchedThisRound.remove(tabId)
                    val sec = (stalledForMs / 1000L).coerceAtLeast(15L)
                    val msg = "WATCHDOG • Game stream stalled for ${sec}s — pausing entries & checking network"
                    logEvent(tabId, now, msg, isError = true)
                    refreshSnapshotFromDb(tabId, statusOverride = msg)
                },
                onReloadTab = { tabId ->
                    val tel = _liveTelemetry.value[tabId]
                    val nav = tabManager.navigationStates.value[tabId]
                    val runtime = database.workspaceDao().getRuntimeState(tabId)
                    val hasActiveGameStream = tel != null && tel.iframeConnected && tel.lastTelemetryAtMs > 0L
                    if (!hasActiveGameStream || nav?.isLoading == true || runtime?.isRunning != 1) {
                        watchdogPausedTabs.remove(tabId)
                        return@start
                    }
                    val now = System.currentTimeMillis()
                    reconciledTabs.remove(tabId)
                    dispatchedThisRound.remove(tabId)
                    val msg = "WATCHDOG • Reloading frozen game session & running Crash Recovery Reconciler"
                    logEvent(tabId, now, msg, isError = false)
                    refreshSnapshotFromDb(tabId, statusOverride = msg)
                    tabManager.reload(tabId)
                }
            )
        }
    }

    private suspend fun handleGameEvent(event: GameEvent) {
        val now = System.currentTimeMillis()
        when (event) {
            is GameEvent.IframeDetected -> {
                heartbeatWatchdog.recordTelemetryHeartbeat(event.tabId)
                watchdogPausedTabs.remove(event.tabId)
                database.workspaceDao().updateTabIframe(event.tabId, event.iframeUrl, now)
                maybeAutoIdentifyGameForTab(
                    tabId = event.tabId,
                    iframeUrl = event.iframeUrl,
                    domTitle = event.detectedGameTitle,
                    nowMs = now,
                    fromVerifiedGameFrame = true
                )
                val msg = "IFRAME OK • Attached to ${event.iframeUrl.take(64)}"
                updateTelemetry(event.tabId) { prev ->
                    prev.copy(
                        iframeConnected = true,
                        iframeUrl = event.iframeUrl,
                        lastTelemetryAtMs = now,
                        lastEventMessage = "Live crash game iframe attached",
                        logs = appendLog(prev.logs, now, msg)
                    )
                }
                pushActiveOtaSelectorsToTab(event.tabId)
                refreshSnapshotFromDb(event.tabId, statusOverride = "Live game iframe attached")
            }

            is GameEvent.TelemetryUpdate -> {
                onTelemetryUpdate(event, now)
            }

            is GameEvent.BetSubmitted -> {
                domBetSubmittedThisRound[event.tabId] = true
                lastDispatchedStakeByTab.remove(event.tabId)
                val stakeDec = MoneyMath.ngn(event.stake)
                val msg = "Panel ${event.panel} bet submitted (${MoneyMath.formatNaira(stakeDec)})"
                logEvent(event.tabId, now, msg, isError = false)
            }

            is GameEvent.CashoutSubmitted -> {
                val multLabel = event.multiplier?.let { MoneyMath.formatMultiplier(MoneyMath.ngn(it)) } ?: "live"
                val msg = "Panel ${event.panel} cashed out @ $multLabel"
                logEvent(event.tabId, now, msg, isError = false)
            }

            is GameEvent.AutoBetToggled -> {
                val msg = "Panel ${event.panel} auto-bet ${if (event.enabled) "ON" else "OFF"}"
                logEvent(event.tabId, now, msg, isError = false)
            }

            is GameEvent.OneTapModalConfirmed -> {
                logEvent(event.tabId, now, "Auto-confirmed One-Tap bet dialog", isError = false)
            }

            is GameEvent.AutomationError -> {
                val msg = "DOM Error [${event.code}]: ${event.message}"
                logEvent(event.tabId, now, msg, isError = true)
                val tab = database.workspaceDao().getTabById(event.tabId)
                val betFailureCode = event.code in setOf("BET_BTN_NOT_FOUND", "STAKE_INPUT_NOT_FOUND", "NO_BET_PANEL")
                if (betFailureCode && tab != null) {
                    val liveTel = _liveTelemetry.value[event.tabId]
                    val domAlreadySubmitted = domBetSubmittedThisRound[event.tabId] == true
                    val domPanelActive = liveTel?.betPanelReady == true || autoCashoutVerifiedByTab[event.tabId] == true
                    // CRITICAL: Never launch Calibrated native taps on top of an active DOM game panel or
                    // an already-submitted DOM bet — doing so double-taps the Bet button and immediately clicks Cancel!
                    if (domAlreadySubmitted || domPanelActive) {
                        Log.i(TAG, "Ignoring secondary-frame ${event.code} while live DOM bet panel is active (submitted=$domAlreadySubmitted)")
                    } else {
                        val pendingStakePlan = lastDispatchedStakeByTab.remove(event.tabId)
                        val fallback = calibratedGameUiFallback
                        if (pendingStakePlan != null && fallback != null && fallback.hasCalibratedControls(tab.providerId, tab.gameId)) {
                            logEvent(event.tabId, now, "DOM control missing — switching to Calibrated Game Controls fallback", isError = false)
                            launchCalibratedBetFallback(
                                tabId = event.tabId,
                                providerId = tab.providerId,
                                gameId = tab.gameId,
                                stake = pendingStakePlan.first,
                                timingPlan = pendingStakePlan.second.copy(entryDelayMs = 140)
                            )
                        } else {
                            dispatchedThisRound.remove(event.tabId)
                            database.workspaceDao().cancelPendingBetsForTab(event.tabId, now)
                            refreshSnapshotFromDb(event.tabId, statusOverride = "DOM bet skipped (${event.code}) — calibrate Game Controls")
                        }
                    }
                }
                cloudRepository.reportException(
                    errorType = "DOM_BREAK",
                    providerId = tab?.providerId,
                    gameId = tab?.gameId,
                    details = "${event.code}: ${event.message}"
                )
            }

            is GameEvent.DomSelfTestResult -> {
                heartbeatWatchdog.recordTelemetryHeartbeat(event.tabId)
                if (event.passed) {
                    pendingDomSelfTestLastFailure.remove(event.tabId)
                    pendingDomSelfTests.remove(event.tabId)?.complete(event)
                    logEvent(event.tabId, now, "DOM Self-Test PASSED • All critical controls verified", isError = false)
                } else {
                    // Never prematurely fail the pending self-test on an outer wrapper frame response —
                    // store the failure and give the real crash game iframe the full timeout window to pass.
                    pendingDomSelfTestLastFailure[event.tabId] = event
                    val missing = event.missingKeys.joinToString(", ")
                    Log.d(TAG, "DOM Self-Test partial frame report (isIframe=${event.isIframe}) missing=$missing")
                }
            }

            is GameEvent.Heartbeat -> {
                heartbeatWatchdog.recordTelemetryHeartbeat(event.tabId)
                watchdogPausedTabs.remove(event.tabId)
            }

            is GameEvent.FingerprintTapResult -> {
                val msg = if (event.found) {
                    "Calibrated action matched (${event.selector.orEmpty()})"
                } else {
                    "Calibrated action did not match — trying next configured step"
                }
                logEvent(event.tabId, now, msg, isError = !event.found)
            }

            is GameEvent.VisionFingerprintCaptured -> {
                val label = event.textMatch.ifBlank { event.cssSelector }.take(40)
                logEvent(event.tabId, now, "Lobby tap captured '$label' (${event.xNorm},${event.yNorm})", isError = false)
            }

            is GameEvent.DomLobbyNavResult -> {
                val msg = event.message.ifBlank {
                    if (event.found) "DOM Navigator tapped ${event.matchedGame}" else "DOM Navigator did not find target"
                }
                logEvent(event.tabId, now, msg, isError = !event.found)
            }

            is GameEvent.CalibrationCaptured -> {
                val label = event.textMatch.ifBlank { event.targetKey }.take(40)
                logEvent(event.tabId, now, "Inspected '${event.targetKey}' -> '$label'", isError = false)
            }

            is GameEvent.PageReadyStatus -> {
                heartbeatWatchdog.recordTelemetryHeartbeat(event.tabId)
                watchdogPausedTabs.remove(event.tabId)
            }

            is GameEvent.GameUiConfigured -> {
                heartbeatWatchdog.recordTelemetryHeartbeat(event.tabId)
                val profileName = event.profileLabel.ifBlank {
                    GameUiControlRegistry.profileDisplayName(event.profileId)
                }
                gameUiProfileByTab[event.tabId] = profileName
                autoCashoutVerifiedByTab[event.tabId] = event.autoCashoutEnabled
                val configuredOddsDec = event.configuredOdds?.let { MoneyMath.ngn(it) }
                val configuredStakeDec = event.configuredStake?.let { MoneyMath.ngn(it) }
                if (configuredOddsDec != null) {
                    configuredAutoCashoutByTab[event.tabId] = configuredOddsDec
                }
                if (configuredStakeDec != null) {
                    configuredStakeByTab[event.tabId] = configuredStakeDec
                }
                val oddsLabel = configuredOddsDec?.let { MoneyMath.formatMultiplier(it) } ?: "—"
                val stakePart = configuredStakeDec?.let { " • Stake ${MoneyMath.formatNaira(it)}" }.orEmpty()
                val msg = if (event.autoCashoutEnabled) {
                    "Game UI Ready ($profileName)$stakePart • Auto Cash Out $oddsLabel ON"
                } else {
                    "Game UI ($profileName) • ${event.message.ifBlank { "Auto Cash Out needs calibration" }}"
                }
                updateTelemetry(event.tabId) { prev ->
                    prev.copy(
                        gameUiProfileLabel = profileName,
                        autoCashoutVerified = event.autoCashoutEnabled,
                        configuredAutoCashoutOdds = configuredOddsDec,
                        configuredStake = configuredStakeDec ?: prev.configuredStake,
                        lastEventMessage = msg,
                        logs = appendLog(prev.logs, now, msg, isError = !event.autoCashoutEnabled)
                    )
                }
                refreshSnapshotFromDb(event.tabId, statusOverride = msg)
                pendingGameUiSetup.remove(event.tabId)?.complete(event)
            }

            is GameEvent.BetAbortedLate -> {
                dispatchedThisRound.remove(event.tabId)
                lastDispatchedStakeByTab.remove(event.tabId)
                database.workspaceDao().cancelPendingBetsForTab(event.tabId, now)
                val msg = "Late entry aborted (${event.reason}) — waiting for next round"
                logEvent(event.tabId, now, msg, isError = false)
                refreshSnapshotFromDb(event.tabId, statusOverride = msg)
            }

            is GameEvent.StaleConnectionDetected -> {
                onStaleConnectionDetected(event, now)
            }

            is GameEvent.LoginFormFocused,
            is GameEvent.LoginFormSubmitted -> {
                // Handled directly by TerBetViewModel for saved login picker & save prompts.
            }
        }
    }

    fun resetStaleConnectionWatchdog(tabId: String) {
        multiTabOrchestrator.recordHealthyLiveTick(tabId)
        heartbeatWatchdog.recordTelemetryHeartbeat(tabId)
        watchdogPausedTabs.remove(tabId)
    }

    private suspend fun onStaleConnectionDetected(event: GameEvent.StaleConnectionDetected, nowMs: Long) {
        val tabId = event.tabId
        if (!AUTO_RELOAD_ENABLED) {
            val sec = (event.durationMs / 1000L).coerceAtLeast(1L)
            val reasonLabel = if (event.reason.equals("CONNECTION_OVERLAY", ignoreCase = true)) {
                "Connection overlay"
            } else {
                "Multiplier frozen"
            }
            val msg = "Connection warning: $reasonLabel (${sec}s) — auto-reload disabled"
            updateTelemetry(tabId) { prev ->
                prev.copy(
                    gameAlertMessage = msg,
                    lastEventMessage = msg,
                    logs = appendLog(prev.logs, nowMs, msg)
                )
            }
            return
        }
        val action = multiTabOrchestrator.handleStaleConnectionRecovery(
            tabId = tabId,
            reason = event.reason,
            durationMs = event.durationMs,
            nowMs = nowMs,
            reconcilePending = { id, ts ->
                val pending = database.workspaceDao().getPendingBetsForTab(id)
                if (pending.isEmpty()) {
                    0
                } else {
                    val knownBal = _liveTelemetry.value[id]?.realWalletBalance
                    if (knownBal != null && knownBal > MoneyMath.ZERO) {
                        runCatching { crashRecoveryReconciler.reconcileTabOnLoad(id, knownBal, ts) }
                    }
                    val stillPending = database.workspaceDao().getPendingBetsForTab(id)
                    if (stillPending.isNotEmpty()) {
                        database.workspaceDao().cancelPendingBetsForTab(id, ts)
                    }
                    pending.size
                }
            }
        )

        when (action) {
            is StaleRecoveryAction.ReloadTab -> {
                reconciledTabs.remove(tabId)
                dispatchedThisRound.remove(tabId)
                autoConfiguredOnReadyTabs.remove(tabId)
                heartbeatWatchdog.recordTelemetryHeartbeat(tabId)
                logEvent(tabId, nowMs, action.message, isError = false)
                updateTelemetry(tabId) { prev ->
                    prev.copy(
                        isReconnecting = true,
                        gameAlertMessage = null,
                        lastEventMessage = action.message,
                        logs = appendLog(prev.logs, nowMs, action.message)
                    )
                }
                refreshSnapshotFromDb(tabId, statusOverride = action.message)
                tabManager.reload(tabId)
            }

            is StaleRecoveryAction.CooldownActive -> {
                // Waiting for cooldown between retries — avoid noisy log spam
            }

            is StaleRecoveryAction.AlertExhausted -> {
                logEvent(tabId, nowMs, action.message, isError = true)
                updateTelemetry(tabId) { prev ->
                    prev.copy(
                        isReconnecting = true,
                        gameAlertMessage = action.message,
                        lastEventMessage = action.message,
                        logs = appendLog(prev.logs, nowMs, action.message, isError = true)
                    )
                }
                refreshSnapshotFromDb(tabId, statusOverride = action.message)
            }
        }
    }

    private suspend fun onTelemetryUpdate(event: GameEvent.TelemetryUpdate, nowMs: Long) {
        val tabId = event.tabId
        heartbeatWatchdog.recordTelemetryHeartbeat(tabId)
        watchdogPausedTabs.remove(tabId)
        val liveMult = MoneyMath.ngn(event.multiplier)
        val domBalance = event.balance?.let { MoneyMath.ngn(it) }
        val domHistory = event.history.map { MoneyMath.ngn(it) }

        if (event.detectedGame || !event.detectedGameTitle.isNullOrBlank()) {
            maybeAutoIdentifyGameForTab(
                tabId = tabId,
                iframeUrl = event.frameUrl,
                domTitle = event.detectedGameTitle,
                nowMs = nowMs,
                fromVerifiedGameFrame = event.detectedGame
            )
        }

        val tab = database.workspaceDao().getTabById(tabId)
        val runtime = database.workspaceDao().getRuntimeState(tabId)
        val strategy = runtime?.let { database.strategyDao().getById(it.strategyId) }

        var mode = tab?.executionMode?.let {
            runCatching { ExecutionMode.valueOf(it) }.getOrDefault(ExecutionMode.PAPER)
        } ?: ExecutionMode.PAPER

        // Maintain chronological rolling history window (oldest -> newest, up to 40 rounds)
        val historyBuffer = rollingHistoryByTab.computeIfAbsent(tabId) {
            parseHistoryJson(runtime?.recentMultipliersJson).take(MAX_ROLLING_HISTORY).reversed().toMutableList()
        }
        if (domHistory.isNotEmpty() && historyBuffer.isEmpty()) {
            historyBuffer.addAll(domHistory.take(MAX_ROLLING_HISTORY).reversed())
        }
        if (domHistory.isNotEmpty() && lastCrashByTab[tabId] == null) {
            lastCrashByTab[tabId] = domHistory.first()
        }

        // Persist real sportsbook wallet balance immediately whenever scraped from lobby or game header
        if (domBalance != null && runtime != null && domBalance.compareTo(runtime.lastKnownBalance) != 0) {
            database.workspaceDao().upsertRuntimeState(
                runtime.copy(lastKnownBalance = domBalance, updatedAt = nowMs)
            )
        }

        // Auto-upgrade PAPER -> REAL as soon as a live funded wallet balance loads in lobby or game
        // (unless the user explicitly pinned this tab to PAPER mode).
        var switchedToRealNow = false
        val minStakeRequired = strategy?.baseStake ?: MoneyMath.ngn(10)
        if (tab != null && shouldAutoSwitchPaperToReal(
                currentMode = mode,
                detectedWalletBalance = domBalance,
                minStakeRequired = minStakeRequired,
                userPinnedToPaper = isUserPinnedToPaper(tabId)
            )
        ) {
            database.workspaceDao().upsertTab(
                tab.copy(executionMode = ExecutionMode.REAL.name, updatedAt = nowMs)
            )
            mode = ExecutionMode.REAL
            switchedToRealNow = true
            autoConfiguredOnReadyTabs.remove(tabId)
            val switchMsg = "Live wallet ${MoneyMath.formatNaira(domBalance!!)} detected — switched to REAL mode"
            logEvent(tabId, nowMs, switchMsg, isError = false)
            refreshSnapshotFromDb(tabId, statusOverride = switchMsg)
        }

        val activeBalance = when (mode) {
            ExecutionMode.PAPER -> paperBalanceByTab.computeIfAbsent(tabId) { DEFAULT_PAPER_BALANCE }
            ExecutionMode.REAL -> domBalance ?: runtime?.lastKnownBalance ?: MoneyMath.ZERO
        }

        val prevLiveMult = _liveTelemetry.value[tabId]?.liveMultiplier
        val hasFreshLiveTick = event.detectedGame &&
            !event.isReconnecting &&
            !event.isAbnormalGame &&
            ((prevLiveMult != null && liveMult.compareTo(prevLiveMult) != 0) ||
                event.phase == "RUNNING" ||
                event.phase == "CRASHED")
        if (hasFreshLiveTick && multiTabOrchestrator.staleRetryCount(tabId) > 0) {
            multiTabOrchestrator.recordHealthyLiveTick(tabId)
        }

        updateTelemetry(tabId) { prev ->
            val displayHistory = if (domHistory.isNotEmpty()) domHistory else historyBuffer.takeLast(10).reversed()
            val resolvedRealWallet = domBalance ?: prev.realWalletBalance ?: runtime?.lastKnownBalance?.takeIf { it > MoneyMath.ZERO }
            prev.copy(
                iframeConnected = prev.iframeConnected || event.detectedGame,
                betPanelReady = prev.betPanelReady || (event.detectedGame && event.betPanelReady),
                phase = if (event.detectedGame) event.phase else prev.phase,
                liveMultiplier = if (event.detectedGame) liveMult else prev.liveMultiplier,
                liveBalance = activeBalance,
                realWalletBalance = resolvedRealWallet,
                recentMultipliers = displayHistory,
                isReconnecting = event.isReconnecting,
                isAbnormalGame = event.isAbnormalGame,
                gameAlertMessage = event.gameAlertMessage,
                lastEventMessage = when {
                    event.isAbnormalGame -> "Game alert: ${event.gameAlertMessage ?: "Abnormal game popup detected — tap OK & relaunch."}"
                    event.isReconnecting -> "Game connection interrupted — keep-alive paused while reconnecting…"
                    event.detectedGame && prev.lastEventMessage.contains("iframe attached", ignoreCase = true) && displayHistory.isNotEmpty() ->
                        "Live telemetry active • ${displayHistory.size} rounds captured"
                    else -> prev.lastEventMessage
                },
                lastTelemetryAtMs = nowMs
            )
        }

        if (!event.detectedGame) return
        if (runtime == null || strategy == null) return

        // Deferred Game UI Setup: as soon as the crash bet panel finishes rendering (after splash screen)
        // or the tab auto-switches to REAL while armed, configure Auto + Auto Cash Out once automatically.
        val isPanelReadyNow = event.betPanelReady || _liveTelemetry.value[tabId]?.betPanelReady == true
        if (runtime.isRunning == 1 &&
            mode == ExecutionMode.REAL &&
            isPanelReadyNow &&
            autoCashoutVerifiedByTab[tabId] != true &&
            (switchedToRealNow || autoConfiguredOnReadyTabs.putIfAbsent(tabId, true) == null)
        ) {
            autoConfiguredOnReadyTabs[tabId] = true
            externalScope.launch {
                configureGameUiForTab(tabId, allowWhenDisarmed = false)
            }
        }

        // Phase 4 Crash Recovery: Reconcile any interrupted PENDING journal rows once on first real DOM balance
        if (domBalance != null && domBalance > MoneyMath.ZERO && reconciledTabs.putIfAbsent(tabId, true) == null) {
            val recovery = crashRecoveryReconciler.reconcileTabOnLoad(tabId, domBalance, nowMs)
            when (recovery) {
                is RecoveryOutcome.NothingToRecover -> Unit
                is RecoveryOutcome.AutoResumed -> {
                    logEvent(tabId, nowMs, recovery.summary, isError = false)
                    refreshSnapshotFromDb(tabId, statusOverride = recovery.summary)
                    return
                }
                is RecoveryOutcome.RequiresUserConfirmation -> {
                    logEvent(tabId, nowMs, recovery.summary, isError = true)
                    refreshSnapshotFromDb(tabId, statusOverride = recovery.summary)
                    return
                }
            }
        }

        val extra = progressionCalculator.parseExtra(strategy.extraConfigJson)

        // Sync fresh DOM wallet balance & history strip into Room when in REAL mode or history changed
        val persistedHistoryJson = buildHistoryJson(if (domHistory.isNotEmpty()) domHistory else historyBuffer.takeLast(20).reversed())
        val syncedBalance = if (mode == ExecutionMode.REAL && domBalance != null) domBalance else runtime.lastKnownBalance
        val latestRuntime = if (syncedBalance.compareTo(runtime.lastKnownBalance) != 0 || persistedHistoryJson != runtime.recentMultipliersJson) {
            val updated = runtime.copy(
                lastKnownBalance = syncedBalance,
                recentMultipliersJson = persistedHistoryJson,
                updatedAt = nowMs
            )
            database.workspaceDao().upsertRuntimeState(updated)
            updated
        } else {
            runtime
        }

        val prevPhase = lastPhaseByTab.put(tabId, event.phase)

        // 1. WAITING EDGE -> Increment round counter, flush safe Step-1 edits, evaluate guards & dispatch
        if (event.phase == "WAITING" && prevPhase != "WAITING") {
            multiTabOrchestrator.incrementRoundCounter(tabId)
            var activeRuntime = latestRuntime
            var activeStrategy = strategy
            var activeExtra = extra

            if (activeRuntime.isRunning == 1 && activeRuntime.needsResumeConfirmation == 0) {
                val flushed = multiTabOrchestrator.flushPendingEditsOnStep1Boundary(tabId)
                if (flushed) {
                    activeRuntime = database.workspaceDao().getRuntimeState(tabId) ?: activeRuntime
                    activeStrategy = database.strategyDao().getById(activeRuntime.strategyId) ?: activeStrategy
                    activeExtra = progressionCalculator.parseExtra(activeStrategy.extraConfigJson)
                    autoConfiguredOnReadyTabs.remove(tabId)
                    autoCashoutVerifiedByTab.remove(tabId)
                    configuredStakeByTab.remove(tabId)
                    configuredAutoCashoutByTab.remove(tabId)
                    logEvent(tabId, nowMs, "Applied queued mid-cycle edits at Step 1 boundary", isError = false)
                }

                // Check time-based COOLDOWN_MINUTES cold-wave resume cleanly on WAITING
                if (activeRuntime.tabState == TabExecutionState.PARKED_COOLOFF.name &&
                    activeExtra.coldResumeMode.equals("COOLDOWN_MINUTES", ignoreCase = true)
                ) {
                    val resumeEval = triggerEvaluator.evaluateColdWaveResume(
                        strategy = activeStrategy,
                        extra = activeExtra,
                        latestCrash = lastCrashByTab[tabId],
                        currentConsecutiveClears = activeRuntime.consecutiveClears,
                        cooloffRoundsRemaining = activeRuntime.cooloffRoundsRemaining,
                        cooloffUntilMs = activeRuntime.cooloffUntilMs,
                        nowMs = nowMs
                    )
                    if (resumeEval.isReadyToResume) {
                        val resetStep = activeExtra.coldResumeStepPolicy.equals("RESET_TO_STEP_1", ignoreCase = true)
                        val resumedStep = if (resetStep) 1 else activeRuntime.currentStep
                        val resumedStake = if (resetStep) MoneyMath.clampStake(activeStrategy.baseStake) else activeRuntime.currentStake
                        val resumedState = if (resetStep) TabExecutionState.SCOUTING.name else TabExecutionState.READY_TO_RESUME.name
                        database.workspaceDao().transitionTabState(
                            tabId = tabId,
                            newTabState = resumedState,
                            currentStep = resumedStep,
                            currentStake = resumedStake,
                            cooloffRoundsRemaining = 0,
                            cooloffUntilMs = 0L,
                            consecutiveClears = 0,
                            nowMs = nowMs
                        )
                        activeRuntime = database.workspaceDao().getRuntimeState(tabId) ?: activeRuntime
                        logEvent(tabId, nowMs, "Cold-Wave cooldown elapsed — resuming at Step $resumedStep", isError = false)
                        realtimeManager?.emitStateEvent(
                            eventType = "COLD_WAVE_RESUMED",
                            status = "RUNNING",
                            providerId = activeRuntime.providerId,
                            gameId = activeRuntime.gameId,
                            strategyName = activeStrategy.name,
                            executionMode = mode.name,
                            message = "Cold-Wave cooldown elapsed — Step $resumedStep ready"
                        )
                    }
                }

                evaluateAndExecuteWaitingEntry(
                    tabId = tabId,
                    runtime = activeRuntime,
                    strategy = activeStrategy,
                    extra = activeExtra,
                    mode = mode,
                    domBalance = domBalance,
                    activeBalance = activeBalance,
                    historyWindow = historyBuffer.toList(),
                    nowMs = nowMs
                )
            } else {
                publishSnapshot(
                    tabId = tabId,
                    runtime = activeRuntime,
                    strategy = activeStrategy,
                    extra = activeExtra,
                    mode = mode,
                    phase = event.phase,
                    liveMult = liveMult,
                    activeBalance = activeBalance,
                    statusLog = if (activeRuntime.needsResumeConfirmation == 1) {
                        "Paused — Confirm resume after desync/interruption"
                    } else {
                        "Standby — Tap Arm to start automation"
                    },
                    nowMs = nowMs
                )
            }
            return
        }

        // 2. RUNNING -> Stream live multiplier tick to HUD
        if (event.phase == "RUNNING") {
            publishSnapshot(
                tabId = tabId,
                runtime = latestRuntime,
                strategy = strategy,
                extra = extra,
                mode = mode,
                phase = event.phase,
                liveMult = liveMult,
                activeBalance = activeBalance,
                statusLog = _snapshots.value[tabId]?.statusLog ?: "Round flying @ ${MoneyMath.formatMultiplier(liveMult)}",
                nowMs = nowMs
            )
            return
        }

        // 3. CRASHED EDGE -> Settle any pending journal bets atomically, or update trigger streak & cooldown
        if (event.phase == "CRASHED" && prevPhase != "CRASHED") {
            dispatchedThisRound.remove(tabId)
            domBetSubmittedThisRound.remove(tabId)
            lastCrashByTab[tabId] = liveMult
            historyBuffer.add(liveMult)
            while (historyBuffer.size > MAX_ROLLING_HISTORY) {
                historyBuffer.removeAt(0)
            }

            settleCrashedRound(
                tabId = tabId,
                runtime = latestRuntime,
                strategy = strategy,
                extra = extra,
                mode = mode,
                crashOdds = liveMult,
                domBalance = domBalance,
                historyBuffer = historyBuffer.toList(),
                nowMs = nowMs
            )
        }
    }

    private suspend fun evaluateAndExecuteWaitingEntry(
        tabId: String,
        runtime: BotRuntimeStateEntity,
        strategy: StrategyEntity,
        extra: ExtraStrategyConfig,
        mode: ExecutionMode,
        domBalance: BigDecimal?,
        activeBalance: BigDecimal,
        historyWindow: List<BigDecimal>,
        nowMs: Long
    ) {
        if (dispatchedThisRound.putIfAbsent(tabId, true) != null) return

        // Guard 0a: Watchdog Stall Pause
        if (watchdogPausedTabs[tabId] == true) {
            dispatchedThisRound.remove(tabId)
            return
        }

        val prefs = preferencesRepository.getSnapshot()

        // Guard 0b: Natural Break Rule (anti-detection 2-4 minute pause after every N rounds)
        val breakUntil = naturalBreakUntilMs[tabId]
        if (prefs.naturalBreakEnabled && breakUntil != null) {
            if (nowMs < breakUntil) {
                dispatchedThisRound.remove(tabId)
                val remainingSec = ((breakUntil - nowMs) / 1000L).coerceAtLeast(1L)
                val msg = "Natural Break active (${remainingSec}s remaining) — anti-detection pause"
                publishSnapshot(tabId, runtime, strategy, extra, mode, "WAITING", MoneyMath.ONE, activeBalance, msg, nowMs)
                return
            } else {
                naturalBreakUntilMs.remove(tabId)
                logEvent(tabId, nowMs, "Natural Break completed — resuming entries", isError = false)
            }
        }

        // Guard 1: Balance Desync Guard (REAL mode only)
        val desyncResult = desyncGuard.verify(
            executionMode = mode,
            guardEnabled = prefs.balanceDesyncGuard,
            expectedBalance = runtime.lastKnownBalance,
            actualDomBalance = domBalance
        )
        if (desyncResult is DesyncCheckResult.DesyncDetected) {
            dispatchedThisRound.remove(tabId)
            val pausedRuntime = runtime.copy(
                isRunning = 0,
                needsResumeConfirmation = 1,
                lastKnownBalance = desyncResult.actualBalance,
                updatedAt = nowMs
            )
            database.workspaceDao().upsertRuntimeState(pausedRuntime)
            val msg = "DESYNC GUARD • Expected ${MoneyMath.formatNaira(desyncResult.expectedBalance)}, saw ${MoneyMath.formatNaira(desyncResult.actualBalance)} (Δ ${MoneyMath.formatNaira(desyncResult.discrepancy)}). Bot paused."
            logEvent(tabId, nowMs, msg, isError = true)
            realtimeManager?.emitStateEvent(
                eventType = "DESYNC_PAUSED",
                status = "PAUSED",
                providerId = runtime.providerId,
                gameId = runtime.gameId,
                strategyName = strategy.name,
                executionMode = mode.name,
                liveBalance = desyncResult.actualBalance.toPlainString(),
                sessionProfit = pausedRuntime.sessionProfit.toPlainString(),
                message = msg
            )
            publishSnapshot(
                tabId = tabId,
                runtime = pausedRuntime,
                strategy = strategy,
                extra = extra,
                mode = mode,
                phase = "WAITING",
                liveMult = MoneyMath.ONE,
                activeBalance = desyncResult.actualBalance,
                statusLog = msg,
                nowMs = nowMs
            )
            return
        }

        // Guard 2: 1.00x Instant-Crash Skip
        if (triggerEvaluator.shouldSkipInstantCrash(strategy, lastCrashByTab[tabId])) {
            dispatchedThisRound.remove(tabId)
            val msg = "Skipped entry after 1.00x instant crash"
            logEvent(tabId, nowMs, msg, isError = false)
            publishSnapshot(tabId, runtime, strategy, extra, mode, "WAITING", MoneyMath.ONE, activeBalance, msg, nowMs)
            return
        }

        // Guard 3: Loss Cooldown (bypassed during active immediate next-round recovery steps > 1)
        if (runtime.currentStep <= 1 && runtime.cooldownRemaining > 0) {
            dispatchedThisRound.remove(tabId)
            val msg = "Loss cooldown active (${runtime.cooldownRemaining} round(s) remaining)"
            logEvent(tabId, nowMs, msg, isError = false)
            publishSnapshot(tabId, runtime, strategy, extra, mode, "WAITING", MoneyMath.ONE, activeBalance, msg, nowMs)
            return
        }

        // Guard 4: Volatility Meta-Filter (do not stall mid-recovery if step > 1)
        if (runtime.currentStep <= 1 && !triggerEvaluator.passesVolatilityFilter(
                recentMultipliers = historyWindow,
                strategy = strategy,
                extra = extra,
                globalVolatilityPauseEnabled = prefs.coldStreakVolatilityPause
            )
        ) {
            dispatchedThisRound.remove(tabId)
            val msg = "Volatility Pause • Cold streak (< ${extra.volatilityMinHitRatePercent}% hit rate over ${extra.volatilityLookbackRounds} rounds)"
            logEvent(tabId, nowMs, msg, isError = false)
            publishSnapshot(tabId, runtime, strategy, extra, mode, "WAITING", MoneyMath.ONE, activeBalance, msg, nowMs)
            return
        }

        // Guard 5: Entry Trigger Condition (active recovery steps bypass initial streak wait)
        val entryArmed = runtime.currentStep > 1 ||
            strategy.consecutiveRounds == 0 ||
            runtime.triggerStreakCount >= strategy.consecutiveRounds
        if (!entryArmed) {
            dispatchedThisRound.remove(tabId)
            val dirSymbol = if (extra.triggerDirection.equals("ABOVE", true)) "≥" else "<"
            val msg = "Observing trigger ${runtime.triggerStreakCount}/${strategy.consecutiveRounds} $dirSymbol ${MoneyMath.formatMultiplier(strategy.waitBelowOdds)}"
            publishSnapshot(tabId, runtime, strategy, extra, mode, "WAITING", MoneyMath.ONE, activeBalance, msg, nowMs)
            return
        }

        // Guard 5a: Multi-Tab Arbitration, Deep-Ladder Valve, 1-Round Expiry & Jitter Spacing
        val orchConfig = multiTabOrchestrator.getOrSeedConfig()
        val allRunningStates = database.workspaceDao().getRunningStates()
        when (val permit = multiTabOrchestrator.evaluateDispatchPermit(tabId, runtime, allRunningStates, orchConfig)) {
            is DispatchPermit.Denied -> {
                dispatchedThisRound.remove(tabId)
                var updatedRuntime = runtime
                if (permit.expired) {
                    updatedRuntime = runtime.copy(
                        triggerStreakCount = 0,
                        signalValidUntilRound = 0L,
                        tabState = TabExecutionState.SCOUTING.name,
                        updatedAt = nowMs
                    )
                    database.workspaceDao().upsertRuntimeState(updatedRuntime)
                    logEvent(tabId, nowMs, permit.reason, isError = false)
                    realtimeManager?.emitStateEvent(
                        eventType = "TRIGGER_EXPIRED",
                        status = "RUNNING",
                        providerId = runtime.providerId,
                        gameId = runtime.gameId,
                        strategyName = strategy.name,
                        executionMode = mode.name,
                        message = permit.reason
                    )
                }
                publishSnapshot(tabId, updatedRuntime, strategy, extra, mode, "WAITING", MoneyMath.ONE, activeBalance, permit.reason, nowMs)
                return
            }
            is DispatchPermit.Allowed -> Unit
        }

        // Build concrete panel wager(s)
        val plannedBets = progressionCalculator.buildPlannedBets(
            strategy = strategy,
            currentStep = runtime.currentStep,
            currentStake = runtime.currentStake
        )
        val totalStakeRequired = plannedBets.fold(MoneyMath.ZERO) { acc, b -> acc.add(b.stake) }

        // Guard 5b: Hard Stop-Loss Pre-Bet Guard (never place a recovery stake that breaches Stop-Loss)
        val negativeStopLoss = strategy.stopLoss.negate()
        val projectedLossIfLost = runtime.sessionProfit.subtract(totalStakeRequired)
            .setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
        if (runtime.sessionProfit <= negativeStopLoss || projectedLossIfLost < negativeStopLoss) {
            dispatchedThisRound.remove(tabId)
            val haltedRuntime = runtime.copy(
                isRunning = 0,
                currentStep = 1,
                currentStake = MoneyMath.clampStake(strategy.baseStake),
                triggerStreakCount = 0,
                updatedAt = nowMs
            )
            database.workspaceDao().upsertRuntimeState(haltedRuntime)
            val msg = if (runtime.sessionProfit <= negativeStopLoss) {
                "ABORTED • Stop-Loss reached (${MoneyMath.formatNaira(runtime.sessionProfit, true)}) — bot halted"
            } else {
                "ABORTED • Stop-Loss guard: Step ${runtime.currentStep} stake (${MoneyMath.formatNaira(totalStakeRequired)}) would breach -${MoneyMath.formatNaira(strategy.stopLoss)} limit"
            }
            logEvent(tabId, nowMs, msg, isError = true)
            realtimeManager?.emitStateEvent(
                eventType = "STOP_LOSS_HIT",
                status = "PAUSED",
                providerId = runtime.providerId,
                gameId = runtime.gameId,
                strategyName = strategy.name,
                executionMode = mode.name,
                liveBalance = activeBalance.toPlainString(),
                sessionProfit = haltedRuntime.sessionProfit.toPlainString(),
                message = msg
            )
            publishSnapshot(tabId, haltedRuntime, strategy, extra, mode, "WAITING", MoneyMath.ONE, activeBalance, msg, nowMs)
            return
        }

        // Guard 6: Sufficient Balance Check
        if (activeBalance > MoneyMath.ZERO && totalStakeRequired > activeBalance) {
            dispatchedThisRound.remove(tabId)
            val pausedRuntime = runtime.copy(isRunning = 0, updatedAt = nowMs)
            database.workspaceDao().upsertRuntimeState(pausedRuntime)
            val msg = "ABORTED • Insufficient balance (${MoneyMath.formatNaira(activeBalance)} < ${MoneyMath.formatNaira(totalStakeRequired)}) — Bot paused"
            logEvent(tabId, nowMs, msg, isError = true)
            publishSnapshot(tabId, pausedRuntime, strategy, extra, mode, "WAITING", MoneyMath.ONE, activeBalance, msg, nowMs)
            return
        }

        // CRITICAL: Write PENDING journal rows & transition to ACTIVE_CYCLE BEFORE dispatching DOM click!
        val journalRows = plannedBets.map { bet ->
            InFlightBetJournalEntity(
                betId = "bet_${UUID.randomUUID().toString().take(12)}",
                tabId = tabId,
                roundTimestamp = nowMs,
                stake = bet.stake,
                targetOdds = bet.targetOdds,
                panel = bet.panel,
                balanceBefore = activeBalance,
                executionMode = mode.name,
                status = "PENDING",
                resolvedAt = null
            )
        }
        database.workspaceDao().upsertPendingBets(journalRows)
        val activeRuntime = runtime.copy(
            tabState = TabExecutionState.ACTIVE_CYCLE.name,
            signalValidUntilRound = 0L,
            updatedAt = nowMs
        )
        database.workspaceDao().upsertRuntimeState(activeRuntime)

        if (mode == ExecutionMode.REAL) {
            val tab = database.workspaceDao().getTabById(tabId)
            val gameId = tab?.gameId ?: runtime.gameId
            val providerId = tab?.providerId ?: runtime.providerId
            val profileHint = GameUiControlRegistry.resolveProfileHint(
                gameId = gameId,
                iframeUrl = _liveTelemetry.value[tabId]?.iframeUrl
            )
            val timingPlan = GameUiControlRegistry.nextTimingPlan(lastEntryDelayMsByTab[tabId])
            lastEntryDelayMsByTab[tabId] = timingPlan.entryDelayMs

            var anyDispatched = false
            val cancelledIds = mutableListOf<String>()
            journalRows.forEachIndexed { idx, journal ->
                val bet = plannedBets[idx]
                val prevOdds = configuredAutoCashoutByTab[tabId]
                val needsVerifyCashout = autoCashoutVerifiedByTab[tabId] != true ||
                    prevOdds == null ||
                    prevOdds.compareTo(bet.targetOdds) != 0
                val panelDelayMs = if (idx == 0) timingPlan.entryDelayMs else (timingPlan.entryDelayMs + 420)
                lastDispatchedStakeByTab[tabId] = bet.stake to timingPlan
                val sent = tabManager.executeAutomation(
                    GameCommand(
                        tabId = tabId,
                        command = "PLACE_BET",
                        panel = bet.panel,
                        stake = bet.stake.toDouble(),
                        autoCashout = bet.targetOdds.toDouble(),
                        profileHint = profileHint,
                        entryDelayMs = panelDelayMs,
                        charDelayMs = timingPlan.charDelayMs,
                        preClickPauseMs = timingPlan.preClickPauseMs,
                        verifyAutoCashout = needsVerifyCashout,
                        ensureAutoBetOff = true
                    )
                )
                if (sent) {
                    anyDispatched = true
                } else {
                    cancelledIds.add(journal.betId)
                }
            }

            // Tier-3 Calibrated Native Fallback if WebExtension port wasn't attached
            if (!anyDispatched && calibratedGameUiFallback?.hasCalibratedControls(providerId, gameId) == true) {
                cancelledIds.clear()
                anyDispatched = true
                val primaryBet = plannedBets.first()
                gameUiProfileByTab[tabId] = GameUiControlRegistry.profileDisplayName(GameUiControlRegistry.PROFILE_CALIBRATED_NATIVE)
                launchCalibratedBetFallback(
                    tabId = tabId,
                    providerId = providerId,
                    gameId = gameId,
                    stake = primaryBet.stake,
                    timingPlan = timingPlan
                )
            }

            if (cancelledIds.isNotEmpty()) {
                cancelledIds.forEach { id ->
                    database.workspaceDao().resolvePendingBet(id, "CANCELLED", nowMs)
                }
            }
            if (!anyDispatched) {
                dispatchedThisRound.remove(tabId)
                lastDispatchedStakeByTab.remove(tabId)
                val msg = "Bridge port offline — skipped REAL entry"
                logEvent(tabId, nowMs, msg, isError = true)
                publishSnapshot(tabId, runtime, strategy, extra, mode, "WAITING", MoneyMath.ONE, activeBalance, msg, nowMs)
                return
            }
            val desc = plannedBets.joinToString(" + ") {
                "P${it.panel} ${MoneyMath.formatNaira(it.stake)}@${MoneyMath.formatMultiplier(it.targetOdds)}"
            }
            val stepTag = if (runtime.currentStep > 1) "Recovery Step ${runtime.currentStep}/${strategy.maxSteps}" else "Step 1"
            val delaySec = String.format("%.1fs", timingPlan.entryDelayMs / 1000.0)
            val msg = "REAL Entry ($stepTag • +$delaySec) • $desc"
            logEvent(tabId, nowMs, msg, isError = false)
            realtimeManager?.emitStateEvent(
                eventType = "BET_PLACED",
                status = "RUNNING",
                providerId = runtime.providerId,
                gameId = runtime.gameId,
                strategyName = strategy.name,
                executionMode = mode.name,
                liveBalance = activeBalance.toPlainString(),
                sessionProfit = runtime.sessionProfit.toPlainString(),
                message = msg
            )
            publishSnapshot(tabId, runtime, strategy, extra, mode, "WAITING", MoneyMath.ONE, activeBalance, msg, nowMs)
        } else {
            // PAPER Mode: ZERO DOM clicks — simulate cleanly against live GeckoView crash outcome
            val desc = plannedBets.joinToString(" + ") {
                "P${it.panel} ${MoneyMath.formatNaira(it.stake)}@${MoneyMath.formatMultiplier(it.targetOdds)}"
            }
            val stepTag = if (runtime.currentStep > 1) "Recovery Step ${runtime.currentStep}/${strategy.maxSteps}" else "Step 1"
            val msg = "PAPER Entry ($stepTag) • $desc [No DOM Click]"
            logEvent(tabId, nowMs, msg, isError = false)
            publishSnapshot(tabId, runtime, strategy, extra, mode, "WAITING", MoneyMath.ONE, activeBalance, msg, nowMs)
        }
    }

    private suspend fun settleCrashedRound(
        tabId: String,
        runtime: BotRuntimeStateEntity,
        strategy: StrategyEntity,
        extra: ExtraStrategyConfig,
        mode: ExecutionMode,
        crashOdds: BigDecimal,
        domBalance: BigDecimal?,
        historyBuffer: List<BigDecimal>,
        nowMs: Long
    ) {
        val pendingBets = database.workspaceDao().getPendingBetsForTab(tabId)
        val persistedHistoryJson = buildHistoryJson(historyBuffer.takeLast(20).reversed())

        val isInstantCrash = crashOdds.compareTo(MoneyMath.INSTANT_CRASH_ODDS) <= 0
        val observedStreak = if (strategy.skipInstantCrash == 1 && isInstantCrash) {
            runtime.triggerStreakCount
        } else {
            triggerEvaluator.updateStreak(
                currentStreak = runtime.triggerStreakCount,
                lastCrash = crashOdds,
                waitThreshold = strategy.waitBelowOdds,
                direction = extra.triggerDirection
            )
        }

        if (pendingBets.isEmpty()) {
            val decrementedCooldown = (runtime.cooldownRemaining - 1).coerceAtLeast(0)
            val activeBalance = when (mode) {
                ExecutionMode.PAPER -> paperBalanceByTab.computeIfAbsent(tabId) { DEFAULT_PAPER_BALANCE }
                ExecutionMode.REAL -> domBalance ?: runtime.lastKnownBalance
            }
            val orchConfig = multiTabOrchestrator.getOrSeedConfig()

            if (runtime.tabState == TabExecutionState.PARKED_COOLOFF.name && runtime.isRunning == 1) {
                val resumeEval = triggerEvaluator.evaluateColdWaveResume(
                    strategy = strategy,
                    extra = extra,
                    latestCrash = crashOdds,
                    currentConsecutiveClears = runtime.consecutiveClears,
                    cooloffRoundsRemaining = runtime.cooloffRoundsRemaining,
                    cooloffUntilMs = runtime.cooloffUntilMs,
                    nowMs = nowMs
                )
                val updatedRuntime = if (resumeEval.isReadyToResume) {
                    val resetStep = extra.coldResumeStepPolicy.equals("RESET_TO_STEP_1", ignoreCase = true)
                    val resumedStep = if (resetStep) 1 else runtime.currentStep
                    val resumedStake = if (resetStep) MoneyMath.clampStake(strategy.baseStake) else runtime.currentStake
                    val resumedState = if (resetStep) TabExecutionState.SCOUTING.name else TabExecutionState.READY_TO_RESUME.name
                    runtime.copy(
                        tabState = resumedState,
                        currentStep = resumedStep,
                        currentStake = resumedStake,
                        cooloffRoundsRemaining = 0,
                        cooloffUntilMs = 0L,
                        consecutiveClears = 0,
                        recentMultipliersJson = persistedHistoryJson,
                        lastKnownBalance = if (mode == ExecutionMode.REAL) activeBalance else runtime.lastKnownBalance,
                        updatedAt = nowMs
                    )
                } else {
                    runtime.copy(
                        consecutiveClears = resumeEval.consecutiveClears,
                        cooloffRoundsRemaining = resumeEval.cooloffRoundsRemaining,
                        recentMultipliersJson = persistedHistoryJson,
                        lastKnownBalance = if (mode == ExecutionMode.REAL) activeBalance else runtime.lastKnownBalance,
                        updatedAt = nowMs
                    )
                }
                database.workspaceDao().upsertRuntimeState(updatedRuntime)
                val msg = "Crash @ ${MoneyMath.formatMultiplier(crashOdds)} • ${resumeEval.statusSummary}"
                logEvent(tabId, nowMs, msg, isError = false)
                if (resumeEval.isReadyToResume) {
                    realtimeManager?.emitStateEvent(
                        eventType = "COLD_WAVE_RESUMED",
                        status = "RUNNING",
                        providerId = runtime.providerId,
                        gameId = runtime.gameId,
                        strategyName = strategy.name,
                        executionMode = mode.name,
                        message = msg
                    )
                }
                publishSnapshot(tabId, updatedRuntime, strategy, extra, mode, "CRASHED", crashOdds, activeBalance, msg, nowMs)
                return
            }

            val stampExpiryRound = if (runtime.isRunning == 1 &&
                runtime.currentStep <= 1 &&
                strategy.consecutiveRounds > 0 &&
                observedStreak >= strategy.consecutiveRounds &&
                runtime.signalValidUntilRound == 0L
            ) {
                multiTabOrchestrator.currentRoundIndex(tabId) + orchConfig.signalExpiryRounds.coerceIn(1, 3)
            } else {
                runtime.signalValidUntilRound
            }

            val updatedRuntime = runtime.copy(
                triggerStreakCount = observedStreak,
                cooldownRemaining = decrementedCooldown,
                signalValidUntilRound = stampExpiryRound,
                recentMultipliersJson = persistedHistoryJson,
                lastKnownBalance = if (mode == ExecutionMode.REAL) activeBalance else runtime.lastKnownBalance,
                updatedAt = nowMs
            )
            database.workspaceDao().upsertRuntimeState(updatedRuntime)
            val dirSymbol = if (extra.triggerDirection.equals("ABOVE", true)) "≥" else "<"
            val msg = "Crash @ ${MoneyMath.formatMultiplier(crashOdds)} • Trigger $observedStreak/${strategy.consecutiveRounds} ($dirSymbol${MoneyMath.formatMultiplier(strategy.waitBelowOdds)})"
            logEvent(tabId, nowMs, msg, isError = false)
            publishSnapshot(tabId, updatedRuntime, strategy, extra, mode, "CRASHED", crashOdds, activeBalance, msg, nowMs)
            return
        }

        // Settle every pending panel bet (handles single-panel and Dual-Panel Hedge atomically)
        var roundNetPnl = MoneyMath.ZERO
        var anyPanelWon = false
        val resolvedJournals = mutableListOf<InFlightBetJournalEntity>()
        val ledgerEntries = mutableListOf<BetLedgerEntity>()

        val baselineBalance = when (mode) {
            ExecutionMode.PAPER -> paperBalanceByTab.computeIfAbsent(tabId) { DEFAULT_PAPER_BALANCE }
            ExecutionMode.REAL -> pendingBets.first().balanceBefore.takeIf { it > MoneyMath.ZERO }
                ?: domBalance
                ?: runtime.lastKnownBalance
        }
        var runningBalance = baselineBalance

        for (bet in pendingBets) {
            val panelWon = crashOdds >= bet.targetOdds
            if (panelWon) anyPanelWon = true
            val pnl = if (panelWon) {
                MoneyMath.computeWinPnl(bet.stake, bet.targetOdds)
            } else {
                MoneyMath.computeLossPnl(bet.stake)
            }
            roundNetPnl = roundNetPnl.add(pnl).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
            runningBalance = runningBalance.add(pnl).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)

            resolvedJournals.add(
                bet.copy(
                    status = if (panelWon) "CONFIRMED_WIN" else "CONFIRMED_LOSS",
                    resolvedAt = nowMs
                )
            )
            ledgerEntries.add(
                BetLedgerEntity(
                    id = "led_${UUID.randomUUID().toString().take(12)}",
                    tabId = tabId,
                    providerId = runtime.providerId,
                    gameId = runtime.gameId,
                    strategyId = strategy.id,
                    strategyName = strategy.name,
                    targetSplitId = runtime.targetSplitId,
                    executionMode = bet.executionMode,
                    timestamp = nowMs,
                    stake = bet.stake,
                    targetOdds = bet.targetOdds,
                    crashMultiplier = crashOdds,
                    result = if (panelWon) "WIN" else "LOSS",
                    pnl = pnl,
                    balanceAfter = runningBalance,
                    martingaleStep = runtime.currentStep,
                    syncedToCloud = 0
                )
            )
        }

        val roundNetWon = roundNetPnl >= MoneyMath.ZERO && anyPanelWon
        val prevWinStreak = winStreakByTab[tabId] ?: 0
        val progression = progressionCalculator.advanceAfterOutcome(
            strategy = strategy,
            currentStep = runtime.currentStep,
            currentStake = runtime.currentStake,
            currentWinStreak = prevWinStreak,
            roundWon = roundNetWon
        )
        winStreakByTab[tabId] = progression.nextWinStreak

        if (mode == ExecutionMode.PAPER) {
            paperBalanceByTab[tabId] = runningBalance
        }

        val newSessionProfit = runtime.sessionProfit.add(roundNetPnl).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
        val newDrawdown = minOf(runtime.sessionMaxDrawdown, newSessionProfit)
        val hitTakeProfit = newSessionProfit >= strategy.takeProfit
        val hitStopLoss = newSessionProfit <= strategy.stopLoss.negate()
        val hitMaxStepsAbort = progression.maxStepsExceeded && !roundNetWon

        val keepRunning = if (hitTakeProfit || hitStopLoss || hitMaxStepsAbort) 0 else runtime.isRunning
        val finalBalanceForDb = if (mode == ExecutionMode.REAL) runningBalance else runtime.lastKnownBalance

        val enterColdPause = !roundNetWon &&
            keepRunning == 1 &&
            triggerEvaluator.shouldEnterColdWavePause(
                strategy = strategy,
                extra = extra,
                stepJustLost = runtime.currentStep,
                recentMultipliersOldestFirst = historyBuffer
            )

        val nextTabState = when {
            keepRunning == 0 && hitStopLoss -> TabExecutionState.STOP_LOSS_HALTED.name
            keepRunning == 0 -> TabExecutionState.IDLE.name
            enterColdPause -> TabExecutionState.PARKED_COOLOFF.name
            progression.nextStep > 1 -> TabExecutionState.ACTIVE_CYCLE.name
            else -> TabExecutionState.SCOUTING.name
        }
        val nextCooloffRounds = if (enterColdPause && extra.coldResumeMode.equals("COOLDOWN_ROUNDS", true)) {
            extra.coldCooldownRounds.coerceAtLeast(1)
        } else {
            0
        }
        val nextCooloffUntilMs = if (enterColdPause && extra.coldResumeMode.equals("COOLDOWN_MINUTES", true)) {
            nowMs + (extra.coldCooldownMinutes.coerceAtLeast(1) * 60_000L)
        } else {
            0L
        }

        val updatedRuntime = runtime.copy(
            currentStep = progression.nextStep,
            currentStake = progression.nextStake,
            triggerStreakCount = if (progression.resetTriggerStreak) 0 else observedStreak,
            cooldownRemaining = if (progression.applyCooldown) strategy.lossCooldownRounds else 0,
            recentMultipliersJson = persistedHistoryJson,
            sessionProfit = newSessionProfit,
            sessionMaxDrawdown = newDrawdown,
            deepestStepReached = maxOf(runtime.deepestStepReached, runtime.currentStep),
            isRunning = keepRunning,
            tabState = nextTabState,
            cooloffRoundsRemaining = nextCooloffRounds,
            cooloffUntilMs = nextCooloffUntilMs,
            consecutiveClears = 0,
            signalValidUntilRound = 0L,
            lastKnownBalance = finalBalanceForDb,
            updatedAt = nowMs
        )

        // Atomic Room settlement: PAPER mode passes splitProfitDelta = null so real targets stay pristine!
        database.settleRoundAtomically(
            resolvedJournals = resolvedJournals,
            ledgerEntries = ledgerEntries,
            updatedRuntime = updatedRuntime,
            targetSplitId = runtime.targetSplitId,
            splitProfitDelta = if (mode == ExecutionMode.REAL) roundNetPnl else null,
            nowMs = nowMs
        )

        if (enterColdPause) {
            multiTabOrchestrator.onTabParkedCooloff(tabId)
        } else if (progression.nextStep <= 1 || keepRunning == 0) {
            multiTabOrchestrator.onTabCycleClosed(tabId)
        }

        // Flush any queued mid-cycle edits cleanly right after returning to Step 1
        if (progression.nextStep <= 1) {
            multiTabOrchestrator.flushPendingEditsOnStep1Boundary(tabId)
        }

        // Phase 5 Natural Break Rule: track played rounds and schedule 2-4 min organic pause every N rounds
        // Never interrupt an active recovery sequence (nextStep > 1)
        val prefsForBreak = preferencesRepository.getSnapshot()
        val updatedRoundCount = (roundsPlayedByTab[tabId] ?: 0) + 1
        roundsPlayedByTab[tabId] = updatedRoundCount
        if (prefsForBreak.naturalBreakEnabled &&
            prefsForBreak.naturalBreakEveryRounds > 0 &&
            updatedRoundCount % prefsForBreak.naturalBreakEveryRounds == 0 &&
            keepRunning == 1 &&
            progression.nextStep <= 1
        ) {
            val breakDurationMs = Random.nextLong(NATURAL_BREAK_MIN_MS, NATURAL_BREAK_MAX_MS + 1L)
            naturalBreakUntilMs[tabId] = nowMs + breakDurationMs
            val breakMins = String.format("%.1f", breakDurationMs / 60_000.0)
            logEvent(tabId, nowMs, "Natural Break triggered after $updatedRoundCount rounds • Pausing ${breakMins}m", isError = false)
        }

        val orchConfig = multiTabOrchestrator.getOrSeedConfig()
        val fleetVerdict = if (mode == ExecutionMode.REAL) {
            multiTabOrchestrator.evaluateFleetAndSliceGuards(
                tabId = tabId,
                splitId = runtime.targetSplitId,
                runtime = updatedRuntime,
                config = orchConfig,
                nowMs = nowMs
            )
        } else {
            FleetRiskVerdict.Continue
        }

        val portfolioEval = if (mode == ExecutionMode.REAL && fleetVerdict is FleetRiskVerdict.Continue) {
            targetPortfolioManager.evaluateAfterRealSettlement(
                tabId = tabId,
                splitId = runtime.targetSplitId,
                nowMs = nowMs
            )
        } else {
            PortfolioEvaluation.Continue
        }

        val finalRuntimeAfterPortfolio = when {
            fleetVerdict is FleetRiskVerdict.FleetStopLossEmergencyStop -> {
                tabManager.broadcastEmergencyCashout()
                onEmergencyStop(_snapshots.value.keys.toList(), "FLEET STOP-LOSS HIT (${MoneyMath.formatNaira(fleetVerdict.fleetPnl)})")
                updatedRuntime.copy(isRunning = 0, tabState = TabExecutionState.STOP_LOSS_HALTED.name)
            }
            fleetVerdict is FleetRiskVerdict.FleetTargetHit -> {
                onAllBotsPaused(_snapshots.value.keys.toList())
                updatedRuntime.copy(isRunning = 0, tabState = TabExecutionState.IDLE.name)
            }
            fleetVerdict is FleetRiskVerdict.AccountStopLossHalted -> {
                updatedRuntime.copy(isRunning = 0, tabState = TabExecutionState.STOP_LOSS_HALTED.name)
            }
            fleetVerdict is FleetRiskVerdict.AccountSliceLocked -> {
                updatedRuntime.copy(isRunning = 0, tabState = TabExecutionState.SLICE_LOCKED.name)
            }
            portfolioEval is PortfolioEvaluation.GlobalStopLossTripped -> {
                onAllBotsPaused(_snapshots.value.keys.toList())
                updatedRuntime.copy(isRunning = 0, tabState = TabExecutionState.STOP_LOSS_HALTED.name)
            }
            portfolioEval is PortfolioEvaluation.GlobalDailyTargetHit -> {
                onAllBotsPaused(_snapshots.value.keys.toList())
                updatedRuntime.copy(isRunning = 0, tabState = TabExecutionState.IDLE.name)
            }
            portfolioEval is PortfolioEvaluation.SplitTargetHit -> {
                if (portfolioEval.rotatedToTabId != null) {
                    pushActiveOtaSelectorsToTab(portfolioEval.rotatedToTabId)
                    refreshSnapshotFromDb(
                        portfolioEval.rotatedToTabId,
                        statusOverride = "Auto-rotated from ${portfolioEval.splitGameId} • Armed"
                    )
                }
                updatedRuntime.copy(isRunning = 0, tabState = TabExecutionState.SLICE_LOCKED.name)
            }
            else -> database.workspaceDao().getRuntimeState(tabId) ?: updatedRuntime
        }

        val summaryMsg = when {
            fleetVerdict is FleetRiskVerdict.FleetStopLossEmergencyStop ->
                "FLEET DAILY STOP-LOSS HIT (${MoneyMath.formatNaira(fleetVerdict.fleetPnl, true)}) • Fleet emergency stopped"
            fleetVerdict is FleetRiskVerdict.FleetTargetHit ->
                "FLEET DAILY TARGET HIT (${MoneyMath.formatNaira(fleetVerdict.fleetPnl, true)}) • All tabs locked"
            fleetVerdict is FleetRiskVerdict.AccountStopLossHalted ->
                "ACCOUNT STOP-LOSS HIT (${fleetVerdict.providerId}) • Tab halted" +
                    if (fleetVerdict.rebalancedRemainingSlices > 0) " (rebalanced ${fleetVerdict.rebalancedRemainingSlices} sibling slices)" else ""
            fleetVerdict is FleetRiskVerdict.AccountSliceLocked ->
                "PROFIT SLICE LOCKED (${fleetVerdict.providerId}) • Account parked cleanly"
            portfolioEval is PortfolioEvaluation.GlobalStopLossTripped ->
                "GLOBAL DAILY STOP-LOSS HIT (${MoneyMath.formatNaira(portfolioEval.drawdownAmount)}) • All bots halted safely"
            portfolioEval is PortfolioEvaluation.GlobalDailyTargetHit ->
                "DAILY TARGET COMPLETED (${MoneyMath.formatNaira(portfolioEval.currentAmount, true)}) • All bots locked"
            portfolioEval is PortfolioEvaluation.SplitTargetHit -> if (portfolioEval.rotatedToGameId != null) {
                "SPLIT TARGET HIT (${portfolioEval.splitGameId}) • Auto-locked & rotated → ${portfolioEval.rotatedToGameId}"
            } else {
                "SPLIT TARGET HIT (${portfolioEval.splitGameId}) • Auto-locked safely"
            }
            enterColdPause ->
                "COLD-WAVE PAUSE • Parked Step ${progression.nextStep} (${MoneyMath.formatNaira(progression.nextStake)}) until cooloff clears"
            hitTakeProfit -> "TAKE PROFIT HIT (${MoneyMath.formatNaira(newSessionProfit, true)}) • Session completed"
            hitStopLoss -> "ABORTED • STOP LOSS HIT (${MoneyMath.formatNaira(newSessionProfit, true)}) • Bot halted"
            hitMaxStepsAbort -> "ABORTED • Max recovery steps (${runtime.currentStep}/${strategy.maxSteps}) exhausted — Bot halted safely"
            roundNetWon -> "${mode.label} WIN @ ${MoneyMath.formatMultiplier(crashOdds)} (${MoneyMath.formatNaira(roundNetPnl, true)}) • Reset to Step 1 (${MoneyMath.formatNaira(progression.nextStake)})"
            progression.nextStep > 1 -> "${mode.label} LOSS @ ${MoneyMath.formatMultiplier(crashOdds)} (${MoneyMath.formatNaira(roundNetPnl)}) • Next-round Recovery Step ${progression.nextStep}/${strategy.maxSteps} (${MoneyMath.formatNaira(progression.nextStake)})"
            else -> "${mode.label} LOSS @ ${MoneyMath.formatMultiplier(crashOdds)} (${MoneyMath.formatNaira(roundNetPnl)}) • Next Step ${progression.nextStep}/${strategy.maxSteps} (${MoneyMath.formatNaira(progression.nextStake)})"
        }

        val isErrLog = fleetVerdict is FleetRiskVerdict.FleetStopLossEmergencyStop ||
            fleetVerdict is FleetRiskVerdict.AccountStopLossHalted ||
            portfolioEval is PortfolioEvaluation.GlobalStopLossTripped ||
            (!roundNetWon && portfolioEval is PortfolioEvaluation.Continue && !enterColdPause) ||
            hitStopLoss ||
            hitMaxStepsAbort

        logEvent(tabId, nowMs, summaryMsg, isError = isErrLog)
        publishSnapshot(
            tabId = tabId,
            runtime = finalRuntimeAfterPortfolio,
            strategy = strategy,
            extra = extra,
            mode = mode,
            phase = "CRASHED",
            liveMult = crashOdds,
            activeBalance = runningBalance,
            statusLog = summaryMsg,
            nowMs = nowMs
        )

        // Update zero-token GameTemperatureScorer metrics & discrete Ably events
        val consecutiveLosses = if (roundNetWon) 0 else (lossStreakByTab[tabId] ?: 0) + 1
        lossStreakByTab[tabId] = consecutiveLosses
        updateLocalTabTemperature(tabId, historyBuffer, finalRuntimeAfterPortfolio.triggerStreakCount, strategy)
        agentDecisionScheduler.recordRoundCompleted()

        val discreteEventType = when {
            fleetVerdict is FleetRiskVerdict.FleetStopLossEmergencyStop -> "EMERGENCY_STOP"
            fleetVerdict is FleetRiskVerdict.AccountStopLossHalted -> "STOP_LOSS_HIT"
            fleetVerdict is FleetRiskVerdict.FleetTargetHit -> "TARGET_HIT"
            fleetVerdict is FleetRiskVerdict.AccountSliceLocked -> "SLICE_LOCKED"
            enterColdPause -> "COLD_WAVE_PARKED"
            portfolioEval is PortfolioEvaluation.GlobalStopLossTripped -> "STOP_LOSS_HIT"
            portfolioEval is PortfolioEvaluation.GlobalDailyTargetHit -> "TARGET_HIT"
            portfolioEval is PortfolioEvaluation.SplitTargetHit -> "TARGET_HIT"
            hitStopLoss || hitMaxStepsAbort -> "STOP_LOSS_HIT"
            else -> "BET_SETTLED"
        }
        realtimeManager?.emitStateEvent(
            eventType = discreteEventType,
            status = if (finalRuntimeAfterPortfolio.isRunning == 1) "RUNNING" else "PAUSED",
            providerId = runtime.providerId,
            gameId = runtime.gameId,
            strategyName = strategy.name,
            executionMode = mode.name,
            liveBalance = runningBalance.toPlainString(),
            sessionProfit = finalRuntimeAfterPortfolio.sessionProfit.toPlainString(),
            message = summaryMsg
        )

        // Event-driven AI Agent wake-up check (runs asynchronously; never blocks local crash engine)
        val activeSplitCompleted = portfolioEval is PortfolioEvaluation.SplitTargetHit ||
            fleetVerdict is FleetRiskVerdict.AccountSliceLocked
        maybeEvaluateAgentWakeUp(
            activeTabId = tabId,
            consecutiveLosses = consecutiveLosses,
            activeSplitCompleted = activeSplitCompleted
        )
    }

    private fun updateLocalTabTemperature(
        tabId: String,
        historyBuffer: List<BigDecimal>,
        triggerStreak: Int,
        strategy: StrategyEntity?
    ) {
        val newestFirst = historyBuffer.asReversed().map { it.toDouble() }
        val scored = gameTemperatureScorer.score(
            tabId = tabId,
            recentMultipliers = newestFirst,
            currentTriggerStreak = triggerStreak,
            strategy = strategy
        )
        _tabTemperatures.update { it + (tabId to scored) }
    }

    private fun maybeEvaluateAgentWakeUp(
        activeTabId: String,
        consecutiveLosses: Int,
        activeSplitCompleted: Boolean
    ) {
        externalScope.launch {
            val prefs = preferencesRepository.getSnapshot()
            if (prefs.orchestratorMode != com.terbet.core.model.OrchestratorMode.LLM_AGENT) return@launch

            val allTemps = _tabTemperatures.value
            val activeTemp = allTemps[activeTabId]
            val passiveTemps = allTemps.values.filter { it.tabId != activeTabId }
            val decision = agentDecisionScheduler.evaluateWakeUp(
                activeTabMetrics = activeTemp,
                passiveTabMetrics = passiveTemps,
                consecutiveLossesOnActiveTab = consecutiveLosses,
                activeSplitJustCompleted = activeSplitCompleted
            )
            if (!decision.shouldWakeAgent) return@launch

            agentDecisionScheduler.markAgentCalled()
            val worldSnapshot = buildWorldStateSnapshot(
                autonomyMode = prefs.autonomyMode,
                martingaleSwitchPolicy = prefs.martingaleSwitchPolicy,
                userSteeringNote = decision.triggerReason
            ) ?: return@launch

            val decideResp = cloudRepository.requestAgentDecide(worldSnapshot).getOrNull() ?: return@launch
            val rawAction = decideResp.action
            val fromTabId = rawAction.fromTabId ?: rawAction.tabId ?: activeTabId
            val fromRuntime = database.workspaceDao().getRuntimeState(fromTabId)
            val fromHasPending = database.workspaceDao().getPendingBetsForTab(fromTabId).isNotEmpty()

            val verdict = localHardRiskValidator.validate(
                action = rawAction,
                context = LocalRiskValidationContext(
                    autonomyMode = AutonomyMode.fromRaw(prefs.autonomyMode),
                    martingaleSwitchPolicy = prefs.martingaleSwitchPolicy,
                    fromTabHasInFlightBet = fromHasPending,
                    fromTabCurrentStep = fromRuntime?.currentStep ?: 1,
                    knownOpenTabIds = tabManager.getOpenTabIds(),
                    knownStrategyIds = emptySet()
                )
            )

            when (verdict) {
                is LocalRiskVerdict.Rejected -> {
                    logEvent(activeTabId, System.currentTimeMillis(), "AI Action Blocked: ${verdict.reason}", isError = true)
                }
                is LocalRiskVerdict.RequireUserApproval -> {
                    _agentDecisionEvents.tryEmit(
                        AgentDecisionNotification(
                            action = verdict.sanitizedAction,
                            modelUsed = decideResp.modelUsed,
                            requiresUserApproval = true,
                            note = verdict.reason
                        )
                    )
                }
                is LocalRiskVerdict.ExecuteAuto -> {
                    executeValidatedMidGameAction(verdict.sanitizedAction)
                    _agentDecisionEvents.tryEmit(
                        AgentDecisionNotification(
                            action = verdict.sanitizedAction,
                            modelUsed = decideResp.modelUsed,
                            requiresUserApproval = false,
                            note = verdict.note
                        )
                    )
                }
            }
        }
    }

    suspend fun executeValidatedMidGameAction(action: MidGameActionDto) {
        val now = System.currentTimeMillis()
        when (action.command.uppercase()) {
            "SWITCH_TAB" -> {
                val fromId = action.fromTabId
                val toId = action.toTabId ?: return
                if (!fromId.isNullOrBlank() && fromId != toId) {
                    database.workspaceDao().disarmTabBot(fromId, now)
                    onBotPaused(fromId, "AI Agent rotated away: ${action.reason}")
                }
                database.workspaceDao().setActiveTab(toId)
                refreshSnapshotFromDb(toId, statusOverride = "AI Agent switched focus here")
            }
            "PAUSE_TAB" -> {
                val targetId = action.tabId ?: return
                database.workspaceDao().disarmTabBot(targetId, now)
                onBotPaused(targetId, "AI Agent paused tab: ${action.reason}")
            }
            "RESUME_TAB" -> {
                val targetId = action.tabId ?: return
                database.workspaceDao().armTabBot(targetId, now)
                onBotArmed(targetId, "AI Agent resumed tab: ${action.reason}")
            }
            "ASSIGN_STRATEGY" -> {
                val targetId = action.tabId ?: return
                val strategyId = action.strategyId ?: return
                val strategy = database.strategyDao().getById(strategyId) ?: return
                val runtime = database.workspaceDao().getRuntimeState(targetId) ?: return
                database.workspaceDao().upsertRuntimeState(
                    runtime.copy(
                        strategyId = strategy.id,
                        currentStep = 1,
                        currentStake = MoneyMath.clampStake(strategy.baseStake),
                        triggerStreakCount = 0,
                        cooldownRemaining = 0,
                        updatedAt = now
                    )
                )
                onStrategyAssigned(targetId, "AI Agent assigned ${strategy.name}: ${action.reason}")
            }
            "ADJUST_PARAMS" -> {
                val targetId = action.tabId ?: return
                val runtime = database.workspaceDao().getRuntimeState(targetId) ?: return
                val strategy = database.strategyDao().getById(runtime.strategyId) ?: return
                val updated = strategy.copy(
                    targetOdds = action.targetOdds?.let { MoneyMath.ngn(it) } ?: strategy.targetOdds,
                    consecutiveRounds = action.waitBelowRounds ?: strategy.consecutiveRounds,
                    lossCooldownRounds = action.lossCooldownRounds ?: action.cooldownRounds ?: strategy.lossCooldownRounds,
                    syncedToCloud = 0,
                    updatedAt = now
                )
                database.strategyDao().upsert(updated)
                logEvent(targetId, now, "AI Agent tuned params: ${action.reason}", isError = false)
                if (runtime.isRunning == 1) {
                    configureGameUiForTab(targetId)
                }
                refreshSnapshotFromDb(targetId, statusOverride = "AI Agent tuned strategy bounds")
            }
            else -> Unit
        }
    }

    suspend fun buildWorldStateSnapshot(
        autonomyMode: String,
        martingaleSwitchPolicy: String,
        userSteeringNote: String? = null
    ): WorldStateSnapshotDto? {
        val dailyTarget = database.targetDao().getActiveTargetForTimeframe(TargetTimeframe.DAILY.name)
        val runningStates = database.workspaceDao().getRunningStates()
        val openTabIds = (tabManager.getOpenTabIds() + runningStates.map { it.tabId }).distinct()
        val tabDtos = openTabIds.mapNotNull { tabId ->
            val tab = database.workspaceDao().getTabById(tabId) ?: return@mapNotNull null
            val rt = database.workspaceDao().getRuntimeState(tabId)
            val strat = rt?.let { database.strategyDao().getById(it.strategyId) }
            val split = rt?.targetSplitId?.let { database.targetDao().getSplitById(it) }
            val pending = database.workspaceDao().getPendingBetsForTab(tabId).isNotEmpty()
            val temp = _tabTemperatures.value[tabId]
            val recent = rollingHistoryByTab[tabId]?.takeLast(15)?.asReversed()?.map { it.toDouble() }.orEmpty()
            TabScoutStateDto(
                tabId = tabId,
                providerId = tab.providerId,
                gameId = tab.gameId,
                isActiveStaking = tab.isActiveTab == 1,
                isRunning = rt?.isRunning == 1,
                hasInFlightBet = pending,
                currentStep = rt?.currentStep ?: 1,
                maxSteps = strat?.maxSteps ?: 6,
                liveBalanceNgn = (_snapshots.value[tabId]?.activeBalance ?: rt?.lastKnownBalance ?: MoneyMath.ZERO).toDouble(),
                splitRemainingNgn = split?.let { it.allocatedAmount.subtract(it.currentAmount).max(MoneyMath.ZERO).toDouble() } ?: 0.0,
                assignedStrategyId = rt?.strategyId.orEmpty(),
                recentMultipliers = recent,
                cold1xCountLast10 = temp?.cold1xCountLast10 ?: 0,
                triggerProximityScore = temp?.triggerProximityScore ?: 0f
            )
        }
        return WorldStateSnapshotDto(
            autonomyMode = autonomyMode,
            dailyTargetNgn = (dailyTarget?.targetAmount ?: MoneyMath.ngn(10000)).toDouble(),
            dailyCurrentPnlNgn = (dailyTarget?.currentAmount ?: MoneyMath.ZERO).toDouble(),
            globalDailyStopLossNgn = (dailyTarget?.globalStopLoss ?: MoneyMath.ngn(5000)).toDouble(),
            martingaleSwitchPolicy = martingaleSwitchPolicy,
            openTabs = tabDtos,
            availableStrategyIds = listOf(
                "strat_triggered_martingale",
                "strat_recovery_ladder",
                "strat_paroli",
                "strat_dalembert",
                "strat_fibonacci",
                "strat_dual_hedge",
                "strat_flat_sniping",
                "strat_volatility_pause"
            ),
            userSteeringNote = userSteeringNote
        )
    }

    // --- Public Lifecycle & Control Hooks (called by TerBetViewModel & RemoteCommandExecutor) ---

    suspend fun pushActiveOtaSelectorsToAllTabs() {
        tabManager.getOpenTabIds().forEach { tabId ->
            pushActiveOtaSelectorsToTab(tabId)
        }
    }

    suspend fun pushActiveOtaSelectorsToTab(tabId: String) {
        val tab = database.workspaceDao().getTabById(tabId)
        val providerKey = tab?.providerId ?: "FOOTBALL_COM"
        val gameKey = tab?.gameId ?: "SUPER_HERO"
        val selectorsJson = otaSelectorRepository.getSelectorsJsonForGame(providerKey, gameKey) ?: return
        tabManager.pushOtaSelectors(tabId, selectorsJson)
    }

    /**
     * Automatically updates a tab from generic "LOBBY" (or previous game) to the detected crash game
     * when the user manually taps a game inside the sportsbook lobby (unless the user explicitly pinned a game).
     */
    private suspend fun maybeAutoIdentifyGameForTab(
        tabId: String,
        iframeUrl: String?,
        domTitle: String?,
        nowMs: Long,
        fromVerifiedGameFrame: Boolean = false
    ) {
        val tab = database.workspaceDao().getTabById(tabId) ?: return
        val pageUrl = tabManager.navigationStates.value[tabId]?.currentUrl ?: tab.currentUrl
        val detected = com.terbet.core.browser.vision.ProviderPlaybookRegistry.detectCrashGameFromHints(
            iframeUrl = iframeUrl,
            pageUrl = pageUrl,
            domTitle = domTitle
        ) ?: return

        val pinned = userPinnedGameTabs[tabId]
        val currentNorm = tab.gameId.trim().uppercase()
        val isGenericTab = currentNorm.isBlank() ||
            currentNorm == "LOBBY" ||
            currentNorm == "AUTO_DISCOVER" ||
            currentNorm == "PAPER_TEST"
        val isSpecificUpgrade = (currentNorm == "AVIATOR" && detected.gameId == "BEST_AVIATOR") ||
            (currentNorm == "AVIATOR" && detected.gameId == "CRASH" && tab.providerId.equals("BC_GAME", ignoreCase = true))
        val isGenericDowngrade = currentNorm == "BEST_AVIATOR" && detected.gameId == "AVIATOR"
        val explicitSpribeSignal = listOfNotNull(iframeUrl, pageUrl, domTitle)
            .joinToString(" ")
            .contains("spribe", ignoreCase = true)

        if (isGenericDowngrade && !explicitSpribeSignal &&
            (!fromVerifiedGameFrame || iframeUrl.isNullOrBlank() || iframeUrl == tab.iframeUrl)
        ) {
            return
        }

        if (pinned != null && !isGenericTab && !isSpecificUpgrade && !(isGenericDowngrade && explicitSpribeSignal)) return
        if (currentNorm == detected.gameId && tab.title.equals(detected.displayName, ignoreCase = true)) return

        database.workspaceDao().upsertTab(
            tab.copy(
                gameId = detected.gameId,
                title = detected.displayName,
                updatedAt = nowMs
            )
        )
        autoConfiguredOnReadyTabs.remove(tabId)
        logEvent(tabId, nowMs, "Auto-detected active game: ${detected.displayName}", isError = false)
        pushActiveOtaSelectorsToTab(tabId)
        refreshSnapshotFromDb(tabId, statusOverride = "Active game: ${detected.displayName}")
    }

    /**
     * Phase 5 Pre-Arm DOM Self-Test Gate:
     * Runs `RUN_DOM_SELF_TEST` inside GeckoView before REAL mode arming is permitted.
     * Ignores early false negatives from outer sportsbook wrapper frames so the live crash iframe
     * can respond cleanly, and also honors verified live telemetry (`betPanelReady` / `autoCashoutVerified`)
     * or Tier-3 Calibrated Game Controls before refusing to arm.
     */
    suspend fun verifyDomBeforeRealArm(tabId: String): DomSelfTestGateResult {
        pushActiveOtaSelectorsToTab(tabId)
        val tab = database.workspaceDao().getTabById(tabId)
        val hasCalibratedFallback = tab != null &&
            calibratedGameUiFallback?.hasCalibratedControls(tab.providerId, tab.gameId) == true
        val liveTel = _liveTelemetry.value[tabId]
        val telemetryProvesReady = liveTel != null &&
            liveTel.iframeConnected &&
            (liveTel.betPanelReady || liveTel.autoCashoutVerified)

        pendingDomSelfTestLastFailure.remove(tabId)
        val deferred = CompletableDeferred<GameEvent.DomSelfTestResult>()
        pendingDomSelfTests[tabId] = deferred

        val sent = tabManager.runDomSelfTest(tabId)
        if (!sent) {
            pendingDomSelfTests.remove(tabId)
            return when {
                hasCalibratedFallback -> {
                    logEvent(tabId, System.currentTimeMillis(), "Using Calibrated Game Controls for REAL mode", isError = false)
                    DomSelfTestGateResult.Passed
                }
                telemetryProvesReady -> {
                    logEvent(tabId, System.currentTimeMillis(), "Live crash controls verified via active telemetry", isError = false)
                    DomSelfTestGateResult.Passed
                }
                else -> DomSelfTestGateResult.NoGameFrameAttached
            }
        }

        val passedResult = withTimeoutOrNull(DOM_SELF_TEST_TIMEOUT_MS) { deferred.await() }
        pendingDomSelfTests.remove(tabId)
        val lastFailure = pendingDomSelfTestLastFailure.remove(tabId)

        if (passedResult?.passed == true) {
            return DomSelfTestGateResult.Passed
        }

        if (hasCalibratedFallback) {
            logEvent(tabId, System.currentTimeMillis(), "DOM partial — Calibrated Game Controls fallback verified", isError = false)
            return DomSelfTestGateResult.Passed
        }

        val latestTel = _liveTelemetry.value[tabId]
        if (latestTel != null && latestTel.iframeConnected && (latestTel.betPanelReady || latestTel.autoCashoutVerified)) {
            logEvent(tabId, System.currentTimeMillis(), "DOM Self-Test PASSED via live verified game panel", isError = false)
            return DomSelfTestGateResult.Passed
        }

        if (lastFailure != null) {
            val missing = lastFailure.missingKeys.ifEmpty { listOf("p1.betBtn") }
            logEvent(tabId, System.currentTimeMillis(), "DOM Self-Test FAILED • Missing: ${missing.joinToString(", ")}", isError = true)
            reportDomBreak(tabId, missing)
            return DomSelfTestGateResult.Failed(missing)
        }

        return if (latestTel?.iframeConnected == true) {
            reportDomBreak(tabId, listOf("timeout_no_response"))
            DomSelfTestGateResult.Failed(listOf("timeout_no_response"))
        } else {
            DomSelfTestGateResult.NoGameFrameAttached
        }
    }

    /**
     * Upfront Game UI Setup ("Set Auto Cash Out on Arm" & Manual "Setup UI"):
     * Switches the game bet panel to Auto (e.g., Spribe Aviator), ensures Auto Bet stays OFF,
     * turns Auto Cash Out ON, types the strategy's target cashout odds AND Base Stake using human cadence.
     * Awaits DOM confirmation and automatically falls back to Tier-3 calibrated native taps
     * if the DOM bridge cannot reach or toggle the Auto Cash Out controls.
     */
    suspend fun configureGameUiForTab(
        tabId: String,
        allowWhenDisarmed: Boolean = false
    ): GameUiSetupOutcome {
        val tab = database.workspaceDao().getTabById(tabId)
            ?: return GameUiSetupOutcome.Unavailable("No active browser tab found")
        if (!allowWhenDisarmed && tab.executionMode != ExecutionMode.REAL.name) {
            return GameUiSetupOutcome.Unavailable("Switch tab to REAL mode to apply live Game UI")
        }
        val runtime = database.workspaceDao().getRuntimeState(tabId)
            ?: return GameUiSetupOutcome.Unavailable("No strategy runtime initialized for tab")
        val strategy = database.strategyDao().getById(runtime.strategyId)
            ?: return GameUiSetupOutcome.Unavailable("Select a strategy first before applying Game UI")
        val effectiveStake = if (runtime.currentStep <= 1 || allowWhenDisarmed) {
            MoneyMath.clampStake(strategy.baseStake)
        } else {
            MoneyMath.clampStake(runtime.currentStake)
        }
        val plannedBets = progressionCalculator.buildPlannedBets(
            strategy = strategy,
            currentStep = runtime.currentStep,
            currentStake = effectiveStake
        )
        val primaryOdds = plannedBets.firstOrNull()?.targetOdds ?: strategy.targetOdds
        val primaryStake = plannedBets.firstOrNull()?.stake ?: effectiveStake
        val profileHint = GameUiControlRegistry.resolveProfileHint(
            gameId = tab.gameId,
            iframeUrl = _liveTelemetry.value[tabId]?.iframeUrl
        )
        val timing = GameUiControlRegistry.nextTimingPlan(lastEntryDelayMsByTab[tabId])
        val deferred = CompletableDeferred<GameEvent.GameUiConfigured>()
        pendingGameUiSetup.put(tabId, deferred)?.cancel()

        val configuredPanels = preferencesRepository.getSnapshot().autoUiTargetPanels
            .filter { it in 1..3 }
            .distinct()
            .sorted()
            .ifEmpty { listOf(1) }
        val setupCommands = if (plannedBets.size == 1) {
            val single = plannedBets.first()
            configuredPanels.map { p -> single.copy(panel = p) }
        } else {
            plannedBets
        }

        var domSent = false
        setupCommands.forEach { bet ->
            val ok = tabManager.executeAutomation(
                GameCommand(
                    tabId = tabId,
                    command = "CONFIGURE_GAME_UI",
                    panel = bet.panel,
                    stake = bet.stake.toDouble(),
                    autoCashout = bet.targetOdds.toDouble(),
                    profileHint = profileHint,
                    charDelayMs = timing.charDelayMs,
                    ensureAutoBetOff = true
                )
            )
            if (ok) domSent = true
        }

        var domResult: GameEvent.GameUiConfigured? = null
        if (domSent) {
            logEvent(
                tabId,
                System.currentTimeMillis(),
                "Configuring ${GameUiControlRegistry.profileDisplayName(profileHint)} • Stake ${MoneyMath.formatNaira(primaryStake)} • Auto Cash Out → ${MoneyMath.formatMultiplier(primaryOdds)}",
                isError = false
            )
            // Humanized backspacing + typing both Auto Cash Out odds & Stake takes ~4-7s;
            // allow 9.5s so DOM finishes cleanly without colliding with Calibrated fallback.
            domResult = withTimeoutOrNull(9_500L) { deferred.await() }
        }
        pendingGameUiSetup.remove(tabId, deferred)

        if (domResult?.autoCashoutEnabled == true) {
            val resolvedProfile = domResult.profileLabel.ifBlank {
                GameUiControlRegistry.profileDisplayName(domResult.profileId)
            }
            val resolvedOdds = domResult.configuredOdds?.let { MoneyMath.ngn(it) } ?: primaryOdds
            autoConfiguredOnReadyTabs[tabId] = true
            return GameUiSetupOutcome.Configured(
                profileLabel = resolvedProfile,
                targetOdds = resolvedOdds,
                usedCalibratedFallback = false
            )
        }

        // Only invoke Tier-3 Calibrated native taps when DOM could not reach the game controls at all
        // (never layer native taps on top of a live DOM panel that already configured controls).
        val domPartiallyConfigured = domResult != null && (domResult.configuredOdds != null || domResult.configuredStake != null)
        val configuredNative = if (!domPartiallyConfigured) {
            calibratedGameUiFallback?.configureAutoCashout(
                providerId = tab.providerId,
                gameId = tab.gameId,
                targetOdds = primaryOdds,
                baseStake = primaryStake
            ) == true
        } else {
            false
        }
        if (configuredNative) {
            val profileName = GameUiControlRegistry.profileDisplayName(GameUiControlRegistry.PROFILE_CALIBRATED_NATIVE)
            gameUiProfileByTab[tabId] = profileName
            autoCashoutVerifiedByTab[tabId] = true
            autoConfiguredOnReadyTabs[tabId] = true
            configuredAutoCashoutByTab[tabId] = primaryOdds
            configuredStakeByTab[tabId] = primaryStake
            val now = System.currentTimeMillis()
            val msg = "Calibrated Game UI Ready • Stake ${MoneyMath.formatNaira(primaryStake)} • Auto Cash Out ${MoneyMath.formatMultiplier(primaryOdds)} ON"
            updateTelemetry(tabId) { prev ->
                prev.copy(
                    gameUiProfileLabel = profileName,
                    autoCashoutVerified = true,
                    configuredAutoCashoutOdds = primaryOdds,
                    configuredStake = primaryStake,
                    lastEventMessage = msg,
                    logs = appendLog(prev.logs, now, msg)
                )
            }
            refreshSnapshotFromDb(tabId, statusOverride = msg)
            return GameUiSetupOutcome.Configured(
                profileLabel = profileName,
                targetOdds = primaryOdds,
                usedCalibratedFallback = true
            )
        }

        return if (domResult != null) {
            GameUiSetupOutcome.Partial(
                domResult.message.ifBlank { "Auto Cash Out toggle not found — calibrate Game Controls" }
            )
        } else if (domSent) {
            GameUiSetupOutcome.Unavailable("Game controls still loading — wait for Bet panel or tap Calibrator")
        } else {
            GameUiSetupOutcome.Unavailable("Open a crash game first (or calibrate Game Controls)")
        }
    }

    private fun launchCalibratedBetFallback(
        tabId: String,
        providerId: String,
        gameId: String,
        stake: BigDecimal,
        timingPlan: HumanBetTimingPlan
    ) {
        val fallback = calibratedGameUiFallback ?: return
        externalScope.launch {
            val result = fallback.placeBet(
                providerId = providerId,
                gameId = gameId,
                stake = stake,
                timingPlan = timingPlan,
                isStillWaiting = {
                    val phase = _liveTelemetry.value[tabId]?.phase
                    phase == null || phase == "WAITING" || phase == "IDLE"
                }
            )
            val now = System.currentTimeMillis()
            when (result) {
                is CalibratedBetDispatchResult.Submitted -> {
                    logEvent(
                        tabId,
                        now,
                        "Calibrated native bet submitted (${MoneyMath.formatNaira(stake)})",
                        isError = false
                    )
                }
                is CalibratedBetDispatchResult.AbortedLate -> {
                    dispatchedThisRound.remove(tabId)
                    database.workspaceDao().cancelPendingBetsForTab(tabId, now)
                    val msg = "Calibrated bet aborted late (${result.reason}) — retrying next round"
                    logEvent(tabId, now, msg, isError = false)
                    refreshSnapshotFromDb(tabId, statusOverride = msg)
                }
                is CalibratedBetDispatchResult.NotCalibrated,
                is CalibratedBetDispatchResult.Failed -> {
                    dispatchedThisRound.remove(tabId)
                    database.workspaceDao().cancelPendingBetsForTab(tabId, now)
                    val reason = (result as? CalibratedBetDispatchResult.Failed)?.reason ?: "Game Controls not calibrated"
                    val msg = "Calibrated bet failed: $reason"
                    logEvent(tabId, now, msg, isError = true)
                    refreshSnapshotFromDb(tabId, statusOverride = msg)
                }
            }
        }
    }

    private suspend fun reportDomBreak(tabId: String, missingKeys: List<String>) {
        val tab = database.workspaceDao().getTabById(tabId)
        val details = "Pre-Arm DOM Self-Test failed. Missing selectors: ${missingKeys.joinToString(", ")}"
        realtimeManager?.emitStateEvent(
            eventType = "DOM_BREAK",
            status = "PAUSED",
            providerId = tab?.providerId.orEmpty(),
            gameId = tab?.gameId.orEmpty(),
            message = details
        )
        externalScope.launch {
            runCatching {
                cloudRepository.reportException(
                    errorType = "DOM_BREAK",
                    providerId = tab?.providerId,
                    gameId = tab?.gameId,
                    details = details
                )
            }
        }
    }

    fun onBotArmed(tabId: String, message: String) {
        val now = System.currentTimeMillis()
        dispatchedThisRound.remove(tabId)
        domBetSubmittedThisRound.remove(tabId)
        watchdogPausedTabs.remove(tabId)
        heartbeatWatchdog.registerArmedTab(tabId)
        logEvent(tabId, now, message, isError = false)
        externalScope.launch {
            val mutex = tabMutexes.computeIfAbsent(tabId) { Mutex() }
            var needsUiSync = false

            mutex.withLock {
                val tab = database.workspaceDao().getTabById(tabId)
                var runtime = database.workspaceDao().getRuntimeState(tabId)
                val strategy = runtime?.let { database.strategyDao().getById(it.strategyId) }

                if (tab != null && runtime != null && strategy != null) {
                    val extra = progressionCalculator.parseExtra(strategy.extraConfigJson)
                    val mode = runCatching { ExecutionMode.valueOf(tab.executionMode) }
                        .getOrDefault(ExecutionMode.PAPER)
                    val tel = _liveTelemetry.value[tabId]
                    val newestFirstHistory = tel?.recentMultipliers.orEmpty()
                        .ifEmpty { parseHistoryJson(runtime.recentMultipliersJson) }

                    val syncedStake = if (runtime.currentStep <= 1 || runtime.currentStake <= MoneyMath.ZERO) {
                        MoneyMath.clampStake(strategy.baseStake)
                    } else {
                        runtime.currentStake
                    }
                    val seededStreak = if (runtime.currentStep <= 1 && newestFirstHistory.isNotEmpty()) {
                        maxOf(
                            runtime.triggerStreakCount,
                            triggerEvaluator.computeCurrentStreakFromNewestFirstHistory(
                                newestFirstHistory = newestFirstHistory,
                                strategy = strategy,
                                direction = extra.triggerDirection
                            )
                        )
                    } else {
                        runtime.triggerStreakCount
                    }
                    if (newestFirstHistory.isNotEmpty() && lastCrashByTab[tabId] == null) {
                        lastCrashByTab[tabId] = newestFirstHistory.first()
                    }
                    if (syncedStake.compareTo(runtime.currentStake) != 0 || seededStreak != runtime.triggerStreakCount) {
                        runtime = runtime.copy(
                            currentStake = syncedStake,
                            triggerStreakCount = seededStreak,
                            updatedAt = System.currentTimeMillis()
                        )
                        database.workspaceDao().upsertRuntimeState(runtime)
                        if (seededStreak > 0) {
                            logEvent(
                                tabId,
                                System.currentTimeMillis(),
                                "Synced live streak from history: $seededStreak/${strategy.consecutiveRounds} • Stake ${MoneyMath.formatNaira(syncedStake)}",
                                isError = false
                            )
                        }
                    }

                    refreshSnapshotFromDb(tabId, statusOverride = message)

                    needsUiSync = mode == ExecutionMode.REAL && (
                        autoCashoutVerifiedByTab[tabId] != true ||
                            configuredAutoCashoutByTab[tabId]?.compareTo(strategy.targetOdds) != 0 ||
                            configuredStakeByTab[tabId]?.compareTo(runtime.currentStake) != 0
                        )
                } else {
                    refreshSnapshotFromDb(tabId, statusOverride = message)
                }
            }

            // Run Game UI setup OUTSIDE tabMutex so incoming GameUiConfigured bridge events complete without deadlocking
            if (needsUiSync) {
                configureGameUiForTab(tabId)
            }

            mutex.withLock {
                val tab = database.workspaceDao().getTabById(tabId)
                val freshRuntime = database.workspaceDao().getRuntimeState(tabId)
                val strategy = freshRuntime?.let { database.strategyDao().getById(it.strategyId) }
                if (tab != null && freshRuntime != null && strategy != null) {
                    val extra = progressionCalculator.parseExtra(strategy.extraConfigJson)
                    val mode = runCatching { ExecutionMode.valueOf(tab.executionMode) }
                        .getOrDefault(ExecutionMode.PAPER)
                    val latestTel = _liveTelemetry.value[tabId]
                    val newestFirstHistory = latestTel?.recentMultipliers.orEmpty()
                        .ifEmpty { parseHistoryJson(freshRuntime.recentMultipliersJson) }

                    // If the game is already inside an open betting window (WAITING or IDLE with Bet panel ready),
                    // evaluate triggers and stake immediately instead of forcing the user to wait an extra round!
                    val inOpenBetWindow = latestTel != null &&
                        latestTel.iframeConnected &&
                        (latestTel.phase == "WAITING" || (latestTel.phase == "IDLE" && latestTel.betPanelReady))
                    if (inOpenBetWindow &&
                        freshRuntime.isRunning == 1 &&
                        freshRuntime.needsResumeConfirmation == 0 &&
                        dispatchedThisRound[tabId] != true
                    ) {
                        val activeBalance = when (mode) {
                            ExecutionMode.PAPER -> paperBalanceByTab.computeIfAbsent(tabId) { DEFAULT_PAPER_BALANCE }
                            ExecutionMode.REAL -> latestTel.realWalletBalance
                                ?: latestTel.liveBalance
                                ?: freshRuntime.lastKnownBalance
                        }
                        val historyWindow = rollingHistoryByTab[tabId]?.toList()
                            ?: newestFirstHistory.reversed()
                        evaluateAndExecuteWaitingEntry(
                            tabId = tabId,
                            runtime = freshRuntime,
                            strategy = strategy,
                            extra = extra,
                            mode = mode,
                            domBalance = latestTel.realWalletBalance,
                            activeBalance = activeBalance,
                            historyWindow = historyWindow,
                            nowMs = System.currentTimeMillis()
                        )
                    }
                }

                val finalTab = database.workspaceDao().getTabById(tabId)
                val snap = _snapshots.value[tabId]
                realtimeManager?.emitStateEvent(
                    eventType = "SESSION_STARTED",
                    status = "RUNNING",
                    providerId = finalTab?.providerId.orEmpty(),
                    gameId = finalTab?.gameId.orEmpty(),
                    strategyName = snap?.strategyName.orEmpty(),
                    executionMode = finalTab?.executionMode,
                    liveBalance = snap?.activeBalance?.toPlainString(),
                    sessionProfit = snap?.sessionProfit?.toPlainString(),
                    message = message
                )
            }
        }
    }

    /**
     * Propagates Strategy Studio edits (such as reducing Base Stake from ₦20 -> ₦10 or changing Auto Cash Out odds)
     * immediately to any open tabs assigned to that strategy so Step 1 Next Stake, HUD, and Game UI stay in sync.
     */
    suspend fun onStrategyUpdated(strategyId: String, newBaseStake: BigDecimal) {
        val now = System.currentTimeMillis()
        val clampedStake = MoneyMath.clampStake(newBaseStake)
        val candidateTabIds = (tabManager.getOpenTabIds() + _snapshots.value.keys).distinct()
        for (tabId in candidateTabIds) {
            val mutex = tabMutexes.computeIfAbsent(tabId) { Mutex() }
            var shouldConfigureUi = false
            mutex.withLock {
                val runtime = database.workspaceDao().getRuntimeState(tabId) ?: return@withLock
                if (runtime.strategyId != strategyId) return@withLock
                val tab = database.workspaceDao().getTabById(tabId)
                val hasPending = database.workspaceDao().getPendingBetsForTab(tabId).isNotEmpty()
                if (runtime.currentStep <= 1 && !hasPending) {
                    if (runtime.currentStake.compareTo(clampedStake) != 0) {
                        database.workspaceDao().upsertRuntimeState(
                            runtime.copy(currentStake = clampedStake, pendingConfigEditsJson = null, updatedAt = now)
                        )
                    }
                    autoConfiguredOnReadyTabs.remove(tabId)
                    autoCashoutVerifiedByTab.remove(tabId)
                    configuredStakeByTab.remove(tabId)
                    configuredAutoCashoutByTab.remove(tabId)
                    refreshSnapshotFromDb(
                        tabId,
                        statusOverride = "Strategy updated • Base stake ${MoneyMath.formatNaira(clampedStake)}"
                    )
                    shouldConfigureUi = runtime.isRunning == 1 && tab?.executionMode == ExecutionMode.REAL.name
                } else {
                    refreshSnapshotFromDb(
                        tabId,
                        statusOverride = "Strategy edit queued until Step 1 cycle reset"
                    )
                }
            }
            if (shouldConfigureUi) {
                configureGameUiForTab(tabId)
            }
        }
    }

    suspend fun pauseSingleTabRemote(tabId: String, reason: String) {
        val now = System.currentTimeMillis()
        database.workspaceDao().transitionTabState(
            tabId = tabId,
            newTabState = TabExecutionState.IDLE.name,
            isRunning = 0,
            nowMs = now
        )
        multiTabOrchestrator.onTabCycleClosed(tabId)
        onBotPaused(tabId, reason)
        realtimeManager?.emitStateEvent(
            eventType = "TAB_PAUSED",
            status = "PAUSED",
            message = reason,
            metadata = mapOf("tab_id" to tabId)
        )
    }

    suspend fun resetTabStepRemote(tabId: String, reason: String) {
        val now = System.currentTimeMillis()
        val runtime = database.workspaceDao().getRuntimeState(tabId) ?: return
        val strategy = database.strategyDao().getById(runtime.strategyId)
        val baseStake = MoneyMath.clampStake(strategy?.baseStake ?: MoneyMath.ngn(100))
        database.workspaceDao().transitionTabState(
            tabId = tabId,
            newTabState = if (runtime.isRunning == 1) TabExecutionState.SCOUTING.name else TabExecutionState.IDLE.name,
            currentStep = 1,
            currentStake = baseStake,
            cooloffRoundsRemaining = 0,
            cooloffUntilMs = 0L,
            consecutiveClears = 0,
            nowMs = now
        )
        multiTabOrchestrator.onTabCycleClosed(tabId)
        logEvent(tabId, now, reason, isError = false)
        refreshSnapshotFromDb(tabId, statusOverride = reason)
        realtimeManager?.emitStateEvent(
            eventType = "TAB_STEP_RESET",
            status = if (runtime.isRunning == 1) "RUNNING" else "PAUSED",
            providerId = runtime.providerId,
            gameId = runtime.gameId,
            message = reason,
            metadata = mapOf("tab_id" to tabId)
        )
    }

    fun onGeckoCrashRecovery(tabId: String, reloadUrl: String) {
        val now = System.currentTimeMillis()
        reconciledTabs.remove(tabId)
        dispatchedThisRound.remove(tabId)
        domBetSubmittedThisRound.remove(tabId)
        watchdogPausedTabs.remove(tabId)
        autoCashoutVerifiedByTab.remove(tabId)
        autoConfiguredOnReadyTabs.remove(tabId)
        pendingGameUiSetup.remove(tabId)?.cancel()
        val msg = "Content process recovered — reloading ${reloadUrl.take(40)} & reconciling journal"
        logEvent(tabId, now, msg, isError = false)
        externalScope.launch {
            refreshSnapshotFromDb(tabId, statusOverride = msg)
        }
    }

    fun onBotPaused(tabId: String, message: String) {
        val now = System.currentTimeMillis()
        dispatchedThisRound.remove(tabId)
        domBetSubmittedThisRound.remove(tabId)
        watchdogPausedTabs.remove(tabId)
        heartbeatWatchdog.unregisterTab(tabId)
        logEvent(tabId, now, message, isError = false)
        externalScope.launch {
            multiTabOrchestrator.onTabCycleClosed(tabId)
            database.workspaceDao().cancelPendingBetsForTab(tabId, now)
            database.workspaceDao().updateTabExecutionState(tabId, TabExecutionState.IDLE.name, now)
            refreshSnapshotFromDb(tabId, statusOverride = message)
        }
    }

    fun onAllBotsPaused(tabIds: List<String>) {
        val now = System.currentTimeMillis()
        dispatchedThisRound.clear()
        domBetSubmittedThisRound.clear()
        watchdogPausedTabs.clear()
        heartbeatWatchdog.clearAll()
        tabIds.forEach { tabId ->
            logEvent(tabId, now, "Paused • All active sessions held safely", isError = false)
            _snapshots.update { current ->
                val prev = current[tabId] ?: return@update current
                current + (tabId to prev.copy(isRunning = false, tabState = TabExecutionState.IDLE.name, statusLog = "Paused", updatedAtMs = now))
            }
        }
    }

    fun onEmergencyStop(tabIds: List<String>, message: String) {
        val now = System.currentTimeMillis()
        dispatchedThisRound.clear()
        domBetSubmittedThisRound.clear()
        watchdogPausedTabs.clear()
        heartbeatWatchdog.clearAll()
        tabIds.forEach { tabId ->
            logEvent(tabId, now, message, isError = true)
            _snapshots.update { current ->
                val prev = current[tabId] ?: return@update current
                current + (tabId to prev.copy(isRunning = false, statusLog = message, updatedAtMs = now))
            }
        }
        realtimeManager?.emitStateEvent(
            eventType = "EMERGENCY_STOP",
            status = "STOPPED",
            message = message
        )
    }

    fun onExecutionModeChanged(tabId: String, mode: ExecutionMode, message: String) {
        val now = System.currentTimeMillis()
        if (mode == ExecutionMode.PAPER) {
            paperBalanceByTab.putIfAbsent(tabId, DEFAULT_PAPER_BALANCE)
        }
        logEvent(tabId, now, message, isError = false)
        externalScope.launch {
            refreshSnapshotFromDb(tabId, statusOverride = message)
        }
    }

    fun onStrategyAssigned(tabId: String, message: String) {
        val now = System.currentTimeMillis()
        winStreakByTab.remove(tabId)
        dispatchedThisRound.remove(tabId)
        domBetSubmittedThisRound.remove(tabId)
        autoCashoutVerifiedByTab.remove(tabId)
        autoConfiguredOnReadyTabs.remove(tabId)
        configuredAutoCashoutByTab.remove(tabId)
        configuredStakeByTab.remove(tabId)
        logEvent(tabId, now, message, isError = false)
        externalScope.launch {
            refreshSnapshotFromDb(tabId, statusOverride = message)
            val runtime = database.workspaceDao().getRuntimeState(tabId)
            if (runtime?.isRunning == 1) {
                configureGameUiForTab(tabId)
            }
        }
    }

    fun onNavigationStarted(tabId: String, url: String) {
        val now = System.currentTimeMillis()
        dispatchedThisRound.remove(tabId)
        domBetSubmittedThisRound.remove(tabId)
        reconciledTabs.remove(tabId)
        watchdogPausedTabs.remove(tabId)
        autoCashoutVerifiedByTab.remove(tabId)
        autoConfiguredOnReadyTabs.remove(tabId)
        configuredAutoCashoutByTab.remove(tabId)
        configuredStakeByTab.remove(tabId)
        gameUiProfileByTab.remove(tabId)
        lastDispatchedStakeByTab.remove(tabId)
        pendingGameUiSetup.remove(tabId)?.cancel()
        heartbeatWatchdog.recordTelemetryHeartbeat(tabId)
        updateTelemetry(tabId) { prev ->
            prev.copy(
                iframeConnected = false,
                betPanelReady = false,
                iframeUrl = null,
                gameUiProfileLabel = null,
                autoCashoutVerified = false,
                configuredAutoCashoutOdds = null,
                configuredStake = null,
                lastEventMessage = "Navigating to $url",
                logs = appendLog(prev.logs, now, "Navigating to $url")
            )
        }
    }

    fun onTabClosed(tabId: String) {
        dispatchedThisRound.remove(tabId)
        domBetSubmittedThisRound.remove(tabId)
        reconciledTabs.remove(tabId)
        watchdogPausedTabs.remove(tabId)
        heartbeatWatchdog.unregisterTab(tabId)
        pendingDomSelfTests.remove(tabId)?.cancel()
        pendingGameUiSetup.remove(tabId)?.cancel()
        roundsPlayedByTab.remove(tabId)
        naturalBreakUntilMs.remove(tabId)
        lastEntryDelayMsByTab.remove(tabId)
        configuredAutoCashoutByTab.remove(tabId)
        configuredStakeByTab.remove(tabId)
        gameUiProfileByTab.remove(tabId)
        autoCashoutVerifiedByTab.remove(tabId)
        autoConfiguredOnReadyTabs.remove(tabId)
        userPinnedPaperTabs.remove(tabId)
        lastDispatchedStakeByTab.remove(tabId)
        lastPhaseByTab.remove(tabId)
        lastCrashByTab.remove(tabId)
        winStreakByTab.remove(tabId)
        paperBalanceByTab.remove(tabId)
        rollingHistoryByTab.remove(tabId)
        tabMutexes.remove(tabId)
        _snapshots.update { it - tabId }
        _liveTelemetry.update { it - tabId }
    }

    fun resetPaperBalance(tabId: String) {
        paperBalanceByTab[tabId] = DEFAULT_PAPER_BALANCE
        val now = System.currentTimeMillis()
        val msg = "Paper wallet reset to ${MoneyMath.formatNaira(DEFAULT_PAPER_BALANCE)}"
        logEvent(tabId, now, msg, isError = false)
        externalScope.launch {
            refreshSnapshotFromDb(tabId, statusOverride = msg)
        }
    }

    fun observeOrchestratorConfig(): Flow<com.terbet.core.database.OrchestratorConfigEntity?> =
        database.orchestratorConfigDao().observeConfig()

    suspend fun getOrInitOrchestratorConfig(): com.terbet.core.database.OrchestratorConfigEntity =
        multiTabOrchestrator.getOrSeedConfig()

    suspend fun updateOrchestratorConfig(config: com.terbet.core.database.OrchestratorConfigEntity) {
        val sanitized = config.copy(
            maxConcurrentActiveTabs = config.maxConcurrentActiveTabs.coerceIn(1, 6),
            maxConcurrentDeepLadders = config.maxConcurrentDeepLadders.coerceIn(1, 6),
            deepLadderStepThreshold = config.deepLadderStepThreshold.coerceIn(2, 10),
            dispatchJitterMinMs = config.dispatchJitterMinMs.coerceIn(0, 500),
            dispatchJitterMaxMs = config.dispatchJitterMaxMs.coerceIn(config.dispatchJitterMinMs.coerceAtLeast(50), 1500),
            signalExpiryRounds = config.signalExpiryRounds.coerceIn(1, 3),
            maxStepsCeiling = config.maxStepsCeiling.coerceIn(1, 10),
            maxBaseStake = MoneyMath.clampStake(config.maxBaseStake),
            syncedToCloud = 0,
            updatedAtMs = System.currentTimeMillis()
        )
        database.orchestratorConfigDao().upsert(sanitized)
        realtimeManager?.emitStateEvent(
            eventType = "ORCHESTRATOR_CONFIG_UPDATED",
            status = sanitized.arbitrationMode,
            message = "Arbitration=${sanitized.arbitrationMode} • DeepValve=${sanitized.deepLadderSafetyEnabled == 1}",
            metadata = mapOf("arbitration_mode" to sanitized.arbitrationMode)
        )
    }

    suspend fun applyLiveTabStrategyEdit(
        tabId: String,
        baseStake: BigDecimal? = null,
        progressionMode: com.terbet.core.model.ProgressionMode? = null,
        targetOdds: BigDecimal? = null,
        maxSteps: Int? = null,
        coldPauseEnabled: Boolean? = null,
        sliceTarget: BigDecimal? = null,
        betPanelIndex: Int? = null
    ): com.terbet.strategy.engine.LiveEditOutcome {
        val now = System.currentTimeMillis()
        val rt = database.workspaceDao().getRuntimeState(tabId)
        if (betPanelIndex != null && rt != null) {
            val strat = database.strategyDao().getById(rt.strategyId)
            if (strat != null && strat.betPanelIndex != betPanelIndex.coerceIn(1, 3)) {
                val panelIdx = betPanelIndex.coerceIn(1, 3)
                database.strategyDao().upsert(
                    strat.copy(
                        betPanelIndex = panelIdx,
                        panelAssignment = "PANEL_$panelIdx",
                        syncedToCloud = 0,
                        updatedAt = now
                    )
                )
            }
        }
        val outcome = multiTabOrchestrator.queueOrApplyLiveStrategyEdit(
            tabId = tabId,
            newBaseStake = baseStake,
            newProgressionMode = progressionMode,
            newTargetOdds = targetOdds,
            newMaxSteps = maxSteps,
            newColdPauseEnabled = coldPauseEnabled,
            newSliceTarget = sliceTarget
        )
        val note = when (outcome) {
            is com.terbet.strategy.engine.LiveEditOutcome.AppliedImmediately -> outcome.summary
            is com.terbet.strategy.engine.LiveEditOutcome.QueuedForNextCycle -> outcome.summary
            is com.terbet.strategy.engine.LiveEditOutcome.DeferredUntilRoundSettles -> outcome.summary
        }
        logEvent(tabId, now, note, isError = false)
        refreshSnapshotFromDb(tabId, statusOverride = note)
        if (outcome is com.terbet.strategy.engine.LiveEditOutcome.AppliedImmediately) {
            val latestRt = database.workspaceDao().getRuntimeState(tabId)
            if (latestRt?.isRunning == 1) {
                configureGameUiForTab(tabId)
            }
        }
        return outcome
    }

    suspend fun controlTabLifecycle(tabId: String, action: String): String {
        val now = System.currentTimeMillis()
        val rt = database.workspaceDao().getRuntimeState(tabId) ?: return "Tab not initialized"
        val strat = database.strategyDao().getById(rt.strategyId)
        val msg = when (action.trim().uppercase()) {
            "PAUSE" -> {
                database.workspaceDao().disarmTabBot(tabId, now)
                onBotPaused(tabId, "Paused by user")
                "Paused tab"
            }
            "RESUME" -> {
                val tab = database.workspaceDao().getTabById(tabId)
                val targetState = if (rt.currentStep > 1) TabExecutionState.READY_TO_RESUME.name else TabExecutionState.SCOUTING.name
                database.workspaceDao().upsertRuntimeState(
                    rt.copy(
                        isRunning = 1,
                        tabState = targetState,
                        cooloffRoundsRemaining = 0,
                        cooloffUntilMs = 0L,
                        needsResumeConfirmation = 0,
                        updatedAt = now
                    )
                )
                onBotArmed(tabId, "Resumed live (${tab?.title ?: rt.gameId})")
                "Resumed tab"
            }
            "RESET_STEP_1" -> {
                resetTabStepRemote(tabId, "Manual Step 1 reset")
                "Reset to Step 1"
            }
            "STEP_INC" -> {
                val maxS = strat?.maxSteps ?: 6
                val nextStep = (rt.currentStep + 1).coerceAtMost(maxS)
                val extra = strat?.let { progressionCalculator.parseExtra(it.extraConfigJson) } ?: ExtraStrategyConfig()
                val nextStake = if (strat != null) {
                    computeStakeForTargetStep(strat, extra, nextStep)
                } else rt.currentStake
                database.workspaceDao().upsertRuntimeState(
                    rt.copy(currentStep = nextStep, currentStake = nextStake, updatedAt = now)
                )
                refreshSnapshotFromDb(tabId, statusOverride = "Manual step -> $nextStep")
                "Step -> $nextStep"
            }
            "STEP_DEC" -> {
                val nextStep = (rt.currentStep - 1).coerceAtLeast(1)
                val extra = strat?.let { progressionCalculator.parseExtra(it.extraConfigJson) } ?: ExtraStrategyConfig()
                val nextStake = if (strat != null) {
                    computeStakeForTargetStep(strat, extra, nextStep)
                } else rt.currentStake
                database.workspaceDao().upsertRuntimeState(
                    rt.copy(currentStep = nextStep, currentStake = nextStake, updatedAt = now)
                )
                refreshSnapshotFromDb(tabId, statusOverride = "Manual step -> $nextStep")
                "Step -> $nextStep"
            }
            "UNLOCK_SLICE" -> {
                rt.targetSplitId?.let { splitId ->
                    val split = database.targetDao().getSplitById(splitId)
                    if (split != null) {
                        database.targetDao().updateSliceAllocationAndUnlock(splitId, split.allocatedAmount, now)
                    }
                }
                database.workspaceDao().updateTabExecutionState(tabId, TabExecutionState.SCOUTING.name, now)
                refreshSnapshotFromDb(tabId, statusOverride = "Unlocked profit slice")
                "Unlocked profit slice"
            }
            else -> "No action"
        }
        logEvent(tabId, now, msg, isError = false)
        return msg
    }

    suspend fun updateAccountSlice(
        tabId: String,
        splitId: String? = null,
        sliceTarget: BigDecimal? = null,
        accountDailyStopLoss: BigDecimal? = null,
        unlockSlice: Boolean = false
    ): String {
        val now = System.currentTimeMillis()
        val rt = database.workspaceDao().getRuntimeState(tabId)
        val resolvedSplitId = splitId ?: rt?.targetSplitId
        if (resolvedSplitId != null) {
            val split = database.targetDao().getSplitById(resolvedSplitId)
            if (split != null) {
                val nextAlloc = sliceTarget?.max(MoneyMath.ngn(50)) ?: split.allocatedAmount
                val nextSl = accountDailyStopLoss?.max(MoneyMath.ngn(100)) ?: split.accountDailyStopLoss
                val nextLocked = if (unlockSlice || sliceTarget != null) 0 else split.isSliceLocked
                val nextStatus = if (unlockSlice || sliceTarget != null) "RUNNING" else split.status
                database.targetDao().updateSplit(
                    split.copy(
                        allocatedAmount = nextAlloc,
                        accountDailyStopLoss = nextSl,
                        isSliceLocked = nextLocked,
                        status = nextStatus,
                        updatedAt = now
                    )
                )
            }
        }
        if (rt != null && unlockSlice && rt.tabState == com.terbet.core.model.TabExecutionState.SLICE_LOCKED.name) {
            database.workspaceDao().upsertRuntimeState(
                rt.copy(
                    tabState = com.terbet.core.model.TabExecutionState.SCOUTING.name,
                    updatedAt = now
                )
            )
        }
        val msg = "Updated account slice controls"
        logEvent(tabId, now, msg, isError = false)
        refreshSnapshotFromDb(tabId, statusOverride = msg)
        return msg
    }

    suspend fun getCompactTabSummaries(): List<com.terbet.core.network.TabSummaryDto> =
        multiTabOrchestrator.buildCompactTabSummaries(_snapshots.value)

    private fun computeStakeForTargetStep(
        strategy: StrategyEntity,
        extra: ExtraStrategyConfig,
        targetStep: Int
    ): BigDecimal {
        val safeTarget = targetStep.coerceAtLeast(1)
        var prev = progressionCalculator.roundAndCapStake(strategy.baseStake, strategy, extra)
        var cumul = MoneyMath.ZERO
        for (step in 1..safeTarget) {
            val stake = progressionCalculator.computeStakeForStep(
                strategy = strategy,
                extra = extra,
                step = step,
                previousStake = prev,
                cumulativeSpentBeforeStep = cumul
            )
            cumul = cumul.add(stake).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
            prev = stake
        }
        return prev
    }

    private suspend fun refreshSnapshotFromDb(tabId: String, statusOverride: String? = null) {
        val tab = database.workspaceDao().getTabById(tabId) ?: return
        val runtime = database.workspaceDao().getRuntimeState(tabId) ?: return
        val strategy = database.strategyDao().getById(runtime.strategyId) ?: return
        val extra = progressionCalculator.parseExtra(strategy.extraConfigJson)
        val mode = runCatching { ExecutionMode.valueOf(tab.executionMode) }.getOrDefault(ExecutionMode.PAPER)
        val activeBalance = when (mode) {
            ExecutionMode.PAPER -> paperBalanceByTab.computeIfAbsent(tabId) { DEFAULT_PAPER_BALANCE }
            ExecutionMode.REAL -> _liveTelemetry.value[tabId]?.liveBalance ?: runtime.lastKnownBalance
        }
        val prev = _snapshots.value[tabId]
        publishSnapshot(
            tabId = tabId,
            runtime = runtime,
            strategy = strategy,
            extra = extra,
            mode = mode,
            phase = prev?.phase ?: "IDLE",
            liveMult = prev?.currentMultiplier ?: MoneyMath.ONE,
            activeBalance = activeBalance,
            statusLog = statusOverride ?: prev?.statusLog ?: "Ready",
            nowMs = System.currentTimeMillis()
        )
    }

    private fun publishSnapshot(
        tabId: String,
        runtime: BotRuntimeStateEntity,
        strategy: StrategyEntity,
        extra: ExtraStrategyConfig,
        mode: ExecutionMode,
        phase: String,
        liveMult: BigDecimal,
        activeBalance: BigDecimal,
        statusLog: String,
        nowMs: Long
    ) {
        val effectiveMaxSteps = if (strategy.type.equals("RECOVERY_LADDER", true)) {
            val ladder = progressionCalculator.parseLadder(strategy.customLadderJson)
            if (ladder.isNotEmpty()) ladder.size else strategy.maxSteps
        } else {
            strategy.maxSteps
        }
        _snapshots.update { current ->
            current + (
                tabId to TabRuntimeSnapshot(
                    tabId = tabId,
                    providerId = runtime.providerId,
                    gameId = runtime.gameId,
                    strategyId = strategy.id,
                    strategyName = strategy.name,
                    strategyType = strategy.type,
                    progressionMode = strategy.progressionMode,
                    betPanelIndex = strategy.betPanelIndex,
                    executionMode = mode,
                    phase = phase,
                    tabState = runtime.tabState,
                    currentMultiplier = liveMult,
                    currentStep = runtime.currentStep,
                    maxSteps = effectiveMaxSteps,
                    nextStake = runtime.currentStake,
                    triggerStreak = runtime.triggerStreakCount,
                    triggerRequired = strategy.consecutiveRounds,
                    waitBelowOdds = strategy.waitBelowOdds,
                    triggerDirection = extra.triggerDirection,
                    cooldownRemaining = runtime.cooldownRemaining,
                    cooloffRoundsRemaining = runtime.cooloffRoundsRemaining,
                    cooloffUntilMs = runtime.cooloffUntilMs,
                    consecutiveClears = runtime.consecutiveClears,
                    coldClearsRequired = extra.coldConsecutiveClearsRequired,
                    sessionProfit = runtime.sessionProfit,
                    sliceLocked = runtime.tabState == TabExecutionState.SLICE_LOCKED.name,
                    activeBalance = activeBalance,
                    isRunning = runtime.isRunning == 1,
                    isPausedForDesync = runtime.needsResumeConfirmation == 1,
                    hasQueuedEdits = !runtime.pendingConfigEditsJson.isNullOrBlank(),
                    statusLog = statusLog,
                    updatedAtMs = nowMs,
                    gameUiProfileLabel = gameUiProfileByTab[tabId] ?: _liveTelemetry.value[tabId]?.gameUiProfileLabel,
                    autoCashoutVerified = autoCashoutVerifiedByTab[tabId] ?: false,
                    configuredAutoCashoutOdds = configuredAutoCashoutByTab[tabId],
                    isInRecovery = runtime.currentStep > 1
                )
            )
        }
    }

    private fun logEvent(tabId: String, timestampMs: Long, message: String, isError: Boolean) {
        updateTelemetry(tabId) { prev ->
            prev.copy(
                lastEventMessage = message,
                logs = appendLog(prev.logs, timestampMs, message, isError)
            )
        }
    }

    private fun updateTelemetry(tabId: String, transform: (LiveTabTelemetry) -> LiveTabTelemetry) {
        _liveTelemetry.update { current ->
            val prev = current[tabId] ?: LiveTabTelemetry(tabId = tabId)
            current + (tabId to transform(prev))
        }
    }

    private fun appendLog(
        existing: List<HudLogEntry>,
        timestampMs: Long,
        message: String,
        isError: Boolean = false
    ): List<HudLogEntry> {
        return (listOf(HudLogEntry(timestampMs, message, isError)) + existing).take(25)
    }

    private fun parseHistoryJson(raw: String?): List<BigDecimal> {
        if (raw.isNullOrBlank() || raw == "[]") return emptyList()
        return raw.removePrefix("[").removeSuffix("]")
            .split(",")
            .mapNotNull { it.trim().toBigDecimalOrNull()?.setScale(MoneyMath.SCALE, MoneyMath.ROUNDING) }
    }

    private fun buildHistoryJson(history: List<BigDecimal>): String {
        return history.take(20).joinToString(prefix = "[", postfix = "]") { it.toPlainString() }
    }

    companion object {
        private const val TAG = "TerBetStrategyEngine"
        private const val MAX_ROLLING_HISTORY = 40
        private const val DOM_SELF_TEST_TIMEOUT_MS = 2_500L
        private const val NATURAL_BREAK_MIN_MS = 120_000L
        private const val NATURAL_BREAK_MAX_MS = 240_000L
        const val AUTO_RELOAD_ENABLED = false
        val DEFAULT_PAPER_BALANCE: BigDecimal = MoneyMath.ngn(50000)

        /**
         * Determines whether a tab currently in PAPER mode should automatically upgrade to REAL
         * when a live sportsbook wallet balance is detected (in lobby or inside the crash game).
         * Respects explicit user pins back to PAPER mode.
         */
        fun shouldAutoSwitchPaperToReal(
            currentMode: ExecutionMode,
            detectedWalletBalance: BigDecimal?,
            minStakeRequired: BigDecimal,
            userPinnedToPaper: Boolean
        ): Boolean {
            if (currentMode != ExecutionMode.PAPER) return false
            if (userPinnedToPaper) return false
            if (detectedWalletBalance == null || detectedWalletBalance <= MoneyMath.ZERO) return false
            val threshold = minStakeRequired.max(MoneyMath.ngn(10))
            return detectedWalletBalance >= threshold
        }
    }
}
