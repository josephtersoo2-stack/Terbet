# Phase 4 Implementation Plan: Targets, Analytics, Crash Recovery & Cloud Sync (TerBet)

> **Document Purpose:** Production engineering specification for Phase 4 of **TerBet** (`com.terbet.app`). This phase completes the **Multi-Game Target Portfolio Engine** (Daily / Weekly / Monthly splits with auto-lock and rule-based tab rotation), the **Crash Recovery & In-Flight Bet Reconciliation Engine**, the **Targets & Analytics Hub UI** (Screen 5 + CSV/JSON Export), and **Bidirectional Shared Hosting Cloud Synchronization**. All currency math MUST use `MoneyMath` (`BigDecimal`, scale 2, `RoundingMode.HALF_UP`).

---

## 1. Phase 4 Architecture & Data Flow

```text
+----------------------------------------------------------------------------------------------------------+
|                              PORTFOLIO & RECOVERY LAYER (:strategy)                                      |
|                                                                                                          |
|  +-------------------------------------------+      +-------------------------------------------------+  |
|  | TargetPortfolioManager                    |      | CrashRecoveryReconciler                         |  |
|  | - Daily / Weekly / Monthly auto-rollover  |      | - Runs on cold launch & tab iframe load         |  |
|  | - Multi-game split allocation (₦ or %)    |      | - Inspects in_flight_bet_journal (PENDING)      |  |
|  | - Auto-Lock split when allocated goal hit |      | - Compares balance_before vs. live DOM balance  |  |
|  | - Global Daily Stop-Loss circuit breaker  |      | - Smart Auto-Resume vs. Desync Hold Banner      |  |
|  | - Rule-Based Tab Rotation (Autopilot v1)  |      +------------------------|------------------------+  |
|  +---------------------+---------------------+                               |                           |
|                        |                                                     |                           |
+------------------------|-----------------------------------------------------|---------------------------+
                         v                                                     v
+----------------------------------------------------------------------------------------------------------+
|                         ENCRYPTED LOCAL VAULT (:core:database - terbet_vault.db)                         |
|  targets  <-->  target_splits  <-->  bot_runtime_state  <-->  in_flight_bet_journal  <-->  bet_ledger    |
+------------------------|-----------------------------------------------------|---------------------------+
                         | (Reactive Flow<T>)                                  | (Batched WorkManager)
                         v                                                     v
+----------------------------------------------+      +----------------------------------------------------+
| TARGETS & ANALYTICS HUB (:feature:targets)   |      | CLOUD SYNC & BACKUP (:core:background / :network)  |
| - Daily / Weekly / Monthly segmented tabs    |      | - CloudSyncWorker (15-min periodic + on-demand)    |
| - Hero Target Card + Multi-Game Split bars   |      | - Pushes unsynced strategies, targets, 100-row     |
| - 2x2 Metrics (Bets, Drawdown, Avg, Turn)    |      |   ledger batches to /terbet-api/v1/sync/batch      |
| - Monthly Calendar Heatmap (Hit/Miss/Future) |      | - Restore-from-Cloud (/terbet-api/v1/sync/restore) |
| - SAF CSV / JSON Ledger Exporter             |      | - Updates Dashboard "Cloud Synced" pill            |
+----------------------------------------------+      +----------------------------------------------------+
```

---

## 2. Multi-Game Target Portfolio Engine (`:strategy/target`)

### 2.1 Target Rollover & Timeframe Utilities (`TargetTimeframeHelper.kt`)
All target windows align cleanly to **West Africa Time (`Africa/Lagos`, UTC+1)** by default so Daily resets happen at `00:00 WAT`, Weekly resets on Monday `00:00 WAT`, and Monthly resets on the 1st of the month.

```kotlin
package com.terbet.strategy.target

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

object TargetTimeframeHelper {
    val DEFAULT_ZONE: ZoneId = ZoneId.of("Africa/Lagos")

    fun currentWindowMillis(timeframe: String, zone: ZoneId = DEFAULT_ZONE): Pair<Long, Long> {
        val today = LocalDate.now(zone)
        return when (timeframe) {
            "DAILY" -> {
                val start = today.atStartOfDay(zone).toInstant().toEpochMilli()
                val end = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
                start to end
            }
            "WEEKLY" -> {
                val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                val start = monday.atStartOfDay(zone).toInstant().toEpochMilli()
                val end = monday.plusWeeks(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
                start to end
            }
            "MONTHLY" -> {
                val first = today.withDayOfMonth(1)
                val start = first.atStartOfDay(zone).toInstant().toEpochMilli()
                val end = first.plusMonths(1).atStartOfDay(zone).toInstant().toEpochMilli() - 1
                start to end
            }
            else -> error("Unsupported timeframe: $timeframe")
        }
    }
}
```

### 2.2 Target Portfolio Manager & Rule-Based Auto-Rotation (`TargetPortfolioManager.kt`)
Evaluates every settled `REAL` round against:
1. **Individual Game Split Goal:** If `split.currentAmount >= split.allocatedAmount` and `autoLockOnHit == 1`, marks the split `COMPLETED`, disarms that tab's bot, and (if **Auto-Rotate Games on Target Hit** is enabled) activates the next `WAITING` split's tab.
2. **Parent Target Rollup:** Updates active `DAILY`, `WEEKLY`, and `MONTHLY` parent targets simultaneously.
3. **Global Daily Stop-Loss Circuit Breaker:** If total daily net P&L drops to or below `-globalDailyStopLossNgn`, immediately halts **all** running tabs across all sportsbooks and marks the daily target `FAILED`.

```kotlin
package com.terbet.strategy.target

import com.terbet.core.browser.tab.TabManager
import com.terbet.core.database.dao.TargetDao
import com.terbet.core.database.dao.WorkspaceDao
import com.terbet.core.database.entity.TargetEntity
import com.terbet.core.database.entity.TargetSplitEntity
import com.terbet.core.datastore.AppPreferencesRepository
import com.terbet.strategy.model.MoneyMath
import kotlinx.coroutines.flow.first
import timber.log.Timber
import java.math.BigDecimal
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

sealed class PortfolioEvaluation {
    object Continue : PortfolioEvaluation()
    data class SplitTargetHit(val splitId: String, val rotatedToTabId: String?) : PortfolioEvaluation()
    data class GlobalDailyTargetHit(val targetId: String) : PortfolioEvaluation()
    data class GlobalStopLossTripped(val drawdownNgn: BigDecimal) : PortfolioEvaluation()
}

@Singleton
class TargetPortfolioManager @Inject constructor(
    private val targetDao: TargetDao,
    private val workspaceDao: WorkspaceDao,
    private val tabManager: TabManager,
    private val preferences: AppPreferencesRepository
) {
    /**
     * Creates a parent target along with validated game/provider splits inside one transaction.
     */
    suspend fun createTargetWithSplits(
        timeframe: String,
        targetAmount: BigDecimal,
        globalStopLoss: BigDecimal,
        splits: List<SplitAllocationInput>
    ): String {
        val (startMs, endMs) = TargetTimeframeHelper.currentWindowMillis(timeframe)
        val now = System.currentTimeMillis()
        val targetId = UUID.randomUUID().toString()

        val parent = TargetEntity(
            id = targetId,
            timeframe = timeframe,
            targetAmount = targetAmount.toDouble(),
            currentAmount = 0.0,
            globalStopLoss = globalStopLoss.toDouble(),
            startTime = startMs,
            endTime = endMs,
            status = "ACTIVE",
            syncedToCloud = 0,
            updatedAt = now
        )

        val splitEntities = splits.map { input ->
            TargetSplitEntity(
                id = UUID.randomUUID().toString(),
                targetId = targetId,
                providerId = input.providerId,
                gameId = input.gameId,
                allocatedAmount = input.allocatedAmount.toDouble(),
                currentAmount = 0.0,
                strategyId = input.strategyId,
                status = "WAITING",
                autoLockOnHit = if (input.autoLockOnHit) 1 else 0,
                updatedAt = now
            )
        }

        targetDao.insertTargetWithSplits(parent, splitEntities)
        return targetId
    }

    /**
     * Called by StrategyEngineManager immediately after a REAL round settles.
     */
    suspend fun evaluateAfterRealSettlement(
        tabId: String,
        splitId: String?,
        roundPnl: BigDecimal
    ): PortfolioEvaluation {
        val now = System.currentTimeMillis()
        val dailyTarget = targetDao.getActiveTargetForTimeframe("DAILY")

        // 1. Check Global Daily Stop-Loss Circuit Breaker FIRST
        val globalStopLoss = preferences.globalDailyStopLossNgn.first().negate()
        if (dailyTarget != null && MoneyMath.bd(dailyTarget.currentAmount) <= globalStopLoss) {
            Timber.w("GLOBAL DAILY STOP-LOSS TRIPPED: ₦%s", dailyTarget.currentAmount)
            workspaceDao.disarmAllRunningBots(now)
            targetDao.updateTargetStatus(dailyTarget.id, "FAILED", now)
            return PortfolioEvaluation.GlobalStopLossTripped(MoneyMath.bd(dailyTarget.currentAmount))
        }

        // 2. Check Parent Daily Target Completion
        if (dailyTarget != null && MoneyMath.bd(dailyTarget.currentAmount) >= MoneyMath.bd(dailyTarget.targetAmount)) {
            workspaceDao.disarmAllRunningBots(now)
            targetDao.updateTargetStatus(dailyTarget.id, "COMPLETED", now)
            return PortfolioEvaluation.GlobalDailyTargetHit(dailyTarget.id)
        }

        // 3. Check Individual Split Completion & Auto-Lock
        if (splitId != null) {
            val split = targetDao.getSplitById(splitId)
            if (split != null && split.autoLockOnHit == 1 &&
                MoneyMath.bd(split.currentAmount) >= MoneyMath.bd(split.allocatedAmount)
            ) {
                targetDao.updateSplitStatus(split.id, "COMPLETED", now)
                workspaceDao.disarmTabBot(tabId, now)

                // Rule-Based Autopilot v1: Auto-rotate to next WAITING split if enabled
                val autoRotate = preferences.autoRotateOnTargetHit.first()
                var nextTabId: String? = null
                if (autoRotate && dailyTarget != null) {
                    val nextSplit = targetDao.getSplitsForTarget(dailyTarget.id)
                        .firstOrNull { it.status == "WAITING" }
                    if (nextSplit != null) {
                        val matchingTab = workspaceDao.findTabByProviderAndGame(nextSplit.providerId, nextSplit.gameId)
                        if (matchingTab != null) {
                            tabManager.selectTab(matchingTab.tabId)
                            workspaceDao.armTabBot(matchingTab.tabId, now)
                            targetDao.updateSplitStatus(nextSplit.id, "RUNNING", now)
                            nextTabId = matchingTab.tabId
                        }
                    }
                }
                return PortfolioEvaluation.SplitTargetHit(split.id, nextTabId)
            }
        }

        return PortfolioEvaluation.Continue
    }
}

data class SplitAllocationInput(
    val providerId: String,
    val gameId: String,
    val allocatedAmount: BigDecimal,
    val strategyId: String,
    val autoLockOnHit: Boolean = true
)
```

---

## 3. Crash Recovery & In-Flight Reconciliation Engine (`:strategy/recovery`)

Ensures **zero double-betting** and **exact Martingale step preservation** if Android kills the app, the battery dies, or the device reboots mid-round.

### 3.1 Reconciliation Algorithm
When a saved tab reloads and its game iframe emits its first `TelemetryUpdate(balance, history)`:
1. Query `in_flight_bet_journal` for any `status = 'PENDING'` rows belonging to that `tabId`.
2. If **none** exist:
   * Compare `runtime.lastKnownBalance` vs. live `balance`.
   * If difference ≤ `₦1.00` AND `autoResumeOnCleanRecovery == true` AND `needsResumeConfirmation == 0`: resume seamlessly.
   * Otherwise: hold in **`PAUSED — CONFIRM RESUME`** and surface the Dashboard Session Recovery Banner.
3. If **one or more `PENDING` bets** exist:
   * Calculate `actualDelta = liveBalance - bet.balanceBefore`.
   * Calculate `expectedWinDelta = netWinProfit(bet.stake, bet.targetOdds)` and `expectedLossDelta = -bet.stake`.
   * **Case A (`|actualDelta - expectedWinDelta| <= ₦1.00`):** Mark journal `CONFIRMED_WIN`, insert `bet_ledger` row (`WIN`), reset progression to Step 1, update target split.
   * **Case B (`|actualDelta - expectedLossDelta| <= ₦1.00`):** Mark journal `CONFIRMED_LOSS`, insert `bet_ledger` row (`LOSS`), advance Martingale step cleanly, update target split.
   * **Case C (`|actualDelta| <= ₦1.00` and round timestamp is > 90s old):** Bet never submitted before crash. Mark journal `CANCELLED`, preserve current step without advancing.
   * **Case D (Ambiguous delta — e.g., manual bets placed elsewhere):** Mark journal `UNVERIFIED`, set `needsResumeConfirmation = 1`, disarm bot, and require 1-tap user confirmation on the Dashboard banner.

### 3.2 `CrashRecoveryReconciler.kt`

```kotlin
package com.terbet.strategy.recovery

import com.terbet.core.database.dao.StrategyDao
import com.terbet.core.database.dao.WorkspaceDao
import com.terbet.core.database.entity.BetLedgerEntity
import com.terbet.core.datastore.AppPreferencesRepository
import com.terbet.strategy.engine.ProgressionCalculator
import com.terbet.strategy.engine.ProgressionState
import com.terbet.strategy.model.MoneyMath
import kotlinx.coroutines.flow.first
import timber.log.Timber
import java.math.BigDecimal
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

sealed class RecoveryOutcome {
    object NothingToRecover : RecoveryOutcome()
    data class AutoResumed(val summary: String) : RecoveryOutcome()
    data class RequiresUserConfirmation(val summary: String) : RecoveryOutcome()
}

@Singleton
class CrashRecoveryReconciler @Inject constructor(
    private val workspaceDao: WorkspaceDao,
    private val strategyDao: StrategyDao,
    private val progressionCalculator: ProgressionCalculator,
    private val preferences: AppPreferencesRepository
) {
    private val tolerance = BigDecimal("1.00")

    suspend fun reconcileTabOnLoad(
        tabId: String,
        liveDomBalance: BigDecimal,
        recentCrashHistory: List<Double>
    ): RecoveryOutcome {
        val runtime = workspaceDao.getRuntimeState(tabId) ?: return RecoveryOutcome.NothingToRecover
        val strategy = strategyDao.getStrategyById(runtime.strategyId) ?: return RecoveryOutcome.NothingToRecover
        val pendingBets = workspaceDao.getPendingBetsForTab(tabId)
        val now = System.currentTimeMillis()

        if (pendingBets.isEmpty()) {
            return if (runtime.needsResumeConfirmation == 1) {
                RecoveryOutcome.RequiresUserConfirmation(
                    "Session Restored • ${strategy.name} Step ${runtime.currentStep}/${strategy.maxSteps}"
                )
            } else {
                RecoveryOutcome.NothingToRecover
            }
        }

        // Reconcile single or dual-panel pending bet(s)
        val primaryBet = pendingBets.first()
        val balanceBefore = MoneyMath.bd(primaryBet.balanceBefore)
        val actualDelta = liveDomBalance.subtract(balanceBefore)
        val totalStake = pendingBets.fold(MoneyMath.ZERO) { acc, b -> acc.add(MoneyMath.bd(b.stake)) }
        val totalExpectedWin = pendingBets.fold(MoneyMath.ZERO) { acc, b ->
            acc.add(MoneyMath.netWinProfit(MoneyMath.bd(b.stake), MoneyMath.bd(b.targetOdds)))
        }
        val inferredCrash = recentCrashHistory.firstOrNull() ?: primaryBet.targetOdds

        val isExactWin = actualDelta.subtract(totalExpectedWin).abs() <= tolerance
        val isExactLoss = actualDelta.subtract(totalStake.negate()).abs() <= tolerance
        val isNeverSubmitted = actualDelta.abs() <= tolerance && (now - primaryBet.roundTimestamp) > 90_000L

        if (!isExactWin && !isExactLoss && !isNeverSubmitted) {
            Timber.w("Ambiguous balance delta (₦%s) during recovery for tab %s", actualDelta, tabId)
            pendingBets.forEach { workspaceDao.upsertInFlightBet(it.copy(status = "UNVERIFIED", resolvedAt = now)) }
            workspaceDao.upsertRuntimeState(
                runtime.copy(isRunning = 0, needsResumeConfirmation = 1, lastKnownBalance = liveDomBalance.toDouble(), updatedAt = now)
            )
            return RecoveryOutcome.RequiresUserConfirmation(
                "Balance delta ₦$actualDelta unverified — tap to inspect before resuming"
            )
        }

        if (isNeverSubmitted) {
            pendingBets.forEach { workspaceDao.upsertInFlightBet(it.copy(status = "CANCELLED", resolvedAt = now)) }
            val autoResume = preferences.autoResumeOnCleanRecovery.first()
            workspaceDao.upsertRuntimeState(
                runtime.copy(
                    isRunning = if (autoResume) 1 else 0,
                    needsResumeConfirmation = if (autoResume) 0 else 1,
                    lastKnownBalance = liveDomBalance.toDouble(),
                    updatedAt = now
                )
            )
            val msg = "Pending bet never submitted • Preserved Step ${runtime.currentStep}/${strategy.maxSteps}"
            return if (autoResume) RecoveryOutcome.AutoResumed(msg) else RecoveryOutcome.RequiresUserConfirmation(msg)
        }

        // Clean WIN or LOSS reconciliation
        val isWin = isExactWin
        val resolvedJournals = pendingBets.map {
            it.copy(status = if (isWin) "CONFIRMED_WIN" else "CONFIRMED_LOSS", resolvedAt = now)
        }
        val ledgerRows = pendingBets.map { bet ->
            val stake = MoneyMath.bd(bet.stake)
            val odds = MoneyMath.bd(bet.targetOdds)
            val pnl = if (isWin) MoneyMath.netWinProfit(stake, odds) else stake.negate()
            BetLedgerEntity(
                id = UUID.randomUUID().toString(),
                tabId = tabId,
                providerId = runtime.providerId,
                gameId = runtime.gameId,
                strategyId = strategy.id,
                strategyName = strategy.name,
                targetSplitId = runtime.targetSplitId,
                executionMode = bet.executionMode,
                timestamp = now,
                stake = stake.toDouble(),
                targetOdds = odds.toDouble(),
                crashMultiplier = inferredCrash,
                result = if (isWin) "WIN" else "LOSS",
                pnl = pnl.toDouble(),
                balanceAfter = liveDomBalance.toDouble(),
                martingaleStep = runtime.currentStep,
                syncedToCloud = 0
            )
        }

        val nextProg = progressionCalculator.advanceAfterOutcome(
            strategy = strategy,
            previous = ProgressionState(runtime.currentStep, MoneyMath.bd(runtime.currentStake), 0, 0),
            isWin = isWin
        )
        val autoResume = preferences.autoResumeOnCleanRecovery.first()
        val updatedRuntime = runtime.copy(
            currentStep = nextProg.currentStep,
            currentStake = nextProg.currentStake.toDouble(),
            sessionProfit = MoneyMath.bd(runtime.sessionProfit).add(actualDelta).toDouble(),
            isRunning = if (autoResume) 1 else 0,
            needsResumeConfirmation = if (autoResume) 0 else 1,
            lastKnownBalance = liveDomBalance.toDouble(),
            updatedAt = now
        )

        workspaceDao.settleRoundAtomically(
            resolvedJournals = resolvedJournals,
            ledgerEntries = ledgerRows,
            updatedRuntime = updatedRuntime,
            splitProfitDelta = if (primaryBet.executionMode == "REAL") actualDelta.toDouble() else null
        )

        val msg = "Reconciled ${if (isWin) "WIN" else "LOSS"} (₦$actualDelta) • Step ${nextProg.currentStep}/${strategy.maxSteps}"
        return if (autoResume) RecoveryOutcome.AutoResumed(msg) else RecoveryOutcome.RequiresUserConfirmation(msg)
    }
}
```

---

## 4. Targets & Analytics Hub UI (`:feature:targets`)

Implements **Screen 5 (Targets & Analytics)** matching the approved TerBet UI mockups in both Obsidian Dark and Daylight Light modes:

### 4.1 Screen Components & Live Data Bindings
1. **Top Bar:** Target icon, `Targets & Analytics`, outlined `Export CSV` button (launches Android Storage Access Framework `ActivityResultContracts.CreateDocument("text/csv")` to write the full `bet_ledger` without needing legacy storage permissions).
2. **Timeframe Segmented Switcher:** `Daily` | `Weekly` | `Monthly`.
3. **Hero Profit Target Card:**
   * Displays active timeframe goal (e.g., `₦6,450 / ₦10,000`), emerald `%` badge (`64.5%`), segmented progress bar, remaining NGN subtitle, and compact rollup footer (`Weekly: ₦38.2k / ₦50k` | `Monthly: ₦142k / ₦200k`).
   * Includes `+ New Target / Edit Splits` modal sheet for configuring exact NGN or percentage allocations across sportsbooks & games.
4. **Multi-Game Target Splits Card:**
   * Lists each `TargetSplitEntity` with provider + game label (`Football.com • Super Hero`), live `₦3,200 / ₦4,000` tabular text, colored progress bar, and live status pill (`● Running` emerald, `● Waiting` amber, `✓ Completed` emerald, `✕ Stopped` crimson).
5. **2×2 Deep Performance Metrics Grid:**
   * `Total Bets` (e.g., `142`), `Max Drawdown` (crimson, e.g., `-₦1,400`), `Avg Cashout` (e.g., `1.54x`), `Turnover` (e.g., `₦48,600`).
   * Computed via SQLite aggregation queries in `LedgerDao` filtered by `execution_mode = 'REAL'` (with an optional toggle to inspect `PAPER` stats).
6. **Monthly Target Heatmap Calendar:**
   * 7-column calendar grid for the selected month showing each day as a rounded tile: **Emerald** (`COMPLETED` / Target Hit), **Crimson** (`FAILED` / Miss), **Slate** (`Upcoming` / No Data).
   * Tapping any past day opens a bottom sheet showing that day's exact bet ledger and provider breakdown.

### 4.2 CSV / JSON Ledger Exporter (`LedgerExporter.kt`)
```kotlin
package com.terbet.feature.targets.export

import android.content.Context
import android.net.Uri
import com.terbet.core.database.entity.BetLedgerEntity
import java.io.OutputStreamWriter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import javax.inject.Inject

class LedgerExporter @Inject constructor(
    private val context: Context
) {
    private val fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        .withZone(ZoneId.of("Africa/Lagos"))

    fun exportToCsv(uri: Uri, rows: List<BetLedgerEntity>): Result<Int> = runCatching {
        context.contentResolver.openOutputStream(uri)?.use { stream ->
            OutputStreamWriter(stream, Charsets.UTF_8).use { writer ->
                writer.appendLine("Timestamp_WAT,Provider,Game,Strategy,Mode,Stake_NGN,Target_Odds,Crash_Odds,Result,PnL_NGN,Balance_After_NGN,Step")
                rows.forEach { r ->
                    val ts = fmt.format(Instant.ofEpochMilli(r.timestamp))
                    val safeStrategy = r.strategyName.replace(",", " ")
                    writer.appendLine(
                        "$ts,${r.providerId},${r.gameId},$safeStrategy,${r.executionMode},${r.stake},${r.targetOdds},${r.crashMultiplier},${r.result},${r.pnl},${r.balanceAfter},${r.martingaleStep}"
                    )
                }
            }
        } ?: error("Unable to open output stream for $uri")
        rows.size
    }
}
```

---

## 5. Bidirectional Cloud Sync (`WorkManager` ↔ Shared Hosting)

### 5.1 `CloudSyncWorker.kt` (`:core:background`)
Runs every 15 minutes (when connected) AND on-demand whenever the user taps **Save & Sync** or finishes a session:

1. **Device Auth Check:** If no Bearer token exists in Keystore-encrypted storage, calls `POST /terbet-api/v1/auth/register`.
2. **Batched Upload (`POST /terbet-api/v1/sync/batch`):**
   * Queries `strategyDao.getUnsyncedStrategies()`, `targetDao.getUnsyncedTargetsWithSplits()`, and `ledgerDao.getUnsyncedBatch(limit = 100)`.
   * Loops in 100-row chunks until all unsynced ledger rows are uploaded (preventing PHP `max_execution_time` or `post_max_size` limits on shared hosting).
   * Marks returned IDs `synced_to_cloud = 1` inside a single Room `@Transaction`.
3. **Cloud Restore (`GET /terbet-api/v1/sync/restore`):**
   * Triggered from **Autopilot & System Settings → Restore from Cloud** (e.g., when moving TerBet to a new phone).
   * Downloads saved `cloud_strategies` and `cloud_targets` and upserts them into local `terbet_vault.db` using `updated_at` last-write-wins conflict resolution.
4. **Sync Status Telemetry:** Updates `lastSuccessfulSyncMs` in DataStore so the Dashboard's `Cloud Synced` pill reflects live sync health.

---

## 6. Phase 4 Task-by-Task Execution Order

1. **Task 4.1 (`:core:database`):** Add Room queries for timeframe aggregation (`getDailyHeatmapForMonth`, `getLedgerMetrics`, `getUnsyncedBatch`, `disarmAllRunningBots`, `insertTargetWithSplits`).
2. **Task 4.2 (`:strategy/target`):** Implement `TargetTimeframeHelper` and `TargetPortfolioManager` (auto-lock on split hit, global daily stop-loss circuit breaker, rule-based tab rotation).
3. **Task 4.3 (`:strategy/recovery`):** Implement `CrashRecoveryReconciler` and hook it into `StrategyEngineManager` on the first `TelemetryUpdate` of any restored tab + wire the Dashboard's **Session Restored** banner.
4. **Task 4.4 (`:feature:targets`):** Build `TargetsAnalyticsScreen`, `TargetsViewModel`, `CreateTargetSplitSheet`, `MonthlyHeatmapCalendar`, and `LedgerExporter` (CSV via SAF).
5. **Task 4.5 (`:core:background` & `:core:network`):** Complete `CloudSyncWorker` batched upload loop + Restore-from-Cloud action in Settings.

---

## 7. Phase 4 Verification & Definition of Done

### Required Unit & Instrumentation Tests
* `TargetPortfolioManagerTest`:
  * Verifies `₦10,000` daily target split (`₦4,000 / ₦3,500 / ₦2,500`) auto-locks Split 1 upon reaching `₦4,000` and rotates to Split 2 when `autoRotateOnTargetHit = true`.
  * Verifies Global Daily Stop-Loss (`-₦5,000`) immediately disarms all active tabs.
* `CrashRecoveryReconcilerTest`:
  * Verifies `PENDING` bet with exact win balance delta settles as `CONFIRMED_WIN` and resets to Step 1.
  * Verifies `PENDING` bet with exact loss balance delta settles as `CONFIRMED_LOSS` and advances to Step 2.
  * Verifies ambiguous balance delta marks `UNVERIFIED` and sets `needsResumeConfirmation = 1`.
* `LedgerExporterTest`:
  * Verifies valid CSV header, WAT timestamp formatting, and escaping of commas in strategy names.

### Phase 4 Acceptance Checklist
- [ ] Creating a `₦10,000` Daily Target with 3 game splits updates the Dashboard Hero Card and Targets & Analytics Hub in real time.
- [ ] Hitting a split's allocated target automatically disarms that tab and rotates to the next `WAITING` game tab.
- [ ] Force-killing TerBet mid-round and relaunching reconciles the `PENDING` bet against the live DOM balance without double-betting or losing the Martingale step.
- [ ] Monthly Target Heatmap accurately displays Hit (emerald), Miss (crimson), and Upcoming (slate) days.
- [ ] Tapping **Export CSV** saves a valid ledger file to the device Downloads/Documents folder.
- [ ] `CloudSyncWorker` uploads strategies, targets, and 100-row ledger batches to `/terbet-api/v1/sync/batch` and marks rows `synced_to_cloud = 1` idempotently.