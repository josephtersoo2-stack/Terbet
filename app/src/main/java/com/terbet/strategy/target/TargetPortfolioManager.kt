package com.terbet.strategy.target

import android.util.Log
import androidx.room.withTransaction
import com.terbet.core.database.TargetEntity
import com.terbet.core.database.TargetSplitEntity
import com.terbet.core.database.TerBetDatabase
import com.terbet.core.datastore.AppPreferencesRepository
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.TargetTimeframe
import java.math.BigDecimal
import java.util.UUID

data class SplitAllocationInput(
    val providerId: String,
    val gameId: String,
    val allocatedAmount: BigDecimal,
    val strategyId: String,
    val autoLockOnHit: Boolean = true
)

sealed interface PortfolioEvaluation {
    data object Continue : PortfolioEvaluation

    data class SplitTargetHit(
        val splitId: String,
        val splitGameId: String,
        val rotatedToTabId: String?,
        val rotatedToGameId: String?
    ) : PortfolioEvaluation

    data class GlobalDailyTargetHit(
        val targetId: String,
        val currentAmount: BigDecimal
    ) : PortfolioEvaluation

    data class GlobalStopLossTripped(
        val drawdownAmount: BigDecimal,
        val limitAmount: BigDecimal
    ) : PortfolioEvaluation
}

/**
 * Multi-Game Target Portfolio Engine & Rule-Based Auto-Rotation Coordinator.
 *
 * Manages Daily/Weekly/Monthly WAT target windows, automatic timeframe rollovers,
 * per-game split completion + auto-locking, rule-based rotation to the next WAITING
 * split's BrowserTab, and the Global Daily Stop-Loss hard circuit breaker.
 */
class TargetPortfolioManager(
    private val database: TerBetDatabase,
    private val preferencesRepository: AppPreferencesRepository
) {
    suspend fun createTargetWithSplits(
        timeframe: TargetTimeframe,
        targetAmount: BigDecimal,
        globalStopLoss: BigDecimal,
        splits: List<SplitAllocationInput>,
        title: String = "",
        strategyId: String? = null,
        archivePrevious: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ): TargetEntity {
        val bounds = TargetTimeframeHelper.boundsFor(timeframe, nowMs)
        val cleanGoal = targetAmount.max(MoneyMath.ngn(500)).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
        val cleanStopLoss = globalStopLoss.max(MoneyMath.ngn(100)).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING)
        val cleanTitle = title.trim().ifBlank { "${timeframe.label} Profit Target" }
        val targetId = "target_${timeframe.name.lowercase()}_${UUID.randomUUID().toString().take(8)}"

        val parent = TargetEntity(
            id = targetId,
            title = cleanTitle,
            timeframe = timeframe.name,
            strategyId = strategyId?.takeIf { it.isNotBlank() },
            targetAmount = cleanGoal,
            currentAmount = MoneyMath.ZERO,
            globalStopLoss = cleanStopLoss,
            startTime = bounds.startMs,
            endTime = bounds.endMs,
            status = "ACTIVE",
            syncedToCloud = 0,
            updatedAt = nowMs
        )

        val splitEntities = splits.map { input ->
            TargetSplitEntity(
                id = "split_${UUID.randomUUID().toString().take(8)}",
                targetId = targetId,
                providerId = input.providerId,
                gameId = input.gameId.trim().uppercase().replace(Regex("[^A-Z0-9]+"), "_").ifBlank { "CRASH" },
                allocatedAmount = input.allocatedAmount.max(MoneyMath.ngn(100)).setScale(MoneyMath.SCALE, MoneyMath.ROUNDING),
                currentAmount = MoneyMath.ZERO,
                strategyId = input.strategyId,
                status = "WAITING",
                autoLockOnHit = if (input.autoLockOnHit) 1 else 0,
                updatedAt = nowMs
            )
        }

        database.withTransaction {
            if (archivePrevious) {
                database.targetDao().archiveTargetsForTimeframe(timeframe.name, nowMs)
            }
            database.targetDao().insertTargetWithSplits(parent, splitEntities)

            // Link existing tabs matching each split's provider + gameId so live bets credit the new split
            for (sp in splitEntities) {
                val matchingTab = database.workspaceDao().findTabByProviderAndGame(sp.providerId, sp.gameId)
                if (matchingTab != null) {
                    database.workspaceDao().linkTabToSplit(matchingTab.tabId, sp.id, sp.strategyId, nowMs)
                }
            }
        }
        return parent
    }

    /**
     * Checks Daily, Weekly, and Monthly targets against Africa/Lagos (WAT) boundaries.
     * Any expired target is archived and rolled over cleanly into a fresh ACTIVE target
     * with zeroed progress, preserving configured split allocations.
     */
    suspend fun ensureTimeframeRollover(nowMs: Long = System.currentTimeMillis()) {
        for (timeframe in TargetTimeframe.entries) {
            val latest = database.targetDao().getLatestNonArchivedTargetForTimeframe(timeframe.name)
            if (latest != null && TargetTimeframeHelper.isExpired(latest, nowMs)) {
                val oldSplits = database.targetDao().getSplitsForTarget(latest.id)
                val nextInputs = oldSplits.map { sp ->
                    SplitAllocationInput(
                        providerId = sp.providerId,
                        gameId = sp.gameId,
                        allocatedAmount = sp.allocatedAmount,
                        strategyId = sp.strategyId,
                        autoLockOnHit = sp.autoLockOnHit == 1
                    )
                }
                createTargetWithSplits(
                    timeframe = timeframe,
                    targetAmount = latest.targetAmount,
                    globalStopLoss = latest.globalStopLoss,
                    splits = nextInputs,
                    title = latest.title,
                    strategyId = latest.strategyId,
                    archivePrevious = true,
                    nowMs = nowMs
                )
                Log.i(TAG, "Rolled over expired ${timeframe.name} target (${latest.id}) for new WAT window")
            }
        }
    }

    /**
     * Evaluates portfolio circuit breakers, parent target completion, and individual split
     * completion + rule-based tab auto-rotation immediately after a REAL round settles.
     */
    suspend fun evaluateAfterRealSettlement(
        tabId: String,
        splitId: String?,
        nowMs: Long = System.currentTimeMillis()
    ): PortfolioEvaluation {
        val prefs = preferencesRepository.getSnapshot()
        val dailyTarget = database.targetDao().getLatestNonArchivedTargetForTimeframe(TargetTimeframe.DAILY.name)

        if (dailyTarget != null) {
            val stopLossLimit = if (dailyTarget.globalStopLoss > MoneyMath.ZERO) {
                dailyTarget.globalStopLoss
            } else {
                prefs.globalDailyStopLossNgn
            }

            // 1. Global Daily Stop-Loss Hard Circuit Breaker
            if (dailyTarget.currentAmount <= stopLossLimit.negate()) {
                database.withTransaction {
                    database.workspaceDao().pauseAllBots(nowMs)
                    database.targetDao().updateTargetStatus(dailyTarget.id, "FAILED", nowMs)
                    if (splitId != null) {
                        database.targetDao().updateSplitStatus(splitId, "FAILED", nowMs)
                    }
                }
                return PortfolioEvaluation.GlobalStopLossTripped(
                    drawdownAmount = dailyTarget.currentAmount,
                    limitAmount = stopLossLimit
                )
            }

            // 2. Parent Daily Target Completion
            if (dailyTarget.currentAmount >= dailyTarget.targetAmount) {
                database.withTransaction {
                    database.targetDao().updateTargetStatus(dailyTarget.id, "COMPLETED", nowMs)
                    database.workspaceDao().pauseAllBots(nowMs)
                    if (splitId != null) {
                        val sp = database.targetDao().getSplitById(splitId)
                        if (sp != null && sp.currentAmount >= sp.allocatedAmount) {
                            database.targetDao().updateSplitStatus(sp.id, "COMPLETED", nowMs)
                        }
                    }
                }
                return PortfolioEvaluation.GlobalDailyTargetHit(
                    targetId = dailyTarget.id,
                    currentAmount = dailyTarget.currentAmount
                )
            }
        }

        // 3. Individual Split Completion & Rule-Based Auto-Rotation
        if (splitId != null) {
            val split = database.targetDao().getSplitById(splitId)
            if (split != null && split.autoLockOnHit == 1 && split.currentAmount >= split.allocatedAmount) {
                database.targetDao().updateSplitStatus(split.id, "COMPLETED", nowMs)
                database.workspaceDao().disarmTabBot(tabId, nowMs)

                if (prefs.autoRotateOnTargetHit) {
                    val siblings = database.targetDao().getSplitsForTarget(split.targetId)
                    val nextSplit = siblings.firstOrNull { it.id != split.id && it.status == "WAITING" }
                    if (nextSplit != null) {
                        val nextTab = database.workspaceDao().findTabByProviderAndGame(
                            providerId = nextSplit.providerId,
                            gameId = nextSplit.gameId
                        )
                        if (nextTab != null) {
                            database.withTransaction {
                                database.workspaceDao().setActiveTab(nextTab.tabId)
                                database.workspaceDao().linkTabToSplit(
                                    tabId = nextTab.tabId,
                                    splitId = nextSplit.id,
                                    strategyId = nextSplit.strategyId,
                                    nowMs = nowMs
                                )
                                database.workspaceDao().armTabBot(nextTab.tabId, nowMs)
                                database.targetDao().updateSplitStatus(nextSplit.id, "RUNNING", nowMs)
                            }
                            return PortfolioEvaluation.SplitTargetHit(
                                splitId = split.id,
                                splitGameId = split.gameId,
                                rotatedToTabId = nextTab.tabId,
                                rotatedToGameId = nextSplit.gameId
                            )
                        }
                    }
                }
                return PortfolioEvaluation.SplitTargetHit(
                    splitId = split.id,
                    splitGameId = split.gameId,
                    rotatedToTabId = null,
                    rotatedToGameId = null
                )
            }
        }

        return PortfolioEvaluation.Continue
    }

    companion object {
        private const val TAG = "TerBetTargetPortfolio"
    }
}
