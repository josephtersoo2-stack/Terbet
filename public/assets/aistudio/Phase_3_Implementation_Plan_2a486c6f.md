# Phase 3 Implementation Plan: Strategy Engine, Runtime Journal & Paper Trading (TerBet)

> **Document Purpose:** Production engineering specification for Phase 3 of **TerBet** (`com.terbet.app`). This phase builds the decoupled Kotlin **Strategy Engine**, **Atomic Runtime Checkpointing & In-Flight Bet Journal**, **Balance Desync Guard**, **Paper Trading (Dry-Run) Sandbox**, and the **Strategy Studio UI**. All financial math MUST use `java.math.BigDecimal` (scale 2, `RoundingMode.HALF_UP`) and all state transitions MUST persist atomically in `terbet_vault.db`.

---

## 1. Phase 3 Architecture & Execution Pipeline

```text
+----------------------------------------------------------------------------------------------------------+
|                                   LIVE TELEMETRY (:core:browser)                                         |
|  GeckoBridgeManager.incomingEvents (Flow<GameEvent>)                                                     |
|    - TelemetryUpdate(tabId, phase: WAITING|RUNNING|CRASHED, multiplier, balance, history)                |
|    - BetSubmitted / CashoutSubmitted / AutomationError                                                   |
+---------------------------------------------------|------------------------------------------------------+
                                                    v
+----------------------------------------------------------------------------------------------------------+
|                            STRATEGY ORCHESTRATION LAYER (:strategy)                                      |
|                                                                                                          |
|  +----------------------------------------------------------------------------------------------------+  |
|  | TabBotCoordinator (1 Coroutine State Machine per Active Tab)                                       |  |
|  |   1. Phase Edge Detector: Detects WAITING -> RUNNING -> CRASHED transitions (ignores duplicates)   |  |
|  |   2. Balance Desync Guard: Verifies actual DOM balance vs. expected balance before every entry     |  |
|  |   3. Volatility / Meta-Filter: Rolling 20-round crash average & instant-crash (1.00x) skip         |  |
|  |   4. Strategy Evaluator: Computes Entry Trigger, Next Stake, Auto-Cashout, Panel 1 / Panel 2       |  |
|  |   5. Risk Validator: Enforces Max Steps, Session Take-Profit, Session Stop-Loss, Global Stop-Loss  |  |
|  +------------------------------------------------|---------------------------------------------------+  |
|                                                   |                                                      |
|                        +--------------------------+--------------------------+                           |
|                        |                                                     |                           |
|                        v (executionMode == "REAL")                           v (executionMode == "PAPER")|
|  +------------------------------------------+        +------------------------------------------------+  |
|  | RealExecutionDispatcher                  |        | PaperTradingSimulator                          |  |
|  | 1. Atomic Room @Transaction:             |        | 1. Deducts virtual NGN balance in memory/Room  |  |
|  |    Insert in_flight_bet_journal(PENDING) |        | 2. Evaluates win/loss against real live crash  |  |
|  | 2. Dispatch GameCommand.PLACE_BET        |        |    multiplier (zero DOM clicks dispatched)     |  |
|  |    via GeckoBridgeManager                |        | 3. Logs to bet_ledger(execution_mode='PAPER')  |  |
|  +------------------------------------------+        +------------------------------------------------+  |
|                        |                                                     |                           |
|                        +--------------------------+--------------------------+                           |
|                                                   v                                                      |
|  +----------------------------------------------------------------------------------------------------+  |
|  | AtomicCheckpointRepository (:core:database)                                                        |  |
|  |   - Resolves in_flight_bet_journal (CONFIRMED_WIN / CONFIRMED_LOSS)                                |  |
|  |   - Inserts immutable bet_ledger row                                                               |  |
|  |   - Updates bot_runtime_state (step, stake, streak, cooldown, session_profit, max_drawdown)        |  |
|  |   - Updates target_splits & targets (for REAL mode)                                                |  |
|  +----------------------------------------------------------------------------------------------------+  |
+----------------------------------------------------------------------------------------------------------+
```

---

## 2. Module Configuration (`:strategy/build.gradle.kts`)

```kotlin
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt.android)
}

android {
    namespace = "com.terbet.strategy"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    implementation(project(":core:browser"))

    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)

    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.timber)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.mockk)
    testImplementation(libs.turbine)
}
```

---

## 3. Domain Models & BigDecimal Precision (`:strategy/model`)

### 3.1 Financial Math Utilities (`MoneyMath.kt`)
All stake progressions, payout calculations, and P&L deltas MUST pass through `MoneyMath` to prevent floating-point drift.

```kotlin
package com.terbet.strategy.model

import java.math.BigDecimal
import java.math.RoundingMode

object MoneyMath {
    val ZERO: BigDecimal = BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP)
    val MIN_ODDS: BigDecimal = BigDecimal("1.01")
    val INSTANT_CRASH_ODDS: BigDecimal = BigDecimal("1.00")

    fun bd(value: Double): BigDecimal =
        BigDecimal.valueOf(value).setScale(2, RoundingMode.HALF_UP)

    fun bd(value: String): BigDecimal =
        BigDecimal(value).setScale(2, RoundingMode.HALF_UP)

    /**
     * Calculates net profit on a winning bet: stake * (targetOdds - 1.00).
     */
    fun netWinProfit(stake: BigDecimal, targetOdds: BigDecimal): BigDecimal {
        val netMultiplier = targetOdds.subtract(BigDecimal.ONE)
        return stake.multiply(netMultiplier).setScale(2, RoundingMode.HALF_UP)
    }

    /**
     * Clamps a calculated stake to sportsbook table limits (e.g., Min ₦20, Max ₦150,000).
     */
    fun clampStake(
        stake: BigDecimal,
        minTableStake: BigDecimal = BigDecimal("20.00"),
        maxTableStake: BigDecimal = BigDecimal("150000.00")
    ): BigDecimal {
        return when {
            stake < minTableStake -> minTableStake
            stake > maxTableStake -> maxTableStake
            else -> stake.setScale(2, RoundingMode.HALF_UP)
        }
    }
}
```

### 3.2 Strategy Runtime & Decision Models (`StrategyModels.kt`)

```kotlin
package com.terbet.strategy.model

import kotlinx.serialization.Serializable
import java.math.BigDecimal

@Serializable
data class CustomLadderStep(
    val step: Int,
    val stake: Double,
    val targetOdds: Double
)

@Serializable
data class ExtraStrategyConfig(
    // Reverse Martingale (Paroli)
    val paroliWinMultiplier: Double = 2.0,
    val paroliTargetStreak: Int = 3,
    // D'Alembert / Asymmetric Step
    val dAlembertLossUnit: Double = 50.0,
    val dAlembertWinUnit: Double = 50.0,
    val dAlembertMaxStake: Double = 2000.0,
    // Dual-Panel Hedge
    val panel2BaseStake: Double = 50.0,
    val panel2TargetOdds: Double = 5.00,
    val panel2IndependentProgression: Boolean = false,
    // Anti-Streak / Volatility Meta-Filter
    val volatilityFilterEnabled: Boolean = false,
    val volatilityLookbackRounds: Int = 20,
    val volatilityMinHitRatePercent: Double = 45.0,
    // Entry Direction
    val triggerAboveThreshold: Boolean = false // false = wait below X; true = momentum above X
)

data class PlannedBet(
    val panel: Int, // 1 or 2
    val stake: BigDecimal,
    val targetOdds: BigDecimal
)

sealed class StrategyDecision {
    data class PlaceBets(
        val bets: List<PlannedBet>,
        val reason: String
    ) : StrategyDecision()

    data class Wait(
        val reason: String,
        val triggerProgressText: String // e.g., "2 / 3 < 1.50x"
    ) : StrategyDecision()

    data class StopSession(
        val reason: String,
        val isTargetHit: Boolean
    ) : StrategyDecision()
}

data class TabRuntimeSnapshot(
    val tabId: String,
    val strategyId: String,
    val strategyName: String,
    val executionMode: String, // "PAPER" or "REAL"
    val isRunning: Boolean,
    val isPausedForDesync: Boolean,
    val currentPhase: String,
    val currentMultiplier: BigDecimal,
    val currentStep: Int,
    val maxSteps: Int,
    val nextStake: BigDecimal,
    val triggerStreakCount: Int,
    val triggerRequiredCount: Int,
    val triggerThresholdOdds: BigDecimal,
    val cooldownRemaining: Int,
    val sessionProfit: BigDecimal,
    val sessionMaxDrawdown: BigDecimal,
    val activeBalance: BigDecimal,
    val statusLog: String
)
```

---

## 4. The 8-Strategy Progression Engine (`:strategy/engine`)

Every strategy implements a pure, deterministic `ProgressionCalculator` interface so it can be unit-tested in isolation across thousands of simulated rounds without touching Android or Room.

### 4.1 `ProgressionCalculator.kt`

```kotlin
package com.terbet.strategy.engine

import com.terbet.core.database.entity.StrategyEntity
import com.terbet.strategy.model.CustomLadderStep
import com.terbet.strategy.model.ExtraStrategyConfig
import com.terbet.strategy.model.MoneyMath
import com.terbet.strategy.model.PlannedBet
import kotlinx.serialization.json.Json
import java.math.BigDecimal
import java.math.RoundingMode
import javax.inject.Inject
import javax.inject.Singleton

data class ProgressionState(
    val currentStep: Int,
    val currentStake: BigDecimal,
    val winStreak: Int,
    val consecutiveLosses: Int
)

@Singleton
class ProgressionCalculator @Inject constructor(
    private val json: Json
) {
    private val fibonacciSeq = listOf(1, 1, 2, 3, 5, 8, 13, 21, 34, 55, 89, 144)

    fun parseExtra(entity: StrategyEntity): ExtraStrategyConfig {
        return entity.extraConfigJson?.let {
            runCatching { json.decodeFromString<ExtraStrategyConfig>(it) }.getOrNull()
        } ?: ExtraStrategyConfig()
    }

    fun parseLadder(entity: StrategyEntity): List<CustomLadderStep> {
        return entity.customLadderJson?.let {
            runCatching { json.decodeFromString<List<CustomLadderStep>>(it) }.getOrNull()
        } ?: emptyList()
    }

    /**
     * Computes the exact bet(s) to place for the current step before round start.
     */
    fun buildPlannedBets(
        strategy: StrategyEntity,
        state: ProgressionState
    ): List<PlannedBet> {
        val extra = parseExtra(strategy)
        val baseOdds = MoneyMath.bd(strategy.targetOdds).coerceAtLeast(MoneyMath.MIN_ODDS)
        val clampedStake = MoneyMath.clampStake(state.currentStake)

        return when (strategy.type) {
            "RECOVERY_LADDER" -> {
                val ladder = parseLadder(strategy)
                val stepCfg = ladder.getOrNull((state.currentStep - 1).coerceAtLeast(0))
                val stake = MoneyMath.clampStake(MoneyMath.bd(stepCfg?.stake ?: strategy.baseStake))
                val odds = MoneyMath.bd(stepCfg?.targetOdds ?: strategy.targetOdds).coerceAtLeast(MoneyMath.MIN_ODDS)
                assignPanels(strategy.panelAssignment, stake, odds)
            }
            "DUAL_HEDGE" -> {
                // Panel 1: Safe coverage bet; Panel 2: High-multiplier hunter
                val p1Stake = clampedStake
                val p2Stake = MoneyMath.clampStake(MoneyMath.bd(extra.panel2BaseStake))
                val p2Odds = MoneyMath.bd(extra.panel2TargetOdds).coerceAtLeast(MoneyMath.MIN_ODDS)
                listOf(
                    PlannedBet(panel = 1, stake = p1Stake, targetOdds = baseOdds),
                    PlannedBet(panel = 2, stake = p2Stake, targetOdds = p2Odds)
                )
            }
            else -> assignPanels(strategy.panelAssignment, clampedStake, baseOdds)
        }
    }

    /**
     * Advances progression state after a round settles (WIN or LOSS).
     */
    fun advanceAfterOutcome(
        strategy: StrategyEntity,
        previous: ProgressionState,
        isWin: Boolean
    ): ProgressionState {
        val baseStake = MoneyMath.bd(strategy.baseStake)
        val lossMult = MoneyMath.bd(strategy.lossMultiplier)
        val extra = parseExtra(strategy)

        return when (strategy.type) {
            "MARTINGALE" -> {
                if (isWin) {
                    ProgressionState(1, baseStake, previous.winStreak + 1, 0)
                } else {
                    val nextStep = previous.currentStep + 1
                    if (nextStep > strategy.maxSteps) {
                        // Hard cap reached: reset to base stake to protect bankroll
                        ProgressionState(1, baseStake, 0, previous.consecutiveLosses + 1)
                    } else {
                        val nextStake = previous.currentStake.multiply(lossMult).setScale(2, RoundingMode.HALF_UP)
                        ProgressionState(nextStep, MoneyMath.clampStake(nextStake), 0, previous.consecutiveLosses + 1)
                    }
                }
            }

            "RECOVERY_LADDER" -> {
                val ladder = parseLadder(strategy)
                if (isWin || ladder.isEmpty()) {
                    val firstStake = MoneyMath.bd(ladder.firstOrNull()?.stake ?: strategy.baseStake)
                    ProgressionState(1, firstStake, previous.winStreak + 1, 0)
                } else {
                    val nextStep = previous.currentStep + 1
                    if (nextStep > ladder.size || nextStep > strategy.maxSteps) {
                        ProgressionState(1, MoneyMath.bd(ladder.first().stake), 0, previous.consecutiveLosses + 1)
                    } else {
                        ProgressionState(nextStep, MoneyMath.bd(ladder[nextStep - 1].stake), 0, previous.consecutiveLosses + 1)
                    }
                }
            }

            "PAROLI" -> {
                if (!isWin) {
                    ProgressionState(1, baseStake, 0, previous.consecutiveLosses + 1)
                } else {
                    val nextStreak = previous.winStreak + 1
                    if (nextStreak >= extra.paroliTargetStreak) {
                        // Bank profits and reset after hitting target win streak
                        ProgressionState(1, baseStake, 0, 0)
                    } else {
                        val nextStake = previous.currentStake
                            .multiply(MoneyMath.bd(extra.paroliWinMultiplier))
                            .setScale(2, RoundingMode.HALF_UP)
                        ProgressionState(nextStreak + 1, MoneyMath.clampStake(nextStake), nextStreak, 0)
                    }
                }
            }

            "D_ALEMBERT" -> {
                val ceiling = MoneyMath.bd(extra.dAlembertMaxStake)
                if (isWin) {
                    val reduced = previous.currentStake.subtract(MoneyMath.bd(extra.dAlembertWinUnit))
                    val nextStake = if (reduced < baseStake) baseStake else reduced
                    ProgressionState((previous.currentStep - 1).coerceAtLeast(1), nextStake, previous.winStreak + 1, 0)
                } else {
                    val increased = previous.currentStake.add(MoneyMath.bd(extra.dAlembertLossUnit))
                    val nextStake = if (increased > ceiling) baseStake else increased
                    ProgressionState((previous.currentStep + 1).coerceAtMost(strategy.maxSteps), nextStake, 0, previous.consecutiveLosses + 1)
                }
            }

            "FIBONACCI" -> {
                if (isWin) {
                    val nextStep = (previous.currentStep - 2).coerceAtLeast(1)
                    val fibMult = fibonacciSeq[(nextStep - 1).coerceIn(0, fibonacciSeq.lastIndex)]
                    val nextStake = baseStake.multiply(BigDecimal(fibMult))
                    ProgressionState(nextStep, MoneyMath.clampStake(nextStake), previous.winStreak + 1, 0)
                } else {
                    val nextStep = previous.currentStep + 1
                    if (nextStep > strategy.maxSteps || nextStep > fibonacciSeq.size) {
                        ProgressionState(1, baseStake, 0, previous.consecutiveLosses + 1)
                    } else {
                        val fibMult = fibonacciSeq[nextStep - 1]
                        val nextStake = baseStake.multiply(BigDecimal(fibMult))
                        ProgressionState(nextStep, MoneyMath.clampStake(nextStake), 0, previous.consecutiveLosses + 1)
                    }
                }
            }

            "DUAL_HEDGE" -> {
                // Uses Martingale recovery on Panel 1 if net round P&L was negative
                if (isWin) {
                    ProgressionState(1, baseStake, previous.winStreak + 1, 0)
                } else {
                    val nextStep = previous.currentStep + 1
                    if (nextStep > strategy.maxSteps) {
                        ProgressionState(1, baseStake, 0, previous.consecutiveLosses + 1)
                    } else {
                        val nextStake = previous.currentStake.multiply(lossMult).setScale(2, RoundingMode.HALF_UP)
                        ProgressionState(nextStep, MoneyMath.clampStake(nextStake), 0, previous.consecutiveLosses + 1)
                    }
                }
            }

            "FLAT", "VOLATILITY_PAUSE" -> {
                ProgressionState(
                    currentStep = 1,
                    currentStake = baseStake,
                    winStreak = if (isWin) previous.winStreak + 1 else 0,
                    consecutiveLosses = if (isWin) 0 else previous.consecutiveLosses + 1
                )
            }

            else -> ProgressionState(1, baseStake, 0, 0)
        }
    }

    private fun assignPanels(
        assignment: String,
        stake: BigDecimal,
        odds: BigDecimal
    ): List<PlannedBet> = when (assignment) {
        "PANEL_2" -> listOf(PlannedBet(2, stake, odds))
        "DUAL" -> listOf(PlannedBet(1, stake, odds), PlannedBet(2, stake, odds))
        else -> listOf(PlannedBet(1, stake, odds))
    }
}
```

### 4.2 Entry Trigger & Volatility Filter (`TriggerEvaluator.kt`)

```kotlin
package com.terbet.strategy.engine

import com.terbet.core.database.entity.StrategyEntity
import com.terbet.strategy.model.ExtraStrategyConfig
import com.terbet.strategy.model.MoneyMath
import java.math.BigDecimal
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TriggerEvaluator @Inject constructor() {

    /**
     * Updates the consecutive trigger streak when a round finishes with [crashMultiplier].
     */
    fun updateStreak(
        strategy: StrategyEntity,
        extra: ExtraStrategyConfig,
        currentStreak: Int,
        crashMultiplier: BigDecimal
    ): Int {
        val threshold = MoneyMath.bd(strategy.waitBelowOdds)
        val matches = if (extra.triggerAboveThreshold) {
            crashMultiplier >= threshold
        } else {
            crashMultiplier < threshold
        }
        return if (matches) currentStreak + 1 else 0
    }

    /**
     * Checks the optional rolling volatility filter over the last N observed rounds.
     * Returns true if the market is healthy enough to enter.
     */
    fun passesVolatilityFilter(
        strategy: StrategyEntity,
        extra: ExtraStrategyConfig,
        recentMultipliers: List<Double>
    ): Boolean {
        if (!extra.volatilityFilterEnabled && strategy.type != "VOLATILITY_PAUSE") return true
        if (recentMultipliers.size < extra.volatilityLookbackRounds) return false

        val window = recentMultipliers.takeLast(extra.volatilityLookbackRounds)
        val hits = window.count { it >= strategy.targetOdds }
        val hitRatePercent = (hits.toDouble() / window.size.toDouble()) * 100.0
        return hitRatePercent >= extra.volatilityMinHitRatePercent
    }
}
```

---

## 5. Atomic Runtime Journal, Balance Desync Guard & Paper Mode (`:strategy/engine`)

### 5.1 Atomic Room Transaction DAO Extensions (`WorkspaceDao.kt`)
Add this `@Transaction` helper in `:core:database` so bet settlement, ledger insertion, runtime checkpointing, and target updates succeed or fail together atomically:

```kotlin
@Transaction
suspend fun settleRoundAtomically(
    resolvedJournals: List<InFlightBetJournalEntity>,
    ledgerEntries: List<BetLedgerEntity>,
    updatedRuntime: BotRuntimeStateEntity,
    splitProfitDelta: Double?
) {
    resolvedJournals.forEach { upsertInFlightBet(it) }
    ledgerEntries.forEach { insertLedgerEntry(it) }
    upsertRuntimeState(updatedRuntime)
    if (splitProfitDelta != null && updatedRuntime.targetSplitId != null) {
        addProfitToSplitAndParent(updatedRuntime.targetSplitId, splitProfitDelta)
    }
}
```

### 5.2 Balance Desync Guard (`BalanceDesyncGuard.kt`)
Protects real money from DOM lag, double clicks, or manual interference:

```kotlin
package com.terbet.strategy.recovery

import com.terbet.strategy.model.MoneyMath
import java.math.BigDecimal
import javax.inject.Inject
import javax.inject.Singleton

sealed class DesyncCheckResult {
    object Valid : DesyncCheckResult()
    data class DesyncDetected(
        val expectedBalance: BigDecimal,
        val actualBalance: BigDecimal,
        val delta: BigDecimal
    ) : DesyncCheckResult()
}

@Singleton
class BalanceDesyncGuard @Inject constructor() {
    private val tolerance = BigDecimal("1.00") // ₦1.00 rounding tolerance

    fun verify(
        expectedBalance: BigDecimal,
        actualDomBalance: BigDecimal,
        isGuardEnabled: Boolean,
        isPaperMode: Boolean
    ): DesyncCheckResult {
        if (!isGuardEnabled || isPaperMode) return DesyncCheckResult.Valid
        if (expectedBalance <= MoneyMath.ZERO) return DesyncCheckResult.Valid // First-round baseline

        val delta = actualDomBalance.subtract(expectedBalance).abs()
        return if (delta > tolerance) {
            DesyncCheckResult.DesyncDetected(expectedBalance, actualDomBalance, delta)
        } else {
            DesyncCheckResult.Valid
        }
    }
}
```

### 5.3 Core Tab Bot Coordinator (`TabBotCoordinator.kt`)
Each active tab runs an isolated `TabBotCoordinator` consuming `GeckoBridgeManager.incomingEvents`.

```kotlin
package com.terbet.strategy.engine

import com.terbet.core.browser.bridge.GeckoBridgeManager
import com.terbet.core.database.dao.StrategyDao
import com.terbet.core.database.dao.TargetDao
import com.terbet.core.database.dao.WorkspaceDao
import com.terbet.core.database.entity.BetLedgerEntity
import com.terbet.core.database.entity.BotRuntimeStateEntity
import com.terbet.core.database.entity.InFlightBetJournalEntity
import com.terbet.core.database.entity.StrategyEntity
import com.terbet.core.datastore.AppPreferencesRepository
import com.terbet.core.model.browser.GameCommand
import com.terbet.core.model.browser.GameEvent
import com.terbet.strategy.model.MoneyMath
import com.terbet.strategy.model.PlannedBet
import com.terbet.strategy.model.TabRuntimeSnapshot
import com.terbet.strategy.recovery.BalanceDesyncGuard
import com.terbet.strategy.recovery.DesyncCheckResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import timber.log.Timber
import java.math.BigDecimal
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class StrategyEngineManager @Inject constructor(
    private val bridgeManager: GeckoBridgeManager,
    private val strategyDao: StrategyDao,
    private val workspaceDao: WorkspaceDao,
    private val targetDao: TargetDao,
    private val preferences: AppPreferencesRepository,
    private val progressionCalculator: ProgressionCalculator,
    private val triggerEvaluator: TriggerEvaluator,
    private val desyncGuard: BalanceDesyncGuard,
    private val json: Json,
    private val externalScope: CoroutineScope
) {
    private val _snapshots = MutableStateFlow<Map<String, TabRuntimeSnapshot>>(emptyMap())
    val snapshots: StateFlow<Map<String, TabRuntimeSnapshot>> = _snapshots.asStateFlow()

    // Tracks last phase per tab to detect clean WAITING -> RUNNING -> CRASHED edges
    private val lastPhaseByTab = mutableMapOf<String, String>()
    // Tracks virtual NGN balance per tab when in PAPER mode (default ₦50,000)
    private val paperBalances = mutableMapOf<String, BigDecimal>()

    init {
        externalScope.launch {
            bridgeManager.incomingEvents
                .filterIsInstance<GameEvent.TelemetryUpdate>()
                .collect { event ->
                    processTelemetry(event)
                }
        }
    }

    private suspend fun processTelemetry(event: GameEvent.TelemetryUpdate) {
        val tabId = event.tabId
        val runtime = workspaceDao.getRuntimeState(tabId) ?: return
        val strategy = strategyDao.getStrategyById(runtime.strategyId) ?: return
        val tab = workspaceDao.getTabById(tabId) ?: return
        val isPaper = tab.executionMode == "PAPER"

        val previousPhase = lastPhaseByTab[tabId]
        lastPhaseByTab[tabId] = event.phase

        val liveBalance = if (isPaper) {
            paperBalances.getOrPut(tabId) { BigDecimal("50000.00") }
        } else {
            MoneyMath.bd(event.balance)
        }

        // 1. EDGE: RUNNING -> CRASHED (Settle any pending bets & update streak/history)
        if (event.phase == "CRASHED" && previousPhase != "CRASHED") {
            handleRoundCrashed(
                runtime = runtime,
                strategy = strategy,
                crashMultiplier = MoneyMath.bd(event.multiplier),
                liveBalance = liveBalance,
                isPaper = isPaper
            )
            return
        }

        // 2. EDGE: CRASHED/UNKNOWN -> WAITING (Evaluate triggers & place next round's bet)
        if (event.phase == "WAITING" && previousPhase != "WAITING" && runtime.isRunning == 1) {
            handleRoundWaiting(
                runtime = runtime,
                strategy = strategy,
                liveBalance = liveBalance,
                isPaper = isPaper
            )
            return
        }

        // 3. LIVE TICK UPDATE (Update UI HUD multiplier without DB write overhead)
        updateSnapshot(
            tabId = tabId,
            runtime = runtime,
            strategy = strategy,
            executionMode = tab.executionMode,
            phase = event.phase,
            multiplier = MoneyMath.bd(event.multiplier),
            balance = liveBalance,
            statusLog = _snapshots.value[tabId]?.statusLog ?: "Monitoring live stream..."
        )
    }

    private suspend fun handleRoundCrashed(
        runtime: BotRuntimeStateEntity,
        strategy: StrategyEntity,
        crashMultiplier: BigDecimal,
        liveBalance: BigDecimal,
        isPaper: Boolean
    ) {
        val extra = progressionCalculator.parseExtra(strategy)
        val recentList = runCatching {
            json.decodeFromString<List<Double>>(runtime.recentMultipliersJson)
        }.getOrDefault(emptyList()).toMutableList()
        recentList.add(crashMultiplier.toDouble())
        while (recentList.size > 50) recentList.removeAt(0)

        val pendingBets = workspaceDao.getPendingBetsForTab(runtime.tabId)
        var newStep = runtime.currentStep
        var newStake = MoneyMath.bd(runtime.currentStake)
        var newCooldown = (runtime.cooldownRemaining - 1).coerceAtLeast(0)
        var newSessionProfit = MoneyMath.bd(runtime.sessionProfit)
        var newMaxDrawdown = MoneyMath.bd(runtime.sessionMaxDrawdown)
        var newDeepestStep = runtime.deepestStepReached
        var netRoundPnl = MoneyMath.ZERO
        var updatedBalance = liveBalance

        val resolvedJournals = mutableListOf<InFlightBetJournalEntity>()
        val ledgerRows = mutableListOf<BetLedgerEntity>()

        if (pendingBets.isNotEmpty()) {
            var roundWonAny = false
            for (bet in pendingBets) {
                val stake = MoneyMath.bd(bet.stake)
                val targetOdds = MoneyMath.bd(bet.targetOdds)
                val isWin = crashMultiplier >= targetOdds
                val pnl = if (isWin) MoneyMath.netWinProfit(stake, targetOdds) else stake.negate()
                if (isWin) roundWonAny = true
                netRoundPnl = netRoundPnl.add(pnl)

                if (isPaper) {
                    updatedBalance = updatedBalance.add(pnl)
                    paperBalances[runtime.tabId] = updatedBalance
                }

                resolvedJournals.add(
                    bet.copy(
                        status = if (isWin) "CONFIRMED_WIN" else "CONFIRMED_LOSS",
                        resolvedAt = System.currentTimeMillis()
                    )
                )
                ledgerRows.add(
                    BetLedgerEntity(
                        id = UUID.randomUUID().toString(),
                        tabId = runtime.tabId,
                        providerId = runtime.providerId,
                        gameId = runtime.gameId,
                        strategyId = strategy.id,
                        strategyName = strategy.name,
                        targetSplitId = runtime.targetSplitId,
                        executionMode = if (isPaper) "PAPER" else "REAL",
                        timestamp = System.currentTimeMillis(),
                        stake = stake.toDouble(),
                        targetOdds = targetOdds.toDouble(),
                        crashMultiplier = crashMultiplier.toDouble(),
                        result = if (isWin) "WIN" else "LOSS",
                        pnl = pnl.toDouble(),
                        balanceAfter = updatedBalance.toDouble(),
                        martingaleStep = runtime.currentStep,
                        syncedToCloud = 0
                    )
                )
            }

            newSessionProfit = newSessionProfit.add(netRoundPnl)
            if (newSessionProfit < newMaxDrawdown) {
                newMaxDrawdown = newSessionProfit
            }

            val netRoundWin = netRoundPnl >= MoneyMath.ZERO
            val nextProg = progressionCalculator.advanceAfterOutcome(
                strategy = strategy,
                previous = ProgressionState(
                    currentStep = runtime.currentStep,
                    currentStake = MoneyMath.bd(runtime.currentStake),
                    winStreak = 0,
                    consecutiveLosses = 0
                ),
                isWin = netRoundWin
            )
            newStep = nextProg.currentStep
            newStake = nextProg.currentStake
            if (newStep > newDeepestStep) newDeepestStep = newStep

            if (!netRoundWin) {
                newCooldown = strategy.lossCooldownRounds
            }
        }

        // Update consecutive entry trigger streak
        val newStreak = if (pendingBets.isNotEmpty()) {
            0 // Reset streak after an entry round completes
        } else {
            triggerEvaluator.updateStreak(strategy, extra, runtime.triggerStreakCount, crashMultiplier)
        }

        // Check Session Take-Profit / Stop-Loss
        val takeProfit = MoneyMath.bd(strategy.takeProfit)
        val stopLoss = MoneyMath.bd(strategy.stopLoss).negate()
        val shouldStop = newSessionProfit >= takeProfit || newSessionProfit <= stopLoss

        val updatedRuntime = runtime.copy(
            currentStep = newStep,
            currentStake = newStake.toDouble(),
            triggerStreakCount = newStreak,
            cooldownRemaining = newCooldown,
            recentMultipliersJson = json.encodeToString(recentList),
            sessionProfit = newSessionProfit.toDouble(),
            sessionMaxDrawdown = newMaxDrawdown.toDouble(),
            deepestStepReached = newDeepestStep,
            isRunning = if (shouldStop) 0 else runtime.isRunning,
            lastKnownBalance = updatedBalance.toDouble(),
            updatedAt = System.currentTimeMillis()
        )

        workspaceDao.settleRoundAtomically(
            resolvedJournals = resolvedJournals,
            ledgerEntries = ledgerRows,
            updatedRuntime = updatedRuntime,
            splitProfitDelta = if (!isPaper && pendingBets.isNotEmpty()) netRoundPnl.toDouble() else null
        )

        val logText = when {
            shouldStop && newSessionProfit >= takeProfit -> "Session Take-Profit hit (+₦$newSessionProfit). Disarmed."
            shouldStop -> "Session Stop-Loss hit (₦$newSessionProfit). Disarmed."
            pendingBets.isNotEmpty() -> "Settled @ ${crashMultiplier}x • P&L: ₦$netRoundPnl • Next: Step $newStep"
            else -> "Crash @ ${crashMultiplier}x • Streak: $newStreak/${strategy.consecutiveRounds}"
        }

        updateSnapshot(
            tabId = runtime.tabId,
            runtime = updatedRuntime,
            strategy = strategy,
            executionMode = if (isPaper) "PAPER" else "REAL",
            phase = "CRASHED",
            multiplier = crashMultiplier,
            balance = updatedBalance,
            statusLog = logText
        )
    }

    private suspend fun handleRoundWaiting(
        runtime: BotRuntimeStateEntity,
        strategy: StrategyEntity,
        liveBalance: BigDecimal,
        isPaper: Boolean
    ) {
        val extra = progressionCalculator.parseExtra(strategy)
        val recentList = runCatching {
            json.decodeFromString<List<Double>>(runtime.recentMultipliersJson)
        }.getOrDefault(emptyList())

        // 1. Balance Desync Guard
        val desyncResult = desyncGuard.verify(
            expectedBalance = MoneyMath.bd(runtime.lastKnownBalance),
            actualDomBalance = liveBalance,
            isGuardEnabled = true,
            isPaperMode = isPaper
        )
        if (desyncResult is DesyncCheckResult.DesyncDetected) {
            val paused = runtime.copy(isRunning = 0, needsResumeConfirmation = 1, updatedAt = System.currentTimeMillis())
            workspaceDao.upsertRuntimeState(paused)
            updateSnapshot(
                runtime.tabId, paused, strategy, if (isPaper) "PAPER" else "REAL",
                "WAITING", MoneyMath.INSTANT_CRASH_ODDS, liveBalance,
                "DESYNC GUARD: Expected ₦${desyncResult.expectedBalance}, DOM ₦${desyncResult.actualBalance}. Paused."
            )
            return
        }

        // 2. Skip-on-Instant-Crash (1.00x) Check
        if (strategy.skipInstantCrash == 1 && recentList.lastOrNull() == 1.00) {
            updateSnapshot(
                runtime.tabId, runtime, strategy, if (isPaper) "PAPER" else "REAL",
                "WAITING", MoneyMath.INSTANT_CRASH_ODDS, liveBalance,
                "Skipped round: 1.00x instant crash guard active"
            )
            return
        }

        // 3. Cooldown Check
        if (runtime.cooldownRemaining > 0) {
            updateSnapshot(
                runtime.tabId, runtime, strategy, if (isPaper) "PAPER" else "REAL",
                "WAITING", MoneyMath.INSTANT_CRASH_ODDS, liveBalance,
                "Loss cooldown active (${runtime.cooldownRemaining} round(s) left)"
            )
            return
        }

        // 4. Volatility Meta-Filter Check
        if (!triggerEvaluator.passesVolatilityFilter(strategy, extra, recentList)) {
            updateSnapshot(
                runtime.tabId, runtime, strategy, if (isPaper) "PAPER" else "REAL",
                "WAITING", MoneyMath.INSTANT_CRASH_ODDS, liveBalance,
                "Volatility filter paused: cold market detected"
            )
            return
        }

        // 5. Entry Trigger Check (In Martingale Step > 1, enter immediately unless cooldown active)
        val entryMet = runtime.currentStep > 1 || runtime.triggerStreakCount >= strategy.consecutiveRounds
        if (!entryMet) {
            updateSnapshot(
                runtime.tabId, runtime, strategy, if (isPaper) "PAPER" else "REAL",
                "WAITING", MoneyMath.INSTANT_CRASH_ODDS, liveBalance,
                "Waiting trigger: ${runtime.triggerStreakCount}/${strategy.consecutiveRounds} < ${strategy.waitBelowOdds}x"
            )
            return
        }

        // 6. Build Planned Bets & Check Sufficient Balance
        val plannedBets = progressionCalculator.buildPlannedBets(
            strategy = strategy,
            state = ProgressionState(runtime.currentStep, MoneyMath.bd(runtime.currentStake), 0, 0)
        )
        val totalStake = plannedBets.fold(MoneyMath.ZERO) { acc, b -> acc.add(b.stake) }
        if (totalStake > liveBalance) {
            val paused = runtime.copy(isRunning = 0, updatedAt = System.currentTimeMillis())
            workspaceDao.upsertRuntimeState(paused)
            updateSnapshot(
                runtime.tabId, paused, strategy, if (isPaper) "PAPER" else "REAL",
                "WAITING", MoneyMath.INSTANT_CRASH_ODDS, liveBalance,
                "Insufficient balance (Need ₦$totalStake, Have ₦$liveBalance). Paused."
            )
            return
        }

        // 7. Write PENDING In-Flight Journal BEFORE Dispatching Clicks
        val now = System.currentTimeMillis()
        plannedBets.forEach { bet ->
            workspaceDao.upsertInFlightBet(
                InFlightBetJournalEntity(
                    betId = UUID.randomUUID().toString(),
                    tabId = runtime.tabId,
                    roundTimestamp = now,
                    stake = bet.stake.toDouble(),
                    targetOdds = bet.targetOdds.toDouble(),
                    panel = bet.panel,
                    balanceBefore = liveBalance.toDouble(),
                    executionMode = if (isPaper) "PAPER" else "REAL",
                    status = "PENDING",
                    resolvedAt = null
                )
            )
            if (!isPaper) {
                bridgeManager.sendCommand(
                    GameCommand(
                        action = "PLACE_BET",
                        tabId = runtime.tabId,
                        panel = bet.panel,
                        stake = bet.stake.toDouble(),
                        autoCashout = bet.targetOdds.toDouble()
                    )
                )
            }
        }

        val modeLabel = if (isPaper) "[PAPER]" else "[REAL]"
        updateSnapshot(
            runtime.tabId, runtime, strategy, if (isPaper) "PAPER" else "REAL",
            "WAITING", MoneyMath.INSTANT_CRASH_ODDS, liveBalance,
            "$modeLabel Entry met -> Armed ₦$totalStake @ ${plannedBets.first().targetOdds}x"
        )
    }

    private fun updateSnapshot(
        tabId: String,
        runtime: BotRuntimeStateEntity,
        strategy: StrategyEntity,
        executionMode: String,
        phase: String,
        multiplier: BigDecimal,
        balance: BigDecimal,
        statusLog: String
    ) {
        val snap = TabRuntimeSnapshot(
            tabId = tabId,
            strategyId = strategy.id,
            strategyName = strategy.name,
            executionMode = executionMode,
            isRunning = runtime.isRunning == 1,
            isPausedForDesync = runtime.needsResumeConfirmation == 1,
            currentPhase = phase,
            currentMultiplier = multiplier,
            currentStep = runtime.currentStep,
            maxSteps = strategy.maxSteps,
            nextStake = MoneyMath.bd(runtime.currentStake),
            triggerStreakCount = runtime.triggerStreakCount,
            triggerRequiredCount = strategy.consecutiveRounds,
            triggerThresholdOdds = MoneyMath.bd(strategy.waitBelowOdds),
            cooldownRemaining = runtime.cooldownRemaining,
            sessionProfit = MoneyMath.bd(runtime.sessionProfit),
            sessionMaxDrawdown = MoneyMath.bd(runtime.sessionMaxDrawdown),
            activeBalance = balance,
            statusLog = statusLog
        )
        _snapshots.update { it + (tabId to snap) }
    }
}
```

---

## 6. Strategy Studio UI (`:feature:strategy`)

Implements **Screen 4 (Strategy Studio)** matching the TerBet Obsidian Dark / Daylight Light design system:
* **Top Bar:** Sliders icon, `Strategy Studio`, live `Cloud Synced` pill, `+ New` emerald button.
* **Horizontal Preset Strip:** `Triggered Martingale`, `Recovery Ladder`, `Paroli`, `D'Alembert`, `Fibonacci`, `Dual Hedge`, `Flat Sniping`, `Volatility Pause`.
* **Card 1 — Entry Trigger Rules:**
  * `Target Odds` (editable decimal ≥ `1.01x`, shows net profit hint e.g., `1.50x (+0.50)`).
  * `Wait Below` (editable integer rounds, e.g., `3 rounds`).
  * `Loss Cooldown` (editable integer rounds, e.g., `1 round`).
  * `Skip 1.00x Crash` toggle.
* **Card 2 — Progression & Sizing:**
  * `Base Stake` (₦), `Loss Multiplier` (e.g., `2.2x`), `Max Steps` (e.g., `6`), `Panel Assignment` segmented control (`Panel 1` | `Panel 2` | `Dual`).
  * Dynamic sub-section: Displays Custom Ladder row editor when `RECOVERY_LADDER` is selected, or Panel 2 Stake/Odds inputs when `DUAL_HEDGE` is selected.
  * **Live Risk Preview Strip:** Automatically calculates and displays worst-case cumulative bankroll required to survive `Max Steps` (e.g., `6-Step Max Exposure: ₦9,446`).
* **Card 3 — Exit & Safety Limits:**
  * `Take Profit` (₦), `Stop Loss` (₦).
* **Sticky Footer Actions:** `Paper Test` (opens Browser tab in `PAPER` mode with this strategy armed) and `Save & Sync` (writes to Room + enqueues `CloudSyncWorker`).

---

## 7. Phase 3 Task-by-Task Execution Order

1. **Task 3.1 (`:strategy/model`):** Create `MoneyMath.kt`, `StrategyModels.kt`, and JSON serializers for `CustomLadderStep` & `ExtraStrategyConfig`.
2. **Task 3.2 (`:strategy/engine`):** Implement `ProgressionCalculator` (all 8 strategies) and `TriggerEvaluator` (streak + volatility filter).
3. **Task 3.3 (`:core:database` & `:strategy/recovery`):** Add `settleRoundAtomically` `@Transaction` to `WorkspaceDao` and implement `BalanceDesyncGuard`.
4. **Task 3.4 (`:strategy/engine`):** Implement `StrategyEngineManager` consuming `GeckoBridgeManager.incomingEvents`, handling both `PAPER` simulation and `REAL` dispatch with `in_flight_bet_journal` writes.
5. **Task 3.5 (`:feature:browser`):** Bind `BrowserViewModel` and `BotControlHud` to `StrategyEngineManager.snapshots` so live Trigger count, Next Stake, Step, Status Log, Pause, and REAL/PAPER toggle reflect real-time engine state.
6. **Task 3.6 (`:feature:strategy`):** Build `StrategyStudioScreen` and `StrategyStudioViewModel` with 100% editable fields, live max-exposure calculator, Paper Test launcher, and Save & Sync.

---

## 8. Phase 3 Verification & Definition of Done

### Required Unit Tests (`:strategy/src/test/`)
* `ProgressionCalculatorTest`:
  * Verifies `MARTINGALE` doubles/multiplies accurately (`₦100 -> ₦220 -> ₦484`) and resets to base stake on win OR after exceeding `maxSteps`.
  * Verifies `RECOVERY_LADDER`, `PAROLI`, `D_ALEMBERT`, `FIBONACCI`, `DUAL_HEDGE`, and `FLAT` transitions.
  * Verifies `BigDecimal` produces zero rounding drift across 1,000 simulated rounds.
* `TriggerEvaluatorTest`:
  * Verifies `3 consecutive rounds < 1.50x` triggers entry on round 4 and resets immediately if a `1.50x+` round appears.
  * Verifies `skipInstantCrash` pauses entry after `1.00x`.
  * Verifies rolling 20-round volatility filter pauses during cold streaks.
* `BalanceDesyncGuardTest`:
  * Verifies mismatch > `₦1.00` in `REAL` mode returns `DesyncDetected` and halts bot, while `PAPER` mode bypasses DOM wallet checks.

### Phase 3 Acceptance Checklist
- [ ] All 8 strategies are 100% editable in Strategy Studio and persist to encrypted `terbet_vault.db`.
- [ ] Tapping **Paper Test** launches a live game tab in `PAPER` mode, tracks real crash multipliers, executes virtual bets, and logs `execution_mode = 'PAPER'` rows to `bet_ledger` without clicking the DOM Bet button.
- [ ] Every `REAL` bet writes a `PENDING` row to `in_flight_bet_journal` **before** dispatching `PLACE_BET` to GeckoView.
- [ ] Round settlement updates `in_flight_bet_journal`, `bet_ledger`, and `bot_runtime_state` inside a single atomic Room `@Transaction`.
- [ ] Session Take-Profit, Session Stop-Loss, and Balance Desync Guard automatically disarm the bot and update the Floating Bot HUD log.