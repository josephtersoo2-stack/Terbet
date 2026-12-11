package com.terbet.strategy

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.terbet.core.database.InFlightBetJournalEntity
import com.terbet.core.database.TerBetDatabase
import com.terbet.core.database.TerBetDatabaseSeeder
import com.terbet.core.datastore.AppPreferencesRepository
import com.terbet.core.model.MoneyMath
import com.terbet.strategy.engine.ProgressionCalculator
import com.terbet.strategy.recovery.CrashRecoveryReconciler
import com.terbet.strategy.recovery.RecoveryOutcome
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CrashRecoveryReconcilerTest {

    private lateinit var db: TerBetDatabase
    private lateinit var prefs: AppPreferencesRepository
    private lateinit var reconciler: CrashRecoveryReconciler

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = TerBetDatabase.createInMemoryForTest(context)
        prefs = AppPreferencesRepository(context)
        reconciler = CrashRecoveryReconciler(db, prefs, ProgressionCalculator())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun exactWinResolvesConfirmedWinAndResetsProgressionToStep1() = runTest {
        TerBetDatabaseSeeder.seedIfEmpty(db)
        TerBetDatabaseSeeder.seedWorkspaceTabsForTest(db)
        prefs.setAutoResumeOnCleanRecovery(true)

        val now = System.currentTimeMillis()
        val rt = db.workspaceDao().getRuntimeState("tab_super_hero")!!
        db.workspaceDao().upsertRuntimeState(
            rt.copy(
                currentStep = 2,
                currentStake = MoneyMath.ngn(220),
                isRunning = 0,
                needsResumeConfirmation = 1,
                lastKnownBalance = MoneyMath.ngn(20000)
            )
        )
        db.workspaceDao().insertPendingBet(
            InFlightBetJournalEntity(
                betId = "bet_win_01",
                tabId = "tab_super_hero",
                roundTimestamp = now - 5_000L,
                stake = MoneyMath.ngn(220),
                targetOdds = MoneyMath.ngn("1.50"),
                panel = 1,
                balanceBefore = MoneyMath.ngn(20000),
                executionMode = "REAL",
                status = "PENDING"
            )
        )

        // Expected win profit = 220 * (1.50 - 1.00) = +₦110 -> live balance ₦20,110
        val outcome = reconciler.reconcileTabOnLoad("tab_super_hero", MoneyMath.ngn(20110), now)
        assertTrue(outcome is RecoveryOutcome.AutoResumed)
        val resumed = outcome as RecoveryOutcome.AutoResumed
        assertEquals("CONFIRMED_WIN", resumed.resolution)
        assertEquals(1, resumed.nextStep)

        val updatedRt = db.workspaceDao().getRuntimeState("tab_super_hero")!!
        assertEquals(1, updatedRt.currentStep)
        assertEquals(0, updatedRt.currentStake.compareTo(MoneyMath.ngn(100)))
        assertEquals(1, updatedRt.isRunning)
        assertEquals(0, updatedRt.needsResumeConfirmation)
        assertTrue(db.workspaceDao().getPendingBetsForTab("tab_super_hero").isEmpty())

        val ledger = db.ledgerDao().getAllLedgerSnapshot()
        assertEquals(1, ledger.size)
        assertEquals("WIN", ledger.first().result)
        assertEquals(0, ledger.first().pnl.compareTo(MoneyMath.ngn(110)))
    }

    @Test
    fun exactLossResolvesConfirmedLossAndAdvancesToStep2() = runTest {
        TerBetDatabaseSeeder.seedIfEmpty(db)
        TerBetDatabaseSeeder.seedWorkspaceTabsForTest(db)
        prefs.setAutoResumeOnCleanRecovery(true)

        val now = System.currentTimeMillis()
        db.workspaceDao().insertPendingBet(
            InFlightBetJournalEntity(
                betId = "bet_loss_01",
                tabId = "tab_super_hero",
                roundTimestamp = now - 8_000L,
                stake = MoneyMath.ngn(100),
                targetOdds = MoneyMath.ngn("1.50"),
                panel = 1,
                balanceBefore = MoneyMath.ngn(20000),
                executionMode = "REAL",
                status = "PENDING"
            )
        )

        // Exact stake deducted -> live balance ₦19,900
        val outcome = reconciler.reconcileTabOnLoad("tab_super_hero", MoneyMath.ngn(19900), now)
        assertTrue(outcome is RecoveryOutcome.AutoResumed)
        val resumed = outcome as RecoveryOutcome.AutoResumed
        assertEquals("CONFIRMED_LOSS", resumed.resolution)
        assertEquals(2, resumed.nextStep)

        val updatedRt = db.workspaceDao().getRuntimeState("tab_super_hero")!!
        assertEquals(2, updatedRt.currentStep)
        assertEquals(0, updatedRt.currentStake.compareTo(MoneyMath.ngn(220)))
        assertEquals(1, updatedRt.isRunning)
        assertEquals(1, db.ledgerDao().getAllLedgerSnapshot().size)
        assertEquals("LOSS", db.ledgerDao().getAllLedgerSnapshot().first().result)
    }

    @Test
    fun staleZeroDeltaCancelsUnsubmittedBetAndPreservesCurrentStep() = runTest {
        TerBetDatabaseSeeder.seedIfEmpty(db)
        TerBetDatabaseSeeder.seedWorkspaceTabsForTest(db)
        prefs.setAutoResumeOnCleanRecovery(true)

        val now = System.currentTimeMillis()
        val rt = db.workspaceDao().getRuntimeState("tab_super_hero")!!
        db.workspaceDao().upsertRuntimeState(
            rt.copy(currentStep = 3, currentStake = MoneyMath.ngn(484))
        )
        db.workspaceDao().insertPendingBet(
            InFlightBetJournalEntity(
                betId = "bet_stale_01",
                tabId = "tab_super_hero",
                roundTimestamp = now - 120_000L,
                stake = MoneyMath.ngn(484),
                targetOdds = MoneyMath.ngn("1.50"),
                panel = 1,
                balanceBefore = MoneyMath.ngn(20000),
                executionMode = "REAL",
                status = "PENDING"
            )
        )

        val outcome = reconciler.reconcileTabOnLoad("tab_super_hero", MoneyMath.ngn(20000), now)
        assertTrue(outcome is RecoveryOutcome.AutoResumed)
        val resumed = outcome as RecoveryOutcome.AutoResumed
        assertEquals("CANCELLED", resumed.resolution)
        assertEquals(3, resumed.nextStep)

        val updatedRt = db.workspaceDao().getRuntimeState("tab_super_hero")!!
        assertEquals(3, updatedRt.currentStep)
        assertEquals(0, updatedRt.currentStake.compareTo(MoneyMath.ngn(484)))
        assertTrue(db.ledgerDao().getAllLedgerSnapshot().isEmpty())
    }

    @Test
    fun ambiguousBalanceDeltaMarksUnverifiedAndRequiresManualConfirmation() = runTest {
        TerBetDatabaseSeeder.seedIfEmpty(db)
        TerBetDatabaseSeeder.seedWorkspaceTabsForTest(db)
        prefs.setAutoResumeOnCleanRecovery(true)

        val now = System.currentTimeMillis()
        db.workspaceDao().insertPendingBet(
            InFlightBetJournalEntity(
                betId = "bet_ambig_01",
                tabId = "tab_super_hero",
                roundTimestamp = now - 10_000L,
                stake = MoneyMath.ngn(100),
                targetOdds = MoneyMath.ngn("1.50"),
                panel = 1,
                balanceBefore = MoneyMath.ngn(20000),
                executionMode = "REAL",
                status = "PENDING"
            )
        )

        // Manual deposit or mismatched delta (+₦5,000)
        val outcome = reconciler.reconcileTabOnLoad("tab_super_hero", MoneyMath.ngn(25000), now)
        assertTrue(outcome is RecoveryOutcome.RequiresUserConfirmation)
        val req = outcome as RecoveryOutcome.RequiresUserConfirmation
        assertEquals("UNVERIFIED", req.resolution)

        val updatedRt = db.workspaceDao().getRuntimeState("tab_super_hero")!!
        assertEquals(0, updatedRt.isRunning)
        assertEquals(1, updatedRt.needsResumeConfirmation)
    }

    @Test
    fun cleanWinRequiresConfirmationWhenAutoResumePreferenceIsOff() = runTest {
        TerBetDatabaseSeeder.seedIfEmpty(db)
        TerBetDatabaseSeeder.seedWorkspaceTabsForTest(db)
        prefs.setAutoResumeOnCleanRecovery(false)

        val now = System.currentTimeMillis()
        db.workspaceDao().insertPendingBet(
            InFlightBetJournalEntity(
                betId = "bet_win_manual_01",
                tabId = "tab_super_hero",
                roundTimestamp = now - 5_000L,
                stake = MoneyMath.ngn(100),
                targetOdds = MoneyMath.ngn("1.50"),
                panel = 1,
                balanceBefore = MoneyMath.ngn(20000),
                executionMode = "REAL",
                status = "PENDING"
            )
        )

        val outcome = reconciler.reconcileTabOnLoad("tab_super_hero", MoneyMath.ngn(20050), now)
        assertTrue(outcome is RecoveryOutcome.RequiresUserConfirmation)
        assertEquals("CONFIRMED_WIN", (outcome as RecoveryOutcome.RequiresUserConfirmation).resolution)
        val updatedRt = db.workspaceDao().getRuntimeState("tab_super_hero")!!
        assertEquals(0, updatedRt.isRunning)
        assertEquals(1, updatedRt.needsResumeConfirmation)
    }
}
