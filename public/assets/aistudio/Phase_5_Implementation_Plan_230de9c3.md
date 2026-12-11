# Phase 5 Implementation Plan: OTA Selectors, System Hardening, LLM Proxy & Production Release (TerBet)

> **Document Purpose:** Final production engineering specification for **TerBet** (`com.terbet.app`). This phase hardens the app for real-world 24/7 operation on Nigerian Android devices, implements **OTA JSON Site Selectors** (hot-patching broken sportsbook DOM classes without rebuilding the APK), adds **DOM Drift Self-Tests & Tab Heartbeat Watchdogs**, wires the **LLM AI Agent Orchestrator + Hard Risk Validator Sandbox**, and configures **Self-Hosted APK Updates, R8/ProGuard Rules, and Signed Release Builds**.

---

## 1. Phase 5 Architecture & Hardening Overview

```text
+----------------------------------------------------------------------------------------------------------+
|                              SHARED WEB HOSTING (/terbet-api/v1/)                                        |
|  [GET /selectors/latest]     [GET /app/version]     [POST /logs/exception]     [POST /ai/decide]         |
|   Signed SHA-256 JSON         APK Update Check       DOM-Break Telemetry        LLM Proxy (API Key Safe) |
+--------------|------------------------|-----------------------|---------------------------|--------------+
               |                        |                       |                           |
               v                        v                       ^                           v
+----------------------------------------------------------------------------------------------------------+
|                                   TERBET ANDROID APP (:app)                                              |
|                                                                                                          |
|  +---------------------------+   +---------------------------+   +------------------------------------+  |
|  | OtaSelectorRepository     |   | TabHeartbeatWatchdog      |   | AutopilotOrchestrator              |  |
|  | - Verifies SHA-256 hash   |   | - Detects frozen tabs >15s|   | - RuleBasedOrchestrator (v1)       |  |
|  | - Caches in Room DB       |   | - Auto-reloads & verifies |   | - LlmOrchestrator (v2 API Ready)   |  |
|  | - Pushes to content_script|   | - Network drop reconnect  |   | - HardRiskValidator (Non-Bypass)   |  |
|  +-------------|-------------+   +-------------|-------------+   +-----------------|------------------+  |
|                |                               |                                   |                     |
|                v                               v                                   v                     |
|  +----------------------------------------------------------------------------------------------------+  |
|  | DOM Selector Self-Test & Anti-Detection Layer (:adapter + :injection/content_script.js)            |  |
|  |   - 2-second pre-arm DOM health check (balance, stake, cashout, bet button, history strip)         |  |
|  |   - Gaussian humanization delays (250–900ms), pointer jitter, natural session cooldown breaks      |  |
|  +----------------------------------------------------------------------------------------------------+  |
+----------------------------------------------------------------------------------------------------------+
```

---

## 2. OTA Site Selector Engine & DOM Self-Test (`:adapter`)

Betting sites frequently rename CSS classes or update game wrappers. OTA Selectors let you fix Football.com, SportyBet, or Bet9ja in 30 seconds by updating one row in your shared hosting MySQL `ota_selectors` table.

### 2.1 Canonical OTA Selector JSON Schema (`selectors_v2.4.json`)
```json
{
  "config_version": "v2.4",
  "providers": {
    "FOOTBALL_COM": {
      "SUPER_HERO": {
        "balance": ".balance-amount, .wallet-balance",
        "multiplier": ".multiplier-display, .current-odds",
        "waitingIndicator": ".waiting-status, .powering-up",
        "crashedIndicator": ".flew-away, .multiplier-crashed",
        "historyStrip": ".history-item, .multiplier-badge",
        "oneTapModal": ".one-tap-dialog, .auto-bet-popup",
        "oneTapConfirmBtn": ".one-tap-dialog .btn-yes, button.confirm",
        "p1": {
          "stakeInput": ".bet-panel:nth-of-type(1) input.stake",
          "betBtn": ".bet-panel:nth-of-type(1) button.bet-btn",
          "cashoutBtn": ".bet-panel:nth-of-type(1) button.cashout-btn",
          "autoCashoutToggle": ".bet-panel:nth-of-type(1) .auto-cashout-switch",
          "autoCashoutInput": ".bet-panel:nth-of-type(1) .auto-cashout-input",
          "autoBetToggle": ".bet-panel:nth-of-type(1) .auto-bet-switch"
        },
        "p2": {
          "stakeInput": ".bet-panel:nth-of-type(2) input.stake",
          "betBtn": ".bet-panel:nth-of-type(2) button.bet-btn",
          "cashoutBtn": ".bet-panel:nth-of-type(2) button.cashout-btn",
          "autoCashoutToggle": ".bet-panel:nth-of-type(2) .auto-cashout-switch",
          "autoCashoutInput": ".bet-panel:nth-of-type(2) .auto-cashout-input",
          "autoBetToggle": ".bet-panel:nth-of-type(2) .auto-bet-switch"
        }
      }
    }
  }
}
```

### 2.2 SHA-256 Integrity Verification (`OtaSelectorRepository.kt`)
* On sync, `CloudSyncWorker` fetches `GET /terbet-api/v1/selectors/latest?current_version=...`.
* Before saving to `ota_selector_cache`, compute `MessageDigest.getInstance("SHA-256")` over `payload_json` bytes and verify constant-time equality against the server's `sha256` field.
* Immediately after `GameEvent.IframeDetected` fires for a tab, `TabManager` looks up the active selector block for `(providerId, gameId)` and dispatches `GameCommand(action = "APPLY_OTA_SELECTORS", tabId = tabId, selectors = ...)`.

### 2.3 Pre-Arm DOM Self-Test & Drift Reporting
* Add a `RUN_DOM_SELF_TEST` command in `content_script.js` that checks `document.querySelector(...)` for all required nodes (`balance`, `multiplier`, `p1.stakeInput`, `p1.betBtn`, `historyStrip`) and returns `DOM_SELF_TEST_RESULT(passed: Boolean, missingKeys: List<String>)`.
* **Hard Rule:** Before arming any tab in `REAL` mode, `StrategyEngineManager` runs `RUN_DOM_SELF_TEST`.
  * If `passed == false`, the bot **refuses to arm**, vibrates/alerts the user with the exact missing selector name, and enqueues an asynchronous `POST /terbet-api/v1/logs/exception` (`error_type = "DOM_BREAK"`) so you know immediately which sportsbook changed its UI.

---

## 3. System Hardening & Anti-Detection Layer

### 3.1 Tab Heartbeat Watchdog (`TabHeartbeatWatchdog.kt`)
* Tracks `lastTelemetryTimestampMs` per active tab.
* If an armed tab stops emitting `TelemetryUpdate` events for **> 15 seconds** (e.g., WebSocket stall, memory pressure, or sportsbook session timeout):
  1. Immediately pauses new bet entries on that tab.
  2. Checks `ConnectivityManager` for active internet. If offline, waits for `onAvailable()` callback.
  3. Reloads the `GeckoSession`, waits for `IframeDetected`, and runs `CrashRecoveryReconciler.reconcileTabOnLoad()` before resuming.

### 3.2 Humanization & Natural Timing (`content_script.js`)
* Replace fixed `setTimeout` delays with a **Gaussian-like random delay** (`250ms–850ms`) between setting stake, toggling Auto-Cashout, and clicking the Bet button.
* Add slight coordinate jitter (`±3px`) inside button bounding boxes on synthetic `PointerEvent` / `MouseEvent` sequences.
* Optional **Natural Break Rule** (editable in Autopilot Settings): Pause for `2–4 minutes` after every `30` played rounds to avoid robotic 24-hour continuous click signatures.

### 3.3 Self-Hosted In-App APK Updater (`AppUpdateManager.kt`)
* Calls `GET /terbet-api/v1/app/version?current_code=<BuildConfig.VERSION_CODE>` once every 24 hours.
* If `has_update == true`, displays a non-intrusive banner on the Dashboard (or blocking modal if `is_mandatory == true`).
* Downloads the `.apk` to `context.externalCacheDir`, verifies its **SHA-256 checksum** against `apk_sha256` from the server, and launches Android's package installer via `FileProvider` (`ACTION_INSTALL_PACKAGE` / `ACTION_VIEW` with `application/vnd.android.package-archive`).

---

## 4. LLM AI Agent Orchestrator & Hard Risk Validator (`:strategy/autopilot`)

Wires the **Autopilot & System** screen's `Rule-Based` vs. `LLM AI Agent` switcher so AI decision-making is safe, structured, and impossible to abuse.

### 4.1 `DecisionProvider` Interface & `HardRiskValidator`
```kotlin
package com.terbet.strategy.autopilot

import kotlinx.serialization.Serializable
import java.math.BigDecimal

@Serializable
data class AutopilotSnapshot(
    val dailyTargetNgn: Double,
    val dailyCurrentNgn: Double,
    val globalStopLossNgn: Double,
    val activeTabId: String,
    val openGames: List<GameMarketSummary>
)

@Serializable
data class GameMarketSummary(
    val tabId: String,
    val providerId: String,
    val gameId: String,
    val recentMultipliers: List<Double>, // Last 30 rounds
    val splitRemainingNgn: Double,
    val currentStep: Int,
    val isRunning: Boolean
)

@Serializable
data class AutopilotAction(
    val command: String, // "KEEP_CURRENT", "SWITCH_TAB", "PAUSE_GAME", "RESUME_GAME"
    val targetTabId: String? = null,
    val reason: String
)

interface DecisionProvider {
    suspend fun decide(snapshot: AutopilotSnapshot): AutopilotAction
}
```

### 4.2 Non-Negotiable `HardRiskValidator`
Every `AutopilotAction` returned by `LlmOrchestrator` (via `POST /terbet-api/v1/ai/decide`) MUST pass through `HardRiskValidator` in Kotlin:
* **Rule 1:** The LLM **cannot** modify `baseStake`, `maxSteps`, `lossMultiplier`, or `globalDailyStopLoss`. It can only emit high-level portfolio actions (`SWITCH_TAB`, `PAUSE_GAME`, `RESUME_GAME`, `KEEP_CURRENT`).
* **Rule 2:** Never allows `SWITCH_TAB` while an `in_flight_bet_journal` row is `PENDING` or while a tab is mid-Martingale recovery (`currentStep > 1`).
* **Rule 3:** If the LLM proxy times out (> 5s) or returns malformed JSON, silently falls back to `RuleBasedOrchestrator` and logs the fallback without interrupting active games.

### 4.3 Shared Hosting LLM Proxy (`/server/public/v1/ai_decide.php`)
* Accepts `AutopilotSnapshot` JSON from authenticated Android devices.
* Attaches your server-side Gemini/OpenAI API key from `/server/config/env.php` (key is **never** inside the APK).
* Enforces a strict daily per-device request cap (e.g., max 200 AI calls/day) via `api_rate_limits` and returns a validated `AutopilotAction` JSON object.

---

## 5. Production Release, ProGuard/R8 & Multi-Device QA

### 5.1 Required ProGuard / R8 Keep Rules (`app/proguard-rules.pro`)
```proguard
# Mozilla GeckoView
-keep class org.mozilla.geckoview.** { *; }
-keep class org.mozilla.gecko.** { *; }

# SQLCipher Native JNI
-keep class net.zetetic.database.** { *; }
-keep class net.zetetic.database.sqlcipher.** { *; }

# Kotlinx Serialization
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.terbet.**$$serializer { *; }
-keepclassmembers class com.terbet.** { *** Companion; }
-keepclasseswithmembers class com.terbet.** { kotlinx.serialization.KSerializer serializer(...); }
```

### 5.2 Signed Release Build Configuration (`app/build.gradle.kts`)
* Configure `signingConfigs.create("release")` reading `TERBET_KEYSTORE_PATH`, `TERBET_KEYSTORE_PASSWORD`, `TERBET_KEY_ALIAS`, and `TERBET_KEY_PASSWORD` from `local.properties` / environment variables (never commit `.jks` or passwords to Git).
* Enable `isMinifyEnabled = true` and `isShrinkResources = true` for `release` builds.
* Generate ABI-split APKs (`arm64-v8a` primary for modern Android phones, `armeabi-v7a` for older devices) to keep the GeckoView APK download size lean.

### 5.3 Multi-Device QA & Stress Test Matrix
Before shipping v1.0.0, run a 4-hour soak test in `PAPER` mode across at least 3 OEM skins:
1. **Tecno / Infinix (HiOS / XOS):** Verify Foreground Service + OLED Dim Mode survive 4 hours with screen locked/dimmed after completing the in-app OEM Battery Wizard.
2. **Xiaomi / Redmi (MIUI / HyperOS):** Verify Autostart + No Restrictions prevent OS kill and `ServiceWatchdogWorker` triggers cleanly if manually force-stopped.
3. **Samsung (OneUI):** Verify BiometricPrompt Class 3 fingerprint + `FLAG_SECURE` Recents blur + GeckoView multi-tab switching without memory OOM.

---

## 6. Final Production Definition of Done (v1.0.0 Ship Gate)

- [ ] OTA Selector JSON updates from `/terbet-api/v1/selectors/latest` verify SHA-256 and hot-patch `content_script.js` without reinstalling the APK.
- [ ] Pre-arm DOM Self-Test blocks `REAL` betting on broken selectors and reports `DOM_BREAK` to MySQL `system_exceptions`.
- [ ] `TabHeartbeatWatchdog` recovers frozen GeckoView tabs (> 15s stall) and reconciles pending bets cleanly.
- [ ] `LlmOrchestrator` connects to `/terbet-api/v1/ai/decide` behind `HardRiskValidator`, with instant fallback to `RuleBasedOrchestrator` on timeout.
- [ ] In-app APK updater downloads, verifies SHA-256, and launches the Android installer cleanly.
- [ ] R8-minified signed `release` APK (`arm64-v8a`) installs cleanly, passes all Unit + Instrumentation tests, and completes a 4-hour `PAPER` soak test with zero crashes or memory leaks.