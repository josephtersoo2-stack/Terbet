package com.terbet.strategy.autopilot

import android.util.Log
import com.terbet.core.browser.TabManager
import com.terbet.core.browser.vision.GeckoFrameCapturer
import com.terbet.core.browser.vision.HybridLobbyNavigator
import com.terbet.core.browser.vision.LobbyNavStrategy
import com.terbet.core.browser.vision.ProviderPlaybookRegistry
import com.terbet.core.browser.vision.VisionNavResult
import com.terbet.core.database.BotRuntimeStateEntity
import com.terbet.core.database.BrowserTabEntity
import com.terbet.core.database.StrategyEntity
import com.terbet.core.database.TerBetDatabase
import com.terbet.core.model.ExecutionMode
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.TargetTimeframe
import com.terbet.core.network.AutonomousStepDto
import com.terbet.core.network.MidGameActionDto
import com.terbet.strategy.engine.DomSelfTestGateResult
import com.terbet.strategy.engine.StrategyEngineManager
import com.terbet.strategy.target.SplitAllocationInput
import com.terbet.strategy.target.TargetPortfolioManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.math.BigDecimal
import java.util.UUID

enum class MissionStepStatus {
    PENDING,
    RUNNING,
    COMPLETED,
    PAUSED_NEEDS_USER,
    FAILED,
    SKIPPED
}

data class MissionStepProgress(
    val index: Int,
    val step: AutonomousStepDto,
    val label: String,
    val status: MissionStepStatus = MissionStepStatus.PENDING,
    val detail: String = ""
)

data class AutonomousMissionState(
    val missionId: String,
    val title: String,
    val isRunning: Boolean = false,
    val isPausedForUser: Boolean = false,
    val isFinished: Boolean = false,
    val blockerMessage: String? = null,
    val activeTabId: String? = null,
    val steps: List<MissionStepProgress> = emptyList()
)

private data class MissionRunContext(
    var targetId: String? = null,
    var splitId: String? = null,
    var targetStopLoss: BigDecimal? = null,
    var strategyId: String? = null,
    var providerId: String = "FOOTBALL_COM",
    var tabId: String? = null,
    var selectedGameId: String = "AVIATOR",
    var selectedGameTitle: String? = null
)

/**
 * End-to-End Autonomous Mission Executor.
 *
 * Translates structured [AutonomousStepDto] commands returned by TerBet's PydanticAI agent
 * into real, deterministic device actions:
 * 1. `CREATE_TARGET` — creates and activates profit targets & splits in Room + cloud sync
 * 2. `CONFIGURE_STRATEGY` — selects and safely tunes parameters of an existing strategy
 * 3. `OPEN_PROVIDER` — opens Football.com (or requested provider) and switches to Browser
 * 4. `LAUNCH_GAME_VISION` — captures a live screenshot and uses multimodal Vision to find & enter a crash game
 * 5. `START_AUTOPILOT` / `STOP_AUTOPILOT` — arms or pauses the foreground betting/monitoring engine
 * 6. Mid-game commands (`SWITCH_TAB`, `ASSIGN_STRATEGY`, `ADJUST_PARAMS`, `PAUSE_TAB`, `RESUME_TAB`)
 */
class AutonomousMissionExecutor(
    private val database: TerBetDatabase,
    private val targetPortfolioManager: TargetPortfolioManager,
    private val tabManager: TabManager,
    private val frameCapturer: GeckoFrameCapturer,
    private val hybridLobbyNavigator: HybridLobbyNavigator,
    private val engine: StrategyEngineManager,
    private val localHardRiskValidator: LocalHardRiskValidator,
    private val onOpenBrowser: () -> Unit,
    private val onStartEngineService: () -> Unit,
    private val onEnqueueCloudSync: () -> Unit,
    private val onFeedback: (String) -> Unit,
    private val preferredCrashGamesProvider: suspend () -> List<String> = { ProviderPlaybookRegistry.DEFAULT_SELECTED_CRASH_GAMES },
    private val navOrderOverridesProvider: suspend () -> Map<String, List<LobbyNavStrategy>> = { emptyMap() }
) {
    private val _missionState = MutableStateFlow<AutonomousMissionState?>(null)
    val missionState: StateFlow<AutonomousMissionState?> = _missionState.asStateFlow()

    private var activeJob: Job? = null
    private var lastContext = MissionRunContext()
    private var pausedResumeIndex: Int = 0
    private var activeAutonomyMode: AutonomyMode = AutonomyMode.FULL_AUTOPILOT
    private var activeMartingalePolicy: String = "FINISH_RECOVERY"

    fun launchMission(
        scope: CoroutineScope,
        missionId: String,
        title: String,
        steps: List<AutonomousStepDto>,
        autonomyMode: AutonomyMode,
        martingaleSwitchPolicy: String,
        initialActiveTabId: String? = null
    ) {
        if (steps.isEmpty()) return
        activeJob?.cancel()
        activeAutonomyMode = autonomyMode
        activeMartingalePolicy = martingaleSwitchPolicy
        pausedResumeIndex = 0
        lastContext = MissionRunContext(tabId = initialActiveTabId)

        val progressList = steps.mapIndexed { idx, step ->
            MissionStepProgress(
                index = idx,
                step = step,
                label = formatStepLabel(step),
                status = MissionStepStatus.PENDING
            )
        }
        _missionState.value = AutonomousMissionState(
            missionId = missionId,
            title = title,
            isRunning = true,
            isPausedForUser = false,
            isFinished = false,
            activeTabId = initialActiveTabId,
            steps = progressList
        )
        activeJob = scope.launch(Dispatchers.IO) {
            executeFromIndex(startIndex = 0)
        }
    }

    fun resumePausedMission(scope: CoroutineScope) {
        val current = _missionState.value ?: return
        if (!current.isPausedForUser || current.isRunning) return
        activeJob?.cancel()
        _missionState.update {
            it?.copy(isRunning = true, isPausedForUser = false, blockerMessage = null)
        }
        activeJob = scope.launch(Dispatchers.IO) {
            executeFromIndex(startIndex = pausedResumeIndex)
        }
    }

    fun cancelMission() {
        activeJob?.cancel()
        activeJob = null
        _missionState.update { state ->
            state?.copy(
                isRunning = false,
                isPausedForUser = false,
                isFinished = true,
                blockerMessage = "Stopped by user",
                steps = state.steps.map { step ->
                    if (step.status == MissionStepStatus.RUNNING || step.status == MissionStepStatus.PENDING) {
                        step.copy(status = MissionStepStatus.SKIPPED, detail = "Cancelled")
                    } else {
                        step
                    }
                }
            )
        }
        onFeedback("AI Autonomous Mission stopped")
    }

    fun dismissMissionBanner() {
        val current = _missionState.value ?: return
        if (!current.isRunning) {
            _missionState.value = null
        }
    }

    private suspend fun executeFromIndex(startIndex: Int) {
        val snapshot = _missionState.value ?: return
        val total = snapshot.steps.size

        try {
            for (idx in startIndex until total) {
                val step = _missionState.value?.steps?.getOrNull(idx)?.step ?: break
                val safeInitialDetail = if (step.command.equals("LAUNCH_GAME_VISION", ignoreCase = true)) {
                    "Preparing game navigation..."
                } else {
                    step.reason.ifBlank { "Executing..." }
                }
                updateStep(idx, MissionStepStatus.RUNNING, safeInitialDetail)

                val outcome = executeSingleStep(step)
                when (outcome) {
                    is StepExecutionOutcome.Success -> {
                        updateStep(idx, MissionStepStatus.COMPLETED, outcome.detail)
                        // Natural human pause between mission stages so screens settle and never rush
                        if (idx < total - 1) {
                            delay(950L)
                        }
                    }
                    is StepExecutionOutcome.PausedNeedsUser -> {
                        pausedResumeIndex = idx
                        updateStep(idx, MissionStepStatus.PAUSED_NEEDS_USER, outcome.reason)
                        _missionState.update { state ->
                            state?.copy(
                                isRunning = false,
                                isPausedForUser = true,
                                blockerMessage = outcome.reason,
                                activeTabId = lastContext.tabId
                            )
                        }
                        onFeedback("AI Mission paused — tap Resume in browser when ready")
                        return
                    }
                    is StepExecutionOutcome.Failed -> {
                        updateStep(idx, MissionStepStatus.FAILED, outcome.reason)
                        _missionState.update { state ->
                            state?.copy(
                                isRunning = false,
                                isPausedForUser = false,
                                isFinished = true,
                                blockerMessage = outcome.reason,
                                activeTabId = lastContext.tabId
                            )
                        }
                        onFeedback("AI Mission halted: ${outcome.reason}")
                        return
                    }
                }
            }

            _missionState.update { state ->
                state?.copy(
                    isRunning = false,
                    isPausedForUser = false,
                    isFinished = true,
                    blockerMessage = null,
                    activeTabId = lastContext.tabId
                )
            }
            onFeedback("AI Autonomous Mission complete")
        } catch (_: CancellationException) {
            // Cancelled cleanly
        } catch (err: Exception) {
            Log.e(TAG, "Autonomous mission execution error", err)
            _missionState.update { state ->
                state?.copy(
                    isRunning = false,
                    isPausedForUser = false,
                    isFinished = true,
                    blockerMessage = err.message ?: "Unexpected mission error"
                )
            }
            onFeedback("AI Mission error: ${err.message ?: "Unknown failure"}")
        }
    }

    private suspend fun executeSingleStep(step: AutonomousStepDto): StepExecutionOutcome {
        return when (step.command.trim().uppercase()) {
            "CREATE_TARGET" -> handleCreateTarget(step)
            "CONFIGURE_STRATEGY" -> handleConfigureStrategy(step)
            "OPEN_PROVIDER" -> handleOpenProvider(step)
            "LAUNCH_GAME_VISION" -> handleLaunchGameVision(step)
            "START_AUTOPILOT" -> handleStartAutopilot(step)
            "STOP_AUTOPILOT" -> handleStopAutopilot(step)
            "SWITCH_TAB", "ASSIGN_STRATEGY", "ADJUST_PARAMS", "PAUSE_TAB", "RESUME_TAB", "HOLD" ->
                handleMidGameStep(step)
            else -> StepExecutionOutcome.Failed("Unsupported command: ${step.command}")
        }
    }

    private suspend fun handleCreateTarget(step: AutonomousStepDto): StepExecutionOutcome {
        val rawAmount = step.targetAmountNgn ?: return StepExecutionOutcome.Failed("Missing target_amount_ngn")
        val targetAmount = MoneyMath.ngn(rawAmount).max(MoneyMath.ngn(100))
        val days = (step.days ?: 1).coerceIn(1, 31)
        val timeframe = when {
            days <= 1 -> TargetTimeframe.DAILY
            days <= 7 -> TargetTimeframe.WEEKLY
            else -> TargetTimeframe.MONTHLY
        }
        val rawStopLoss = step.stopLossNgn ?: (rawAmount * 0.6).coerceAtLeast(100.0)
        val stopLoss = MoneyMath.ngn(rawStopLoss).max(MoneyMath.ngn(100))

        val providerId = resolveProviderId(step.providerId)
        val strategy = resolveStrategy(step.strategyId)
            ?: return StepExecutionOutcome.Failed("No strategy found in local library")
        val gameId = step.gameId?.trim()?.uppercase()?.ifBlank { "AVIATOR" } ?: "AVIATOR"
        val title = step.targetTitle?.trim()?.takeIf { it.isNotBlank() }
            ?: "AI ${timeframe.label} Goal (${MoneyMath.formatCompactNaira(targetAmount)})"

        // Always ADD alongside existing targets (archivePrevious = false) so default/user targets stay intact
        val created = targetPortfolioManager.createTargetWithSplits(
            timeframe = timeframe,
            targetAmount = targetAmount,
            globalStopLoss = stopLoss,
            splits = listOf(
                SplitAllocationInput(
                    providerId = providerId,
                    gameId = gameId,
                    allocatedAmount = targetAmount,
                    strategyId = strategy.id,
                    autoLockOnHit = true
                )
            ),
            title = title,
            strategyId = strategy.id,
            archivePrevious = false
        )
        val splits = database.targetDao().getSplitsForTarget(created.id)
        lastContext.targetId = created.id
        lastContext.splitId = splits.firstOrNull()?.id
        lastContext.targetStopLoss = stopLoss
        lastContext.strategyId = strategy.id
        lastContext.providerId = providerId
        lastContext.selectedGameId = gameId

        onEnqueueCloudSync()
        return StepExecutionOutcome.Success(
            "Added ${timeframe.label} target ${MoneyMath.formatNaira(targetAmount)} (SL ${MoneyMath.formatNaira(stopLoss)}) • ${strategy.name}"
        )
    }

    private suspend fun handleConfigureStrategy(step: AutonomousStepDto): StepExecutionOutcome {
        val strategy = resolveStrategy(step.strategyId ?: lastContext.strategyId)
            ?: return StepExecutionOutcome.Failed("No strategy available to configure")

        val now = System.currentTimeMillis()
        val maxSafeBaseStake = lastContext.targetStopLoss
            ?.multiply(BigDecimal("0.50"))
            ?.max(MoneyMath.ngn(10))
            ?.min(MoneyMath.ngn(50000))
            ?: MoneyMath.ngn(50000)

        val nextBaseStake = step.baseStakeNgn?.let {
            MoneyMath.ngn(it).max(MoneyMath.ngn(10)).min(maxSafeBaseStake)
        } ?: strategy.baseStake
        val nextTargetOdds = step.targetOdds?.let {
            MoneyMath.ngn(it.coerceIn(LocalHardRiskValidator.MIN_TARGET_ODDS, LocalHardRiskValidator.MAX_TARGET_ODDS))
        } ?: strategy.targetOdds
        val nextWaitBelowOdds = step.waitBelowOdds?.let {
            MoneyMath.ngn(it.coerceIn(1.05, 5.0))
        } ?: strategy.waitBelowOdds
        val nextConsecutive = (step.consecutiveRounds ?: step.waitBelowRounds)?.coerceIn(
            LocalHardRiskValidator.MIN_WAIT_ROUNDS,
            LocalHardRiskValidator.MAX_WAIT_ROUNDS
        ) ?: strategy.consecutiveRounds
        val nextCooldown = (step.lossCooldownRounds ?: step.cooldownRounds)?.coerceIn(
            LocalHardRiskValidator.MIN_COOLDOWN_ROUNDS,
            LocalHardRiskValidator.MAX_COOLDOWN_ROUNDS
        ) ?: strategy.lossCooldownRounds
        val nextMaxSteps = step.maxSteps?.coerceIn(1, 10) ?: strategy.maxSteps
        val nextLossMultiplier = step.lossMultiplier?.let {
            MoneyMath.ngn(it.coerceIn(1.0, 3.5))
        } ?: strategy.lossMultiplier
        val nextTakeProfit = step.takeProfitNgn?.let {
            MoneyMath.ngn(it).max(MoneyMath.ngn(100))
        } ?: strategy.takeProfit
        val nextStopLoss = step.stopLossNgn?.let {
            MoneyMath.ngn(it).max(MoneyMath.ngn(100))
        } ?: strategy.stopLoss

        val updated = strategy.copy(
            baseStake = MoneyMath.clampStake(nextBaseStake),
            targetOdds = nextTargetOdds,
            waitBelowOdds = nextWaitBelowOdds,
            consecutiveRounds = nextConsecutive,
            lossCooldownRounds = nextCooldown,
            maxSteps = nextMaxSteps,
            lossMultiplier = nextLossMultiplier,
            takeProfit = nextTakeProfit,
            stopLoss = nextStopLoss,
            syncedToCloud = 0,
            updatedAt = now
        )
        database.strategyDao().upsert(updated)
        lastContext.strategyId = updated.id

        // If a tab is already active and assign_to_active_tab is true, bind immediately
        val targetTabId = step.tabId ?: lastContext.tabId
        if ((step.assignToActiveTab != false) && !targetTabId.isNullOrBlank()) {
            val rt = database.workspaceDao().getRuntimeState(targetTabId)
            if (rt != null) {
                database.workspaceDao().upsertRuntimeState(
                    rt.copy(
                        strategyId = updated.id,
                        currentStep = 1,
                        currentStake = MoneyMath.clampStake(updated.baseStake),
                        updatedAt = now
                    )
                )
                engine.onStrategyAssigned(targetTabId, "AI configured ${updated.name}")
            }
        }

        onEnqueueCloudSync()
        return StepExecutionOutcome.Success(
            "${updated.name}: stake ${MoneyMath.formatNaira(updated.baseStake)} • ${updated.targetOdds.toPlainString()}x • ${updated.maxSteps} steps"
        )
    }

    private suspend fun handleOpenProvider(step: AutonomousStepDto): StepExecutionOutcome {
        val providerId = resolveProviderId(step.providerId)
        val sites = database.sportsbookDao().observeEnabledSites().first()
        val site = sites.firstOrNull { it.providerId.equals(providerId, ignoreCase = true) }
            ?: sites.firstOrNull { it.providerId.equals("FOOTBALL_COM", ignoreCase = true) }
            ?: sites.firstOrNull()

        val resolvedProviderId = site?.providerId ?: "FOOTBALL_COM"
        val providerPlaybook = ProviderPlaybookRegistry.resolvePlaybook(resolvedProviderId)
        val defaultUrl = providerPlaybook.gamesLobbyUrl ?: site?.baseUrl ?: "https://www.football.com/ng/games"
        val desiredUrl = step.url?.let { TabManager.sanitizeHttpUrl(it) } ?: defaultUrl
        val gameId = step.gameId?.trim()?.uppercase()?.ifBlank { "AUTO_CRASH" }
            ?: lastContext.selectedGameId
        val strategy = resolveStrategy(step.strategyId ?: lastContext.strategyId)
        val now = System.currentTimeMillis()

        val allTabs = database.workspaceDao().observeTabs().first()
        val existingTab = allTabs.firstOrNull { it.providerId.equals(resolvedProviderId, ignoreCase = true) }
        val resolvedMode = resolveAutoExecutionMode(
            requestedMode = step.executionMode,
            providerId = resolvedProviderId,
            tabId = existingTab?.tabId,
            strategy = strategy,
            fallbackMode = existingTab?.executionMode ?: ExecutionMode.PAPER.name
        )
        val tabId = if (existingTab != null) {
            database.workspaceDao().upsertTab(
                existingTab.copy(
                    gameId = if (existingTab.gameId == "LOBBY" && gameId != "AUTO_CRASH") gameId else existingTab.gameId,
                    executionMode = resolvedMode,
                    isActiveTab = 1,
                    updatedAt = now
                )
            )
            existingTab.tabId
        } else {
            val newTabId = "tab_${UUID.randomUUID().toString().take(8)}"
            database.workspaceDao().upsertTab(
                BrowserTabEntity(
                    tabId = newTabId,
                    providerId = resolvedProviderId,
                    gameId = gameId,
                    title = "${site?.displayName ?: "Football.com"} Lobby",
                    currentUrl = desiredUrl,
                    iframeUrl = null,
                    sortOrder = allTabs.size,
                    isActiveTab = 1,
                    executionMode = resolvedMode,
                    updatedAt = now
                )
            )
            newTabId
        }
        database.workspaceDao().setActiveTab(tabId)

        if (strategy != null) {
            val existingRt = database.workspaceDao().getRuntimeState(tabId)
            val nextRt = existingRt?.copy(
                strategyId = strategy.id,
                targetSplitId = lastContext.splitId ?: existingRt.targetSplitId,
                currentStake = MoneyMath.clampStake(strategy.baseStake),
                updatedAt = now
            ) ?: BotRuntimeStateEntity(
                tabId = tabId,
                providerId = resolvedProviderId,
                gameId = gameId,
                strategyId = strategy.id,
                targetSplitId = lastContext.splitId,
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
            database.workspaceDao().upsertRuntimeState(nextRt)
        }

        lastContext.providerId = resolvedProviderId
        lastContext.tabId = tabId
        _missionState.update { it?.copy(activeTabId = tabId) }

        // Open Browser UI and ensure the tab is navigated to the provider's Games page (e.g. football.com/ng/games)
        val liveTabUrl = tabManager.navigationStates.value[tabId]?.currentUrl?.takeIf { it.isNotBlank() }
            ?: existingTab?.currentUrl
        val needsGamesNavigation = !step.url.isNullOrBlank() ||
            (providerPlaybook.gamesLobbyUrl != null && !providerPlaybook.isOnGamesLobbyUrl(liveTabUrl))
        val targetLoadUrl = if (!step.url.isNullOrBlank()) desiredUrl else (providerPlaybook.gamesLobbyUrl ?: desiredUrl)

        withContext(Dispatchers.Main) {
            tabManager.getOrCreateSession(tabId, targetLoadUrl)
            if (needsGamesNavigation) {
                tabManager.loadUrl(tabId, targetLoadUrl)
            }
            onOpenBrowser()
        }

        // Wait patiently for full browser load + calm human settle before proceeding
        awaitTabPageLoad(tabId, timeoutMs = 15_000L)
        delay(1_600L)

        return StepExecutionOutcome.Success(
            "Opened ${site?.displayName ?: resolvedProviderId} Games page"
        )
    }

    private suspend fun handleLaunchGameVision(step: AutonomousStepDto): StepExecutionOutcome {
        // Ensure a provider tab is open first
        if (lastContext.tabId.isNullOrBlank()) {
            val openOutcome = handleOpenProvider(
                AutonomousStepDto(
                    command = "OPEN_PROVIDER",
                    providerId = step.providerId ?: lastContext.providerId,
                    gameId = step.targetGame ?: step.gameId ?: "AUTO_CRASH",
                    strategyId = lastContext.strategyId
                )
            )
            if (openOutcome !is StepExecutionOutcome.Success) return openOutcome
        }

        val tabId = step.tabId?.takeIf { it.isNotBlank() } ?: lastContext.tabId
            ?: return StepExecutionOutcome.Failed("No browser tab available for Vision scan")
        val tab = database.workspaceDao().getTabById(tabId)
            ?: return StepExecutionOutcome.Failed("Browser tab $tabId no longer exists")
        val providerId = resolveProviderId(step.providerId ?: tab.providerId)
        val preferredRoster = preferredCrashGamesProvider()
            .ifEmpty { ProviderPlaybookRegistry.DEFAULT_SELECTED_CRASH_GAMES }
        val targetGame = step.targetGame?.trim()?.ifBlank { null }
            ?: step.gameId?.trim()?.ifBlank { null }
            ?: preferredRoster.first()

        // Bring Browser screen to foreground and wait for GeckoView surface attachment
        withContext(Dispatchers.Main) { onOpenBrowser() }
        val attached = awaitFrameCapturerAttached(timeoutMs = 8_000L)
        if (!attached) {
            return StepExecutionOutcome.Failed("Browser view did not attach in time")
        }

        // Only skip lobby navigation if a GENUINE crash game frame (not the lobby!) is already streaming live telemetry
        val telemetry = engine.liveTelemetry.value[tabId]
        val tabLooksLikeLobby = tab.title.contains("Lobby", ignoreCase = true) ||
            tab.gameId.equals("LOBBY", ignoreCase = true)
        val hasVerifiedCrashStream = telemetry?.iframeConnected == true &&
            !tabLooksLikeLobby &&
            (telemetry.liveMultiplier != null || telemetry.recentMultipliers.isNotEmpty())
        if (hasVerifiedCrashStream && (targetGame.uppercase() in HybridLobbyNavigator.AUTO_DISCOVERY_TARGETS || tab.gameId.equals(targetGame, ignoreCase = true))) {
            engine.pushActiveOtaSelectorsToTab(tabId)
            return StepExecutionOutcome.Success("Crash game already loaded (${tab.title})")
        }

        val currentUrl = tabManager.navigationStates.value[tabId]?.currentUrl?.ifBlank { tab.currentUrl }
            ?: tab.currentUrl
        val navOverrides = navOrderOverridesProvider()
        val resolvedPlaybook = ProviderPlaybookRegistry.resolvePlaybook(
            providerId = providerId,
            currentUrl = currentUrl,
            customOrderOverrides = navOverrides
        )
        val activeChainText = resolvedPlaybook.orderedStrategies.joinToString(" → ") { it.shortLabel }
        val activeStepIndex = _missionState.value?.steps?.firstOrNull { it.status == MissionStepStatus.RUNNING }?.index
        if (activeStepIndex != null) {
            updateStep(
                activeStepIndex,
                MissionStepStatus.RUNNING,
                "Opening ${ProviderPlaybookRegistry.resolveDisplayName(targetGame)} via $activeChainText"
            )
        }

        return when (
            val navResult = hybridLobbyNavigator.navigateToGame(
                tabId = tabId,
                providerId = providerId,
                gameId = targetGame,
                lobbyUrl = currentUrl,
                preferredCrashGames = preferredRoster,
                customNavOrderOverrides = navOverrides
            )
        ) {
            is VisionNavResult.Success -> {
                val chosenTitle = navResult.selectedGameName?.trim()?.takeIf { it.isNotBlank() }
                    ?: if (targetGame.uppercase() !in HybridLobbyNavigator.AUTO_DISCOVERY_TARGETS) {
                        ProviderPlaybookRegistry.resolveDisplayName(targetGame)
                    } else {
                        "Crash Game"
                    }
                val chosenGameId = chosenTitle.uppercase().replace(Regex("[^A-Z0-9]+"), "_").trim('_').ifBlank { "CRASH" }
                val now = System.currentTimeMillis()

                database.workspaceDao().upsertTab(
                    tab.copy(
                        gameId = chosenGameId,
                        title = chosenTitle,
                        iframeUrl = navResult.iframeUrl ?: tab.iframeUrl,
                        updatedAt = now
                    )
                )
                database.workspaceDao().getRuntimeState(tabId)?.let { rt ->
                    database.workspaceDao().upsertRuntimeState(
                        rt.copy(gameId = chosenGameId, updatedAt = now)
                    )
                }
                lastContext.selectedGameId = chosenGameId
                lastContext.selectedGameTitle = chosenTitle
                engine.pushActiveOtaSelectorsToTab(tabId)

                val via = if (navResult.usedVision) "AI Vision" else "Calibrated / DOM Navigator"
                StepExecutionOutcome.Success("$via entered $chosenTitle")
            }

            is VisionNavResult.NeedsUserIntervention -> {
                StepExecutionOutcome.PausedNeedsUser(
                    "${navResult.blocker}: ${navResult.reason}. Complete it in the browser, then tap Resume."
                )
            }

            is VisionNavResult.Failed -> {
                StepExecutionOutcome.Failed(navResult.reason)
            }
        }
    }

    private suspend fun handleStartAutopilot(step: AutonomousStepDto): StepExecutionOutcome {
        val tabId = step.tabId?.takeIf { it.isNotBlank() }
            ?: lastContext.tabId
            ?: database.workspaceDao().observeTabs().first().firstOrNull { it.isActiveTab == 1 }?.tabId
            ?: return StepExecutionOutcome.Failed("No active tab to start Autopilot on")

        val tab = database.workspaceDao().getTabById(tabId)
            ?: return StepExecutionOutcome.Failed("Tab $tabId not found")
        val strategy = resolveStrategy(step.strategyId ?: lastContext.strategyId)
            ?: return StepExecutionOutcome.Failed("No strategy available to arm Autopilot")
        val now = System.currentTimeMillis()

        // Automatically use REAL mode when live sportsbook wallet balance is funded (unless PAPER explicitly requested)
        val effectiveMode = resolveAutoExecutionMode(
            requestedMode = step.executionMode,
            providerId = tab.providerId,
            tabId = tabId,
            strategy = strategy,
            fallbackMode = tab.executionMode
        )
        if (effectiveMode != tab.executionMode) {
            database.workspaceDao().upsertTab(tab.copy(executionMode = effectiveMode, updatedAt = now))
        }

        val existingRt = database.workspaceDao().getRuntimeState(tabId)
        val runtimeToArm = existingRt?.copy(
            strategyId = strategy.id,
            targetSplitId = lastContext.splitId ?: existingRt.targetSplitId,
            currentStake = MoneyMath.clampStake(strategy.baseStake),
            isRunning = 1,
            needsResumeConfirmation = 0,
            updatedAt = now
        ) ?: BotRuntimeStateEntity(
            tabId = tabId,
            providerId = tab.providerId,
            gameId = tab.gameId,
            strategyId = strategy.id,
            targetSplitId = lastContext.splitId,
            currentStep = 1,
            currentStake = MoneyMath.clampStake(strategy.baseStake),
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

        // Enforce Pre-Arm DOM Self-Test Gate before arming REAL stakes
        if (effectiveMode == ExecutionMode.REAL.name) {
            when (val gate = engine.verifyDomBeforeRealArm(tabId)) {
                is DomSelfTestGateResult.Failed -> {
                    return StepExecutionOutcome.Failed(
                        "Safety Gate blocked REAL arming: missing DOM selectors (${gate.missingKeys.joinToString()})"
                    )
                }
                DomSelfTestGateResult.NoGameFrameAttached,
                DomSelfTestGateResult.Passed -> Unit
            }
        }

        withContext(Dispatchers.Main) { onStartEngineService() }
        database.workspaceDao().upsertRuntimeState(runtimeToArm)
        database.workspaceDao().armTabBot(tabId, now)
        engine.onBotArmed(tabId, "AI Autopilot armed (${strategy.name} • $effectiveMode)")

        return StepExecutionOutcome.Success(
            "Autopilot armed on ${lastContext.selectedGameTitle ?: tab.title} (${strategy.name} • $effectiveMode)"
        )
    }

    private suspend fun handleStopAutopilot(step: AutonomousStepDto): StepExecutionOutcome {
        val now = System.currentTimeMillis()
        val targetTabId = step.tabId?.takeIf { it.isNotBlank() }
        return if (targetTabId != null) {
            database.workspaceDao().disarmTabBot(targetTabId, now)
            engine.onBotPaused(targetTabId, "AI Agent stopped tab: ${step.reason}")
            StepExecutionOutcome.Success("Paused Autopilot on tab ${targetTabId.takeLast(6)}")
        } else {
            val runningIds = database.workspaceDao().getRunningStates().map { it.tabId }
            database.workspaceDao().pauseAllBots(now)
            engine.onAllBotsPaused(runningIds)
            StepExecutionOutcome.Success("Paused all active bots (${runningIds.size})")
        }
    }

    private suspend fun handleMidGameStep(step: AutonomousStepDto): StepExecutionOutcome {
        val targetTabId = step.tabId ?: step.fromTabId ?: lastContext.tabId
        val fromRt = targetTabId?.let { database.workspaceDao().getRuntimeState(it) }
        val fromPending = targetTabId?.let { database.workspaceDao().getPendingBetsForTab(it).isNotEmpty() } ?: false
        val openTabs = database.workspaceDao().observeTabs().first().map { it.tabId }.toSet()
        val stratIds = database.strategyDao().observeAllStrategies().first().map { it.id }.toSet()

        val midAction = MidGameActionDto(
            command = step.command.uppercase(),
            fromTabId = step.fromTabId ?: targetTabId,
            toTabId = step.toTabId,
            tabId = targetTabId,
            strategyId = step.strategyId,
            targetOdds = step.targetOdds,
            waitBelowRounds = step.waitBelowRounds ?: step.consecutiveRounds,
            lossCooldownRounds = step.lossCooldownRounds,
            cooldownRounds = step.cooldownRounds,
            reason = step.reason
        )

        return when (
            val verdict = localHardRiskValidator.validate(
                action = midAction,
                context = LocalRiskValidationContext(
                    autonomyMode = AutonomyMode.FULL_AUTOPILOT, // Mission already approved or in FULL mode
                    martingaleSwitchPolicy = activeMartingalePolicy,
                    fromTabHasInFlightBet = fromPending,
                    fromTabCurrentStep = fromRt?.currentStep ?: 1,
                    knownOpenTabIds = openTabs,
                    knownStrategyIds = stratIds
                )
            )
        ) {
            is LocalRiskVerdict.Rejected -> StepExecutionOutcome.Failed(verdict.reason)
            is LocalRiskVerdict.RequireUserApproval -> {
                engine.executeValidatedMidGameAction(verdict.sanitizedAction)
                StepExecutionOutcome.Success("Executed ${verdict.sanitizedAction.command}")
            }
            is LocalRiskVerdict.ExecuteAuto -> {
                engine.executeValidatedMidGameAction(verdict.sanitizedAction)
                StepExecutionOutcome.Success(
                    "Executed ${verdict.sanitizedAction.command}" +
                        if (verdict.note.isNotBlank()) " (${verdict.note})" else ""
                )
            }
        }
    }

    private suspend fun resolveStrategy(requestedId: String?): StrategyEntity? {
        val all = database.strategyDao().observeAllStrategies().first()
        if (all.isEmpty()) return null
        if (!requestedId.isNullOrBlank()) {
            all.firstOrNull { it.id.equals(requestedId.trim(), ignoreCase = true) }?.let { return it }
            all.firstOrNull { it.name.equals(requestedId.trim(), ignoreCase = true) }?.let { return it }
            all.firstOrNull { it.type.equals(requestedId.trim(), ignoreCase = true) }?.let { return it }
        }
        return all.firstOrNull { it.id == "strat_triggered_martingale" } ?: all.first()
    }

    private suspend fun resolveAutoExecutionMode(
        requestedMode: String?,
        providerId: String,
        tabId: String?,
        strategy: StrategyEntity?,
        fallbackMode: String
    ): String {
        val explicit = requestedMode?.trim()?.uppercase()
        if (explicit == ExecutionMode.PAPER.name) return ExecutionMode.PAPER.name

        val minRequired = strategy?.baseStake?.max(MoneyMath.ngn(10)) ?: MoneyMath.ngn(10)
        val tabRealBal = tabId?.let { id ->
            engine.liveTelemetry.value[id]?.realWalletBalance
                ?: database.workspaceDao().getRuntimeState(id)?.lastKnownBalance
        }
        val providerMaxBal = database.workspaceDao().observeTabs().first()
            .filter { it.providerId.equals(providerId, ignoreCase = true) }
            .mapNotNull { t ->
                engine.liveTelemetry.value[t.tabId]?.realWalletBalance
                    ?: database.workspaceDao().getRuntimeState(t.tabId)?.lastKnownBalance
            }
            .maxOrNull()

        val fundedBalance = listOfNotNull(tabRealBal, providerMaxBal).maxOrNull() ?: MoneyMath.ZERO
        if (fundedBalance >= minRequired) {
            return ExecutionMode.REAL.name
        }
        if (explicit == ExecutionMode.REAL.name) {
            return if (fundedBalance > MoneyMath.ZERO) ExecutionMode.REAL.name else ExecutionMode.PAPER.name
        }
        return fallbackMode.takeIf { it == ExecutionMode.PAPER.name || it == ExecutionMode.REAL.name }
            ?: ExecutionMode.PAPER.name
    }

    private fun resolveProviderId(raw: String?): String {
        val cleaned = raw?.trim()?.uppercase().orEmpty()
        return when {
            cleaned.isBlank() || cleaned.contains("FOOTBALL") -> "FOOTBALL_COM"
            cleaned.contains("SPORTY") -> "SPORTYBET"
            cleaned.contains("BET9JA") -> "BET9JA"
            else -> cleaned
        }
    }

    private suspend fun awaitTabPageLoad(tabId: String, timeoutMs: Long) {
        val start = System.currentTimeMillis()
        var sawLoading = false
        while (System.currentTimeMillis() - start < timeoutMs) {
            val nav = tabManager.navigationStates.value[tabId]
            if (nav != null) {
                if (nav.isLoading) {
                    sawLoading = true
                } else if (nav.currentUrl.isNotBlank() && (sawLoading || nav.loadingProgress >= 100 || System.currentTimeMillis() - start > 2_500L)) {
                    return
                }
            }
            delay(250L)
        }
    }

    private suspend fun awaitFrameCapturerAttached(timeoutMs: Long): Boolean {
        val start = System.currentTimeMillis()
        while (System.currentTimeMillis() - start < timeoutMs) {
            if (frameCapturer.isAttached()) return true
            delay(200L)
        }
        return frameCapturer.isAttached()
    }

    private fun updateStep(index: Int, status: MissionStepStatus, detail: String) {
        _missionState.update { state ->
            if (state == null) return@update null
            state.copy(
                activeTabId = lastContext.tabId ?: state.activeTabId,
                steps = state.steps.map { item ->
                    if (item.index == index) item.copy(status = status, detail = detail) else item
                }
            )
        }
    }

    private sealed interface StepExecutionOutcome {
        data class Success(val detail: String) : StepExecutionOutcome
        data class PausedNeedsUser(val reason: String) : StepExecutionOutcome
        data class Failed(val reason: String) : StepExecutionOutcome
    }

    companion object {
        private const val TAG = "TerBetMissionExec"

        fun formatStepLabel(step: AutonomousStepDto): String {
            return when (step.command.trim().uppercase()) {
                "CREATE_TARGET" -> {
                    val amt = step.targetAmountNgn?.let { MoneyMath.formatCompactNaira(MoneyMath.ngn(it)) } ?: "Goal"
                    val days = step.days ?: 1
                    "Create $amt target (${if (days == 1) "Today" else "${days}d"})"
                }
                "CONFIGURE_STRATEGY" -> {
                    val parts = buildList {
                        step.baseStakeNgn?.let { add("₦${it.toInt()}") }
                        step.targetOdds?.let { add("${it}x") }
                        step.maxSteps?.let { add("${it} steps") }
                    }
                    val suffix = if (parts.isNotEmpty()) " (${parts.joinToString(" • ")})" else ""
                    "Configure strategy$suffix"
                }
                "OPEN_PROVIDER" -> {
                    val prov = when ((step.providerId ?: "FOOTBALL_COM").uppercase()) {
                        "FOOTBALL_COM" -> "Football.com"
                        "SPORTYBET" -> "SportyBet"
                        "BET9JA" -> "Bet9ja"
                        else -> step.providerId ?: "Football.com"
                    }
                    "Open $prov lobby"
                }
                "LAUNCH_GAME_VISION" -> {
                    val tg = step.targetGame ?: step.gameId ?: "AUTO_CRASH"
                    if (tg.uppercase() in HybridLobbyNavigator.AUTO_DISCOVERY_TARGETS) {
                        "Find & enter crash game"
                    } else {
                        "Enter ${ProviderPlaybookRegistry.resolveDisplayName(tg)}"
                    }
                }
                "START_AUTOPILOT" -> "Arm & start live Autopilot"
                "STOP_AUTOPILOT" -> "Pause Autopilot"
                "SWITCH_TAB" -> "Switch active game tab"
                "ASSIGN_STRATEGY" -> "Assign strategy ${step.strategyId.orEmpty()}"
                "ADJUST_PARAMS" -> "Tune live strategy parameters"
                "PAUSE_TAB" -> "Pause game tab"
                "RESUME_TAB" -> "Resume game tab"
                else -> step.command
            }
        }
    }
}
