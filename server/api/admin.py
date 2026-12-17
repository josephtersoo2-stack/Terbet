from datetime import timedelta

from django.contrib import admin, messages
from django.core.cache import cache
from django.utils import timezone
from unfold.admin import ModelAdmin

from api.models import (
    OTA_SELECTOR_CACHE_KEY,
    AiDecisionLog,
    AiEpisodicMemory,
    AiPromptConfig,
    AppClientConfig,
    AppRelease,
    BotLiveSession,
    CloudBetLedger,
    CloudSportsbook,
    CloudStrategy,
    CloudTarget,
    CloudTargetSplit,
    OtaSelector,
    RemoteCommandLog,
    SubscriptionPlan,
    SystemException,
    UserDevice,
    UserOrchestratorConfig,
    UserPrivateFile,
    UserProfile,
    UserSubscription,
)
from api.services.entitlement import (
    ENTITLED_STATUSES,
    SeatCapExceededError,
    activate_or_extend_subscription,
    enforce_seat_cap,
)


@admin.register(UserProfile)
class UserProfileAdmin(ModelAdmin):
    list_display = (
        "user",
        "phone_number",
        "ai_calls_used_today",
        "ai_calls_reset_date",
        "updated_at",
    )
    search_fields = ("user__username", "user__email", "phone_number")
    readonly_fields = ("created_at", "updated_at")


@admin.register(SubscriptionPlan)
class SubscriptionPlanAdmin(ModelAdmin):
    list_display = (
        "name",
        "monthly_price_ngn",
        "max_devices",
        "ai_daily_call_limit",
        "daily_usd_cap_per_user",
        "is_active",
    )
    list_filter = ("is_active",)
    search_fields = ("name",)


@admin.register(UserSubscription)
class UserSubscriptionAdmin(ModelAdmin):
    list_display = (
        "user",
        "plan",
        "status",
        "current_period_start",
        "current_period_end",
        "is_entitled_badge",
        "updated_at",
    )
    list_filter = ("status", "plan")
    search_fields = (
        "user__username",
        "user__email",
        "paystack_customer_code",
        "paystack_subscription_code",
    )
    readonly_fields = ("updated_at",)
    actions = ["extend_30_days_activate", "suspend_accounts", "mark_grace_period"]

    @admin.display(boolean=True, description="Entitled")
    def is_entitled_badge(self, obj: UserSubscription) -> bool:
        return obj.is_entitled

    def save_model(self, request, obj: UserSubscription, form, change):
        if obj.status in ENTITLED_STATUSES:
            try:
                enforce_seat_cap(excluding_subscription_id=obj.pk if change else None)
            except SeatCapExceededError as exc:
                messages.error(request, str(exc))
                return
        super().save_model(request, obj, form, change)

    @admin.action(description="Extend +30 Days (Activate)")
    def extend_30_days_activate(self, request, queryset):
        activated = 0
        blocked = 0
        for sub in queryset.select_related("user", "plan"):
            try:
                activate_or_extend_subscription(sub, days=30)
                activated += 1
            except SeatCapExceededError:
                blocked += 1
        if activated:
            self.message_user(
                request,
                f"Activated / extended {activated} subscription(s) by 30 days.",
                level=messages.SUCCESS,
            )
        if blocked:
            self.message_user(
                request,
                f"Skipped {blocked} subscription(s): 100-seat active subscriber cap reached.",
                level=messages.ERROR,
            )

    @admin.action(description="Suspend Account")
    def suspend_accounts(self, request, queryset):
        updated = queryset.update(status="SUSPENDED", updated_at=timezone.now())
        self.message_user(
            request,
            f"Suspended {updated} subscription(s).",
            level=messages.WARNING,
        )

    @admin.action(description="Mark Grace Period")
    def mark_grace_period(self, request, queryset):
        updated = 0
        blocked = 0
        now = timezone.now()
        grace_end = now + timedelta(days=3)
        for sub in queryset:
            if sub.status not in ENTITLED_STATUSES:
                try:
                    enforce_seat_cap(excluding_subscription_id=sub.pk)
                except SeatCapExceededError:
                    blocked += 1
                    continue
            sub.status = "GRACE_PERIOD"
            if not sub.current_period_end or sub.current_period_end < now:
                sub.current_period_end = grace_end
            sub.save(update_fields=["status", "current_period_end", "updated_at"])
            updated += 1
        if updated:
            self.message_user(
                request,
                f"Moved {updated} subscription(s) to GRACE_PERIOD.",
                level=messages.INFO,
            )
        if blocked:
            self.message_user(
                request,
                f"Skipped {blocked} subscription(s): active subscriber seat cap reached.",
                level=messages.ERROR,
            )


@admin.register(UserDevice)
class UserDeviceAdmin(ModelAdmin):
    list_display = (
        "user",
        "device_uuid",
        "device_model",
        "android_version",
        "app_version_code",
        "is_active",
        "last_active_at",
    )
    list_filter = ("is_active",)
    search_fields = ("user__username", "device_uuid", "device_model")
    readonly_fields = ("created_at", "last_active_at")
    actions = ["reset_unbind_devices"]

    @admin.action(description="Reset / Unbind Device")
    def reset_unbind_devices(self, request, queryset):
        updated = queryset.update(is_active=False)
        self.message_user(
            request,
            f"Unbound {updated} device(s). Subscriber(s) can now log in from a new phone.",
            level=messages.SUCCESS,
        )


@admin.register(OtaSelector)
class OtaSelectorAdmin(ModelAdmin):
    list_display = (
        "config_version",
        "min_app_version_code",
        "is_active",
        "short_sha256",
        "updated_at",
    )
    list_filter = ("is_active",)
    search_fields = ("config_version", "notes", "sha256")
    readonly_fields = ("sha256", "updated_at")
    actions = ["activate_selected_selector"]

    @admin.display(description="SHA-256")
    def short_sha256(self, obj: OtaSelector) -> str:
        return f"{obj.sha256[:12]}…" if obj.sha256 else "—"

    @admin.action(description="Activate Selected Selector")
    def activate_selected_selector(self, request, queryset):
        if queryset.count() != 1:
            self.message_user(
                request,
                "Please select exactly ONE OTA selector bundle to activate.",
                level=messages.ERROR,
            )
            return
        selector = queryset.first()
        OtaSelector.objects.exclude(pk=selector.pk).filter(is_active=True).update(
            is_active=False
        )
        selector.is_active = True
        selector.save()
        cache.delete(OTA_SELECTOR_CACHE_KEY)
        self.message_user(
            request,
            f"Activated OTA selector {selector.config_version} and cleared Redis cache.",
            level=messages.SUCCESS,
        )


@admin.register(AppRelease)
class AppReleaseAdmin(ModelAdmin):
    list_display = (
        "version_code",
        "version_name",
        "is_mandatory",
        "is_active",
        "created_at",
    )
    list_filter = ("is_active", "is_mandatory")
    search_fields = ("version_name", "apk_sha256", "changelog")
    readonly_fields = ("created_at",)


@admin.register(SystemException)
class SystemExceptionAdmin(ModelAdmin):
    list_display = (
        "error_type",
        "provider_id",
        "game_id",
        "user",
        "device_uuid",
        "app_version",
        "created_at",
    )
    list_filter = ("error_type", "provider_id", "game_id")
    search_fields = ("device_uuid", "provider_id", "game_id", "message", "user__username")
    readonly_fields = ("id", "created_at")


@admin.register(CloudBetLedger)
class CloudBetLedgerAdmin(ModelAdmin):
    list_display = (
        "id",
        "user",
        "execution_mode",
        "provider_id",
        "game_id",
        "strategy_name",
        "stake",
        "target_odds",
        "crash_multiplier",
        "result",
        "pnl",
        "balance_after",
        "timestamp",
    )
    list_filter = ("execution_mode", "result", "provider_id", "game_id")
    search_fields = (
        "user__username",
        "provider_id",
        "game_id",
        "execution_mode",
        "strategy_name",
        "id",
    )
    readonly_fields = [field.name for field in CloudBetLedger._meta.fields]

    def has_add_permission(self, request) -> bool:
        return False

    def has_change_permission(self, request, obj=None) -> bool:
        return False


@admin.register(CloudSportsbook)
class CloudSportsbookAdmin(ModelAdmin):
    list_display = ("id", "user", "provider_id", "name", "is_custom", "updated_at")
    list_filter = ("is_custom", "provider_id")
    search_fields = ("user__username", "provider_id", "name", "base_url")


@admin.register(CloudStrategy)
class CloudStrategyAdmin(ModelAdmin):
    list_display = (
        "id",
        "user",
        "name",
        "strategy_type",
        "progression_mode",
        "bet_panel_index",
        "cold_pause_enabled",
        "is_deleted",
        "updated_at",
    )
    list_filter = ("strategy_type", "progression_mode", "cold_pause_enabled", "is_deleted")
    search_fields = ("user__username", "name", "strategy_type", "progression_mode")


@admin.register(CloudTarget)
class CloudTargetAdmin(ModelAdmin):
    list_display = (
        "id",
        "user",
        "title",
        "timeframe",
        "target_amount",
        "current_amount",
        "global_stop_loss",
        "slice_lock_enabled",
        "status",
        "updated_at",
    )
    list_filter = ("timeframe", "status", "slice_lock_enabled", "session_pacing_enabled")
    search_fields = ("user__username", "title", "id")


@admin.register(CloudTargetSplit)
class CloudTargetSplitAdmin(ModelAdmin):
    list_display = (
        "id",
        "user",
        "target",
        "provider_id",
        "game_id",
        "allocated_amount",
        "current_amount",
        "reference_wallet",
        "account_daily_stop_loss",
        "is_slice_locked",
        "status",
    )
    list_filter = ("status", "is_slice_locked", "provider_id", "game_id")
    search_fields = ("user__username", "provider_id", "game_id", "strategy_id")


@admin.register(UserPrivateFile)
class UserPrivateFileAdmin(ModelAdmin):
    list_display = (
        "original_filename",
        "user",
        "category",
        "mime_type",
        "size_bytes",
        "created_at",
    )
    list_filter = ("category", "mime_type")
    search_fields = ("user__username", "original_filename", "sha256")
    readonly_fields = (
        "id",
        "relative_path",
        "mime_type",
        "size_bytes",
        "sha256",
        "created_at",
    )


@admin.register(BotLiveSession)
class BotLiveSessionAdmin(ModelAdmin):
    list_display = (
        "user",
        "device",
        "status",
        "arbitration_mode",
        "execution_mode",
        "provider_id",
        "game_id",
        "strategy_name",
        "current_step",
        "live_balance",
        "fleet_pnl",
        "session_profit",
        "last_heartbeat_at",
    )
    list_filter = ("status", "arbitration_mode", "execution_mode", "provider_id", "game_id")
    search_fields = ("user__username", "device__device_uuid", "provider_id", "game_id", "strategy_name")
    readonly_fields = ("last_heartbeat_at",)


@admin.register(RemoteCommandLog)
class RemoteCommandLogAdmin(ModelAdmin):
    list_display = (
        "command",
        "target_device",
        "issued_by",
        "acknowledged",
        "created_at",
    )
    list_filter = ("command", "acknowledged")
    search_fields = ("target_device__device_uuid", "target_device__user__username", "issued_by__username")
    readonly_fields = ("id", "created_at")


@admin.register(AiPromptConfig)
class AiPromptConfigAdmin(ModelAdmin):
    list_display = (
        "name",
        "is_active",
        "prefer_free_models",
        "fast_decision_primary",
        "fast_decision_free_fallback",
        "planner_primary",
        "min_dwell_rounds_before_switch",
        "max_wallet_risk_percent",
        "updated_at",
    )
    list_filter = ("is_active", "prefer_free_models")
    search_fields = (
        "name",
        "fast_decision_primary",
        "fast_decision_free_fallback",
        "planner_primary",
        "planner_free_fallback",
    )
    readonly_fields = ("updated_at",)
    fieldsets = (
        (
            "Activation & Cost Mode",
            {"fields": ("name", "is_active", "prefer_free_models", "updated_at")},
        ),
        (
            "Multi-Provider Routing (google:<model> | openrouter:<org/model> | tokenrouter:<org/model>)",
            {
                "description": (
                    "Supported free model specs ($0.00): "
                    "tokenrouter:z-ai/glm-5.3-free, "
                    "tokenrouter:deepseek/deepseek-v4.1-flash-1017-free, "
                    "tokenrouter:deepseek/deepseek-v4-pro-0813-free, "
                    "tokenrouter:qwen/qwen3.8-max-free, "
                    "tokenrouter:nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free, "
                    "openrouter:openrouter/free."
                ),
                "fields": (
                    "fast_decision_primary",
                    "fast_decision_fallback",
                    "fast_decision_free_fallback",
                    "vision_navigator_primary",
                    "vision_navigator_fallback",
                    "vision_navigator_free_fallback",
                    "planner_primary",
                    "planner_fallback",
                    "planner_free_fallback",
                ),
            },
        ),
        (
            "System Prompts",
            {
                "fields": (
                    "planner_system_prompt",
                    "decision_system_prompt",
                    "vision_system_prompt",
                )
            },
        ),
        (
            "Global Safety Defaults",
            {
                "fields": (
                    "min_dwell_rounds_before_switch",
                    "max_wallet_risk_percent",
                )
            },
        ),
    )


@admin.register(AiDecisionLog)
class AiDecisionLogAdmin(ModelAdmin):
    list_display = (
        "created_at",
        "user",
        "task_type",
        "model_used",
        "was_blocked_by_risk_policy",
        "prompt_tokens",
        "completion_tokens",
        "estimated_cost_usd",
        "latency_ms",
    )
    list_filter = ("task_type", "was_blocked_by_risk_policy", "model_used")
    search_fields = ("user__username", "model_used", "risk_block_reason", "id")
    readonly_fields = [field.name for field in AiDecisionLog._meta.fields]

    def has_add_permission(self, request) -> bool:
        return False

    def has_change_permission(self, request, obj=None) -> bool:
        return False


@admin.register(AiEpisodicMemory)
class AiEpisodicMemoryAdmin(ModelAdmin):
    list_display = (
        "created_at",
        "user",
        "tab_id",
        "action_command",
        "outcome_pnl_ngn",
        "rounds_elapsed_after",
    )
    list_filter = ("action_command",)
    search_fields = ("user__username", "tab_id", "action_command", "reason")
    readonly_fields = ("id", "created_at")


@admin.register(AppClientConfig)
class AppClientConfigAdmin(ModelAdmin):
    list_display = (
        "show_homepage_on_app",
        "homepage_headline",
        "homepage_announcement",
        "updated_at",
    )
    readonly_fields = ("updated_at",)
    fieldsets = (
        (
            "Android App Homepage Visibility",
            {
                "fields": (
                    "show_homepage_on_app",
                    "homepage_headline",
                    "homepage_announcement",
                    "updated_at",
                )
            },
        ),
    )

    def has_add_permission(self, request) -> bool:
        return not AppClientConfig.objects.exists()

    def has_delete_permission(self, request, obj=None) -> bool:
        return False


@admin.register(UserOrchestratorConfig)
class UserOrchestratorConfigAdmin(ModelAdmin):
    list_display = (
        "user",
        "arbitration_mode",
        "max_concurrent_active_tabs",
        "deep_ladder_safety_enabled",
        "max_concurrent_deep_ladders",
        "fleet_daily_profit_target",
        "fleet_daily_stop_loss",
        "max_base_stake",
        "max_steps_ceiling",
        "updated_at",
    )
    list_filter = (
        "arbitration_mode",
        "deep_ladder_safety_enabled",
        "slice_lock_enabled",
        "session_pacing_enabled",
    )
    search_fields = ("user__username", "user__email", "arbitration_mode")
    readonly_fields = ("updated_at",)
    fieldsets = (
        (
            "Subscriber & Arbitration",
            {
                "fields": (
                    "user",
                    "arbitration_mode",
                    "max_concurrent_active_tabs",
                    "deep_ladder_safety_enabled",
                    "max_concurrent_deep_ladders",
                    "deep_ladder_step_threshold",
                    "dispatch_jitter_min_ms",
                    "dispatch_jitter_max_ms",
                    "signal_expiry_rounds",
                )
            },
        ),
        (
            "Fleet Portfolio & Session Pacing",
            {
                "fields": (
                    "fleet_daily_profit_target",
                    "fleet_daily_stop_loss",
                    "slice_lock_enabled",
                    "rebalance_on_account_stop",
                    "session_pacing_enabled",
                    "session_pacing_splits_json",
                    "inter_session_cooldown_minutes",
                )
            },
        ),
        (
            "Hard AI Risk Ceilings",
            {
                "fields": (
                    "max_steps_ceiling",
                    "max_base_stake",
                    "max_account_daily_stop_loss",
                    "max_fleet_daily_stop_loss",
                    "max_single_bet_cap",
                    "updated_at_ms",
                    "updated_at",
                )
            },
        ),
    )



