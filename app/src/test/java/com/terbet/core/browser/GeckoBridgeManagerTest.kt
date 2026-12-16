package com.terbet.core.browser

import com.terbet.core.model.browser.BrowserBridgeCodec
import com.terbet.core.model.browser.GameCommand
import com.terbet.core.model.browser.GameEvent
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeckoBridgeManagerTest {

    @Test
    fun decodeTelemetryUpdate_parsesMultiplierBalanceAndHistory() {
        val raw = """
            {
              "type": "TELEMETRY_UPDATE",
              "tabId": "session",
              "phase": "RUNNING",
              "multiplier": 2.47,
              "balance": 24850.5,
              "history": [1.18, 3.45, 1.02],
              "isIframe": true,
              "timestamp": 1730000000000
            }
        """.trimIndent()

        val event = BrowserBridgeCodec.decodeEvent(raw, overrideTabId = "tab_super_hero")
        assertTrue(event is GameEvent.TelemetryUpdate)
        val telemetry = event as GameEvent.TelemetryUpdate
        assertEquals("tab_super_hero", telemetry.tabId)
        assertEquals("RUNNING", telemetry.phase)
        assertEquals(2.47, telemetry.multiplier, 0.0001)
        assertEquals(24850.5, telemetry.balance ?: 0.0, 0.0001)
        assertEquals(listOf(1.18, 3.45, 1.02), telemetry.history)
        assertTrue(telemetry.isIframe)
    }

    @Test
    fun decodeIframeDetected_andEmitOnSharedFlow() = runTest {
        val bridge = GeckoBridgeManager()
        val deferred = async(start = CoroutineStart.UNDISPATCHED) { bridge.incomingEvents.first() }

        val raw = """
            {
              "type": "IFRAME_DETECTED",
              "tabId": "session",
              "iframeUrl": "https://games.football.com/superhero",
              "isIframe": true,
              "timestamp": 1730000001000
            }
        """.trimIndent()

        val accepted = bridge.parseAndEmit(raw, forcedTabId = "tab_super_hero")
        assertTrue(accepted)
        val emitted = deferred.await()
        assertTrue(emitted is GameEvent.IframeDetected)
        val iframe = emitted as GameEvent.IframeDetected
        assertEquals("tab_super_hero", iframe.tabId)
        assertEquals("https://games.football.com/superhero", iframe.iframeUrl)
    }

    @Test
    fun encodeGameCommand_serializesPlaceBetAndOtaSelectors() {
        val betCmd = GameCommand(
            tabId = "tab_aviator",
            command = "PLACE_BET",
            panel = 1,
            stake = 200.0,
            autoCashout = 1.50
        )
        val encodedBet = BrowserBridgeCodec.encodeCommand(betCmd)
        assertTrue(encodedBet.contains("\"command\":\"PLACE_BET\""))
        assertTrue(encodedBet.contains("\"stake\":200.0"))
        assertTrue(encodedBet.contains("\"autoCashout\":1.5"))

        val otaCmd = GameCommand(
            tabId = "tab_aviator",
            command = "APPLY_OTA_SELECTORS",
            selectorsJson = """{"multiplier":[".payout-value"]}"""
        )
        val encodedOta = BrowserBridgeCodec.encodeCommand(otaCmd)
        assertTrue(encodedOta.contains("\"command\":\"APPLY_OTA_SELECTORS\""))
        assertTrue(encodedOta.contains("payout-value"))
    }

    @Test
    fun sanitizeHttpUrl_blocksDangerousSchemesAndNormalizesDomains() {
        assertNull(TabManager.sanitizeHttpUrl("javascript:alert(1)"))
        assertNull(TabManager.sanitizeHttpUrl("file:///etc/passwd"))
        assertNull(TabManager.sanitizeHttpUrl("data:text/html,<h1>x</h1>"))
        assertNull(TabManager.sanitizeHttpUrl("content://com.android.contacts/data"))
        assertNull(TabManager.sanitizeHttpUrl("not a url"))

        assertEquals("https://www.sportybet.com/ng/games", TabManager.sanitizeHttpUrl("www.sportybet.com/ng/games"))
        assertEquals("https://casino.bet9ja.com/", TabManager.sanitizeHttpUrl("https://casino.bet9ja.com/"))
        assertNotNull(TabManager.sanitizeHttpUrl("https://www.football.com/ng/games"))
    }

    @Test
    fun malformedJson_doesNotCrashBridge() {
        val bridge = GeckoBridgeManager()
        assertFalse(bridge.parseAndEmit("{invalid_json", forcedTabId = "tab_1"))
        assertFalse(bridge.parseAndEmit("""{"type":"UNKNOWN_EVENT"}""", forcedTabId = "tab_1"))
    }

    @Test
    fun decodeLoginEvents_andEncodeAutofillCommand() {
        val focusedJson = """
            {
              "type": "LOGIN_FORM_FOCUSED",
              "tabId": "session",
              "domain": "www.football.com",
              "pageUrl": "https://www.football.com/ng/games",
              "fieldKind": "username",
              "currentUsername": "08012345678",
              "timestamp": 1730000005000
            }
        """.trimIndent()
        val focused = BrowserBridgeCodec.decodeEvent(focusedJson, overrideTabId = "tab_fb") as GameEvent.LoginFormFocused
        assertEquals("tab_fb", focused.tabId)
        assertEquals("www.football.com", focused.domain)
        assertEquals("08012345678", focused.currentUsername)

        val submittedJson = """
            {
              "type": "LOGIN_FORM_SUBMITTED",
              "tabId": "session",
              "domain": "www.football.com",
              "pageUrl": "https://www.football.com/ng/games",
              "username": "08012345678",
              "password": "secret-value",
              "timestamp": 1730000006000
            }
        """.trimIndent()
        val submitted = BrowserBridgeCodec.decodeEvent(submittedJson, overrideTabId = "tab_fb") as GameEvent.LoginFormSubmitted
        assertEquals("tab_fb", submitted.tabId)
        assertEquals("08012345678", submitted.username)
        assertEquals("secret-value", submitted.password)

        val autofillJson = BrowserBridgeCodec.encodeCommand(
            GameCommand(
                tabId = "tab_fb",
                command = "AUTOFILL_LOGIN",
                username = "08012345678",
                password = "secret-value"
            )
        )
        assertTrue(autofillJson.contains("\"command\":\"AUTOFILL_LOGIN\""))
        assertTrue(autofillJson.contains("\"username\":\"08012345678\""))
        assertTrue(autofillJson.contains("\"password\":\"secret-value\""))
    }
}

