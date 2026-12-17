package com.terbet.core.network

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNames

// --- 1. MULTI-USER JWT AUTH DTOs (/auth/login/, /auth/refresh/, /auth/me/) ---

@Serializable
data class LoginRequestDto(
    val username: String = "",
    val email: String = "",
    val password: String,
    @SerialName("device_uuid") val deviceUuid: String,
    @SerialName("device_model") val deviceModel: String = "",
    @SerialName("android_version") val androidVersion: String = "",
    @SerialName("app_version_code") val appVersionCode: Int = 1
)

@Serializable
data class RegisterRequestDto(
    val username: String,
    val email: String,
    val password: String,
    @SerialName("phone_number") val phoneNumber: String = "",
    @SerialName("device_uuid") val deviceUuid: String,
    @SerialName("device_model") val deviceModel: String = "",
    @SerialName("android_version") val androidVersion: String = "",
    @SerialName("app_version_code") val appVersionCode: Int = 1
)

@Serializable
data class SubscriptionSummaryDto(
    @SerialName("plan_name") val planName: String = "Pro",
    val status: String = "ACTIVE",
    @SerialName("is_entitled") val isEntitled: Boolean = true,
    @SerialName("current_period_start") val currentPeriodStart: String? = null,
    @SerialName("current_period_end") val currentPeriodEnd: String? = null,
    @SerialName("max_devices") val maxDevices: Int = 1,
    @SerialName("ai_daily_call_limit") val aiDailyCallLimit: Int = 100
)

@Serializable
data class UserDeviceDto(
    val id: String = "",
    @SerialName("device_uuid") val deviceUuid: String = "",
    @SerialName("device_model") val deviceModel: String = "",
    @SerialName("android_version") val androidVersion: String = "",
    @SerialName("app_version_code") val appVersionCode: Int = 1,
    @SerialName("is_active") val isActive: Boolean = true,
    @SerialName("last_active_at") val lastActiveAt: String? = null
)

@Serializable
data class UserMeResponseDto(
    val id: Long = 0L,
    val username: String = "",
    val email: String = "",
    @SerialName("phone_number") val phoneNumber: String = "",
    @SerialName("is_staff") val isStaff: Boolean = false,
    @SerialName("is_superuser") val isSuperuser: Boolean = false,
    val subscription: SubscriptionSummaryDto? = null,
    val devices: List<UserDeviceDto> = emptyList(),
    @SerialName("ai_daily_call_limit") val aiDailyCallLimit: Int = 100,
    @SerialName("remaining_daily_ai_quota") val remainingDailyAiQuota: Int = 100
)

@Serializable
data class LoginResponseDto(
    val access: String,
    val refresh: String,
    @SerialName("offline_entitlement_token") val offlineEntitlementToken: String = "",
    val user: UserMeResponseDto
)

@Serializable
data class RefreshRequestDto(
    val refresh: String
)

@Serializable
data class RefreshResponseDto(
    val access: String,
    val refresh: String? = null,
    @SerialName("offline_entitlement_token") val offlineEntitlementToken: String = ""
)

@Serializable
data class ApiErrorDto(
    val code: String? = null,
    val detail: String? = null,
    val error: String? = null
)

// --- 2. PRIVATE FILES DTOs (/files/) ---

@Serializable
data class UserPrivateFileDto(
    val id: String,
    val category: String,
    @SerialName("original_filename") val originalFilename: String,
    @SerialName("mime_type") val mimeType: String = "text/csv",
    @SerialName("size_bytes") val sizeBytes: Long = 0L,
    val sha256: String = "",
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("download_url") val downloadUrl: String = ""
)

// --- 3. REAL-TIME ABLY RELAY DTOs (/realtime/token/, /realtime/heartbeat/, /realtime/event/) ---

@Serializable
data class RealtimeTokenRequestDto(
    @SerialName("device_uuid") val deviceUuid: String,
    val exchange: Boolean = true
)

@Serializable
data class TabSummaryDto(
    @SerialName("tab_id") val tabId: String,
    @SerialName("provider_id") val providerId: String,
    @SerialName("game_id") val gameId: String = "",
    @SerialName("tab_state") val tabState: String = "IDLE",
    @SerialName("martingale_step") val martingaleStep: Int = 1,
    @SerialName("max_steps") val maxSteps: Int = 6,
    @SerialName("current_stake") val currentStake: String = "0.00",
    @SerialName("slice_pnl") val slicePnl: String = "0.00",
    @SerialName("slice_target") val sliceTarget: String = "1700.00",
    @SerialName("cooloff_progress") val cooloffProgress: String = "",
    @SerialName("live_balance") val liveBalance: String = "0.00"
)

@Serializable
data class RealtimeHeartbeatRequestDto(
    @SerialName("device_uuid") val deviceUuid: String,
    val status: String = "RUNNING",
    @SerialName("provider_id") val providerId: String = "",
    @SerialName("game_id") val gameId: String = "",
    @SerialName("strategy_name") val strategyName: String = "",
    @SerialName("execution_mode") val executionMode: String = "PAPER",
    @SerialName("current_step") val currentStep: Int = 1,
    @SerialName("max_steps") val maxSteps: Int = 6,
    @SerialName("live_balance") val liveBalance: String = "0.00",
    @SerialName("session_profit") val sessionProfit: String = "0.00",
    @SerialName("open_tabs_count") val openTabsCount: Int = 0,
    @SerialName("arbitration_mode") val arbitrationMode: String = "PARALLEL_PER_WALLET",
    @SerialName("fleet_pnl") val fleetPnl: String = "0.00",
    @SerialName("fleet_stop_loss_remaining") val fleetStopLossRemaining: String = "37000.00",
    @SerialName("tab_summaries") val tabSummaries: List<TabSummaryDto> = emptyList(),
    @SerialName("active_tab_title") val activeTabTitle: String = "",
    @SerialName("is_running") val isRunning: Boolean = false,
    @SerialName("last_event_text") val lastEventText: String = ""
)

@Serializable
data class RealtimeEventRequestDto(
    @SerialName("device_uuid") val deviceUuid: String,
    @SerialName("event_type") val eventType: String,
    val status: String? = null,
    @SerialName("provider_id") val providerId: String = "",
    @SerialName("game_id") val gameId: String = "",
    @SerialName("strategy_name") val strategyName: String = "",
    @SerialName("execution_mode") val executionMode: String? = null,
    @SerialName("live_balance") val liveBalance: String? = null,
    @SerialName("session_profit") val sessionProfit: String? = null,
    @SerialName("arbitration_mode") val arbitrationMode: String? = null,
    @SerialName("fleet_pnl") val fleetPnl: String? = null,
    @SerialName("fleet_stop_loss_remaining") val fleetStopLossRemaining: String? = null,
    @SerialName("tab_summaries") val tabSummaries: List<TabSummaryDto>? = null,
    val message: String = "",
    val metadata: Map<String, String> = emptyMap()
)

// --- 4. AI AGENT HARNESS DTOs (/agent/plan/, /agent/decide/, /agent/vision/, /agent/chat/, /agent/quota/) ---

@Serializable
data class AgentUsageDto(
    @SerialName("prompt_tokens") val promptTokens: Int = 0,
    @SerialName("completion_tokens") val completionTokens: Int = 0,
    @SerialName("estimated_cost_usd") val estimatedCostUsd: String = "0.000000"
)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class AgentQuotaDto(
    @SerialName("calls_used_today") val callsUsedToday: Int = 0,
    @SerialName("daily_call_limit") val dailyCallLimit: Int = 100,
    @JsonNames("calls_remaining_today", "remaining_calls")
    @SerialName("calls_remaining_today") val remainingCalls: Int = 100,
    @JsonNames("usd_spent_today_usd", "spend_usd_today")
    @SerialName("usd_spent_today_usd") val spendUsdToday: String = "0.000000",
    @JsonNames("daily_usd_cap_usd", "daily_spend_cap_usd")
    @SerialName("daily_usd_cap_usd") val dailySpendCapUsd: String = "0.500000",
    @JsonNames("usd_remaining_today_usd", "remaining_spend_usd")
    @SerialName("usd_remaining_today_usd") val remainingSpendUsd: String = "0.500000",
    @SerialName("is_exhausted") val isExhausted: Boolean = false
)

@Serializable
data class PlannedGameSplitDto(
    @SerialName("provider_id") val providerId: String,
    @SerialName("game_id") val gameId: String,
    @SerialName("strategy_id") val strategyId: String,
    @SerialName("allocated_amount_ngn") val allocatedAmountNgn: Double,
    val rationale: String = ""
)

@Serializable
data class TargetPlanProposalDto(
    @SerialName("total_target_ngn") val totalTargetNgn: Double,
    val days: Int,
    @SerialName("daily_target_ngn") val dailyTargetNgn: Double,
    @SerialName("recommended_daily_stop_loss_ngn") val recommendedDailyStopLossNgn: Double,
    val splits: List<PlannedGameSplitDto> = emptyList(),
    @SerialName("summary_message") val summaryMessage: String = ""
)

@Serializable
data class GoalPlanRequestDto(
    val prompt: String,
    @SerialName("wallet_balances") val walletBalances: Map<String, Double> = emptyMap(),
    @SerialName("auto_apply") val autoApply: Boolean = false,
    @SerialName("autonomy_mode") val autonomyMode: String = "SUPERVISED"
)

@Serializable
data class AgentPlanResponseDto(
    val proposal: TargetPlanProposalDto,
    @SerialName("was_adjusted_by_risk_policy") val wasAdjustedByRiskPolicy: Boolean = false,
    @SerialName("risk_adjustment_reason") val riskAdjustmentReason: String = "",
    @SerialName("applied_target_id") val appliedTargetId: String? = null,
    @SerialName("decision_log_id") val decisionLogId: String = "",
    @SerialName("model_used") val modelUsed: String = "",
    @SerialName("latency_ms") val latencyMs: Int = 0,
    val usage: AgentUsageDto? = null,
    val quota: AgentQuotaDto? = null
)

@Serializable
data class TabScoutStateDto(
    @SerialName("tab_id") val tabId: String,
    @SerialName("provider_id") val providerId: String,
    @SerialName("game_id") val gameId: String,
    @SerialName("is_active_staking") val isActiveStaking: Boolean,
    @SerialName("is_running") val isRunning: Boolean,
    @SerialName("has_in_flight_bet") val hasInFlightBet: Boolean,
    @SerialName("current_step") val currentStep: Int = 1,
    @SerialName("max_steps") val maxSteps: Int = 6,
    @SerialName("rounds_since_last_switch") val roundsSinceLastSwitch: Int = 0,
    @SerialName("live_balance_ngn") val liveBalanceNgn: Double = 0.0,
    @SerialName("split_remaining_ngn") val splitRemainingNgn: Double = 0.0,
    @SerialName("assigned_strategy_id") val assignedStrategyId: String = "",
    @SerialName("recent_multipliers") val recentMultipliers: List<Double> = emptyList(),
    @SerialName("cold_1x_count_last_10") val cold1xCountLast10: Int = 0,
    @SerialName("trigger_proximity_score") val triggerProximityScore: Float = 0f
)

@Serializable
data class WorldStateSnapshotDto(
    @SerialName("autonomy_mode") val autonomyMode: String = "SUPERVISED",
    @SerialName("daily_target_ngn") val dailyTargetNgn: Double,
    @SerialName("daily_current_pnl_ngn") val dailyCurrentPnlNgn: Double,
    @SerialName("global_daily_stop_loss_ngn") val globalDailyStopLossNgn: Double,
    @SerialName("martingale_switch_policy") val martingaleSwitchPolicy: String = "FINISH_RECOVERY",
    @SerialName("open_tabs") val openTabs: List<TabScoutStateDto> = emptyList(),
    @SerialName("available_strategy_ids") val availableStrategyIds: List<String> = emptyList(),
    @SerialName("user_steering_note") val userSteeringNote: String? = null
)

@Serializable
data class MidGameActionDto(
    val command: String = "HOLD", // SWITCH_TAB, ASSIGN_STRATEGY, ADJUST_PARAMS, PAUSE_TAB, RESUME_TAB, HOLD
    @SerialName("from_tab_id") val fromTabId: String? = null,
    @SerialName("to_tab_id") val toTabId: String? = null,
    @SerialName("tab_id") val tabId: String? = null,
    @SerialName("strategy_id") val strategyId: String? = null,
    @SerialName("target_odds") val targetOdds: Double? = null,
    @SerialName("wait_below_rounds") val waitBelowRounds: Int? = null,
    @SerialName("loss_cooldown_rounds") val lossCooldownRounds: Int? = null,
    @SerialName("cooldown_rounds") val cooldownRounds: Int? = null,
    val reason: String = ""
)

@Serializable
data class AgentDecideResponseDto(
    val action: MidGameActionDto,
    @SerialName("raw_action") val rawAction: MidGameActionDto? = null,
    @SerialName("was_blocked_by_risk_policy") val wasBlockedByRiskPolicy: Boolean = false,
    @SerialName("risk_block_reason") val riskBlockReason: String = "",
    @SerialName("decision_log_id") val decisionLogId: String = "",
    @SerialName("model_used") val modelUsed: String = "",
    @SerialName("latency_ms") val latencyMs: Int = 0,
    val usage: AgentUsageDto? = null,
    val quota: AgentQuotaDto? = null
)

@Serializable
data class VisionActionDto(
    val action: String = "WAIT", // TAP, SCROLL, TYPE, WAIT, GAME_READY, ABORT_NEEDS_USER
    @SerialName("x_norm") val xNorm: Int? = null,
    @SerialName("y_norm") val yNorm: Int? = null,
    @SerialName("scroll_direction") val scrollDirection: String? = null,
    @SerialName("text_to_type") val textToType: String? = null,
    @SerialName("detected_blocker") val detectedBlocker: String? = "NONE",
    @SerialName("selected_game_name") val selectedGameName: String? = null,
    val reason: String = ""
)

@Serializable
data class AgentVisionResponseDto(
    @SerialName("vision_action") val visionAction: VisionActionDto,
    @SerialName("decision_log_id") val decisionLogId: String = "",
    @SerialName("model_used") val modelUsed: String = "",
    @SerialName("latency_ms") val latencyMs: Int = 0,
    val usage: AgentUsageDto? = null,
    val quota: AgentQuotaDto? = null
)

@Serializable
data class ClientStrategyContextDto(
    val id: String,
    val name: String,
    val type: String,
    @SerialName("base_stake_ngn") val baseStakeNgn: Double = 100.0,
    @SerialName("target_odds") val targetOdds: Double = 1.5,
    @SerialName("wait_below_odds") val waitBelowOdds: Double = 1.5,
    @SerialName("consecutive_rounds") val consecutiveRounds: Int = 2,
    @SerialName("loss_cooldown_rounds") val lossCooldownRounds: Int = 1,
    @SerialName("max_steps") val maxSteps: Int = 6,
    @SerialName("loss_multiplier") val lossMultiplier: Double = 2.0,
    @SerialName("take_profit_ngn") val takeProfitNgn: Double = 3000.0,
    @SerialName("stop_loss_ngn") val stopLossNgn: Double = 2000.0
)

@Serializable
data class ClientTabContextDto(
    @SerialName("tab_id") val tabId: String,
    @SerialName("provider_id") val providerId: String,
    @SerialName("game_id") val gameId: String,
    val title: String = "",
    @SerialName("current_url") val currentUrl: String = "",
    @SerialName("is_active") val isActive: Boolean = false,
    @SerialName("is_running") val isRunning: Boolean = false,
    @SerialName("iframe_connected") val iframeConnected: Boolean = false,
    @SerialName("execution_mode") val executionMode: String = "PAPER",
    @SerialName("live_balance_ngn") val liveBalanceNgn: Double = 0.0,
    @SerialName("real_wallet_balance_ngn") val realWalletBalanceNgn: Double = 0.0,
    @SerialName("is_logged_in") val isLoggedIn: Boolean = false,
    @SerialName("assigned_strategy_id") val assignedStrategyId: String = ""
)

@Serializable
data class ClientTargetContextDto(
    val id: String,
    val title: String = "",
    val timeframe: String = "DAILY",
    @SerialName("target_amount_ngn") val targetAmountNgn: Double = 0.0,
    @SerialName("current_amount_ngn") val currentAmountNgn: Double = 0.0,
    @SerialName("global_stop_loss_ngn") val globalStopLossNgn: Double = 0.0,
    @SerialName("strategy_id") val strategyId: String? = null
)

@Serializable
data class ClientProviderContextDto(
    @SerialName("provider_id") val providerId: String,
    @SerialName("display_name") val displayName: String,
    @SerialName("base_url") val baseUrl: String
)

@Serializable
data class AutonomousStepDto(
    val command: String = "HOLD",
    val reason: String = "",
    @SerialName("requires_copilot_confirmation") val requiresCopilotConfirmation: Boolean = false,
    @SerialName("ceiling_violations") val ceilingViolations: List<String> = emptyList(),
    @SerialName("target_amount_ngn") val targetAmountNgn: Double? = null,
    val days: Int? = null,
    @SerialName("stop_loss_ngn") val stopLossNgn: Double? = null,
    @SerialName("target_title") val targetTitle: String? = null,
    @SerialName("provider_id") val providerId: String? = null,
    @SerialName("game_id") val gameId: String? = null,
    @SerialName("target_game") val targetGame: String? = null,
    val url: String? = null,
    @SerialName("tab_id") val tabId: String? = null,
    @SerialName("from_tab_id") val fromTabId: String? = null,
    @SerialName("to_tab_id") val toTabId: String? = null,
    @SerialName("execution_mode") val executionMode: String? = null,
    @SerialName("strategy_id") val strategyId: String? = null,
    @SerialName("base_stake_ngn") val baseStakeNgn: Double? = null,
    @SerialName("target_odds") val targetOdds: Double? = null,
    @SerialName("auto_cashout_odds") val autoCashoutOdds: Double? = null,
    @SerialName("wait_below_odds") val waitBelowOdds: Double? = null,
    @SerialName("trigger_threshold_odds") val triggerThresholdOdds: Double? = null,
    @SerialName("consecutive_rounds") val consecutiveRounds: Int? = null,
    @SerialName("trigger_consecutive_rounds") val triggerConsecutiveRounds: Int? = null,
    @SerialName("wait_below_rounds") val waitBelowRounds: Int? = null,
    @SerialName("loss_cooldown_rounds") val lossCooldownRounds: Int? = null,
    @SerialName("cooldown_rounds") val cooldownRounds: Int? = null,
    @SerialName("max_steps") val maxSteps: Int? = null,
    @SerialName("loss_multiplier") val lossMultiplier: Double? = null,
    @SerialName("take_profit_ngn") val takeProfitNgn: Double? = null,
    @SerialName("cold_pause_enabled") val coldPauseEnabled: Boolean? = null,
    @SerialName("cold_pause_after_step") val coldPauseAfterStep: Int? = null,
    @SerialName("assign_to_active_tab") val assignToActiveTab: Boolean? = true,
    @SerialName("arbitration_mode") val arbitrationMode: String? = null,
    @SerialName("fleet_daily_target_ngn") val fleetDailyTargetNgn: Double? = null,
    @SerialName("fleet_daily_stop_loss_ngn") val fleetDailyStopLossNgn: Double? = null,
    @SerialName("max_concurrent_active_tabs") val maxConcurrentActiveTabs: Int? = null,
    @SerialName("max_concurrent_deep_ladders") val maxConcurrentDeepLadders: Int? = null,
    @SerialName("daily_profit_slice_target_ngn") val dailyProfitSliceTargetNgn: Double? = null,
    @SerialName("account_daily_stop_loss_ngn") val accountDailyStopLossNgn: Double? = null,
    @SerialName("unlock_slice") val unlockSlice: Boolean? = null,
    @SerialName("lifecycle_action") val lifecycleAction: String? = null
)

@Serializable
data class AgentChatRequestDto(
    val message: String,
    @SerialName("tab_id") val tabId: String? = null,
    @SerialName("autonomy_mode") val autonomyMode: String = "SUPERVISED",
    @SerialName("client_strategies") val clientStrategies: List<ClientStrategyContextDto> = emptyList(),
    @SerialName("client_tabs") val clientTabs: List<ClientTabContextDto> = emptyList(),
    @SerialName("client_targets") val clientTargets: List<ClientTargetContextDto> = emptyList(),
    @SerialName("available_providers") val availableProviders: List<ClientProviderContextDto> = emptyList(),
    @SerialName("wallet_balances") val walletBalances: Map<String, Double> = emptyMap(),
    @SerialName("client_orchestrator_config") val clientOrchestratorConfig: OrchestratorConfigDto? = null
)

@Serializable
data class AgentChatResponseDto(
    val reply: String,
    @SerialName("steering_note") val steeringNote: String? = null,
    @SerialName("suggested_action") val suggestedAction: MidGameActionDto? = null,
    @SerialName("execution_plan") val executionPlan: List<AutonomousStepDto> = emptyList(),
    @SerialName("requires_copilot_confirmation") val requiresCopilotConfirmation: Boolean = false,
    @SerialName("ceiling_violations") val ceilingViolations: List<String> = emptyList(),
    @SerialName("was_adjusted_by_risk_policy") val wasAdjustedByRiskPolicy: Boolean = false,
    @SerialName("risk_adjustment_reason") val riskAdjustmentReason: String = "",
    @SerialName("decision_log_id") val decisionLogId: String = "",
    @SerialName("model_used") val modelUsed: String = "",
    @SerialName("latency_ms") val latencyMs: Int = 0,
    val usage: AgentUsageDto? = null,
    val quota: AgentQuotaDto? = null
)

@Serializable
data class AppClientConfigDto(
    @SerialName("show_homepage_on_app") val showHomepageOnApp: Boolean = true,
    @SerialName("homepage_headline") val homepageHeadline: String = "Precision Autonomous Trading Desk",
    @SerialName("homepage_announcement") val homepageAnnouncement: String = "",
    @SerialName("updated_at") val updatedAt: String? = null
)

