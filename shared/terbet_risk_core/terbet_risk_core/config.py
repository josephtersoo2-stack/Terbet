"""Fully parameterized, Decimal-only risk, ceiling, and watchdog configuration."""

from __future__ import annotations

from dataclasses import dataclass, field
from datetime import date, datetime, time, timedelta
from decimal import Decimal, InvalidOperation, ROUND_HALF_UP
from typing import Any, Mapping
from zoneinfo import ZoneInfo, ZoneInfoNotFoundError

MONEY_QUANT = Decimal("0.01")


class RiskCoreError(Exception):
    """Base error for all terbet_risk_core failures."""


class ConfigurationError(RiskCoreError):
    """Raised when configuration values are missing, invalid, or use float."""


def parse_decimal(value: Any, field_name: str, *, allow_zero: bool = False, allow_negative: bool = False) -> Decimal:
    """Parse a Decimal strictly, rejecting bool and float to guarantee exact math."""
    if isinstance(value, bool) or isinstance(value, float):
        raise ConfigurationError(
            f"{field_name} must be Decimal, int, or str (got {type(value).__name__}); floats are forbidden"
        )
    try:
        dec = value if isinstance(value, Decimal) else Decimal(str(value))
    except (InvalidOperation, ValueError, TypeError) as exc:
        raise ConfigurationError(f"{field_name} is not a valid Decimal: {value!r}") from exc
    if not dec.is_finite():
        raise ConfigurationError(f"{field_name} must be finite (got {value!r})")
    if not allow_negative and dec < Decimal("0"):
        raise ConfigurationError(f"{field_name} must be >= 0 (got {dec})")
    if not allow_zero and dec == Decimal("0"):
        raise ConfigurationError(f"{field_name} must be > 0 (got {dec})")
    return dec


def quantize_money(value: Decimal) -> Decimal:
    """Quantize a monetary Decimal to 2 decimal places using ROUND_HALF_UP."""
    return value.quantize(MONEY_QUANT, rounding=ROUND_HALF_UP)


def parse_int(value: Any, field_name: str, *, min_value: int = 1) -> int:
    """Parse an integer strictly, rejecting bool and non-integral floats."""
    if isinstance(value, bool) or isinstance(value, float):
        raise ConfigurationError(
            f"{field_name} must be an int (got {type(value).__name__})"
        )
    try:
        parsed = int(value)
    except (ValueError, TypeError) as exc:
        raise ConfigurationError(f"{field_name} is not a valid int: {value!r}") from exc
    if str(value).strip() != str(parsed):
        raise ConfigurationError(f"{field_name} must be an exact integer: {value!r}")
    if parsed < min_value:
        raise ConfigurationError(f"{field_name} must be >= {min_value} (got {parsed})")
    return parsed


def parse_bool(value: Any, field_name: str) -> bool:
    """Parse a boolean strictly."""
    if not isinstance(value, bool):
        raise ConfigurationError(f"{field_name} must be a bool (got {type(value).__name__})")
    return value


def validate_timezone_name(timezone_name: Any) -> ZoneInfo:
    """Validate an IANA timezone name and return its ZoneInfo object."""
    if not isinstance(timezone_name, str) or not timezone_name.strip():
        raise ConfigurationError("timezone_name must be a non-empty IANA timezone string")
    try:
        return ZoneInfo(timezone_name)
    except ZoneInfoNotFoundError as exc:
        raise ConfigurationError(f"Unknown timezone_name: {timezone_name!r}") from exc


def _resolve_datetime(dt: datetime | None, tz: ZoneInfo) -> datetime:
    if dt is None:
        return datetime.now(tz)
    if dt.tzinfo is None or dt.utcoffset() is None:
        raise ConfigurationError("datetime must be timezone-aware for daily reset evaluation")
    return dt.astimezone(tz)


@dataclass(frozen=True)
class RiskConfig:
    """Operator-editable risk strategy parameters (zero hardcoded calculation constants)."""

    base_stake: Decimal = Decimal("50.00")
    multiplier: Decimal = Decimal("3")
    max_steps: int = 6
    per_provider_profit_lock: Decimal = Decimal("1700.00")
    fleet_daily_profit_target: Decimal = Decimal("5000.00")
    account_daily_stop_loss: Decimal = Decimal("18500.00")
    fleet_daily_stop_loss: Decimal = Decimal("37000.00")
    max_concurrent_ladders: int = 3
    max_deep_ladders_step4_plus: int = 2
    deep_ladder_start_step: int = 4
    trigger_threshold_multiplier: Decimal = Decimal("1.50")
    auto_cashout_multiplier: Decimal = Decimal("1.50")
    trigger_consecutive_rounds: int = 2
    snapshot_auto_step_threshold: int = 4
    timezone_name: str = "Africa/Lagos"

    def __post_init__(self) -> None:
        object.__setattr__(self, "base_stake", quantize_money(parse_decimal(self.base_stake, "base_stake")))
        object.__setattr__(self, "multiplier", parse_decimal(self.multiplier, "multiplier"))
        object.__setattr__(self, "max_steps", parse_int(self.max_steps, "max_steps", min_value=1))
        object.__setattr__(
            self,
            "per_provider_profit_lock",
            quantize_money(parse_decimal(self.per_provider_profit_lock, "per_provider_profit_lock")),
        )
        object.__setattr__(
            self,
            "fleet_daily_profit_target",
            quantize_money(parse_decimal(self.fleet_daily_profit_target, "fleet_daily_profit_target")),
        )
        object.__setattr__(
            self,
            "account_daily_stop_loss",
            quantize_money(parse_decimal(self.account_daily_stop_loss, "account_daily_stop_loss")),
        )
        object.__setattr__(
            self,
            "fleet_daily_stop_loss",
            quantize_money(parse_decimal(self.fleet_daily_stop_loss, "fleet_daily_stop_loss")),
        )
        object.__setattr__(
            self,
            "max_concurrent_ladders",
            parse_int(self.max_concurrent_ladders, "max_concurrent_ladders", min_value=1),
        )
        object.__setattr__(
            self,
            "max_deep_ladders_step4_plus",
            parse_int(self.max_deep_ladders_step4_plus, "max_deep_ladders_step4_plus", min_value=0),
        )
        object.__setattr__(
            self,
            "deep_ladder_start_step",
            parse_int(self.deep_ladder_start_step, "deep_ladder_start_step", min_value=1),
        )
        object.__setattr__(
            self,
            "trigger_threshold_multiplier",
            parse_decimal(self.trigger_threshold_multiplier, "trigger_threshold_multiplier"),
        )
        auto_cashout = parse_decimal(self.auto_cashout_multiplier, "auto_cashout_multiplier")
        if auto_cashout <= Decimal("1.00"):
            raise ConfigurationError(f"auto_cashout_multiplier must be > 1.00 (got {auto_cashout})")
        object.__setattr__(self, "auto_cashout_multiplier", auto_cashout)
        object.__setattr__(
            self,
            "trigger_consecutive_rounds",
            parse_int(self.trigger_consecutive_rounds, "trigger_consecutive_rounds", min_value=1),
        )
        object.__setattr__(
            self,
            "snapshot_auto_step_threshold",
            parse_int(self.snapshot_auto_step_threshold, "snapshot_auto_step_threshold", min_value=1),
        )
        validate_timezone_name(self.timezone_name)

    @property
    def zoneinfo(self) -> ZoneInfo:
        return ZoneInfo(self.timezone_name)

    def trading_day(self, dt: datetime | None = None) -> date:
        """Return the calendar trading day in the configured timezone."""
        return _resolve_datetime(dt, self.zoneinfo).date()

    def next_reset_at(self, dt: datetime | None = None) -> datetime:
        """Return the next midnight boundary in the configured timezone."""
        tz = self.zoneinfo
        current = _resolve_datetime(dt, tz)
        return datetime.combine(current.date() + timedelta(days=1), time.min, tzinfo=tz)

    def to_dict(self) -> dict[str, Any]:
        return {
            "base_stake": str(self.base_stake),
            "multiplier": str(self.multiplier),
            "max_steps": self.max_steps,
            "per_provider_profit_lock": str(self.per_provider_profit_lock),
            "fleet_daily_profit_target": str(self.fleet_daily_profit_target),
            "account_daily_stop_loss": str(self.account_daily_stop_loss),
            "fleet_daily_stop_loss": str(self.fleet_daily_stop_loss),
            "max_concurrent_ladders": self.max_concurrent_ladders,
            "max_deep_ladders_step4_plus": self.max_deep_ladders_step4_plus,
            "deep_ladder_start_step": self.deep_ladder_start_step,
            "trigger_threshold_multiplier": str(self.trigger_threshold_multiplier),
            "auto_cashout_multiplier": str(self.auto_cashout_multiplier),
            "trigger_consecutive_rounds": self.trigger_consecutive_rounds,
            "snapshot_auto_step_threshold": self.snapshot_auto_step_threshold,
            "timezone_name": self.timezone_name,
        }

    @classmethod
    def from_dict(cls, data: Mapping[str, Any]) -> RiskConfig:
        defaults = cls()
        trigger = data.get("trigger_threshold_multiplier", defaults.trigger_threshold_multiplier)
        return cls(
            base_stake=data.get("base_stake", defaults.base_stake),
            multiplier=data.get("multiplier", defaults.multiplier),
            max_steps=data.get("max_steps", defaults.max_steps),
            per_provider_profit_lock=data.get("per_provider_profit_lock", defaults.per_provider_profit_lock),
            fleet_daily_profit_target=data.get("fleet_daily_profit_target", defaults.fleet_daily_profit_target),
            account_daily_stop_loss=data.get("account_daily_stop_loss", defaults.account_daily_stop_loss),
            fleet_daily_stop_loss=data.get("fleet_daily_stop_loss", defaults.fleet_daily_stop_loss),
            max_concurrent_ladders=data.get("max_concurrent_ladders", defaults.max_concurrent_ladders),
            max_deep_ladders_step4_plus=data.get("max_deep_ladders_step4_plus", defaults.max_deep_ladders_step4_plus),
            deep_ladder_start_step=data.get("deep_ladder_start_step", defaults.deep_ladder_start_step),
            trigger_threshold_multiplier=trigger,
            auto_cashout_multiplier=data.get("auto_cashout_multiplier", trigger),
            trigger_consecutive_rounds=data.get("trigger_consecutive_rounds", defaults.trigger_consecutive_rounds),
            snapshot_auto_step_threshold=data.get("snapshot_auto_step_threshold", defaults.snapshot_auto_step_threshold),
            timezone_name=data.get("timezone_name", defaults.timezone_name),
        )


@dataclass(frozen=True)
class BackendCeilings:
    """Admin-editable upper safety ceilings synced from Django control plane."""

    max_base_stake: Decimal = Decimal("200.00")
    max_steps_ceiling: int = 6
    max_single_bet_cap: Decimal = Decimal("15000.00")
    max_account_daily_stop_loss: Decimal = Decimal("18500.00")
    max_fleet_daily_stop_loss: Decimal = Decimal("37000.00")
    max_concurrent_ladders_ceiling: int = 3
    max_deep_ladders_ceiling: int = 2

    def __post_init__(self) -> None:
        object.__setattr__(self, "max_base_stake", quantize_money(parse_decimal(self.max_base_stake, "max_base_stake")))
        object.__setattr__(self, "max_steps_ceiling", parse_int(self.max_steps_ceiling, "max_steps_ceiling", min_value=1))
        object.__setattr__(
            self,
            "max_single_bet_cap",
            quantize_money(parse_decimal(self.max_single_bet_cap, "max_single_bet_cap")),
        )
        object.__setattr__(
            self,
            "max_account_daily_stop_loss",
            quantize_money(parse_decimal(self.max_account_daily_stop_loss, "max_account_daily_stop_loss")),
        )
        object.__setattr__(
            self,
            "max_fleet_daily_stop_loss",
            quantize_money(parse_decimal(self.max_fleet_daily_stop_loss, "max_fleet_daily_stop_loss")),
        )
        object.__setattr__(
            self,
            "max_concurrent_ladders_ceiling",
            parse_int(self.max_concurrent_ladders_ceiling, "max_concurrent_ladders_ceiling", min_value=1),
        )
        object.__setattr__(
            self,
            "max_deep_ladders_ceiling",
            parse_int(self.max_deep_ladders_ceiling, "max_deep_ladders_ceiling", min_value=0),
        )

    def to_dict(self) -> dict[str, Any]:
        return {
            "max_base_stake": str(self.max_base_stake),
            "max_steps_ceiling": self.max_steps_ceiling,
            "max_single_bet_cap": str(self.max_single_bet_cap),
            "max_account_daily_stop_loss": str(self.max_account_daily_stop_loss),
            "max_fleet_daily_stop_loss": str(self.max_fleet_daily_stop_loss),
            "max_concurrent_ladders_ceiling": self.max_concurrent_ladders_ceiling,
            "max_deep_ladders_ceiling": self.max_deep_ladders_ceiling,
        }

    @classmethod
    def from_dict(cls, data: Mapping[str, Any]) -> BackendCeilings:
        defaults = cls()
        return cls(
            max_base_stake=data.get("max_base_stake", defaults.max_base_stake),
            max_steps_ceiling=data.get("max_steps_ceiling", defaults.max_steps_ceiling),
            max_single_bet_cap=data.get("max_single_bet_cap", defaults.max_single_bet_cap),
            max_account_daily_stop_loss=data.get("max_account_daily_stop_loss", defaults.max_account_daily_stop_loss),
            max_fleet_daily_stop_loss=data.get("max_fleet_daily_stop_loss", defaults.max_fleet_daily_stop_loss),
            max_concurrent_ladders_ceiling=data.get(
                "max_concurrent_ladders_ceiling", defaults.max_concurrent_ladders_ceiling
            ),
            max_deep_ladders_ceiling=data.get("max_deep_ladders_ceiling", defaults.max_deep_ladders_ceiling),
        )


@dataclass(frozen=True)
class WatchdogConfig:
    """Admin-editable heartbeat, feed staleness, and tab-reload timers."""

    heartbeat_interval_sec: int = 20
    worker_offline_threshold_sec: int = 45
    ws_stale_threshold_sec: int = 20
    connection_overlay_threshold_sec: int = 8
    max_tab_reload_attempts: int = 3
    reload_cooldown_sec: int = 30

    def __post_init__(self) -> None:
        object.__setattr__(
            self,
            "heartbeat_interval_sec",
            parse_int(self.heartbeat_interval_sec, "heartbeat_interval_sec", min_value=1),
        )
        object.__setattr__(
            self,
            "worker_offline_threshold_sec",
            parse_int(self.worker_offline_threshold_sec, "worker_offline_threshold_sec", min_value=1),
        )
        object.__setattr__(
            self,
            "ws_stale_threshold_sec",
            parse_int(self.ws_stale_threshold_sec, "ws_stale_threshold_sec", min_value=1),
        )
        object.__setattr__(
            self,
            "connection_overlay_threshold_sec",
            parse_int(self.connection_overlay_threshold_sec, "connection_overlay_threshold_sec", min_value=1),
        )
        object.__setattr__(
            self,
            "max_tab_reload_attempts",
            parse_int(self.max_tab_reload_attempts, "max_tab_reload_attempts", min_value=0),
        )
        object.__setattr__(
            self,
            "reload_cooldown_sec",
            parse_int(self.reload_cooldown_sec, "reload_cooldown_sec", min_value=0),
        )
        if self.worker_offline_threshold_sec < self.heartbeat_interval_sec:
            raise ConfigurationError(
                "worker_offline_threshold_sec must be >= heartbeat_interval_sec"
            )

    def to_dict(self) -> dict[str, Any]:
        return {
            "heartbeat_interval_sec": self.heartbeat_interval_sec,
            "worker_offline_threshold_sec": self.worker_offline_threshold_sec,
            "ws_stale_threshold_sec": self.ws_stale_threshold_sec,
            "connection_overlay_threshold_sec": self.connection_overlay_threshold_sec,
            "max_tab_reload_attempts": self.max_tab_reload_attempts,
            "reload_cooldown_sec": self.reload_cooldown_sec,
        }

    @classmethod
    def from_dict(cls, data: Mapping[str, Any]) -> WatchdogConfig:
        defaults = cls()
        return cls(
            heartbeat_interval_sec=data.get("heartbeat_interval_sec", defaults.heartbeat_interval_sec),
            worker_offline_threshold_sec=data.get(
                "worker_offline_threshold_sec", defaults.worker_offline_threshold_sec
            ),
            ws_stale_threshold_sec=data.get("ws_stale_threshold_sec", defaults.ws_stale_threshold_sec),
            connection_overlay_threshold_sec=data.get(
                "connection_overlay_threshold_sec", defaults.connection_overlay_threshold_sec
            ),
            max_tab_reload_attempts=data.get("max_tab_reload_attempts", defaults.max_tab_reload_attempts),
            reload_cooldown_sec=data.get("reload_cooldown_sec", defaults.reload_cooldown_sec),
        )


@dataclass(frozen=True)
class EffectiveRiskConfig:
    """Resolved runtime config after applying min(local, ceiling) to every cap."""

    base_stake: Decimal
    multiplier: Decimal
    max_steps: int
    max_single_bet_cap: Decimal
    per_provider_profit_lock: Decimal
    fleet_daily_profit_target: Decimal
    account_daily_stop_loss: Decimal
    fleet_daily_stop_loss: Decimal
    max_concurrent_ladders: int
    max_deep_ladders_step4_plus: int
    deep_ladder_start_step: int
    trigger_threshold_multiplier: Decimal
    auto_cashout_multiplier: Decimal
    trigger_consecutive_rounds: int
    snapshot_auto_step_threshold: int
    timezone_name: str
    config_version: int
    source_ceilings: BackendCeilings = field(default_factory=BackendCeilings)

    def __post_init__(self) -> None:
        object.__setattr__(self, "config_version", parse_int(self.config_version, "config_version", min_value=1))
        auto_cashout = parse_decimal(self.auto_cashout_multiplier, "auto_cashout_multiplier")
        if auto_cashout <= Decimal("1.00"):
            raise ConfigurationError(f"auto_cashout_multiplier must be > 1.00 (got {auto_cashout})")
        object.__setattr__(self, "auto_cashout_multiplier", auto_cashout)
        validate_timezone_name(self.timezone_name)

    @property
    def zoneinfo(self) -> ZoneInfo:
        return ZoneInfo(self.timezone_name)

    def trading_day(self, dt: datetime | None = None) -> date:
        """Return the calendar trading day in the configured timezone."""
        return _resolve_datetime(dt, self.zoneinfo).date()

    def next_reset_at(self, dt: datetime | None = None) -> datetime:
        """Return the next midnight boundary in the configured timezone."""
        tz = self.zoneinfo
        current = _resolve_datetime(dt, tz)
        return datetime.combine(current.date() + timedelta(days=1), time.min, tzinfo=tz)

    def to_dict(self) -> dict[str, Any]:
        return {
            "base_stake": str(self.base_stake),
            "multiplier": str(self.multiplier),
            "max_steps": self.max_steps,
            "max_single_bet_cap": str(self.max_single_bet_cap),
            "per_provider_profit_lock": str(self.per_provider_profit_lock),
            "fleet_daily_profit_target": str(self.fleet_daily_profit_target),
            "account_daily_stop_loss": str(self.account_daily_stop_loss),
            "fleet_daily_stop_loss": str(self.fleet_daily_stop_loss),
            "max_concurrent_ladders": self.max_concurrent_ladders,
            "max_deep_ladders_step4_plus": self.max_deep_ladders_step4_plus,
            "deep_ladder_start_step": self.deep_ladder_start_step,
            "trigger_threshold_multiplier": str(self.trigger_threshold_multiplier),
            "auto_cashout_multiplier": str(self.auto_cashout_multiplier),
            "trigger_consecutive_rounds": self.trigger_consecutive_rounds,
            "snapshot_auto_step_threshold": self.snapshot_auto_step_threshold,
            "timezone_name": self.timezone_name,
            "config_version": self.config_version,
            "source_ceilings": self.source_ceilings.to_dict(),
        }

    @classmethod
    def from_dict(cls, data: Mapping[str, Any]) -> EffectiveRiskConfig:
        ceilings = BackendCeilings.from_dict(data.get("source_ceilings", {}))
        trigger = parse_decimal(data["trigger_threshold_multiplier"], "trigger_threshold_multiplier")
        auto_cashout = parse_decimal(
            data.get("auto_cashout_multiplier", trigger), "auto_cashout_multiplier"
        )
        return cls(
            base_stake=quantize_money(parse_decimal(data["base_stake"], "base_stake")),
            multiplier=parse_decimal(data["multiplier"], "multiplier"),
            max_steps=parse_int(data["max_steps"], "max_steps", min_value=1),
            max_single_bet_cap=quantize_money(parse_decimal(data["max_single_bet_cap"], "max_single_bet_cap")),
            per_provider_profit_lock=quantize_money(
                parse_decimal(data["per_provider_profit_lock"], "per_provider_profit_lock")
            ),
            fleet_daily_profit_target=quantize_money(
                parse_decimal(data["fleet_daily_profit_target"], "fleet_daily_profit_target")
            ),
            account_daily_stop_loss=quantize_money(
                parse_decimal(data["account_daily_stop_loss"], "account_daily_stop_loss")
            ),
            fleet_daily_stop_loss=quantize_money(
                parse_decimal(data["fleet_daily_stop_loss"], "fleet_daily_stop_loss")
            ),
            max_concurrent_ladders=parse_int(data["max_concurrent_ladders"], "max_concurrent_ladders", min_value=1),
            max_deep_ladders_step4_plus=parse_int(
                data["max_deep_ladders_step4_plus"], "max_deep_ladders_step4_plus", min_value=0
            ),
            deep_ladder_start_step=parse_int(data["deep_ladder_start_step"], "deep_ladder_start_step", min_value=1),
            trigger_threshold_multiplier=trigger,
            auto_cashout_multiplier=auto_cashout,
            trigger_consecutive_rounds=parse_int(
                data["trigger_consecutive_rounds"], "trigger_consecutive_rounds", min_value=1
            ),
            snapshot_auto_step_threshold=parse_int(
                data["snapshot_auto_step_threshold"], "snapshot_auto_step_threshold", min_value=1
            ),
            timezone_name=data["timezone_name"],
            config_version=parse_int(data["config_version"], "config_version", min_value=1),
            source_ceilings=ceilings,
        )


def resolve_effective_config(
    local_cfg: RiskConfig,
    ceilings: BackendCeilings,
    config_version: int,
) -> EffectiveRiskConfig:
    """Resolve effective limits by enforcing min(local, ceiling) on every cap."""
    version = parse_int(config_version, "config_version", min_value=1)
    effective_concurrent = min(local_cfg.max_concurrent_ladders, ceilings.max_concurrent_ladders_ceiling)
    effective_deep = min(
        local_cfg.max_deep_ladders_step4_plus,
        ceilings.max_deep_ladders_ceiling,
        effective_concurrent,
    )
    return EffectiveRiskConfig(
        base_stake=min(local_cfg.base_stake, ceilings.max_base_stake),
        multiplier=local_cfg.multiplier,
        max_steps=min(local_cfg.max_steps, ceilings.max_steps_ceiling),
        max_single_bet_cap=ceilings.max_single_bet_cap,
        per_provider_profit_lock=local_cfg.per_provider_profit_lock,
        fleet_daily_profit_target=local_cfg.fleet_daily_profit_target,
        account_daily_stop_loss=min(local_cfg.account_daily_stop_loss, ceilings.max_account_daily_stop_loss),
        fleet_daily_stop_loss=min(local_cfg.fleet_daily_stop_loss, ceilings.max_fleet_daily_stop_loss),
        max_concurrent_ladders=effective_concurrent,
        max_deep_ladders_step4_plus=effective_deep,
        deep_ladder_start_step=local_cfg.deep_ladder_start_step,
        trigger_threshold_multiplier=local_cfg.trigger_threshold_multiplier,
        auto_cashout_multiplier=local_cfg.auto_cashout_multiplier,
        trigger_consecutive_rounds=local_cfg.trigger_consecutive_rounds,
        snapshot_auto_step_threshold=local_cfg.snapshot_auto_step_threshold,
        timezone_name=local_cfg.timezone_name,
        config_version=version,
        source_ceilings=ceilings,
    )
