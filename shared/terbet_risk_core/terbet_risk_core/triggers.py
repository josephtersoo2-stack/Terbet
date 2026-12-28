"""Exact round-bound triggers, atomic provider wallet lock, and tie-breaking."""

from __future__ import annotations

from collections import defaultdict
from dataclasses import dataclass, replace
from datetime import datetime
from decimal import Decimal
import threading
from typing import Mapping, Sequence

from terbet_risk_core.config import EffectiveRiskConfig, parse_decimal, parse_int
from terbet_risk_core.states import TriggerStatus


@dataclass(frozen=True)
class Trigger:
    """Entry trigger bound strictly to a single provider, game, and target round."""

    provider_id: str
    game_id: str
    target_round_id: str
    expiry_round_id: str
    streak_count: int
    created_at: datetime
    status: TriggerStatus = TriggerStatus.TRIGGER_READY
    tie_break_reason: str = ""

    def __post_init__(self) -> None:
        object.__setattr__(self, "streak_count", parse_int(self.streak_count, "streak_count", min_value=1))

    def expire(self, reason: str = "") -> Trigger:
        """Return a copy marked TRIGGER_EXPIRED."""
        return replace(self, status=TriggerStatus.TRIGGER_EXPIRED, tie_break_reason=reason)

    def consume(self) -> Trigger:
        """Return a copy marked TRIGGER_CONSUMED."""
        return replace(self, status=TriggerStatus.TRIGGER_CONSUMED)

    def matches_window(self, active_round_id: str, *, is_stale: bool = False) -> bool:
        """Return True only if trigger is ready, feed is fresh, and round ID matches exactly."""
        return (
            self.status == TriggerStatus.TRIGGER_READY
            and not is_stale
            and active_round_id == self.target_round_id
            and active_round_id == self.expiry_round_id
        )

    def evaluate_window(self, active_round_id: str, *, is_stale: bool = False) -> Trigger:
        """Enforce zero late entry: any mismatch or stale frame expires the trigger."""
        if self.status != TriggerStatus.TRIGGER_READY:
            return self
        if is_stale:
            return self.expire("stale_feed")
        if active_round_id != self.target_round_id or active_round_id != self.expiry_round_id:
            return self.expire(f"round_mismatch:expected={self.target_round_id},got={active_round_id}")
        return self


def evaluate_round_trigger(
    *,
    provider_id: str,
    game_id: str,
    recent_multipliers: Sequence[Decimal | int | str],
    target_round_id: str,
    effective: EffectiveRiskConfig,
    created_at: datetime,
    expiry_round_id: str | None = None,
) -> Trigger | None:
    """Create a round-bound Trigger when trailing rounds strictly fall below threshold."""
    streak = 0
    for raw_mult in reversed(recent_multipliers):
        mult = parse_decimal(raw_mult, "crash_multiplier", allow_zero=True)
        if mult < effective.trigger_threshold_multiplier:
            streak += 1
        else:
            break

    if streak < effective.trigger_consecutive_rounds:
        return None

    return Trigger(
        provider_id=provider_id,
        game_id=game_id,
        target_round_id=target_round_id,
        expiry_round_id=expiry_round_id or target_round_id,
        streak_count=streak,
        created_at=created_at,
        status=TriggerStatus.TRIGGER_READY,
    )


class ProviderWalletLock:
    """Atomic per-provider mutex enforcing max 1 active ladder per provider wallet."""

    def __init__(self) -> None:
        self._guard = threading.Lock()
        self._owners: dict[str, tuple[str, str]] = {}

    def acquire(self, provider_id: str, game_id: str, ladder_id: str) -> bool:
        """Attempt to claim exclusive ladder ownership on provider_id."""
        with self._guard:
            existing = self._owners.get(provider_id)
            if existing is not None:
                return existing == (game_id, ladder_id)
            self._owners[provider_id] = (game_id, ladder_id)
            return True

    def release(self, provider_id: str, ladder_id: str) -> bool:
        """Release the lock only if held by ladder_id."""
        with self._guard:
            existing = self._owners.get(provider_id)
            if existing is None or existing[1] != ladder_id:
                return False
            del self._owners[provider_id]
            return True

    def owner(self, provider_id: str) -> tuple[str, str] | None:
        with self._guard:
            return self._owners.get(provider_id)

    def is_locked(self, provider_id: str) -> bool:
        with self._guard:
            return provider_id in self._owners


def resolve_simultaneous_triggers(
    triggers: Sequence[Trigger],
    *,
    game_priority_by_provider: Mapping[str, Sequence[str]] | None = None,
) -> tuple[list[Trigger], list[Trigger]]:
    """Resolve simultaneous triggers on the same provider and round.

    Selection order:
      1. Longer consecutive qualifying streak wins.
      2. Tie-breaker: Game 1 (index 0 in game_priority_by_provider[provider_id],
         or first seen order when unconfigured) wins.
    Losing triggers are returned with status=TRIGGER_EXPIRED and tie_break_reason populated.
    """
    winners: list[Trigger] = []
    expired: list[Trigger] = []
    grouped: dict[tuple[str, str], list[tuple[int, Trigger]]] = defaultdict(list)

    for idx, trig in enumerate(triggers):
        if trig.status != TriggerStatus.TRIGGER_READY:
            expired.append(trig)
            continue
        grouped[(trig.provider_id, trig.target_round_id)].append((idx, trig))

    for (provider_id, _round_id), items in grouped.items():
        if len(items) == 1:
            winners.append(items[0][1])
            continue

        order = (game_priority_by_provider or {}).get(provider_id, ())

        def sort_key(pair: tuple[int, Trigger]) -> tuple[int, int, int]:
            idx, trig = pair
            try:
                game_rank = order.index(trig.game_id)
            except ValueError:
                game_rank = len(order) + idx
            # Higher streak first -> negate streak_count
            return (-trig.streak_count, game_rank, idx)

        ranked = sorted(items, key=sort_key)
        winner = ranked[0][1]
        runner_up = ranked[1][1]
        reason = (
            "longer_streak"
            if winner.streak_count > runner_up.streak_count
            else "game_1_tie_break"
        )
        winners.append(replace(winner, tie_break_reason=f"won:{reason}"))
        for _, loser in ranked[1:]:
            expired.append(loser.expire(f"lost:{reason}:winner={winner.game_id}"))

    return winners, expired
