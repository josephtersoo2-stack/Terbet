# Phase 6D Implementation Plan: Android SaaS Auth, Ably Real-Time Client, Hybrid Vision Navigator & AI Agent UI (TerBet)

> **AGENT EXECUTION HEADER (READ FIRST — MANDATORY):**
> * **Strict Scope Boundary:** In this sub-phase, you are **ONLY** permitted to create and edit files inside the Android project (`app/`, `core/`, `strategy/`, `feature/`, `injection/`, `gradle/`). **DO NOT** modify `server/` (Django), `web/` (React), or `.cpanel.yml`.
> * **Authoritative Contract:** Every Retrofit endpoint path, request body, and JSON field MUST strictly match `docs/openapi.json` generated at the end of Phase 6C against `https://api.tersoo.name.ng/terbet-api/v1/`.
> * **Prerequisite:** Phases 1–5 (Android foundation, GeckoView + WebExtension, Strategy Engine, Targets, Hardening) and Phases 6A–6C (`api.tersoo.name.ng`, `admin.tersoo.name.ng`, Ably relay, `pydantic-ai` Agent Harness) are complete.
> * **Financial & Safety Invariants:** Preserve `BigDecimal` (`MoneyMath`) for all currency/odds math, keep all bot execution 100% local on Android, NEVER stream 80ms multiplier ticks to Django/Ably, and ALWAYS pass every backend AI action through `LocalHardRiskValidator` before executing.
> * **Hard STOP Gate:** Complete all tasks in Section 8, pass every unit test and build command in Section 9, and **STOP** to report results for full end-to-end device QA.

---

## 1. Phase 6D Android Architecture & Upgrade Map

```text
+----------------------------------------------------------------------------------------------------------+
|                                   TERBET ANDROID APP (com.terbet.app)                                    |
|                                                                                                          |
|  +---------------------------+   +---------------------------+   +------------------------------------+  |
|  | :feature:auth             |   | :feature:agent            |   | :feature:browser (Upgraded)        |  |
|  | - LoginScreen (Email/Pass)|   | - AgentChatScreen         |   | - 1 Active + 3 Passive Scout Tabs  |  |
|  | - Subscription/Quota Pill |   | - Goal Prompt ("₦10k/3d") |   | - Vision Capture & Tap Overlay     |  |
|  | - Device-Limit Lock View  |   | - Co-Pilot Approve Cards  |   | - Live Agent Steering Banner       |  |
|  +-------------|-------------+   +-------------|-------------+   +-----------------|------------------+  |
|                |                               |                                   |                     |
|                v                               v                                   v                     |
|  +---------------------------+   +---------------------------+   +------------------------------------+  |
|  | :core:network + :security |   | :strategy (Upgraded)      |   | :core:browser/vision               |  |
|  | - Keystore TokenVault     |   | - GameTemperatureScorer   |   | - GeckoFrameCapturer (<=400KB JPG) |  |
|  | - Single-Flight JWT Auto  |   |   (Zero-Token Local Math) |   | - VisionActionExecutor (0..1000)   |  |
|  |   Refresh Authenticator   |   | - AgentDecisionScheduler  |   | - DomFingerprintCache (Room DB)    |  |
|  | - 24h Offline Grace Guard |   | - LocalHardRiskValidator  |   |   (Learns $0 <50ms lobby taps)     |  |
|  +-------------|-------------+   +-------------|-------------+   +-----------------|------------------+  |
|                |                               |                                   |                     |
|                +-------------------------------+-----------------------------------+                     |
|                                                |                                                         |
|                                                v                                                         |
|  +----------------------------------------------------------------------------------------------------+  |
|  | :core:realtime (Ably Android Client + RemoteCommandExecutor)                                       |  |
|  | - Subscribes to device:<uuid>:commands & user:<id>:events via POST /realtime/token/                |  |
|  | - Publishes discrete state events + 10s heartbeats (NO 80ms tick streaming)                        |  |
|  | - Executes REMOTE_PAUSE, REMOTE_EMERGENCY_STOP, PUSH_OTA_SELECTOR, FORCE_LOGOUT                    |  |
|  +----------------------------------------------------------------------------------------------------+  |
+------------------------------------------------|---------------------------------------------------------+
                                                 | HTTPS + WSS
                                                 v
                       Django 5.2 API (api.tersoo.name.ng) <--> Ably <--> React Admin (admin.tersoo.name.ng)
```

---

## 2. Dependencies & Build Configuration

### 2.1 Add to `gradle/libs.versions.toml`
```toml
[versions]
ably = "1.2.47"
securityCrypto = "1.1.0-alpha06"

[libraries]
ably-android = { group = "io.ably", name = "ably-android", version.ref = "ably" }
androidx-security-crypto = { group = "androidx.security", name = "security-crypto", version.ref = "securityCrypto" }
```

### 2.2 `BuildConfig` Constants (`:core:network/build.gradle.kts`)
Configure `API_BASE_URL` and `PROVISIONING_KEY` from `local.properties` / Gradle properties (never hardcode production secrets in source):
```kotlin
buildConfigField("String", "API_BASE_URL", "\"https://api.tersoo.name.ng/terbet-api/v1/\"")
buildConfigField("String", "PROVISIONING_KEY", "\"${project.findProperty("TERBET_PROVISIONING_KEY") ?: ""}\"")
```

---

## 3. Multi-User JWT Auth, Single-Flight Refresh & Offline Entitlement Guard

### 3.1 Keystore Token Vault (`:core:security/TokenVault.kt`)
* Backed by Android Keystore (`MasterKey.KeyScheme.AES256_GCM`) via `EncryptedSharedPreferences` (`terbet_auth_vault`).
* Stores:
  * `access_token` (15-min JWT)
  * `refresh_token` (30-day rotating JWT)
  * `offline_entitlement_token` (24h HMAC-signed JSON payload)
  * `user_id`, `user_email`, `subscription_status`, `subscription_expires_at_ms`
  * `device_uuid` (generated once via `UUID.randomUUID()` and persisted across updates)
* Exposes `authState: StateFlow<AuthState>` (`Authenticated`, `Unauthenticated`, `DeviceLimitBlocked`, `SubscriptionExpired`).

### 3.2 OkHttp Auth Interceptor & Single-Flight Refresh (`:core:network/auth/TokenRefreshAuthenticator.kt`)
```kotlin
package com.terbet.core.network.auth

import com.terbet.core.security.TokenVault
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Authenticator
import okhttp3.Request
import okhttp3.Response
import okhttp3.Route
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TokenRefreshAuthenticator @Inject constructor(
    private val tokenVault: TokenVault,
    private val refreshApi: AuthRefreshApi
) : Authenticator {

    private val refreshMutex = Mutex()

    override fun authenticate(route: Route?, response: Response): Request? {
        // Prevent infinite retry loops
        if (responseCount(response) >= 2) {
            tokenVault.clearSession()
            return null
        }

        val failedToken = response.request.header("Authorization")?.removePrefix("Bearer ")
        return runBlocking {
            refreshMutex.withLock {
                // Another coroutine already refreshed the token while we waited
                val latestAccess = tokenVault.getAccessToken()
                if (!latestAccess.isNullOrBlank() && latestAccess != failedToken) {
                    return@withLock response.request.newBuilder()
                        .header("Authorization", "Bearer $latestAccess")
                        .build()
                }

                val currentRefresh = tokenVault.getRefreshToken() ?: run {
                    tokenVault.clearSession()
                    return@withLock null
                }

                val refreshResult = runCatching {
                    refreshApi.refreshToken(RefreshRequest(refresh = currentRefresh))
                }.getOrNull()

                if (refreshResult == null || !refreshResult.isSuccessful || refreshResult.body() == null) {
                    tokenVault.clearSession()
                    return@withLock null
                }

                val body = refreshResult.body()!!
                tokenVault.saveTokens(
                    accessToken = body.access,
                    refreshToken = body.refresh ?: currentRefresh,
                    offlineEntitlementToken = body.offlineEntitlementToken
                )

                response.request.newBuilder()
                    .header("Authorization", "Bearer ${body.access}")
                    .build()
            }
        }
    }

    private fun responseCount(response: Response): Int {
        var count = 1
        var prior = response.priorResponse
        while (prior != null) {
            count++
            prior = prior.priorResponse
        }
        return count
    }
}
```

### 3.3 24-Hour Offline Grace Entitlement Guard (`:core:security/EntitlementGuard.kt`)
* Before arming any bot (`REAL` or `PAPER`) in `StrategyEngineManager`:
  1. Checks `tokenVault.isWithinOfflineGraceWindow(System.currentTimeMillis())`.
  2. If the user's `subscription_status` is `ACTIVE` or `GRACE_PERIOD` AND the cached 24h entitlement expiry has not elapsed: **ALLOW**.
  3. If expired or `SUSPENDED`: **BLOCK** arming, display a clear Subscription Renewal banner on the Dashboard, and still allow read-only access to Bet Ledger, CSV Export, and Settings.

### 3.4 Login Screen & Navigation Gate (`:feature:auth/LoginScreen.kt`)
* **Navigation Flow:** App Startup → Check `TokenVault`:
  * If `Unauthenticated`: show `LoginScreen` (TerBet `TB` emerald emblem, Email/Username, Password, "Sign In", device-binding notice).
  * If `Authenticated`: show existing Phase 1 **Local Biometric / PIN Lock Screen** (fast local unlock on top of JWT session).
* Handle HTTP `403` with `code == "DEVICE_LIMIT_REACHED"` gracefully with a clean message: *"This subscription is already bound to another Android device. Contact admin to reset your device binding."*
* Add a compact **Subscription & AI Quota Pill** to the Dashboard header (e.g., `PRO • 24d left • AI 18/100`).

---

## 4. Real-Time Ably Android Client & 2-Way Remote Command Executor (`:core:realtime`)

### 4.1 `TerBetRealtimeManager.kt`
Manages the Ably WebSocket lifecycle cleanly alongside `BotEngineService`:

```kotlin
package com.terbet.core.realtime

import com.terbet.core.network.BuildConfig
import com.terbet.core.security.TokenVault
import io.ably.lib.realtime.AblyRealtime
import io.ably.lib.realtime.Channel
import io.ably.lib.realtime.ConnectionState
import io.ably.lib.rest.Auth
import io.ably.lib.types.ClientOptions
import io.ably.lib.types.Param
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import timber.log.Timber
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TerBetRealtimeManager @Inject constructor(
    private val tokenVault: TokenVault,
    private val realtimeApi: RealtimeApi,
    private val remoteCommandExecutor: RemoteCommandExecutor,
    private val json: Json,
    private val externalScope: CoroutineScope
) {
    private var ably: AblyRealtime? = null
    private var heartbeatJob: Job? = null

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    fun connectIfAuthenticated() {
        val accessToken = tokenVault.getAccessToken() ?: return
        val deviceUuid = tokenVault.getOrCreateDeviceUuid()
        val userId = tokenVault.getUserId() ?: return

        if (ably != null) return

        val options = ClientOptions().apply {
            authUrl = "${BuildConfig.API_BASE_URL}realtime/token/"
            authMethod = "POST"
            authHeaders = arrayOf(
                Param("Authorization", "Bearer $accessToken"),
                Param("X-Device-UUID", deviceUuid)
            )
            autoConnect = true
        }

        val client = AblyRealtime(options)
        ably = client

        client.connection.on { stateChange ->
            _isConnected.value = (stateChange.current == ConnectionState.connected)
            Timber.i("Ably connection state: %s", stateChange.current)
        }

        // 1. Subscribe to 2-way Admin Remote Commands
        val cmdChannel: Channel = client.channels.get("device:$deviceUuid:commands")
        cmdChannel.subscribe { msg ->
            externalScope.launch {
                remoteCommandExecutor.handleIncomingCommand(
                    commandName = msg.name,
                    payloadJson = msg.data?.toString() ?: "{}"
                )
            }
        }

        // 2. Enter Presence on admin:fleet so React Admin shows live online dot
        val fleetChannel: Channel = client.channels.get("admin:fleet")
        fleetChannel.presence.enter("{\"user_id\":$userId,\"device_uuid\":\"$deviceUuid\"}", null)

        // 3. Subscribe to user:<id>:events for backend AI decision updates
        val userChannel: Channel = client.channels.get("user:$userId:events")
        userChannel.subscribe { msg ->
            Timber.d("User real-time event [%s]: %s", msg.name, msg.data)
        }
    }

    /**
     * Starts lightweight 10-second heartbeat sync (NEVER streams 80ms multiplier ticks).
     */
    fun startHeartbeatLoop(snapshotProvider: suspend () -> HeartbeatPayload?) {
        heartbeatJob?.cancel()
        heartbeatJob = externalScope.launch {
            while (isActive) {
                runCatching {
                    snapshotProvider()?.let { payload ->
                        realtimeApi.sendHeartbeat(payload)
                    }
                }.onFailure { Timber.w(it, "Heartbeat upload skipped (offline/transient)") }
                delay(10_000L)
            }
        }
    }

    suspend fun emitDiscreteStateEvent(eventType: String, details: Map<String, String>) {
        runCatching {
            realtimeApi.sendEvent(
                DiscreteStateEventRequest(
                    deviceUuid = tokenVault.getOrCreateDeviceUuid(),
                    eventType = eventType,
                    details = details
                )
            )
        }.onFailure { Timber.w(it, "Failed to emit discrete event: %s", eventType) }
    }

    fun disconnect() {
        heartbeatJob?.cancel()
        heartbeatJob = null
        ably?.close()
        ably = null
        _isConnected.value = false
    }
}
```

### 4.2 `RemoteCommandExecutor.kt`
Executes live 2-way commands pushed from the React Admin Dashboard (`admin.tersoo.name.ng`):
* **`REMOTE_PAUSE`:** Calls `strategyEngineManager.pauseAllTabs("Paused remotely by Admin")`.
* **`REMOTE_EMERGENCY_STOP`:** Dispatches `CASH_OUT` to Panels 1 & 2 across every open GeckoView tab, disarms all bots in Room, and fires a high-priority local notification.
* **`PUSH_OTA_SELECTOR`:** Immediately invokes `otaSelectorRepository.fetchAndApplyLatest(force = true)` and pushes updated CSS selectors to all active `content_script.js` iframes.
* **`FORCE_LOGOUT`:** Disarms all bots, disconnects Ably, calls `tokenVault.clearSession()`, and triggers navigation back to `LoginScreen`.

---

## 5. Hybrid Vision + DOM Fingerprint Navigator (`:core:browser/vision` & `:injection`)

Solves sportsbook lobbies without direct game URLs (e.g., **Football.com → Super Hero**) while keeping Vision API spend near `$0` on repeat launches.

### 5.1 Room Table for Learned DOM Fingerprints (`:core:database`)
Add `DomLobbyFingerprintEntity` (increment `TerBetDatabase` version with a clean `Migration`):
```kotlin
@Entity(
    tableName = "dom_lobby_fingerprints",
    primaryKeys = ["providerId", "gameId"]
)
data class DomLobbyFingerprintEntity(
    val providerId: String,          // e.g., "FOOTBALL_COM"
    val gameId: String,              // e.g., "SUPER_HERO"
    val cssSelector: String,         // Learned via document.elementFromPoint(x, y)
    val textMatch: String,           // e.g., "Super Hero"
    val lastNormX: Int,              // 0..1000 fallback coordinate
    val lastNormY: Int,
    val successCount: Int = 1,
    val updatedAt: Long
)
```

### 5.2 WebExtension Extensions (`:injection/src/main/assets/extension/content_script.js`)
Add three handlers inside `onNativeCommand(cmd)`:
1. **`TAP_LEARNED_FINGERPRINT`:** Searches `document.querySelector(cmd.cssSelector)` (or visible element matching `cmd.textMatch`), scrolls into view, triggers `triggerSyntheticClick(el)`, and replies `FINGERPRINT_TAP_RESULT(found: true/false)`.
2. **`VISION_POINT_ACTION`:** Converts normalized `(x_norm, y_norm)` to viewport pixels (`px = (x_norm / 1000) * window.innerWidth`, `py = (y_norm / 1000) * window.innerHeight`):
   * If `action == "TAP"`: captures `const el = document.elementFromPoint(px, py)`, computes a stable CSS selector + text label, dispatches synthetic pointer/click events at `(px, py)`, and emits `VISION_FINGERPRINT_CAPTURED(selector, text, x_norm, y_norm)` back to Kotlin so it can be cached in Room!
   * If `action == "SCROLL"`: calls `window.scrollBy({ top: direction === "DOWN" ? 420 : -420, behavior: "smooth" })`.
   * If `action == "TYPE"`: focuses `document.elementFromPoint(px, py)` and dispatches `input` + `change` events.

### 5.3 `HybridLobbyNavigator.kt` (`:core:browser/vision/`)
Implements the 3-step launch loop (max 6 Vision steps per launch to prevent runaway API loops):
1. **Step 1 (Zero-Cost Local Cache):** Look up `(providerId, gameId)` in `DomLobbyFingerprintDao`. If present, send `TAP_LEARNED_FINGERPRINT` and wait up to `6 seconds` for `GameEvent.IframeDetected`. If detected → **DONE (`$0` cost)**.
2. **Step 2 (Vision Escalation):** Capture GeckoView frame via `GeckoDisplay.capturePixels()`, resize to max width `720px`, compress to JPEG (`quality = 65`, verify `bytes.size <= 400_000`), and `POST /terbet-api/v1/agent/vision/` with `target_game`, `provider_id`, and `step_index`.
3. **Step 3 (Execute & Learn):**
   * `GAME_READY`: Stop loop and mark tab ready.
   * `TAP` / `SCROLL` / `TYPE`: Send `VISION_POINT_ACTION` to `content_script.js`, wait `1800ms`, and persist any returned `VISION_FINGERPRINT_CAPTURED` once `IframeDetected` succeeds.
   * `ABORT_NEEDS_USER` (`LOGIN_REQUIRED` or `CAPTCHA`): Pause navigator immediately, show an in-app banner + local push notification (*"Action Required: Complete Login/CAPTCHA on Football.com"*).

---

## 6. Local Zero-Token Scout Scorer & On-Device Hard Risk Validator (`:strategy`)

### 6.1 `GameTemperatureScorer.kt` (`:strategy/scout/`)
Runs locally in Kotlin at **zero AI token cost** across 1 Active Staking Tab + up to 3 Passive Scouting Tabs:
```kotlin
package com.terbet.strategy.scout

import com.terbet.core.database.entity.StrategyEntity
import javax.inject.Inject
import javax.inject.Singleton

enum class VolatilityRegime { COLD_CHOPPY, STEADY_MID, HOT_SPIKE }

data class TabTemperatureMetrics(
    val tabId: String,
    val cold1xCountLast10: Int,
    val pctBelowTargetLast20: Double,
    val triggerProximityScore: Float, // 0.0f .. 1.0f
    val regime: VolatilityRegime
)

@Singleton
class GameTemperatureScorer @Inject constructor() {

    fun score(
        tabId: String,
        recentMultipliers: List<Double>,
        currentTriggerStreak: Int,
        strategy: StrategyEntity
    ): TabTemperatureMetrics {
        val last10 = recentMultipliers.takeLast(10)
        val last20 = recentMultipliers.takeLast(20)

        val cold1x = last10.count { it <= 1.01 }
        val belowTarget = if (last20.isEmpty()) 0.5 else {
            last20.count { it < strategy.targetOdds }.toDouble() / last20.size.toDouble()
        }
        val highSpikes = last20.count { it >= 5.0 }

        val regime = when {
            cold1x >= 3 || belowTarget >= 0.70 -> VolatilityRegime.COLD_CHOPPY
            highSpikes >= 4 -> VolatilityRegime.HOT_SPIKE
            else -> VolatilityRegime.STEADY_MID
        }

        val req = strategy.consecutiveRounds.coerceAtLeast(1)
        val rawProximity = (currentTriggerStreak.toFloat() / req.toFloat()).coerceIn(0f, 1f)
        // Penalize score if game is in a severe 1.00x cold cluster
        val adjustedProximity = if (cold1x >= 3) (rawProximity * 0.4f) else rawProximity

        return TabTemperatureMetrics(
            tabId = tabId,
            cold1xCountLast10 = cold1x,
            pctBelowTargetLast20 = belowTarget,
            triggerProximityScore = adjustedProximity,
            regime = regime
        )
    }
}
```

### 6.2 Event-Driven `AgentDecisionScheduler.kt` (`:strategy/autopilot/`)
Wakes `POST /terbet-api/v1/agent/decide/` **only** when one of these conditions triggers (and respects a minimum 45-second cooldown between calls unless an urgent loss streak hits):
1. Active tab suffers `2` consecutive losses OR `cold1xCountLast10 >= 3`.
2. A passive scouting tab's `triggerProximityScore` exceeds the active tab's score by `>= 0.25f` and is `STEADY_MID` or `HOT_SPIKE`.
3. Active tab finishes its `TargetSplit` allocation.
4. Routine strategic review every `15` completed rounds.

### 6.3 On-Device `LocalHardRiskValidator.kt` (Second Independent Safety Gate)
Before executing **any** `MidGameAction` returned by Django `/agent/decide/`, Kotlin validates independently:
* **Rule 1 (In-Flight Lock):** Reject `SWITCH_TAB` if `workspaceDao.getPendingBetsForTab(fromTabId).isNotEmpty()`.
* **Rule 2 (Martingale Recovery Lock):** Reject `SWITCH_TAB` if `runtime.currentStep > 1` and user's switch policy is `FINISH_RECOVERY`.
* **Rule 3 (Bounds Clamping):** For `ADJUST_PARAMS`, clamp `targetOdds` (`>= 1.05`), `waitBelowRounds` (`0..10`), and NEVER permit changes to `baseStake`, `maxSteps`, `lossMultiplier`, or `globalDailyStopLoss`.
* **Rule 4 (Autonomy Mode Gate):**
  * `COPILOT`: Never auto-execute; emit `PendingAgentProposal` to `AgentChatViewModel` for 1-tap Approve / Reject.
  * `SUPERVISED` (Default): Auto-execute `SWITCH_TAB`, `ASSIGN_STRATEGY`, `ADJUST_PARAMS`, `PAUSE_TAB`, `RESUME_TAB` inside guardrails; require 1-tap approval for `TargetPlanProposal`.
  * `FULL_AUTOPILOT`: Execute all validated actions autonomously and log plain-English rationale to the Mission Feed.

---

## 7. Agent Chat & Mission Feed UI (`:feature:agent`) + Cloud File Backup

### 7.1 `AgentChatScreen.kt` (Matches Obsidian Dark / Daylight Light Theme)
* **Top Header:** TerBet `TB` mark, `AI Agent Console`, **Autonomy Mode Segmented Pill** (`Co-Pilot` | `Supervised` | `Full`), and live **AI Quota Indicator** (`18/100 • $0.04/$0.50`).
* **Quick Goal Chips:** `Make ₦10,000 in 3 days`, `Conservative Today`, `Scout Hotter Game`, `Pause After Win`.
* **Mission Feed (`LazyColumn`):**
  * User prompt bubbles + Agent reasoning cards (showing model tier used, e.g., `Gemini Fast`, and exact action taken).
  * **Interactive `TargetPlanProposalCard`:** Displays decomposed daily target, recommended daily stop-loss, per-provider/game split allocations, and **[Approve & Launch]** / **[Reject]** buttons.
  * **Interactive `CoPilotDecisionCard`:** Shown in `COPILOT` mode for proposed tab switches or strategy swaps with **[Approve]** / **[Dismiss]**.
* **Bottom Composer:** Multi-line text input sending goal prompts (`POST /agent/plan/` when creating a target) or mid-session steering messages (`POST /agent/chat/`).

### 7.2 Private Cloud Backup Option (`:feature:targets`)
* In `TargetsAnalyticsScreen`, next to **Export CSV** (local SAF), add a **"Backup to Cloud"** option that uploads the generated CSV or encrypted strategy backup via `POST /terbet-api/v1/files/` (`category = "CSV_EXPORT"` or `"STRATEGY_BACKUP"`), scoped strictly to the logged-in user.

---

## 8. Phase 6D Task-by-Task Execution Order

- [ ] **Task 6D.1:** Add `ably-android` and `androidx-security-crypto` to `gradle/libs.versions.toml` and wire `API_BASE_URL` (`https://api.tersoo.name.ng/terbet-api/v1/`) + `PROVISIONING_KEY` in `:core:network`.
- [ ] **Task 6D.2:** Implement `TokenVault`, `TokenRefreshAuthenticator`, `EntitlementGuard`, and update Retrofit interfaces to match `docs/openapi.json` (`auth`, `sync`, `ota`, `files`, `realtime`, `agent`).
- [ ] **Task 6D.3:** Build `:feature:auth` (`LoginScreen`, `LoginViewModel`, device-limit error state, Dashboard subscription & AI quota pill) and wire the startup navigation gate before the local Biometric/PIN Lock Screen.
- [ ] **Task 6D.4:** Implement `:core:realtime` (`TerBetRealtimeManager` + `RemoteCommandExecutor`) and integrate with `BotEngineService` (10s heartbeats + discrete state transitions + 2-way remote commands).
- [ ] **Task 6D.5:** Add `DomLobbyFingerprintEntity` + DAO + Room migration in `:core:database`; extend `content_script.js` with `TAP_LEARNED_FINGERPRINT` and `VISION_POINT_ACTION`; implement `GeckoFrameCapturer` and `HybridLobbyNavigator`.
- [ ] **Task 6D.6:** Implement `GameTemperatureScorer`, `AgentDecisionScheduler`, and `LocalHardRiskValidator` inside `:strategy` and support 1 active + up to 3 passive scouting tabs in `TabManager`.
- [ ] **Task 6D.7:** Build `:feature:agent` (`AgentChatScreen`, `AgentChatViewModel`, `TargetPlanProposalCard`, `CoPilotDecisionCard`) and wire Private Cloud CSV upload in `:feature:targets`.
- [ ] **Task 6D.8:** Write Kotlin unit tests (`LocalHardRiskValidatorTest`, `GameTemperatureScorerTest`, `TokenRefreshAuthenticatorTest`, `HybridLobbyNavigatorTest`).

---

## 9. Hard STOP & Full End-to-End Verification Gate (Final Ship Gate)

Run these verification commands inside the Android project root:

```bash
./gradlew testDebugUnitTest
./gradlew lintDebug
./gradlew assembleDebug
```

### Full 4-Stack End-to-End Verification Checklist (Manual Device QA)
- [ ] **Auth & Seat Binding:** Log into TerBet on Android against `https://api.tersoo.name.ng/terbet-api/v1/auth/login/`. Confirm JWT refresh rotates silently and a 2nd phone login is rejected with `DEVICE_LIMIT_REACHED`.
- [ ] **Real-Time Fleet Monitoring:** Start a `PAPER` session on Android. Within `<1 second`, confirm the user card turns `RUNNING` on `https://admin.tersoo.name.ng` with live step, balance, and P&L.
- [ ] **2-Way Remote Kill:** Click **Remote Emergency Stop** on `admin.tersoo.name.ng`. Confirm Android immediately disarms the bot, attempts Panel 1/2 cashout, and logs the acknowledgment.
- [ ] **Hybrid Vision & DOM Learning:** Ask the Agent to open *Super Hero* on Football.com (URL-less lobby). Confirm Screenshot → Vision Tap opens the game, saves the DOM fingerprint in Room, and the 2nd launch opens locally in `<50ms` at `$0` AI cost.
- [ ] **End-to-End Autonomous Goal:** Type *"Make ₦10,000 in 3 days"* in **Agent Chat**. Confirm `TargetPlanProposalCard` renders with daily/provider splits, tapping **Approve & Launch** creates the targets, scouts parallel tabs, respects `LocalHardRiskValidator` (never switching mid-bet or mid-Martingale step), and logs exact USD token cost in `AiDecisionLog` on `api.tersoo.name.ng/admin/`.