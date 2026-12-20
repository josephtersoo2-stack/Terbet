package com.terbet

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.terbet.core.browser.vision.ProviderPlaybookRegistry
import com.terbet.core.database.BotRuntimeStateEntity
import com.terbet.core.database.BrowserTabEntity
import com.terbet.core.database.InFlightBetJournalEntity
import com.terbet.core.database.StrategyEntity
import com.terbet.core.database.TerBetDatabase
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.TabExecutionState
import com.terbet.core.model.browser.BrowserBridgeCodec
import com.terbet.core.model.browser.GameEvent
import com.terbet.strategy.engine.MultiTabOrchestrator
import com.terbet.strategy.engine.ProgressionCalculator
import com.terbet.strategy.engine.StaleRecoveryAction
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

@RunWith(RobolectricTestRunner::class)
class BackgroundLivenessAndBcGameTest {

    private lateinit var db: TerBetDatabase
    private lateinit var orchestrator: MultiTabOrchestrator

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, TerBetDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        orchestrator = MultiTabOrchestrator(
            database = db,
            progressionCalculator = ProgressionCalculator()
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun staleRecovery_reconcilesTargetTabOnly_preservesMartingale_enforcesCooldownAnd3RetryCap() = runTest {
        db.strategyDao().upsert(
            StrategyEntity(
                id = "strat_1",
                name = "Test Strategy",
                type = "MARTINGALE",
                targetOdds = MoneyMath.ngn(2),
                waitBelowOdds = MoneyMath.ngn(1.5),
                consecutiveRounds = 2,
                lossCooldownRounds = 0,
                skipInstantCrash = 0,
                baseStake = MoneyMath.ngn(100),
                lossMultiplier = MoneyMath.ngn(2),
                maxSteps = 6,
                panelAssignment = "PANEL_1",
                takeProfit = MoneyMath.ngn(5000),
                stopLoss = MoneyMath.ngn(5000),
                updatedAt = 1_000L
            )
        )
        db.workspaceDao().upsertTab(
            BrowserTabEntity(
                tabId = "tab-best-aviator",
                providerId = "ILOTBET",
                gameId = "BEST_AVIATOR",
                title = "Best Aviator",
                currentUrl = "https://www.ilotbet.com/casino",
                updatedAt = 1_000L
            )
        )
        db.workspaceDao().upsertTab(
            BrowserTabEntity(
                tabId = "tab-other",
                providerId = "FOOTBALL_COM",
                gameId = "AVIATOR",
                title = "Aviator",
                currentUrl = "https://www.football.com/ng/games",
                updatedAt = 1_000L
            )
        )
        db.workspaceDao().upsertRuntimeState(
            BotRuntimeStateEntity(
                tabId = "tab-best-aviator",
                providerId = "ILOTBET",
                gameId = "BEST_AVIATOR",
                strategyId = "strat_1",
                isRunning = 1,
                currentStep = 4,
                currentStake = MoneyMath.ngn(800),
                sessionProfit = MoneyMath.ZERO,
                sessionMaxDrawdown = MoneyMath.ZERO,
                lastKnownBalance = MoneyMath.ngn(5000),
                tabState = TabExecutionState.ACTIVE_CYCLE.name,
                updatedAt = 1_000L
            )
        )
        db.workspaceDao().upsertRuntimeState(
            BotRuntimeStateEntity(
                tabId = "tab-other",
                providerId = "FOOTBALL_COM",
                gameId = "AVIATOR",
                strategyId = "strat_1",
                isRunning = 1,
                currentStep = 2,
                currentStake = MoneyMath.ngn(200),
                sessionProfit = MoneyMath.ZERO,
                sessionMaxDrawdown = MoneyMath.ZERO,
                lastKnownBalance = MoneyMath.ngn(5000),
                tabState = TabExecutionState.SCOUTING.name,
                updatedAt = 1_000L
            )
        )
        db.workspaceDao().insertPendingBet(
            InFlightBetJournalEntity(
                betId = "bet-best-1",
                tabId = "tab-best-aviator",
                panel = 1,
                stake = MoneyMath.ngn(800),
                targetOdds = MoneyMath.ngn(2),
                balanceBefore = MoneyMath.ngn(5000),
                executionMode = "REAL",
                roundTimestamp = 1_000L,
                status = "PENDING"
            )
        )
        db.workspaceDao().insertPendingBet(
            InFlightBetJournalEntity(
                betId = "bet-other-1",
                tabId = "tab-other",
                panel = 1,
                stake = MoneyMath.ngn(200),
                targetOdds = MoneyMath.ngn(2),
                balanceBefore = MoneyMath.ngn(5000),
                executionMode = "REAL",
                roundTimestamp = 1_000L,
                status = "PENDING"
            )
        )

        // Attempt 1 succeeds & reconciles ONLY tab-best-aviator while preserving step 4 / stake 800
        val r1 = orchestrator.handleStaleConnectionRecovery(
            tabId = "tab-best-aviator",
            reason = "CONNECTION_OVERLAY",
            durationMs = 8_500L,
            nowMs = 10_000L
        )
        assertTrue(r1 is StaleRecoveryAction.ReloadTab)
        val reload1 = r1 as StaleRecoveryAction.ReloadTab
        assertEquals(1, reload1.attempt)
        assertEquals(1, reload1.reconciledCount)
        assertTrue(reload1.resumedScouting)

        val updatedBest = db.workspaceDao().getRuntimeState("tab-best-aviator")!!
        assertEquals(4, updatedBest.currentStep)
        assertEquals(0, MoneyMath.ngn(800).compareTo(updatedBest.currentStake))
        assertEquals(TabExecutionState.SCOUTING.name, updatedBest.tabState)
        assertTrue(db.workspaceDao().getPendingBetsForTab("tab-best-aviator").isEmpty())
        assertEquals(1, db.workspaceDao().getPendingBetsForTab("tab-other").size)

        // Within 30s cooldown -> CooldownActive
        val cooldown = orchestrator.handleStaleConnectionRecovery(
            tabId = "tab-best-aviator",
            reason = "CONNECTION_OVERLAY",
            durationMs = 9_000L,
            nowMs = 20_000L
        )
        assertTrue(cooldown is StaleRecoveryAction.CooldownActive)

        // Attempt 2 & 3 after cooldown
        val r2 = orchestrator.handleStaleConnectionRecovery(
            tabId = "tab-best-aviator",
            reason = "MULTIPLIER_FROZEN",
            durationMs = 21_000L,
            nowMs = 45_000L
        )
        assertEquals(2, (r2 as StaleRecoveryAction.ReloadTab).attempt)

        val r3 = orchestrator.handleStaleConnectionRecovery(
            tabId = "tab-best-aviator",
            reason = "CONNECTION_OVERLAY",
            durationMs = 10_000L,
            nowMs = 80_000L
        )
        assertEquals(3, (r3 as StaleRecoveryAction.ReloadTab).attempt)

        // Attempt 4 -> AlertExhausted
        val exhausted = orchestrator.handleStaleConnectionRecovery(
            tabId = "tab-best-aviator",
            reason = "CONNECTION_OVERLAY",
            durationMs = 11_000L,
            nowMs = 120_000L
        )
        assertTrue(exhausted is StaleRecoveryAction.AlertExhausted)

        // Healthy tick resets retry budget
        orchestrator.recordHealthyLiveTick("tab-best-aviator")
        val resetRetry = orchestrator.handleStaleConnectionRecovery(
            tabId = "tab-best-aviator",
            reason = "CONNECTION_OVERLAY",
            durationMs = 8_500L,
            nowMs = 130_000L
        )
        assertEquals(1, (resetRetry as StaleRecoveryAction.ReloadTab).attempt)
    }

    @Test
    fun providerPlaybookRegistry_namesBcGameCrashAsCrash() {
        val detected = ProviderPlaybookRegistry.detectCrashGameFromHints(
            iframeUrl = "https://bc.game/game/crash",
            pageUrl = "https://bc.game/game/crash",
            domTitle = "Aviator"
        )
        assertNotNull(detected)
        assertEquals("CRASH", detected?.gameId)
        assertEquals("Crash", detected?.displayName)
    }

    @Test
    fun telemetryCodec_decodesStaleConnectionEvent() {
        val raw = """
            {"type":"STALE_CONNECTION_DETECTED","tabId":"t1","reason":"CONNECTION_OVERLAY","durationMs":8600,"frameUrl":"https://www.ilotbet.com/if/best","isIframe":true}
        """.trimIndent()
        val decoded = BrowserBridgeCodec.decodeEvent(raw) as? GameEvent.StaleConnectionDetected
        assertNotNull(decoded)
        assertEquals("CONNECTION_OVERLAY", decoded?.reason)
        assertEquals(8600L, decoded?.durationMs)
    }

    @Test
    fun webExtensionAssets_containKeepAliveMainWorld_andBcGameInlineSetup() {
        fun findAsset(rel: String): File = listOf(
            File("src/main/assets/extension/$rel"),
            File("app/src/main/assets/extension/$rel")
        ).first { it.exists() }

        val manifest = findAsset("manifest.json").readText()
        assertTrue(manifest.contains("keepalive_main.js"))
        assertTrue(manifest.contains("\"world\": \"MAIN\""))
        assertTrue(manifest.contains("\"all_frames\": true"))
        assertTrue(manifest.contains("\"run_at\": \"document_start\""))
        assertTrue(manifest.contains("\"strict_min_version\": \"128.0\""))

        val keepAlive = findAsset("keepalive_main.js").readText()
        assertTrue(keepAlive.contains("\"hidden\""))
        assertTrue(keepAlive.contains("\"visibilityState\""))
        assertTrue(keepAlive.contains("Document.prototype.hasFocus"))
        assertTrue(keepAlive.contains("stopImmediatePropagation"))
        assertTrue(keepAlive.contains("visibilitychange"))
        assertTrue(keepAlive.contains("webkitvisibilitychange"))
        assertTrue(keepAlive.contains("pagehide"))
        assertTrue(keepAlive.contains("freeze"))
        assertTrue(keepAlive.contains("AudioContext"))
        assertTrue(keepAlive.contains("new Worker("))
        assertTrue(keepAlive.contains("250"))

        val cs = findAsset("content_script.js").readText()
        assertTrue(cs.contains("function isBcGameCrashPage()"))
        assertTrue(cs.contains("profile.id === \"bc_game_crash\""))
        assertTrue(cs.contains("STALE_CONNECTION_DETECTED"))
        assertTrue(cs.contains("STALE_OVERLAY_THRESHOLD_MS = 8000"))
        assertTrue(cs.contains("STALE_FREEZE_THRESHOLD_MS = 20000"))
    }
}
