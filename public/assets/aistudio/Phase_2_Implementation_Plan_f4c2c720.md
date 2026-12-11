# Phase 2 Implementation Plan: GeckoView & WebExtension Bridge (TerBet)

This Phase 2 specification details the integration of **Mozilla GeckoView** and a custom **WebExtension** to observe, extract, and automate live crash game interfaces (*Super Hero*, *Aviator*, *SpaceXY*) inside cross-origin `<iframe>` containers on Nigerian sportsbooks (**Football.com**, **SportyBet**, **Bet9ja**).

---

## 1. Phase 2 Architecture & Data Flow

```text
+----------------------------------------------------------------------------------------------------------------+
|                                           ANDROID APPLICATION PROCESS (:app)                                    |
|                                                                                                                |
|  +------------------------------------ FEATURE UI (:feature:browser) ---------------------------------------+  |
|  | [GeckoView Compose Host] <---- [Floating Bot HUD Overlay]                                                |  |
|  |   - Tab Bar (Switching)           - Telemetry: Trigger (N/3), Next Stake, Step                            |  |
|  |   - Address Bar + IFRAME OK       - Pause / OLED Dim / EMERGENCY STOP                                     |  |
|  +----------------------------------------------------------------------------------------------------------+  |
|                                                     | (Tab & Execution Controls)                               |
|                                                     v                                                          |
|  +------------------------------------ CORE BROWSER (:core:browser) ----------------------------------------+  |
|  |  +----------------------------------+     +-------------------------------+     +--------------------+      |  |
|  |  | TabManager                       |     | GeckoRuntime (Engine)         |     | MessageBridge      |      |  |
|  |  | - Persistent tabs (Room)         | <-> | - ExtensionController         | <-> | - MessageDelegate  |      |  |
|  |  | - Session activation             |     | - Port/Message Dispatch       |     | - Flow<GameEvent>  |      |  |
|  |  +----------------------------------+     +-------------------------------+     +--------------------+      |  |
|  +--------------------------------------------------^-----------------------------------|-------------------+  |
|                                                     | (Native JSON Messaging)           |                      |
|                                                     |                                   | (Commands: Bet, Cash)|
+-----------------------------------------------------|-----------------------------------|----------------------+
                                                      |                                   v
+-----------------------------------------------------|-----------------------------------|----------------------+
|                                    MOZILLA GECKOVIEW RUNTIME ENVIRONMENT                |                      |
|                                                                                         |                      |
|  +--------------------------------- WEBEXTENSION (:injection / assets) -----------------|-------------------+  |
|  |                                                                                      |                      |  |
|  |   +----------------------- background.js (Extension Service) ------------------------v-------------------+  |  |
|  |   |  - Handles native messaging port to Kotlin :core:browser                                             |  |  |
|  |   |  - Broadcasts commands to content scripts; aggregates incoming DOM telemetry events                  |  |  |
|  |   +--------------------------------------------------^---------------------------------------------------+  |  |
|  |                                                      | (Message Ports)                                      |  |
|  |   +----------------------- content_script.js (all_frames: true) -----------------------------------------+  |  |
|  |   |  - Runs in Top-Level & ALL IFRAMES (`all_frames: true`)                                              |  |  |
|  |   |  - Detects Game Canvas/Provider iframe via DOM signature                                             |  |  |
|  |   |  - Throttled MutationObserver captures round state, multiplier ticks, crash multiplier, balance       |  |  |
|  |   |  - Intercepts Auto-Bet confirmation modal & One-Tap Bet                                              |  |  |
|  |   |  - Dispatches synthesized PointerEvents, MouseEvents, & value inputs to place bets & cash out        |  |  |
|  |   +------------------------------------------------------------------------------------------------------+  |  |
|  +----------------------------------------------------------------------------------------------------------+  |
|                                                                                                                |
|  +----------------------------------- GECKOVIEW TAB SESSION (IFRAMES) ---------------------------------------+  |
|  |                                                                                                          |  |
|  |   +------------------------------------ Parent Page (Top Frame) -------------------------------------+   |  |
|  |   | football.com/ng/games                                                                            |   |  |
|  |   |   +------------------------- Cross-Origin Iframe (Game Vendor) ------------------------------+    |   |  |
|  |   |   | spribegaming.com/aviator  OR  provider.com/superhero                                    |    |   |  |
|  |   |   |   - HTML5 Canvas / Multiplier Ticks / Bet Panel 1 / Bet Panel 2 / Auto-Cashout Inputs   |    |   |  |
|  |   |   +-----------------------------------------------------------------------------------------+    |   |  |
|  |   +--------------------------------------------------------------------------------------------------+   |  |
|  +----------------------------------------------------------------------------------------------------------+  |
+----------------------------------------------------------------------------------------------------------------+
```

---

## 2. Dependencies & Build Configuration

Add Mozilla GeckoView to the Gradle project.

### 2.1 `gradle/libs.versions.toml`
```toml
[versions]
geckoview = "121.0.20231120210137" # Pinned GeckoView Beta / Stable Release

[libraries]
mozilla-geckoview = { group = "org.mozilla.geckoview", name = "geckoview-beta", version.ref = "geckoview" }

[plugins]
# Existing plugins from Phase 1
```

### 2.2 `:core:browser/build.gradle.kts`
```kotlin
plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt.android)
}

android {
    namespace = "com.terbet.core.browser"
    compileSdk = 35

    defaultConfig {
        minSdk = 26
        ndk {
            // Match GeckoView supported ABIs
            abiFilters.addAll(setOf("armeabi-v7a", "arm64-v8a", "x86", "x86_64"))
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
    }
    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.8"
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:database"))
    implementation(project(":core:datastore"))
    
    implementation(libs.mozilla.geckoview)
    
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.compose.ui)
    implementation(libs.compose.material3)
    
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.timber)
    
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.test.ext.junit)
}
```

---

## 3. WebExtension Architecture & DOM Instrumentation (`:injection/assets`)

The WebExtension runs directly within GeckoView. By setting `"all_frames": true` and `"run_at": "document_start"`, the content script instruments both the parent sportsbook page and the cross-origin game `<iframe>`.

### 3.1 `manifest.json`
Save to: `:injection/src/main/assets/extension/manifest.json`
```json
{
  "manifest_version": 2,
  "name": "TerBet Engine Extension",
  "version": "1.0",
  "description": "Cross-origin DOM telemetry & automation bridge for TerBet crash game bot",
  "permissions": [
    "<all_urls>",
    "webNavigation",
    "webRequest",
    "nativeMessaging",
    "activeTab"
  ],
  "background": {
    "scripts": ["background.js"],
    "persistent": true
  },
  "content_scripts": [
    {
      "matches": ["<all_urls>"],
      "js": ["content_script.js"],
      "run_at": "document_start",
      "all_frames": true
    }
  ]
}
```

### 3.2 `background.js`
Save to: `:injection/src/main/assets/extension/background.js`
```javascript
// background.js: Relays events between Content Scripts (iframes) and Kotlin Native Messaging Port

let nativePort = null;
const activePortsByTab = new Map(); // tabId -> Port connected to content script

function connectNativeBridge() {
    if (nativePort) return;
    try {
        nativePort = browser.runtime.connectNative("terbet_bridge");
        nativePort.onMessage.addListener((command) => {
            handleNativeCommand(command);
        });
        nativePort.onDisconnect.addListener((p) => {
            nativePort = null;
            setTimeout(connectNativeBridge, 2000);
        });
    } catch (e) {
        setTimeout(connectNativeBridge, 2000);
    }
}

connectNativeBridge();

browser.runtime.onConnect.addListener((port) => {
    if (port.name.startsWith("content_tab_")) {
        const tabId = port.name.replace("content_tab_", "");
        activePortsByTab.set(tabId, port);
        
        port.onMessage.addListener((msg) => {
            if (nativePort) {
                const enrichedMsg = { ...msg, tabId: tabId };
                nativePort.postMessage(enrichedMsg);
            }
        });

        port.onDisconnect.addListener(() => {
            activePortsByTab.delete(tabId);
        });
    }
});

function handleNativeCommand(cmd) {
    if (!cmd || !cmd.tabId) return;
    const port = activePortsByTab.get(cmd.tabId.toString());
    if (port) {
        port.postMessage(cmd);
    }
}
```

### 3.3 `content_script.js`
Save to: `:injection/src/main/assets/extension/content_script.js`
```javascript
// content_script.js: Cross-origin DOM observer, telemetry extractor, and input automaton

(function() {
    let port = null;
    let tabId = null;
    let isGameIframe = false;
    let activeMutationObserver = null;
    let cachedSelectors = null;
    let lastObservedState = {
        phase: "UNKNOWN",
        multiplier: 1.00,
        balance: 0.00,
        history: []
    };

    function initBridge() {
        browser.runtime.sendMessage({ type: "GET_TAB_ID" }).then((response) => {
            if (response && response.tabId) {
                tabId = response.tabId;
                port = browser.runtime.connect({ name: `content_tab_${tabId}` });
                port.onMessage.addListener(onNativeCommand);
                detectEnvironment();
            }
        }).catch(() => {
            setTimeout(initBridge, 1000);
        });
    }

    if (document.readyState === "loading") {
        document.addEventListener("DOMContentLoaded", initBridge);
    } else {
        initBridge();
    }

    function detectEnvironment() {
        const url = window.location.href;
        
        // Query selector patterns for known crash game elements
        const isSpribeAviator = url.includes("spribe") || !!document.querySelector(".aviator-game") || !!document.querySelector("app-bet-controls");
        const isSuperHero = url.includes("superhero") || !!document.querySelector(".superhero-game") || !!document.querySelector(".multiplier-display");
        const isSpaceXY = url.includes("spacexy") || !!document.querySelector(".space-xy");

        if (isSpribeAviator || isSuperHero || isSpaceXY || window.self !== window.top) {
            isGameIframe = true;
            sendEvent({
                type: "IFRAME_DETECTED",
                url: url,
                gameType: isSpribeAviator ? "AVIATOR" : (isSuperHero ? "SUPER_HERO" : "UNKNOWN")
            });
            startTelemetryObserver();
        }
    }

    function sendEvent(data) {
        if (port) {
            port.postMessage({
                timestamp: Date.now(),
                isIframe: isGameIframe,
                url: window.location.href,
                ...data
            });
        }
    }

    function startTelemetryObserver() {
        if (activeMutationObserver) {
            activeMutationObserver.disconnect();
        }

        activeMutationObserver = new MutationObserver(throttle(() => {
            extractTelemetry();
        }, 80)); // 80ms throttle to prevent UI freezing while retaining sub-100ms multiplier capture

        activeMutationObserver.observe(document.body, {
            childList: true,
            subtree: true,
            characterData: true,
            attributes: true,
            attributeFilter: ["class", "disabled"]
        });
    }

    function extractTelemetry() {
        // Fallback standard selector mapping, overridable by OTA selectors
        const sel = cachedSelectors || getDefaultSelectors();
        
        const balanceElem = document.querySelector(sel.balance);
        const multElem = document.querySelector(sel.multiplier);
        const waitingElem = document.querySelector(sel.waitingIndicator);
        const crashedElem = document.querySelector(sel.crashedIndicator);

        let balance = 0.00;
        if (balanceElem) {
            const rawBal = balanceElem.textContent.replace(/[^\d.]/g, "");
            balance = parseFloat(rawBal) || 0.00;
        }

        let multiplier = 1.00;
        if (multElem) {
            const rawMult = multElem.textContent.replace(/[^\d.]/g, "");
            multiplier = parseFloat(rawMult) || 1.00;
        }

        let phase = "WAITING";
        if (crashedElem || document.body.textContent.includes("FLEW AWAY") || document.body.textContent.includes("CRASHED")) {
            phase = "CRASHED";
        } else if (multElem && multiplier > 1.00) {
            phase = "RUNNING";
        } else if (waitingElem || document.body.textContent.includes("POWERING UP") || document.body.textContent.includes("NEXT ROUND")) {
            phase = "WAITING";
        }

        const historyNodes = document.querySelectorAll(sel.historyStrip);
        const history = Array.from(historyNodes).slice(0, 10).map(n => {
            return parseFloat(n.textContent.replace(/[^\d.]/g, "")) || 1.00;
        });

        // Check auto-bet confirmation modal presence
        const oneTapModal = document.querySelector(sel.oneTapModal);
        const confirmBtn = document.querySelector(sel.oneTapConfirmBtn);
        if (oneTapModal && confirmBtn) {
            triggerSyntheticClick(confirmBtn);
            sendEvent({ type: "ONE_TAP_MODAL_AUTO_CONFIRMED" });
        }

        if (phase !== lastObservedState.phase || Math.abs(multiplier - lastObservedState.multiplier) > 0.01 || Math.abs(balance - lastObservedState.balance) > 0.01) {
            lastObservedState = { phase, multiplier, balance, history };
            sendEvent({
                type: "TELEMETRY_UPDATE",
                phase: phase,
                multiplier: multiplier,
                balance: balance,
                history: history
            });
        }
    }

    function onNativeCommand(cmd) {
        if (!cmd || !cmd.action) return;
        const sel = cachedSelectors || getDefaultSelectors();

        try {
            switch (cmd.action) {
                case "APPLY_OTA_SELECTORS":
                    cachedSelectors = cmd.selectors;
                    extractTelemetry();
                    break;

                case "PLACE_BET":
                    executeBetPlacement(cmd.panel, cmd.stake, cmd.autoCashout, sel);
                    break;

                case "CASH_OUT":
                    executeCashout(cmd.panel, sel);
                    break;

                case "SET_AUTO_BET":
                    executeAutoBetConfig(cmd.panel, cmd.enabled, sel);
                    break;
            }
        } catch (err) {
            sendEvent({
                type: "AUTOMATION_ERROR",
                action: cmd.action,
                error: err.message
            });
        }
    }

    function executeBetPlacement(panel, stake, autoCashout, sel) {
        const prefix = panel === 1 ? sel.p1 : sel.p2;
        const inputStake = document.querySelector(prefix.stakeInput);
        const btnBet = document.querySelector(prefix.betBtn);

        if (!inputStake || !btnBet) {
            throw new Error(`Bet elements missing for Panel ${panel}`);
        }

        // 1. Dispatch focus, value, input, and change events
        inputStake.focus();
        inputStake.value = stake.toFixed(2);
        inputStake.dispatchEvent(new Event("input", { bubbles: true }));
        inputStake.dispatchEvent(new Event("change", { bubbles: true }));
        inputStake.blur();

        // 2. Handle Auto-Cashout toggle if requested
        if (autoCashout) {
            const toggle = document.querySelector(prefix.autoCashoutToggle);
            const inputMult = document.querySelector(prefix.autoCashoutInput);
            if (toggle && inputMult) {
                const isChecked = toggle.checked || toggle.getAttribute("aria-checked") === "true" || toggle.classList.contains("active");
                if (!isChecked) {
                    triggerSyntheticClick(toggle);
                }
                inputMult.focus();
                inputMult.value = autoCashout.toFixed(2);
                inputMult.dispatchEvent(new Event("input", { bubbles: true }));
                inputMult.dispatchEvent(new Event("change", { bubbles: true }));
                inputMult.blur();
            }
        }

        // 3. Dispatch natural human-like mouse/pointer click sequence
        setTimeout(() => {
            triggerSyntheticClick(btnBet);
            sendEvent({
                type: "BET_SUBMITTED",
                panel: panel,
                stake: stake,
                autoCashout: autoCashout
            });
        }, Math.floor(Math.random() * 150) + 100); // 100-250ms natural delay
    }

    function executeCashout(panel, sel) {
        const prefix = panel === 1 ? sel.p1 : sel.p2;
        const btnCashout = document.querySelector(prefix.cashoutBtn) || document.querySelector(prefix.betBtn);

        if (!btnCashout) {
            throw new Error(`Cashout button missing for Panel ${panel}`);
        }

        triggerSyntheticClick(btnCashout);
        sendEvent({
            type: "CASHOUT_SUBMITTED",
            panel: panel
        });
    }

    function executeAutoBetConfig(panel, enabled, sel) {
        const prefix = panel === 1 ? sel.p1 : sel.p2;
        const autoBetToggle = document.querySelector(prefix.autoBetToggle);
        if (!autoBetToggle) throw new Error("Auto Bet toggle not found");

        const isChecked = autoBetToggle.checked || autoBetToggle.getAttribute("aria-checked") === "true" || autoBetToggle.classList.contains("active");
        if (isChecked !== enabled) {
            triggerSyntheticClick(autoBetToggle);
        }
        sendEvent({
            type: "AUTO_BET_TOGGLED",
            panel: panel,
            enabled: enabled
        });
    }

    function triggerSyntheticClick(elem) {
        const rect = elem.getBoundingClientRect();
        const clientX = rect.left + (rect.width / 2) + (Math.random() * 4 - 2);
        const clientY = rect.top + (rect.height / 2) + (Math.random() * 4 - 2);

        const events = [
            new PointerEvent("pointerdown", { bubbles: true, cancelable: true, clientX, clientY, isPrimary: true }),
            new MouseEvent("mousedown", { bubbles: true, cancelable: true, clientX, clientY }),
            new PointerEvent("pointerup", { bubbles: true, cancelable: true, clientX, clientY, isPrimary: true }),
            new MouseEvent("mouseup", { bubbles: true, cancelable: true, clientX, clientY }),
            new MouseEvent("click", { bubbles: true, cancelable: true, clientX, clientY })
        ];

        events.forEach(e => elem.dispatchEvent(e));
    }

    function getDefaultSelectors() {
        return {
            balance: ".balance-amount, .user-balance, .wallet-balance, .balance-val",
            multiplier: ".multiplier-text, .multiplier-display, .current-odds, .main-multiplier",
            waitingIndicator: ".waiting-status, .next-round-counter, .countdown, .status-waiting",
            crashedIndicator: ".crashed-status, .flew-away, .multiplier-crashed, .status-crashed",
            historyStrip: ".history-item, .multiplier-badge, .past-multiplier",
            oneTapModal: ".one-tap-dialog, .auto-bet-popup, .modal-confirm",
            oneTapConfirmBtn: ".one-tap-dialog .btn-confirm, .auto-bet-popup .btn-yes, button.confirm",
            p1: {
                stakeInput: ".bet-control-panel-1 .stake-input, #bet-amount-1, .bet-panel:nth-of-type(1) input",
                betBtn: ".bet-control-panel-1 .bet-button, #bet-btn-1, .bet-panel:nth-of-type(1) button.bet",
                cashoutBtn: ".bet-control-panel-1 .cashout-button, #cashout-btn-1, .bet-panel:nth-of-type(1) button.cashout",
                autoCashoutToggle: ".bet-control-panel-1 .auto-cashout-switch, #auto-cashout-1",
                autoCashoutInput: ".bet-control-panel-1 .auto-cashout-input, #cashout-val-1",
                autoBetToggle: ".bet-control-panel-1 .auto-bet-switch, #auto-bet-1"
            },
            p2: {
                stakeInput: ".bet-control-panel-2 .stake-input, #bet-amount-2, .bet-panel:nth-of-type(2) input",
                betBtn: ".bet-control-panel-2 .bet-button, #bet-btn-2, .bet-panel:nth-of-type(2) button.bet",
                cashoutBtn: ".bet-control-panel-2 .cashout-button, #cashout-btn-2, .bet-panel:nth-of-type(2) button.cashout",
                autoCashoutToggle: ".bet-control-panel-2 .auto-cashout-switch, #auto-cashout-2",
                autoCashoutInput: ".bet-control-panel-2 .auto-cashout-input, #cashout-val-2",
                autoBetToggle: ".bet-control-panel-2 .auto-bet-switch, #auto-bet-2"
            }
        };
    }

    function throttle(func, limit) {
        let inThrottle;
        return function() {
            const args = arguments;
            const context = this;
            if (!inThrottle) {
                func.apply(context, args);
                inThrottle = true;
                setTimeout(() => inThrottle = false, limit);
            }
        };
    }
})();
```

---

## 4. Native Messaging Bridge (`:core:browser`)

Handles bidirectional communication between Kotlin (`GeckoRuntime`) and the injected WebExtension.

### 4.1 Native Command & Event Models
```kotlin
package com.terbet.core.model.browser

import kotlinx.serialization.Serializable

@Serializable
sealed class GameEvent {
    abstract val timestamp: Long
    abstract val tabId: String
    abstract val url: String

    @Serializable
    data class IframeDetected(
        override val timestamp: Long,
        override val tabId: String,
        override val url: String,
        val gameType: String
    ) : GameEvent()

    @Serializable
    data class TelemetryUpdate(
        override val timestamp: Long,
        override val tabId: String,
        override val url: String,
        val phase: String,            // 'WAITING', 'RUNNING', 'CRASHED'
        val multiplier: Double,
        val balance: Double,
        val history: List<Double>
    ) : GameEvent()

    @Serializable
    data class BetSubmitted(
        override val timestamp: Long,
        override val tabId: String,
        override val url: String,
        val panel: Int,
        val stake: Double,
        val autoCashout: Double?
    ) : GameEvent()

    @Serializable
    data class CashoutSubmitted(
        override val timestamp: Long,
        override val tabId: String,
        override val url: String,
        val panel: Int
    ) : GameEvent()

    @Serializable
    data class AutoBetToggled(
        override val timestamp: Long,
        override val tabId: String,
        override val url: String,
        val panel: Int,
        val enabled: Boolean
    ) : GameEvent()

    @Serializable
    data class OneTapModalConfirmed(
        override val timestamp: Long,
        override val tabId: String,
        override val url: String
    ) : GameEvent()

    @Serializable
    data class AutomationError(
        override val timestamp: Long,
        override val tabId: String,
        override val url: String,
        val action: String,
        val error: String
    ) : GameEvent()
}

@Serializable
data class GameCommand(
    val action: String,               // 'PLACE_BET', 'CASH_OUT', 'SET_AUTO_BET', 'APPLY_OTA_SELECTORS'
    val tabId: String,
    val panel: Int? = null,
    val stake: Double? = null,
    val autoCashout: Double? = null,
    val enabled: Boolean? = null,
    val selectors: Map<String, String>? = null
)
```

### 4.2 WebExtension Port & Message Delegate
```kotlin
package com.terbet.core.browser.bridge

import com.terbet.core.model.browser.GameEvent
import com.terbet.core.model.browser.GameCommand
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import org.json.JSONObject
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.WebExtension
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GeckoBridgeManager @Inject constructor(
    private val externalScope: CoroutineScope,
    private val json: Json
) : WebExtension.MessageDelegate {

    private val _incomingEvents = MutableSharedFlow<GameEvent>(replay = 0, extraBufferCapacity = 64)
    val incomingEvents: SharedFlow<GameEvent> = _incomingEvents.asSharedFlow()

    private var activePort: WebExtension.Port? = null

    override fun onConnect(port: WebExtension.Port) {
        Timber.i("WebExtension connected native port: %s", port)
        activePort = port
        port.setDelegate(object : WebExtension.Port.Delegate {
            override fun onMessage(message: Any, port: WebExtension.Port) {
                handleIncomingMessage(message)
            }

            override fun onDisconnect(port: WebExtension.Port) {
                Timber.w("WebExtension disconnected native port")
                if (activePort == port) {
                    activePort = null
                }
            }
        })
    }

    private fun handleIncomingMessage(message: Any) {
        val jsonString = when (message) {
            is JSONObject -> message.toString()
            is String -> message
            else -> return
        }

        externalScope.launch {
            try {
                val event = json.decodeFromString<GameEvent>(jsonString)
                _incomingEvents.emit(event)
            } catch (e: Exception) {
                Timber.e(e, "Error decoding incoming WebExtension message: %s", jsonString)
            }
        }
    }

    fun sendCommand(command: GameCommand): Boolean {
        val port = activePort ?: return false
        return try {
            val jsonString = json.encodeToString(GameCommand.serializer(), command)
            port.postMessage(JSONObject(jsonString))
            true
        } catch (e: Exception) {
            Timber.e(e, "Failed to dispatch GameCommand to WebExtension: %s", command)
            false
        }
    }
}
```

---

## 5. GeckoView Integration & Tab Lifecycle Manager (`:core:browser`)

This module initializes the Mozilla GeckoView engine, manages sessions, isolates cookies, and manages tabs in the database.

### 5.1 `GeckoRuntimeProvider`
```kotlin
package com.terbet.core.browser.runtime

import android.content.Context
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.WebExtension
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class GeckoRuntimeProvider @Inject constructor(
    private val context: Context,
    private val bridgeManager: com.terbet.core.browser.bridge.GeckoBridgeManager
) {
    private var runtime: GeckoRuntime? = null
    private var extension: WebExtension? = null

    @Synchronized
    fun getRuntime(): GeckoRuntime {
        runtime?.let { return it }

        Timber.i("Initializing GeckoRuntime...")
        val settings = GeckoRuntimeSettings.Builder()
            .useMultiprocess(true)
            .javaScriptEnabled(true)
            .consoleOutput(true)
            .build()

        val r = GeckoRuntime.create(context, settings)
        runtime = r

        installAutomationExtension(r)
        return r
    }

    private fun installAutomationExtension(r: GeckoRuntime) {
        r.webExtensionController.installBuiltIn("extension/")
            .accept(
                { ext ->
                    Timber.i("TerBet WebExtension installed successfully: %s", ext?.id)
                    extension = ext
                    ext?.setMessageDelegate(bridgeManager, "terbet_bridge")
                },
                { throwable ->
                    Timber.e(throwable, "Failed to install built-in TerBet WebExtension")
                }
            )
    }
}
```

### 5.2 `TabManager`
```kotlin
package com.terbet.core.browser.tab

import com.terbet.core.database.dao.WorkspaceDao
import com.terbet.core.database.entity.BrowserTabEntity
import com.terbet.core.model.browser.GameCommand
import com.terbet.core.browser.bridge.GeckoBridgeManager
import com.terbet.core.browser.runtime.GeckoRuntimeProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import timber.log.Timber
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TabManager @Inject constructor(
    private val workspaceDao: WorkspaceDao,
    private val runtimeProvider: GeckoRuntimeProvider,
    private val bridgeManager: GeckoBridgeManager,
    private val externalScope: CoroutineScope
) {
    private val sessionMap = mutableMapOf<String, GeckoSession>()
    
    private val _activeTabId = MutableStateFlow<String?>(null)
    val activeTabId: StateFlow<String?> = _activeTabId.asStateFlow()

    private val _openTabs = MutableStateFlow<List<BrowserTabEntity>>(emptyList())
    val openTabs: StateFlow<List<BrowserTabEntity>> = _openTabs.asStateFlow()

    init {
        externalScope.launch {
            workspaceDao.observeOpenTabs().collect { entities ->
                _openTabs.value = entities
                val active = entities.firstOrNull { it.isActiveTab == 1 } ?: entities.firstOrNull()
                _activeTabId.value = active?.tabId
            }
        }
    }

    @Synchronized
    fun getOrCreateSession(tabId: String, entity: BrowserTabEntity): GeckoSession {
        sessionMap[tabId]?.let { return it }

        val settings = GeckoSessionSettings.Builder()
            .usePrivateMode(false) // Retain persistent login cookies per provider
            .build()

        val session = GeckoSession(settings)
        session.open(runtimeProvider.getRuntime())
        
        sessionMap[tabId] = session
        session.loadUri(entity.currentUrl)
        
        Timber.i("Created GeckoSession for tab %s: %s", tabId, entity.title)
        return session
    }

    fun openNewTab(providerId: String, gameId: String, title: String, url: String) {
        externalScope.launch {
            val tabId = UUID.randomUUID().toString()
            val entity = BrowserTabEntity(
                tabId = tabId,
                providerId = providerId,
                gameId = gameId,
                title = title,
                currentUrl = url,
                sortOrder = _openTabs.value.size,
                isActiveTab = 1,
                executionMode = "PAPER",
                updatedAt = System.currentTimeMillis()
            )
            workspaceDao.insertTabAndSetExclusiveActive(entity)
            getOrCreateSession(tabId, entity)
        }
    }

    fun selectTab(tabId: String) {
        externalScope.launch {
            workspaceDao.setActiveTab(tabId)
            sessionMap[tabId]?.setActive(true)
            _activeTabId.value = tabId
        }
    }

    fun closeTab(tabId: String) {
        externalScope.launch {
            workspaceDao.deleteTab(tabId)
            sessionMap.remove(tabId)?.apply {
                setActive(false)
                close()
            }
        }
    }

    fun executeAutomation(command: GameCommand): Boolean {
        return bridgeManager.sendCommand(command)
    }
}
```

---

## 6. Feature UI: Multi-Tab Browser & Bot HUD Overlay (`:feature:browser`)

Builds the Jetpack Compose screen incorporating the `AndroidView` for GeckoView and the floating control HUD.

### 6.1 `BrowserViewModel`
```kotlin
package com.terbet.feature.browser

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.terbet.core.browser.tab.TabManager
import com.terbet.core.browser.bridge.GeckoBridgeManager
import com.terbet.core.database.entity.BrowserTabEntity
import com.terbet.core.model.browser.GameEvent
import com.terbet.core.model.browser.GameCommand
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import org.mozilla.geckoview.GeckoSession
import javax.inject.Inject

data class BrowserUiState(
    val tabs: List<BrowserTabEntity> = emptyList(),
    val activeTabId: String? = null,
    val iframeOk: Boolean = false,
    val currentTelemetry: GameEvent.TelemetryUpdate? = null,
    val isRealMoney: Boolean = false,
    val isOledDimmed: Boolean = false,
    val executionStep: Int = 1,
    val maxSteps: Int = 6,
    val currentStake: Double = 200.0,
    val consecutiveCount: Int = 3,
    val currentUrl: String = ""
)

@HiltViewModel
class BrowserViewModel @Inject constructor(
    private val tabManager: TabManager,
    private val bridgeManager: GeckoBridgeManager
) : ViewModel() {

    private val _uiState = MutableStateFlow(BrowserUiState())
    val uiState: StateFlow<BrowserUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            combine(
                tabManager.openTabs,
                tabManager.activeTabId,
                bridgeManager.incomingEvents
            ) { tabs, activeId, event ->
                val activeTab = tabs.firstOrNull { it.tabId == activeId }
                val relevantTelemetry = if (event is GameEvent.TelemetryUpdate && event.tabId == activeId) event else _uiState.value.currentTelemetry
                val iframeDetected = if (event is GameEvent.IframeDetected && event.tabId == activeId) true else _uiState.value.iframeOk
                
                BrowserUiState(
                    tabs = tabs,
                    activeTabId = activeId,
                    iframeOk = iframeDetected,
                    currentTelemetry = relevantTelemetry,
                    isRealMoney = activeTab?.executionMode == "REAL",
                    currentUrl = activeTab?.currentUrl ?: "",
                    executionStep = _uiState.value.executionStep,
                    maxSteps = _uiState.value.maxSteps,
                    currentStake = _uiState.value.currentStake,
                    consecutiveCount = _uiState.value.consecutiveCount
                )
            }.collect {
                _uiState.value = it
            }
        }
    }

    fun getSessionForTab(tabId: String, entity: BrowserTabEntity): GeckoSession {
        return tabManager.getOrCreateSession(tabId, entity)
    }

    fun onTabSelected(tabId: String) {
        tabManager.selectTab(tabId)
    }

    fun onTabClosed(tabId: String) {
        tabManager.closeTab(tabId)
    }

    fun onUrlRefresh() {
        val activeId = _uiState.value.activeTabId ?: return
        val activeTab = _uiState.value.tabs.firstOrNull { it.tabId == activeId } ?: return
        val session = tabManager.getOrCreateSession(activeId, activeTab)
        session.reload()
    }

    fun toggleExecutionMode(isReal: Boolean) {
        val activeId = _uiState.value.activeTabId ?: return
        // In Phase 3, this updates BrowserTabEntity.executionMode in Room
        _uiState.update { it.copy(isRealMoney = isReal) }
    }

    fun toggleOledDimMode() {
        _uiState.update { it.copy(isOledDimmed = !it.isOledDimmed) }
    }

    fun triggerEmergencyStop() {
        val activeId = _uiState.value.activeTabId ?: return
        tabManager.executeAutomation(
            GameCommand(action = "CASH_OUT", tabId = activeId, panel = 1)
        )
        tabManager.executeAutomation(
            GameCommand(action = "CASH_OUT", tabId = activeId, panel = 2)
        )
    }

    fun triggerPause() {
        // Pauses betting state machine
    }
}
```

### 6.2 `BrowserScreen.kt`
```kotlin
package com.terbet.feature.browser.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.hilt.navigation.compose.hiltViewModel
import com.terbet.core.designsystem.theme.*
import com.terbet.feature.browser.BrowserUiState
import com.terbet.feature.browser.BrowserViewModel
import org.mozilla.geckoview.GeckoView

@Composable
fun BrowserScreen(
    viewModel: BrowserViewModel = hiltViewModel(),
    modifier: Modifier = Modifier
) {
    val uiState by viewModel.uiState.collectAsState()

    Box(modifier = modifier.fillMaxSize().background(Color(0xFF0B0F14))) {
        Column(modifier = Modifier.fillMaxSize()) {
            // 1. Browser Tab Strip
            TabStrip(
                tabs = uiState.tabs,
                activeTabId = uiState.activeTabId,
                onTabSelected = { viewModel.onTabSelected(it) },
                onTabClosed = { viewModel.onTabClosed(it) }
            )

            // 2. Address Bar
            AddressBar(
                url = uiState.currentUrl,
                iframeOk = uiState.iframeOk,
                onRefresh = { viewModel.onUrlRefresh() }
            )

            // 3. GeckoView Host Viewport
            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                val activeId = uiState.activeTabId
                val activeTab = uiState.tabs.firstOrNull { it.tabId == activeId }
                
                if (activeId != null && activeTab != null) {
                    val session = viewModel.getSessionForTab(activeId, activeTab)
                    AndroidView(
                        factory = { ctx ->
                            GeckoView(ctx).apply {
                                setSession(session)
                            }
                        },
                        update = { view ->
                            if (view.session != session) {
                                view.setSession(session)
                            }
                        },
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Text("No Active Browser Tabs", color = Color(0xFF94A3B8), fontSize = 16.sp)
                    }
                }
            }

            // 4. Floating Bot Control HUD
            BotControlHud(
                uiState = uiState,
                onToggleReal = { viewModel.toggleExecutionMode(it) },
                onToggleDim = { viewModel.toggleOledDimMode() },
                onPause = { viewModel.triggerPause() },
                onEmergencyStop = { viewModel.triggerEmergencyStop() }
            )
            
            Spacer(modifier = Modifier.height(72.dp)) // Bottom Nav Bar safe area
        }

        // 5. OLED Dim Shield
        if (uiState.isOledDimmed) {
            OledDimShield(
                uiState = uiState,
                onDismiss = { viewModel.toggleOledDimMode() }
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TabStrip(
    tabs: List<com.terbet.core.database.entity.BrowserTabEntity>,
    activeTabId: String?,
    onTabSelected: (String) -> Unit,
    onTabClosed: (String) -> Unit
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth().height(44.dp).background(Color(0xFF080C10)),
        contentPadding = PaddingValues(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        items(tabs, key = { it.tabId }) { tab ->
            val isActive = tab.tabId == activeTabId
            Row(
                modifier = Modifier
                    .padding(end = 6.dp, top = 6.dp)
                    .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
                    .background(if (isActive) Color(0xFF131A22) else Color(0xFF0D1217))
                    .border(
                        width = 1.dp,
                        color = if (isActive) Color(0xFF10B981) else Color.Transparent,
                        shape = RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp)
                    )
                    .combinedClickable(
                        onClick = { onTabSelected(tab.tabId) },
                        onLongClick = { onTabClosed(tab.tabId) }
                    )
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(if (tab.executionMode == "REAL") Color(0xFF10B981) else Color(0xFFF59E0B))
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = tab.title,
                    color = if (isActive) Color.White else Color(0xFF94A3B8),
                    fontSize = 12.sp,
                    fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal
                )
                Spacer(modifier = Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Close",
                    tint = Color(0xFF64748B),
                    modifier = Modifier.size(12.dp).clickable { onTabClosed(tab.tabId) }
                )
            }
        }
    }
}

@Composable
fun AddressBar(
    url: String,
    iframeOk: Boolean,
    onRefresh: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth().height(42.dp).background(Color(0xFF0B0F14)).padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(6.dp)).background(Color(0xFF131A22)).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(imageVector = Icons.Default.Lock, contentDescription = "Secure", tint = Color(0xFF10B981), modifier = Modifier.size(14.dp))
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = url.replace("https://", ""),
                color = Color(0xFF94A3B8),
                fontSize = 12.sp,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )
            if (iframeOk) {
                Box(
                    modifier = Modifier.clip(RoundedCornerShape(4.dp)).background(Color(0x1A10B981)).padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text("IFRAME OK", color = Color(0xFF10B981), fontSize = 9.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Icon(
            imageVector = Icons.Default.Refresh,
            contentDescription = "Refresh",
            tint = Color(0xFF94A3B8),
            modifier = Modifier.size(18.dp).clickable { onRefresh() }
        )
    }
}

@Composable
fun BotControlHud(
    uiState: BrowserUiState,
    onToggleReal: (Boolean) -> Unit,
    onToggleDim: () -> Unit,
    onPause: () -> Unit,
    onEmergencyStop: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
        colors = CardDefaults.cardColors(containerColor = Color(0xFF131A22)),
        border = androidx.compose.foundation.BorderStroke(1.dp, Color(0x3310B981)),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            // Header: Bot HUD Title & Mode Toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(imageVector = Icons.Default.Build, contentDescription = null, tint = Color(0xFF10B981), modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Bot HUD • Triggered Martingale", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
                
                // Real vs Paper Switch
                Row(
                    modifier = Modifier.clip(RoundedCornerShape(16.dp)).background(Color(0xFF0D1217)).padding(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (uiState.isRealMoney) Color(0xFF10B981) else Color.Transparent)
                            .clickable { onToggleReal(true) }
                            .padding(horizontal = 10.dp, vertical = 3.dp)
                    ) {
                        Text("REAL", color = if (uiState.isRealMoney) Color.Black else Color(0xFF64748B), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (!uiState.isRealMoney) Color(0xFF64748B) else Color.Transparent)
                            .clickable { onToggleReal(false) }
                            .padding(horizontal = 10.dp, vertical = 3.dp)
                    ) {
                        Text("PAPER", color = if (!uiState.isRealMoney) Color.White else Color(0xFF64748B), fontSize = 10.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Telemetry Tiles Row
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TelemetryTile(title = "Trigger", value = "${uiState.currentTelemetry?.multiplier ?: 1.00}x", sub = "${uiState.consecutiveCount}/3 <1.50x", modifier = Modifier.weight(1f))
                TelemetryTile(title = "Next Stake", value = "₦${uiState.currentStake.toInt()}", sub = "Multiplier: ${uiState.currentTelemetry?.multiplier ?: 1.00}x", modifier = Modifier.weight(1f))
                TelemetryTile(title = "Step", value = "${uiState.executionStep} / ${uiState.maxSteps}", sub = "Risk: Cap 6", modifier = Modifier.weight(1f))
            }

            Spacer(modifier = Modifier.height(6.dp))

            // Live Checkpoint Status Strip
            Box(
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)).background(Color(0xFF0D1217)).padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(modifier = Modifier.size(6.dp).clip(CircleShape).background(Color(0xFF10B981)))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "12:03 • Entry met -> Arming Panel 1 @ 1.50x",
                        color = Color(0xFF8E9A9F),
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            // Actions: Pause, Dim, EMERGENCY STOP
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = onPause,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1A232E)),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Icon(imageVector = Icons.Default.PlayArrow, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Pause", color = Color.White, fontSize = 12.sp)
                }

                Button(
                    onClick = onToggleDim,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF1A232E)),
                    shape = RoundedCornerShape(8.dp),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    Icon(imageVector = Icons.Default.Star, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("OLED Dim", color = Color.White, fontSize = 12.sp)
                }

                Button(
                    onClick = onEmergencyStop,
                    colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFDC2626)),
                    shape = RoundedCornerShape(8.dp),
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(vertical = 8.dp)
                ) {
                    Icon(imageVector = Icons.Default.Warning, contentDescription = null, tint = Color.White, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("EMERGENCY STOP", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

@Composable
fun TelemetryTile(title: String, value: String, sub: String, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier.clip(RoundedCornerShape(6.dp)).background(Color(0xFF1A232E)).padding(6.dp)
    ) {
        Column {
            Text(title, color = Color(0xFF64748B), fontSize = 9.sp, fontWeight = FontWeight.SemiBold)
            Text(value, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            Text(sub, color = Color(0xFF10B981), fontSize = 9.sp)
        }
    }
}

@Composable
fun OledDimShield(
    uiState: BrowserUiState,
    onDismiss: () -> Unit
) {
    Box(
        modifier = Modifier.fillMaxSize().background(Color.Black).clickable { onDismiss() },
        contentAlignment = Alignment.Center
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("OLED DIM SHIELD ACTIVE", color = Color(0xFF047857), fontSize = 12.sp, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(8.dp))
            Text("₦${uiState.currentTelemetry?.balance?.toInt() ?: 24850} • ${uiState.currentTelemetry?.multiplier ?: 1.00}x", color = Color(0xFF10B981), fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Spacer(modifier = Modifier.height(4.dp))
            Text("12:03 • 2 Bots Running Safely", color = Color(0xFF64748B), fontSize = 11.sp)
            Spacer(modifier = Modifier.height(24.dp))
            Text("Tap anywhere to return", color = Color(0xFF475569), fontSize = 10.sp)
        }
    }
}
```

---

## 7. Phase 2 Verification & Testing

### 7.1 Automated Integration Tests (`androidTest/`)
Create tests verifying IPC message parsing and UI injection reliability.

```kotlin
package com.terbet.core.browser

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.terbet.core.browser.bridge.GeckoBridgeManager
import com.terbet.core.model.browser.GameEvent
import com.terbet.core.model.browser.GameCommand
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mozilla.geckoview.WebExtension

@RunWith(AndroidJUnit4::class)
class GeckoBridgeIntegrationTest {

    private lateinit var bridgeManager: GeckoBridgeManager
    private val testScope = CoroutineScope(Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setup() {
        bridgeManager = GeckoBridgeManager(testScope, json)
    }

    @Test
    fun testIncomingTelemetryDeserialization() = runBlocking {
        val rawMessage = JSONObject("""
            {
                "type": "TELEMETRY_UPDATE",
                "timestamp": 1733880000000,
                "tabId": "test_tab_123",
                "url": "https://football.com/ng/games",
                "phase": "RUNNING",
                "multiplier": 2.47,
                "balance": 24850.50,
                "history": [1.42, 5.11, 1.24]
            }
        """.trimIndent())

        // Simulate incoming message from WebExtension Port
        val testPort = object : WebExtension.Port {
            override fun postMessage(message: Any) {}
            override fun setDelegate(delegate: WebExtension.Port.Delegate?) {}
            override fun disconnect() {}
        }

        bridgeManager.onConnect(testPort)

        val job = launch {
            val event = bridgeManager.incomingEvents.first()
            assertTrue(event is GameEvent.TelemetryUpdate)
            val telemetry = event as GameEvent.TelemetryUpdate
            assertEquals("test_tab_123", telemetry.tabId)
            assertEquals("RUNNING", telemetry.phase)
            assertEquals(2.47, telemetry.multiplier, 0.001)
            assertEquals(24850.50, telemetry.balance, 0.001)
            assertEquals(3, telemetry.history.size)
        }

        // Trigger onMessage
        val bridgeDelegate = bridgeManager as WebExtension.MessageDelegate
        val method = bridgeManager.javaClass.getDeclaredMethod("handleIncomingMessage", Any::class.java)
        method.isAccessible = true
        method.invoke(bridgeManager, rawMessage)

        job.join()
    }

    @Test
    fun testOutgoingCommandSerialization() {
        val command = GameCommand(
            action = "PLACE_BET",
            tabId = "tab_456",
            panel = 1,
            stake = 200.0,
            autoCashout = 1.50
        )

        var lastSentMessage: JSONObject? = null
        val mockPort = object : WebExtension.Port {
            override fun postMessage(message: Any) {
                lastSentMessage = message as JSONObject
            }
            override fun setDelegate(delegate: WebExtension.Port.Delegate?) {}
            override fun disconnect() {}
        }

        bridgeManager.onConnect(mockPort)
        val success = bridgeManager.sendCommand(command)

        assertTrue(success)
        assertNotNull(lastSentMessage)
        assertEquals("PLACE_BET", lastSentMessage?.getString("action"))
        assertEquals("tab_456", lastSentMessage?.getString("tabId"))
        assertEquals(1, lastSentMessage?.getInt("panel"))
        assertEquals(200.0, lastSentMessage?.getDouble("stake"), 0.001)
        assertEquals(1.50, lastSentMessage?.getDouble("autoCashout"), 0.001)
    }
}
```

---

## 8. Phase 2 Task-by-Task Implementation Order

### Task 2.1: GeckoView Dependency & Module Setup (`:core:browser`)
* **Objective:** Configure GeckoView runtime architecture.
* **Actions:**
  - Add `libs.versions.toml` entry for GeckoView.
  - Setup `:core:browser` module, `build.gradle.kts`, and NDK ABI filters (`arm64-v8a`, `armeabi-v7a`, `x86_64`).
  - Implement `GeckoRuntimeProvider` singleton, private-mode control, and JavaScript execution.

### Task 2.2: WebExtension Assets & Injection Framework (`:injection`)
* **Objective:** Bundle and test WebExtension injection.
* **Actions:**
  - Create `:injection/src/main/assets/extension/` directory.
  - Write `manifest.json` with `<all_urls>`, `"all_frames": true`, and `nativeMessaging`.
  - Implement `background.js` native messaging relay.
  - Implement `content_script.js` with `MutationObserver`, iframe detection, and synthetic event triggers.
  - Load WebExtension on startup via `GeckoRuntime.getWebExtensionController().installBuiltIn()`.

### Task 2.3: Native Messaging Bridge (`:core:browser/bridge`)
* **Objective:** Implement bidirectional Kotlin ↔ JS communication.
* **Actions:**
  - Create `GameEvent` and `GameCommand` Kotlin models with `kotlinx.serialization`.
  - Implement `GeckoBridgeManager` extending `WebExtension.MessageDelegate`.
  - Implement `TabManager` maintaining open GeckoSessions and background keep-alive.
  - Test bridge deserialization and event dispatching.

### Task 2.4: DOM Mutation & Automation Logic (`content_script.js`)
* **Objective:** Implement DOM observers and event synthesis.
* **Actions:**
  - Implement throttled `MutationObserver` (80ms) for multiplier, phase, history, and balance.
  - Write synthetic input/click logic (`PointerEvent` + `MouseEvent` + `TouchEvent`).
  - Add "One-Tap Bet" modal auto-dismiss handler.

### Task 2.5: Browser Viewport & Floating Bot HUD UI (`:feature:browser`)
* **Objective:** Render multi-tab GeckoView with the Bot HUD overlay.
* **Actions:**
  - Build `BrowserScreen` with tab bar, address bar + `IFRAME OK` badge, and GeckoView `AndroidView`.
  - Build collapsible `BotControlHud` overlay (telemetry tiles, REAL/PAPER switch, emergency stop, OLED dim).
  - Connect `BrowserViewModel` to `TabManager` and `GeckoBridgeManager`.

---

## 9. Phase 2 Definition of Done

- [ ] GeckoView initializes without errors across `arm64-v8a` and `x86_64` targets.
- [ ] Built-in WebExtension installs and establishes its native messaging port.
- [ ] Content script executes in top-level and cross-origin iframes (`"all_frames": true`).
- [ ] The `IFRAME OK` indicator appears when a crash game iframe is detected.
- [ ] Telemetry events stream in real-time under 100ms latency.
- [ ] Multi-tab switching preserves page state and updates the active session.
- [ ] Command execution triggers realistic synthetic clicks on bet controls.
- [ ] The floating Bot HUD displays current telemetry and emergency stop functionality.
- [ ] Automated tests verify IPC serialization and event flow.