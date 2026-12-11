package com.terbet.core.network

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class AuthRegisterRequest(
    @SerialName("device_uuid") val deviceUuid: String,
    @SerialName("app_version") val appVersion: String,
    @SerialName("device_model") val deviceModel: String,
    @SerialName("android_version") val androidVersion: String,
    @SerialName("provisioning_key") val provisioningKey: String
)

@Serializable
data class AuthRegisterResponse(
    val ok: Boolean = false,
    @SerialName("api_token") val apiToken: String? = null,
    @SerialName("server_time") val serverTime: Long = 0L,
    val error: String? = null
)

@Serializable
data class SyncStrategyDto(
    val id: String,
    val name: String,
    val type: String,
    @SerialName("config_json") val configJson: String,
    @SerialName("updated_at") val updatedAt: Long
)

@Serializable
data class SyncTargetDto(
    val id: String,
    val timeframe: String,
    @SerialName("target_amount") val targetAmount: String,
    @SerialName("current_amount") val currentAmount: String,
    @SerialName("start_time") val startTime: Long,
    @SerialName("end_time") val endTime: Long,
    val status: String,
    @SerialName("splits_json") val splitsJson: String,
    @SerialName("updated_at") val updatedAt: Long
)

@Serializable
data class SyncLedgerDto(
    val id: String,
    @SerialName("provider_id") val providerId: String,
    @SerialName("game_id") val gameId: String,
    @SerialName("strategy_name") val strategyName: String,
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
    val strategies: List<SyncStrategyDto>,
    val targets: List<SyncTargetDto>,
    val ledger: List<SyncLedgerDto>
)

@Serializable
data class SyncBatchResponse(
    val ok: Boolean = false,
    @SerialName("synced_strategy_ids") val syncedStrategyIds: List<String> = emptyList(),
    @SerialName("synced_target_ids") val syncedTargetIds: List<String> = emptyList(),
    @SerialName("synced_ledger_ids") val syncedLedgerIds: List<String> = emptyList(),
    val error: String? = null
)

@Serializable
data class SyncRestoreResponse(
    val ok: Boolean = false,
    val strategies: List<SyncStrategyDto> = emptyList(),
    val targets: List<SyncTargetDto> = emptyList(),
    @SerialName("ledger_count") val ledgerCount: Int = 0,
    val error: String? = null
)

@Serializable
data class SelectorsLatestResponse(
    val ok: Boolean = false,
    @SerialName("has_update") val hasUpdate: Boolean = false,
    @SerialName("config_version") val configVersion: String? = null,
    val sha256: String? = null,
    @SerialName("payload_json") val payloadJson: String? = null,
    val error: String? = null
)

@Serializable
data class AppVersionResponse(
    val ok: Boolean = false,
    @SerialName("has_update") val hasUpdate: Boolean = false,
    @SerialName("latest_version_code") val latestVersionCode: Int = 1,
    @SerialName("version_name") val versionName: String = "1.0.0",
    @SerialName("download_url") val downloadUrl: String? = null,
    val sha256: String? = null,
    @SerialName("is_mandatory") val isMandatory: Boolean = false,
    val changelog: String? = null,
    val error: String? = null
)

@Serializable
data class ExceptionLogRequest(
    @SerialName("error_type") val errorType: String,
    @SerialName("provider_id") val providerId: String? = null,
    @SerialName("game_id") val gameId: String? = null,
    @SerialName("app_version") val appVersion: String,
    val details: String
)
