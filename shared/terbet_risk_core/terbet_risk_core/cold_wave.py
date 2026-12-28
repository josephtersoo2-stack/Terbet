"""Parameterized Step-3 (or configured step) cold-wave policy evaluator."""

from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime, timedelta
from decimal import Decimal
from typing import Any, Mapping, Sequence

from terbet_risk_core.config import ConfigurationError, parse_bool, parse_decimal, parse_int


@dataclass(frozen=True)
class ColdWavePolicy:
    """Admin-editable policy evaluated deterministically before a configured ladder step."""

    enabled: bool = True
    trigger_step: int = 3
    observation_window: int = 10
    cold_threshold: Decimal = Decimal("1.50")
    min_cold_count: int = 6
    pause_duration_sec: int = 300
    discard_triggers_on_resume: bool = True
    require_manual_resume: bool = False

    def __post_init__(self) -> None:
        object.__setattr__(self, "enabled", parse_bool(self.enabled, "enabled"))
        object.__setattr__(self, "trigger_step", parse_int(self.trigger_step, "trigger_step", min_value=1))
        object.__setattr__(
            self,
            "observation_window",
            parse_int(self.observation_window, "observation_window", min_value=1),
        )
        object.__setattr__(self, "cold_threshold", parse_decimal(self.cold_threshold, "cold_threshold"))
        object.__setattr__(self, "min_cold_count", parse_int(self.min_cold_count, "min_cold_count", min_value=1))
        object.__setattr__(
            self,
            "pause_duration_sec",
            parse_int(self.pause_duration_sec, "pause_duration_sec", min_value=0),
        )
        object.__setattr__(
            self,
            "discard_triggers_on_resume",
            parse_bool(self.discard_triggers_on_resume, "discard_triggers_on_resume"),
        )
        object.__setattr__(
            self,
            "require_manual_resume",
            parse_bool(self.require_manual_resume, "require_manual_resume"),
        )
        if self.min_cold_count > self.observation_window:
            raise ConfigurationError("min_cold_count must be <= observation_window")

    def to_dict(self) -> dict[str, Any]:
        return {
            "enabled": self.enabled,
            "trigger_step": self.trigger_step,
            "observation_window": self.observation_window,
            "cold_threshold": str(self.cold_threshold),
            "min_cold_count": self.min_cold_count,
            "pause_duration_sec": self.pause_duration_sec,
            "discard_triggers_on_resume": self.discard_triggers_on_resume,
            "require_manual_resume": self.require_manual_resume,
        }

    @classmethod
    def from_dict(cls, data: Mapping[str, Any]) -> ColdWavePolicy:
        defaults = cls()
        return cls(
            enabled=data.get("enabled", defaults.enabled),
            trigger_step=data.get("trigger_step", defaults.trigger_step),
            observation_window=data.get("observation_window", defaults.observation_window),
            cold_threshold=data.get("cold_threshold", defaults.cold_threshold),
            min_cold_count=data.get("min_cold_count", defaults.min_cold_count),
            pause_duration_sec=data.get("pause_duration_sec", defaults.pause_duration_sec),
            discard_triggers_on_resume=data.get("discard_triggers_on_resume", defaults.discard_triggers_on_resume),
            require_manual_resume=data.get("require_manual_resume", defaults.require_manual_resume),
        )


@dataclass(frozen=True)
class ColdWaveEvaluation:
    """Outcome of evaluating ColdWavePolicy before placing a ladder step."""

    should_pause: bool
    reason: str
    cold_count: int
    window_size: int
    pause_until: datetime | None
    discard_triggers_on_resume: bool
    require_manual_resume: bool


def evaluate_cold_wave(
    *,
    policy: ColdWavePolicy,
    current_step: int,
    recent_multipliers: Sequence[Decimal | int | str],
    now: datetime,
) -> ColdWaveEvaluation:
    """Evaluate cold-wave pause condition strictly with Decimal comparisons."""
    step = parse_int(current_step, "current_step", min_value=1)
    if not policy.enabled:
        return ColdWaveEvaluation(
            should_pause=False,
            reason="cold_wave_policy_disabled",
            cold_count=0,
            window_size=0,
            pause_until=None,
            discard_triggers_on_resume=policy.discard_triggers_on_resume,
            require_manual_resume=policy.require_manual_resume,
        )

    if step != policy.trigger_step:
        return ColdWaveEvaluation(
            should_pause=False,
            reason=f"step_{step}_not_policy_trigger_step_{policy.trigger_step}",
            cold_count=0,
            window_size=0,
            pause_until=None,
            discard_triggers_on_resume=policy.discard_triggers_on_resume,
            require_manual_resume=policy.require_manual_resume,
        )

    window = recent_multipliers[-policy.observation_window :]
    cold_count = 0
    for raw_mult in window:
        mult = parse_decimal(raw_mult, "crash_multiplier", allow_zero=True)
        if mult < policy.cold_threshold:
            cold_count += 1

    if cold_count >= policy.min_cold_count:
        pause_until = (
            now + timedelta(seconds=policy.pause_duration_sec)
            if policy.pause_duration_sec > 0
            else None
        )
        return ColdWaveEvaluation(
            should_pause=True,
            reason=(
                f"cold_wave_detected:{cold_count}/{len(window)}_rounds_below_{policy.cold_threshold}"
            ),
            cold_count=cold_count,
            window_size=len(window),
            pause_until=pause_until,
            discard_triggers_on_resume=policy.discard_triggers_on_resume,
            require_manual_resume=policy.require_manual_resume,
        )

    return ColdWaveEvaluation(
        should_pause=False,
        reason=f"within_bounds:{cold_count}/{len(window)}_rounds_below_{policy.cold_threshold}",
        cold_count=cold_count,
        window_size=len(window),
        pause_until=None,
        discard_triggers_on_resume=policy.discard_triggers_on_resume,
        require_manual_resume=policy.require_manual_resume,
    )
