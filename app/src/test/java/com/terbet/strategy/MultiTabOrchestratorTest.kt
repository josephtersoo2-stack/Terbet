package com.terbet.strategy

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.terbet.core.database.BotRuntimeStateEntity
import com.terbet.core.database.OrchestratorConfigEntity
import com.terbet.core.database.TerBetDatabase
import com.terbet.core.database.TerBetDatabaseSeeder
import com.terbet.core.model.ArbitrationMode
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.ProgressionMode
import com.terbet.core.model.TabExecutionState
import com.terbet.strategy.engine.DispatchPermit
import com.terbet.strategy.engine.FleetRiskVerdict
import com.terbet.strategy.engine.LiveEditOutcome
import com.terbet.strategy.engine.MultiTabOrchestrator
import com.terbet.strategy.engine.ProgressionCalculator
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MultiTabOrchestratorTest {

    private lateinit var db: TerBetDatabase
    private val calculator = ProgressionCalculator()

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = TerBetDatabase.createInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun runtime(
        tabId: String,
        providerId: String = "FOOTBALL_COM",
        step: Int = 1,
        tabState: TabExecutionState = TabExecutionState.SCOUTING,
        isRunning: Int = 1,
        sessionProfit: String = "0",
        splitId: String? = null,
        signalValidUntilRound: Long = 0L
    ) = BotRuntimeStateEntity(
        tabId = tabId,
        providerId = providerId,
        gameId = "AVIATOR",
        strategyId = "strat_triggered_martingale",
        targetSplitId = splitId,
        currentStep = step,
        currentStake = MoneyMath.ngn(100),
        triggerStreakCount = 0,
        cooldownRemaining = 0,
        recentMultipliersJson = "[]",
        sessionProfit = MoneyMath.ngn(sessionProfit),
        sessionMaxDrawdown = MoneyMath.ZERO,
        deepestStepReached = step,
        isRunning = isRunning,
        needsResumeConfirmation = 0,
        lastKnownBalance = MoneyMath.ngn(50000),
        tabState = tabState.name,
        signalValidUntilRound = signalValidUntilRound,
        updatedAt = 0L
    )

    @Test
    fun parallelMode_allowsConcurrentWallets_andDeepLadderValveHoldsNewStep1() = runTest {
        val orch = MultiTabOrchestrator(db, calculator, jitterGeneratorMs = { lo, _ -> lo.toLong() }, sleepFn = {})
        val cfg = OrchestratorConfigEntity(
            arbitrationMode = ArbitrationMode.PARALLEL_PER_WALLET.name,
            maxConcurrentActiveTabs = 3,
            deepLadderSafetyEnabled = 1,
            maxConcurrentDeepLadders = 2,
            deepLadderStepThreshold = 4
        )

        val rt1 = runtime("tab_1", "BC_GAME", step = 4, tabState = TabExecutionState.ACTIVE_CYCLE)
        val rt2 = runtime("tab_2", "FOOTBALL_COM", step = 5, tabState = TabExecutionState.ACTIVE_CYCLE)
        val rt3 = runtime("tab_3", "ILOTBET", step = 1, tabState = TabExecutionState.SCOUTING)

        // Two deep tabs (Step >= 4) trigger valve and hold Step 1 entry on tab_3
        val denied = orch.evaluateDispatchPermit("tab_3", rt3, listOf(rt1, rt2, rt3), cfg)
        assertTrue(denied is DispatchPermit.Denied)
        assertTrue((denied as DispatchPermit.Denied).reason.contains("Deep-Ladder Valve"))

        // If tab_2 is only at Step 2 (1 deep tab total), Step 1 on tab_3 is allowed in Parallel mode
        val rt2Shallow = rt2.copy(currentStep = 2)
        val allowed = orch.evaluateDispatchPermit("tab_3", rt3, listOf(rt1, rt2Shallow, rt3), cfg)
        assertTrue(allowed is DispatchPermit.Allowed)
    }

    @Test
    fun hybridHandoverAndStrictMutex_enforceLockAndReleaseOnPark() = runTest {
        val orch = MultiTabOrchestrator(db, calculator, jitterGeneratorMs = { _, _ -> 0L }, sleepFn = {})
        val hybridCfg = OrchestratorConfigEntity(arbitrationMode = ArbitrationMode.HYBRID_STEP_HANDOVER.name)

        val rt1 = runtime("tab_1", "BC_GAME", step = 2, tabState = TabExecutionState.ACTIVE_CYCLE)
        val rt2 = runtime("tab_2", "FOOTBALL_COM", step = 1, tabState = TabExecutionState.SCOUTING)

        // tab_1 claims handover lock
        assertTrue(orch.evaluateDispatchPermit("tab_1", rt1, listOf(rt1, rt2), hybridCfg) is DispatchPermit.Allowed)
        // tab_2 Step 1 is denied while tab_1 is actively holding cycle lock
        val blocked = orch.evaluateDispatchPermit("tab_2", rt2, listOf(rt1, rt2), hybridCfg)
        assertTrue(blocked is DispatchPermit.Denied)

        // tab_1 parks for cooloff -> handover lock released -> tab_2 can enter!
        orch.onTabParkedCooloff("tab_1")
        val rt1Parked = rt1.copy(tabState = TabExecutionState.PARKED_COOLOFF.name)
        assertTrue(orch.evaluateDispatchPermit("tab_2", rt2, listOf(rt1Parked, rt2), hybridCfg) is DispatchPermit.Allowed)

        // Strict single mutex denies any second tab while cycle is open
        val strictCfg = OrchestratorConfigEntity(arbitrationMode = ArbitrationMode.STRICT_SINGLE_MUTEX.name)
        val rt2Active = rt2.copy(tabState = TabExecutionState.ACTIVE_CYCLE.name, currentStep = 2)
        assertTrue(orch.evaluateDispatchPermit("tab_1", rt1.copy(currentStep = 1, tabState = TabExecutionState.SCOUTING.name), listOf(rt1, rt2Active), strictCfg) is DispatchPermit.Denied)
    }

    @Test
    fun signalExpiryJitterAndVisionLock_workDeterministically() = runTest {
        var nowMs = 10_000L
        val sleeps = mutableListOf<Long>()
        val orch = MultiTabOrchestrator(
            database = db,
            progressionCalculator = calculator,
            clockMs = { nowMs },
            jitterGeneratorMs = { _, maxMs -> maxMs.toLong() },
            sleepFn = { ms ->
                sleeps += ms
                nowMs += ms
            }
        )
        val cfg = OrchestratorConfigEntity(dispatchJitterMinMs = 50, dispatchJitterMaxMs = 120)

        // Increment round counter past signalValidUntilRound -> TRIGGER_EXPIRED
        orch.incrementRoundCounter("tab_1")
        orch.incrementRoundCounter("tab_1")
        val expiredRt = runtime("tab_1", step = 1, signalValidUntilRound = 1L)
        val expired = orch.evaluateDispatchPermit("tab_1", expiredRt, listOf(expiredRt), cfg)
        assertTrue(expired is DispatchPermit.Denied)
        assertTrue((expired as DispatchPermit.Denied).expired)

        // Valid signal checks dispatch jitter spacing between tab_1 and tab_2
        val validRt1 = runtime("tab_1", step = 1, signalValidUntilRound = 5L)
        val validRt2 = runtime("tab_2", step = 1, signalValidUntilRound = 5L)
        assertTrue(orch.evaluateDispatchPermit("tab_1", validRt1, listOf(validRt1, validRt2), cfg) is DispatchPermit.Allowed)
        nowMs += 20L // Only 20ms elapsed since tab_1 dispatch; needs 100ms more to reach 120ms jitter
        val second = orch.evaluateDispatchPermit("tab_2", validRt2, listOf(validRt1, validRt2), cfg)
        assertEquals(100L, (second as DispatchPermit.Allowed).jitterAppliedMs)
        assertEquals(listOf(100L), sleeps)

        // Foreground Vision Lock tracks owner exclusively during lobby rescue
        assertNull(orch.visionForegroundOwnerTabId)
        orch.withForegroundVisionLock("tab_vision") {
            assertEquals("tab_vision", orch.visionForegroundOwnerTabId)
        }
        assertNull(orch.visionForegroundOwnerTabId)
    }

    @Test
    fun midCycleEditQueuesCycleFields_andFlushesCleanlyAtStep1() = runTest {
        TerBetDatabaseSeeder.seedIfEmpty(db)
        TerBetDatabaseSeeder.seedWorkspaceTabsForTest(db)
        val tabId = "tab_super_hero"
        val rt = db.workspaceDao().getRuntimeState(tabId)!!
        db.workspaceDao().upsertRuntimeState(rt.copy(currentStep = 3, isRunning = 1))

        val orch = MultiTabOrchestrator(db, calculator)
        val outcome = orch.queueOrApplyLiveStrategyEdit(
            tabId = tabId,
            newBaseStake = MoneyMath.ngn(150),
            newProgressionMode = ProgressionMode.BREAK_EVEN_EXACT,
            newTargetOdds = MoneyMath.ngn("1.80"),
            newMaxSteps = 5
        )
        assertTrue(outcome is LiveEditOutcome.QueuedForNextCycle)
        // maxSteps tightened immediately since no pending bet was in-flight
        assertEquals(5, db.strategyDao().getById(rt.strategyId)!!.maxSteps)
        // baseStake remains unchanged until Step 1 boundary
        assertEquals(MoneyMath.ngn("100.00"), db.strategyDao().getById(rt.strategyId)!!.baseStake)

        // Cannot flush while still on Step 3
        assertEquals(false, orch.flushPendingEditsOnStep1Boundary(tabId))

        // Transition to Step 1 -> flush commits queued baseStake, progressionMode, and targetOdds
        val midRt = db.workspaceDao().getRuntimeState(tabId)!!
        db.workspaceDao().upsertRuntimeState(midRt.copy(currentStep = 1))
        assertTrue(orch.flushPendingEditsOnStep1Boundary(tabId))

        val updatedStrat = db.strategyDao().getById(rt.strategyId)!!
        assertEquals(MoneyMath.ngn("150.00"), updatedStrat.baseStake)
        assertEquals(ProgressionMode.BREAK_EVEN_EXACT.name, updatedStrat.progressionMode)
        assertEquals(MoneyMath.ngn("1.80"), updatedStrat.targetOdds)
        assertNull(db.workspaceDao().getRuntimeState(tabId)!!.pendingConfigEditsJson)
    }

    @Test
    fun fleetAndSliceGuards_enforceSliceLockStopLossRebalanceAndFleetLimits() = runTest {
        TerBetDatabaseSeeder.seedIfEmpty(db)
        TerBetDatabaseSeeder.seedWorkspaceTabsForTest(db)
        val orch = MultiTabOrchestrator(db, calculator)
        val cfg = OrchestratorConfigEntity(
            fleetDailyProfitTarget = MoneyMath.ngn(5000),
            fleetDailyStopLoss = MoneyMath.ngn(37000),
            sliceLockEnabled = 1,
            rebalanceOnAccountStop = 1
        )
        val dailyTarget = db.targetDao().getActiveTargetForTimeframe("DAILY")!!
        val splits = db.targetDao().getSplitsForTarget(dailyTarget.id)
        val split1 = splits.first()

        // 1. Account hits profit slice -> SLICE_LOCKED
        db.targetDao().updateSplit(split1.copy(currentAmount = split1.allocatedAmount))
        val rt1 = db.workspaceDao().getRuntimeState("tab_super_hero")!!.copy(targetSplitId = split1.id)
        val sliceVerdict = orch.evaluateFleetAndSliceGuards("tab_super_hero", split1.id, rt1, cfg)
        assertTrue(sliceVerdict is FleetRiskVerdict.AccountSliceLocked)

        // 2. Account hits stop-loss -> STOP_LOSS_HALTED
        db.targetDao().updateSplit(split1.copy(status = "RUNNING", isSliceLocked = 0, currentAmount = MoneyMath.ngn(-19000), accountDailyStopLoss = MoneyMath.ngn(18500)))
        val slVerdict = orch.evaluateFleetAndSliceGuards(
            tabId = "tab_super_hero",
            splitId = split1.id,
            runtime = rt1.copy(sessionProfit = MoneyMath.ngn(-19000)),
            config = cfg
        )
        assertTrue(slVerdict is FleetRiskVerdict.AccountStopLossHalted)

        // 3. Fleet hits daily profit target -> FleetTargetHit
        db.targetDao().updateTarget(dailyTarget.copy(currentAmount = MoneyMath.ngn(5200)))
        val targetVerdict = orch.evaluateFleetAndSliceGuards("tab_super_hero", null, rt1, cfg)
        assertTrue(targetVerdict is FleetRiskVerdict.FleetTargetHit)
    }
}
