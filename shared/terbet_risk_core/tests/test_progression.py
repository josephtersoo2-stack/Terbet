from decimal import Decimal
import pytest

from terbet_risk_core import (
    BackendCeilings,
    RiskConfig,
    SingleBetCapExceededError,
    StepOutOfRangeError,
    build_schedule,
    cumulative_exposure_through_step,
    max_ladder_exposure,
    remaining_ladder_exposure,
    resolve_effective_config,
    stake_for_step,
)


def test_default_six_step_decimal_schedule():
    eff = resolve_effective_config(RiskConfig(), BackendCeilings(), config_version=1)
    schedule = build_schedule(eff)
    assert schedule == (
        Decimal("50.00"),
        Decimal("150.00"),
        Decimal("450.00"),
        Decimal("1350.00"),
        Decimal("4050.00"),
        Decimal("12150.00"),
    )
    assert max_ladder_exposure(eff) == Decimal("18200.00")
    assert cumulative_exposure_through_step(3, eff) == Decimal("650.00")
    assert remaining_ladder_exposure("650.00", eff) == Decimal("17550.00")
    assert remaining_ladder_exposure("19000.00", eff) == Decimal("0.00")


def test_step_out_of_range_rejected():
    eff = resolve_effective_config(RiskConfig(), BackendCeilings(), config_version=1)
    with pytest.raises(StepOutOfRangeError):
        stake_for_step(0, eff)
    with pytest.raises(StepOutOfRangeError):
        stake_for_step(7, eff)
    with pytest.raises(StepOutOfRangeError):
        cumulative_exposure_through_step(7, eff)


def test_dynamic_custom_admin_schedule():
    local_cfg = RiskConfig.from_dict(
        {
            "base_stake": "100.00",
            "multiplier": "2",
            "max_steps": 5,
        }
    )
    eff = resolve_effective_config(local_cfg, BackendCeilings(), config_version=2)
    assert build_schedule(eff) == (
        Decimal("100.00"),
        Decimal("200.00"),
        Decimal("400.00"),
        Decimal("800.00"),
        Decimal("1600.00"),
    )
    assert max_ladder_exposure(eff) == Decimal("3100.00")
    with pytest.raises(StepOutOfRangeError):
        stake_for_step(6, eff)


def test_dynamic_fractional_multiplier_schedule():
    local_cfg = RiskConfig.from_dict(
        {
            "base_stake": "50.00",
            "multiplier": "2.5",
            "max_steps": 4,
        }
    )
    eff = resolve_effective_config(local_cfg, BackendCeilings(), config_version=3)
    assert build_schedule(eff) == (
        Decimal("50.00"),
        Decimal("125.00"),
        Decimal("312.50"),
        Decimal("781.25"),
    )
    assert max_ladder_exposure(eff) == Decimal("1268.75")


def test_dynamic_single_bet_cap_enforcement():
    local_cfg = RiskConfig.from_dict({"base_stake": "50.00", "multiplier": "3", "max_steps": 6})
    lower_cap = BackendCeilings.from_dict({"max_single_bet_cap": "10000.00"})
    eff_low = resolve_effective_config(local_cfg, lower_cap, config_version=4)

    assert stake_for_step(5, eff_low) == Decimal("4050.00")
    with pytest.raises(SingleBetCapExceededError):
        stake_for_step(6, eff_low)
    with pytest.raises(SingleBetCapExceededError):
        max_ladder_exposure(eff_low)

    higher_cap = BackendCeilings.from_dict({"max_single_bet_cap": "25000.00"})
    eff_high = resolve_effective_config(local_cfg, higher_cap, config_version=5)
    assert stake_for_step(6, eff_high) == Decimal("12150.00")
