package com.terbet.strategy

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.terbet.core.database.TerBetDatabase
import com.terbet.core.database.TerBetDatabaseSeeder
import com.terbet.core.datastore.AppPreferencesRepository
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.TargetTimeframe
import com.terbet.strategy.target.PortfolioEvaluation
import com.terbet.strategy.target.SplitAllocationInput
import com.terbet.strategy.target.TargetPortfolioManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TargetPortfolioManagerTest {

    private lateinit var db: TerBetDatabase
    private lateinit var prefs: AppPreferencesRepository
    private lateinit var manager: TargetPortfolioManager

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = TerBetDatabase.createInMemoryForTest(context)
        prefs = AppPreferencesRepository(context)
        manager = TargetPortfolioManager(db, prefs)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun dailySplitHitAutoLocksAndRotatesToNextWaitingGameTab() = runTest {
        TerBetDatabaseSeeder.seedIfEmpty(db)
        TerBetDatabaseSeeder.seedWorkspaceTabsForTest(db)
        prefs.setAutoRotateOnTargetHit(true)

        val now = System.currentTimeMillis()
        val daily = manager.createTargetWithSplits(
            timeframe = TargetTimeframe.DAILY,
            targetAmount = MoneyMath.ngn(10000),
            globalStopLoss = MoneyMath.ngn(5000),
            splits = listOf(
                SplitAllocationInput("FOOTBALL_COM", "SUPER_HERO", MoneyMath.ngn(4000), "strat_triggered_martingale"),
                SplitAllocationInput("SPORTYBET", "AVIATOR", MoneyMath.ngn(3500), "strat_recovery_ladder"),
                SplitAllocationInput("BET9JA", "SPACEXY", MoneyMath.ngn(2500), "strat_dual_hedge")
            ),
            nowMs = now
        )

        val splits = db.targetDao().getSplitsForTarget(daily.id)
        val split1 = splits.first { it.gameId == "SUPER_HERO" }
        val split2 = splits.first { it.gameId == "AVIATOR" }

        // Arm Super Hero tab and credit +₦4,000 real profit (exact split slice)
        db.workspaceDao().armTabBot("tab_super_hero", now)
        db.targetDao().addProfitToSplitAndParent(split1.id, MoneyMath.ngn(4000), now + 1000)

        val eval = manager.evaluateAfterRealSettlement("tab_super_hero", split1.id, now + 1000)
        assertTrue(eval is PortfolioEvaluation.SplitTargetHit)
        val hit = eval as PortfolioEvaluation.SplitTargetHit
        assertEquals(split1.id, hit.splitId)
        assertEquals("tab_aviator", hit.rotatedToTabId)
        assertEquals("AVIATOR", hit.rotatedToGameId)

        // Split 1 completed & tab_super_hero disarmed
        assertEquals("COMPLETED", db.targetDao().getSplitById(split1.id)?.status)
        assertEquals(0, db.workspaceDao().getRuntimeState("tab_super_hero")?.isRunning)

        // Split 2 promoted to RUNNING & tab_aviator switched to active + armed
        assertEquals("RUNNING", db.targetDao().getSplitById(split2.id)?.status)
        assertEquals(1, db.workspaceDao().getTabById("tab_aviator")?.isActiveTab)
        assertEquals(1, db.workspaceDao().getRuntimeState("tab_aviator")?.isRunning)
    }

    @Test
    fun globalDailyStopLossTripsCircuitBreakerAndHaltsAllRunningBots() = runTest {
        TerBetDatabaseSeeder.seedIfEmpty(db)
        TerBetDatabaseSeeder.seedWorkspaceTabsForTest(db)
        val now = System.currentTimeMillis()

        val daily = manager.createTargetWithSplits(
            timeframe = TargetTimeframe.DAILY,
            targetAmount = MoneyMath.ngn(10000),
            globalStopLoss = MoneyMath.ngn(5000),
            splits = listOf(
                SplitAllocationInput("FOOTBALL_COM", "SUPER_HERO", MoneyMath.ngn(4000), "strat_triggered_martingale")
            ),
            nowMs = now
        )
        val split1 = db.targetDao().getSplitsForTarget(daily.id).first()

        // Arm multiple bots simultaneously
        db.workspaceDao().armTabBot("tab_super_hero", now)
        db.workspaceDao().armTabBot("tab_aviator", now)
        assertEquals(2, db.workspaceDao().getRunningStates().size)

        // Apply -₦5,000 real drawdown
        db.targetDao().addProfitToSplitAndParent(split1.id, MoneyMath.ngn(-5000), now + 2000)

        val eval = manager.evaluateAfterRealSettlement("tab_super_hero", split1.id, now + 2000)
        assertTrue(eval is PortfolioEvaluation.GlobalStopLossTripped)
        assertEquals("FAILED", db.targetDao().getTargetById(daily.id)?.status)
        assertEquals("FAILED", db.targetDao().getSplitById(split1.id)?.status)
        assertTrue(db.workspaceDao().getRunningStates().isEmpty())
    }

    @Test
    fun parentDailyTargetCompletionLocksAllBots() = runTest {
        TerBetDatabaseSeeder.seedIfEmpty(db)
        TerBetDatabaseSeeder.seedWorkspaceTabsForTest(db)
        val now = System.currentTimeMillis()
        val daily = manager.createTargetWithSplits(
            timeframe = TargetTimeframe.DAILY,
            targetAmount = MoneyMath.ngn(10000),
            globalStopLoss = MoneyMath.ngn(5000),
            splits = listOf(
                SplitAllocationInput("FOOTBALL_COM", "SUPER_HERO", MoneyMath.ngn(10000), "strat_triggered_martingale")
            ),
            nowMs = now
        )
        val split1 = db.targetDao().getSplitsForTarget(daily.id).first()
        db.workspaceDao().armTabBot("tab_super_hero", now)
        db.targetDao().addProfitToSplitAndParent(split1.id, MoneyMath.ngn(10000), now + 1000)

        val eval = manager.evaluateAfterRealSettlement("tab_super_hero", split1.id, now + 1000)
        assertTrue(eval is PortfolioEvaluation.GlobalDailyTargetHit)
        assertEquals("COMPLETED", db.targetDao().getTargetById(daily.id)?.status)
        assertTrue(db.workspaceDao().getRunningStates().isEmpty())
    }

    @Test
    fun timeframeRolloverArchivesExpiredTargetAndResetsSplitsForNewWindow() = runTest {
        TerBetDatabaseSeeder.seedIfEmpty(db)
        val now = System.currentTimeMillis()
        val yesterdayMs = now - TimeUnit.DAYS.toMillis(2)

        val expiredDaily = manager.createTargetWithSplits(
            timeframe = TargetTimeframe.DAILY,
            targetAmount = MoneyMath.ngn(12000),
            globalStopLoss = MoneyMath.ngn(4000),
            splits = listOf(
                SplitAllocationInput("FOOTBALL_COM", "SUPER_HERO", MoneyMath.ngn(6000), "strat_triggered_martingale"),
                SplitAllocationInput("SPORTYBET", "AVIATOR", MoneyMath.ngn(6000), "strat_recovery_ladder")
            ),
            nowMs = yesterdayMs
        )
        // Simulate profit accrued yesterday
        val oldSplit = db.targetDao().getSplitsForTarget(expiredDaily.id).first()
        db.targetDao().addProfitToSplitAndParent(oldSplit.id, MoneyMath.ngn(3000), yesterdayMs + 1000)

        // Roll over at current time
        manager.ensureTimeframeRollover(nowMs = now)

        assertEquals("ARCHIVED", db.targetDao().getTargetById(expiredDaily.id)?.status)
        val freshDaily = db.targetDao().getActiveTargetForTimeframe("DAILY")!!
        assertEquals(0, freshDaily.currentAmount.compareTo(MoneyMath.ZERO))
        assertEquals(0, freshDaily.targetAmount.compareTo(MoneyMath.ngn(12000)))
        val freshSplits = db.targetDao().getSplitsForTarget(freshDaily.id)
        assertEquals(2, freshSplits.size)
        assertTrue(freshSplits.all { it.currentAmount.compareTo(MoneyMath.ZERO) == 0 && it.status == "WAITING" })
    }

    @Test
    fun seederCreatesDefaultPresetSplitsAndSupportsMultiTargetTitleAndSplitDelete() = runTest {
        TerBetDatabaseSeeder.seedIfEmpty(db)

        // Fresh install seeds 3 preset account splits (BC.Game, Football.com, iLotBet) with zero hardcoded browser tabs/running bots
        val initialSplits = db.targetDao().getSplitsForTarget("target_daily_current")
        assertEquals(3, initialSplits.size)
        assertTrue(db.workspaceDao().observeTabs().first().isEmpty())
        assertTrue(db.workspaceDao().getRunningStates().isEmpty())

        // User-created target with custom title and linked strategy coexists with existing daily target
        val customTarget = manager.createTargetWithSplits(
            timeframe = TargetTimeframe.DAILY,
            targetAmount = MoneyMath.ngn(25000),
            globalStopLoss = MoneyMath.ngn(6000),
            splits = listOf(
                SplitAllocationInput("FOOTBALL_COM", "SUPER_HERO", MoneyMath.ngn(12000), "strat_triggered_martingale")
            ),
            title = "Evening Sprint",
            strategyId = "strat_recovery_ladder",
            archivePrevious = false
        )
        val persisted = db.targetDao().getTargetById(customTarget.id)
        assertEquals("Evening Sprint", persisted?.title)
        assertEquals("strat_recovery_ladder", persisted?.strategyId)
        assertEquals(2, db.targetDao().getActiveTargets().count { it.timeframe == "DAILY" })

        // Deleting a split removes it cleanly
        val createdSplit = db.targetDao().getSplitsForTarget(customTarget.id).single()
        db.targetDao().deleteSplit(createdSplit.id)
        assertTrue(db.targetDao().getSplitsForTarget(customTarget.id).isEmpty())
    }
}
