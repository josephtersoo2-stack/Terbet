package com.terbet.core.browser

import com.terbet.core.browser.gameui.GameControlAnchor
import com.terbet.core.browser.gameui.GameUiControlRegistry
import com.terbet.core.database.DomLobbyFingerprintEntity
import com.terbet.core.database.StrategyEntity
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.browser.BrowserBridgeCodec
import com.terbet.core.model.browser.GameCommand
import com.terbet.core.model.browser.GameEvent
import com.terbet.strategy.engine.ProgressionCalculator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.random.Random

class GameUiControlProfilesTest {

    @Test
    fun resolveProfileHint_detectsAviatorInlineAndUniversalProfiles() {
        assertEquals(
            GameUiControlRegistry.PROFILE_SPRIBE_AVIATOR,
            GameUiControlRegistry.resolveProfileHint("AVIATOR", "https://aviator-next.spribegaming.com/game")
        )
        assertEquals(
            GameUiControlRegistry.PROFILE_SPRIBE_AVIATOR,
            GameUiControlRegistry.resolveProfileHint("UNKNOWN", "https://cdn.spribe.co/aviator/")
        )
        assertEquals(
            GameUiControlRegistry.PROFILE_INLINE_AUTO_CRASH,
            GameUiControlRegistry.resolveProfileHint("JETX", "https://smartsoftgaming.com/jetx")
        )
        assertEquals(
            GameUiControlRegistry.PROFILE_INLINE_AUTO_CRASH,
            GameUiControlRegistry.resolveProfileHint("SUPER_HERO", null)
        )
        assertEquals(
            GameUiControlRegistry.PROFILE_UNIVERSAL_HEURISTIC,
            GameUiControlRegistry.resolveProfileHint("MYSTERY_NEW_CRASH", "https://example.com/custom-game")
        )
    }

    @Test
    fun extractCalibratedControls_parsesScopedGameAnchorsCleanly() {
        val entries = listOf(
            DomLobbyFingerprintEntity(
                providerId = "FOOTBALL_COM",
                gameId = "SEARCH_BOX",
                lobbyUrlPattern = "https://www.football.com/ng/games#v2&xy=300,200",
                cssSelector = "",
                textMatch = "Search",
                lastVerifiedAt = 1L
            ),
            DomLobbyFingerprintEntity(
                providerId = "FOOTBALL_COM",
                gameId = GameUiControlRegistry.anchorKey("AVIATOR", GameControlAnchor.AUTO_TAB),
                lobbyUrlPattern = "https://www.football.com/ng/games#v2&xy=620,440",
                cssSelector = "",
                textMatch = "Auto",
                lastVerifiedAt = 1L
            ),
            DomLobbyFingerprintEntity(
                providerId = "FOOTBALL_COM",
                gameId = GameUiControlRegistry.anchorKey("AVIATOR", GameControlAnchor.STAKE_INPUT),
                lobbyUrlPattern = "https://www.football.com/ng/games#v2&xy=220,560",
                cssSelector = "",
                textMatch = "10.00",
                lastVerifiedAt = 1L
            ),
            DomLobbyFingerprintEntity(
                providerId = "FOOTBALL_COM",
                gameId = GameUiControlRegistry.anchorKey("AVIATOR", GameControlAnchor.BET_BUTTON),
                lobbyUrlPattern = "https://www.football.com/ng/games#v2&xy=720,560",
                cssSelector = "",
                textMatch = "Bet",
                lastVerifiedAt = 1L
            )
        )

        val set = GameUiControlRegistry.extractCalibratedControls("AVIATOR", entries)
        assertEquals(3, set.calibratedCount)
        assertTrue(set.hasMinimumBetControls)
        assertFalse(set.hasAutoCashoutControls)
        assertEquals(220 to 560, set.points[GameControlAnchor.STAKE_INPUT])
        assertEquals(720 to 560, set.points[GameControlAnchor.BET_BUTTON])
        assertTrue(GameUiControlRegistry.isGameControlAnchorKey(GameUiControlRegistry.anchorKey("AVIATOR", GameControlAnchor.BET_BUTTON)))
        assertFalse(GameUiControlRegistry.isGameControlAnchorKey("SEARCH_BOX"))
        assertEquals("Stake Input", GameUiControlRegistry.displayLabelForAnchorKey("GAME_UI_AVIATOR_STAKE_INPUT"))
    }

    @Test
    fun formatHumanStakeAndOdds_matchesHumanTyping() {
        assertEquals("50", GameUiControlRegistry.formatHumanStake(MoneyMath.ngn("50.00")))
        assertEquals("150", GameUiControlRegistry.formatHumanStake(MoneyMath.ngn("150.00")))
        assertEquals("125.50", GameUiControlRegistry.formatHumanStake(MoneyMath.ngn("125.50")))
        assertEquals("1.50", GameUiControlRegistry.formatHumanOdds(MoneyMath.ngn("1.5")))
        assertEquals("2.25", GameUiControlRegistry.formatHumanOdds(MoneyMath.ngn("2.25")))
    }

    @Test
    fun nextTimingPlan_staysWithinHumanBoundsAndAvoidsConsecutiveRepeats() {
        val rng = Random(42)
        var prevDelay: Int? = null
        repeat(25) {
            val plan = GameUiControlRegistry.nextTimingPlan(previousEntryDelayMs = prevDelay, random = rng)
            assertTrue(plan.entryDelayMs in 680..2_150)
            assertTrue(plan.charDelayMs in 95..160)
            assertTrue(plan.preClickPauseMs in 290..640)
            assertTrue(plan.tapJitterNorm in 4..9)
            val previous = prevDelay
            if (previous != null) {
                assertTrue(
                    "Consecutive delays should not be nearly identical: prev=$previous cur=${plan.entryDelayMs}",
                    abs(plan.entryDelayMs - previous) >= 180
                )
            }
            prevDelay = plan.entryDelayMs
        }
    }

    @Test
    fun progressionCalculator_immediate3xRecovery_andHardAbortAtMaxSteps() {
        val calculator = ProgressionCalculator()
        val strategy = StrategyEntity(
            id = "aviator_3x",
            name = "Aviator 3x Recovery",
            type = "MARTINGALE",
            targetOdds = MoneyMath.ngn("1.50"),
            waitBelowOdds = MoneyMath.ngn("1.50"),
            consecutiveRounds = 3,
            lossCooldownRounds = 2,
            skipInstantCrash = 1,
            baseStake = MoneyMath.ngn("50.00"),
            lossMultiplier = MoneyMath.ngn("3.00"),
            maxSteps = 3,
            panelAssignment = "PANEL_1",
            takeProfit = MoneyMath.ngn("2000.00"),
            stopLoss = MoneyMath.ngn("1000.00"),
            updatedAt = 0L
        )

        // Loss on Step 1 -> immediate Step 2 at 3x (₦150), no cooldown blocking recovery, not aborted
        val step2 = calculator.advanceAfterOutcome(strategy, 1, MoneyMath.ngn("50.00"), 0, roundWon = false)
        assertEquals(2, step2.nextStep)
        assertEquals(MoneyMath.ngn("150.00"), step2.nextStake)
        assertFalse(step2.applyCooldown)
        assertFalse(step2.maxStepsExceeded)

        // Loss on Step 2 -> immediate Step 3 at 3x (₦450), still no cooldown, not aborted
        val step3 = calculator.advanceAfterOutcome(strategy, 2, step2.nextStake, 0, roundWon = false)
        assertEquals(3, step3.nextStep)
        assertEquals(MoneyMath.ngn("450.00"), step3.nextStake)
        assertFalse(step3.applyCooldown)
        assertFalse(step3.maxStepsExceeded)

        // Loss on Step 3 (maxSteps) -> hard abort signaled!
        val aborted = calculator.advanceAfterOutcome(strategy, 3, step3.nextStake, 0, roundWon = false)
        assertTrue(aborted.maxStepsExceeded)
        assertEquals(1, aborted.nextStep)
        assertEquals(MoneyMath.ngn("50.00"), aborted.nextStake)
    }

    @Test
    fun bridgeCodec_roundTripsGameUiConfiguredAndBetAbortedLate() {
        val configuredJson = """
            {"type":"GAME_UI_CONFIGURED","tabId":"tab_1","panel":1,"profileId":"spribe_aviator","profileLabel":"Spribe Aviator","autoTabActive":true,"autoBetDisabled":true,"autoCashoutEnabled":true,"configuredOdds":1.5,"ready":true,"message":"Configured"}
        """.trimIndent()
        val decodedConfigured = BrowserBridgeCodec.decodeEvent(configuredJson) as? GameEvent.GameUiConfigured
        assertNotNull(decodedConfigured)
        assertEquals("spribe_aviator", decodedConfigured?.profileId)
        assertEquals("Spribe Aviator", decodedConfigured?.profileLabel)
        assertEquals(true, decodedConfigured?.autoCashoutEnabled)
        assertEquals(1.5, decodedConfigured?.configuredOdds ?: 0.0, 0.001)

        val abortedJson = """
            {"type":"BET_ABORTED_LATE","tabId":"tab_1","panel":1,"stake":150.0,"reason":"Round already flying"}
        """.trimIndent()
        val decodedAborted = BrowserBridgeCodec.decodeEvent(abortedJson) as? GameEvent.BetAbortedLate
        assertNotNull(decodedAborted)
        assertEquals(150.0, decodedAborted?.stake ?: 0.0, 0.001)
        assertEquals("Round already flying", decodedAborted?.reason)

        val encodedCmd = BrowserBridgeCodec.encodeCommand(
            GameCommand(
                tabId = "tab_1",
                command = "PLACE_BET",
                panel = 1,
                stake = 150.0,
                autoCashout = 1.5,
                profileHint = "spribe_aviator",
                entryDelayMs = 1240,
                charDelayMs = 118,
                preClickPauseMs = 420,
                verifyAutoCashout = true,
                ensureAutoBetOff = true
            )
        )
        assertTrue(encodedCmd.contains("\"profileHint\":\"spribe_aviator\""))
        assertTrue(encodedCmd.contains("\"entryDelayMs\":1240"))
        assertTrue(encodedCmd.contains("\"verifyAutoCashout\":true"))
    }

    @Test
    fun minTableStakeFloorIsTenNairaAcrossMathAndProgression() {
        assertEquals(MoneyMath.ngn("10.00"), MoneyMath.DEFAULT_MIN_TABLE_STAKE)
        assertEquals(MoneyMath.ngn("10.00"), MoneyMath.clampStake(MoneyMath.ngn("10.00")))
        assertEquals(MoneyMath.ngn("10.00"), MoneyMath.clampStake(MoneyMath.ngn("5.00")))
        assertEquals(MoneyMath.ngn("15.00"), MoneyMath.clampStake(MoneyMath.ngn("15.00")))

        val ladder = ProgressionCalculator().defaultRecoveryLadder(MoneyMath.ngn("10.00"), MoneyMath.ngn("1.50"))
        assertEquals(10.0, ladder.first().stake, 0.001)
    }

    @Test
    fun providerPlaybookRegistry_autoDetectsCrashGamesAndIgnoresGenericLobby() {
        val spribe = com.terbet.core.browser.vision.ProviderPlaybookRegistry.detectCrashGameFromHints(
            iframeUrl = "https://launch.spribegaming.com/aviator?token=abc",
            pageUrl = "https://www.football.com/ng/games"
        )
        assertEquals("AVIATOR", spribe?.gameId)
        assertEquals("Aviator", spribe?.displayName)

        val headerTitle = com.terbet.core.browser.vision.ProviderPlaybookRegistry.detectCrashGameFromHints(
            iframeUrl = "https://cdn.provider.example/game/123",
            pageUrl = "https://www.football.com/ng/games",
            domTitle = "Super Hero"
        )
        assertEquals("SUPER_HERO", headerTitle?.gameId)

        val jetx = com.terbet.core.browser.vision.ProviderPlaybookRegistry.detectCrashGameFromHints(
            iframeUrl = "https://smartsoftgaming.com/jetx/play"
        )
        assertEquals("JETX", jetx?.gameId)

        val genericLobby = com.terbet.core.browser.vision.ProviderPlaybookRegistry.detectCrashGameFromHints(
            iframeUrl = null,
            pageUrl = "https://www.football.com/ng/games",
            domTitle = "Football.com Lobby"
        )
        assertEquals(null, genericLobby)
    }

    @Test
    fun perGameCalibrations_stayIsolatedAcrossGamesUnderSameProvider() {
        val entries = listOf(
            DomLobbyFingerprintEntity(
                providerId = "FOOTBALL_COM",
                gameId = GameUiControlRegistry.anchorKey("AVIATOR", GameControlAnchor.STAKE_INPUT),
                lobbyUrlPattern = "https://www.football.com/ng/games#v2&xy=200,500",
                cssSelector = "",
                textMatch = "10.00",
                lastVerifiedAt = 1L
            ),
            DomLobbyFingerprintEntity(
                providerId = "FOOTBALL_COM",
                gameId = GameUiControlRegistry.anchorKey("AVIATOR", GameControlAnchor.BET_BUTTON),
                lobbyUrlPattern = "https://www.football.com/ng/games#v2&xy=750,500",
                cssSelector = "",
                textMatch = "Bet",
                lastVerifiedAt = 1L
            ),
            DomLobbyFingerprintEntity(
                providerId = "FOOTBALL_COM",
                gameId = GameUiControlRegistry.anchorKey("JETX", GameControlAnchor.STAKE_INPUT),
                lobbyUrlPattern = "https://www.football.com/ng/games#v2&xy=180,620",
                cssSelector = "",
                textMatch = "Stake",
                lastVerifiedAt = 2L
            )
        )

        val aviator = GameUiControlRegistry.extractCalibratedControls("AVIATOR", entries)
        val jetx = GameUiControlRegistry.extractCalibratedControls("JETX", entries)
        assertEquals(2, aviator.calibratedCount)
        assertEquals(1, jetx.calibratedCount)
        assertEquals(200 to 500, aviator.points[GameControlAnchor.STAKE_INPUT])
        assertEquals(180 to 620, jetx.points[GameControlAnchor.STAKE_INPUT])
        assertTrue(aviator.hasMinimumBetControls)
        assertFalse(jetx.hasMinimumBetControls)
    }

    @Test
    fun bridgeCodec_decodesConfiguredStakeDetectedTitleAndDomSelfTestFrameInfo() {
        val uiJson = """
            {"type":"GAME_UI_CONFIGURED","tabId":"tab_1","panel":1,"profileId":"spribe_aviator","profileLabel":"Spribe Aviator","autoTabActive":true,"autoBetDisabled":true,"autoCashoutEnabled":true,"configuredOdds":1.5,"configuredStake":10.0,"ready":true,"message":"Ready"}
        """.trimIndent()
        val uiEvent = BrowserBridgeCodec.decodeEvent(uiJson) as? GameEvent.GameUiConfigured
        assertNotNull(uiEvent)
        assertEquals(10.0, uiEvent?.configuredStake ?: 0.0, 0.001)

        val telemetryJson = """
            {"type":"TELEMETRY_UPDATE","tabId":"tab_1","phase":"WAITING","multiplier":1.0,"balance":2065.8,"detectedGame":true,"betPanelReady":true,"detectedGameTitle":"Aviator"}
        """.trimIndent()
        val telEvent = BrowserBridgeCodec.decodeEvent(telemetryJson) as? GameEvent.TelemetryUpdate
        assertNotNull(telEvent)
        assertEquals("Aviator", telEvent?.detectedGameTitle)
        assertEquals(2065.8, telEvent?.balance ?: 0.0, 0.001)

        val selfTestJson = """
            {"type":"DOM_SELF_TEST_RESULT","tabId":"tab_1","passed":true,"missingKeys":[],"frameUrl":"https://launch.spribegaming.com/aviator","isIframe":true}
        """.trimIndent()
        val selfTestEvent = BrowserBridgeCodec.decodeEvent(selfTestJson) as? GameEvent.DomSelfTestResult
        assertNotNull(selfTestEvent)
        assertTrue(selfTestEvent?.passed == true)
        assertTrue(selfTestEvent?.isIframe == true)
    }
}
