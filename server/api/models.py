from decimal import Decimal
import hashlib
import json
import uuid

from django.conf import settings
from django.core.cache import cache
from django.db import models
from django.utils import timezone

OTA_SELECTOR_CACHE_KEY = "ota_selector_latest"
APP_CLIENT_CONFIG_CACHE_KEY = "app_client_config_v1"


class UserProfile(models.Model):
    user = models.OneToOneField(
        settings.AUTH_USER_MODEL,
        on_delete=models.CASCADE,
        related_name="profile",
    )
    phone_number = models.CharField(max_length=32, blank=True, default="")
    ai_calls_used_today = models.PositiveIntegerField(default=0)
    ai_calls_reset_date = models.DateField(default=timezone.localdate)
    notes = models.TextField(blank=True, default="")
    created_at = models.DateTimeField(auto_now_add=True)
    updated_at = models.DateTimeField(auto_now=True)

    def remaining_daily_ai_quota(self, daily_limit: int) -> int:
        today = timezone.localdate()
        used = self.ai_calls_used_today if self.ai_calls_reset_date == today else 0
        return max(0, daily_limit - used)

    def __str__(self) -> str:
        return f"Profile({self.user.username})"


class SubscriptionPlan(models.Model):
    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    name = models.CharField(max_length=64, unique=True)
    monthly_price_ngn = models.DecimalField(
        max_digits=12,
        decimal_places=2,
        default=Decimal("0.00"),
    )
    max_devices = models.PositiveSmallIntegerField(default=1)
    ai_daily_call_limit = models.PositiveIntegerField(default=100)
    daily_usd_cap_per_user = models.DecimalField(
        max_digits=6,
        decimal_places=4,
        default=Decimal("0.5000"),
    )
    is_active = models.BooleanField(default=True)

    def __str__(self) -> str:
        return f"{self.name} (₦{self.monthly_price_ngn}/mo)"


class UserSubscription(models.Model):
    STATUS_CHOICES = [
        ("ACTIVE", "Active"),
        ("GRACE_PERIOD", "Grace Period"),
        ("EXPIRED", "Expired"),
        ("SUSPENDED", "Suspended"),
    ]
    user = models.OneToOneField(
        settings.AUTH_USER_MODEL,
        on_delete=models.CASCADE,
        related_name="subscription",
    )
    plan = models.ForeignKey(SubscriptionPlan, on_delete=models.PROTECT)
    status = models.CharField(
        max_length=16,
        choices=STATUS_CHOICES,
        default="ACTIVE",
        db_index=True,
    )
    current_period_start = models.DateTimeField(default=timezone.now)
    current_period_end = models.DateTimeField(db_index=True)
    paystack_customer_code = models.CharField(max_length=64, blank=True, default="")
    paystack_subscription_code = models.CharField(max_length=64, blank=True, default="")
    updated_at = models.DateTimeField(auto_now=True)

    @property
    def is_entitled(self) -> bool:
        return (
            self.status in ("ACTIVE", "GRACE_PERIOD")
            and self.current_period_end >= timezone.now()
        )

    def __str__(self) -> str:
        return f"{self.user.username} — {self.status}"


class UserDevice(models.Model):
    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    user = models.ForeignKey(
        settings.AUTH_USER_MODEL,
        on_delete=models.CASCADE,
        related_name="devices",
    )
    device_uuid = models.CharField(max_length=64, db_index=True)
    device_model = models.CharField(max_length=128, blank=True, default="")
    android_version = models.CharField(max_length=32, blank=True, default="")
    app_version_code = models.PositiveIntegerField(default=1)
    is_active = models.BooleanField(default=True)
    last_active_at = models.DateTimeField(auto_now=True)
    created_at = models.DateTimeField(auto_now_add=True)

    class Meta:
        unique_together = ("user", "device_uuid")

    def __str__(self) -> str:
        state = "active" if self.is_active else "inactive"
        return f"{self.user.username} • {self.device_uuid} ({state})"


class CloudSportsbook(models.Model):
    id = models.CharField(max_length=64, primary_key=True)
    user = models.ForeignKey(
        settings.AUTH_USER_MODEL,
        on_delete=models.CASCADE,
        related_name="sportsbooks",
    )
    provider_id = models.CharField(max_length=64)
    name = models.CharField(max_length=128)
    base_url = models.URLField(max_length=512)
    is_custom = models.BooleanField(default=False)
    updated_at = models.BigIntegerField()

    def __str__(self) -> str:
        return f"{self.user.username}: {self.name} ({self.provider_id})"


class CloudStrategy(models.Model):
    PROGRESSION_MODE_CHOICES = [
        ("UNIFORM_MULTIPLIER", "Uniform Multiplier"),
        ("BREAK_EVEN_EXACT", "Break-Even Exact"),
        ("ASYMMETRIC_SPLIT", "Asymmetric Split"),
        ("CUSTOM_STEP_TABLE", "Custom Step Table"),
    ]

    id = models.CharField(max_length=64, primary_key=True)
    user = models.ForeignKey(
        settings.AUTH_USER_MODEL,
        on_delete=models.CASCADE,
        related_name="strategies",
    )
    name = models.CharField(max_length=128)
    strategy_type = models.CharField(max_length=32)
    progression_mode = models.CharField(
        max_length=32,
        choices=PROGRESSION_MODE_CHOICES,
        default="UNIFORM_MULTIPLIER",
    )
    bet_panel_index = models.PositiveSmallIntegerField(default=1)
    cold_pause_enabled = models.BooleanField(default=True)
    cold_pause_after_step = models.PositiveSmallIntegerField(default=3)
    config_json = models.JSONField()
    is_deleted = models.BooleanField(default=False)
    updated_at = models.BigIntegerField(db_index=True)

    class Meta:
        verbose_name_plural = "Cloud strategies"

    def __str__(self) -> str:
        return f"{self.user.username}: {self.name} ({self.strategy_type})"


class CloudTarget(models.Model):
    id = models.CharField(max_length=64, primary_key=True)
    user = models.ForeignKey(
        settings.AUTH_USER_MODEL,
        on_delete=models.CASCADE,
        related_name="targets",
    )
    title = models.CharField(max_length=128, blank=True, default="")
    timeframe = models.CharField(max_length=16, db_index=True)
    target_amount = models.DecimalField(max_digits=14, decimal_places=2)
    current_amount = models.DecimalField(
        max_digits=14,
        decimal_places=2,
        default=Decimal("0.00"),
    )
    global_stop_loss = models.DecimalField(max_digits=14, decimal_places=2)
    slice_lock_enabled = models.BooleanField(default=True)
    rebalance_on_account_stop = models.BooleanField(default=False)
    session_pacing_enabled = models.BooleanField(default=False)
    inter_session_cooldown_minutes = models.PositiveSmallIntegerField(default=45)
    start_time = models.BigIntegerField()
    end_time = models.BigIntegerField()
    status = models.CharField(max_length=16, default="ACTIVE")
    updated_at = models.BigIntegerField(db_index=True)

    def __str__(self) -> str:
        return f"{self.user.username}: {self.timeframe} ({self.status})"


class CloudTargetSplit(models.Model):
    id = models.CharField(max_length=64, primary_key=True)
    target = models.ForeignKey(
        CloudTarget,
        on_delete=models.CASCADE,
        related_name="splits",
    )
    user = models.ForeignKey(
        settings.AUTH_USER_MODEL,
        on_delete=models.CASCADE,
        related_name="target_splits",
    )
    provider_id = models.CharField(max_length=64)
    game_id = models.CharField(max_length=64)
    allocated_amount = models.DecimalField(max_digits=14, decimal_places=2)
    current_amount = models.DecimalField(
        max_digits=14,
        decimal_places=2,
        default=Decimal("0.00"),
    )
    reference_wallet = models.DecimalField(
        max_digits=14,
        decimal_places=2,
        default=Decimal("50000.00"),
    )
    account_daily_stop_loss = models.DecimalField(
        max_digits=14,
        decimal_places=2,
        default=Decimal("18500.00"),
    )
    strategy_id = models.CharField(max_length=64)
    status = models.CharField(max_length=16, default="WAITING")
    auto_lock_on_hit = models.BooleanField(default=True)
    is_slice_locked = models.BooleanField(default=False)
    updated_at = models.BigIntegerField()

    def __str__(self) -> str:
        return f"{self.provider_id}/{self.game_id} ({self.status})"


class CloudBetLedger(models.Model):
    id = models.CharField(max_length=64, primary_key=True)
    user = models.ForeignKey(
        settings.AUTH_USER_MODEL,
        on_delete=models.CASCADE,
        related_name="bet_ledger",
    )
    tab_id = models.CharField(max_length=64)
    provider_id = models.CharField(max_length=64, db_index=True)
    game_id = models.CharField(max_length=64, db_index=True)
    strategy_id = models.CharField(max_length=64)
    strategy_name = models.CharField(max_length=128)
    target_split_id = models.CharField(max_length=64, null=True, blank=True)
    execution_mode = models.CharField(max_length=8, db_index=True)
    timestamp = models.BigIntegerField(db_index=True)
    stake = models.DecimalField(max_digits=14, decimal_places=2)
    target_odds = models.DecimalField(max_digits=10, decimal_places=2)
    crash_multiplier = models.DecimalField(max_digits=10, decimal_places=2)
    result = models.CharField(max_length=8)
    pnl = models.DecimalField(max_digits=14, decimal_places=2)
    balance_after = models.DecimalField(max_digits=14, decimal_places=2)
    martingale_step = models.PositiveSmallIntegerField(default=1)

    class Meta:
        indexes = [
            models.Index(
                fields=["user", "execution_mode", "timestamp"],
                name="idx_ledger_user_mode_ts",
            ),
        ]

    def __str__(self) -> str:
        return f"{self.user.username} {self.execution_mode} {self.result} ({self.pnl})"


class UserPrivateFile(models.Model):
    CATEGORY_CHOICES = [
        ("CSV_EXPORT", "CSV Ledger Export"),
        ("STRATEGY_BACKUP", "Encrypted Strategy Backup"),
        ("DOM_DUMP", "DOM / Crash Diagnostic Dump"),
    ]
    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    user = models.ForeignKey(
        settings.AUTH_USER_MODEL,
        on_delete=models.CASCADE,
        related_name="private_files",
    )
    category = models.CharField(max_length=32, choices=CATEGORY_CHOICES, db_index=True)
    original_filename = models.CharField(max_length=255)
    relative_path = models.CharField(max_length=512, unique=True)
    mime_type = models.CharField(max_length=128)
    size_bytes = models.PositiveBigIntegerField()
    sha256 = models.CharField(max_length=64)
    created_at = models.DateTimeField(auto_now_add=True)

    def __str__(self) -> str:
        return f"{self.user.username}: {self.original_filename} ({self.category})"


class OtaSelector(models.Model):
    config_version = models.CharField(max_length=32, unique=True)
    min_app_version_code = models.PositiveIntegerField(default=1)
    payload_json = models.JSONField()
    sha256 = models.CharField(max_length=64, editable=False)
    is_active = models.BooleanField(default=False, db_index=True)
    notes = models.TextField(blank=True, default="")
    updated_at = models.DateTimeField(auto_now=True)

    def save(self, *args, **kwargs):
        canonical = json.dumps(
            self.payload_json,
            sort_keys=True,
            separators=(",", ":"),
        ).encode("utf-8")
        self.sha256 = hashlib.sha256(canonical).hexdigest()
        if self.is_active:
            OtaSelector.objects.exclude(pk=self.pk).filter(is_active=True).update(
                is_active=False
            )
        super().save(*args, **kwargs)
        cache.delete(OTA_SELECTOR_CACHE_KEY)

    def __str__(self) -> str:
        badge = "ACTIVE" if self.is_active else "INACTIVE"
        return f"OTA {self.config_version} [{badge}]"


class AppRelease(models.Model):
    version_code = models.PositiveIntegerField(unique=True)
    version_name = models.CharField(max_length=32)
    apk_download_url = models.URLField(max_length=512)
    apk_sha256 = models.CharField(max_length=64)
    is_mandatory = models.BooleanField(default=False)
    changelog = models.TextField(blank=True, default="")
    is_active = models.BooleanField(default=True)
    created_at = models.DateTimeField(auto_now_add=True)

    def __str__(self) -> str:
        return f"v{self.version_name} ({self.version_code})"


class SystemException(models.Model):
    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    user = models.ForeignKey(
        settings.AUTH_USER_MODEL,
        on_delete=models.SET_NULL,
        null=True,
        blank=True,
    )
    device_uuid = models.CharField(max_length=64, db_index=True)
    error_type = models.CharField(max_length=32, db_index=True)
    provider_id = models.CharField(max_length=64, blank=True, default="")
    game_id = models.CharField(max_length=64, blank=True, default="")
    app_version = models.CharField(max_length=32, blank=True, default="")
    message = models.TextField()
    diagnostic_json = models.JSONField(null=True, blank=True)
    created_at = models.DateTimeField(auto_now_add=True, db_index=True)

    def __str__(self) -> str:
        return f"[{self.error_type}] {self.provider_id}/{self.game_id} ({self.device_uuid})"


class BotLiveSession(models.Model):
    """Stores the latest real-time snapshot per user device for instant dashboard hydration."""

    STATUS_CHOICES = [
        ("ONLINE_IDLE", "Online (Idle)"),
        ("RUNNING", "Running"),
        ("PAUSED", "Paused"),
        ("DESYNC_HOLD", "Desync Hold"),
        ("ERROR", "Error"),
        ("OFFLINE", "Offline"),
    ]
    user = models.ForeignKey(
        settings.AUTH_USER_MODEL,
        on_delete=models.CASCADE,
        related_name="live_sessions",
    )
    device = models.OneToOneField(
        UserDevice,
        on_delete=models.CASCADE,
        related_name="live_session",
    )
    status = models.CharField(
        max_length=16,
        choices=STATUS_CHOICES,
        default="OFFLINE",
        db_index=True,
    )
    provider_id = models.CharField(max_length=64, blank=True, default="")
    game_id = models.CharField(max_length=64, blank=True, default="")
    strategy_name = models.CharField(max_length=128, blank=True, default="")
    execution_mode = models.CharField(max_length=8, default="PAPER")
    current_step = models.PositiveSmallIntegerField(default=1)
    max_steps = models.PositiveSmallIntegerField(default=6)
    live_balance = models.DecimalField(
        max_digits=14,
        decimal_places=2,
        default=Decimal("0.00"),
    )
    session_profit = models.DecimalField(
        max_digits=14,
        decimal_places=2,
        default=Decimal("0.00"),
    )
    open_tabs_count = models.PositiveSmallIntegerField(default=0)
    arbitration_mode = models.CharField(
        max_length=32,
        blank=True,
        default="PARALLEL_PER_WALLET",
    )
    fleet_pnl = models.DecimalField(
        max_digits=14,
        decimal_places=2,
        default=Decimal("0.00"),
    )
    fleet_stop_loss_remaining = models.DecimalField(
        max_digits=14,
        decimal_places=2,
        default=Decimal("37000.00"),
    )
    tab_summaries_json = models.JSONField(default=list, blank=True)
    last_event_text = models.CharField(max_length=255, blank=True, default="")
    last_heartbeat_at = models.DateTimeField(auto_now=True, db_index=True)

    def __str__(self) -> str:
        return f"{self.user.username} • {self.device.device_uuid} [{self.status}]"


class RemoteCommandLog(models.Model):
    """Audit trail of every 2-way remote command sent from Admin Dashboard to a subscriber device."""

    COMMAND_CHOICES = [
        ("REMOTE_PAUSE", "Remote Pause"),
        ("REMOTE_EMERGENCY_STOP", "Remote Emergency Stop"),
        ("PAUSE_SINGLE_TAB", "Pause Single Tab"),
        ("RESET_TAB_STEP", "Reset Tab Step"),
        ("FORCE_FLEET_PAUSE", "Force Fleet Pause"),
        ("PUSH_OTA_SELECTOR", "Push OTA Selector"),
        ("FORCE_LOGOUT", "Force Logout"),
    ]
    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    issued_by = models.ForeignKey(
        settings.AUTH_USER_MODEL,
        on_delete=models.SET_NULL,
        null=True,
        blank=True,
        related_name="issued_commands",
    )
    target_device = models.ForeignKey(
        UserDevice,
        on_delete=models.CASCADE,
        related_name="remote_commands",
    )
    command = models.CharField(max_length=32, choices=COMMAND_CHOICES)
    payload_json = models.JSONField(default=dict, blank=True)
    acknowledged = models.BooleanField(default=False)
    created_at = models.DateTimeField(auto_now_add=True)

    def __str__(self) -> str:
        return f"{self.command} -> {self.target_device.device_uuid}"


class AiPromptConfig(models.Model):
    """Singleton-style live configuration editable in Django Unfold without redeploying."""

    name = models.CharField(max_length=64, unique=True, default="default")
    is_active = models.BooleanField(default=True, db_index=True)

    # Multi-Provider Model Routing (format: 'google:<model>', 'openrouter:<org/model>', or 'tokenrouter:<org/model>')
    prefer_free_models = models.BooleanField(
        default=False,
        help_text="When enabled, route to the free fallback model first ($0.00) before paid providers.",
    )
    fast_decision_primary = models.CharField(
        max_length=128,
        default="google:gemini-2.5-flash",
    )
    fast_decision_fallback = models.CharField(
        max_length=128,
        default="openrouter:google/gemini-2.5-flash",
    )
    fast_decision_free_fallback = models.CharField(
        max_length=128,
        blank=True,
        default="tokenrouter:z-ai/glm-5.3-free",
    )
    vision_navigator_primary = models.CharField(
        max_length=128,
        default="google:gemini-3.8-flash",
    )
    vision_navigator_fallback = models.CharField(
        max_length=128,
        default="google:gemini-flash-latest",
    )
    vision_navigator_free_fallback = models.CharField(
        max_length=128,
        blank=True,
        default="google:gemini-3.8-flash",
    )
    planner_primary = models.CharField(
        max_length=128,
        default="google:gemini-2.5-pro",
    )
    planner_fallback = models.CharField(
        max_length=128,
        default="openrouter:google/gemini-2.5-pro",
    )
    planner_free_fallback = models.CharField(
        max_length=128,
        blank=True,
        default="tokenrouter:deepseek/deepseek-v4.1-flash-1017-free",
    )

    # Editable System Prompts
    planner_system_prompt = models.TextField(
        default=(
            "You are TerBet's risk-first portfolio planner. Propose realistic, bankroll-safe "
            "daily targets and game splits using only the subscriber's available strategies "
            "and wallets. Never exceed the configured maximum wallet risk percentage."
        ),
    )
    decision_system_prompt = models.TextField(
        default=(
            "You are TerBet's mid-game strategy orchestrator. Analyze open tabs, recent "
            "crash multipliers, episodic memory, and user steering notes to choose the safest "
            "next MidGameAction. Prefer HOLD over unnecessary tab switching."
        ),
    )
    vision_system_prompt = models.TextField(
        default=(
            "You are TerBet's visual lobby navigator. Inspect the screenshot to reach the "
            "requested crash game or dismiss promo popups. Return normalized 0..1000 "
            "coordinates and abort immediately if login or captcha is required."
        ),
    )

    # Global Safety Defaults
    min_dwell_rounds_before_switch = models.PositiveSmallIntegerField(default=10)
    max_wallet_risk_percent = models.PositiveSmallIntegerField(default=30)
    updated_at = models.DateTimeField(auto_now=True)

    class Meta:
        verbose_name = "AI prompt config"
        verbose_name_plural = "AI prompt configs"

    def save(self, *args, **kwargs):
        if self.is_active:
            qs = AiPromptConfig.objects.filter(is_active=True)
            if self.pk is not None:
                qs = qs.exclude(pk=self.pk)
            qs.update(is_active=False)
        super().save(*args, **kwargs)

    def __str__(self) -> str:
        badge = "ACTIVE" if self.is_active else "INACTIVE"
        return f"AiPromptConfig({self.name}) [{badge}]"


class AiDecisionLog(models.Model):
    """Full audit trail of every AI call, token usage, exact USD cost, and risk-validator outcome."""

    TASK_CHOICES = [
        ("PLAN", "Goal Planner"),
        ("DECIDE", "Mid-Game Decision"),
        ("VISION", "Vision Navigator"),
        ("CHAT", "Agent Chat"),
    ]
    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    user = models.ForeignKey(
        settings.AUTH_USER_MODEL,
        on_delete=models.CASCADE,
        related_name="ai_logs",
    )
    task_type = models.CharField(
        max_length=16,
        choices=TASK_CHOICES,
        db_index=True,
    )
    model_used = models.CharField(max_length=128)
    input_summary_json = models.JSONField(default=dict)
    raw_action_json = models.JSONField(default=dict)
    final_action_json = models.JSONField(default=dict)
    was_blocked_by_risk_policy = models.BooleanField(default=False, db_index=True)
    risk_block_reason = models.CharField(max_length=255, blank=True, default="")
    prompt_tokens = models.PositiveIntegerField(default=0)
    completion_tokens = models.PositiveIntegerField(default=0)
    estimated_cost_usd = models.DecimalField(
        max_digits=10,
        decimal_places=6,
        default=Decimal("0.000000"),
    )
    latency_ms = models.PositiveIntegerField(default=0)
    created_at = models.DateTimeField(auto_now_add=True, db_index=True)

    class Meta:
        verbose_name = "AI decision log"
        verbose_name_plural = "AI decision logs"

    def __str__(self) -> str:
        blocked = " [BLOCKED]" if self.was_blocked_by_risk_policy else ""
        return f"{self.user.username} • {self.task_type} ({self.model_used}){blocked}"


class AiEpisodicMemory(models.Model):
    """Stores the last N agent decisions & their actual Naira outcome to prevent flip-flopping."""

    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    user = models.ForeignKey(
        settings.AUTH_USER_MODEL,
        on_delete=models.CASCADE,
        related_name="ai_memories",
    )
    tab_id = models.CharField(max_length=64, blank=True, default="")
    action_command = models.CharField(max_length=32)
    reason = models.CharField(max_length=255)
    outcome_pnl_ngn = models.DecimalField(
        max_digits=14,
        decimal_places=2,
        null=True,
        blank=True,
    )
    rounds_elapsed_after = models.PositiveIntegerField(default=0)
    created_at = models.DateTimeField(auto_now_add=True, db_index=True)

    class Meta:
        verbose_name = "AI episodic memory"
        verbose_name_plural = "AI episodic memories"

    def __str__(self) -> str:
        return f"{self.user.username} • {self.action_command} ({self.tab_id or 'global'})"


class AppClientConfig(models.Model):
    """Singleton remote UI configuration for the TerBet Android app (e.g. homepage visibility)."""

    show_homepage_on_app = models.BooleanField(
        default=True,
        help_text=(
            "When enabled, displays the interactive TerBet Homepage in the Android app. "
            "When disabled, the app opens straight into Sign In or the Trading Dashboard."
        ),
    )
    homepage_headline = models.CharField(
        max_length=120,
        default="Precision Autonomous Trading Desk",
        help_text="Primary editorial headline shown on the Android app homepage.",
    )
    homepage_announcement = models.CharField(
        max_length=240,
        blank=True,
        default="",
        help_text="Optional short live ticker notice shown on the Android homepage.",
    )
    updated_at = models.DateTimeField(auto_now=True)

    class Meta:
        verbose_name = "App client config"
        verbose_name_plural = "App client config"

    @classmethod
    def get_solo(cls) -> "AppClientConfig":
        obj = cls.objects.order_by("pk").first()
        if obj is not None:
            return obj
        return cls.objects.create()

    def save(self, *args, **kwargs):
        super().save(*args, **kwargs)
        cache.delete(APP_CLIENT_CONFIG_CACHE_KEY)

    def __str__(self) -> str:
        state = "VISIBLE" if self.show_homepage_on_app else "HIDDEN"
        return f"App Client Config (Homepage: {state})"


class UserOrchestratorConfig(models.Model):
    """Per-subscriber multi-tab orchestrator, portfolio pacing, and hard AI risk ceilings."""

    ARBITRATION_MODE_CHOICES = [
        ("PARALLEL_PER_WALLET", "Parallel Per Wallet"),
        ("HYBRID_STEP_HANDOVER", "Hybrid Step Handover"),
        ("STRICT_SINGLE_MUTEX", "Strict Single Mutex"),
    ]

    user = models.OneToOneField(
        settings.AUTH_USER_MODEL,
        on_delete=models.CASCADE,
        related_name="orchestrator_config",
    )
    arbitration_mode = models.CharField(
        max_length=32,
        choices=ARBITRATION_MODE_CHOICES,
        default="PARALLEL_PER_WALLET",
    )
    max_concurrent_active_tabs = models.PositiveSmallIntegerField(default=3)
    deep_ladder_safety_enabled = models.BooleanField(default=True)
    max_concurrent_deep_ladders = models.PositiveSmallIntegerField(default=2)
    deep_ladder_step_threshold = models.PositiveSmallIntegerField(default=4)
    dispatch_jitter_min_ms = models.PositiveIntegerField(default=50)
    dispatch_jitter_max_ms = models.PositiveIntegerField(default=150)
    signal_expiry_rounds = models.PositiveSmallIntegerField(default=1)

    fleet_daily_profit_target = models.DecimalField(
        max_digits=14,
        decimal_places=2,
        default=Decimal("5000.00"),
    )
    fleet_daily_stop_loss = models.DecimalField(
        max_digits=14,
        decimal_places=2,
        default=Decimal("37000.00"),
    )
    slice_lock_enabled = models.BooleanField(default=True)
    rebalance_on_account_stop = models.BooleanField(default=False)
    session_pacing_enabled = models.BooleanField(default=False)
    session_pacing_splits_json = models.JSONField(default=list, blank=True)
    inter_session_cooldown_minutes = models.PositiveSmallIntegerField(default=45)

    # Hard AI Risk Ceilings (non-bypassable without Co-Pilot approval)
    max_steps_ceiling = models.PositiveSmallIntegerField(default=6)
    max_base_stake = models.DecimalField(
        max_digits=12,
        decimal_places=2,
        default=Decimal("200.00"),
    )
    max_account_daily_stop_loss = models.DecimalField(
        max_digits=14,
        decimal_places=2,
        default=Decimal("18500.00"),
    )
    max_fleet_daily_stop_loss = models.DecimalField(
        max_digits=14,
        decimal_places=2,
        default=Decimal("37000.00"),
    )
    max_single_bet_cap = models.DecimalField(
        max_digits=14,
        decimal_places=2,
        null=True,
        blank=True,
        default=Decimal("15000.00"),
    )

    updated_at_ms = models.BigIntegerField(default=0)
    updated_at = models.DateTimeField(auto_now=True)

    class Meta:
        verbose_name = "User orchestrator config"
        verbose_name_plural = "User orchestrator configs"

    @classmethod
    def get_for_user(cls, user) -> "UserOrchestratorConfig":
        obj, _ = cls.objects.get_or_create(user=user)
        return obj

    def __str__(self) -> str:
        return (
            f"OrchestratorConfig({self.user.username}: {self.arbitration_mode}, "
            f"Fleet TP ₦{self.fleet_daily_profit_target}, SL ₦{self.fleet_daily_stop_loss})"
        )



