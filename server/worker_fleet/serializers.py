"""DRF serializers for TerBet VPS worker REST endpoints."""

from __future__ import annotations

from decimal import Decimal
from rest_framework import serializers

from worker_fleet.models import (
    COMMAND_STATUS_CHOICES,
    PROVIDER_MODE_CHOICES,
    SNAPSHOT_REASON_CHOICES,
    WORKER_STATUS_CHOICES,
    validate_jpeg_snapshot,
)


class WorkerAccountHeartbeatSerializer(serializers.Serializer):
    provider = serializers.CharField(max_length=32)
    mode = serializers.ChoiceField(choices=PROVIDER_MODE_CHOICES, default="OBSERVE_ONLY")
    tab1_game = serializers.CharField(max_length=64, required=False, allow_blank=True, default="")
    tab2_game = serializers.CharField(max_length=64, required=False, allow_blank=True, default="")
    auth_ok = serializers.BooleanField(default=True)
    proxy_exit_ip = serializers.CharField(max_length=64, required=False, allow_blank=True, default="")
    balance_ngn = serializers.DecimalField(max_digits=14, decimal_places=2, default=Decimal("0.00"))
    daily_pnl_ngn = serializers.DecimalField(max_digits=14, decimal_places=2, default=Decimal("0.00"))
    active_step = serializers.IntegerField(min_value=0, default=0)
    state = serializers.CharField(max_length=32, default="STARTING")
    tab1_ws_age_sec = serializers.DecimalField(max_digits=10, decimal_places=2, required=False, allow_null=True)
    tab2_ws_age_sec = serializers.DecimalField(max_digits=10, decimal_places=2, required=False, allow_null=True)
    tab_telemetry_json = serializers.DictField(required=False, default=dict)


class WorkerHeartbeatSerializer(serializers.Serializer):
    worker_id = serializers.CharField(max_length=128)
    hostname = serializers.CharField(max_length=191, required=False, allow_blank=True, default="")
    git_commit = serializers.CharField(max_length=64, required=False, allow_blank=True, default="")
    config_version = serializers.IntegerField(min_value=0, default=0)
    status = serializers.ChoiceField(choices=WORKER_STATUS_CHOICES, default="ONLINE")
    cpu_pct = serializers.DecimalField(max_digits=6, decimal_places=2, default=Decimal("0.00"))
    ram_used_mb = serializers.IntegerField(min_value=0, default=0)
    disk_used_pct = serializers.DecimalField(max_digits=6, decimal_places=2, default=Decimal("0.00"))
    uptime_sec = serializers.IntegerField(min_value=0, default=0)
    is_emergency_stopped = serializers.BooleanField(default=False)
    accounts = WorkerAccountHeartbeatSerializer(many=True, required=False, default=list)


class OutboxEventItemSerializer(serializers.Serializer):
    event_id = serializers.CharField(max_length=128)
    event_type = serializers.CharField(max_length=64)
    payload = serializers.DictField(default=dict)


class WorkerOutboxBatchSerializer(serializers.Serializer):
    worker_id = serializers.CharField(max_length=128)
    events = OutboxEventItemSerializer(many=True, max_length=200)


class WorkerCommandAckSerializer(serializers.Serializer):
    worker_id = serializers.CharField(max_length=128)
    command_id = serializers.UUIDField()
    status = serializers.ChoiceField(choices=COMMAND_STATUS_CHOICES)
    ack_payload = serializers.DictField(required=False, default=dict)
    round_trip_ms = serializers.IntegerField(min_value=0, required=False, allow_null=True)


class WorkerSnapshotUploadSerializer(serializers.Serializer):
    worker_id = serializers.CharField(max_length=128)
    provider = serializers.CharField(max_length=32, required=False, allow_blank=True, default="")
    game = serializers.CharField(max_length=64, required=False, allow_blank=True, default="")
    trigger_reason = serializers.ChoiceField(choices=SNAPSHOT_REASON_CHOICES, default="MANUAL")
    image = serializers.FileField(validators=[validate_jpeg_snapshot])


from django.core.exceptions import ValidationError as DjangoValidationError
from terbet_risk_core import (
    BackendCeilings,
    ColdWavePolicy,
    RiskConfig,
    WatchdogConfig,
    build_schedule,
    max_ladder_exposure,
    resolve_effective_config,
)
from worker_fleet.models import WorkerFleetPolicy, WorkerProviderPolicy

_POLICY_ERROR_FIELD_MAP: tuple[tuple[str, str], ...] = (
    ("min_cold_count", "cold_wave_min_cold_count"),
    ("observation_window", "cold_wave_observation_window"),
    ("cold_threshold", "cold_wave_threshold"),
    ("pause_duration_sec", "cold_wave_pause_sec"),
    ("trigger_step", "cold_wave_trigger_step"),
    ("worker_offline_threshold_sec", "worker_offline_threshold_sec"),
    ("heartbeat_interval_sec", "heartbeat_interval_sec"),
    ("ws_stale_threshold_sec", "ws_stale_threshold_sec"),
    ("connection_overlay_threshold_sec", "connection_overlay_threshold_sec"),
    ("max_tab_reload_attempts", "max_tab_reload_attempts"),
    ("reload_cooldown_sec", "reload_cooldown_sec"),
    ("max_single_bet_cap", "max_single_bet_cap"),
    ("max_base_stake", "max_base_stake"),
    ("max_steps_ceiling", "max_steps_ceiling"),
    ("max_account_daily_stop_loss", "max_account_daily_stop_loss"),
    ("max_fleet_daily_stop_loss", "max_fleet_daily_stop_loss"),
    ("max_concurrent_ladders_ceiling", "max_concurrent_ladders_ceiling"),
    ("max_deep_ladders_ceiling", "max_deep_ladders_ceiling"),
    ("per_provider_profit_lock", "per_provider_profit_lock"),
    ("fleet_daily_profit_target", "fleet_daily_profit_target"),
    ("account_daily_stop_loss", "account_daily_stop_loss"),
    ("fleet_daily_stop_loss", "fleet_daily_stop_loss"),
    ("max_deep_ladders_step4_plus", "max_deep_ladders_step4_plus"),
    ("max_concurrent_ladders", "max_concurrent_ladders"),
    ("deep_ladder_start_step", "deep_ladder_start_step"),
    ("trigger_threshold_multiplier", "trigger_threshold_multiplier"),
    ("auto_cashout_multiplier", "auto_cashout_multiplier"),
    ("trigger_consecutive_rounds", "trigger_consecutive_rounds"),
    ("snapshot_auto_step_threshold", "snapshot_auto_step_threshold"),
    ("timezone_name", "timezone_name"),
    ("base_stake", "base_stake"),
    ("multiplier", "progression_multiplier"),
    ("max_steps", "max_steps"),
)

FLEET_POLICY_EDITABLE_FIELDS = (
    "name",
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
    "max_base_stake",
    "max_steps_ceiling",
    "max_single_bet_cap",
    "max_account_daily_stop_loss",
    "max_fleet_daily_stop_loss",
    "max_concurrent_ladders_ceiling",
    "max_deep_ladders_ceiling",
    "cold_wave_enabled",
    "cold_wave_trigger_step",
    "cold_wave_observation_window",
    "cold_wave_threshold",
    "cold_wave_min_cold_count",
    "cold_wave_pause_sec",
    "cold_wave_discard_triggers",
    "cold_wave_require_manual_resume",
    "heartbeat_interval_sec",
    "worker_offline_threshold_sec",
    "ws_stale_threshold_sec",
    "connection_overlay_threshold_sec",
    "max_tab_reload_attempts",
    "reload_cooldown_sec",
)


def build_default_policy_payload() -> dict:
    """Build initial policy defaults strictly from terbet_risk_core dataclasses."""
    rc = RiskConfig()
    bc = BackendCeilings()
    cw = ColdWavePolicy()
    wd = WatchdogConfig()
    eff = resolve_effective_config(rc, bc, config_version=1)
    schedule = [str(s) for s in build_schedule(eff, enforce_single_bet_cap=True)]
    exposure_cap = str(max_ladder_exposure(eff, enforce_single_bet_cap=True))
    return {
        "name": "Default Fleet Policy",
        "base_stake": str(rc.base_stake),
        "progression_multiplier": str(rc.multiplier),
        "max_steps": rc.max_steps,
        "per_provider_profit_lock": str(rc.per_provider_profit_lock),
        "fleet_daily_profit_target": str(rc.fleet_daily_profit_target),
        "account_daily_stop_loss": str(rc.account_daily_stop_loss),
        "fleet_daily_stop_loss": str(rc.fleet_daily_stop_loss),
        "max_concurrent_ladders": rc.max_concurrent_ladders,
        "max_deep_ladders_step4_plus": rc.max_deep_ladders_step4_plus,
        "deep_ladder_start_step": rc.deep_ladder_start_step,
        "trigger_threshold_multiplier": str(rc.trigger_threshold_multiplier),
        "auto_cashout_multiplier": str(rc.auto_cashout_multiplier),
        "trigger_consecutive_rounds": rc.trigger_consecutive_rounds,
        "snapshot_auto_step_threshold": rc.snapshot_auto_step_threshold,
        "timezone_name": rc.timezone_name,
        "max_base_stake": str(bc.max_base_stake),
        "max_steps_ceiling": bc.max_steps_ceiling,
        "max_single_bet_cap": str(bc.max_single_bet_cap),
        "max_account_daily_stop_loss": str(bc.max_account_daily_stop_loss),
        "max_fleet_daily_stop_loss": str(bc.max_fleet_daily_stop_loss),
        "max_concurrent_ladders_ceiling": bc.max_concurrent_ladders_ceiling,
        "max_deep_ladders_ceiling": bc.max_deep_ladders_ceiling,
        "cold_wave_enabled": cw.enabled,
        "cold_wave_trigger_step": cw.trigger_step,
        "cold_wave_observation_window": cw.observation_window,
        "cold_wave_threshold": str(cw.cold_threshold),
        "cold_wave_min_cold_count": cw.min_cold_count,
        "cold_wave_pause_sec": cw.pause_duration_sec,
        "cold_wave_discard_triggers": cw.discard_triggers_on_resume,
        "cold_wave_require_manual_resume": cw.require_manual_resume,
        "heartbeat_interval_sec": wd.heartbeat_interval_sec,
        "worker_offline_threshold_sec": wd.worker_offline_threshold_sec,
        "ws_stale_threshold_sec": wd.ws_stale_threshold_sec,
        "connection_overlay_threshold_sec": wd.connection_overlay_threshold_sec,
        "max_tab_reload_attempts": wd.max_tab_reload_attempts,
        "reload_cooldown_sec": wd.reload_cooldown_sec,
        "config_version": 0,
        "updated_by": "",
        "updated_at": None,
        "effective_schedule": schedule,
        "max_single_ladder_exposure": exposure_cap,
    }


def _map_policy_validation_error(exc: DjangoValidationError) -> dict[str, list[str]]:
    mapped: dict[str, list[str]] = {}

    def _assign_message(raw_msg: str) -> None:
        matched_field = None
        for needle, field_name in _POLICY_ERROR_FIELD_MAP:
            if needle in raw_msg:
                matched_field = field_name
                break
        key = matched_field or "non_field_errors"
        mapped.setdefault(key, []).append(raw_msg)

    if hasattr(exc, "message_dict"):
        for field_key, messages in exc.message_dict.items():
            for raw_msg in messages:
                msg = str(raw_msg)
                if field_key == "__all__":
                    _assign_message(msg)
                else:
                    mapped.setdefault(field_key, []).append(msg)
        return mapped

    messages = [str(m) for m in (exc.messages if hasattr(exc, "messages") else [exc])]
    for msg in messages:
        _assign_message(msg)
    return mapped


class DashboardFleetPolicySerializer(serializers.ModelSerializer):
    """Full staff-editable WorkerFleetPolicy serializer backed by terbet_risk_core validation."""

    effective_schedule = serializers.SerializerMethodField(read_only=True)
    max_single_ladder_exposure = serializers.SerializerMethodField(read_only=True)

    # Explicitly keep every DecimalField serialized as an exact string (never JS float)
    base_stake = serializers.DecimalField(max_digits=14, decimal_places=2, coerce_to_string=True)
    progression_multiplier = serializers.DecimalField(max_digits=8, decimal_places=4, coerce_to_string=True)
    per_provider_profit_lock = serializers.DecimalField(max_digits=14, decimal_places=2, coerce_to_string=True)
    fleet_daily_profit_target = serializers.DecimalField(max_digits=14, decimal_places=2, coerce_to_string=True)
    account_daily_stop_loss = serializers.DecimalField(max_digits=14, decimal_places=2, coerce_to_string=True)
    fleet_daily_stop_loss = serializers.DecimalField(max_digits=14, decimal_places=2, coerce_to_string=True)
    trigger_threshold_multiplier = serializers.DecimalField(max_digits=10, decimal_places=2, coerce_to_string=True)
    auto_cashout_multiplier = serializers.DecimalField(max_digits=10, decimal_places=2, coerce_to_string=True)
    max_base_stake = serializers.DecimalField(max_digits=14, decimal_places=2, coerce_to_string=True)
    max_single_bet_cap = serializers.DecimalField(max_digits=14, decimal_places=2, coerce_to_string=True)
    max_account_daily_stop_loss = serializers.DecimalField(max_digits=14, decimal_places=2, coerce_to_string=True)
    max_fleet_daily_stop_loss = serializers.DecimalField(max_digits=14, decimal_places=2, coerce_to_string=True)
    cold_wave_threshold = serializers.DecimalField(max_digits=10, decimal_places=2, coerce_to_string=True)

    class Meta:
        model = WorkerFleetPolicy
        fields = [
            *FLEET_POLICY_EDITABLE_FIELDS,
            "is_active",
            "config_version",
            "updated_by",
            "updated_at",
            "effective_schedule",
            "max_single_ladder_exposure",
        ]
        read_only_fields = (
            "is_active",
            "config_version",
            "updated_by",
            "updated_at",
            "effective_schedule",
            "max_single_ladder_exposure",
        )

    def get_effective_schedule(self, obj: WorkerFleetPolicy) -> list[str]:
        eff = obj.resolve_effective()
        return [str(s) for s in build_schedule(eff, enforce_single_bet_cap=True)]

    def get_max_single_ladder_exposure(self, obj: WorkerFleetPolicy) -> str:
        eff = obj.resolve_effective()
        return str(max_ladder_exposure(eff, enforce_single_bet_cap=True))

    def validate(self, attrs: dict) -> dict:
        candidate = WorkerFleetPolicy()
        if self.instance is not None:
            for field in FLEET_POLICY_EDITABLE_FIELDS:
                setattr(candidate, field, getattr(self.instance, field))
            candidate.config_version = self.instance.config_version
            candidate.is_active = self.instance.is_active
        else:
            defaults = build_default_policy_payload()
            for field in FLEET_POLICY_EDITABLE_FIELDS:
                if field in defaults and field not in attrs:
                    setattr(candidate, field, defaults[field])
            candidate.config_version = 1
            candidate.is_active = True

        for key, value in attrs.items():
            setattr(candidate, key, value)

        try:
            candidate.full_clean(exclude=["updated_by", "updated_at"])
        except DjangoValidationError as exc:
            raise serializers.ValidationError(_map_policy_validation_error(exc)) from exc

        return attrs


DEFAULT_PROVIDER_GAMES: dict[str, tuple[str, str]] = {
    "bcgame": ("crash", ""),
    "football": ("super_hero", "aviator"),
    "ilotbet": ("best_aviator", "aviator"),
}

_NULLABLE_OVERRIDE_FIELDS = (
    "override_base_stake",
    "override_profit_lock",
    "override_account_stop_loss",
    "override_max_steps",
)


class DashboardProviderPolicySerializer(serializers.ModelSerializer):
    """Staff-editable WorkerProviderPolicy serializer normalizing empty overrides, optional game_2, and encrypted proxies."""

    game_1 = serializers.CharField(max_length=64, required=True, allow_blank=False)
    game_2 = serializers.CharField(max_length=64, required=False, allow_blank=True, allow_null=True, default="")
    override_base_stake = serializers.DecimalField(
        max_digits=14, decimal_places=2, required=False, allow_null=True, coerce_to_string=True
    )
    override_profit_lock = serializers.DecimalField(
        max_digits=14, decimal_places=2, required=False, allow_null=True, coerce_to_string=True
    )
    override_account_stop_loss = serializers.DecimalField(
        max_digits=14, decimal_places=2, required=False, allow_null=True, coerce_to_string=True
    )
    override_max_steps = serializers.IntegerField(min_value=1, required=False, allow_null=True)
    proxy_enabled = serializers.BooleanField(required=False, default=False)
    proxy_server = serializers.CharField(max_length=255, required=False, allow_blank=True, default="")
    proxy_username = serializers.CharField(max_length=128, required=False, allow_blank=True, default="")
    proxy_bypass = serializers.CharField(max_length=255, required=False, allow_blank=True, default="")
    proxy_password = serializers.CharField(max_length=255, required=False, allow_blank=True, write_only=True, default="")
    clear_proxy_password = serializers.BooleanField(required=False, write_only=True, default=False)
    proxy_quick_paste = serializers.CharField(max_length=512, required=False, allow_blank=True, write_only=True, default="")
    proxy_configured = serializers.SerializerMethodField(read_only=True)
    has_proxy_password = serializers.SerializerMethodField(read_only=True)

    class Meta:
        model = WorkerProviderPolicy
        fields = [
            "provider",
            "enabled",
            "mode",
            "game_1",
            "game_2",
            "override_base_stake",
            "override_profit_lock",
            "override_account_stop_loss",
            "override_max_steps",
            "proxy_enabled",
            "proxy_server",
            "proxy_username",
            "proxy_bypass",
            "proxy_password",
            "clear_proxy_password",
            "proxy_quick_paste",
            "proxy_configured",
            "has_proxy_password",
            "proxy_updated_at",
            "updated_at",
        ]
        read_only_fields = ("proxy_configured", "has_proxy_password", "proxy_updated_at", "updated_at")
        extra_kwargs = {
            # Upsert view handles existing provider uniqueness cleanly
            "provider": {"validators": []},
        }

    def get_proxy_configured(self, obj: WorkerProviderPolicy) -> bool:
        return obj.proxy_configured

    def get_has_proxy_password(self, obj: WorkerProviderPolicy) -> bool:
        return obj.has_proxy_password

    def to_internal_value(self, data):
        if isinstance(data, dict):
            normalized = dict(data)
            for field_name in _NULLABLE_OVERRIDE_FIELDS:
                if field_name in normalized and isinstance(normalized[field_name], str):
                    if not normalized[field_name].strip():
                        normalized[field_name] = None
            if "game_2" in normalized:
                raw_g2 = normalized["game_2"]
                normalized["game_2"] = "" if raw_g2 is None else str(raw_g2).strip()
            for str_f in ("proxy_server", "proxy_username", "proxy_bypass", "proxy_quick_paste"):
                if str_f in normalized and normalized[str_f] is None:
                    normalized[str_f] = ""
            if "proxy_password" in normalized and normalized["proxy_password"] is None:
                normalized["proxy_password"] = ""
            data = normalized
        return super().to_internal_value(data)

    def validate_provider(self, value: str) -> str:
        cleaned = value.strip().lower()
        if cleaned not in DEFAULT_PROVIDER_GAMES:
            raise serializers.ValidationError(
                f"Unsupported provider {value!r}. Expected one of: {', '.join(DEFAULT_PROVIDER_GAMES)}."
            )
        return cleaned

    def validate_game_1(self, value: str) -> str:
        cleaned = value.strip()
        if not cleaned:
            raise serializers.ValidationError("game_1 cannot be blank.")
        return cleaned

    def validate_game_2(self, value: str | None) -> str:
        return (value or "").strip()

    def validate(self, attrs: dict) -> dict:
        from worker_fleet.crypto import EncryptionKeyMissingError, encrypt_secret, parse_proxy_string, validate_proxy_server

        for dec_field in ("override_base_stake", "override_profit_lock", "override_account_stop_loss"):
            val = attrs.get(dec_field)
            if val is not None and val <= Decimal("0.00"):
                raise serializers.ValidationError({dec_field: "Override must be greater than 0."})

        quick = (attrs.get("proxy_quick_paste") or "").strip()
        if quick:
            try:
                parsed = parse_proxy_string(quick)
            except ValueError as exc:
                raise serializers.ValidationError({"proxy_quick_paste": str(exc)}) from exc
            attrs["proxy_server"] = parsed["server"]
            attrs["proxy_username"] = parsed["username"]
            if parsed["password"]:
                attrs["proxy_password"] = parsed["password"]

        raw_server = (attrs.get("proxy_server") or "").strip()
        username = (attrs.get("proxy_username") or "").strip()
        password = attrs.get("proxy_password") or ""
        clear_pw = bool(attrs.get("clear_proxy_password", False))

        existing = WorkerProviderPolicy.objects.filter(provider=attrs.get("provider", "")).first()
        will_have_pw = bool(password) or (bool(existing and existing.proxy_password_encrypted) and not clear_pw)
        has_auth = bool(username or will_have_pw)

        if raw_server:
            try:
                attrs["proxy_server"] = validate_proxy_server(raw_server, has_auth=has_auth)
            except ValueError as exc:
                raise serializers.ValidationError({"proxy_server": str(exc)}) from exc
        else:
            attrs["proxy_server"] = ""

        # Deploy-order guard: only require TERBET_PROXY_ENCRYPTION_KEY when actually encrypting a password!
        if password:
            try:
                encrypt_secret(password)
            except EncryptionKeyMissingError as exc:
                raise serializers.ValidationError({"proxy_password": str(exc)}) from exc

        return attrs

