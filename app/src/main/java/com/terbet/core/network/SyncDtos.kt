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
    @SerialName("config_json") val configJson: JsonObject,
    @SerialName("is_deleted") val isDeleted: Boolean = false,
    @SerialName("updated_at") val updatedAt: Long
)

@Serializable
data class SyncTargetDto(
    val id: String,
    val timeframe: String,
    @SerialName("target_amount") val targetAmount: String,
    @SerialName("current_amount") val currentAmount: String,
    @SerialName("global_stop_loss") val globalStopLoss: String = "5000.00",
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
    @SerialName("strategy_id") val strategyId: String,
    val status: String,
    @SerialName("auto_lock_on_hit") val autoLockOnHit: Boolean = true,
    @SerialName("updated_at") val updatedAt: Long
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
    @SerialName("bet_ledger") val betLedger: List<SyncLedgerDto> = emptyList()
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
    @SerialName("bet_ledger") val betLedger: List<SyncLedgerDto> = emptyList()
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
