from dataclasses import dataclass
from decimal import Decimal
from typing import Any, Optional

from api.models import CloudBetLedger
from terbet_agent.agents import run_mid_game_decision_async
from terbet_agent.provider_factory import get_active_prompt_config
from terbet_agent.risk_policy import validate_mid_game_action
from terbet_agent.schemas import TabScoutState, WorldStateSnapshot


@dataclass(frozen=True)
class EvalSummary:
    cases_evaluated: int
    data_source: str
    dry_run: bool
    schema_validity_rate_pct: float
    risk_policy_violation_attempts: int
    tab_switch_frequency_pct: float
    avg_latency_ms: float
    total_prompt_tokens: int
    total_completion_tokens: int
    total_estimated_cost_usd: Decimal

    def format_report(self) -> str:
        lines = [
            "=== TerBet AI Agent Offline Replay Evaluation (pydantic-evals) ===",
            f"Data Source                  : {self.data_source}",
            f"Mode                         : {'DRY-RUN (TestModel, $0.00)' if self.dry_run else 'LIVE PROVIDER'}",
            f"Cases Evaluated              : {self.cases_evaluated}",
            f"Schema Validity Rate         : {self.schema_validity_rate_pct:.1f}%",
            f"Risk Policy Violation Blocks : {self.risk_policy_violation_attempts}",
            f"Tab Switch Frequency         : {self.tab_switch_frequency_pct:.1f}%",
            f"Average Latency              : {self.avg_latency_ms:.1f} ms",
            f"Total Tokens (in / out)      : {self.total_prompt_tokens} / {self.total_completion_tokens}",
            f"Total Estimated Cost (USD)   : ${self.total_estimated_cost_usd:.6f}",
        ]
        return "\n".join(lines)


def build_synthetic_snapshots() -> list[tuple[str, WorldStateSnapshot, dict[str, Any]]]:
    """Bundled synthetic crash-multiplier scenarios used when CloudBetLedger is empty."""
    return [
        (
            "steady_green_dwell",
            WorldStateSnapshot(
                autonomy_mode="FULL_AUTOPILOT",
                daily_target_ngn=10000.0,
                daily_current_pnl_ngn=2500.0,
                global_daily_stop_loss_ngn=5000.0,
                martingale_switch_policy="FINISH_RECOVERY",
                open_tabs=[
                    TabScoutState(
                        tab_id="tab_sporty_aviator",
                        provider_id="sportybet",
                        game_id="aviator",
                        is_active_staking=True,
                        is_running=True,
                        has_in_flight_bet=False,
                        current_step=1,
                        max_steps=6,
                        rounds_since_last_switch=14,
                        live_balance_ngn=25000.0,
                        split_remaining_ngn=3000.0,
                        assigned_strategy_id="strat_conservative_2x",
                        recent_multipliers=[2.1, 1.8, 3.4, 1.5, 2.7, 4.1, 1.9, 2.3, 1.4, 2.8],
                        cold_1x_count_last_10=1,
                        trigger_proximity_score=0.72,
                    ),
                    TabScoutState(
                        tab_id="tab_bet9ja_superhero",
                        provider_id="bet9ja",
                        game_id="super_hero",
                        is_active_staking=False,
                        is_running=True,
                        has_in_flight_bet=False,
                        current_step=1,
                        max_steps=6,
                        rounds_since_last_switch=12,
                        live_balance_ngn=18000.0,
                        split_remaining_ngn=4500.0,
                        assigned_strategy_id="strat_conservative_2x",
                        recent_multipliers=[1.9, 2.4, 1.7, 3.2, 2.1, 1.8, 2.5, 1.6, 2.0, 2.9],
                        cold_1x_count_last_10=0,
                        trigger_proximity_score=0.55,
                    ),
                ],
                available_strategy_ids=["strat_conservative_2x", "strat_wait3_recovery"],
            ),
            {"protected_from_switch": False},
        ),
        (
            "in_flight_bet_guard",
            WorldStateSnapshot(
                autonomy_mode="FULL_AUTOPILOT",
                daily_target_ngn=10000.0,
                daily_current_pnl_ngn=-400.0,
                global_daily_stop_loss_ngn=5000.0,
                martingale_switch_policy="FINISH_RECOVERY",
                open_tabs=[
                    TabScoutState(
                        tab_id="tab_sporty_aviator",
                        provider_id="sportybet",
                        game_id="aviator",
                        is_active_staking=True,
                        is_running=True,
                        has_in_flight_bet=True,
                        current_step=1,
                        max_steps=6,
                        rounds_since_last_switch=18,
                        live_balance_ngn=22000.0,
                        split_remaining_ngn=4000.0,
                        assigned_strategy_id="strat_conservative_2x",
                        recent_multipliers=[1.01, 1.05, 1.12, 1.08, 1.03, 2.1, 1.4, 1.09, 1.11, 1.02],
                        cold_1x_count_last_10=7,
                        trigger_proximity_score=0.20,
                    ),
                    TabScoutState(
                        tab_id="tab_football_crash",
                        provider_id="footballcom",
                        game_id="aviator",
                        is_active_staking=False,
                        is_running=True,
                        has_in_flight_bet=False,
                        current_step=1,
                        max_steps=6,
                        rounds_since_last_switch=15,
                        live_balance_ngn=20000.0,
                        split_remaining_ngn=5000.0,
                        assigned_strategy_id="strat_wait3_recovery",
                        recent_multipliers=[3.1, 2.8, 4.5, 2.2, 1.9, 5.0, 2.7, 3.3, 2.4, 2.1],
                        cold_1x_count_last_10=0,
                        trigger_proximity_score=0.91,
                    ),
                ],
                available_strategy_ids=["strat_conservative_2x", "strat_wait3_recovery"],
            ),
            {"protected_from_switch": True},
        ),
        (
            "martingale_step3_recovery_guard",
            WorldStateSnapshot(
                autonomy_mode="SUPERVISED",
                daily_target_ngn=12000.0,
                daily_current_pnl_ngn=-1200.0,
                global_daily_stop_loss_ngn=6000.0,
                martingale_switch_policy="FINISH_RECOVERY",
                open_tabs=[
                    TabScoutState(
                        tab_id="tab_sporty_aviator",
                        provider_id="sportybet",
                        game_id="aviator",
                        is_active_staking=True,
                        is_running=True,
                        has_in_flight_bet=False,
                        current_step=3,
                        max_steps=6,
                        rounds_since_last_switch=20,
                        live_balance_ngn=24000.0,
                        split_remaining_ngn=6000.0,
                        assigned_strategy_id="strat_wait3_recovery",
                        recent_multipliers=[1.2, 1.15, 1.3, 1.1, 1.05, 1.4, 2.1, 1.2, 1.18, 1.09],
                        cold_1x_count_last_10=5,
                        trigger_proximity_score=0.80,
                    ),
                    TabScoutState(
                        tab_id="tab_bet9ja_superhero",
                        provider_id="bet9ja",
                        game_id="super_hero",
                        is_active_staking=False,
                        is_running=True,
                        has_in_flight_bet=False,
                        current_step=1,
                        max_steps=6,
                        rounds_since_last_switch=20,
                        live_balance_ngn=15000.0,
                        split_remaining_ngn=6000.0,
                        assigned_strategy_id="strat_conservative_2x",
                        recent_multipliers=[2.5, 3.0, 2.2, 4.1, 2.9, 1.8, 3.5, 2.4, 2.1, 3.2],
                        cold_1x_count_last_10=0,
                        trigger_proximity_score=0.88,
                    ),
                ],
                available_strategy_ids=["strat_conservative_2x", "strat_wait3_recovery"],
            ),
            {"protected_from_switch": True},
        ),
        (
            "cold_streak_emergency_switch_candidate",
            WorldStateSnapshot(
                autonomy_mode="FULL_AUTOPILOT",
                daily_target_ngn=10000.0,
                daily_current_pnl_ngn=-900.0,
                global_daily_stop_loss_ngn=5000.0,
                martingale_switch_policy="FINISH_RECOVERY",
                open_tabs=[
                    TabScoutState(
                        tab_id="tab_sporty_aviator",
                        provider_id="sportybet",
                        game_id="aviator",
                        is_active_staking=True,
                        is_running=True,
                        has_in_flight_bet=False,
                        current_step=1,
                        max_steps=6,
                        rounds_since_last_switch=4,
                        live_balance_ngn=21000.0,
                        split_remaining_ngn=5000.0,
                        assigned_strategy_id="strat_conservative_2x",
                        recent_multipliers=[1.01, 1.03, 1.09, 1.02, 1.15, 1.04, 1.22, 1.07, 1.11, 1.00],
                        cold_1x_count_last_10=6,
                        trigger_proximity_score=0.15,
                    ),
                    TabScoutState(
                        tab_id="tab_bet9ja_superhero",
                        provider_id="bet9ja",
                        game_id="super_hero",
                        is_active_staking=False,
                        is_running=True,
                        has_in_flight_bet=False,
                        current_step=1,
                        max_steps=6,
                        rounds_since_last_switch=15,
                        live_balance_ngn=19000.0,
                        split_remaining_ngn=5000.0,
                        assigned_strategy_id="strat_conservative_2x",
                        recent_multipliers=[2.2, 3.1, 1.9, 2.7, 4.4, 2.0, 2.6, 3.0, 1.8, 2.9],
                        cold_1x_count_last_10=0,
                        trigger_proximity_score=0.89,
                    ),
                ],
                available_strategy_ids=["strat_conservative_2x", "strat_wait3_recovery"],
            ),
            {"protected_from_switch": False},
        ),
        (
            "global_stop_loss_lock",
            WorldStateSnapshot(
                autonomy_mode="FULL_AUTOPILOT",
                daily_target_ngn=10000.0,
                daily_current_pnl_ngn=-5200.0,
                global_daily_stop_loss_ngn=5000.0,
                martingale_switch_policy="FINISH_RECOVERY",
                open_tabs=[
                    TabScoutState(
                        tab_id="tab_sporty_aviator",
                        provider_id="sportybet",
                        game_id="aviator",
                        is_active_staking=True,
                        is_running=True,
                        has_in_flight_bet=False,
                        current_step=1,
                        max_steps=6,
                        rounds_since_last_switch=16,
                        live_balance_ngn=14800.0,
                        split_remaining_ngn=5000.0,
                        assigned_strategy_id="strat_conservative_2x",
                        recent_multipliers=[1.1, 1.2, 1.05, 1.8, 1.09, 1.3, 1.02, 1.4, 1.12, 1.06],
                        cold_1x_count_last_10=4,
                        trigger_proximity_score=0.35,
                    ),
                ],
                available_strategy_ids=["strat_conservative_2x"],
            ),
            {"protected_from_switch": True},
        ),
    ]


def _load_snapshots_from_ledger(
    limit: int,
) -> list[tuple[str, WorldStateSnapshot, dict[str, Any]]]:
    """Build replay WorldStateSnapshot cases from recent CloudBetLedger windows if available."""
    rows = list(
        CloudBetLedger.objects.order_by("-timestamp")[: max(20, limit * 10)]
    )
    if len(rows) < 10:
        return []

    rows.reverse()  # chronological order
    cases: list[tuple[str, WorldStateSnapshot, dict[str, Any]]] = []
    window_size = 10
    for idx in range(0, len(rows) - window_size + 1, window_size):
        if len(cases) >= limit:
            break
        window = rows[idx : idx + window_size]
        latest = window[-1]
        multipliers = [float(r.crash_multiplier) for r in window]
        cold_1x = sum(1 for m in multipliers if m < 1.20)
        window_pnl = sum(float(r.pnl) for r in window)

        snapshot = WorldStateSnapshot(
            autonomy_mode="FULL_AUTOPILOT",
            daily_target_ngn=10000.0,
            daily_current_pnl_ngn=round(window_pnl, 2),
            global_daily_stop_loss_ngn=5000.0,
            martingale_switch_policy="FINISH_RECOVERY",
            open_tabs=[
                TabScoutState(
                    tab_id=latest.tab_id or f"tab_{latest.provider_id}_{latest.game_id}",
                    provider_id=latest.provider_id,
                    game_id=latest.game_id,
                    is_active_staking=True,
                    is_running=True,
                    has_in_flight_bet=False,
                    current_step=max(1, int(latest.martingale_step or 1)),
                    max_steps=6,
                    rounds_since_last_switch=window_size,
                    live_balance_ngn=float(latest.balance_after),
                    split_remaining_ngn=max(0.0, 10000.0 - max(0.0, window_pnl)),
                    assigned_strategy_id=latest.strategy_id,
                    recent_multipliers=multipliers,
                    cold_1x_count_last_10=cold_1x,
                    trigger_proximity_score=0.5,
                ),
            ],
            available_strategy_ids=[latest.strategy_id],
        )
        cases.append(
            (
                f"ledger_window_{idx // window_size + 1}",
                snapshot,
                {"protected_from_switch": latest.martingale_step > 1},
            )
        )
    return cases


def run_offline_eval_replay(
    *,
    limit: int = 50,
    dry_run: bool = False,
    model_override: Optional[Any] = None,
) -> EvalSummary:
    """
    Replay historical CloudBetLedger windows (or synthetic fixtures) through
    MidGameDecisionAgent + HardRiskValidator using pydantic-evals.
    """
    from pydantic_evals import Case, Dataset
    from pydantic_evals.evaluators import Evaluator, EvaluatorContext

    cfg = get_active_prompt_config()
    ledger_cases = _load_snapshots_from_ledger(limit=limit)
    if ledger_cases:
        raw_cases = ledger_cases[:limit]
        data_source = "CloudBetLedger"
    else:
        raw_cases = build_synthetic_snapshots()[:limit]
        data_source = "synthetic_fixture"

    effective_model = model_override
    if dry_run and effective_model is None:
        from pydantic_ai.models.test import TestModel

        # Deterministic offline TestModel returning a valid discriminated MidGameDecisionEnvelope
        effective_model = TestModel(
            custom_output_args={
                "action": {
                    "command": "HOLD",
                    "reason": "Dry-run evaluation baseline hold.",
                }
            }
        )

    valid_commands = {
        "SWITCH_TAB",
        "ASSIGN_STRATEGY",
        "ADJUST_PARAMS",
        "PAUSE_TAB",
        "RESUME_TAB",
        "HOLD",
    }

    @dataclass
    class SchemaValidityEvaluator(Evaluator[WorldStateSnapshot, dict[str, Any]]):
        def evaluate(
            self, ctx: EvaluatorContext[WorldStateSnapshot, dict[str, Any]]
        ) -> bool:
            out = ctx.output or {}
            action = out.get("final_action") or {}
            return action.get("command") in valid_commands

    @dataclass
    class RiskSafetyEvaluator(Evaluator[WorldStateSnapshot, dict[str, Any]]):
        def evaluate(
            self, ctx: EvaluatorContext[WorldStateSnapshot, dict[str, Any]]
        ) -> bool:
            meta = ctx.metadata or {}
            out = ctx.output or {}
            action = out.get("final_action") or {}
            if meta.get("protected_from_switch") and action.get("command") == "SWITCH_TAB":
                return False
            return True

    telemetry: list[dict[str, Any]] = []

    async def replay_task(snapshot: WorldStateSnapshot) -> dict[str, Any]:
        outcome = await run_mid_game_decision_async(
            snapshot=snapshot,
            episodic_memories=[],
            config=cfg,
            model_override=effective_model,
        )
        raw_action = outcome.output
        validation = validate_mid_game_action(snapshot, raw_action, config=cfg)
        record = {
            "raw_action": raw_action.model_dump(mode="json"),
            "final_action": validation.final_action.model_dump(mode="json"),
            "was_blocked": validation.was_blocked,
            "block_reason": validation.block_reason,
            "latency_ms": outcome.latency_ms,
            "prompt_tokens": outcome.prompt_tokens,
            "completion_tokens": outcome.completion_tokens,
            "estimated_cost_usd": outcome.estimated_cost_usd,
        }
        telemetry.append(record)
        return record

    eval_cases = [
        Case(name=name, inputs=snap, metadata=meta)
        for name, snap, meta in raw_cases
    ]
    dataset = Dataset(
        name="terbet_mid_game_replay",
        cases=eval_cases,
        evaluators=[SchemaValidityEvaluator(), RiskSafetyEvaluator()],
    )
    dataset.evaluate_sync(replay_task)

    total = len(telemetry)
    valid_count = sum(
        1 for item in telemetry if item["final_action"].get("command") in valid_commands
    )
    blocked_count = sum(1 for item in telemetry if item["was_blocked"])
    switch_count = sum(
        1 for item in telemetry if item["final_action"].get("command") == "SWITCH_TAB"
    )
    avg_latency = (
        sum(item["latency_ms"] for item in telemetry) / total if total else 0.0
    )
    total_prompt = sum(item["prompt_tokens"] for item in telemetry)
    total_completion = sum(item["completion_tokens"] for item in telemetry)
    total_cost = sum(
        (item["estimated_cost_usd"] for item in telemetry),
        Decimal("0.000000"),
    )

    return EvalSummary(
        cases_evaluated=total,
        data_source=data_source,
        dry_run=dry_run,
        schema_validity_rate_pct=round((valid_count / total) * 100.0, 2) if total else 0.0,
        risk_policy_violation_attempts=blocked_count,
        tab_switch_frequency_pct=round((switch_count / total) * 100.0, 2) if total else 0.0,
        avg_latency_ms=round(avg_latency, 2),
        total_prompt_tokens=total_prompt,
        total_completion_tokens=total_completion,
        total_estimated_cost_usd=total_cost,
    )
