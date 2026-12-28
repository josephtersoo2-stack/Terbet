"""Dynamic Fleet Exposure Reservation and daily profit/loss lock manager."""

from __future__ import annotations

from dataclasses import dataclass
from datetime import date
from decimal import Decimal

from terbet_risk_core.config import EffectiveRiskConfig, parse_decimal, parse_int, quantize_money
from terbet_risk_core.progression import (
    ProgressionError,
    max_ladder_exposure,
    remaining_ladder_exposure,
    stake_for_step,
)
from terbet_risk_core.states import ProviderMode, TabState


@dataclass(frozen=True)
class ActiveLadderSnapshot:
    """Current exposure state of an open ladder on a provider wallet."""

    provider_id: str
    game_id: str
    current_step: int
    already_staked_ngn: Decimal = Decimal("0.00")
    active_unsettled_stake_ngn: Decimal = Decimal("0.00")
    ladder_id: str = ""

    def __post_init__(self) -> None:
        object.__setattr__(self, "current_step", parse_int(self.current_step, "current_step", min_value=1))
        object.__setattr__(
            self,
            "already_staked_ngn",
            quantize_money(parse_decimal(self.already_staked_ngn, "already_staked_ngn", allow_zero=True)),
        )
        object.__setattr__(
            self,
            "active_unsettled_stake_ngn",
            quantize_money(
                parse_decimal(self.active_unsettled_stake_ngn, "active_unsettled_stake_ngn", allow_zero=True)
            ),
        )


@dataclass(frozen=True)
class ProviderRiskSnapshot:
    """Daily PnL and safety status for a single provider account."""

    provider_id: str
    settled_daily_pnl_ngn: Decimal = Decimal("0.00")
    unresolved_journal_count: int = 0
    has_bet_unknown: bool = False
    has_reconciliation_required: bool = False
    auth_ok: bool = True
    mode: ProviderMode = ProviderMode.OBSERVE_ONLY

    def __post_init__(self) -> None:
        object.__setattr__(
            self,
            "settled_daily_pnl_ngn",
            quantize_money(
                parse_decimal(
                    self.settled_daily_pnl_ngn,
                    "settled_daily_pnl_ngn",
                    allow_zero=True,
                    allow_negative=True,
                )
            ),
        )
        object.__setattr__(
            self,
            "unresolved_journal_count",
            parse_int(self.unresolved_journal_count, "unresolved_journal_count", min_value=0),
        )


@dataclass(frozen=True)
class FleetRiskSnapshot:
    """Point-in-time fleet risk state evaluated before every entry."""

    trading_day: date
    providers: tuple[ProviderRiskSnapshot, ...]
    active_ladders: tuple[ActiveLadderSnapshot, ...] = ()
    config_verified: bool = True
    emergency_stopped: bool = False


@dataclass(frozen=True)
class ExposureBudget:
    """Calculated Dynamic Exposure Reservation snapshot."""

    effective_stop_loss_ngn: Decimal
    fleet_daily_pnl_ngn: Decimal
    settled_daily_loss_ngn: Decimal
    active_unsettled_stakes_ngn: Decimal
    reserved_remaining_exposure_ngn: Decimal
    available_budget_ngn: Decimal


@dataclass(frozen=True)
class EntryDecision:
    """Result returned by FleetRiskManager.authorize_entry()."""

    allowed: bool
    reason: str
    halt_state: TabState | None
    available_budget_ngn: Decimal
    reserved_exposure_ngn: Decimal
    candidate_stake_ngn: Decimal
    candidate_remaining_reserve_ngn: Decimal
    settled_daily_loss_ngn: Decimal
    active_unsettled_stakes_ngn: Decimal
    fleet_daily_pnl_ngn: Decimal


class FleetRiskManager:
    """Authorizes ladder entries and continuation steps using dynamic effective config."""

    def __init__(self, effective: EffectiveRiskConfig) -> None:
        self.effective = effective

    def update_config(self, effective: EffectiveRiskConfig) -> None:
        """Hot-reload resolved config without restarting the worker."""
        self.effective = effective

    def should_capture_auto_snapshot(self, step: int) -> bool:
        """Return True when the ladder step meets or exceeds the configured snapshot threshold."""
        return parse_int(step, "step", min_value=1) >= self.effective.snapshot_auto_step_threshold

    def compute_budget(self, snapshot: FleetRiskSnapshot) -> ExposureBudget:
        """Compute available fleet budget via Dynamic Exposure Reservation.

        Available Budget = Effective Fleet Stop-Loss
            - (Settled Daily Loss + Active Unsettled Stakes + Reserved Remaining Exposure)
        """
        fleet_pnl = quantize_money(
            sum((p.settled_daily_pnl_ngn for p in snapshot.providers), Decimal("0.00"))
        )
        # Capital-protective loss accounting: sum losing accounts' realized daily losses.
        settled_loss = quantize_money(
            sum(
                (-p.settled_daily_pnl_ngn for p in snapshot.providers if p.settled_daily_pnl_ngn < Decimal("0.00")),
                Decimal("0.00"),
            )
        )
        active_unsettled = quantize_money(
            sum((ladder.active_unsettled_stake_ngn for ladder in snapshot.active_ladders), Decimal("0.00"))
        )
        reserved_remaining = quantize_money(
            sum(
                (remaining_ladder_exposure(ladder.already_staked_ngn, self.effective) for ladder in snapshot.active_ladders),
                Decimal("0.00"),
            )
        )
        available = quantize_money(
            self.effective.fleet_daily_stop_loss - (settled_loss + active_unsettled + reserved_remaining)
        )
        return ExposureBudget(
            effective_stop_loss_ngn=self.effective.fleet_daily_stop_loss,
            fleet_daily_pnl_ngn=fleet_pnl,
            settled_daily_loss_ngn=settled_loss,
            active_unsettled_stakes_ngn=active_unsettled,
            reserved_remaining_exposure_ngn=reserved_remaining,
            available_budget_ngn=available,
        )

    def evaluate_locks(self, snapshot: FleetRiskSnapshot) -> dict[str, TabState | None]:
        """Return profit/loss lock state per provider (fleet lock overrides provider slices)."""
        fleet_pnl = sum((p.settled_daily_pnl_ngn for p in snapshot.providers), Decimal("0.00"))
        if fleet_pnl >= self.effective.fleet_daily_profit_target:
            return {p.provider_id: TabState.FLEET_LOCKED for p in snapshot.providers}

        result: dict[str, TabState | None] = {}
        for p in snapshot.providers:
            if p.settled_daily_pnl_ngn >= self.effective.per_provider_profit_lock:
                result[p.provider_id] = TabState.SLICE_LOCKED
            elif p.settled_daily_pnl_ngn <= -self.effective.account_daily_stop_loss:
                result[p.provider_id] = TabState.SLICE_LOCKED
            else:
                result[p.provider_id] = None
        return result

    def authorize_entry(
        self,
        *,
        provider_id: str,
        game_id: str,
        target_step: int,
        snapshot: FleetRiskSnapshot,
        existing_ladder_id: str = "",
    ) -> EntryDecision:
        """Validate whether a new ladder (step 1) or continuation step is permitted."""
        try:
            budget = self.compute_budget(snapshot)
        except ProgressionError as exc:
            return EntryDecision(
                allowed=False,
                reason=f"Invalid effective progression schedule: {exc}",
                halt_state=TabState.CONFIG_STALE,
                available_budget_ngn=Decimal("0.00"),
                reserved_exposure_ngn=Decimal("0.00"),
                candidate_stake_ngn=Decimal("0.00"),
                candidate_remaining_reserve_ngn=Decimal("0.00"),
                settled_daily_loss_ngn=Decimal("0.00"),
                active_unsettled_stakes_ngn=Decimal("0.00"),
                fleet_daily_pnl_ngn=Decimal("0.00"),
            )

        def deny(
            reason: str,
            halt_state: TabState | None = None,
            candidate_stake: Decimal = Decimal("0.00"),
            candidate_reserve: Decimal = Decimal("0.00"),
        ) -> EntryDecision:
            return EntryDecision(
                allowed=False,
                reason=reason,
                halt_state=halt_state,
                available_budget_ngn=budget.available_budget_ngn,
                reserved_exposure_ngn=budget.reserved_remaining_exposure_ngn,
                candidate_stake_ngn=candidate_stake,
                candidate_remaining_reserve_ngn=candidate_reserve,
                settled_daily_loss_ngn=budget.settled_daily_loss_ngn,
                active_unsettled_stakes_ngn=budget.active_unsettled_stakes_ngn,
                fleet_daily_pnl_ngn=budget.fleet_daily_pnl_ngn,
            )

        if snapshot.emergency_stopped:
            return deny("Fleet is emergency stopped", TabState.EMERGENCY_STOP)

        if not snapshot.config_verified:
            return deny("Backend configuration is unverified or stale", TabState.CONFIG_STALE)

        provider = next((p for p in snapshot.providers if p.provider_id == provider_id), None)
        if provider is None:
            return deny(f"Provider {provider_id!r} missing from risk snapshot", TabState.CONFIG_STALE)

        if not provider.auth_ok:
            return deny(f"Provider {provider_id!r} requires authentication", TabState.AUTH_REQUIRED)

        if provider.has_bet_unknown:
            return deny(
                f"Provider {provider_id!r} has an unresolved BET_UNKNOWN journal entry",
                TabState.BET_UNKNOWN,
            )

        if provider.has_reconciliation_required or provider.unresolved_journal_count > 0:
            return deny(
                f"Provider {provider_id!r} has unresolved reconciliation items "
                f"(count={provider.unresolved_journal_count})",
                TabState.RECONCILIATION_REQUIRED,
            )

        if budget.fleet_daily_pnl_ngn >= self.effective.fleet_daily_profit_target:
            return deny(
                f"Fleet daily profit target reached "
                f"({budget.fleet_daily_pnl_ngn} >= {self.effective.fleet_daily_profit_target})",
                TabState.FLEET_LOCKED,
            )

        if provider.settled_daily_pnl_ngn >= self.effective.per_provider_profit_lock:
            return deny(
                f"Provider {provider_id!r} profit lock reached "
                f"({provider.settled_daily_pnl_ngn} >= {self.effective.per_provider_profit_lock})",
                TabState.SLICE_LOCKED,
            )

        provider_settled_loss = (
            -provider.settled_daily_pnl_ngn
            if provider.settled_daily_pnl_ngn < Decimal("0.00")
            else Decimal("0.00")
        )
        if provider_settled_loss >= self.effective.account_daily_stop_loss:
            return deny(
                f"Provider {provider_id!r} account daily stop-loss reached "
                f"({provider.settled_daily_pnl_ngn} <= -{self.effective.account_daily_stop_loss})",
                TabState.SLICE_LOCKED,
            )

        try:
            candidate_stake = stake_for_step(target_step, self.effective, enforce_single_bet_cap=True)
            full_ladder_cap = max_ladder_exposure(self.effective, enforce_single_bet_cap=True)
        except ProgressionError as exc:
            return deny(str(exc), TabState.CONFIG_STALE)

        provider_ladders = [l for l in snapshot.active_ladders if l.provider_id == provider_id]

        if target_step == 1:
            if provider_ladders:
                return deny(
                    f"Provider {provider_id!r} already has an active ladder",
                    None,
                    candidate_stake=candidate_stake,
                    candidate_reserve=full_ladder_cap,
                )
            if len(snapshot.active_ladders) >= self.effective.max_concurrent_ladders:
                return deny(
                    f"max_concurrent_ladders reached "
                    f"({len(snapshot.active_ladders)} >= {self.effective.max_concurrent_ladders})",
                    None,
                    candidate_stake=candidate_stake,
                    candidate_reserve=full_ladder_cap,
                )
            if full_ladder_cap > budget.available_budget_ngn:
                return deny(
                    f"Dynamic exposure reservation denied: candidate worst-case {full_ladder_cap} "
                    f"exceeds available budget {budget.available_budget_ngn}",
                    None,
                    candidate_stake=candidate_stake,
                    candidate_reserve=full_ladder_cap,
                )
            if provider_settled_loss + candidate_stake > self.effective.account_daily_stop_loss:
                return deny(
                    f"Account daily stop-loss would be breached by stake {candidate_stake} "
                    f"(settled_loss={provider_settled_loss}, limit={self.effective.account_daily_stop_loss})",
                    TabState.SLICE_LOCKED,
                    candidate_stake=candidate_stake,
                    candidate_reserve=full_ladder_cap,
                )
            return EntryDecision(
                allowed=True,
                reason="Authorized new ladder entry",
                halt_state=None,
                available_budget_ngn=budget.available_budget_ngn,
                reserved_exposure_ngn=budget.reserved_remaining_exposure_ngn,
                candidate_stake_ngn=candidate_stake,
                candidate_remaining_reserve_ngn=full_ladder_cap,
                settled_daily_loss_ngn=budget.settled_daily_loss_ngn,
                active_unsettled_stakes_ngn=budget.active_unsettled_stakes_ngn,
                fleet_daily_pnl_ngn=budget.fleet_daily_pnl_ngn,
            )

        # Continuation step (target_step >= 2)
        matching_ladder = next(
            (
                l
                for l in provider_ladders
                if (existing_ladder_id and l.ladder_id == existing_ladder_id) or (not existing_ladder_id and l.game_id == game_id)
            ),
            None,
        )
        if matching_ladder is None:
            return deny(
                f"No matching active ladder found for {provider_id}/{game_id} at step {target_step}",
                TabState.RECONCILIATION_REQUIRED,
                candidate_stake=candidate_stake,
            )

        if target_step >= self.effective.deep_ladder_start_step:
            other_deep_count = sum(
                1
                for l in snapshot.active_ladders
                if l is not matching_ladder and l.current_step >= self.effective.deep_ladder_start_step
            )
            if other_deep_count >= self.effective.max_deep_ladders_step4_plus:
                return deny(
                    f"Deep-ladder concurrency cap reached at step>={self.effective.deep_ladder_start_step} "
                    f"({other_deep_count} >= {self.effective.max_deep_ladders_step4_plus})",
                    None,
                    candidate_stake=candidate_stake,
                )

        if budget.available_budget_ngn < Decimal("0.00"):
            return deny(
                f"Fleet stop-loss budget exhausted (available={budget.available_budget_ngn})",
                TabState.FLEET_LOCKED,
                candidate_stake=candidate_stake,
            )

        if provider_settled_loss + matching_ladder.active_unsettled_stake_ngn + candidate_stake > self.effective.account_daily_stop_loss:
            return deny(
                f"Account daily stop-loss would be breached by continuation stake {candidate_stake} "
                f"(settled_loss={provider_settled_loss}, unsettled={matching_ladder.active_unsettled_stake_ngn}, "
                f"limit={self.effective.account_daily_stop_loss})",
                TabState.SLICE_LOCKED,
                candidate_stake=candidate_stake,
            )

        candidate_reserve = remaining_ladder_exposure(matching_ladder.already_staked_ngn, self.effective)
        return EntryDecision(
            allowed=True,
            reason=f"Authorized continuation step {target_step}",
            halt_state=None,
            available_budget_ngn=budget.available_budget_ngn,
            reserved_exposure_ngn=budget.reserved_remaining_exposure_ngn,
            candidate_stake_ngn=candidate_stake,
            candidate_remaining_reserve_ngn=candidate_reserve,
            settled_daily_loss_ngn=budget.settled_daily_loss_ngn,
            active_unsettled_stakes_ngn=budget.active_unsettled_stakes_ngn,
            fleet_daily_pnl_ngn=budget.fleet_daily_pnl_ngn,
        )
