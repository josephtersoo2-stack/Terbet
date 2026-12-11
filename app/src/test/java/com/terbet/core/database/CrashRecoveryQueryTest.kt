package com.terbet.core.database

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.terbet.core.model.MoneyMath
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
class CrashRecoveryQueryTest {

    private lateinit var db: TerBetDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = TerBetDatabase.createInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun seedsDefaultSportsbooksAndResolvesCrashRecoveryPendingBets() = runTest {
        TerBetDatabaseSeeder.seedIfEmpty(db)
        TerBetDatabaseSeeder.seedWorkspaceTabsForTest(db)
        assertEquals(3, db.sportsbookDao().count())

        val now = System.currentTimeMillis()
        // Mark tab running and insert PENDING in-flight bet
        val existing = db.workspaceDao().getRuntimeState("tab_super_hero")!!
        db.workspaceDao().checkpointRuntimeState(existing.copy(isRunning = 1, needsResumeConfirmation = 0))
        db.workspaceDao().insertPendingBet(
            InFlightBetJournalEntity(
                betId = "bet_inflight_001",
                tabId = "tab_super_hero",
                roundTimestamp = now,
                stake = MoneyMath.ngn(220),
                targetOdds = MoneyMath.ngn("1.50"),
                panel = 1,
                balanceBefore = MoneyMath.ngn(24850),
                executionMode = "PAPER",
                status = "PENDING",
                resolvedAt = null
            )
        )

        // Simulate abrupt reboot / process kill recovery sweep
        db.workspaceDao().markAllActiveForRecovery(now + 1000)

        val unresolved = db.workspaceDao().getUnresolvedPendingBets()
        assertEquals(1, unresolved.size)
        assertEquals("bet_inflight_001", unresolved.first().betId)

        val restored = db.workspaceDao().getRuntimeState("tab_super_hero")!!
        assertEquals(0, restored.isRunning)
        assertEquals(1, restored.needsResumeConfirmation)
        assertTrue(db.workspaceDao().getRunningStates().isEmpty())
    }
}
