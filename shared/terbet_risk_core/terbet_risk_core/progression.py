"""Dynamic Decimal progression schedule and exposure calculators."""

from __future__ import annotations

from decimal import Decimal

from terbet_risk_core.config import EffectiveRiskConfig, RiskCoreError, parse_decimal, parse_int, quantize_money


class ProgressionError(RiskCoreError):
    """Base error for progression schedule violations."""


class StepOutOfRangeError(ProgressionError):
    """Raised when a ladder step is outside 1..effective.max_steps."""


class SingleBetCapExceededError(ProgressionError):
    """Raised when a computed stake exceeds effective.max_single_bet_cap."""


def stake_for_step(
    step: int,
    effective: EffectiveRiskConfig,
    *,
    enforce_single_bet_cap: bool = True,
) -> Decimal:
    """Compute exact stake for a 1-indexed step from effective config."""
    parsed_step = parse_int(step, "step", min_value=0)
    if parsed_step < 1 or parsed_step > effective.max_steps:
        raise StepOutOfRangeError(
            f"Step {parsed_step} is out of bounds for effective max_steps={effective.max_steps}"
        )
    raw = effective.base_stake * (effective.multiplier ** (parsed_step - 1))
    stake = quantize_money(raw)
    if enforce_single_bet_cap and stake > effective.max_single_bet_cap:
        raise SingleBetCapExceededError(
            f"Step {parsed_step} stake {stake} exceeds max_single_bet_cap={effective.max_single_bet_cap}"
        )
    return stake


def build_schedule(
    effective: EffectiveRiskConfig,
    *,
    enforce_single_bet_cap: bool = True,
) -> tuple[Decimal, ...]:
    """Return the full stake tuple for steps 1..effective.max_steps."""
    return tuple(
        stake_for_step(step, effective, enforce_single_bet_cap=enforce_single_bet_cap)
        for step in range(1, effective.max_steps + 1)
    )


def max_ladder_exposure(
    effective: EffectiveRiskConfig,
    *,
    enforce_single_bet_cap: bool = True,
) -> Decimal:
    """Return worst-case total stake across steps 1..effective.max_steps."""
    schedule = build_schedule(effective, enforce_single_bet_cap=enforce_single_bet_cap)
    return quantize_money(sum(schedule, Decimal("0.00")))


def cumulative_exposure_through_step(
    step: int,
    effective: EffectiveRiskConfig,
    *,
    enforce_single_bet_cap: bool = True,
) -> Decimal:
    """Return cumulative stake committed across steps 1..step."""
    parsed_step = parse_int(step, "step", min_value=0)
    if parsed_step < 1 or parsed_step > effective.max_steps:
        raise StepOutOfRangeError(
            f"Step {parsed_step} is out of bounds for effective max_steps={effective.max_steps}"
        )
    total = sum(
        (
            stake_for_step(s, effective, enforce_single_bet_cap=enforce_single_bet_cap)
            for s in range(1, parsed_step + 1)
        ),
        Decimal("0.00"),
    )
    return quantize_money(total)


def remaining_ladder_exposure(
    already_staked: Decimal | int | str,
    effective: EffectiveRiskConfig,
    *,
    enforce_single_bet_cap: bool = True,
) -> Decimal:
    """Return worst-case remaining exposure for an active ladder."""
    staked = quantize_money(parse_decimal(already_staked, "already_staked", allow_zero=True))
    cap = max_ladder_exposure(effective, enforce_single_bet_cap=enforce_single_bet_cap)
    remaining = cap - staked
    return quantize_money(remaining if remaining > Decimal("0.00") else Decimal("0.00"))
