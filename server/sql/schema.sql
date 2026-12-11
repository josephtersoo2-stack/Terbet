-- ============================================================================
-- TERBET SHARED WEB HOSTING DATABASE (MySQL 8.0+ / MariaDB 10.6+)
-- Control Plane: Auth, Cloud Backup, Analytics Ledger, OTA Selectors, Logs
-- Import once via cPanel phpMyAdmin.
-- ============================================================================

SET NAMES utf8mb4;
SET time_zone = '+00:00';

-- 1. REGISTERED DEVICES / USERS
CREATE TABLE IF NOT EXISTS users (
    user_id INT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    device_uuid VARCHAR(64) UNIQUE NOT NULL,
    api_token_hash CHAR(64) NOT NULL,
    device_model VARCHAR(128) DEFAULT NULL,
    android_version VARCHAR(32) DEFAULT NULL,
    app_version VARCHAR(16) NOT NULL,
    is_active TINYINT(1) NOT NULL DEFAULT 1,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    last_active TIMESTAMP DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    INDEX idx_token_hash (api_token_hash)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 2. CLOUD BACKUP: STRATEGIES
CREATE TABLE IF NOT EXISTS cloud_strategies (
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
CREATE TABLE IF NOT EXISTS cloud_targets (
    cloud_target_id VARCHAR(64) PRIMARY KEY,
    device_uuid VARCHAR(64) NOT NULL,
    timeframe VARCHAR(16) NOT NULL,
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

-- 4. CLOUD BACKUP & WEB PORTAL: BET LEDGER (Immutable)
CREATE TABLE IF NOT EXISTS cloud_bet_ledger (
    ledger_id VARCHAR(64) PRIMARY KEY,
    device_uuid VARCHAR(64) NOT NULL,
    provider_id VARCHAR(32) NOT NULL,
    game_id VARCHAR(32) NOT NULL,
    strategy_name VARCHAR(64) NOT NULL,
    execution_mode VARCHAR(8) NOT NULL DEFAULT 'REAL',
    timestamp BIGINT NOT NULL,
    stake DECIMAL(10,2) NOT NULL,
    target_odds DECIMAL(6,2) NOT NULL,
    crash_multiplier DECIMAL(6,2) NOT NULL,
    result VARCHAR(16) NOT NULL,
    pnl DECIMAL(10,2) NOT NULL,
    balance_after DECIMAL(12,2) NOT NULL,
    martingale_step INT NOT NULL,
    INDEX idx_cbl_device_ts (device_uuid, timestamp),
    INDEX idx_cbl_provider_game (provider_id, game_id),
    CONSTRAINT fk_cbl_user FOREIGN KEY (device_uuid) REFERENCES users(device_uuid) ON DELETE CASCADE
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 5. TELEMETRY: DOM DRIFT, DESYNC & CRASH LOGS
CREATE TABLE IF NOT EXISTS system_exceptions (
    id BIGINT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    device_uuid VARCHAR(64) NOT NULL,
    error_type VARCHAR(64) NOT NULL,
    provider_id VARCHAR(32) DEFAULT NULL,
    game_id VARCHAR(32) DEFAULT NULL,
    app_version VARCHAR(16) DEFAULT NULL,
    details LONGTEXT NOT NULL,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_se_device_type (device_uuid, error_type),
    INDEX idx_se_created (created_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 6. OTA SITE SELECTORS (Hot-Patch Betting Site DOM Selectors Without APK Rebuild)
CREATE TABLE IF NOT EXISTS ota_selectors (
    id INT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    config_version VARCHAR(16) UNIQUE NOT NULL,
    min_app_version_code INT NOT NULL DEFAULT 1,
    sha256_hash CHAR(64) NOT NULL,
    payload_json LONGTEXT NOT NULL,
    release_notes VARCHAR(255) DEFAULT NULL,
    is_active TINYINT(1) NOT NULL DEFAULT 0,
    created_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 7. SELF-HOSTED APK RELEASE REGISTRY
CREATE TABLE IF NOT EXISTS app_releases (
    id INT UNSIGNED AUTO_INCREMENT PRIMARY KEY,
    version_code INT UNIQUE NOT NULL,
    version_name VARCHAR(32) NOT NULL,
    apk_download_url VARCHAR(512) NOT NULL,
    apk_sha256 CHAR(64) NOT NULL,
    is_mandatory TINYINT(1) NOT NULL DEFAULT 0,
    changelog TEXT,
    published_at TIMESTAMP DEFAULT CURRENT_TIMESTAMP
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- 8. LIGHTWEIGHT API RATE LIMITER (Shared Hosting Safe)
CREATE TABLE IF NOT EXISTS api_rate_limits (
    rate_key VARCHAR(96) PRIMARY KEY,
    request_count INT NOT NULL DEFAULT 1,
    window_start INT UNSIGNED NOT NULL
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- Initial seed release row
INSERT IGNORE INTO app_releases (version_code, version_name, apk_download_url, apk_sha256, is_mandatory, changelog)
VALUES (1, '1.0.0', 'https://yourdomain.com/downloads/terbet-1.0.0.apk', REPEAT('0', 64), 0, 'TerBet Phase 1 initial release');
