# Phase 1 Implementation Plan: Foundation, Security, Survival & Cloud Backend

> **Document Purpose:** Master engineering specification and Phase 1 execution blueprint for AI coding agents and developers. Read Sections 1–3 completely before generating any code so that module boundaries, database schemas, security guarantees, and UI tokens stay 100% consistent across all 5 phases.

---

## 1. Product Overview & Context for AI Coding Agents

### What We Are Building
A **production-grade Android multi-tab automation browser and portfolio management app** built specifically for crash games (*Super Hero*, *Aviator*, *SpaceXY*, etc.) across Nigerian sportsbooks (**Football.com**, **SportyBet**, **Bet9ja**, and user-added custom platforms).

This is **not a prototype**. Real money is involved in later phases; therefore, **state persistence, crash recovery, financial math precision, security, and Android OS survival are P0 architectural requirements from Day 1.**

### Core End-to-End Product Vision (All 5 Phases)
1. **Home Dashboard & Sportsbook Launcher:** Displays Daily Profit Target progress (e.g., `₦6,450 / ₦10,000`), session recovery banners, system health badges (`Awake ON`, `Anti-Kill OK`, `Cloud Synced`), a configurable launcher grid of sportsbooks, and active live sessions.
2. **Multi-Tab GeckoView Browser + Built-in WebExtension (Phase 2):** Uses **Mozilla GeckoView** (NOT stock Android `WebView`) with a bundled WebExtension (`"all_frames": true`) to pierce cross-origin game `<iframe>` boundaries cleanly. Each game runs in an isolated tab with persistent cookies/sessions and a collapsible **Floating Bot HUD** (`REAL` vs. `PAPER` dry-run mode, telemetry tiles, live checkpoint log, `Pause`, `OLED Dim`, and `EMERGENCY STOP`).
3. **Fully Editable Strategy Engine (Phase 3):** Decoupled Kotlin state machine supporting 8 strategies (starting with **Triggered Martingale**—e.g., target `1.50x`, wait for `N` consecutive rounds below threshold, apply editable loss multiplier `M` up to `Max Steps`, dual-panel support, cooldowns, skip `1.00x` instant crash—plus Recovery Ladder, Paroli, D'Alembert, Fibonacci, Dual-Panel Hedge, Flat Sniping, and Volatility Pause). Every parameter is editable and testable in **Paper Mode**.
4. **Multi-Game Targets & Portfolio Analytics (Phase 4):** Supports **Daily**, **Weekly**, and **Monthly** targets split across multiple sportsbooks and games (e.g., `₦10,000/day` split into `₦4,000 Super Hero`, `₦3,500 Aviator`, `₦2,500 SpaceXY`) with auto-lock when a slice hits its goal, monthly hit/miss heatmaps, deep risk metrics (Max Drawdown, Turnover, ROI, Deepest Step), and CSV export.
5. **Autopilot & Future LLM Orchestrator (Phase 4–5):** `DecisionProvider` interface supporting deterministic rule-based tab rotation in v1 and an LLM agent via a shared-hosting proxy in v2—always gated behind a deterministic **Hard Risk Validator** in Kotlin.
6. **Always-Awake, Anti-Kill & Crash-Proof Recovery (Phase 1 + 3 + 4):** Persistent Foreground Service, wake locks, OLED Blackout Dim Shield, OEM battery whitelist wizard, atomic SQLite checkpointing, and an `in_flight_bet_journal` so force-closes or reboots never double-bet or lose Martingale step state.
7. **Shared Web Hosting Control Plane (Phase 1 + 4 + 5):** Uses the owner's existing cPanel/PHP/MySQL shared hosting strictly as an **asynchronous control plane** for:
   - OTA JSON site selectors (fixing broken CSS selectors without rebuilding the APK)
   - Encrypted cloud backup & sync of strategies, targets, and bet ledgers
   - Self-hosted APK update checker (`version.json`)
   - Error/DOM-drift telemetry logging
   - Future LLM API proxy (keeping AI keys off the APK)

### Non-Negotiable Engineering Rules for AI Coding Agents
1. **Offline-First Execution:** Real-time game monitoring and strategy execution MUST NEVER depend on network calls to shared hosting. Shared hosting sync happens asynchronously via `WorkManager`.
2. **Financial Math Precision:** Although SQLite stores decimal columns as `REAL` and MySQL uses `DECIMAL(12,2)`, all currency (`₦` NGN) and multiplier calculations in Kotlin MUST use `java.math.BigDecimal` with `RoundingMode.HALF_UP` (scale 2) to eliminate floating-point drift.
3. **Atomic State Persistence:** Every balance update, step progression, or pending-bet write MUST run inside a Room `@Transaction`.
4. **Modern Dependencies Only:**
   - Use **KSP** (never `kapt`) for Room and Hilt.
   - Use **`net.zetetic:sqlcipher-android`** (never the deprecated `android-database-sqlcipher`).
   - Use **Jetpack Compose + Material 3** (no XML views except where strictly required for `GeckoView` via `AndroidView` in Phase 2).
5. **Zero Hardcoded Secrets:** Database passphrases are randomly generated once and wrapped using **Android Keystore (`AES/GCM/NoPadding`)**. API auth tokens are stored encrypted, never hardcoded in source files or committed to Git.
6. **Non-Blocking Lock Screen:** Locking the UI via Fingerprint/PIN MUST NEVER stop or pause the running `BotEngineService`.
7. **Design System Compliance:** Implement both **Obsidian Dark Mode** (default) and **Daylight Light Mode**, plus `System Default`. All numeric figures (₦ amounts, percentages, odds, counters) MUST use tabular numerals (`fontFeatureSettings = "tnum"`).

---

## 2. Production App Architecture

### Multi-Module Clean Architecture Layout

```text
CrashBotApp/
├── build.gradle.kts                      # Root Gradle config
├── settings.gradle.kts                   # Module registry + Mozilla Maven repo
├── gradle/
│   └── libs.versions.toml                # Centralized Version Catalog
│
├── app/                                  # Application entry point, Hilt @HiltAndroidApp, MainActivity, NavHost
│   └── src/main/
│       ├── AndroidManifest.xml           # Permissions, Foreground Service, BootReceiver
│       └── java/com/crashbot/app/
│           ├── CrashBotApplication.kt    # SQLCipher native lib load, WorkManager Hilt config, ProcessLifecycle
│           ├── MainActivity.kt           # Single-activity Compose host, FLAG_SECURE, FLAG_KEEP_SCREEN_ON
│           └── navigation/               # BottomNavBar (5 tabs) + LockScreen + Settings routes
│
├── core/
│   ├── model/                            # Pure Kotlin domain models, enums, Result wrappers (no Android deps)
│   ├── designsystem/                     # Material 3 Obsidian Dark + Daylight Light themes, OLED tokens, reusable UI components
│   ├── security/                         # BiometricPrompt + Keystore CryptoObject, PBKDF2 PIN hash, LockManager, BruteForceGuard
│   ├── database/                         # Encrypted Room DB (SQLCipher), Entities, DAOs, Converters, Migrations
│   ├── datastore/                        # Jetpack DataStore<Preferences> (Theme, Awake, AutoLock, Sync config, DeviceUUID)
│   ├── network/                          # Ktor/OkHttp client, Shared Hosting REST API client, Auth interceptor, Sync DTOs
│   ├── browser/                          # [Phase 1: Stub interfaces] [Phase 2: GeckoView runtime, TabManager, SessionDelegate]
│   └── background/                       # BotEngineService (Foreground Service), WakeLockManager, NotificationFactory, OemHealthChecker, WatchdogWorker, BootReceiver
│
├── strategy/                             # [Phase 1: Domain contracts & Strategy presets seed] [Phase 3: StateFlow Engine & Recovery Reconciler]
│   ├── model/
│   ├── engine/
│   └── recovery/
│
├── injection/                            # [Phase 2: Built-in GeckoView WebExtension assets]
│   └── src/main/assets/extension/
│       ├── manifest.json                 # "all_frames": true
│       ├── content_script.js
│       └── background.js
│
├── adapter/                              # [Phase 1: Selector JSON parser & OTA cache] [Phase 2+: FootballCom, SportyBet, Bet9ja adapters]
│
├── feature/
│   ├── dashboard/                        # Home Dashboard (Target card, Recovery banner, Health pills, Sportsbook grid, Live sessions)
│   ├── security/                         # App Locked Screen (Fingerprint + 4-6 digit PIN keypad + Setup PIN wizard)
│   ├── browser/                          # [Phase 1: Placeholder/Tab shell] [Phase 2-3: Multi-tab GeckoView + Floating Bot HUD]
│   ├── strategy/                         # [Phase 1: Read/Edit DB shell] [Phase 3: Full Strategy Studio + Paper Test]
│   ├── targets/                          # [Phase 1: Basic Target CRUD] [Phase 4: Splits, Analytics, Heatmap, CSV export]
│   └── autopilot/                        # Autopilot & System Settings (Theme, Biometrics, Awake, OLED Dim, Battery Wizard, Cloud Sync, Circuit Breakers)
│
└── server/                               # Shared Web Hosting Backend (Deploy to cPanel /public_html/api/)
    ├── .htaccess                         # HTTPS redirect, rewrite rules, deny direct access to config/
    ├── config/
    │   ├── env.php                       # DB credentials & HMAC pepper (gitignored; env.example.php committed)
    │   └── database.php                  # Strict PDO singleton (UTF8MB4, emulated prepares OFF)
    ├── sql/
    │   └── schema.sql                    # MySQL schema for cPanel phpMyAdmin import
    ├── src/
    │   ├── Auth.php                      # Device registration + SHA-256 hashed Bearer token verification
    │   ├── Response.php                  # Standardized JSON envelope & HTTP status codes
    │   └── RateLimiter.php               # Lightweight MySQL/APCu request throttle for shared hosting
    └── public/
        └── v1/
            ├── index.php                 # Front controller router
            ├── auth_register.php
            ├── sync_batch.php
            ├── sync_restore.php
            ├── selectors_latest.php
            ├── app_version.php
            └── logs_exception.php
```

### Module Dependency Rules (Strictly Enforced)
* `:core:model` depends on nothing (pure Kotlin + `kotlinx-serialization` + `coroutines-core`).
* `:core:designsystem` depends only on Compose Material 3 & `:core:model`.
* `:core:database`, `:core:datastore`, `:core:security`, `:core:network` depend on `:core:model` (and `:core:security` may be injected into `:core:database` for Keystore passphrase unwrapping).
* `:core:background` depends on `:core:model`, `:core:database`, `:core:datastore`, `:core:network`.
* `:feature:*` modules depend on `:core:*` and `:strategy` — **feature modules MUST NEVER depend on each other**. Navigation between features is coordinated strictly in `:app`.

### Core Tech Stack (Phase 1 Pinned Baseline)

| Layer | Technology | Minimum / Target Standard |
| :--- | :--- | :--- |
| **Language** | Kotlin | `2.1.0+`, Coroutines `1.9+`, `kotlinx-serialization` |
| **Android SDK** | Gradle Kotlin DSL | `minSdk = 26` (Android 8.0), `compileSdk = 35`, `targetSdk = 35` |
| **UI Toolkit** | Jetpack Compose + Material 3 | Compose BOM `2025.01+`, Navigation Compose (type-safe routes) |
| **DI** | Dagger Hilt | Hilt + KSP + `androidx.hilt:hilt-work` + `hilt-navigation-compose` |
| **Local DB** | Room + SQLCipher | Room `2.6.1+` (KSP) + `net.zetetic:sqlcipher-android:4.6.1+` |
| **Preferences** | Jetpack DataStore | `androidx.datastore:datastore-preferences` |
| **Biometrics** | AndroidX Biometric | `androidx.biometric:biometric:1.2.0-alpha05` (or latest stable `1.1.0+`) |
| **Networking** | OkHttp 4 + Retrofit 2 / Ktor | `kotlinx.serialization` JSON converter, TLS 1.2+ |
| **Background** | Foreground Service + WorkManager | `androidx.work:work-runtime-ktx`, `androidx.lifecycle:lifecycle-process` |
| **Browser (Prep)** | Mozilla GeckoView | Maven repo `https://maven.mozilla.org/maven2/` configured in Phase 1 |
| **Backend** | PHP 8.1+ & MySQL 8 / MariaDB | cPanel Shared Hosting, PDO prepared statements, HTTPS |

---

## 3. Complete Database Schema (Local Room & Shared Hosting MySQL)

### 3.1 Local Encrypted SQLite Database (Room)

The local database (`crashbot_vault.db`) is encrypted at rest using **SQLCipher** (`SupportOpenHelperFactory`). Its 32-byte random passphrase is generated on first launch, encrypted using an Android Keystore AES-256-GCM master key, and stored in DataStore.

```sql
-- ============================================================================
-- LOCAL ENCRYPTED SQLITE DATABASE (ROOM + SQLCIPHER)
-- All timestamps are UTC epoch milliseconds (INTEGER).
-- All monetary amounts are NGN (stored REAL, computed via BigDecimal scale 2).
-- ============================================================================

-- 1. STRATEGY DEFINITIONS (100% Editable Rules & Presets)
CREATE TABLE strategies (
    id TEXT PRIMARY KEY NOT NULL,
    name TEXT NOT NULL,
    type TEXT NOT NULL,                   -- 'MARTINGALE', 'RECOVERY_LADDER', 'PAROLI', 'D_ALEMBERT', 'FIBONACCI', 'DUAL_HEDGE', 'FLAT', 'VOLATILITY_PAUSE'
    target_odds REAL NOT NULL,            -- e.g., 1.50 (minimum 1.01)
    wait_below_odds REAL NOT NULL,        -- e.g., 1.50 (entry trigger threshold)
    consecutive_rounds INTEGER NOT NULL,  -- e.g., 3 (wait for N rounds below threshold)
    loss_cooldown_rounds INTEGER NOT NULL,-- e.g., 1 (skip K rounds after a loss)
    skip_instant_crash INTEGER NOT NULL,  -- 0 or 1 (pause if 1.00x occurs)
    base_stake REAL NOT NULL,             -- e.g., 100.00
    loss_multiplier REAL NOT NULL,        -- e.g., 2.20
    max_steps INTEGER NOT NULL,           -- e.g., 6 (hard progression cap)
    panel_assignment TEXT NOT NULL,       -- 'PANEL_1', 'PANEL_2', 'DUAL'
    take_profit REAL NOT NULL,            -- e.g., 4000.00
    stop_loss REAL NOT NULL,              -- e.g., 3000.00
    custom_ladder_json TEXT,              -- Optional JSON array of {"step":1,"stake":100,"odds":1.50}
    extra_config_json TEXT,               -- Optional JSON for Paroli/Dual-Hedge/Volatility params
    is_template INTEGER NOT NULL DEFAULT 0,
    synced_to_cloud INTEGER NOT NULL DEFAULT 0,
    updated_at INTEGER NOT NULL
);

-- 2. TARGETS (Daily / Weekly / Monthly Profit Goals)
CREATE TABLE targets (
    id TEXT PRIMARY KEY NOT NULL,
    timeframe TEXT NOT NULL,              -- 'DAILY', 'WEEKLY', 'MONTHLY'
    target_amount REAL NOT NULL,          -- e.g., 10000.00
    current_amount REAL NOT NULL DEFAULT 0.0,
    global_stop_loss REAL NOT NULL DEFAULT 5000.0,
    start_time INTEGER NOT NULL,
    end_time INTEGER NOT NULL,
    status TEXT NOT NULL,                 -- 'ACTIVE', 'COMPLETED', 'FAILED', 'ARCHIVED'
    synced_to_cloud INTEGER NOT NULL DEFAULT 0,
    updated_at INTEGER NOT NULL
);

-- 3. MULTI-GAME & PROVIDER TARGET SPLITS
CREATE TABLE target_splits (
    id TEXT PRIMARY KEY NOT NULL,
    target_id TEXT NOT NULL,
    provider_id TEXT NOT NULL,            -- 'FOOTBALL_COM', 'SPORTYBET', 'BET9JA', or custom ID
    game_id TEXT NOT NULL,                -- 'SUPER_HERO', 'AVIATOR', 'SPACEXY', etc.
    allocated_amount REAL NOT NULL,       -- e.g., 4000.00
    current_amount REAL NOT NULL DEFAULT 0.0,
    strategy_id TEXT NOT NULL,
    status TEXT NOT NULL,                 -- 'WAITING', 'RUNNING', 'PAUSED', 'COMPLETED', 'FAILED'
    auto_lock_on_hit INTEGER NOT NULL DEFAULT 1,
    updated_at INTEGER NOT NULL,
    FOREIGN KEY(target_id) REFERENCES targets(id) ON DELETE CASCADE,
    FOREIGN KEY(strategy_id) REFERENCES strategies(id) ON DELETE RESTRICT
);
CREATE INDEX idx_target_splits_target_id ON target_splits(target_id);
CREATE INDEX idx_target_splits_strategy_id ON target_splits(strategy_id);

-- 4. PERSISTENT MULTI-TAB WORKSPACE STATE (Restores Open Browser Tabs on Relaunch)
CREATE TABLE browser_tabs (
    tab_id TEXT PRIMARY KEY NOT NULL,
    provider_id TEXT NOT NULL,
    game_id TEXT NOT NULL,
    title TEXT NOT NULL,                  -- e.g., 'Super Hero'
    current_url TEXT NOT NULL,
    iframe_url TEXT,                      -- Resolved game iframe URL if detected
    sort_order INTEGER NOT NULL DEFAULT 0,
    is_active_tab INTEGER NOT NULL DEFAULT 0,
    execution_mode TEXT NOT NULL DEFAULT 'PAPER', -- 'PAPER' or 'REAL'
    updated_at INTEGER NOT NULL
);

-- 5. BOT RUNTIME STATE (Atomic Checkpointing Per Tab for Crash Recovery)
CREATE TABLE bot_runtime_state (
    tab_id TEXT PRIMARY KEY NOT NULL,
    provider_id TEXT NOT NULL,
    game_id TEXT NOT NULL,
    strategy_id TEXT NOT NULL,
    target_split_id TEXT,
    current_step INTEGER NOT NULL DEFAULT 1,
    current_stake REAL NOT NULL,
    trigger_streak_count INTEGER NOT NULL DEFAULT 0,
    cooldown_remaining INTEGER NOT NULL DEFAULT 0,
    recent_multipliers_json TEXT NOT NULL DEFAULT '[]', -- Ring buffer of last 50 observed crashes
    session_profit REAL NOT NULL DEFAULT 0.0,
    session_max_drawdown REAL NOT NULL DEFAULT 0.0,
    deepest_step_reached INTEGER NOT NULL DEFAULT 1,
    is_running INTEGER NOT NULL DEFAULT 0,
    needs_resume_confirmation INTEGER NOT NULL DEFAULT 0, -- 1 if desync/reboot requires user tap
    last_known_balance REAL NOT NULL DEFAULT 0.0,
    updated_at INTEGER NOT NULL,
    FOREIGN KEY(tab_id) REFERENCES browser_tabs(tab_id) ON DELETE CASCADE,
    FOREIGN KEY(strategy_id) REFERENCES strategies(id) ON DELETE RESTRICT,
    FOREIGN KEY(target_split_id) REFERENCES target_splits(id) ON DELETE SET NULL
);
CREATE INDEX idx_runtime_strategy_id ON bot_runtime_state(strategy_id);
CREATE INDEX idx_runtime_split_id ON bot_runtime_state(target_split_id);

-- 6. IN-FLIGHT BET JOURNAL (Prevents Double-Betting & Resolves Mid-Round Crashes)
CREATE TABLE in_flight_bet_journal (
    bet_id TEXT PRIMARY KEY NOT NULL,
    tab_id TEXT NOT NULL,
    round_timestamp INTEGER NOT NULL,
    stake REAL NOT NULL,
    target_odds REAL NOT NULL,
    panel INTEGER NOT NULL,               -- 1 or 2
    balance_before REAL NOT NULL,
    execution_mode TEXT NOT NULL,         -- 'PAPER' or 'REAL'
    status TEXT NOT NULL,                 -- 'PENDING', 'CONFIRMED_WIN', 'CONFIRMED_LOSS', 'UNVERIFIED', 'CANCELLED'
    resolved_at INTEGER,
    FOREIGN KEY(tab_id) REFERENCES bot_runtime_state(tab_id) ON DELETE CASCADE
);
CREATE INDEX idx_inflight_tab_status ON in_flight_bet_journal(tab_id, status);

-- 7. IMMUTABLE BET LEDGER / AUDIT TRAIL
CREATE TABLE bet_ledger (
    id TEXT PRIMARY KEY NOT NULL,
    tab_id TEXT NOT NULL,
    provider_id TEXT NOT NULL,
    game_id TEXT NOT NULL,
    strategy_id TEXT NOT NULL,
    strategy_name TEXT NOT NULL,          -- Denormalized snapshot in case strategy is later edited
    target_split_id TEXT,
    execution_mode TEXT NOT NULL,         -- 'PAPER' or 'REAL'
    timestamp INTEGER NOT NULL,
    stake REAL NOT NULL,
    target_odds REAL NOT NULL,
    crash_multiplier REAL NOT NULL,
    result TEXT NOT NULL,                 -- 'WIN', 'LOSS', 'REFUNDED'
    pnl REAL NOT NULL,                    -- Net profit (+) or loss (-)
    balance_after REAL NOT NULL,
    martingale_step INTEGER NOT NULL,
    synced_to_cloud INTEGER NOT NULL DEFAULT 0
);
CREATE INDEX idx_ledger_timestamp ON bet_ledger(timestamp);
CREATE INDEX idx_ledger_synced ON bet_ledger(synced_to_cloud);
CREATE INDEX idx_ledger_provider_game ON bet_ledger(provider_id, game_id);

-- 8. SPORTSBOOK REGISTRY & OTA SELECTOR CACHE
CREATE TABLE sportsbook_sites (
    provider_id TEXT PRIMARY KEY NOT NULL,-- 'FOOTBALL_COM', 'SPORTYBET', 'BET9JA', or custom UUID
    display_name TEXT NOT NULL,
    base_url TEXT NOT NULL,               -- e.g., 'https://www.football.com/ng/games'
    logo_key TEXT NOT NULL,               -- Local asset key or custom initials
    is_custom INTEGER NOT NULL DEFAULT 0,
    sort_order INTEGER NOT NULL DEFAULT 0,
    is_enabled INTEGER NOT NULL DEFAULT 1
);

CREATE TABLE ota_selector_cache (
    config_version TEXT PRIMARY KEY NOT NULL, -- e.g., 'v2.4'
    sha256_hash TEXT NOT NULL,
    payload_json TEXT NOT NULL,               -- Full DOM selector definitions per provider/game
    fetched_at INTEGER NOT NULL,
    is_active INTEGER NOT NULL DEFAULT 1
);
```

---

### 3.2 Shared Web Hosting Schema (MySQL)

Import this schema once via cPanel **phpMyAdmin** into a dedicated MySQL database (UTF-8 `utf8mb4_unicode_ci`, InnoDB engine).

```sql
-- ============================================================================
-- SHARED WEB HOSTING DATABASE (MySQL 8.0+ / MariaDB 10.6+)
-- Control Plane: Auth, Cloud Backup, Analytics Ledger, OTA Selectors, Logs
-- ============================================================================

SET NAMES utf8mb4;
SET time_zone = '+00:00';

-- 1. REGISTERED DEVICES / USERS
CREATE TABLE users (
    user_id INT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    device_uuid VARCHAR(64) UNIQUE NOT NULL,
    api_token_hash CHAR(64) NOT NULL,      -- SHA-256 hash of Bearer token + server pepper
    device_model VARCHAR(128) DEFAULT NULL,
    android_version VARCHAR(32) DEFAULT NULL,
    app_version VARCHAR(16) NOT NULL,
    is_active TINYINT(1) NOT NULL DEFAULT 1,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    last_active TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_token_hash (api_token_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 2. CLOUD BACKUP: STRATEGIES
CREATE TABLE cloud_strategies (
    cloud_strategy_id VARCHAR(64) PRIMARY KEY,
    device_uuid VARCHAR(64) NOT NULL,
    name VARCHAR(64) NOT NULL,
    type VARCHAR(32) NOT NULL,
    config_json LONGTEXT NOT NULL,
    updated_at BIGINT NOT NULL,
    synced_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_cs_device (device_uuid),
    CONSTRAINT fk_cs_user FOREIGN KEY (device_uuid) REFERENCES users(device_uuid) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 3. CLOUD BACKUP: TARGETS & SPLITS
CREATE TABLE cloud_targets (
    cloud_target_id VARCHAR(64) PRIMARY KEY,
    device_uuid VARCHAR(64) NOT NULL,
    timeframe VARCHAR(16) NOT NULL,        -- 'DAILY', 'WEEKLY', 'MONTHLY'
    target_amount DECIMAL(12,2) NOT NULL,
    current_amount DECIMAL(12,2) NOT NULL,
    start_time BIGINT NOT NULL,
    end_time BIGINT NOT NULL,
    status VARCHAR(16) NOT NULL,
    splits_json LONGTEXT NOT NULL,
    updated_at BIGINT NOT NULL,
    INDEX idx_ct_device_time (device_uuid, start_time),
    CONSTRAINT fk_ct_user FOREIGN KEY (device_uuid) REFERENCES users(device_uuid) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 4. CLOUD BACKUP & WEB PORTAL: BET LEDGER
CREATE TABLE cloud_bet_ledger (
    ledger_id VARCHAR(64) PRIMARY KEY,
    device_uuid VARCHAR(64) NOT NULL,
    provider_id VARCHAR(32) NOT NULL,
    game_id VARCHAR(32) NOT NULL,
    strategy_name VARCHAR(64) NOT NULL,
    execution_mode VARCHAR(8) NOT NULL DEFAULT 'REAL', -- 'PAPER' or 'REAL'
    timestamp BIGINT NOT NULL,
    stake DECIMAL(10,2) NOT NULL,
    target_odds DECIMAL(6,2) NOT NULL,
    crash_multiplier DECIMAL(6,2) NOT NULL,
    result VARCHAR(16) NOT NULL,           -- 'WIN', 'LOSS', 'REFUNDED'
    pnl DECIMAL(10,2) NOT NULL,
    balance_after DECIMAL(12,2) NOT NULL,
    martingale_step INT NOT NULL,
    INDEX idx_cbl_device_ts (device_uuid, timestamp),
    INDEX idx_cbl_provider_game (provider_id, game_id),
    CONSTRAINT fk_cbl_user FOREIGN KEY (device_uuid) REFERENCES users(device_uuid) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 5. TELEMETRY: DOM DRIFT, DESYNC & CRASH LOGS
CREATE TABLE system_exceptions (
    id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    device_uuid VARCHAR(64) NOT NULL,
    error_type VARCHAR(64) NOT NULL,       -- 'DOM_BREAK', 'DESYNC', 'TIMEOUT', 'CRASH', 'AUTH_FAIL'
    provider_id VARCHAR(32) DEFAULT NULL,
    game_id VARCHAR(32) DEFAULT NULL,
    app_version VARCHAR(16) DEFAULT NULL,
    details LONGTEXT NOT NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_se_device_type (device_uuid, error_type),
    INDEX idx_se_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 6. OTA SITE SELECTORS (Hot-Patch Broken Betting Site UI Without Rebuilding APK)
CREATE TABLE ota_selectors (
    id INT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    config_version VARCHAR(16) UNIQUE NOT NULL, -- e.g., 'v1.0', 'v2.4'
    min_app_version_code INT NOT NULL DEFAULT 1,
    sha256_hash CHAR(64) NOT NULL,
    payload_json LONGTEXT NOT NULL,
    release_notes VARCHAR(255) DEFAULT NULL,
    is_active TINYINT(1) NOT NULL DEFAULT 0,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 7. SELF-HOSTED APK RELEASE REGISTRY (Outside Google Play)
CREATE TABLE app_releases (
    id INT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    version_code INT UNIQUE NOT NULL,
    version_name VARCHAR(32) NOT NULL,     -- e.g., '1.0.0'
    apk_download_url VARCHAR(512) NOT NULL,
    apk_sha256 CHAR(64) NOT NULL,
    is_mandatory TINYINT(1) NOT NULL DEFAULT 0,
    changelog TEXT,
    published_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 8. LIGHTWEIGHT API RATE LIMITER (Shared Hosting Safe)
CREATE TABLE api_rate_limits (
    rate_key VARCHAR(96) PRIMARY KEY,      -- e.g., 'sync:<device_uuid>' or 'reg:<ip>'
    request_count INT NOT NULL DEFAULT 1,
    window_start INT UNSIGNED NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
```

---

## 4. Phase 1 Detailed Execution Plan (Weeks 1–2)

**Phase 1 Goal:** Deliver a rock-solid, installable Android foundation + live Shared Hosting PHP/MySQL backend. By the end of Phase 1, the app launches cleanly in Obsidian Dark or Daylight Light mode, enforces Hardware Fingerprint + PIN lock with `FLAG_SECURE`, persists encrypted data across crashes/reboots, runs a kill-resistant Foreground Service with Always-Awake + OLED Dim Shield + OEM Battery Wizard, and syncs/fetches OTA selector configs from your shared host over HTTPS.

---

### Task 1.1: Multi-Module Android Project Setup, Theme System & App Shell

#### 1.1.1 Gradle & Repository Configuration
* Create `gradle/libs.versions.toml` defining all core dependencies (Kotlin `2.1.x`, AGP `8.7+`, KSP, Compose BOM, Material 3, Hilt, Room, `sqlcipher-android`, DataStore, Biometric, WorkManager, Lifecycle Process, OkHttp/Retrofit, `kotlinx-serialization`, Timber for structured logging, JUnit5/MockK/Turbine for tests).
* In `settings.gradle.kts`, register all modules (`:app`, `:core:model`, `:core:designsystem`, `:core:security`, `:core:database`, `:core:datastore`, `:core:network`, `:core:browser`, `:core:background`, `:strategy`, `:adapter`, `:feature:dashboard`, `:feature:security`, `:feature:browser`, `:feature:strategy`, `:feature:targets`, `:feature:autopilot`).
* Add Mozilla's Maven repository in `settings.gradle.kts` now so Phase 2 GeckoView integration requires zero repo reconfiguration:
  ```kotlin
  maven { url = uri("https://maven.mozilla.org/maven2/") }
  ```

#### 1.1.2 Encrypted Room Database (`:core:database`)
* Load native SQLCipher library once inside `CrashBotApplication.onCreate()` before any DB call:
  ```kotlin
  System.loadLibrary("sqlcipher")
  ```
* Implement `DatabasePassphraseProvider` (in `:core:security`):
  1. Check DataStore for encrypted passphrase blob + IV.
  2. If absent (first launch), generate 32 cryptographically secure random bytes (`SecureRandom`), encrypt them using an Android Keystore key (`alias = "crashbot_db_master_key"`, `AES/GCM/NoPadding`, `setUserAuthenticationRequired(false)` so the Foreground Service can still write checkpoints even when the UI is locked), and store the ciphertext + IV in DataStore.
  3. On subsequent launches, unwrap via Keystore and pass the `ByteArray` to `SupportOpenHelperFactory(passphrase)`. Zero out temporary byte arrays after factory init.
* Implement all 9 Room `@Entity` classes matching Section 3.1 exactly (`StrategyEntity`, `TargetEntity`, `TargetSplitEntity`, `BrowserTabEntity`, `BotRuntimeStateEntity`, `InFlightBetJournalEntity`, `BetLedgerEntity`, `SportsbookSiteEntity`, `OtaSelectorCacheEntity`).
* Implement TypeConverters (`BigDecimal` ↔ `Double` with `setScale(2, RoundingMode.HALF_UP)`, Enums ↔ `String`).
* Implement DAOs with reactive `Flow<T>` queries and `@Transaction` write methods:
  * `StrategyDao`: CRUD, get unsynced strategies, mark synced.
  * `TargetDao`: observe active Daily/Weekly/Monthly targets with splits (`@Embedded` + `@Relation`), atomic `addProfitToSplitAndParent(splitId, delta)`.
  * `WorkspaceDao`: save/restore open tabs, atomic `checkpointRuntimeState(...)`, `insertPendingBet(...)`, `getUnresolvedPendingBets()`, `markNeedsResumeConfirmation(...)`.
  * `LedgerDao`: insert bet + update target + clear pending bet inside one `@Transaction`, fetch unsynced batches (limit 100), aggregate metrics (Win Rate, Max Drawdown, Avg Cashout, Turnover).
  * `SportsbookDao` & `OtaSelectorDao`: pre-populate default sportsbooks (**Football.com**, **SportyBet**, **Bet9ja**) and default **Triggered Martingale** preset via `RoomDatabase.Callback.onCreate()`.

#### 1.1.3 Preferences & Theme System (`:core:datastore` & `:core:designsystem`)
* Implement `AppPreferencesRepository` backed by Jetpack DataStore:
  * `themeMode`: `SYSTEM` | `DARK` | `LIGHT` (default `DARK` to match reference UI, instant first-frame read via `runBlocking` splash preload so there is zero white/black flash).
  * `biometricEnabled`: `Boolean`
  * `pinEnabled`: `Boolean`
  * `autoLockTimeoutMs`: `Long` (`0L` = Immediate, `60_000L` = 1 min, `300_000L` = 5 min)
  * `keepScreenAwake`: `Boolean` (default `true`)
  * `oledDimEnabled`: `Boolean` (default `true`)
  * `autoResumeOnCleanRecovery`: `Boolean` (default `true`)
  * `globalDailyStopLossNgn`: `BigDecimal` (default `5000.00`)
  * `cloudBaseUrl`: `String` (editable in Settings, pre-filled via `BuildConfig`)
  * `deviceUuid`: `String` (generated once via `UUID.randomUUID()`)
* Implement Material 3 Theme Tokens in `:core:designsystem`:
  * **Obsidian Dark Palette:**
    * Background: `#0B0F14`
    * Surface / Elevated Card: `#131A22`
    * Surface Variant / Input Field: `#1A232E`
    * Border Subtle: `#24303F`
    * Primary Accent / Profit Emerald: `#10B981`
    * Text Primary: `#F8FAFC`, Text Secondary: `#94A3B8`
    * Warning Amber: `#F59E0B`, Danger Crimson: `#EF4444`
  * **Daylight Light Palette:**
    * Background: `#F6F8F7`
    * Surface / Elevated Card: `#FFFFFF`
    * Surface Variant / Input Field: `#F1F5F9`
    * Border Subtle: `#E2E8F0`
    * Primary Accent / Deep Emerald: `#047857`, Soft Mint Pill Fill: `#ECFDF5`
    * Text Primary: `#0F172A`, Text Secondary: `#64748B`
    * Warning Amber: `#B45309` (pill `#FEF3C7`), Danger Crimson: `#DC2626`
  * **OLED Blackout Palette (Always Dark regardless of theme):** Pure `#000000` background, dim `#475569` / `#065F46` telemetry text, `#991B1B` Emergency Stop.
  * Build shared UI primitives: `CrashBotCard`, `StatusPill`, `NairaText` (enforcing `₦` formatting + `fontFeatureSettings = "tnum"`), `SegmentedSelector`, `ProgressCard`, `BottomNavBar` (5 items: `Home`, `Browser`, `Strategies`, `Targets`, `Autopilot`).

#### 1.1.4 Navigation & Dashboard Shell (`:app`, `:feature:dashboard`, `:feature:autopilot`)
* Wire top-level `NavHost` inside `MainActivity` with persistent 5-tab bottom bar (hidden automatically on Lock Screen and OLED Dim Screen).
* Build **Screen 1 (Dashboard)** completely functional against live Room DB:
  * Header: Shield icon, `Dashboard`, live bot status pill (`0 Bots Running` / `N Bots Running`), instant **Light/Dark theme toggle button**, Settings icon.
  * Conditional **Session Recovery Banner**: Displays automatically if `bot_runtime_state` has an interrupted session (`needs_resume_confirmation = 1` or unresolved pending bets) with `Resume` / `Inspect` actions.
  * **Today's Target Hero Card**: Live reactive progress bar, `₦X / ₦Y`, `%` badge, `Win Rate`, `Deepest Step`, `Net ROI`.
  * **System Health Bar**: Live reactive pills for `Awake ON/OFF`, `Anti-Kill OK/Fix`, `Cloud Synced/Pending`. Tapping `Anti-Kill` opens the Battery/OEM wizard directly.
  * **Sportsbook Launcher (2x2 Grid)**: Reads from `sportsbook_sites` table (`Football.com`, `SportyBet`, `Bet9ja`, plus `+ Add Site` dialog that inserts custom URLs into Room).
  * **Live Sessions Card**: Shows active tabs & last checkpoint timestamp.
* Build functional Phase 1 scaffolds for **Browser** (placeholder pointing to Phase 2 GeckoView), **Strategies** (CRUD list + editable Triggered Martingale form wired to Room), **Targets** (Create/edit Daily/Weekly/Monthly targets + splits wired to Room), and **Autopilot & System Settings** (fully wired for Theme, Security/PIN, Awake, OLED Dim, Battery Wizard, Global Stop-Loss, Cloud Sync status, and OTA Selector version).

---

### Task 1.2: Security Layer — Fingerprint Unlock, App PIN & Privacy Shield (`:core:security` & `:feature:security`)

#### 1.2.1 Cryptographic PIN Engine (`PinSecurityManager`)
* Support 4-digit or 6-digit user-defined PIN (configurable during onboarding/settings).
* **Hashing:** Generate a unique 16-byte random salt (`SecureRandom`). Hash using `SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")` with `120,000` iterations and 256-bit key length. Store `saltBase64` and `hashBase64` inside encrypted DataStore/Keystore-wrapped storage.
* **Verification:** Use constant-time byte comparison (`MessageDigest.isEqual`) to prevent timing attacks.
* **Brute-Force Lockout (`BruteForceGuard`):**
  * Track `failedAttempts` and `lockoutUntilElapsedMs` (persisted to DataStore using both wall-clock + boot-adjusted elapsed time so force-closing the app does NOT reset the timer).
  * Escalation schedule: 5 failures → `30s` cooldown; 6th failure → `2m` cooldown; 7th+ failure → `5m` cooldown. Reset counter to 0 on successful PIN or Fingerprint unlock.

#### 1.2.2 Hardware-Backed Biometric Auth (`BiometricAuthManager`)
* Check hardware capability via `BiometricManager.from(context).canAuthenticate(BIOMETRIC_STRONG)`.
* Create a dedicated Keystore AES-256-GCM key (`alias = "crashbot_biometric_key"`) with:
  ```kotlin
  KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
      .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
      .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
      .setUserAuthenticationRequired(true)
      .setInvalidatedByBiometricEnrollment(true) // Revokes if a stranger adds a new fingerprint
      .build()
  ```
* Invoke `BiometricPrompt` passing `BiometricPrompt.CryptoObject(cipher)`.
* Gracefully handle `KeyPermanentlyInvalidatedException` (if user enrolled a new OS fingerprint): prompt PIN verification, then regenerate the biometric key.
* Always provide fallback to the in-app PIN keypad (never trap the user if sensor is wet/unavailable).

#### 1.2.3 App Lock Lifecycle & `FLAG_SECURE` (`AppLockCoordinator`)
* Observe app foreground/background transitions via `ProcessLifecycleOwner.get().lifecycle`:
  * On `ON_STOP`: Record `lastBackgroundedAt = SystemClock.elapsedRealtime()`.
  * On `ON_START`: If security is enabled AND (`lastBackgroundedAt` exceeded `autoLockTimeoutMs` OR cold launch), emit `LockState.LOCKED` via `StateFlow`.
* **`FLAG_SECURE` Privacy Shield:** In `MainActivity`, apply `window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)` whenever `LockState.LOCKED` is active or when the user enables "Hide Screen in Recents" (ON by default) so Android's Recent Apps switcher never exposes live wallet balances or active games.
* **Lock Screen UI (`:feature:security`):**
  * Matches the exact design spec: top green pill showing `● N Bots Running Safely in Background` (bound live to `BotEngineService` state), centered emerald shield-lock icon, `App Locked` title, 4/6 PIN indicator dots (emerald filled / slate outline), minimalist 3x4 circular keypad (`1–9`, fingerprint trigger bottom-left, `0`, backspace bottom-right), outlined `Unlock with Fingerprint` pill button, and footer `Hardware Keystore • FLAG_SECURE Active`.
  * Auto-triggers `BiometricPrompt` smoothly 250ms after Lock Screen appears if biometrics are enabled and not in lockout cooldown.

---

### Task 1.3: Android Reliability — Always-Awake, Foreground Service & Anti-Kill (`:core:background`)

#### 1.3.1 Required `AndroidManifest.xml` Declarations
```xml
<uses-permission android:name="android.permission.INTERNET" />
<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_SPECIAL_USE" />
<uses-permission android:name="android.permission.WAKE_LOCK" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
<uses-permission android:name="android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" />
<uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />
<uses-permission android:name="android.permission.USE_BIOMETRIC" />
```
Register `BotEngineService` with:
```xml
<service
    android:name="com.crashbot.core.background.BotEngineService"
    android:exported="false"
    android:foregroundServiceType="specialUse">
    <property
        android:name="android.app.PROPERTY_SPECIAL_USE_FGS_SUBTYPE"
        android:value="Continuous local browser automation session monitoring and target execution" />
</service>
```

#### 1.3.2 Persistent Foreground Service (`BotEngineService`)
* Extends `LifecycleService` (so coroutines/Flows tie cleanly to `lifecycleScope`) and is `@AndroidEntryPoint`.
* **Start & Survival Mode:** Returns `START_STICKY` so if the OS reclaims memory under extreme pressure, Android restarts the service; on restart, the service reads `bot_runtime_state` from Room and flags interrupted sessions for safe recovery rather than blindly firing bets.
* **Notification Channel (`bot_engine_channel`):** Low-importance persistent silent channel (doesn't chime on every update) with high visibility on lock screen (`VISIBILITY_PUBLIC` or `VISIBILITY_PRIVATE` configurable).
* **Live Sticky Notification Content:**
  * Title: `CrashBot Active • 2 Bots Running` (or `Standby`)
  * Body: `Today: ₦6,450 / ₦10,000 (64.5%) • Super Hero Step 1/6`
  * Action Buttons (via `BroadcastReceiver` `BotControlActionReceiver`):
    1. **Pause All** (`ACTION_PAUSE_ALL`) — immediately flips `is_running = 0` atomically in Room and notifies active tabs.
    2. **EMERGENCY STOP** (`ACTION_EMERGENCY_STOP`) — halts all bots, cancels pending entries, releases wake lock, and posts a confirmation alert.
* Exposes a singleton `BotServiceStateHolder` (`StateFlow<ServiceRuntimeSnapshot>`) so Dashboard, Lock Screen, and Browser HUD read live service status without fragile Activity binding boilerplate.

#### 1.3.3 Always-Awake & OLED Blackout Dim Shield
* **CPU WakeLock (`WakeLockManager`):** Acquires `PowerManager.PARTIAL_WAKE_LOCK` (tag `"CrashBot:EngineWakeLock"`, `setReferenceCounted(false)`) whenever at least one bot session is armed, with a periodic renewal timer and guaranteed release inside `onDestroy()` / `EMERGENCY_STOP`.
* **Screen Awake Flag:** `MainActivity` collects `keepScreenAwake` preference + active bot state and toggles `WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON`.
* **OLED Blackout Dim Mode (`OledShieldOverlay` composable):**
  * Triggered via 1 tap from the Browser HUD or Settings.
  * Sets `window.attributes.screenBrightness = 0.01f` (restoring `BRIGHTNESS_OVERRIDE_NONE` on exit) while keeping `FLAG_KEEP_SCREEN_ON` active so GeckoView continues rendering at full frame rate without throttling.
  * Renders pure `#000000` full-screen overlay with minimal dim telemetry (Clock, Active Bot Count, Daily Target `₦X / ₦Y`), subtly shifting text position by ±12dp every 60 seconds to prevent OLED burn-in.
  * Includes a **"Hold 1.5s to Exit Dim Mode"** gesture (prevents accidental pocket touches) and a dedicated **EMERGENCY STOP** button.

#### 1.3.4 OEM Anti-Kill & Battery Optimization Wizard (`SystemHealthManager`)
* Detects runtime health across 4 checks:
  1. `isIgnoringBatteryOptimizations`: `PowerManager.isIgnoringBatteryOptimizations(packageName)`
  2. `hasNotificationPermission`: `POST_NOTIFICATIONS` granted on API 33+
  3. `isForegroundServiceRunning`: Live service heartbeat
  4. `isNetworkConnected`: `ConnectivityManager` active validated transport
* **Battery Whitelist Trigger:** Direct intent `Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` with `Uri.parse("package:$packageName")`.
* **OEM Detection (`Build.MANUFACTURER`):** Provides tailored step-by-step guidance cards + deep-link intents (with safe fallback to `ACTION_APPLICATION_DETAILS_SETTINGS` if an OEM changes an Activity class name) for devices common in Nigeria:
  * **Tecno / Infinix / Itel (`TECNO`, `INFINIX`, `ITEL` — HiOS/XOS):** Phone Master → Auto-start Management & Battery Lab → App Power Consumption → Don't Optimize.
  * **Xiaomi / Redmi / Poco (`XIAOMI`, `REDMI`, `POCO` — MIUI/HyperOS):** Autostart ON + Battery Saver → No Restrictions + Lock app in Recents.
  * **Samsung (`SAMSUNG` — OneUI):** Battery → Unrestricted + Never Sleeping Apps list.
  * **Oppo / Realme / OnePlus (`OPPO`, `REALME`, `ONEPLUS`):** Allow Background Activity + Allow Auto-launch.

#### 1.3.5 Watchdog & Reboot Recovery
* **`ServiceWatchdogWorker` (`WorkManager`):** Runs every 15 minutes while a target is active. Checks if `bot_runtime_state` has `is_running = 1` while `BotEngineService` is dead. If so, flags `needs_resume_confirmation = 1`, posts a high-priority local notification (`"Session Interrupted — Tap to Reconcile & Resume"`), and logs a `CRASH` event for cloud upload.
* **`BootCompletedReceiver`:** Listens for `ACTION_BOOT_COMPLETED`. Checks Room for any `is_running = 1` rows or `PENDING` in-flight bets from before reboot, marks them `needs_resume_confirmation = 1` + `is_running = 0`, and posts a safe-recovery notification so the user resumes intentionally after unlocking the device.

---

### Task 1.4: Shared Web Hosting Backend (PHP 8.1+ / MySQL) & Android Sync Client

#### 1.4.1 Shared Hosting PHP Architecture (`/server/`)
Designed specifically for **cPanel shared hosting** (zero Composer dependency required on the server, standard PHP 8.1+ with `pdo_mysql`, `openssl`, `json` extensions):
* **`.htaccess` Rules:**
  * Force HTTPS (`301` redirect if `HTTPS != on`).
  * Route all `/api/v1/*` requests through `/api/v1/index.php`.
  * Block web access to `/config/`, `/sql/`, and `.env` files (`Require all denied`).
  * Add security headers (`X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`).
* **Authentication (`Auth.php`):**
  * First launch calls `POST /api/v1/auth/register` with `device_uuid`, `app_version`, `device_model`, `android_version`, and a pre-shared `provisioning_key` (prevents random public bots from spamming your MySQL tables).
  * Server generates a 32-byte random hex Bearer token, stores `hash('sha256', $token . SERVER_PEPPER)` in `users.api_token_hash`, and returns the plaintext token **once**.
  * Every subsequent request must include `Authorization: Bearer <token>` and `X-Device-UUID: <uuid>`. Server verifies hash in constant time via `hash_equals()`.
* **Rate Limiting (`RateLimiter.php`):** Uses `api_rate_limits` table (e.g., max 60 requests / 5 min per device) so a buggy client loop never gets your shared hosting account suspended for CPU/DB abuse.

#### 1.4.2 REST API Contract (`/api/v1`)

| Method & Endpoint | Auth | Request Payload | Response Payload |
| :--- | :--- | :--- | :--- |
| `POST /auth/register` | Provisioning Key | `{ device_uuid, app_version, device_model, android_version }` | `{ ok: true, api_token: "...", server_time: 1733880000 }` |
| `POST /sync/batch` | Bearer Token | `{ strategies: [...], targets: [...], ledger: [...up to 100 rows] }` | `{ ok: true, synced_strategy_ids: [...], synced_target_ids: [...], synced_ledger_ids: [...] }` |
| `GET /sync/restore` | Bearer Token | Query: `?since=0` | `{ ok: true, strategies: [...], targets: [...], ledger_count: 142 }` |
| `GET /selectors/latest` | Bearer Token | Query: `?current_version=v1.0&app_version_code=1` | `{ ok: true, has_update: true, config_version: "v2.4", sha256: "...", payload: {...} }` |
| `GET /app/version` | Bearer Token | Query: `?current_code=1` | `{ ok: true, has_update: false, latest_version_code: 1, version_name: "1.0.0", download_url: "...", sha256: "...", is_mandatory: false }` |
| `POST /logs/exception` | Bearer Token | `{ error_type, provider_id, game_id, app_version, details }` | `{ ok: true, log_id: 42 }` |

* **Idempotency Requirement:** `POST /sync/batch` MUST use `INSERT ... ON DUPLICATE KEY UPDATE` (for strategies/targets) and `INSERT IGNORE` (for immutable `cloud_bet_ledger` rows) so retrying a timed-out batch never creates duplicate financial records.

#### 1.4.3 Android Network & Sync Client (`:core:network` & `:core:background`)
* **HTTP Client:** OkHttp 4 + Retrofit 2 (with `kotlinx.serialization`) + `AuthHeaderInterceptor` (injects `Authorization` + `X-Device-UUID` from Keystore-encrypted storage) + timeouts (`connect = 15s`, `read = 20s`, `write = 20s`).
* **`CloudSyncWorker` (`WorkManager`):**
  * Constraint: `NetworkType.CONNECTED`.
  * Runs periodically every 15 minutes AND on-demand when user taps **Save & Sync** or finishes a session.
  * Step 1: Ensure device is registered (if no token, call `/auth/register`).
  * Step 2: Query local Room for unsynced `strategies`, `targets` (+ splits), and up to 100 `bet_ledger` rows.
  * Step 3: POST to `/sync/batch`. On HTTP 200, mark returned IDs `synced_to_cloud = 1` inside a single Room `@Transaction`.
  * Step 4: Call `/selectors/latest`. Verify downloaded `payload_json` SHA-256 hash matches `sha256` from server before caching into `ota_selector_cache` (protects against corrupted or tampered JSON).
  * Step 5: Call `/app/version` once per 24 hours to display a subtle update banner if a newer APK exists.

---

## 5. Phase 1 File Creation & Execution Order (For AI Coding Agents)

Execute in this exact topological order to guarantee every commit compiles cleanly:

1. **Step 1 — Gradle Skeleton:** `settings.gradle.kts`, `gradle/libs.versions.toml`, root `build.gradle.kts`, and empty `build.gradle.kts` for all modules.
2. **Step 2 — `:core:model`:** Enums (`StrategyType`, `TargetTimeframe`, `TargetStatus`, `SplitStatus`, `PanelAssignment`, `ExecutionMode`, `BetResult`, `ThemeMode`), `BigDecimal` money helpers, and pure domain data classes.
3. **Step 3 — `:core:datastore` & `:core:security`:** `AppPreferencesRepository`, `KeystoreCryptoManager`, `DatabasePassphraseProvider`, `PinSecurityManager`, `BruteForceGuard`, `BiometricAuthManager`, `AppLockCoordinator`.
4. **Step 4 — `:core:database`:** All 9 Room Entities, TypeConverters, DAOs, `CrashBotDatabase`, `DatabaseSeederCallback`, and Hilt `DatabaseModule` wired to `SupportOpenHelperFactory`.
5. **Step 5 — `:core:designsystem`:** Obsidian Dark & Daylight Light `ColorScheme`, `Typography` (tabular numerals), `Shapes`, OLED theme wrapper, and reusable components (`CrashBotCard`, `NairaText`, `StatusPill`, `BottomNavBar`).
6. **Step 6 — `:core:network`:** API DTOs (`@Serializable`), `SharedHostingApi`, `AuthHeaderInterceptor`, `NetworkModule`, and `CloudRepository` (including SHA-256 verifier for OTA selectors).
7. **Step 7 — `:core:background`:** `WakeLockManager`, `NotificationFactory`, `BotServiceStateHolder`, `BotEngineService`, `BotControlActionReceiver`, `SystemHealthManager`, `OemGuideProvider`, `ServiceWatchdogWorker`, `CloudSyncWorker`, `BootCompletedReceiver`.
8. **Step 8 — Feature UIs & `:app`:**
   * `:feature:security` (Lock Screen + PIN Setup screen + Biometric enrollment toggle).
   * `:feature:dashboard` (Complete Screen 1 in Dark + Light mode, live DB bindings, `+ Add Site` modal).
   * `:feature:autopilot` (System Settings, Theme Switcher, Awake/OLED toggles, Battery/OEM Wizard, Cloud Sync trigger & URL config, Circuit Breakers).
   * `:feature:strategy`, `:feature:targets`, `:feature:browser` (Phase 1 working DB-backed shells + OLED Shield overlay).
   * `:app` (`CrashBotApplication`, `MainActivity` with `FLAG_SECURE` + `FLAG_KEEP_SCREEN_ON`, `AppNavHost`).
9. **Step 9 — `/server/` Shared Hosting Backend:** `schema.sql`, `.htaccess`, `env.example.php`, `database.php`, `Auth.php`, `Response.php`, `RateLimiter.php`, and all 6 `/v1/` endpoints + Postman/curl smoke test script.

---

## 6. Verification, Testing & Phase 1 Definition of Done

### Automated Tests Required Before Closing Phase 1
* **Unit Tests (`test/`):**
  * `PinSecurityManagerTest`: verifies salted PBKDF2 hashing, correct/wrong PIN rejection, and exponential lockout durations (30s → 2m → 5m).
  * `OtaSelectorVerifierTest`: verifies SHA-256 integrity validation rejects tampered JSON payloads.
  * `MoneyMathTest`: verifies `BigDecimal` Naira formatting and arithmetic produce zero floating-point drift across 10,000 simulated Martingale steps.
* **Android Instrumentation Tests (`androidTest/`):**
  * `EncryptedDatabaseTest`: confirms `crashbot_vault.db` cannot be opened as plaintext SQLite, opens with Keystore passphrase, seeds default sportsbooks/strategy, and rolls back failed `@Transaction` blocks atomically.
  * `CrashRecoveryQueryTest`: inserts `PENDING` in-flight bet + `bot_runtime_state`, simulates restart, verifies `getUnresolvedPendingBets()` and `needs_resume_confirmation` trigger accurately.

### Manual Device Acceptance Checklist (Phase 1 Sign-Off)
- [ ] Cold launch generates Keystore keys, creates encrypted SQLCipher DB, seeds Football.com / SportyBet / Bet9ja and default Triggered Martingale preset.
- [ ] Switching between **Obsidian Dark**, **Daylight Light**, and **System** updates all screens instantaneously with zero flicker and persists across restarts.
- [ ] Setting a 4-digit PIN and enabling **Fingerprint Unlock** locks the app on cold launch and after configured background timeout; Recent Apps preview is blacked out (`FLAG_SECURE`).
- [ ] Entering 5 wrong PINs locks input for 30s—force-killing and reopening the app does **not** bypass the remaining countdown.
- [ ] Starting the Foreground Service displays the persistent notification with live target progress; tapping **EMERGENCY STOP** in the notification immediately halts the service even while the app UI is locked.
- [ ] Enabling **OLED Blackout Dim Mode** drops screen brightness to 1% on a pure `#000000` overlay while keeping the screen awake; hold-to-exit restores normal brightness cleanly.
- [ ] System Health Check accurately reflects Battery Optimization status, Notification permission, and displays device-specific OEM Anti-Kill instructions.
- [ ] Deploying `/server/` to shared hosting + importing `schema.sql` allows the Android app to register, push local strategies/targets via `CloudSyncWorker`, verify rows in phpMyAdmin, and pull a versioned `ota_selectors` JSON payload verified by SHA-256.