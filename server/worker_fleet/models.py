"""MySQL-compatible models for the TerBet VPS worker fleet control plane."""

from __future__ import annotations

from decimal import Decimal
import logging
import uuid

from django.conf import settings
from django.core.exceptions import ValidationError
from django.core.files.storage import FileSystemStorage
from django.db import models, transaction
from django.utils import timezone

from api.realtime.publisher import get_realtime_publisher
from terbet_risk_core import (
    BackendCeilings,
    ColdWavePolicy,
    ConfigurationError,
    EffectiveRiskConfig,
    ProgressionError,
    ProviderMode,
    RiskConfig,
    WatchdogConfig,
    build_schedule,
    resolve_effective_config,
)

logger = logging.getLogger(__name__)

WORKER_FLEET_CHANNEL = "terbet:worker-fleet"

PROVIDER_CHOICES = [
    ("bcgame", "BC.Game"),
    ("football", "Football.com"),
    ("ilotbet", "iLotBet"),
]

PROVIDER_MODE_CHOICES = [
    (ProviderMode.OBSERVE_ONLY.value, "Observe Only"),
    (ProviderMode.PAPER.value, "Paper"),
    (ProviderMode.LIVE.value, "Live"),
]

WORKER_STATUS_CHOICES = [
    ("ONLINE", "Online"),
    ("OFFLINE", "Offline"),
    ("DEGRADED", "Degraded"),
]

COMMAND_STATUS_CHOICES = [
    ("PENDING", "Pending"),
    ("ACKED", "Acked"),
    ("REJECTED", "Rejected"),
    ("EXPIRED", "Expired"),
]

SNAPSHOT_REASON_CHOICES = [
    ("MANUAL", "Manual"),
    ("STEP4_PLUS", "Step 4+"),
    ("ERROR", "Error"),
    ("CAPTCHA", "CAPTCHA / Auth Wall"),
    ("STOP_LOSS", "Stop-Loss"),
]

MAX_SNAPSHOT_BYTES = 512 * 1024  # 512 KB cap
JPEG_MAGIC_BYTES = b"\xff\xd8\xff"


def get_snapshot_storage() -> FileSystemStorage:
    """Store diagnostic snapshots under PRIVATE_MEDIA_ROOT (never public_html)."""
    return FileSystemStorage(location=str(settings.PRIVATE_MEDIA_ROOT))


def validate_jpeg_snapshot(uploaded_file) -> None:
    """Validate snapshot is a JPEG image <= 512 KB."""
    if uploaded_file is None:
        return
    if uploaded_file.size > MAX_SNAPSHOT_BYTES:
        raise ValidationError(
            f"Snapshot exceeds max size of {MAX_SNAPSHOT_BYTES // 1024} KB "
            f"(got {uploaded_file.size} bytes)."
        )
    pos = uploaded_file.tell() if hasattr(uploaded_file, "tell") else 0
    header = uploaded_file.read(3)
    if hasattr(uploaded_file, "seek"):
        uploaded_file.seek(pos)
    if header != JPEG_MAGIC_BYTES:
        raise ValidationError("Snapshot image must be a valid JPEG file.")


def publish_fleet_event(event_name: str, data: dict) -> None:
    """Synchronously publish a fleet event via Ably REST (safe no-op if unconfigured)."""
    try:
        get_realtime_publisher().publish(WORKER_FLEET_CHANNEL, event_name, data)
    except Exception as exc:
        logger.warning("Failed to publish fleet event %s: %s", event_name, exc)


_POLICY_TRACKED_FIELDS = (
    # RiskConfig
    "base_stake",
    "progression_multiplier",
    "max_steps",
    "per_provider_profit_lock",
    "fleet_daily_profit_target",
    "account_daily_stop_loss",
    "fleet_daily_stop_loss",
    "max_concurrent_ladders",
    "max_deep_ladders_step4_plus",
    "deep_ladder_start_step",
    "trigger_threshold_multiplier",
    "auto_cashout_multiplier",
    "trigger_consecutive_rounds",
    "snapshot_auto_step_threshold",
    "timezone_name",
    # BackendCeilings
    "max_base_stake",
    "max_steps_ceiling",
    "max_single_bet_cap",
    "max_account_daily_stop_loss",
    "max_fleet_daily_stop_loss",
    "max_concurrent_ladders_ceiling",
    "max_deep_ladders_ceiling",
    # ColdWavePolicy
    "cold_wave_enabled",
    "cold_wave_trigger_step",
    "cold_wave_observation_window",
    "cold_wave_threshold",
    "cold_wave_min_cold_count",
    "cold_wave_pause_sec",
    "cold_wave_discard_triggers",
    "cold_wave_require_manual_resume",
    # WatchdogConfig
    "heartbeat_interval_sec",
    "worker_offline_threshold_sec",
    "ws_stale_threshold_sec",
    "connection_overlay_threshold_sec",
    "max_tab_reload_attempts",
    "reload_cooldown_sec",
    "is_active",
)


class WorkerFleetPolicy(models.Model):
    """100% admin-editable fleet risk, ceiling, cold-wave, and watchdog policy."""

    name = models.CharField(max_length=120, default="Default Fleet Policy")

    # RiskConfig fields (initial seed defaults; all admin-modifiable)
    base_stake = models.DecimalField(max_digits=14, decimal_places=2, default=Decimal("50.00"))
    progression_multiplier = models.DecimalField(max_digits=8, decimal_places=4, default=Decimal("3"))
    max_steps = models.PositiveSmallIntegerField(default=6)
    per_provider_profit_lock = models.DecimalField(max_digits=14, decimal_places=2, default=Decimal("1700.00"))
    fleet_daily_profit_target = models.DecimalField(max_digits=14, decimal_places=2, default=Decimal("5000.00"))
    account_daily_stop_loss = models.DecimalField(max_digits=14, decimal_places=2, default=Decimal("18500.00"))
    fleet_daily_stop_loss = models.DecimalField(max_digits=14, decimal_places=2, default=Decimal("37000.00"))
    max_concurrent_ladders = models.PositiveSmallIntegerField(default=3)
    max_deep_ladders_step4_plus = models.PositiveSmallIntegerField(default=2)
    deep_ladder_start_step = models.PositiveSmallIntegerField(default=4)
    trigger_threshold_multiplier = models.DecimalField(max_digits=10, decimal_places=2, default=Decimal("1.50"))
    auto_cashout_multiplier = models.DecimalField(max_digits=10, decimal_places=2, default=Decimal("1.50"))
    trigger_consecutive_rounds = models.PositiveSmallIntegerField(default=2)
    snapshot_auto_step_threshold = models.PositiveSmallIntegerField(default=4)
    timezone_name = models.CharField(max_length=64, default="Africa/Lagos")

    # BackendCeilings fields
    max_base_stake = models.DecimalField(max_digits=14, decimal_places=2, default=Decimal("200.00"))
    max_steps_ceiling = models.PositiveSmallIntegerField(default=6)
    max_single_bet_cap = models.DecimalField(max_digits=14, decimal_places=2, default=Decimal("15000.00"))
    max_account_daily_stop_loss = models.DecimalField(max_digits=14, decimal_places=2, default=Decimal("18500.00"))
    max_fleet_daily_stop_loss = models.DecimalField(max_digits=14, decimal_places=2, default=Decimal("37000.00"))
    max_concurrent_ladders_ceiling = models.PositiveSmallIntegerField(default=3)
    max_deep_ladders_ceiling = models.PositiveSmallIntegerField(default=2)

    # ColdWavePolicy fields
    cold_wave_enabled = models.BooleanField(default=True)
    cold_wave_trigger_step = models.PositiveSmallIntegerField(default=3)
    cold_wave_observation_window = models.PositiveSmallIntegerField(default=10)
    cold_wave_threshold = models.DecimalField(max_digits=10, decimal_places=2, default=Decimal("1.50"))
    cold_wave_min_cold_count = models.PositiveSmallIntegerField(default=6)
    cold_wave_pause_sec = models.PositiveIntegerField(default=300)
    cold_wave_discard_triggers = models.BooleanField(default=True)
    cold_wave_require_manual_resume = models.BooleanField(default=False)

    # WatchdogConfig fields
    heartbeat_interval_sec = models.PositiveIntegerField(default=20)
    worker_offline_threshold_sec = models.PositiveIntegerField(default=45)
    ws_stale_threshold_sec = models.PositiveIntegerField(default=20)
    connection_overlay_threshold_sec = models.PositiveIntegerField(default=8)
    max_tab_reload_attempts = models.PositiveSmallIntegerField(default=3)
    reload_cooldown_sec = models.PositiveIntegerField(default=30)

    is_active = models.BooleanField(default=True, db_index=True)
    config_version = models.PositiveIntegerField(default=1)
    updated_by = models.CharField(max_length=128, blank=True, default="system")
    updated_at = models.DateTimeField(auto_now=True)

    class Meta:
        verbose_name = "Worker Fleet Policy"
        verbose_name_plural = "Worker Fleet Policies"
        ordering = ["-is_active", "-updated_at", "-id"]

    def __str__(self) -> str:
        active_label = "ACTIVE" if self.is_active else "inactive"
        return f"{self.name} (v{self.config_version}, {active_label})"

    def to_risk_config(self) -> RiskConfig:
        return RiskConfig(
            base_stake=self.base_stake,
            multiplier=self.progression_multiplier,
            max_steps=self.max_steps,
            per_provider_profit_lock=self.per_provider_profit_lock,
            fleet_daily_profit_target=self.fleet_daily_profit_target,
            account_daily_stop_loss=self.account_daily_stop_loss,
            fleet_daily_stop_loss=self.fleet_daily_stop_loss,
            max_concurrent_ladders=self.max_concurrent_ladders,
            max_deep_ladders_step4_plus=self.max_deep_ladders_step4_plus,
            deep_ladder_start_step=self.deep_ladder_start_step,
            trigger_threshold_multiplier=self.trigger_threshold_multiplier,
            auto_cashout_multiplier=self.auto_cashout_multiplier,
            trigger_consecutive_rounds=self.trigger_consecutive_rounds,
            snapshot_auto_step_threshold=self.snapshot_auto_step_threshold,
            timezone_name=self.timezone_name,
        )

    def to_backend_ceilings(self) -> BackendCeilings:
        return BackendCeilings(
            max_base_stake=self.max_base_stake,
            max_steps_ceiling=self.max_steps_ceiling,
            max_single_bet_cap=self.max_single_bet_cap,
            max_account_daily_stop_loss=self.max_account_daily_stop_loss,
            max_fleet_daily_stop_loss=self.max_fleet_daily_stop_loss,
            max_concurrent_ladders_ceiling=self.max_concurrent_ladders_ceiling,
            max_deep_ladders_ceiling=self.max_deep_ladders_ceiling,
        )

    def to_watchdog_config(self) -> WatchdogConfig:
        return WatchdogConfig(
            heartbeat_interval_sec=self.heartbeat_interval_sec,
            worker_offline_threshold_sec=self.worker_offline_threshold_sec,
            ws_stale_threshold_sec=self.ws_stale_threshold_sec,
            connection_overlay_threshold_sec=self.connection_overlay_threshold_sec,
            max_tab_reload_attempts=self.max_tab_reload_attempts,
            reload_cooldown_sec=self.reload_cooldown_sec,
        )

    def to_cold_wave_policy(self) -> ColdWavePolicy:
        return ColdWavePolicy(
            enabled=self.cold_wave_enabled,
            trigger_step=self.cold_wave_trigger_step,
            observation_window=self.cold_wave_observation_window,
            cold_threshold=self.cold_wave_threshold,
            min_cold_count=self.cold_wave_min_cold_count,
            pause_duration_sec=self.cold_wave_pause_sec,
            discard_triggers_on_resume=self.cold_wave_discard_triggers,
            require_manual_resume=self.cold_wave_require_manual_resume,
        )

    def resolve_effective(self) -> EffectiveRiskConfig:
        return resolve_effective_config(
            self.to_risk_config(),
            self.to_backend_ceilings(),
            config_version=max(1, int(self.config_version or 1)),
        )

    def clean(self) -> None:
        super().clean()
        try:
            risk_cfg = self.to_risk_config()
            ceilings = self.to_backend_ceilings()
            self.to_watchdog_config()
            self.to_cold_wave_policy()
            effective = resolve_effective_config(
                risk_cfg, ceilings, config_version=max(1, int(self.config_version or 1))
            )
            build_schedule(effective, enforce_single_bet_cap=True)
        except (ConfigurationError, ProgressionError) as exc:
            raise ValidationError(str(exc)) from exc

    def save(self, *args, **kwargs) -> None:
        changed_by = kwargs.pop("changed_by", None) or self.updated_by or "system"
        is_create = self.pk is None
        previous = None if is_create else WorkerFleetPolicy.objects.filter(pk=self.pk).first()

        # Validate against terbet_risk_core before persisting
        self.clean()

        diff: dict[str, dict[str, str | int | bool | None]] = {}
        if previous is None:
            self.config_version = max(1, int(self.config_version or 1))
            for field in _POLICY_TRACKED_FIELDS:
                val = getattr(self, field)
                diff[field] = {"old": None, "new": str(val) if isinstance(val, Decimal) else val}
        else:
            for field in _POLICY_TRACKED_FIELDS:
                old_val = getattr(previous, field)
                new_val = getattr(self, field)
                if old_val != new_val:
                    diff[field] = {
                        "old": str(old_val) if isinstance(old_val, Decimal) else old_val,
                        "new": str(new_val) if isinstance(new_val, Decimal) else new_val,
                    }
            if diff:
                self.config_version = int(previous.config_version) + 1

        self.updated_by = changed_by

        with transaction.atomic():
            if self.is_active:
                qs = WorkerFleetPolicy.objects.filter(is_active=True)
                if self.pk is not None:
                    qs = qs.exclude(pk=self.pk)
                qs.update(is_active=False)

            super().save(*args, **kwargs)

            if diff:
                WorkerPolicyAuditLog.objects.create(
                    policy=self,
                    config_version=self.config_version,
                    diff_json=diff,
                    changed_by=changed_by,
                )
                version = self.config_version
                active_flag = self.is_active
                transaction.on_commit(
                    lambda: publish_fleet_event(
                        "CONFIG_UPDATED",
                        {
                            "policy_id": self.pk,
                            "config_version": version,
                            "is_active": active_flag,
                            "changed_fields": sorted(diff.keys()),
                        },
                    )
                )

    @classmethod
    def get_active(cls) -> WorkerFleetPolicy | None:
        return cls.objects.filter(is_active=True).order_by("-updated_at", "-id").first()


class WorkerPolicyAuditLog(models.Model):
    """Immutable diff log written every time WorkerFleetPolicy is created or updated."""

    policy = models.ForeignKey(
        WorkerFleetPolicy,
        on_delete=models.CASCADE,
        related_name="audit_logs",
    )
    config_version = models.PositiveIntegerField(db_index=True)
    diff_json = models.JSONField(default=dict)
    changed_by = models.CharField(max_length=128, default="system")
    created_at = models.DateTimeField(auto_now_add=True)

    class Meta:
        ordering = ["-created_at", "-id"]

    def __str__(self) -> str:
        return f"Policy #{self.policy_id} v{self.config_version} by {self.changed_by}"


class WorkerProviderPolicy(models.Model):
    """Per-provider execution mode and optional parameter overrides."""

    provider = models.CharField(max_length=32, unique=True, choices=PROVIDER_CHOICES)
    enabled = models.BooleanField(default=True)
    mode = models.CharField(
        max_length=16,
        choices=PROVIDER_MODE_CHOICES,
        default=ProviderMode.OBSERVE_ONLY.value,
    )
    game_1 = models.CharField(max_length=64, default="crash")
    game_2 = models.CharField(max_length=64, blank=True, default="")
    override_base_stake = models.DecimalField(max_digits=14, decimal_places=2, null=True, blank=True)
    override_profit_lock = models.DecimalField(max_digits=14, decimal_places=2, null=True, blank=True)
    override_account_stop_loss = models.DecimalField(max_digits=14, decimal_places=2, null=True, blank=True)
    override_max_steps = models.PositiveSmallIntegerField(null=True, blank=True)
    # Encrypted per-provider sticky proxy settings (Phase 2)
    proxy_enabled = models.BooleanField(default=False)
    proxy_server = models.CharField(max_length=255, blank=True, default="")
    proxy_username = models.CharField(max_length=128, blank=True, default="")
    proxy_password_encrypted = models.TextField(blank=True, default="")
    proxy_bypass = models.CharField(max_length=255, blank=True, default="")
    proxy_updated_at = models.DateTimeField(null=True, blank=True)
    updated_at = models.DateTimeField(auto_now=True)

    class Meta:
        verbose_name = "Worker Provider Policy"
        verbose_name_plural = "Worker Provider Policies"
        ordering = ["provider"]

    def __str__(self) -> str:
        return f"{self.provider} ({self.mode}, enabled={self.enabled})"

    @property
    def proxy_configured(self) -> bool:
        return bool(self.proxy_enabled and self.proxy_server.strip())

    @property
    def has_proxy_password(self) -> bool:
        return bool(self.proxy_password_encrypted)

    def to_payload(self, *, include_proxy_secrets: bool = False) -> dict:
        payload = {
            "provider": self.provider,
            "enabled": self.enabled,
            "mode": self.mode,
            "game_1": self.game_1,
            "game_2": self.game_2,
            "overrides": {
                "base_stake": str(self.override_base_stake) if self.override_base_stake is not None else None,
                "per_provider_profit_lock": str(self.override_profit_lock) if self.override_profit_lock is not None else None,
                "account_daily_stop_loss": str(self.override_account_stop_loss) if self.override_account_stop_loss is not None else None,
                "max_steps": self.override_max_steps,
            },
            "proxy_enabled": self.proxy_enabled,
            "proxy_configured": self.proxy_configured,
            "has_proxy_password": self.has_proxy_password,
        }
        if include_proxy_secrets:
            if self.proxy_configured:
                from worker_fleet.crypto import decrypt_secret

                payload["proxy"] = {
                    "enabled": True,
                    "server": self.proxy_server,
                    "username": self.proxy_username,
                    "password": decrypt_secret(self.proxy_password_encrypted) if self.proxy_password_encrypted else "",
                    "bypass": self.proxy_bypass,
                }
            else:
                payload["proxy"] = None
        return payload


class WorkerInstance(models.Model):
    """Registered VPS worker instance tracked via periodic heartbeats."""

    worker_id = models.CharField(max_length=128, unique=True)
    hostname = models.CharField(max_length=191, blank=True, default="")
    git_commit = models.CharField(max_length=64, blank=True, default="")
    config_version = models.PositiveIntegerField(default=0)
    status = models.CharField(max_length=16, choices=WORKER_STATUS_CHOICES, default="OFFLINE")
    last_heartbeat_at = models.DateTimeField(null=True, blank=True, db_index=True)
    cpu_pct = models.DecimalField(max_digits=6, decimal_places=2, default=Decimal("0.00"))
    ram_used_mb = models.PositiveIntegerField(default=0)
    disk_used_pct = models.DecimalField(max_digits=6, decimal_places=2, default=Decimal("0.00"))
    uptime_sec = models.BigIntegerField(default=0)
    is_emergency_stopped = models.BooleanField(default=False)
    last_alert_sent_at = models.DateTimeField(null=True, blank=True)
    last_alert_key = models.CharField(max_length=191, blank=True, default="")
    ledger_user = models.ForeignKey(
        settings.AUTH_USER_MODEL,
        on_delete=models.SET_NULL,
        null=True,
        blank=True,
        related_name="worker_instances",
        help_text="Owner user assigned to CloudBetLedger rows synced from this worker.",
    )
    updated_at = models.DateTimeField(auto_now=True)

    class Meta:
        ordering = ["worker_id"]

    def __str__(self) -> str:
        return f"{self.worker_id} [{self.status}]"


class WorkerAccountState(models.Model):
    """Latest per-provider telemetry reported by a VPS worker heartbeat."""

    worker = models.ForeignKey(
        WorkerInstance,
        on_delete=models.CASCADE,
        related_name="accounts",
    )
    provider = models.CharField(max_length=32, choices=PROVIDER_CHOICES)
    mode = models.CharField(
        max_length=16,
        choices=PROVIDER_MODE_CHOICES,
        default=ProviderMode.OBSERVE_ONLY.value,
    )
    tab1_game = models.CharField(max_length=64, blank=True, default="")
    tab2_game = models.CharField(max_length=64, blank=True, default="")
    auth_ok = models.BooleanField(default=True)
    proxy_exit_ip = models.CharField(max_length=64, blank=True, default="")
    balance_ngn = models.DecimalField(max_digits=14, decimal_places=2, default=Decimal("0.00"))
    daily_pnl_ngn = models.DecimalField(max_digits=14, decimal_places=2, default=Decimal("0.00"))
    active_step = models.PositiveSmallIntegerField(default=0)
    state = models.CharField(max_length=32, default="STARTING")
    tab1_ws_age_sec = models.DecimalField(max_digits=10, decimal_places=2, null=True, blank=True)
    tab2_ws_age_sec = models.DecimalField(max_digits=10, decimal_places=2, null=True, blank=True)
    tab_telemetry_json = models.JSONField(default=dict, blank=True)
    updated_at = models.DateTimeField(auto_now=True)

    class Meta:
        constraints = [
            models.UniqueConstraint(
                fields=["worker", "provider"],
                name="uniq_worker_account_provider",
            )
        ]
        ordering = ["worker", "provider"]

    def __str__(self) -> str:
        return f"{self.worker.worker_id}:{self.provider} ({self.state})"


class WorkerCommand(models.Model):
    """Audited remote command issued to a VPS worker via Ably + REST ACK."""

    command_id = models.UUIDField(default=uuid.uuid4, unique=True, editable=False)
    worker = models.ForeignKey(
        WorkerInstance,
        on_delete=models.CASCADE,
        related_name="commands",
    )
    command_type = models.CharField(max_length=64)
    payload_json = models.JSONField(default=dict, blank=True)
    status = models.CharField(max_length=16, choices=COMMAND_STATUS_CHOICES, default="PENDING")
    issued_by = models.CharField(max_length=128, blank=True, default="admin")
    issued_at = models.DateTimeField(default=timezone.now)
    expires_at = models.DateTimeField(null=True, blank=True)
    acked_at = models.DateTimeField(null=True, blank=True)
    ack_payload_json = models.JSONField(default=dict, blank=True)
    round_trip_ms = models.PositiveIntegerField(null=True, blank=True)

    class Meta:
        ordering = ["-issued_at"]

    def __str__(self) -> str:
        return f"{self.command_type} ({self.status}) -> {self.worker.worker_id}"


class WorkerSnapshot(models.Model):
    """Compressed JPEG diagnostic snapshot stored strictly in PRIVATE_MEDIA_ROOT."""

    worker = models.ForeignKey(
        WorkerInstance,
        on_delete=models.CASCADE,
        related_name="snapshots",
    )
    provider = models.CharField(max_length=32, blank=True, default="")
    game = models.CharField(max_length=64, blank=True, default="")
    trigger_reason = models.CharField(
        max_length=24,
        choices=SNAPSHOT_REASON_CHOICES,
        default="MANUAL",
    )
    image = models.FileField(
        storage=get_snapshot_storage,
        upload_to="worker_snapshots/%Y/%m/%d/",
        validators=[validate_jpeg_snapshot],
    )
    captured_at = models.DateTimeField(default=timezone.now)

    class Meta:
        ordering = ["-captured_at"]

    def __str__(self) -> str:
        return f"{self.worker.worker_id} {self.provider}/{self.game} ({self.trigger_reason})"


class ProviderRoundHistory(models.Model):
    """Historical observed rounds synced idempotently from the VPS worker."""

    provider = models.CharField(max_length=32, db_index=True)
    game = models.CharField(max_length=64, db_index=True)
    round_id = models.CharField(max_length=96)
    crash_multiplier = models.DecimalField(max_digits=10, decimal_places=2)
    source_ts = models.CharField(max_length=64, blank=True, default="")
    receive_ts = models.CharField(max_length=64, blank=True, default="")
    data_source = models.CharField(max_length=32, default="ws")
    validity_status = models.CharField(max_length=32, default="VALID")
    created_at = models.DateTimeField(auto_now_add=True)

    class Meta:
        constraints = [
            models.UniqueConstraint(
                fields=["provider", "game", "round_id"],
                name="uniq_provider_game_round_history",
            )
        ]
        ordering = ["-created_at", "-id"]

    def __str__(self) -> str:
        return f"{self.provider}/{self.game}#{self.round_id} = {self.crash_multiplier}x"


class WorkerEventSync(models.Model):
    """Idempotency ledger for deduplicated worker outbox events."""

    event_id = models.CharField(max_length=128, unique=True)
    worker = models.ForeignKey(
        WorkerInstance,
        on_delete=models.CASCADE,
        related_name="synced_events",
    )
    event_type = models.CharField(max_length=64, db_index=True)
    payload_json = models.JSONField(default=dict)
    processed_at = models.DateTimeField(auto_now_add=True)

    class Meta:
        ordering = ["-processed_at", "-id"]

    def __str__(self) -> str:
        return f"{self.event_type} ({self.event_id})"


LOGIN_SESSION_STATUS_CHOICES = [
    ("REQUESTED", "Requested"),
    ("READY", "Ready"),
    ("ACTIVE", "Active"),
    ("CLOSING", "Closing"),
    ("CLOSED", "Closed"),
    ("EXPIRED", "Expired"),
    ("FAILED", "Failed"),
]

ACTIVE_LOGIN_SESSION_STATUSES = ("REQUESTED", "READY", "ACTIVE", "CLOSING")
TERMINAL_LOGIN_SESSION_STATUSES = ("CLOSED", "EXPIRED", "FAILED")


class WorkerLoginSession(models.Model):
    """On-demand embedded noVNC login session with one-time Fernet-wrapped WS token claim."""

    session_id = models.UUIDField(default=uuid.uuid4, unique=True, editable=False)
    provider = models.CharField(max_length=32, choices=PROVIDER_CHOICES, db_index=True)
    requested_by = models.CharField(max_length=128, blank=True, default="admin")
    token_hash = models.CharField(max_length=64, unique=True)
    token_encrypted = models.TextField(blank=True, default="")
    claimed_at = models.DateTimeField(null=True, blank=True)
    status = models.CharField(
        max_length=16,
        choices=LOGIN_SESSION_STATUS_CHOICES,
        default="REQUESTED",
        db_index=True,
    )
    expires_at = models.DateTimeField()
    connect_deadline = models.DateTimeField()
    auth_verified = models.BooleanField(default=False)
    status_note = models.CharField(max_length=255, blank=True, default="")
    created_at = models.DateTimeField(auto_now_add=True)
    closed_at = models.DateTimeField(null=True, blank=True)

    class Meta:
        ordering = ["-created_at", "-id"]

    def __str__(self) -> str:
        return f"{self.provider} login ({self.status}) [{str(self.session_id)[:8]}]"

    def to_status_payload(self) -> dict:
        """Public staff-safe status payload (NEVER includes token, token_hash, or token_encrypted)."""
        return {
            "session_id": str(self.session_id),
            "provider": self.provider,
            "requested_by": self.requested_by,
            "status": self.status,
            "claimed_at": self.claimed_at.isoformat() if self.claimed_at else None,
            "expires_at": self.expires_at.isoformat(),
            "connect_deadline": self.connect_deadline.isoformat(),
            "auth_verified": self.auth_verified,
            "status_note": self.status_note,
            "created_at": self.created_at.isoformat() if self.created_at else None,
            "closed_at": self.closed_at.isoformat() if self.closed_at else None,
        }

