package com.terbet.core.network

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

@Serializable
data class SyncSportsbookDto(
    val id: String,
    @SerialName("provider_id") val providerId: String,
    val name: String,
    @SerialName("base_url") val baseUrl: String,
    @SerialName("is_custom") val isCustom: Boolean = false,
    @SerialName("updated_at") val updatedAt: Long
)

@Serializable
data class SyncStrategyDto(
    val id: String,
    val name: String,
    @SerialName("strategy_type") val strategyType: String,
    @SerialName("progression_mode") val progressionMode: String = "UNIFORM_MULTIPLIER",
    @SerialName("bet_panel_index") val betPanelIndex: Int = 1,
    @SerialName("cold_pause_enabled") val coldPauseEnabled: Boolean = true,
    @SerialName("cold_pause_after_step") val coldPauseAfterStep: Int = 3,
    @SerialName("config_json") val configJson: JsonObject,
    @SerialName("is_deleted") val isDeleted: Boolean = false,
    @SerialName("updated_at") val updatedAt: Long
)

@Serializable
data class SyncTargetDto(
    val id: String,
    val title: String = "",
    val timeframe: String,
    @SerialName("target_amount") val targetAmount: String,
    @SerialName("current_amount") val currentAmount: String,
    @SerialName("global_stop_loss") val globalStopLoss: String = "37000.00",
    @SerialName("slice_lock_enabled") val sliceLockEnabled: Boolean = true,
    @SerialName("rebalance_on_account_stop") val rebalanceOnAccountStop: Boolean = false,
    @SerialName("session_pacing_enabled") val sessionPacingEnabled: Boolean = false,
    @SerialName("inter_session_cooldown_minutes") val interSessionCooldownMinutes: Int = 45,
    @SerialName("start_time") val startTime: Long,
    @SerialName("end_time") val endTime: Long,
    val status: String,
    @SerialName("updated_at") val updatedAt: Long
)

@Serializable
data class SyncTargetSplitDto(
    val id: String,
    @SerialName("target_id") val targetId: String,
    @SerialName("provider_id") val providerId: String,
    @SerialName("game_id") val gameId: String,
    @SerialName("allocated_amount") val allocatedAmount: String,
    @SerialName("current_amount") val currentAmount: String,
    @SerialName("reference_wallet") val referenceWallet: String = "50000.00",
    @SerialName("account_daily_stop_loss") val accountDailyStopLoss: String = "18500.00",
    @SerialName("strategy_id") val strategyId: String,
    val status: String,
    @SerialName("auto_lock_on_hit") val autoLockOnHit: Boolean = true,
    @SerialName("is_slice_locked") val isSliceLocked: Boolean = false,
    @SerialName("updated_at") val updatedAt: Long
)

@Serializable
data class OrchestratorConfigDto(
    @SerialName("arbitration_mode") val arbitrationMode: String = "PARALLEL_PER_WALLET",
    @SerialName("max_concurrent_active_tabs") val maxConcurrentActiveTabs: Int = 3,
    @SerialName("deep_ladder_safety_enabled") val deepLadderSafetyEnabled: Boolean = true,
    @SerialName("max_concurrent_deep_ladders") val maxConcurrentDeepLadders: Int = 2,
    @SerialName("deep_ladder_step_threshold") val deepLadderStepThreshold: Int = 4,
    @SerialName("dispatch_jitter_min_ms") val dispatchJitterMinMs: Int = 50,
    @SerialName("dispatch_jitter_max_ms") val dispatchJitterMaxMs: Int = 150,
    @SerialName("signal_expiry_rounds") val signalExpiryRounds: Int = 1,
    @SerialName("fleet_daily_profit_target") val fleetDailyProfitTarget: String = "5000.00",
    @SerialName("fleet_daily_stop_loss") val fleetDailyStopLoss: String = "37000.00",
    @SerialName("slice_lock_enabled") val sliceLockEnabled: Boolean = true,
    @SerialName("rebalance_on_account_stop") val rebalanceOnAccountStop: Boolean = false,
    @SerialName("session_pacing_enabled") val sessionPacingEnabled: Boolean = false,
    @SerialName("session_pacing_splits_json") val sessionPacingSplitsJson: List<JsonObject> = emptyList(),
    @SerialName("inter_session_cooldown_minutes") val interSessionCooldownMinutes: Int = 45,
    @SerialName("max_steps_ceiling") val maxStepsCeiling: Int = 6,
    @SerialName("max_base_stake") val maxBaseStake: String = "200.00",
    @SerialName("max_account_daily_stop_loss") val maxAccountDailyStopLoss: String = "18500.00",
    @SerialName("max_fleet_daily_stop_loss") val maxFleetDailyStopLoss: String = "37000.00",
    @SerialName("max_single_bet_cap") val maxSingleBetCap: String? = "15000.00",
    @SerialName("updated_at_ms") val updatedAtMs: Long = 0L
)

@Serializable
data class SyncLedgerDto(
    val id: String,
    @SerialName("tab_id") val tabId: String = "session",
    @SerialName("provider_id") val providerId: String,
    @SerialName("game_id") val gameId: String,
    @SerialName("strategy_id") val strategyId: String = "",
    @SerialName("strategy_name") val strategyName: String,
    @SerialName("target_split_id") val targetSplitId: String? = null,
    @SerialName("execution_mode") val executionMode: String,
    val timestamp: Long,
    val stake: String,
    @SerialName("target_odds") val targetOdds: String,
    @SerialName("crash_multiplier") val crashMultiplier: String,
    val result: String,
    val pnl: String,
    @SerialName("balance_after") val balanceAfter: String,
    @SerialName("martingale_step") val martingaleStep: Int
)

@Serializable
data class SyncBatchRequest(
    val sportsbooks: List<SyncSportsbookDto> = emptyList(),
    val strategies: List<SyncStrategyDto> = emptyList(),
    val targets: List<SyncTargetDto> = emptyList(),
    @SerialName("target_splits") val targetSplits: List<SyncTargetSplitDto> = emptyList(),
    @SerialName("bet_ledger") val betLedger: List<SyncLedgerDto> = emptyList(),
    @SerialName("orchestrator_config") val orchestratorConfig: OrchestratorConfigDto? = null
)

@Serializable
data class SyncBatchResponse(
    @SerialName("synced_ids") val syncedIds: Map<String, List<String>> = emptyMap(),
    val counts: Map<String, Int> = emptyMap()
)

@Serializable
data class SyncRestoreResponse(
    val since: Long = 0L,
    @SerialName("server_time_ms") val serverTimeMs: Long = 0L,
    val sportsbooks: List<SyncSportsbookDto> = emptyList(),
    val strategies: List<SyncStrategyDto> = emptyList(),
    val targets: List<SyncTargetDto> = emptyList(),
    @SerialName("target_splits") val targetSplits: List<SyncTargetSplitDto> = emptyList(),
    @SerialName("bet_ledger") val betLedger: List<SyncLedgerDto> = emptyList(),
    @SerialName("orchestrator_config") val orchestratorConfig: OrchestratorConfigDto? = null
)

@Serializable
data class SelectorsLatestResponse(
    @SerialName("has_update") val hasUpdate: Boolean = false,
    @SerialName("config_version") val configVersion: String? = null,
    @SerialName("min_app_version_code") val minAppVersionCode: Int = 1,
    val sha256: String? = null,
    @SerialName("payload_json") val payloadJson: JsonElement? = null
)

@Serializable
data class AppVersionResponse(
    @SerialName("has_update") val hasUpdate: Boolean = false,
    @SerialName("version_code") val versionCode: Int = 1,
    @SerialName("version_name") val versionName: String = "1.0.0",
    @SerialName("apk_download_url") val apkDownloadUrl: String? = null,
    @SerialName("apk_sha256") val apkSha256: String? = null,
    @SerialName("is_mandatory") val isMandatory: Boolean = false,
    val changelog: String? = null
)

@Serializable
data class ExceptionLogRequest(
    @SerialName("device_uuid") val deviceUuid: String = "",
    @SerialName("error_type") val errorType: String,
    @SerialName("provider_id") val providerId: String = "",
    @SerialName("game_id") val gameId: String = "",
    @SerialName("app_version") val appVersion: String,
    val message: String,
    @SerialName("diagnostic_json") val diagnosticJson: JsonObject? = null
)
