package com.terbet.core.datastore

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.BuildConfig
import com.terbet.core.browser.vision.LobbyNavStrategy
import com.terbet.core.browser.vision.ProviderPlaybookRegistry
import com.terbet.core.model.MoneyMath
import com.terbet.core.model.OrchestratorMode
import com.terbet.core.model.ThemeMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.math.BigDecimal
import java.util.UUID

private val Context.terBetDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "terbet_preferences",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

data class AppPreferences(
    val themeMode: ThemeMode = ThemeMode.DARK,
    val biometricEnabled: Boolean = false,
    val pinEnabled: Boolean = false,
    val pinLength: Int = 4,
    val autoLockTimeoutMs: Long = 60_000L,
    val hideInRecents: Boolean = false,
    val showLiveProfitOnLockScreen: Boolean = false, // TerBet Privacy Default: OFF
    val keepScreenAwake: Boolean = true,
    val oledDimEnabled: Boolean = true,
    val autoResumeOnCleanRecovery: Boolean = true,
    val autoRotateOnTargetHit: Boolean = true,
    val coldStreakVolatilityPause: Boolean = true,
    val balanceDesyncGuard: Boolean = true,
    val naturalBreakEnabled: Boolean = true,
    val naturalBreakEveryRounds: Int = 30,
    val orchestratorMode: OrchestratorMode = OrchestratorMode.RULE_BASED,
    val autonomyMode: String = "SUPERVISED",
    val martingaleSwitchPolicy: String = "FINISH_RECOVERY",
    val globalDailyStopLossNgn: BigDecimal = MoneyMath.ngn(5000),
    val cloudBaseUrl: String = BuildConfig.DEFAULT_CLOUD_BASE_URL,
    val provisioningKey: String = BuildConfig.PROVISIONING_KEY,
    val deviceUuid: String = "",
    val lastSyncEpochMs: Long = 0L,
    val lastVersionCheckEpochMs: Long = 0L,
    val latestAvailableVersionName: String? = null,
    val latestApkDownloadUrl: String? = null,
    val latestApkSha256: String? = null,
    val latestApkMandatory: Boolean = false,
    val latestApkChangelog: String? = null,
    val showHomepageOnApp: Boolean = true,
    val homepageHeadline: String = "Precision Autonomous Trading Desk",
    val homepageAnnouncement: String = "",
    val selectedCrashGames: List<String> = ProviderPlaybookRegistry.DEFAULT_SELECTED_CRASH_GAMES,
    val providerNavOrderOverrides: Map<String, List<LobbyNavStrategy>> = emptyMap(),
    val autoUiTargetPanels: List<Int> = listOf(1),
    val autoSwitchToActiveGameEnabled: Boolean = false,
    val autoSwitchIdleSeconds: Int = 60,
    val autoSwitchTargetTabId: String = ""
)

data class EncryptedSecretBlob(
    val ciphertextBase64: String,
    val ivBase64: String
)

data class PinCredentialRecord(
    val saltBase64: String,
    val hashBase64: String,
    val pinLength: Int
)

data class BruteForceState(
    val failedAttempts: Int = 0,
    val lockoutUntilEpochMs: Long = 0L,
    val lockoutUntilElapsedMs: Long = 0L
)

class AppPreferencesRepository(private val context: Context) {

    private object Keys {
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val BIOMETRIC_ENABLED = booleanPreferencesKey("biometric_enabled")
        val PIN_ENABLED = booleanPreferencesKey("pin_enabled")
        val PIN_LENGTH = intPreferencesKey("pin_length")
        val AUTO_LOCK_TIMEOUT_MS = longPreferencesKey("auto_lock_timeout_ms")
        val HIDE_IN_RECENTS = booleanPreferencesKey("hide_in_recents")
        val SHOW_PROFIT_LOCK_SCREEN = booleanPreferencesKey("show_live_profit_on_lock_screen")
        val KEEP_SCREEN_AWAKE = booleanPreferencesKey("keep_screen_awake")
        val OLED_DIM_ENABLED = booleanPreferencesKey("oled_dim_enabled")
        val AUTO_RESUME_CLEAN = booleanPreferencesKey("auto_resume_on_clean_recovery")
        val AUTO_ROTATE_TARGET = booleanPreferencesKey("auto_rotate_on_target_hit")
        val VOLATILITY_PAUSE = booleanPreferencesKey("cold_streak_volatility_pause")
        val BALANCE_DESYNC_GUARD = booleanPreferencesKey("balance_desync_guard")
        val NATURAL_BREAK_ENABLED = booleanPreferencesKey("natural_break_enabled")
        val NATURAL_BREAK_EVERY_ROUNDS = intPreferencesKey("natural_break_every_rounds")
        val ORCHESTRATOR_MODE = stringPreferencesKey("orchestrator_mode")
        val AUTONOMY_MODE = stringPreferencesKey("autonomy_mode")
        val MARTINGALE_SWITCH_POLICY = stringPreferencesKey("martingale_switch_policy")
        val GLOBAL_DAILY_STOP_LOSS = stringPreferencesKey("global_daily_stop_loss_ngn")
        val CLOUD_BASE_URL = stringPreferencesKey("cloud_base_url")
        val PROVISIONING_KEY = stringPreferencesKey("provisioning_key")
        val DEVICE_UUID = stringPreferencesKey("device_uuid")
        val LAST_SYNC_EPOCH_MS = longPreferencesKey("last_sync_epoch_ms")
        val LAST_VERSION_CHECK_MS = longPreferencesKey("last_version_check_epoch_ms")
        val LATEST_VERSION_NAME = stringPreferencesKey("latest_available_version_name")
        val LATEST_APK_URL = stringPreferencesKey("latest_apk_download_url")
        val LATEST_APK_SHA256 = stringPreferencesKey("latest_apk_sha256")
        val LATEST_APK_MANDATORY = booleanPreferencesKey("latest_apk_mandatory")
        val LATEST_APK_CHANGELOG = stringPreferencesKey("latest_apk_changelog")
        val SHOW_HOMEPAGE_ON_APP = booleanPreferencesKey("show_homepage_on_app")
        val HOMEPAGE_HEADLINE = stringPreferencesKey("homepage_headline")
        val HOMEPAGE_ANNOUNCEMENT = stringPreferencesKey("homepage_announcement")
        val SELECTED_CRASH_GAMES = stringPreferencesKey("selected_crash_games_csv")
        val PROVIDER_NAV_ORDER_OVERRIDES = stringPreferencesKey("provider_nav_order_overrides")
        val AUTO_UI_TARGET_PANELS = stringPreferencesKey("auto_ui_target_panels_csv")
        val AUTO_SWITCH_ACTIVE_GAME_ENABLED = booleanPreferencesKey("auto_switch_active_game_enabled")
        val AUTO_SWITCH_IDLE_SECONDS = intPreferencesKey("auto_switch_idle_seconds")
        val AUTO_SWITCH_TARGET_TAB_ID = stringPreferencesKey("auto_switch_target_tab_id")
        val CALIBRATION_V2_PURGED = booleanPreferencesKey("calibration_v2_legacy_purged")

        // Keystore-wrapped secrets & PBKDF2 PIN storage
        val DB_PASS_CT = stringPreferencesKey("db_passphrase_ct")
        val DB_PASS_IV = stringPreferencesKey("db_passphrase_iv")
        val API_TOKEN_CT = stringPreferencesKey("api_token_ct")
        val API_TOKEN_IV = stringPreferencesKey("api_token_iv")
        val PIN_SALT = stringPreferencesKey("pin_salt_b64")
        val PIN_HASH = stringPreferencesKey("pin_hash_b64")
        val FAILED_PIN_ATTEMPTS = intPreferencesKey("failed_pin_attempts")
        val LOCKOUT_EPOCH_MS = longPreferencesKey("lockout_until_epoch_ms")
        val LOCKOUT_ELAPSED_MS = longPreferencesKey("lockout_until_elapsed_ms")
    }

    private val safeData: Flow<Preferences> = context.terBetDataStore.data.catch {
        emit(emptyPreferences())
    }

    val preferencesFlow: Flow<AppPreferences> = safeData.map { prefs ->
        AppPreferences(
            themeMode = prefs[Keys.THEME_MODE]?.let { runCatching { ThemeMode.valueOf(it) }.getOrNull() }
                ?: ThemeMode.DARK,
            biometricEnabled = prefs[Keys.BIOMETRIC_ENABLED] ?: false,
            pinEnabled = prefs[Keys.PIN_ENABLED] ?: false,
            pinLength = prefs[Keys.PIN_LENGTH] ?: 4,
            autoLockTimeoutMs = prefs[Keys.AUTO_LOCK_TIMEOUT_MS] ?: 60_000L,
            hideInRecents = prefs[Keys.HIDE_IN_RECENTS] ?: false,
            showLiveProfitOnLockScreen = prefs[Keys.SHOW_PROFIT_LOCK_SCREEN] ?: false,
            keepScreenAwake = prefs[Keys.KEEP_SCREEN_AWAKE] ?: true,
            oledDimEnabled = prefs[Keys.OLED_DIM_ENABLED] ?: true,
            autoResumeOnCleanRecovery = prefs[Keys.AUTO_RESUME_CLEAN] ?: true,
            autoRotateOnTargetHit = prefs[Keys.AUTO_ROTATE_TARGET] ?: true,
            coldStreakVolatilityPause = prefs[Keys.VOLATILITY_PAUSE] ?: true,
            balanceDesyncGuard = prefs[Keys.BALANCE_DESYNC_GUARD] ?: true,
            naturalBreakEnabled = prefs[Keys.NATURAL_BREAK_ENABLED] ?: true,
            naturalBreakEveryRounds = prefs[Keys.NATURAL_BREAK_EVERY_ROUNDS] ?: 30,
            orchestratorMode = prefs[Keys.ORCHESTRATOR_MODE]
                ?.let { runCatching { OrchestratorMode.valueOf(it) }.getOrNull() }
                ?: OrchestratorMode.RULE_BASED,
            autonomyMode = prefs[Keys.AUTONOMY_MODE]
                ?.takeIf { it in setOf("COPILOT", "SUPERVISED", "FULL_AUTOPILOT") }
                ?: "SUPERVISED",
            martingaleSwitchPolicy = prefs[Keys.MARTINGALE_SWITCH_POLICY]
                ?.takeIf { it in setOf("FINISH_RECOVERY", "PARK_STEP", "CUT_LOSS") }
                ?: "FINISH_RECOVERY",
            globalDailyStopLossNgn = prefs[Keys.GLOBAL_DAILY_STOP_LOSS]
                ?.let { MoneyMath.safeParseNgn(it, MoneyMath.ngn(5000)) }
                ?: MoneyMath.ngn(5000),
            cloudBaseUrl = prefs[Keys.CLOUD_BASE_URL]
                ?.takeIf { it.isNotBlank() && !it.contains("example.com", ignoreCase = true) }
                ?: BuildConfig.DEFAULT_CLOUD_BASE_URL,
            provisioningKey = prefs[Keys.PROVISIONING_KEY]?.takeIf { it.isNotBlank() }
                ?: BuildConfig.PROVISIONING_KEY,
            deviceUuid = prefs[Keys.DEVICE_UUID] ?: "",
            lastSyncEpochMs = prefs[Keys.LAST_SYNC_EPOCH_MS] ?: 0L,
            lastVersionCheckEpochMs = prefs[Keys.LAST_VERSION_CHECK_MS] ?: 0L,
            latestAvailableVersionName = prefs[Keys.LATEST_VERSION_NAME],
            latestApkDownloadUrl = prefs[Keys.LATEST_APK_URL],
            latestApkSha256 = prefs[Keys.LATEST_APK_SHA256],
            latestApkMandatory = prefs[Keys.LATEST_APK_MANDATORY] ?: false,
            latestApkChangelog = prefs[Keys.LATEST_APK_CHANGELOG],
            showHomepageOnApp = prefs[Keys.SHOW_HOMEPAGE_ON_APP] ?: true,
            homepageHeadline = prefs[Keys.HOMEPAGE_HEADLINE]
                ?.takeIf { it.isNotBlank() }
                ?: "Precision Autonomous Trading Desk",
            homepageAnnouncement = prefs[Keys.HOMEPAGE_ANNOUNCEMENT] ?: "",
            selectedCrashGames = parseSelectedCrashGames(prefs[Keys.SELECTED_CRASH_GAMES]),
            providerNavOrderOverrides = ProviderPlaybookRegistry.decodeNavOrderOverrides(
                prefs[Keys.PROVIDER_NAV_ORDER_OVERRIDES]
            ),
            autoUiTargetPanels = parseAutoUiTargetPanels(prefs[Keys.AUTO_UI_TARGET_PANELS]),
            autoSwitchToActiveGameEnabled = prefs[Keys.AUTO_SWITCH_ACTIVE_GAME_ENABLED] ?: false,
            autoSwitchIdleSeconds = (prefs[Keys.AUTO_SWITCH_IDLE_SECONDS] ?: 60)
                .takeIf { it in ALLOWED_AUTO_SWITCH_IDLE_SECONDS } ?: 60,
            autoSwitchTargetTabId = prefs[Keys.AUTO_SWITCH_TARGET_TAB_ID] ?: ""
        )
    }

    suspend fun getSnapshot(): AppPreferences =
        runCatching { preferencesFlow.first() }.getOrDefault(AppPreferences())

    suspend fun getOrCreateDeviceUuid(): String {
        val current = runCatching { safeData.first()[Keys.DEVICE_UUID] }.getOrNull()
        if (!current.isNullOrBlank()) return current
        val generated = UUID.randomUUID().toString()
        runCatching { context.terBetDataStore.edit { it[Keys.DEVICE_UUID] = generated } }
        return generated
    }

    suspend fun setThemeMode(mode: ThemeMode) {
        context.terBetDataStore.edit { it[Keys.THEME_MODE] = mode.name }
    }

    suspend fun setBiometricEnabled(enabled: Boolean) {
        context.terBetDataStore.edit { it[Keys.BIOMETRIC_ENABLED] = enabled }
    }

    suspend fun setAutoLockTimeoutMs(timeoutMs: Long) {
        context.terBetDataStore.edit { it[Keys.AUTO_LOCK_TIMEOUT_MS] = timeoutMs }
    }

    suspend fun setHideInRecents(hide: Boolean) {
        context.terBetDataStore.edit { it[Keys.HIDE_IN_RECENTS] = hide }
    }

    suspend fun setShowLiveProfitOnLockScreen(show: Boolean) {
        context.terBetDataStore.edit { it[Keys.SHOW_PROFIT_LOCK_SCREEN] = show }
    }

    suspend fun setKeepScreenAwake(awake: Boolean) {
        context.terBetDataStore.edit { it[Keys.KEEP_SCREEN_AWAKE] = awake }
    }

    suspend fun setOledDimEnabled(enabled: Boolean) {
        context.terBetDataStore.edit { it[Keys.OLED_DIM_ENABLED] = enabled }
    }

    suspend fun setAutoResumeOnCleanRecovery(enabled: Boolean) {
        context.terBetDataStore.edit { it[Keys.AUTO_RESUME_CLEAN] = enabled }
    }

    suspend fun setAutoRotateOnTargetHit(enabled: Boolean) {
        context.terBetDataStore.edit { it[Keys.AUTO_ROTATE_TARGET] = enabled }
    }

    suspend fun setColdStreakVolatilityPause(enabled: Boolean) {
        context.terBetDataStore.edit { it[Keys.VOLATILITY_PAUSE] = enabled }
    }

    suspend fun setBalanceDesyncGuard(enabled: Boolean) {
        context.terBetDataStore.edit { it[Keys.BALANCE_DESYNC_GUARD] = enabled }
    }

    suspend fun setNaturalBreakEnabled(enabled: Boolean) {
        context.terBetDataStore.edit { it[Keys.NATURAL_BREAK_ENABLED] = enabled }
    }

    suspend fun setOrchestratorMode(mode: OrchestratorMode) {
        context.terBetDataStore.edit { it[Keys.ORCHESTRATOR_MODE] = mode.name }
    }

    suspend fun setAutonomyMode(mode: String) {
        val normalized = mode.uppercase()
        if (normalized in setOf("COPILOT", "SUPERVISED", "FULL_AUTOPILOT")) {
            context.terBetDataStore.edit { it[Keys.AUTONOMY_MODE] = normalized }
        }
    }

    suspend fun setMartingaleSwitchPolicy(policy: String) {
        val normalized = policy.uppercase()
        if (normalized in setOf("FINISH_RECOVERY", "PARK_STEP", "CUT_LOSS")) {
            context.terBetDataStore.edit { it[Keys.MARTINGALE_SWITCH_POLICY] = normalized }
        }
    }

    suspend fun setGlobalDailyStopLoss(amount: BigDecimal) {
        context.terBetDataStore.edit {
            it[Keys.GLOBAL_DAILY_STOP_LOSS] = amount.setScale(2, MoneyMath.ROUNDING).toPlainString()
        }
    }

    suspend fun setCloudConfig(baseUrl: String, provisioningKey: String) {
        context.terBetDataStore.edit {
            it[Keys.CLOUD_BASE_URL] = baseUrl.trim()
            it[Keys.PROVISIONING_KEY] = provisioningKey.trim()
        }
    }

    suspend fun saveAppClientConfig(
        showHomepageOnApp: Boolean,
        homepageHeadline: String,
        homepageAnnouncement: String
    ) {
        context.terBetDataStore.edit {
            it[Keys.SHOW_HOMEPAGE_ON_APP] = showHomepageOnApp
            it[Keys.HOMEPAGE_HEADLINE] = homepageHeadline.trim()
                .ifBlank { "Precision Autonomous Trading Desk" }
            it[Keys.HOMEPAGE_ANNOUNCEMENT] = homepageAnnouncement.trim()
        }
    }

    suspend fun setSelectedCrashGames(gameIds: List<String>) {
        val cleaned = gameIds
            .map { ProviderPlaybookRegistry.normalizeGameId(it) }
            .filter { it.isNotBlank() }
            .distinct()
            .ifEmpty { ProviderPlaybookRegistry.DEFAULT_SELECTED_CRASH_GAMES }
        context.terBetDataStore.edit {
            it[Keys.SELECTED_CRASH_GAMES] = cleaned.joinToString(",")
        }
    }

    suspend fun toggleCrashGameSelection(gameIdOrName: String): List<String> {
        val targetId = ProviderPlaybookRegistry.normalizeGameId(gameIdOrName)
        var updated: List<String> = ProviderPlaybookRegistry.DEFAULT_SELECTED_CRASH_GAMES
        context.terBetDataStore.edit { prefs ->
            val current = parseSelectedCrashGames(prefs[Keys.SELECTED_CRASH_GAMES]).toMutableList()
            if (targetId in current) {
                if (current.size > 1) {
                    current.remove(targetId)
                }
            } else {
                current.add(targetId)
            }
            updated = current.toList()
            prefs[Keys.SELECTED_CRASH_GAMES] = updated.joinToString(",")
        }
        return updated
    }

    suspend fun setAutoUiTargetPanels(panels: List<Int>) {
        val cleaned = panels
            .filter { it in 1..3 }
            .distinct()
            .sorted()
            .ifEmpty { listOf(1) }
        context.terBetDataStore.edit {
            it[Keys.AUTO_UI_TARGET_PANELS] = cleaned.joinToString(",")
        }
    }

    suspend fun toggleAutoUiTargetPanel(panel: Int): List<Int> {
        if (panel !in 1..3) return getSnapshot().autoUiTargetPanels
        var updated = listOf(1)
        context.terBetDataStore.edit { prefs ->
            val current = parseAutoUiTargetPanels(prefs[Keys.AUTO_UI_TARGET_PANELS]).toMutableSet()
            if (panel in current) {
                if (current.size > 1) current.remove(panel)
            } else {
                current.add(panel)
            }
            updated = current.toList().sorted().ifEmpty { listOf(1) }
            prefs[Keys.AUTO_UI_TARGET_PANELS] = updated.joinToString(",")
        }
        return updated
    }

    suspend fun setAutoSwitchToActiveGameEnabled(enabled: Boolean) {
        context.terBetDataStore.edit { it[Keys.AUTO_SWITCH_ACTIVE_GAME_ENABLED] = enabled }
    }

    suspend fun setAutoSwitchIdleSeconds(seconds: Int) {
        val sanitized = seconds.takeIf { it in ALLOWED_AUTO_SWITCH_IDLE_SECONDS } ?: 60
        context.terBetDataStore.edit { it[Keys.AUTO_SWITCH_IDLE_SECONDS] = sanitized }
    }

    suspend fun setAutoSwitchTargetTabId(tabId: String) {
        context.terBetDataStore.edit { it[Keys.AUTO_SWITCH_TARGET_TAB_ID] = tabId.trim() }
    }

    companion object {
        val ALLOWED_AUTO_SWITCH_IDLE_SECONDS: List<Int> = listOf(30, 60, 120, 180)
    }

    private fun parseAutoUiTargetPanels(rawCsv: String?): List<Int> {
        if (rawCsv.isNullOrBlank()) return listOf(1)
        val parsed = rawCsv.split(",")
            .mapNotNull { it.trim().toIntOrNull() }
            .filter { it in 1..3 }
            .distinct()
            .sorted()
        return parsed.ifEmpty { listOf(1) }
    }

    private fun parseSelectedCrashGames(rawCsv: String?): List<String> {
        if (rawCsv.isNullOrBlank()) return ProviderPlaybookRegistry.DEFAULT_SELECTED_CRASH_GAMES
        val parsed = rawCsv.split(",")
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
        return parsed.ifEmpty { ProviderPlaybookRegistry.DEFAULT_SELECTED_CRASH_GAMES }
    }

    suspend fun setProviderNavOrder(providerId: String, strategies: List<LobbyNavStrategy>) {
        val cleanProv = providerId.trim().uppercase()
        val cleanList = strategies.distinct()
        if (cleanProv.isBlank() || cleanList.isEmpty()) return
        context.terBetDataStore.edit { prefs ->
            val current = ProviderPlaybookRegistry.decodeNavOrderOverrides(
                prefs[Keys.PROVIDER_NAV_ORDER_OVERRIDES]
            ).toMutableMap()
            current[cleanProv] = cleanList
            prefs[Keys.PROVIDER_NAV_ORDER_OVERRIDES] = ProviderPlaybookRegistry.encodeNavOrderOverrides(current)
        }
    }

    suspend fun resetProviderNavOrder(providerId: String) {
        val cleanProv = providerId.trim().uppercase()
        if (cleanProv.isBlank()) return
        context.terBetDataStore.edit { prefs ->
            val current = ProviderPlaybookRegistry.decodeNavOrderOverrides(
                prefs[Keys.PROVIDER_NAV_ORDER_OVERRIDES]
            ).toMutableMap()
            current.remove(cleanProv)
            val encoded = ProviderPlaybookRegistry.encodeNavOrderOverrides(current)
            if (encoded.isBlank()) {
                prefs.remove(Keys.PROVIDER_NAV_ORDER_OVERRIDES)
            } else {
                prefs[Keys.PROVIDER_NAV_ORDER_OVERRIDES] = encoded
            }
        }
    }

    suspend fun isCalibrationV2Purged(): Boolean {
        return runCatching { safeData.first()[Keys.CALIBRATION_V2_PURGED] ?: false }.getOrDefault(false)
    }

    suspend fun markCalibrationV2Purged() {
        context.terBetDataStore.edit { it[Keys.CALIBRATION_V2_PURGED] = true }
    }

    suspend fun recordSyncCompleted(epochMs: Long) {
        context.terBetDataStore.edit { it[Keys.LAST_SYNC_EPOCH_MS] = epochMs }
    }

    suspend fun recordVersionCheck(
        epochMs: Long,
        latestVersion: String?,
        downloadUrl: String? = null,
        sha256: String? = null,
        isMandatory: Boolean = false,
        changelog: String? = null
    ) {
        context.terBetDataStore.edit {
            it[Keys.LAST_VERSION_CHECK_MS] = epochMs
            if (latestVersion != null) {
                it[Keys.LATEST_VERSION_NAME] = latestVersion
                if (!downloadUrl.isNullOrBlank()) it[Keys.LATEST_APK_URL] = downloadUrl else it.remove(Keys.LATEST_APK_URL)
                if (!sha256.isNullOrBlank()) it[Keys.LATEST_APK_SHA256] = sha256 else it.remove(Keys.LATEST_APK_SHA256)
                it[Keys.LATEST_APK_MANDATORY] = isMandatory
                if (!changelog.isNullOrBlank()) it[Keys.LATEST_APK_CHANGELOG] = changelog else it.remove(Keys.LATEST_APK_CHANGELOG)
            } else {
                it.remove(Keys.LATEST_VERSION_NAME)
                it.remove(Keys.LATEST_APK_URL)
                it.remove(Keys.LATEST_APK_SHA256)
                it[Keys.LATEST_APK_MANDATORY] = false
                it.remove(Keys.LATEST_APK_CHANGELOG)
            }
        }
    }

    // Encrypted DB passphrase blob
    suspend fun getEncryptedDbPassphrase(): EncryptedSecretBlob? {
        val prefs = runCatching { safeData.first() }.getOrNull() ?: return null
        val ct = prefs[Keys.DB_PASS_CT] ?: return null
        val iv = prefs[Keys.DB_PASS_IV] ?: return null
        return EncryptedSecretBlob(ct, iv)
    }

    suspend fun saveEncryptedDbPassphrase(blob: EncryptedSecretBlob) {
        runCatching {
            context.terBetDataStore.edit {
                it[Keys.DB_PASS_CT] = blob.ciphertextBase64
                it[Keys.DB_PASS_IV] = blob.ivBase64
            }
        }
    }

    // Encrypted API Bearer Token blob
    suspend fun getEncryptedApiToken(): EncryptedSecretBlob? {
        val prefs = runCatching { safeData.first() }.getOrNull() ?: return null
        val ct = prefs[Keys.API_TOKEN_CT] ?: return null
        val iv = prefs[Keys.API_TOKEN_IV] ?: return null
        return EncryptedSecretBlob(ct, iv)
    }

    suspend fun saveEncryptedApiToken(blob: EncryptedSecretBlob) {
        runCatching {
            context.terBetDataStore.edit {
                it[Keys.API_TOKEN_CT] = blob.ciphertextBase64
                it[Keys.API_TOKEN_IV] = blob.ivBase64
            }
        }
    }

    suspend fun clearApiToken() {
        context.terBetDataStore.edit {
            it.remove(Keys.API_TOKEN_CT)
            it.remove(Keys.API_TOKEN_IV)
        }
    }

    // PIN Credential & Brute-Force Guard
    suspend fun getPinCredential(): PinCredentialRecord? {
        val prefs = runCatching { safeData.first() }.getOrNull() ?: return null
        val salt = prefs[Keys.PIN_SALT] ?: return null
        val hash = prefs[Keys.PIN_HASH] ?: return null
        val len = prefs[Keys.PIN_LENGTH] ?: 4
        return PinCredentialRecord(salt, hash, len)
    }

    suspend fun savePinCredential(record: PinCredentialRecord) {
        context.terBetDataStore.edit {
            it[Keys.PIN_SALT] = record.saltBase64
            it[Keys.PIN_HASH] = record.hashBase64
            it[Keys.PIN_LENGTH] = record.pinLength
            it[Keys.PIN_ENABLED] = true
        }
    }

    suspend fun clearPinCredential() {
        context.terBetDataStore.edit {
            it.remove(Keys.PIN_SALT)
            it.remove(Keys.PIN_HASH)
            it[Keys.PIN_ENABLED] = false
            it[Keys.BIOMETRIC_ENABLED] = false
        }
    }

    suspend fun getBruteForceState(): BruteForceState {
        val prefs = runCatching { safeData.first() }.getOrNull() ?: return BruteForceState()
        return BruteForceState(
            failedAttempts = prefs[Keys.FAILED_PIN_ATTEMPTS] ?: 0,
            lockoutUntilEpochMs = prefs[Keys.LOCKOUT_EPOCH_MS] ?: 0L,
            lockoutUntilElapsedMs = prefs[Keys.LOCKOUT_ELAPSED_MS] ?: 0L
        )
    }

    suspend fun saveBruteForceState(state: BruteForceState) {
        context.terBetDataStore.edit {
            it[Keys.FAILED_PIN_ATTEMPTS] = state.failedAttempts
            it[Keys.LOCKOUT_EPOCH_MS] = state.lockoutUntilEpochMs
            it[Keys.LOCKOUT_ELAPSED_MS] = state.lockoutUntilElapsedMs
        }
    }
}
