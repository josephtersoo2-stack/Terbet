from dataclasses import dataclass
from typing import Any, Optional

from terbet_agent.schemas import (
    AssignStrategyAction,
    HoldAction,
    MidGameAction,
    PauseTabAction,
    PlannedGameSplit,
    SwitchTabAction,
    TabScoutState,
    TargetPlanProposal,
    WorldStateSnapshot,
)

DEFAULT_MIN_DWELL_ROUNDS = 10
DEFAULT_MAX_WALLET_RISK_PERCENT = 30
COLD_STREAK_OVERRIDE_THRESHOLD = 4
STOP_LOSS_COOLDOWN_ROUNDS = 20


@dataclass(frozen=True)
class RiskValidationResult:
    final_action: MidGameAction
    was_blocked: bool
    block_reason: str = ""


class HardRiskValidator:
    """
    Deterministic, non-bypassable risk policy gate executed on every MidGameAction
    and TargetPlanProposal before returning a decision to the Android client.
    """

    @staticmethod
    def _find_tab(snapshot: WorldStateSnapshot, tab_id: str) -> Optional[TabScoutState]:
        for tab in snapshot.open_tabs:
            if tab.tab_id == tab_id:
                return tab
        return None

    @classmethod
    def validate_mid_game_action(
        cls,
        snapshot: WorldStateSnapshot,
        action: MidGameAction,
        config: Optional[Any] = None,
    ) -> RiskValidationResult:
        min_dwell_rounds = int(
            getattr(config, "min_dwell_rounds_before_switch", DEFAULT_MIN_DWELL_ROUNDS)
            if config is not None
            else DEFAULT_MIN_DWELL_ROUNDS
        )

        # Rule 5 (Highest Priority): Global Daily Stop-Loss Lock
        if (
            snapshot.global_daily_stop_loss_ngn > 0
            and snapshot.daily_current_pnl_ngn
            <= -abs(snapshot.global_daily_stop_loss_ngn)
        ):
            if action.command in ("RESUME_TAB", "SWITCH_TAB"):
                target_tab_id = (
                    action.from_tab_id
                    if isinstance(action, SwitchTabAction)
                    else action.tab_id
                )
                reason = (
                    f"RiskPolicy: Global daily stop-loss reached "
                    f"(PnL {snapshot.daily_current_pnl_ngn:.2f} <= "
                    f"-{abs(snapshot.global_daily_stop_loss_ngn):.2f} NGN). "
                    f"Overriding {action.command} with PAUSE_TAB."
                )
                return RiskValidationResult(
                    final_action=PauseTabAction(
                        tab_id=target_tab_id,
                        cooldown_rounds=STOP_LOSS_COOLDOWN_ROUNDS,
                        reason=reason,
                    ),
                    was_blocked=True,
                    block_reason=reason,
                )

        # Rules 1, 2, 3: SWITCH_TAB safety checks
        if isinstance(action, SwitchTabAction):
            source_tab = cls._find_tab(snapshot, action.from_tab_id)
            dest_tab = cls._find_tab(snapshot, action.to_tab_id)

            if source_tab is None or dest_tab is None:
                reason = (
                    f"RiskPolicy: Unknown tab_id in SWITCH_TAB "
                    f"({action.from_tab_id} -> {action.to_tab_id})."
                )
                return RiskValidationResult(
                    final_action=HoldAction(reason=reason),
                    was_blocked=True,
                    block_reason=reason,
                )

            if action.from_tab_id == action.to_tab_id:
                reason = "RiskPolicy: SWITCH_TAB source and destination tabs are identical."
                return RiskValidationResult(
                    final_action=HoldAction(reason=reason),
                    was_blocked=True,
                    block_reason=reason,
                )

            # Rule 1: No Mid-Bet Switching
            if source_tab.has_in_flight_bet:
                reason = "RiskPolicy: In-flight bet active."
                return RiskValidationResult(
                    final_action=HoldAction(reason=reason),
                    was_blocked=True,
                    block_reason=reason,
                )

            # Rule 2: Martingale Recovery Protection
            if (
                source_tab.current_step > 1
                and snapshot.martingale_switch_policy == "FINISH_RECOVERY"
            ):
                reason = (
                    f"RiskPolicy: Martingale recovery active on step {source_tab.current_step} "
                    f"under FINISH_RECOVERY policy."
                )
                return RiskValidationResult(
                    final_action=HoldAction(reason=reason),
                    was_blocked=True,
                    block_reason=reason,
                )

            # Rule 3: Anti-Flip-Flop Hysteresis
            if (
                source_tab.rounds_since_last_switch < min_dwell_rounds
                and source_tab.cold_1x_count_last_10 < COLD_STREAK_OVERRIDE_THRESHOLD
            ):
                reason = (
                    f"RiskPolicy: Anti-flip-flop dwell guard active "
                    f"({source_tab.rounds_since_last_switch}/{min_dwell_rounds} rounds; "
                    f"cold_1x_count_last_10={source_tab.cold_1x_count_last_10})."
                )
                return RiskValidationResult(
                    final_action=HoldAction(reason=reason),
                    was_blocked=True,
                    block_reason=reason,
                )

        # Rule 4: Strategy Whitelist
        if isinstance(action, AssignStrategyAction):
            if action.strategy_id not in snapshot.available_strategy_ids:
                reason = (
                    f"RiskPolicy: Strategy '{action.strategy_id}' is not in "
                    f"subscriber available_strategy_ids."
                )
                return RiskValidationResult(
                    final_action=HoldAction(reason=reason),
                    was_blocked=True,
                    block_reason=reason,
                )

        # Structural check: ensure tab-targeted actions reference a known open tab when tabs exist
        if snapshot.open_tabs and hasattr(action, "tab_id"):
            tab_id = getattr(action, "tab_id", "")
            if cls._find_tab(snapshot, tab_id) is None:
                reason = f"RiskPolicy: Unknown tab_id '{tab_id}' for {action.command}."
                return RiskValidationResult(
                    final_action=HoldAction(reason=reason),
                    was_blocked=True,
                    block_reason=reason,
                )

        return RiskValidationResult(
            final_action=action,
            was_blocked=False,
            block_reason="",
        )

    @classmethod
    def validate_target_plan_proposal(
        cls,
        proposal: TargetPlanProposal,
        wallet_balances: dict[str, float],
        available_strategy_ids: list[str],
        config: Optional[Any] = None,
    ) -> tuple[TargetPlanProposal, bool, str]:
        """Enforce max_wallet_risk_percent bankroll ceiling and strategy whitelist on GoalPlanner proposals."""
        max_risk_pct = int(
            getattr(config, "max_wallet_risk_percent", DEFAULT_MAX_WALLET_RISK_PERCENT)
            if config is not None
            else DEFAULT_MAX_WALLET_RISK_PERCENT
        )
        max_risk_pct = max(1, min(100, max_risk_pct))

        reasons: list[str] = []
        adjusted = False

        total_wallet_ngn = sum(
            max(0.0, float(v)) for v in (wallet_balances or {}).values()
        )
        recommended_stop_loss = proposal.recommended_daily_stop_loss_ngn

        if total_wallet_ngn > 0:
            max_allowed_stop_loss = round(
                total_wallet_ngn * (max_risk_pct / 100.0), 2
            )
            if max_allowed_stop_loss > 0 and recommended_stop_loss > max_allowed_stop_loss:
                recommended_stop_loss = max_allowed_stop_loss
                adjusted = True
                reasons.append(
                    f"Clamped daily stop-loss to {max_risk_pct}% of total wallet "
                    f"(₦{max_allowed_stop_loss:,.2f})."
                )

        sanitized_splits: list[PlannedGameSplit] = []
        fallback_strategy = available_strategy_ids[0] if available_strategy_ids else None
        for split in proposal.splits:
            strat_id = split.strategy_id
            if available_strategy_ids and strat_id not in available_strategy_ids:
                strat_id = fallback_strategy or strat_id
                adjusted = True
                reasons.append(
                    f"Mapped unlisted strategy '{split.strategy_id}' to '{strat_id}'."
                )
            sanitized_splits.append(
                split.model_copy(update={"strategy_id": strat_id})
            )

        if not adjusted:
            return proposal, False, ""

        updated = proposal.model_copy(
            update={
                "recommended_daily_stop_loss_ngn": recommended_stop_loss,
                "splits": sanitized_splits,
            }
        )
        return updated, True, " ".join(reasons)[:255]


def validate_mid_game_action(
    snapshot: WorldStateSnapshot,
    action: MidGameAction,
    config: Optional[Any] = None,
) -> RiskValidationResult:
    """Module-level convenience wrapper around HardRiskValidator.validate_mid_game_action."""
    return HardRiskValidator.validate_mid_game_action(snapshot, action, config=config)
