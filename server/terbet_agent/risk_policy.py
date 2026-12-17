from dataclasses import dataclass
from decimal import Decimal, InvalidOperation, ROUND_HALF_UP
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

DEFAULT_MAX_STEPS_CEILING = 6
DEFAULT_MAX_BASE_STAKE = Decimal("200.00")
DEFAULT_MAX_ACCOUNT_DAILY_STOP_LOSS = Decimal("18500.00")
DEFAULT_MAX_FLEET_DAILY_STOP_LOSS = Decimal("37000.00")
DEFAULT_MAX_SINGLE_BET_CAP = Decimal("15000.00")

DECIMAL_2DP = Decimal("0.01")


def _to_decimal(value: Any, default: Decimal = Decimal("0.00")) -> Decimal:
    if value is None:
        return default
    try:
        return Decimal(str(value)).quantize(DECIMAL_2DP, rounding=ROUND_HALF_UP)
    except (InvalidOperation, ValueError, TypeError):
        return default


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

    @staticmethod
    def _extract_profit_goal_from_message(user_message: str) -> Optional[tuple[float, int]]:
        """Extract (target_amount_ngn, days) when the user explicitly requests a profit goal."""
        import re

        text = (user_message or "").strip()
        if not text:
            return None
        lower = text.lower()
        goal_keywords = ("profit", "target", "make ", "earn ", "win ", "goal")
        if not any(k in lower for k in goal_keywords):
            return None

        # Match amounts like "profit of 500", "make ₦5,000", "target 1000", "500 naira", "500 today"
        amt_match = re.search(
            r"(?:profit|target|goal|make|earn|win)\s*(?:of\s*)?(?:₦|ngn\s*|n\s*)?(\d[\d,]*(?:\.\d+)?)\s*(k)?",
            lower,
        )
        if not amt_match:
            amt_match = re.search(
                r"(?:₦|ngn\s*)(\d[\d,]*(?:\.\d+)?)\s*(k)?",
                lower,
            )
        if not amt_match:
            return None

        raw_num = amt_match.group(1).replace(",", "")
        try:
            amount = float(raw_num)
        except ValueError:
            return None
        if amt_match.group(2) == "k":
            amount *= 1000.0
        if amount < 50.0 or amount > 10_000_000.0:
            return None

        days = 1
        days_match = re.search(r"in\s+(\d{1,2})\s*day", lower)
        if days_match:
            days = max(1, min(31, int(days_match.group(1))))
        elif "week" in lower:
            days = 7
        elif "month" in lower:
            days = 30
        return round(amount, 2), days

    @staticmethod
    def _extract_ceilings(orchestrator_config: Optional[Any]) -> dict[str, Any]:
        if orchestrator_config is None:
            return {
                "max_steps_ceiling": DEFAULT_MAX_STEPS_CEILING,
                "max_base_stake": DEFAULT_MAX_BASE_STAKE,
                "max_account_daily_stop_loss": DEFAULT_MAX_ACCOUNT_DAILY_STOP_LOSS,
                "max_fleet_daily_stop_loss": DEFAULT_MAX_FLEET_DAILY_STOP_LOSS,
                "max_single_bet_cap": DEFAULT_MAX_SINGLE_BET_CAP,
            }
        if isinstance(orchestrator_config, dict):
            getter = orchestrator_config.get
        else:
            getter = lambda k, d=None: getattr(orchestrator_config, k, d)
        return {
            "max_steps_ceiling": max(
                1, min(10, int(getter("max_steps_ceiling", DEFAULT_MAX_STEPS_CEILING) or DEFAULT_MAX_STEPS_CEILING))
            ),
            "max_base_stake": _to_decimal(
                getter("max_base_stake", DEFAULT_MAX_BASE_STAKE), DEFAULT_MAX_BASE_STAKE
            ),
            "max_account_daily_stop_loss": _to_decimal(
                getter("max_account_daily_stop_loss", DEFAULT_MAX_ACCOUNT_DAILY_STOP_LOSS),
                DEFAULT_MAX_ACCOUNT_DAILY_STOP_LOSS,
            ),
            "max_fleet_daily_stop_loss": _to_decimal(
                getter("max_fleet_daily_stop_loss", DEFAULT_MAX_FLEET_DAILY_STOP_LOSS),
                DEFAULT_MAX_FLEET_DAILY_STOP_LOSS,
            ),
            "max_single_bet_cap": (
                _to_decimal(getter("max_single_bet_cap", DEFAULT_MAX_SINGLE_BET_CAP), DEFAULT_MAX_SINGLE_BET_CAP)
                if getter("max_single_bet_cap", DEFAULT_MAX_SINGLE_BET_CAP) is not None
                else None
            ),
        }

    @classmethod
    def evaluate_hard_ceilings(
        cls,
        *,
        base_stake: Any = None,
        max_steps: Optional[int] = None,
        account_daily_stop_loss: Any = None,
        fleet_daily_stop_loss: Any = None,
        orchestrator_config: Optional[Any] = None,
    ) -> list[str]:
        """Validate proposed AI parameter changes against user hard risk ceilings using Decimal."""
        ceilings = cls._extract_ceilings(orchestrator_config)
        violations: list[str] = []

        if base_stake is not None:
            stake_dec = _to_decimal(base_stake)
            if stake_dec > ceilings["max_base_stake"]:
                violations.append(
                    f"base_stake ₦{stake_dec:.2f} exceeds hard ceiling ₦{ceilings['max_base_stake']:.2f}"
                )

        if max_steps is not None and int(max_steps) > ceilings["max_steps_ceiling"]:
            violations.append(
                f"max_steps {int(max_steps)} exceeds hard ceiling {ceilings['max_steps_ceiling']}"
            )

        if account_daily_stop_loss is not None:
            acc_sl_dec = _to_decimal(account_daily_stop_loss)
            if acc_sl_dec > ceilings["max_account_daily_stop_loss"]:
                violations.append(
                    f"account_daily_stop_loss ₦{acc_sl_dec:.2f} exceeds hard ceiling ₦{ceilings['max_account_daily_stop_loss']:.2f}"
                )

        if fleet_daily_stop_loss is not None:
            fleet_sl_dec = _to_decimal(fleet_daily_stop_loss)
            if fleet_sl_dec > ceilings["max_fleet_daily_stop_loss"]:
                violations.append(
                    f"fleet_daily_stop_loss ₦{fleet_sl_dec:.2f} exceeds hard ceiling ₦{ceilings['max_fleet_daily_stop_loss']:.2f}"
                )

        return violations

    @staticmethod
    def collect_plan_ceiling_summary(steps: list[Any]) -> tuple[bool, list[str]]:
        violations: list[str] = []
        requires_confirmation = False
        for step in steps or []:
            if getattr(step, "requires_copilot_confirmation", False):
                requires_confirmation = True
            for v in getattr(step, "ceiling_violations", []) or []:
                if v not in violations:
                    violations.append(v)
        return requires_confirmation, violations

    @classmethod
    def sanitize_execution_plan(
        cls,
        steps: list[Any],
        *,
        available_strategy_ids: list[str],
        wallet_balances: dict[str, float],
        default_provider_id: str = "FOOTBALL_COM",
        config: Optional[Any] = None,
        orchestrator_config: Optional[Any] = None,
        user_message: str = "",
    ) -> tuple[list[Any], bool, str]:
        """
        Deterministically clamp and validate every AutonomousStep in an agent execution_plan
        before returning it to Android. Enforces bankroll risk caps, strategy whitelists,
        UserOrchestratorConfig hard ceilings, safe parameter bounds, guaranteed CREATE_TARGET
        for profit goals, auto-REAL mode when funded, and an 8-step ceiling.
        """
        from terbet_agent.schemas import AutonomousStep

        max_risk_pct = int(
            getattr(config, "max_wallet_risk_percent", DEFAULT_MAX_WALLET_RISK_PERCENT)
            if config is not None
            else DEFAULT_MAX_WALLET_RISK_PERCENT
        )
        max_risk_pct = max(1, min(100, max_risk_pct))
        ceilings = cls._extract_ceilings(orchestrator_config)
        total_wallet_dec = sum(
            max(Decimal("0.00"), _to_decimal(v)) for v in (wallet_balances or {}).values()
        )
        total_wallet_ngn = float(total_wallet_dec)
        fallback_strategy = available_strategy_ids[0] if available_strategy_ids else None
        explicitly_paper = any(
            tok in (user_message or "").lower()
            for tok in ("paper", "demo", "simulate", "simulation", "practice", "test mode")
        )
        auto_execution_mode = "PAPER" if (explicitly_paper or total_wallet_dec <= Decimal("0.00")) else "REAL"

        working_steps = list(steps or [])
        reasons: list[str] = []
        adjusted = False

        # Deterministically guarantee CREATE_TARGET if user stated a profit goal and LLM skipped it
        parsed_goal = cls._extract_profit_goal_from_message(user_message)
        has_create_target = any(
            getattr(s, "command", "").upper() == "CREATE_TARGET" for s in working_steps
        )
        if parsed_goal and not has_create_target and working_steps:
            goal_amt, goal_days = parsed_goal
            chosen_strat = next(
                (getattr(s, "strategy_id", None) for s in working_steps if getattr(s, "strategy_id", None)),
                fallback_strategy,
            )
            default_sl = round(max(100.0, goal_amt * 0.6), 2)
            timeframe_label = "Daily" if goal_days == 1 else (f"{goal_days}-Day")
            working_steps.insert(
                0,
                AutonomousStep(
                    command="CREATE_TARGET",
                    target_amount_ngn=goal_amt,
                    days=goal_days,
                    stop_loss_ngn=default_sl,
                    target_title=f"AI {timeframe_label} Target (₦{int(goal_amt):,})",
                    provider_id=default_provider_id,
                    game_id="AVIATOR",
                    strategy_id=chosen_strat,
                    reason=f"Guaranteed target creation for ₦{int(goal_amt):,} profit goal.",
                ),
            )

        if not working_steps:
            return [], False, ""

        sanitized: list[Any] = []
        capped_steps = working_steps[:8]
        if len(working_steps) > 8:
            adjusted = True
            reasons.append("Capped execution_plan to 8 steps.")

        for step in capped_steps:
            updates: dict[str, Any] = {}
            step_violations: list[str] = list(getattr(step, "ceiling_violations", []) or [])
            cmd = getattr(step, "command", "HOLD")

            # Normalize provider_id for provider/game/target steps
            if cmd in (
                "CREATE_TARGET",
                "OPEN_PROVIDER",
                "LAUNCH_GAME_VISION",
                "START_AUTOPILOT",
                "UPDATE_ACCOUNT_SLICE",
            ):
                pid = (getattr(step, "provider_id", None) or "").strip().upper()
                if not pid:
                    updates["provider_id"] = default_provider_id

            # Auto-select REAL when funded (unless user asked for paper/demo)
            if cmd in ("OPEN_PROVIDER", "START_AUTOPILOT"):
                raw_mode = getattr(step, "execution_mode", None)
                if not raw_mode:
                    updates["execution_mode"] = auto_execution_mode
                elif raw_mode == "PAPER" and not explicitly_paper and total_wallet_dec > Decimal("0.00"):
                    updates["execution_mode"] = "REAL"

            # Strategy whitelist mapping
            strat_id = getattr(step, "strategy_id", None)
            if strat_id and available_strategy_ids and strat_id not in available_strategy_ids:
                matched = next(
                    (s for s in available_strategy_ids if s.lower() == strat_id.lower()),
                    fallback_strategy,
                )
                if matched:
                    updates["strategy_id"] = matched
                    adjusted = True
                    reasons.append(f"Mapped strategy '{strat_id}' to '{matched}'.")
            elif cmd == "CONFIGURE_STRATEGY" and not strat_id and fallback_strategy:
                updates["strategy_id"] = fallback_strategy

            # Clamp target stop-loss against wallet risk ceiling & fleet stop-loss ceiling
            if cmd == "CREATE_TARGET":
                target_amt = getattr(step, "target_amount_ngn", None)
                stop_loss = getattr(step, "stop_loss_ngn", None)
                if target_amt is not None and stop_loss is None:
                    stop_loss = round(max(100.0, float(target_amt) * 0.6), 2)
                    updates["stop_loss_ngn"] = stop_loss
                if stop_loss is not None:
                    stop_loss_dec = _to_decimal(stop_loss)
                    if total_wallet_dec > Decimal("0.00"):
                        max_sl_dec = (
                            total_wallet_dec * Decimal(max_risk_pct) / Decimal("100")
                        ).quantize(DECIMAL_2DP, rounding=ROUND_HALF_UP)
                        if max_sl_dec > Decimal("0.00") and stop_loss_dec > max_sl_dec:
                            stop_loss_dec = max_sl_dec
                            updates["stop_loss_ngn"] = float(stop_loss_dec)
                            adjusted = True
                            reasons.append(
                                f"Clamped target stop-loss to {max_risk_pct}% of wallet (₦{max_sl_dec:,.2f})."
                            )
                    if stop_loss_dec > ceilings["max_fleet_daily_stop_loss"]:
                        step_violations.append(
                            f"stop_loss ₦{stop_loss_dec:.2f} exceeds hard ceiling ₦{ceilings['max_fleet_daily_stop_loss']:.2f}"
                        )
                        updates["stop_loss_ngn"] = float(ceilings["max_fleet_daily_stop_loss"])
                        adjusted = True
                        reasons.append(step_violations[-1])
                if not getattr(step, "days", None):
                    updates["days"] = 1
                if not (getattr(step, "game_id", None) or "").strip():
                    updates["game_id"] = "AVIATOR"

            # Clamp strategy parameter overrides safely against both wallet caps & user hard ceilings
            if cmd in ("CONFIGURE_STRATEGY", "ADJUST_PARAMS", "UPDATE_TAB_STRATEGY_OVERRIDE"):
                raw_stake = getattr(step, "base_stake_ngn", None)
                if raw_stake is not None:
                    stake_dec = _to_decimal(raw_stake)
                    clamped_dec = max(Decimal("10.00"), min(Decimal("50000.00"), stake_dec))
                    if total_wallet_dec > Decimal("0.00"):
                        wallet_base_cap = max(
                            Decimal("10.00"),
                            (total_wallet_dec * Decimal("0.10")).quantize(DECIMAL_2DP, rounding=ROUND_HALF_UP),
                        )
                        clamped_dec = min(clamped_dec, wallet_base_cap)
                    if stake_dec > ceilings["max_base_stake"]:
                        step_violations.append(
                            f"base_stake ₦{stake_dec:.2f} exceeds hard ceiling ₦{ceilings['max_base_stake']:.2f}"
                        )
                        clamped_dec = min(clamped_dec, ceilings["max_base_stake"])
                    clamped_stake = float(clamped_dec)
                    if clamped_stake != float(raw_stake):
                        updates["base_stake_ngn"] = clamped_stake
                        adjusted = True
                        reasons.append(f"Clamped base_stake to ₦{clamped_dec:,.2f}.")

                raw_odds = getattr(step, "target_odds", None) or getattr(step, "auto_cashout_odds", None)
                if raw_odds is not None:
                    odds_dec = max(Decimal("1.05"), min(Decimal("10.00"), _to_decimal(raw_odds)))
                    clamped_odds = float(odds_dec)
                    if getattr(step, "target_odds", None) is not None and clamped_odds != step.target_odds:
                        updates["target_odds"] = clamped_odds
                        adjusted = True
                    if getattr(step, "auto_cashout_odds", None) is not None and clamped_odds != step.auto_cashout_odds:
                        updates["auto_cashout_odds"] = clamped_odds
                        adjusted = True

                raw_steps = getattr(step, "max_steps", None)
                if raw_steps is not None:
                    clamped_steps = max(1, min(10, int(raw_steps)))
                    if int(raw_steps) > ceilings["max_steps_ceiling"]:
                        step_violations.append(
                            f"max_steps {int(raw_steps)} exceeds hard ceiling {ceilings['max_steps_ceiling']}"
                        )
                        clamped_steps = min(clamped_steps, ceilings["max_steps_ceiling"])
                    if clamped_steps != raw_steps:
                        updates["max_steps"] = clamped_steps
                        adjusted = True
                        reasons.append(f"Clamped max_steps to {clamped_steps}.")

                raw_mult = getattr(step, "loss_multiplier", None)
                if raw_mult is not None:
                    mult_dec = max(Decimal("1.00"), min(Decimal("3.50"), _to_decimal(raw_mult)))
                    clamped_mult = float(mult_dec)
                    if clamped_mult != raw_mult:
                        updates["loss_multiplier"] = clamped_mult
                        adjusted = True

            if cmd == "UPDATE_ORCHESTRATOR_CONFIG":
                raw_fleet_sl = getattr(step, "fleet_daily_stop_loss_ngn", None)
                if raw_fleet_sl is not None:
                    fleet_sl_dec = _to_decimal(raw_fleet_sl)
                    if fleet_sl_dec > ceilings["max_fleet_daily_stop_loss"]:
                        step_violations.append(
                            f"fleet_daily_stop_loss ₦{fleet_sl_dec:.2f} exceeds hard ceiling ₦{ceilings['max_fleet_daily_stop_loss']:.2f}"
                        )
                        updates["fleet_daily_stop_loss_ngn"] = float(ceilings["max_fleet_daily_stop_loss"])
                        adjusted = True
                        reasons.append(step_violations[-1])

            if cmd == "UPDATE_ACCOUNT_SLICE":
                raw_acc_sl = getattr(step, "account_daily_stop_loss_ngn", None)
                if raw_acc_sl is not None:
                    acc_sl_dec = _to_decimal(raw_acc_sl)
                    if acc_sl_dec > ceilings["max_account_daily_stop_loss"]:
                        step_violations.append(
                            f"account_daily_stop_loss ₦{acc_sl_dec:.2f} exceeds hard ceiling ₦{ceilings['max_account_daily_stop_loss']:.2f}"
                        )
                        updates["account_daily_stop_loss_ngn"] = float(ceilings["max_account_daily_stop_loss"])
                        adjusted = True
                        reasons.append(step_violations[-1])

            if cmd == "LAUNCH_GAME_VISION":
                tg = (getattr(step, "target_game", None) or getattr(step, "game_id", None) or "").strip()
                if not tg:
                    updates["target_game"] = "AVIATOR"

            if step_violations:
                updates["requires_copilot_confirmation"] = True
                updates["ceiling_violations"] = step_violations

            sanitized.append(step.model_copy(update=updates) if updates else step)

        return sanitized, adjusted, " ".join(reasons)[:255]


def validate_mid_game_action(
    snapshot: WorldStateSnapshot,
    action: MidGameAction,
    config: Optional[Any] = None,
) -> RiskValidationResult:
    """Module-level convenience wrapper around HardRiskValidator.validate_mid_game_action."""
    return HardRiskValidator.validate_mid_game_action(snapshot, action, config=config)

