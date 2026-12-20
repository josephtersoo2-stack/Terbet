package com.terbet

import com.terbet.core.browser.AutoSwitchPolicy
import com.terbet.core.browser.vision.ProviderPlaybookRegistry
import com.terbet.core.database.BrowserTabEntity
import com.terbet.core.datastore.AppPreferences
import com.terbet.core.model.browser.BrowserBridgeCodec
import com.terbet.core.model.browser.GameEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DirectUrlsAndFocusModeTest {

    @Test
    fun directEntryUrls_ilotBetAndBcGamePlaybooksAreAnchored() {
        val ilot = ProviderPlaybookRegistry.resolvePlaybook("ILOTBET", "https://www.ilotbet.com/")
        assertEquals("ILOTBET", ilot.providerId)
        assertEquals("https://www.ilotbet.com/casino", ilot.gamesLobbyUrl)
        assertTrue(ilot.isOnGamesLobbyUrl("https://www.ilotbet.com/casino"))

        val bc = ProviderPlaybookRegistry.resolvePlaybook("BC_GAME", "https://bc.game/")
        assertEquals("BC_GAME", bc.providerId)
        assertEquals("https://bc.game/game/crash", bc.gamesLobbyUrl)
        assertTrue(bc.isOnGamesLobbyUrl("https://bc.game/game/crash"))
        assertFalse(bc.isOnGamesLobbyUrl("https://bc.game/"))
    }

    @Test
    fun autoSwitchPolicy_defaultsOffAndResolvesExpectedTarget() {
        val tabs = listOf(
            BrowserTabEntity(
                tabId = "tab-1",
                providerId = "ILOTBET",
                gameId = "BEST_AVIATOR",
                title = "Best Aviator",
                currentUrl = "https://www.ilotbet.com/casino",
                isActiveTab = 0,
                updatedAt = 0L
            ),
            BrowserTabEntity(
                tabId = "tab-2",
                providerId = "FOOTBALL_COM",
                gameId = "AVIATOR",
                title = "Aviator",
                currentUrl = "https://www.football.com/ng/games",
                isActiveTab = 1,
                updatedAt = 0L
            )
        )

        val defaultPrefs = AppPreferences()
        assertFalse(defaultPrefs.autoSwitchToActiveGameEnabled)
        assertEquals(60, defaultPrefs.autoSwitchIdleSeconds)
        assertNull(AutoSwitchPolicy.resolveTarget(defaultPrefs, tabs, setOf("tab-1")))

        val enabledRunning = defaultPrefs.copy(autoSwitchToActiveGameEnabled = true)
        assertEquals("tab-1", AutoSwitchPolicy.resolveTarget(enabledRunning, tabs, setOf("tab-1"))?.tabId)

        val enabledExplicit = enabledRunning.copy(autoSwitchTargetTabId = "tab-2")
        assertEquals("tab-2", AutoSwitchPolicy.resolveTarget(enabledExplicit, tabs, setOf("tab-1"))?.tabId)

        assertTrue(
            AutoSwitchPolicy.isAwayFromTarget(
                isBrowserVisible = false,
                activeTabId = "tab-1",
                targetTabId = "tab-1",
                isLocked = false,
                isOledDim = false
            )
        )
        assertFalse(
            AutoSwitchPolicy.isAwayFromTarget(
                isBrowserVisible = true,
                activeTabId = "tab-1",
                targetTabId = "tab-1",
                isLocked = false,
                isOledDim = false
            )
        )
        assertFalse(
            AutoSwitchPolicy.isAwayFromTarget(
                isBrowserVisible = false,
                activeTabId = "tab-2",
                targetTabId = "tab-1",
                isLocked = true,
                isOledDim = false
            )
        )
    }

    @Test
    fun telemetryCodec_parsesAbnormalGameAlertFields() {
        val raw = """
            {"type":"TELEMETRY_UPDATE","tabId":"t1","phase":"WAITING","multiplier":1.0,"detectedGame":true,"betPanelReady":true,"detectedGameTitle":"Best Aviator","isReconnecting":false,"isAbnormalGame":true,"gameAlertMessage":"The game appears abnormal, please click OK to exit the game!"}
        """.trimIndent()
        val decoded = BrowserBridgeCodec.decodeEvent(raw) as? GameEvent.TelemetryUpdate
        assertNotNull(decoded)
        assertEquals("Best Aviator", decoded?.detectedGameTitle)
        assertTrue(decoded?.isAbnormalGame == true)
        assertTrue(decoded?.gameAlertMessage?.contains("abnormal") == true)
    }

    @Test
    fun contentScript_usesSafeScrollKeepAlive_visualPanelSort_andDomTitlePriority() {
        val candidates = listOf(
            File("src/main/assets/extension/content_script.js"),
            File("app/src/main/assets/extension/content_script.js")
        )
        val jsFile = candidates.firstOrNull { it.exists() }
        assertNotNull("content_script.js must exist", jsFile)
        val js = jsFile!!.readText()

        // No synthetic TouchEvent keep-alive that triggers anti-tamper popups
        assertFalse("Synthetic TouchEvent dispatch must be removed", js.contains("new TouchEvent("))
        // Safe scroll-and-return & abnormal overlay detection present
        assertTrue(js.contains("function findSafeScrollTarget()"))
        assertTrue(js.contains("function detectAbnormalGameOverlay()"))
        assertTrue(js.contains("game appears abnormal"))
        // Innermost visual top-to-bottom panel sorting present
        assertTrue(js.contains("function panelHasBetControls(el)"))
        assertTrue(js.contains("Math.abs(ra.top - rb.top) > 12"))
        // DOM compound title matching & structural disambiguation run before generic "aviator" URL fallback
        val domIdx = js.indexOf("domCompoundMatches")
        val fingerprintIdx = js.indexOf("hasBestAviatorChromeFingerprint()")
        val genericUrlIdx = js.indexOf("if (inGameFrame && (href.includes(\"aviator\") || href.includes(\"spribe\")))")
        assertTrue("DOM compound title inspection must precede generic aviator URL check", domIdx in 0 until genericUrlIdx)
        assertTrue("Structural Best Aviator fingerprint must precede generic aviator URL check", fingerprintIdx in 0 until genericUrlIdx)
    }

    @Test
    fun providerPlaybookRegistry_distinguishesBestAviatorFromAviator() {
        val bestByTitle = ProviderPlaybookRegistry.detectCrashGameFromHints(
            iframeUrl = "https://www.ilotbet.com/if/game?name=aviator",
            domTitle = "Best Aviator"
        )
        assertEquals("BEST_AVIATOR", bestByTitle?.gameId)
        assertEquals("Best Aviator", bestByTitle?.displayName)

        val bestByCompactTitle = ProviderPlaybookRegistry.detectCrashGameFromHints(
            iframeUrl = "https://www.ilotbet.com/if/aviator",
            domTitle = "BestAviator"
        )
        assertEquals("BEST_AVIATOR", bestByCompactTitle?.gameId)
        assertEquals("Best Aviator", bestByCompactTitle?.displayName)

        val bestByEncodedUrl = ProviderPlaybookRegistry.detectCrashGameFromHints(
            iframeUrl = "https://www.ilotbet.com/if/launch?game=best%20aviator",
            domTitle = "Aviator"
        )
        assertEquals("BEST_AVIATOR", bestByEncodedUrl?.gameId)
        assertEquals("Best Aviator", bestByEncodedUrl?.displayName)

        val spribeMappedToAviator = ProviderPlaybookRegistry.detectCrashGameFromHints(
            iframeUrl = "https://launch.spribe.co/aviator",
            domTitle = "Spribe Aviator"
        )
        assertEquals("AVIATOR", spribeMappedToAviator?.gameId)
        assertEquals("Aviator", spribeMappedToAviator?.displayName)

        val plainAviator = ProviderPlaybookRegistry.detectCrashGameFromHints(
            iframeUrl = "https://www.ilotbet.com/if/spribe/aviator",
            domTitle = "Aviator"
        )
        assertEquals("AVIATOR", plainAviator?.gameId)
        assertEquals("Aviator", plainAviator?.displayName)
    }
}
