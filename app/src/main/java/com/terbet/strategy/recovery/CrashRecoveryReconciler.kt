package com.terbet.strategy.recovery

import androidx.room.withTransaction
import com.terbet.core.database.BetLedgerEntity
import com.terbet.core.database.TerBetDatabase
import com.terbet.core.datastore.AppPreferencesRepository
import com.terbet.core.model.ExecutionMode
import com.terbet.core.model.MoneyMath
import com.terbet.strategy.engine.ProgressionCalculator
import java.math.BigDecimal
import java.util.UUID

sealed interface RecoveryOutcome {
    data object NothingToRecover : RecoveryOutcome

    data class AutoResumed(
        val tabId: String,
        val resolution: String,
        val summary: String,
        val nextStep: Int
    ) : RecoveryOutcome

    data class RequiresUserConfirmation(
        val tabId: String,
        val resolution: String,
        val summary: String,
        val observedBalance: BigDecimal
    ) : RecoveryOutcome
}

/**
 * Reconciles unresolved PENDING entries in `in_flight_bet_journal` on the first live DOM balance
 * reading after an OS process kill, crash, or WebView reload.
 *
 * Compares `actualDelta = liveDomBalance - balanceBefore` against expected win payout and exact
 * stake loss within ₦1.00 tolerance so TerBet never double-bets or corrupts Martingale step state.
 */
class CrashRecoveryReconciler(
    private val database: TerBetDatabase,
    private val preferencesRepository: AppPreferencesRepository,
    private val progressionCalculator: ProgressionCalculator
) {
    suspend fun reconcileTabOnLoad(
        tabId: String,
        liveDomBalance: BigDecimal,
        nowMs: Long = System.currentTimeMillis()
    ): RecoveryOutcome {
        val pendingBets = database.workspaceDao().getPendingBetsForTab(tabId)
        if (pendingBets.isEmpty()) return RecoveryOutcome.NothingToRecover

        val runtime = database.workspaceDao().getRuntimeState(tabId)
            ?: return RecoveryOutcome.NothingToRecover
        val strategy = database.strategyDao().getById(runtime.strategyId)
            ?: return RecoveryOutcome.NothingToRecover

        val prefs = preferencesRepository.getSnapshot()
        val normalizedLive = liveDomBalance.setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
        val balanceBefore = pendingBets.first().balanceBefore.setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
        val actualDelta = normalizedLive.subtract(balanceBefore).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)

        val totalStake = pendingBets.fold(MoneyMath.ZERO) { acc, b -> acc.add(b.stake) }
            .setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
        val expectedWinDelta = pendingBets.fold(MoneyMath.ZERO) { acc, b ->
            acc.add(MoneyMath.computeWinPnl(b.stake, b.targetOdds))
        }.setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)

        val mode = runCatching { ExecutionMode.valueOf(pendingBets.first().executionMode) }
            .getOrDefault(ExecutionMode.REAL)
        val tolerance = RECONCILE_TOLERANCE_NGN

        // Case A: Exact Win matched within ₦1.00 tolerance
        if (actualDelta.subtract(expectedWinDelta).abs() <= tolerance) {
            val progression = progressionCalculator.advanceAfterOutcome(
                strategy = strategy,
                currentStep = runtime.currentStep,
                currentStake = runtime.currentStake,
                currentWinStreak = 0,
                roundWon = true
            )
            val resolvedJournals = pendingBets.map { it.copy(status = "CONFIRMED_WIN", resolvedAt = nowMs) }
            var runningBal = balanceBefore
            val ledgerRows = pendingBets.map { bet ->
                val winPnl = MoneyMath.computeWinPnl(bet.stake, bet.targetOdds)
                runningBal = runningBal.add(winPnl).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
                BetLedgerEntity(
                    id = "rec_${UUID.randomUUID().toString().take(12)}",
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
                    crashMultiplier = bet.targetOdds,
                    result = "WIN",
                    pnl = winPnl,
                    balanceAfter = runningBal,
                    martingaleStep = runtime.currentStep,
                    syncedToCloud = 0
                )
            }
            val newSessionProfit = runtime.sessionProfit.add(expectedWinDelta).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
            val shouldAutoResume = prefs.autoResumeOnCleanRecovery
            val updatedRuntime = runtime.copy(
                currentStep = progression.nextStep,
                currentStake = progression.nextStake,
                triggerStreakCount = if (progression.resetTriggerStreak) 0 else runtime.triggerStreakCount,
                cooldownRemaining = 0,
                sessionProfit = newSessionProfit,
                deepestStepReached = maxOf(runtime.deepestStepReached, runtime.currentStep),
                isRunning = if (shouldAutoResume) 1 else 0,
                needsResumeConfirmation = if (shouldAutoResume) 0 else 1,
                lastKnownBalance = normalizedLive,
                updatedAt = nowMs
            )

            database.settleRoundAtomically(
                resolvedJournals = resolvedJournals,
                ledgerEntries = ledgerRows,
                updatedRuntime = updatedRuntime,
                targetSplitId = runtime.targetSplitId,
                splitProfitDelta = if (mode == ExecutionMode.REAL) expectedWinDelta else null,
                nowMs = nowMs
            )

            val summary = "Recovered CONFIRMED_WIN (${MoneyMath.formatNaira(expectedWinDelta, true)}) • Reset to Step ${progression.nextStep}"
            return if (shouldAutoResume) {
                RecoveryOutcome.AutoResumed(tabId, "CONFIRMED_WIN", summary, progression.nextStep)
            } else {
                RecoveryOutcome.RequiresUserConfirmation(tabId, "CONFIRMED_WIN", summary, normalizedLive)
            }
        }

        // Case B: Exact Loss matched within ₦1.00 tolerance
        if (actualDelta.add(totalStake).abs() <= tolerance) {
            val progression = progressionCalculator.advanceAfterOutcome(
                strategy = strategy,
                currentStep = runtime.currentStep,
                currentStake = runtime.currentStake,
                currentWinStreak = 0,
                roundWon = false
            )
            val lossDelta = totalStake.negate().setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
            val resolvedJournals = pendingBets.map { it.copy(status = "CONFIRMED_LOSS", resolvedAt = nowMs) }
            var runningBal = balanceBefore
            val ledgerRows = pendingBets.map { bet ->
                val pnl = MoneyMath.computeLossPnl(bet.stake)
                runningBal = runningBal.add(pnl).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
                BetLedgerEntity(
                    id = "rec_${UUID.randomUUID().toString().take(12)}",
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
                    crashMultiplier = MoneyMath.INSTANT_CRASH_ODDS,
                    result = "LOSS",
                    pnl = pnl,
                    balanceAfter = runningBal,
                    martingaleStep = runtime.currentStep,
                    syncedToCloud = 0
                )
            }
            val newSessionProfit = runtime.sessionProfit.add(lossDelta).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
            val newDrawdown = minOf(runtime.sessionMaxDrawdown, newSessionProfit)
            val shouldAutoResume = prefs.autoResumeOnCleanRecovery
            val updatedRuntime = runtime.copy(
                currentStep = progression.nextStep,
                currentStake = progression.nextStake,
                triggerStreakCount = if (progression.resetTriggerStreak) 0 else runtime.triggerStreakCount,
                cooldownRemaining = if (progression.applyCooldown) strategy.lossCooldownRounds else 0,
                sessionProfit = newSessionProfit,
                sessionMaxDrawdown = newDrawdown,
                deepestStepReached = maxOf(runtime.deepestStepReached, runtime.currentStep),
                isRunning = if (shouldAutoResume) 1 else 0,
                needsResumeConfirmation = if (shouldAutoResume) 0 else 1,
                lastKnownBalance = normalizedLive,
                updatedAt = nowMs
            )

            database.settleRoundAtomically(
                resolvedJournals = resolvedJournals,
                ledgerEntries = ledgerRows,
                updatedRuntime = updatedRuntime,
                targetSplitId = runtime.targetSplitId,
                splitProfitDelta = if (mode == ExecutionMode.REAL) lossDelta else null,
                nowMs = nowMs
            )

            val summary = "Recovered CONFIRMED_LOSS (${MoneyMath.formatNaira(lossDelta)}) • Advanced to Step ${progression.nextStep}"
            return if (shouldAutoResume) {
                RecoveryOutcome.AutoResumed(tabId, "CONFIRMED_LOSS", summary, progression.nextStep)
            } else {
                RecoveryOutcome.RequiresUserConfirmation(tabId, "CONFIRMED_LOSS", summary, normalizedLive)
            }
        }

        // Case C: Never submitted — balance unchanged & pending journal is older than 90 seconds
        val elapsedSinceRoundMs = nowMs - pendingBets.first().roundTimestamp
        if (actualDelta.abs() <= tolerance && elapsedSinceRoundMs > STALE_UNSUBMITTED_MS) {
            val shouldAutoResume = prefs.autoResumeOnCleanRecovery
            val cancelledJournals = pendingBets.map { it.copy(status = "CANCELLED", resolvedAt = nowMs) }
            val updatedRuntime = runtime.copy(
                isRunning = if (shouldAutoResume) 1 else 0,
                needsResumeConfirmation = if (shouldAutoResume) 0 else 1,
                lastKnownBalance = normalizedLive,
                updatedAt = nowMs
            )
            database.withTransaction {
                database.workspaceDao().upsertPendingBets(cancelledJournals)
                database.workspaceDao().upsertRuntimeState(updatedRuntime)
            }

            val summary = "Recovered CANCELLED bet (unchanged balance after ${elapsedSinceRoundMs / 1000}s) • Preserved Step ${runtime.currentStep}"
            return if (shouldAutoResume) {
                RecoveryOutcome.AutoResumed(tabId, "CANCELLED", summary, runtime.currentStep)
            } else {
                RecoveryOutcome.RequiresUserConfirmation(tabId, "CANCELLED", summary, normalizedLive)
            }
        }

        // Case D: Ambiguous balance delta -> force pause & require explicit user confirmation
        val unverifiedJournals = pendingBets.map { it.copy(status = "UNVERIFIED", resolvedAt = nowMs) }
        val pausedRuntime = runtime.copy(
            isRunning = 0,
            needsResumeConfirmation = 1,
            lastKnownBalance = normalizedLive,
            updatedAt = nowMs
        )
        database.withTransaction {
            database.workspaceDao().upsertPendingBets(unverifiedJournals)
            database.workspaceDao().upsertRuntimeState(pausedRuntime)
        }

        val summary = "UNVERIFIED recovery • Balance Δ ${MoneyMath.formatNaira(actualDelta, true)} did not match expected win (${MoneyMath.formatNaira(expectedWinDelta, true)}) or loss (-${MoneyMath.formatNaira(totalStake)}). Manual confirmation required."
        return RecoveryOutcome.RequiresUserConfirmation(tabId, "UNVERIFIED", summary, normalizedLive)
    }

    companion object {
        const val STALE_UNSUBMITTED_MS = 90_000L
        val RECONCILE_TOLERANCE_NGN: BigDecimal = MoneyMath.ngn("1.00")
    }
}
