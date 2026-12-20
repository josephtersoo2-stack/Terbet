package com.terbet.strategy.engine

import com.terbet.core.database.BotRuntimeStateEntity
import com.terbet.core.database.OrchestratorConfigEntity
import com.terbet.core.database.StrategyEntity
import com.terbet.core.database.TargetEntity
import com.terbet.core.database.TargetSplitEntity
import com.terbet.core.database.TerBetDatabase
import com.terbet.core.model.ArbitrationMode
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.ProgressionMode
import com.terbet.core.model.TabExecutionState
import com.terbet.core.model.TargetTimeframe
import com.terbet.core.network.TabSummaryDto
import com.terbet.strategy.model.PendingStrategyEditPayload
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.math.BigDecimal
import java.util.concurrent.ConcurrentHashMap
import kotlin.random.Random

sealed interface DispatchPermit {
    data class Allowed(val jitterAppliedMs: Long) : DispatchPermit
    data class Denied(
        val reason: String,
        val expired: Boolean = false,
        val blockedState: TabExecutionState? = null
    ) : DispatchPermit
}

sealed interface FleetRiskVerdict {
    data object Continue : FleetRiskVerdict
    data class AccountSliceLocked(val splitId: String, val providerId: String) : FleetRiskVerdict
    data class AccountStopLossHalted(
        val splitId: String,
        val providerId: String,
        val rebalancedRemainingSlices: Int
    ) : FleetRiskVerdict
    data class FleetTargetHit(val fleetPnl: BigDecimal, val target: BigDecimal) : FleetRiskVerdict
    data class FleetStopLossEmergencyStop(val fleetPnl: BigDecimal, val limit: BigDecimal) : FleetRiskVerdict
}

sealed interface LiveEditOutcome {
    data class AppliedImmediately(val summary: String) : LiveEditOutcome
    data class QueuedForNextCycle(val summary: String) : LiveEditOutcome
    data class DeferredUntilRoundSettles(val summary: String) : LiveEditOutcome
}

sealed interface StaleRecoveryAction {
    data class ReloadTab(
        val tabId: String,
        val attempt: Int,
        val maxAttempts: Int,
        val reconciledCount: Int,
        val resumedScouting: Boolean,
        val message: String
    ) : StaleRecoveryAction

    data class CooldownActive(
        val tabId: String,
        val remainingMs: Long,
        val attempt: Int
    ) : StaleRecoveryAction

    data class AlertExhausted(
        val tabId: String,
        val maxAttempts: Int,
        val message: String
    ) : StaleRecoveryAction
}

/**
 * Multi-Tab Execution, Arbitration & Fleet Risk Orchestrator (`MultiTabOrchestrator`).
 *
 * Coordinates concurrent multi-account trading across open GeckoView tabs:
 * - Runtime-switchable arbitration modes (`PARALLEL_PER_WALLET`, `HYBRID_STEP_HANDOVER`, `STRICT_SINGLE_MUTEX`)
 * - Deep-ladder safety valve (enabled by default in Parallel mode: block new Step 1 entries when
 *   N tabs reach Step >= threshold)
 * - Randomized 50–150 ms cross-tab dispatch jitter spacing
 * - 1-round signal expiry (`TRIGGER_EXPIRED`)
 * - Exclusive `FOREGROUND_VISION_LOCK` for lobby rescue
 * - Per-account slice locking + stop-loss halting + fleet daily stop-loss & profit targets
 * - Safe-round-boundary queuing of mid-cycle strategy edits (`base_stake`, `progression_mode`, `targetOdds`)
 */
class MultiTabOrchestrator(
    private val database: TerBetDatabase,
    private val progressionCalculator: ProgressionCalculator,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val jitterGeneratorMs: (Int, Int) -> Long = { minMs, maxMs ->
        val lo = minMs.coerceAtLeast(0)
        val hi = maxMs.coerceAtLeast(lo)
        if (hi <= lo) lo.toLong() else Random.nextLong(lo.toLong(), hi.toLong() + 1L)
    },
    private val sleepFn: suspend (Long) -> Unit = { ms -> if (ms > 0L) delay(ms) }
) {
    private val arbitrationMutex = Mutex()
    private val dispatchSpacingMutex = Mutex()
    private val foregroundVisionMutex = Mutex()

    private val roundCountersByTab = ConcurrentHashMap<String, Long>()
    private val sessionPauseUntilByTarget = ConcurrentHashMap<String, Long>()
    private val staleRecoveryStates = ConcurrentHashMap<String, StaleRecoveryState>()

    private data class StaleRecoveryState(
        val retryCount: Int = 0,
        val lastReloadAtMs: Long = 0L,
        val alerted: Boolean = false
    )

    @Volatile
    private var activeCycleOwnerTabId: String? = null

    @Volatile
    private var lastGlobalDispatchMs: Long = 0L

    @Volatile
    var visionForegroundOwnerTabId: String? = null
        private set

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    fun currentRoundIndex(tabId: String): Long = roundCountersByTab[tabId] ?: 0L

    fun incrementRoundCounter(tabId: String): Long =
        roundCountersByTab.compute(tabId) { _, prev -> (prev ?: 0L) + 1L } ?: 1L

    suspend fun getOrSeedConfig(): OrchestratorConfigEntity {
        val existing = database.orchestratorConfigDao().getConfig()
        if (existing != null) return existing
        val defaultCfg = OrchestratorConfigEntity(id = "default", updatedAtMs = clockMs())
        database.orchestratorConfigDao().upsert(defaultCfg)
        return defaultCfg
    }

    suspend fun <T> withForegroundVisionLock(tabId: String, block: suspend () -> T): T {
        return foregroundVisionMutex.withLock {
            visionForegroundOwnerTabId = tabId
            try {
                block()
            } finally {
                visionForegroundOwnerTabId = null
            }
        }
    }

    /**
     * Evaluates whether [tabId] may dispatch a bet in this WAITING window under the active
     * arbitration mode, deep-ladder valve, 1-round signal expiry, and cross-tab jitter spacing.
     */
    suspend fun evaluateDispatchPermit(
        tabId: String,
        runtime: BotRuntimeStateEntity,
        allRuntimeStates: List<BotRuntimeStateEntity>,
        config: OrchestratorConfigEntity
    ): DispatchPermit {
        val now = clockMs()
        val state = runCatching { TabExecutionState.valueOf(runtime.tabState.uppercase()) }
            .getOrDefault(TabExecutionState.IDLE)

        if (runtime.isRunning != 1) {
            return DispatchPermit.Denied("Tab is paused", blockedState = TabExecutionState.IDLE)
        }
        when (state) {
            TabExecutionState.PARKED_COOLOFF -> {
                return DispatchPermit.Denied("Cold-Wave cooloff active", blockedState = TabExecutionState.PARKED_COOLOFF)
            }
            TabExecutionState.SLICE_LOCKED -> {
                return DispatchPermit.Denied("Account profit slice locked", blockedState = TabExecutionState.SLICE_LOCKED)
            }
            TabExecutionState.STOP_LOSS_HALTED -> {
                return DispatchPermit.Denied("Account daily stop-loss halted", blockedState = TabExecutionState.STOP_LOSS_HALTED)
            }
            TabExecutionState.DOM_ERROR -> {
                return DispatchPermit.Denied("Tab DOM error active", blockedState = TabExecutionState.DOM_ERROR)
            }
            else -> Unit
        }

        // Check session pacing cooldown if active
        val pacingUntil = sessionPauseUntilByTarget["daily"]
        if (config.sessionPacingEnabled == 1 && pacingUntil != null && now < pacingUntil && runtime.currentStep <= 1) {
            val remMin = ((pacingUntil - now) / 60_000L).coerceAtLeast(1L)
            return DispatchPermit.Denied("Session pacing cooldown (${remMin}m left)")
        }

        // 1-Round Signal Expiry Rule (`TRIGGER_EXPIRED`)
        val currentRound = currentRoundIndex(tabId)
        if (runtime.currentStep <= 1 &&
            runtime.signalValidUntilRound > 0L &&
            currentRound > runtime.signalValidUntilRound
        ) {
            return DispatchPermit.Denied(
                reason = "TRIGGER_EXPIRED: Trigger window missed (${currentRound} > ${runtime.signalValidUntilRound})",
                expired = true
            )
        }

        val mode = runCatching { ArbitrationMode.valueOf(config.arbitrationMode.uppercase()) }
            .getOrDefault(ArbitrationMode.PARALLEL_PER_WALLET)

        val permitDenied: DispatchPermit.Denied? = arbitrationMutex.withLock {
            val otherRunning = allRuntimeStates.filter { it.tabId != tabId && it.isRunning == 1 }
            val otherActiveCycles = otherRunning.filter {
                it.tabState == TabExecutionState.ACTIVE_CYCLE.name || it.currentStep > 1
            }

            when (mode) {
                ArbitrationMode.STRICT_SINGLE_MUTEX -> {
                    val owner = activeCycleOwnerTabId
                    val blockedByOwner = owner != null && owner != tabId &&
                        otherRunning.any { it.tabId == owner && it.tabState == TabExecutionState.ACTIVE_CYCLE.name }
                    if (blockedByOwner || (runtime.currentStep <= 1 && otherActiveCycles.isNotEmpty())) {
                        return@withLock DispatchPermit.Denied("Strict Single Mutex active on another tab")
                    }
                    activeCycleOwnerTabId = tabId
                }

                ArbitrationMode.HYBRID_STEP_HANDOVER -> {
                    val owner = activeCycleOwnerTabId
                    val ownerRuntime = otherRunning.firstOrNull { it.tabId == owner }
                    val ownerStillLocked = owner != null &&
                        owner != tabId &&
                        ownerRuntime != null &&
                        ownerRuntime.tabState == TabExecutionState.ACTIVE_CYCLE.name
                    if (ownerStillLocked && runtime.currentStep <= 1) {
                        return@withLock DispatchPermit.Denied("Hybrid handover lock held by ${ownerRuntime?.providerId}")
                    }
                    if (owner == null || owner == tabId || !ownerStillLocked) {
                        activeCycleOwnerTabId = tabId
                    }
                }

                ArbitrationMode.PARALLEL_PER_WALLET -> {
                    if (runtime.currentStep <= 1) {
                        val activeStakingCount = otherActiveCycles.size
                        if (activeStakingCount >= config.maxConcurrentActiveTabs.coerceIn(1, 6)) {
                            return@withLock DispatchPermit.Denied(
                                "Max concurrent active tabs (${config.maxConcurrentActiveTabs}) reached"
                            )
                        }
                        if (config.deepLadderSafetyEnabled == 1) {
                            val threshold = config.deepLadderStepThreshold.coerceAtLeast(2)
                            val deepTabsCount = otherRunning.count {
                                it.tabState == TabExecutionState.ACTIVE_CYCLE.name && it.currentStep >= threshold
                            }
                            if (deepTabsCount >= config.maxConcurrentDeepLadders.coerceIn(1, 6)) {
                                return@withLock DispatchPermit.Denied(
                                    "Deep-Ladder Valve: $deepTabsCount tab(s) at Step ≥$threshold — holding Step 1"
                                )
                            }
                        }
                    }
                }
            }
            null
        }

        if (permitDenied != null) return permitDenied

        // Cross-Tab Randomized Jitter Spacing (50–150 ms default)
        val appliedJitter = dispatchSpacingMutex.withLock {
            val minGap = config.dispatchJitterMinMs.coerceIn(0, 500)
            val maxGap = config.dispatchJitterMaxMs.coerceIn(minGap, 1500)
            val targetGap = jitterGeneratorMs(minGap, maxGap)
            val nowDispatch = clockMs()
            val elapsed = (nowDispatch - lastGlobalDispatchMs).coerceAtLeast(0L)
            val sleepNeeded = if (lastGlobalDispatchMs == 0L) 0L else (targetGap - elapsed).coerceAtLeast(0L)
            if (sleepNeeded > 0L) {
                sleepFn(sleepNeeded)
            }
            lastGlobalDispatchMs = clockMs()
            sleepNeeded
        }

        return DispatchPermit.Allowed(jitterAppliedMs = appliedJitter)
    }

    suspend fun onTabParkedCooloff(tabId: String) {
        arbitrationMutex.withLock {
            if (activeCycleOwnerTabId == tabId) {
                activeCycleOwnerTabId = null
            }
        }
    }

    suspend fun onTabCycleClosed(tabId: String) {
        arbitrationMutex.withLock {
            if (activeCycleOwnerTabId == tabId) {
                activeCycleOwnerTabId = null
            }
        }
    }

    /**
     * Evaluates per-account slice locks, per-account daily stop-losses, optional split rebalancing,
     * fleet daily profit target, and fleet daily stop-loss after a REAL round settles.
     */
    suspend fun evaluateFleetAndSliceGuards(
        tabId: String,
        splitId: String?,
        runtime: BotRuntimeStateEntity,
        config: OrchestratorConfigEntity,
        nowMs: Long = clockMs()
    ): FleetRiskVerdict {
        val dailyTarget = database.targetDao().getLatestNonArchivedTargetForTimeframe(TargetTimeframe.DAILY.name)
        val splits = dailyTarget?.let { database.targetDao().getSplitsForTarget(it.id) }.orEmpty()
        val totalFleetPnl = if (dailyTarget != null) {
            dailyTarget.currentAmount
        } else {
            database.workspaceDao().getRunningStates().fold(MoneyMath.ZERO) { acc, st -> acc.add(st.sessionProfit) }
        }

        val effectiveFleetStopLoss = config.fleetDailyStopLoss.max(MoneyMath.ngn(50))
        if (totalFleetPnl <= effectiveFleetStopLoss.negate()) {
            database.workspaceDao().pauseAllBots(nowMs)
            if (dailyTarget != null) {
                database.targetDao().updateTargetStatus(dailyTarget.id, "FAILED", nowMs)
            }
            return FleetRiskVerdict.FleetStopLossEmergencyStop(totalFleetPnl, effectiveFleetStopLoss)
        }

        val effectiveFleetTarget = config.fleetDailyProfitTarget.max(MoneyMath.ngn(50))
        if (totalFleetPnl >= effectiveFleetTarget) {
            database.workspaceDao().pauseAllBots(nowMs)
            if (dailyTarget != null) {
                database.targetDao().updateTargetStatus(dailyTarget.id, "COMPLETED", nowMs)
            }
            return FleetRiskVerdict.FleetTargetHit(totalFleetPnl, effectiveFleetTarget)
        }

        if (splitId != null) {
            val split = splits.firstOrNull { it.id == splitId } ?: database.targetDao().getSplitById(splitId)
            if (split != null) {
                val accountStopLoss = split.accountDailyStopLoss.max(MoneyMath.ngn(50))
                if (runtime.sessionProfit <= accountStopLoss.negate()) {
                    database.targetDao().updateSplitStatus(split.id, "FAILED", nowMs)
                    database.workspaceDao().transitionTabState(
                        tabId = tabId,
                        newTabState = TabExecutionState.STOP_LOSS_HALTED.name,
                        isRunning = 0,
                        nowMs = nowMs
                    )
                    onTabCycleClosed(tabId)
                    var rebalancedCount = 0
                    if (config.rebalanceOnAccountStop == 1 && dailyTarget != null) {
                        val remainingGoal = dailyTarget.targetAmount.subtract(totalFleetPnl).max(MoneyMath.ZERO)
                        val activeSiblings = splits.filter {
                            it.id != split.id && it.status != "FAILED" && it.isSliceLocked == 0 && it.status != "COMPLETED"
                        }
                        if (activeSiblings.isNotEmpty() && remainingGoal > MoneyMath.ZERO) {
                            val newSlicePerTab = remainingGoal
                                .divide(BigDecimal(activeSiblings.size), MoneyMath.SCALE, MoneyMath.ROUNDING)
                                .max(MoneyMath.ngn(50))
                            activeSiblings.forEach { sibling ->
                                val nextAlloc = sibling.currentAmount.add(newSlicePerTab).max(sibling.allocatedAmount)
                                database.targetDao().updateSliceAllocationAndUnlock(sibling.id, nextAlloc, nowMs)
                                rebalancedCount++
                            }
                        }
                    }
                    return FleetRiskVerdict.AccountStopLossHalted(split.id, split.providerId, rebalancedCount)
                }

                if (config.sliceLockEnabled == 1 &&
                    split.autoLockOnHit == 1 &&
                    split.currentAmount >= split.allocatedAmount
                ) {
                    database.targetDao().setSliceLockState(split.id, locked = 1, status = "COMPLETED", nowMs = nowMs)
                    database.workspaceDao().transitionTabState(
                        tabId = tabId,
                        newTabState = TabExecutionState.SLICE_LOCKED.name,
                        isRunning = 0,
                        nowMs = nowMs
                    )
                    onTabCycleClosed(tabId)
                    return FleetRiskVerdict.AccountSliceLocked(split.id, split.providerId)
                }
            }
        }

        return FleetRiskVerdict.Continue
    }

    /**
     * Queues mid-cycle edits to `baseStake`, `progressionMode`, and `targetOdds` in
     * `pending_config_edits_json` while applying tightened `maxSteps`, slice limits, or
     * pause toggles safely after the current in-flight round settles (never dropping `in_flight_bet_journal`).
     */
    suspend fun queueOrApplyLiveStrategyEdit(
        tabId: String,
        newBaseStake: BigDecimal? = null,
        newProgressionMode: ProgressionMode? = null,
        newTargetOdds: BigDecimal? = null,
        newMaxSteps: Int? = null,
        newColdPauseEnabled: Boolean? = null,
        newSliceTarget: BigDecimal? = null
    ): LiveEditOutcome {
        val now = clockMs()
        val runtime = database.workspaceDao().getRuntimeState(tabId)
            ?: return LiveEditOutcome.AppliedImmediately("Tab runtime not initialized")
        val strategy = database.strategyDao().getById(runtime.strategyId)
            ?: return LiveEditOutcome.AppliedImmediately("Strategy not found")
        val hasPendingBet = database.workspaceDao().getPendingBetsForTab(tabId).isNotEmpty()
        val inActiveCycle = runtime.currentStep > 1 || hasPendingBet

        // Apply safe immediate guardrails (maxSteps tightening, coldPauseEnabled, slice limits)
        // when no bet is currently in-flight; if a bet is in-flight, defer so active journal settles intact.
        val hasImmediateFieldChange = newMaxSteps != null || newColdPauseEnabled != null || newSliceTarget != null
        val hasCycleFieldChange = newBaseStake != null || newProgressionMode != null || newTargetOdds != null

        if (!inActiveCycle) {
            val clampedBase = newBaseStake?.let { MoneyMath.clampStake(it) } ?: strategy.baseStake
            val updatedStrat = strategy.copy(
                baseStake = clampedBase,
                progressionMode = newProgressionMode?.name ?: strategy.progressionMode,
                targetOdds = newTargetOdds?.max(MoneyMath.MIN_ODDS) ?: strategy.targetOdds,
                maxSteps = newMaxSteps?.coerceIn(1, 10) ?: strategy.maxSteps,
                coldPauseEnabled = newColdPauseEnabled?.let { if (it) 1 else 0 } ?: strategy.coldPauseEnabled,
                syncedToCloud = 0,
                updatedAt = now
            )
            database.strategyDao().upsert(updatedStrat)
            if (newBaseStake != null) {
                database.workspaceDao().upsertRuntimeState(
                    runtime.copy(currentStake = clampedBase, pendingConfigEditsJson = null, updatedAt = now)
                )
            }
            if (newSliceTarget != null && runtime.targetSplitId != null) {
                database.targetDao().updateSliceAllocationAndUnlock(
                    splitId = runtime.targetSplitId,
                    allocatedAmount = newSliceTarget.max(MoneyMath.ngn(50)),
                    nowMs = now
                )
            }
            return LiveEditOutcome.AppliedImmediately("Live strategy parameters applied to Step 1")
        }

        // Mid-cycle or in-flight round: apply non-destructive guardrails after pending round, queue cycle fields
        if (hasImmediateFieldChange && !hasPendingBet) {
            database.strategyDao().upsert(
                strategy.copy(
                    maxSteps = newMaxSteps?.coerceIn(1, 10) ?: strategy.maxSteps,
                    coldPauseEnabled = newColdPauseEnabled?.let { if (it) 1 else 0 } ?: strategy.coldPauseEnabled,
                    syncedToCloud = 0,
                    updatedAt = now
                )
            )
            if (newSliceTarget != null && runtime.targetSplitId != null) {
                database.targetDao().updateSliceAllocationAndUnlock(
                    splitId = runtime.targetSplitId,
                    allocatedAmount = newSliceTarget.max(MoneyMath.ngn(50)),
                    nowMs = now
                )
            }
        }

        if (hasCycleFieldChange) {
            val existing = parsePendingEdits(runtime.pendingConfigEditsJson)
            val merged = PendingStrategyEditPayload(
                baseStake = (newBaseStake?.let { MoneyMath.clampStake(it).toPlainString() }) ?: existing?.baseStake,
                progressionMode = newProgressionMode?.name ?: existing?.progressionMode,
                targetOdds = (newTargetOdds?.max(MoneyMath.MIN_ODDS)?.toPlainString()) ?: existing?.targetOdds,
                requestedAtMs = now
            )
            database.workspaceDao().updatePendingConfigEdits(tabId, json.encodeToString(merged), now)
            return LiveEditOutcome.QueuedForNextCycle(
                "Queued mid-cycle edit (base stake / mode / odds) for next Step 1 cycle"
            )
        }

        return LiveEditOutcome.DeferredUntilRoundSettles(
            "Updated guardrails queued until current in-flight round settles"
        )
    }

    /**
     * Flushes any queued mid-cycle edits cleanly once [tabId] returns to Step 1 with no pending bets.
     */
    suspend fun flushPendingEditsOnStep1Boundary(tabId: String): Boolean {
        val runtime = database.workspaceDao().getRuntimeState(tabId) ?: return false
        if (runtime.currentStep > 1) return false
        if (runtime.pendingConfigEditsJson.isNullOrBlank()) return false
        if (database.workspaceDao().getPendingBetsForTab(tabId).isNotEmpty()) return false

        val pending = parsePendingEdits(runtime.pendingConfigEditsJson) ?: return false
        val strategy = database.strategyDao().getById(runtime.strategyId) ?: return false
        val now = clockMs()

        val nextBase = pending.baseStake?.let { MoneyMath.safeParseNgn(it, strategy.baseStake) } ?: strategy.baseStake
        val nextOdds = pending.targetOdds?.let { MoneyMath.safeParseNgn(it, strategy.targetOdds).max(MoneyMath.MIN_ODDS) }
            ?: strategy.targetOdds
        val nextMode = pending.progressionMode ?: strategy.progressionMode

        database.strategyDao().upsert(
            strategy.copy(
                baseStake = nextBase,
                targetOdds = nextOdds,
                progressionMode = nextMode,
                syncedToCloud = 0,
                updatedAt = now
            )
        )
        database.workspaceDao().upsertRuntimeState(
            runtime.copy(
                currentStep = 1,
                currentStake = MoneyMath.clampStake(nextBase),
                pendingConfigEditsJson = null,
                updatedAt = now
            )
        )
        return true
    }

    fun parsePendingEdits(raw: String?): PendingStrategyEditPayload? {
        if (raw.isNullOrBlank()) return null
        return runCatching { json.decodeFromString<PendingStrategyEditPayload>(raw) }.getOrNull()
    }

    /**
     * Builds compact per-tab telemetry summaries (max 12 items, no full round history)
     * for Ably heartbeats and React Admin telemetry.
     */
    suspend fun buildCompactTabSummaries(
        snapshots: Map<String, com.terbet.strategy.model.TabRuntimeSnapshot>
    ): List<TabSummaryDto> {
        val tabs = database.workspaceDao().getRunningStates()
        val allTabs = (snapshots.keys + tabs.map { it.tabId }).distinct().take(12)
        val dailyTarget = database.targetDao().getLatestNonArchivedTargetForTimeframe(TargetTimeframe.DAILY.name)
        val splitsById = dailyTarget?.let { database.targetDao().getSplitsForTarget(it.id) }
            ?.associateBy { it.id }
            .orEmpty()

        return allTabs.mapNotNull { tabId ->
            val rt = database.workspaceDao().getRuntimeState(tabId) ?: return@mapNotNull null
            val tab = database.workspaceDao().getTabById(tabId)
            val strat = database.strategyDao().getById(rt.strategyId)
            val split = rt.targetSplitId?.let { splitsById[it] }
            val snap = snapshots[tabId]
            val cooloffText = when (rt.tabState) {
                TabExecutionState.PARKED_COOLOFF.name -> {
                    if (rt.cooloffRoundsRemaining > 0) "${rt.cooloffRoundsRemaining}r left"
                    else "${rt.consecutiveClears}/2 clears"
                }
                TabExecutionState.READY_TO_RESUME.name -> "Ready"
                else -> ""
            }
            TabSummaryDto(
                tabId = tabId,
                providerId = tab?.providerId ?: rt.providerId,
                gameId = tab?.gameId ?: rt.gameId,
                tabState = rt.tabState.ifBlank { if (rt.isRunning == 1) "ACTIVE_CYCLE" else "IDLE" },
                martingaleStep = rt.currentStep,
                maxSteps = strat?.maxSteps ?: snap?.maxSteps ?: 6,
                currentStake = rt.currentStake.setScale(MoneyMath.SCALE, MoneyMath.ROUNDING).toPlainString(),
                slicePnl = (split?.currentAmount ?: rt.sessionProfit).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING).toPlainString(),
                sliceTarget = (split?.allocatedAmount ?: MoneyMath.ngn(1700)).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING).toPlainString(),
                cooloffProgress = cooloffText,
                liveBalance = (snap?.activeBalance ?: rt.lastKnownBalance).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING).toPlainString()
            )
        }
    }

    /**
     * Resets stale-connection retry budget for [tabId] once live ticks resume or user manually reloads.
     */
    fun recordHealthyLiveTick(tabId: String) {
        staleRecoveryStates.remove(tabId)
    }

    fun staleRetryCount(tabId: String): Int = staleRecoveryStates[tabId]?.retryCount ?: 0

    /**
     * Handles a stale-connection watchdog event for a single tab:
     * 1. Enforces cooldown and a strict 3-retry cap before pausing auto-reload and alerting.
     * 2. Reconciles any PENDING `in_flight_bet_journal` rows for [tabId] only (never touches other tabs).
     * 3. Preserves `currentStep` / `currentStake` (Martingale state) and resumes `SCOUTING` if running.
     */
    suspend fun handleStaleConnectionRecovery(
        tabId: String,
        reason: String,
        durationMs: Long,
        nowMs: Long = clockMs(),
        reconcilePending: suspend (tabId: String, nowMs: Long) -> Int = { id, ts ->
            val pending = database.workspaceDao().getPendingBetsForTab(id)
            if (pending.isNotEmpty()) {
                database.workspaceDao().cancelPendingBetsForTab(id, ts)
            }
            pending.size
        }
    ): StaleRecoveryAction = arbitrationMutex.withLock {
        val prev = staleRecoveryStates[tabId] ?: StaleRecoveryState()
        if (prev.alerted || prev.retryCount >= MAX_STALE_RELOAD_RETRIES) {
            staleRecoveryStates[tabId] = prev.copy(alerted = true)
            val reasonLabel = formatStaleReason(reason)
            return@withLock StaleRecoveryAction.AlertExhausted(
                tabId = tabId,
                maxAttempts = MAX_STALE_RELOAD_RETRIES,
                message = "Connection still stalled ($reasonLabel) after $MAX_STALE_RELOAD_RETRIES auto-reloads — check tab manually"
            )
        }

        val elapsedSinceLast = if (prev.lastReloadAtMs > 0L) nowMs - prev.lastReloadAtMs else Long.MAX_VALUE
        if (elapsedSinceLast < STALE_RELOAD_COOLDOWN_MS) {
            return@withLock StaleRecoveryAction.CooldownActive(
                tabId = tabId,
                remainingMs = STALE_RELOAD_COOLDOWN_MS - elapsedSinceLast,
                attempt = prev.retryCount
            )
        }

        val attempt = prev.retryCount + 1
        staleRecoveryStates[tabId] = StaleRecoveryState(
            retryCount = attempt,
            lastReloadAtMs = nowMs,
            alerted = false
        )

        val reconciledCount = runCatching { reconcilePending(tabId, nowMs) }.getOrDefault(0)
        var resumedScouting = false
        val runtime = database.workspaceDao().getRuntimeState(tabId)
        if (runtime != null) {
            // Preserve Martingale currentStep/currentStake verbatim and return active tab to SCOUTING
            val nextTabState = if (runtime.tabState.uppercase() in setOf("SLICE_LOCKED", "STOP_LOSS_HALTED", "PARKED_COOLOFF")) {
                runtime.tabState
            } else {
                resumedScouting = true
                TabExecutionState.SCOUTING.name
            }
            database.workspaceDao().upsertRuntimeState(
                runtime.copy(
                    tabState = nextTabState,
                    updatedAt = nowMs
                )
            )
        }

        val sec = (durationMs / 1000L).coerceAtLeast(1L)
        val reasonLabel = formatStaleReason(reason)
        val reconciledPart = if (reconciledCount > 0) " • reconciled $reconciledCount pending" else ""
        val msg = "Watchdog: $reasonLabel (${sec}s)$reconciledPart — reloading tab ($attempt/$MAX_STALE_RELOAD_RETRIES), Martingale step preserved"
        StaleRecoveryAction.ReloadTab(
            tabId = tabId,
            attempt = attempt,
            maxAttempts = MAX_STALE_RELOAD_RETRIES,
            reconciledCount = reconciledCount,
            resumedScouting = resumedScouting,
            message = msg
        )
    }

    private fun formatStaleReason(reason: String): String = when (reason.uppercase()) {
        "CONNECTION_OVERLAY" -> "Connection overlay"
        "MULTIPLIER_FROZEN" -> "Multiplier frozen"
        else -> "Stale stream"
    }

    companion object {
        const val MAX_STALE_RELOAD_RETRIES = 3
        const val STALE_RELOAD_COOLDOWN_MS = 30_000L
    }
}
