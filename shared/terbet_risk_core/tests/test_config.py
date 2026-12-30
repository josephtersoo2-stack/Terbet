from datetime import datetime, timezone
from decimal import Decimal
import pytest

from terbet_risk_core import (
    BackendCeilings,
    ConfigurationError,
    EffectiveRiskConfig,
    RiskConfig,
    WatchdogConfig,
    parse_decimal,
    resolve_effective_config,
)


def test_default_seed_values_and_round_trips():
    cfg = RiskConfig()
    assert cfg.base_stake == Decimal("50.00")
    assert cfg.multiplier == Decimal("3")
    assert cfg.max_steps == 6
    assert cfg.per_provider_profit_lock == Decimal("1700.00")
    assert cfg.fleet_daily_profit_target == Decimal("5000.00")
    assert cfg.account_daily_stop_loss == Decimal("18500.00")
    assert cfg.fleet_daily_stop_loss == Decimal("37000.00")
    assert cfg.max_concurrent_ladders == 3
    assert cfg.max_deep_ladders_step4_plus == 2
    assert cfg.deep_ladder_start_step == 4
    assert cfg.trigger_threshold_multiplier == Decimal("1.50")
    assert cfg.trigger_consecutive_rounds == 2
    assert cfg.snapshot_auto_step_threshold == 4
    assert cfg.timezone_name == "Africa/Lagos"

    assert RiskConfig.from_dict(cfg.to_dict()) == cfg

    ceilings = BackendCeilings()
    assert ceilings.max_base_stake == Decimal("200.00")
    assert ceilings.max_steps_ceiling == 6
    assert ceilings.max_single_bet_cap == Decimal("15000.00")
    assert ceilings.max_account_daily_stop_loss == Decimal("18500.00")
    assert ceilings.max_fleet_daily_stop_loss == Decimal("37000.00")
    assert ceilings.max_concurrent_ladders_ceiling == 3
    assert ceilings.max_deep_ladders_ceiling == 2
    assert BackendCeilings.from_dict(ceilings.to_dict()) == ceilings

    watchdog = WatchdogConfig()
    assert watchdog.heartbeat_interval_sec == 20
    assert watchdog.worker_offline_threshold_sec == 45
    assert watchdog.ws_stale_threshold_sec == 20
    assert watchdog.connection_overlay_threshold_sec == 8
    assert watchdog.max_tab_reload_attempts == 3
    assert watchdog.reload_cooldown_sec == 30
    assert WatchdogConfig.from_dict(watchdog.to_dict()) == watchdog

    effective = resolve_effective_config(cfg, ceilings, config_version=7)
    assert effective.config_version == 7
    assert EffectiveRiskConfig.from_dict(effective.to_dict()) == effective


def test_strict_no_float_and_validation_errors():
    with pytest.raises(ConfigurationError):
        parse_decimal(1.5, "trigger_threshold_multiplier")
    with pytest.raises(ConfigurationError):
        parse_decimal(True, "base_stake")
    with pytest.raises(ConfigurationError):
        RiskConfig(base_stake=50.0)  # type: ignore[arg-type]
    with pytest.raises(ConfigurationError):
        RiskConfig(multiplier=0)
    with pytest.raises(ConfigurationError):
        RiskConfig(max_steps=0)
    with pytest.raises(ConfigurationError):
        RiskConfig(timezone_name="Invalid/Zone")
    with pytest.raises(ConfigurationError):
        WatchdogConfig(heartbeat_interval_sec=30, worker_offline_threshold_sec=20)
    with pytest.raises(ConfigurationError):
        resolve_effective_config(RiskConfig(), BackendCeilings(), config_version=0)


def test_resolve_effective_config_enforces_min_local_and_ceiling():
    local_cfg = RiskConfig.from_dict(
        {
            "base_stake": "350.00",
            "max_steps": 9,
            "account_daily_stop_loss": "25000.00",
            "fleet_daily_stop_loss": "60000.00",
            "max_concurrent_ladders": 5,
            "max_deep_ladders_step4_plus": 4,
            "trigger_threshold_multiplier": "1.80",
            "trigger_consecutive_rounds": 3,
            "snapshot_auto_step_threshold": 5,
        }
    )
    ceilings = BackendCeilings.from_dict(
        {
            "max_base_stake": "200.00",
            "max_steps_ceiling": 6,
            "max_single_bet_cap": "12000.00",
            "max_account_daily_stop_loss": "18500.00",
            "max_fleet_daily_stop_loss": "37000.00",
            "max_concurrent_ladders_ceiling": 3,
            "max_deep_ladders_ceiling": 2,
        }
    )
    eff = resolve_effective_config(local_cfg, ceilings, config_version=12)
    assert eff.base_stake == Decimal("200.00")
    assert eff.max_steps == 6
    assert eff.max_single_bet_cap == Decimal("12000.00")
    assert eff.account_daily_stop_loss == Decimal("18500.00")
    assert eff.fleet_daily_stop_loss == Decimal("37000.00")
    assert eff.max_concurrent_ladders == 3
    assert eff.max_deep_ladders_step4_plus == 2
    assert eff.trigger_threshold_multiplier == Decimal("1.80")
    assert eff.trigger_consecutive_rounds == 3
    assert eff.snapshot_auto_step_threshold == 5

    # Lowering concurrent ceiling clamps deep ladders as well
    tighter_ceilings = BackendCeilings(max_concurrent_ladders_ceiling=1, max_deep_ladders_ceiling=2)
    eff_tight = resolve_effective_config(local_cfg, tighter_ceilings, config_version=13)
    assert eff_tight.max_concurrent_ladders == 1
    assert eff_tight.max_deep_ladders_step4_plus == 1


def test_africa_lagos_midnight_reset_boundary():
    eff = resolve_effective_config(RiskConfig(), BackendCeilings(), config_version=1)
    # Africa/Lagos is UTC+1 year-round (no DST)
    before_midnight_utc = datetime(2026, 12, 28, 22, 59, 59, tzinfo=timezone.utc)
    at_midnight_utc = datetime(2026, 12, 28, 23, 0, 0, tzinfo=timezone.utc)

    assert eff.trading_day(before_midnight_utc).isoformat() == "2026-12-28"
    assert eff.trading_day(at_midnight_utc).isoformat() == "2026-12-29"

    next_reset = eff.next_reset_at(before_midnight_utc)
    assert next_reset.utcoffset().total_seconds() == 3600  # type: ignore[union-attr]
    assert next_reset.isoformat() == "2026-12-29T00:00:00+01:00"
    assert next_reset.astimezone(timezone.utc) == at_midnight_utc

    with pytest.raises(ConfigurationError):
        eff.trading_day(datetime(2026, 12, 28, 12, 0, 0))


def test_separate_trigger_and_auto_cashout_multipliers():
    cfg = RiskConfig.from_dict(
        {
            "trigger_threshold_multiplier": "2.00",
            "auto_cashout_multiplier": "1.50",
        }
    )
    assert cfg.trigger_threshold_multiplier == Decimal("2.00")
    assert cfg.auto_cashout_multiplier == Decimal("1.50")
    eff = resolve_effective_config(cfg, BackendCeilings(), config_version=5)
    assert eff.trigger_threshold_multiplier == Decimal("2.00")
    assert eff.auto_cashout_multiplier == Decimal("1.50")
    round_trip = EffectiveRiskConfig.from_dict(eff.to_dict())
    assert round_trip.trigger_threshold_multiplier == Decimal("2.00")
    assert round_trip.auto_cashout_multiplier == Decimal("1.50")

    # Legacy payloads omitting auto_cashout_multiplier fall back cleanly to trigger_threshold_multiplier
    legacy = RiskConfig.from_dict({"trigger_threshold_multiplier": "1.80"})
    assert legacy.auto_cashout_multiplier == Decimal("1.80")
    legacy_eff_dict = eff.to_dict()
    legacy_eff_dict.pop("auto_cashout_multiplier")
    legacy_eff = EffectiveRiskConfig.from_dict(legacy_eff_dict)
    assert legacy_eff.auto_cashout_multiplier == Decimal("2.00")

    # auto_cashout_multiplier must be > 1.00 and never float
    with pytest.raises(ConfigurationError):
        RiskConfig(trigger_threshold_multiplier=Decimal("2.00"), auto_cashout_multiplier=Decimal("1.00"))
    with pytest.raises(ConfigurationError):
        RiskConfig.from_dict({"trigger_threshold_multiplier": "2.00", "auto_cashout_multiplier": 1.5})
