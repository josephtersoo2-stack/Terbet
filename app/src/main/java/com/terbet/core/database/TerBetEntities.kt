package com.terbet.core.database

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import java.math.BigDecimal

@Entity(tableName = "strategies")
data class StrategyEntity(
    @PrimaryKey val id: String,
    val name: String,
    val type: String,
    @ColumnInfo(name = "target_odds") val targetOdds: BigDecimal,
    @ColumnInfo(name = "wait_below_odds") val waitBelowOdds: BigDecimal,
    @ColumnInfo(name = "consecutive_rounds") val consecutiveRounds: Int,
    @ColumnInfo(name = "loss_cooldown_rounds") val lossCooldownRounds: Int,
    @ColumnInfo(name = "skip_instant_crash") val skipInstantCrash: Int,
    @ColumnInfo(name = "base_stake") val baseStake: BigDecimal,
    @ColumnInfo(name = "loss_multiplier") val lossMultiplier: BigDecimal,
    @ColumnInfo(name = "max_steps") val maxSteps: Int,
    @ColumnInfo(name = "panel_assignment") val panelAssignment: String,
    @ColumnInfo(name = "take_profit") val takeProfit: BigDecimal,
    @ColumnInfo(name = "stop_loss") val stopLoss: BigDecimal,
    @ColumnInfo(name = "custom_ladder_json") val customLadderJson: String? = null,
    @ColumnInfo(name = "extra_config_json") val extraConfigJson: String? = null,
    @ColumnInfo(name = "is_template") val isTemplate: Int = 0,
    @ColumnInfo(name = "synced_to_cloud") val syncedToCloud: Int = 0,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

@Entity(tableName = "targets")
data class TargetEntity(
    @PrimaryKey val id: String,
    val title: String = "",
    val timeframe: String,
    @ColumnInfo(name = "strategy_id") val strategyId: String? = null,
    @ColumnInfo(name = "target_amount") val targetAmount: BigDecimal,
    @ColumnInfo(name = "current_amount") val currentAmount: BigDecimal,
    @ColumnInfo(name = "global_stop_loss") val globalStopLoss: BigDecimal,
    @ColumnInfo(name = "start_time") val startTime: Long,
    @ColumnInfo(name = "end_time") val endTime: Long,
    val status: String,
    @ColumnInfo(name = "synced_to_cloud") val syncedToCloud: Int = 0,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

@Entity(
    tableName = "target_splits",
    foreignKeys = [
        ForeignKey(
            entity = TargetEntity::class,
            parentColumns = ["id"],
            childColumns = ["target_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = StrategyEntity::class,
            parentColumns = ["id"],
            childColumns = ["strategy_id"],
            onDelete = ForeignKey.RESTRICT
        )
    ],
    indices = [
        Index(value = ["target_id"], name = "idx_target_splits_target_id"),
        Index(value = ["strategy_id"], name = "idx_target_splits_strategy_id")
    ]
)
data class TargetSplitEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "target_id") val targetId: String,
    @ColumnInfo(name = "provider_id") val providerId: String,
    @ColumnInfo(name = "game_id") val gameId: String,
    @ColumnInfo(name = "allocated_amount") val allocatedAmount: BigDecimal,
    @ColumnInfo(name = "current_amount") val currentAmount: BigDecimal,
    @ColumnInfo(name = "strategy_id") val strategyId: String,
    val status: String,
    @ColumnInfo(name = "auto_lock_on_hit") val autoLockOnHit: Int = 1,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

@Entity(tableName = "browser_tabs")
data class BrowserTabEntity(
    @PrimaryKey @ColumnInfo(name = "tab_id") val tabId: String,
    @ColumnInfo(name = "provider_id") val providerId: String,
    @ColumnInfo(name = "game_id") val gameId: String,
    val title: String,
    @ColumnInfo(name = "current_url") val currentUrl: String,
    @ColumnInfo(name = "iframe_url") val iframeUrl: String? = null,
    @ColumnInfo(name = "sort_order") val sortOrder: Int = 0,
    @ColumnInfo(name = "is_active_tab") val isActiveTab: Int = 0,
    @ColumnInfo(name = "execution_mode") val executionMode: String = "PAPER",
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

@Entity(
    tableName = "bot_runtime_state",
    foreignKeys = [
        ForeignKey(
            entity = BrowserTabEntity::class,
            parentColumns = ["tab_id"],
            childColumns = ["tab_id"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = StrategyEntity::class,
            parentColumns = ["id"],
            childColumns = ["strategy_id"],
            onDelete = ForeignKey.RESTRICT
        ),
        ForeignKey(
            entity = TargetSplitEntity::class,
            parentColumns = ["id"],
            childColumns = ["target_split_id"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [
        Index(value = ["strategy_id"], name = "idx_runtime_strategy_id"),
        Index(value = ["target_split_id"], name = "idx_runtime_split_id")
    ]
)
data class BotRuntimeStateEntity(
    @PrimaryKey @ColumnInfo(name = "tab_id") val tabId: String,
    @ColumnInfo(name = "provider_id") val providerId: String,
    @ColumnInfo(name = "game_id") val gameId: String,
    @ColumnInfo(name = "strategy_id") val strategyId: String,
    @ColumnInfo(name = "target_split_id") val targetSplitId: String? = null,
    @ColumnInfo(name = "current_step") val currentStep: Int = 1,
    @ColumnInfo(name = "current_stake") val currentStake: BigDecimal,
    @ColumnInfo(name = "trigger_streak_count") val triggerStreakCount: Int = 0,
    @ColumnInfo(name = "cooldown_remaining") val cooldownRemaining: Int = 0,
    @ColumnInfo(name = "recent_multipliers_json") val recentMultipliersJson: String = "[]",
    @ColumnInfo(name = "session_profit") val sessionProfit: BigDecimal,
    @ColumnInfo(name = "session_max_drawdown") val sessionMaxDrawdown: BigDecimal,
    @ColumnInfo(name = "deepest_step_reached") val deepestStepReached: Int = 1,
    @ColumnInfo(name = "is_running") val isRunning: Int = 0,
    @ColumnInfo(name = "needs_resume_confirmation") val needsResumeConfirmation: Int = 0,
    @ColumnInfo(name = "last_known_balance") val lastKnownBalance: BigDecimal,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

@Entity(
    tableName = "in_flight_bet_journal",
    foreignKeys = [
        ForeignKey(
            entity = BotRuntimeStateEntity::class,
            parentColumns = ["tab_id"],
            childColumns = ["tab_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["tab_id", "status"], name = "idx_inflight_tab_status")
    ]
)
data class InFlightBetJournalEntity(
    @PrimaryKey @ColumnInfo(name = "bet_id") val betId: String,
    @ColumnInfo(name = "tab_id") val tabId: String,
    @ColumnInfo(name = "round_timestamp") val roundTimestamp: Long,
    val stake: BigDecimal,
    @ColumnInfo(name = "target_odds") val targetOdds: BigDecimal,
    val panel: Int,
    @ColumnInfo(name = "balance_before") val balanceBefore: BigDecimal,
    @ColumnInfo(name = "execution_mode") val executionMode: String,
    val status: String,
    @ColumnInfo(name = "resolved_at") val resolvedAt: Long? = null
)

@Entity(
    tableName = "bet_ledger",
    indices = [
        Index(value = ["timestamp"], name = "idx_ledger_timestamp"),
        Index(value = ["synced_to_cloud"], name = "idx_ledger_synced"),
        Index(value = ["provider_id", "game_id"], name = "idx_ledger_provider_game")
    ]
)
data class BetLedgerEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "tab_id") val tabId: String,
    @ColumnInfo(name = "provider_id") val providerId: String,
    @ColumnInfo(name = "game_id") val gameId: String,
    @ColumnInfo(name = "strategy_id") val strategyId: String,
    @ColumnInfo(name = "strategy_name") val strategyName: String,
    @ColumnInfo(name = "target_split_id") val targetSplitId: String? = null,
    @ColumnInfo(name = "execution_mode") val executionMode: String,
    val timestamp: Long,
    val stake: BigDecimal,
    @ColumnInfo(name = "target_odds") val targetOdds: BigDecimal,
    @ColumnInfo(name = "crash_multiplier") val crashMultiplier: BigDecimal,
    val result: String,
    val pnl: BigDecimal,
    @ColumnInfo(name = "balance_after") val balanceAfter: BigDecimal,
    @ColumnInfo(name = "martingale_step") val martingaleStep: Int,
    @ColumnInfo(name = "synced_to_cloud") val syncedToCloud: Int = 0
)

@Entity(tableName = "sportsbook_sites")
data class SportsbookSiteEntity(
    @PrimaryKey @ColumnInfo(name = "provider_id") val providerId: String,
    @ColumnInfo(name = "display_name") val displayName: String,
    @ColumnInfo(name = "base_url") val baseUrl: String,
    @ColumnInfo(name = "logo_key") val logoKey: String,
    @ColumnInfo(name = "is_custom") val isCustom: Int = 0,
    @ColumnInfo(name = "sort_order") val sortOrder: Int = 0,
    @ColumnInfo(name = "is_enabled") val isEnabled: Int = 1
)

@Entity(tableName = "ota_selector_cache")
data class OtaSelectorCacheEntity(
    @PrimaryKey @ColumnInfo(name = "config_version") val configVersion: String,
    @ColumnInfo(name = "sha256_hash") val sha256Hash: String,
    @ColumnInfo(name = "payload_json") val payloadJson: String,
    @ColumnInfo(name = "fetched_at") val fetchedAt: Long,
    @ColumnInfo(name = "is_active") val isActive: Int = 1
)

@Entity(
    tableName = "dom_lobby_fingerprints",
    primaryKeys = ["provider_id", "game_id"]
)
data class DomLobbyFingerprintEntity(
    @ColumnInfo(name = "provider_id") val providerId: String,
    @ColumnInfo(name = "game_id") val gameId: String,
    @ColumnInfo(name = "lobby_url_pattern") val lobbyUrlPattern: String,
    @ColumnInfo(name = "css_selector") val cssSelector: String,
    @ColumnInfo(name = "text_match") val textMatch: String,
    @ColumnInfo(name = "success_count") val successCount: Int = 1,
    @ColumnInfo(name = "last_verified_at") val lastVerifiedAt: Long
)

@Entity(
    tableName = "saved_logins",
    indices = [
        Index(value = ["domain"], name = "idx_saved_logins_domain"),
        Index(value = ["domain", "username"], unique = true, name = "idx_saved_logins_domain_user")
    ]
)
data class SavedLoginEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "provider_id") val providerId: String,
    val domain: String,
    val label: String,
    val username: String,
    @ColumnInfo(name = "password_ct") val passwordCt: String,
    @ColumnInfo(name = "password_iv") val passwordIv: String,
    @ColumnInfo(name = "updated_at") val updatedAt: Long
)

