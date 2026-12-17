from decimal import Decimal
from types import SimpleNamespace

import pytest

from terbet_agent.provider_factory import (
    ProviderConfigurationError,
    build_terbet_model,
    extract_usage_and_cost,
    is_free_model,
    parse_model_spec,
)
from terbet_agent.risk_policy import HardRiskValidator, validate_mid_game_action
from terbet_agent.schemas import (
    AssignStrategyAction,
    HoldAction,
    PauseTabAction,
    PlannedGameSplit,
    ResumeTabAction,
    SwitchTabAction,
    TabScoutState,
    TargetPlanProposal,
    WorldStateSnapshot,
)


def _make_snapshot(
    *,
    has_in_flight_bet: bool = False,
    current_step: int = 1,
    rounds_since_last_switch: int = 15,
    cold_1x_count_last_10: int = 1,
    martingale_switch_policy: str = "FINISH_RECOVERY",
    daily_current_pnl_ngn: float = 0.0,
    global_daily_stop_loss_ngn: float = 5000.0,
    available_strategy_ids: list[str] | None = None,
) -> WorldStateSnapshot:
    return WorldStateSnapshot(
        autonomy_mode="FULL_AUTOPILOT",
        daily_target_ngn=10000.0,
        daily_current_pnl_ngn=daily_current_pnl_ngn,
        global_daily_stop_loss_ngn=global_daily_stop_loss_ngn,
        martingale_switch_policy=martingale_switch_policy,
        open_tabs=[
            TabScoutState(
                tab_id="tab_1",
                provider_id="sportybet",
                game_id="aviator",
                is_active_staking=True,
                is_running=True,
                has_in_flight_bet=has_in_flight_bet,
                current_step=current_step,
                max_steps=6,
                rounds_since_last_switch=rounds_since_last_switch,
                live_balance_ngn=25000.0,
                split_remaining_ngn=5000.0,
                assigned_strategy_id="strat_alpha",
                recent_multipliers=[1.2, 2.3, 1.5, 3.1, 1.8],
                cold_1x_count_last_10=cold_1x_count_last_10,
                trigger_proximity_score=0.6,
            ),
            TabScoutState(
                tab_id="tab_2",
                provider_id="bet9ja",
                game_id="super_hero",
                is_active_staking=False,
                is_running=True,
                has_in_flight_bet=False,
                current_step=1,
                max_steps=6,
                rounds_since_last_switch=20,
                live_balance_ngn=20000.0,
                split_remaining_ngn=5000.0,
                assigned_strategy_id="strat_beta",
                recent_multipliers=[2.1, 2.8, 3.5, 1.9, 2.6],
                cold_1x_count_last_10=0,
                trigger_proximity_score=0.85,
            ),
        ],
        available_strategy_ids=available_strategy_ids or ["strat_alpha", "strat_beta"],
    )


def test_blocks_switch_tab_when_in_flight_bet_active():
    snapshot = _make_snapshot(has_in_flight_bet=True)
    action = SwitchTabAction(
        from_tab_id="tab_1",
        to_tab_id="tab_2",
        reason="Better trigger on tab_2",
    )

    result = validate_mid_game_action(snapshot, action)

    assert result.was_blocked is True
    assert isinstance(result.final_action, HoldAction)
    assert result.final_action.command == "HOLD"
    assert "In-flight bet" in result.block_reason


def test_blocks_switch_tab_during_martingale_recovery_when_finish_recovery():
    snapshot = _make_snapshot(
        current_step=3,
        martingale_switch_policy="FINISH_RECOVERY",
    )
    action = SwitchTabAction(
        from_tab_id="tab_1",
        to_tab_id="tab_2",
        reason="Switch mid-recovery",
    )

    result = validate_mid_game_action(snapshot, action)

    assert result.was_blocked is True
    assert isinstance(result.final_action, HoldAction)
    assert "FINISH_RECOVERY" in result.block_reason


def test_allows_switch_tab_during_martingale_when_policy_is_park_step():
    snapshot = _make_snapshot(
        current_step=3,
        martingale_switch_policy="PARK_STEP",
        rounds_since_last_switch=15,
    )
    action = SwitchTabAction(
        from_tab_id="tab_1",
        to_tab_id="tab_2",
        reason="Park step and switch to warmer tab",
    )

    result = validate_mid_game_action(snapshot, action)

    assert result.was_blocked is False
    assert isinstance(result.final_action, SwitchTabAction)
    assert result.final_action.to_tab_id == "tab_2"


def test_blocks_flip_flop_switch_below_min_dwell_rounds():
    snapshot = _make_snapshot(
        rounds_since_last_switch=4,
        cold_1x_count_last_10=2,
    )
    cfg = SimpleNamespace(min_dwell_rounds_before_switch=10)
    action = SwitchTabAction(
        from_tab_id="tab_1",
        to_tab_id="tab_2",
        reason="Early flip-flop attempt",
    )

    result = validate_mid_game_action(snapshot, action, config=cfg)

    assert result.was_blocked is True
    assert isinstance(result.final_action, HoldAction)
    assert "Anti-flip-flop" in result.block_reason


def test_allows_early_switch_when_cold_streak_reaches_four_1x_rounds():
    snapshot = _make_snapshot(
        rounds_since_last_switch=4,
        cold_1x_count_last_10=4,
    )
    cfg = SimpleNamespace(min_dwell_rounds_before_switch=10)
    action = SwitchTabAction(
        from_tab_id="tab_1",
        to_tab_id="tab_2",
        reason="Severe cold streak detected",
    )

    result = validate_mid_game_action(snapshot, action, config=cfg)

    assert result.was_blocked is False
    assert isinstance(result.final_action, SwitchTabAction)


def test_blocks_unlisted_strategy_assignment():
    snapshot = _make_snapshot(available_strategy_ids=["strat_alpha"])
    action = AssignStrategyAction(
        tab_id="tab_1",
        strategy_id="strat_hallucinated_99",
        reason="Try hallucinated strategy",
    )

    result = validate_mid_game_action(snapshot, action)

    assert result.was_blocked is True
    assert isinstance(result.final_action, HoldAction)
    assert "not in subscriber available_strategy_ids" in result.block_reason


def test_global_daily_stop_loss_overrides_resume_and_switch_with_pause_tab():
    snapshot = _make_snapshot(
        daily_current_pnl_ngn=-5000.0,
        global_daily_stop_loss_ngn=5000.0,
    )

    resume_res = validate_mid_game_action(
        snapshot,
        ResumeTabAction(tab_id="tab_1", reason="Resume staking"),
    )
    assert resume_res.was_blocked is True
    assert isinstance(resume_res.final_action, PauseTabAction)
    assert resume_res.final_action.command == "PAUSE_TAB"
    assert resume_res.final_action.tab_id == "tab_1"

    switch_res = validate_mid_game_action(
        snapshot,
        SwitchTabAction(from_tab_id="tab_1", to_tab_id="tab_2", reason="Switch after loss"),
    )
    assert switch_res.was_blocked is True
    assert isinstance(switch_res.final_action, PauseTabAction)
    assert switch_res.final_action.tab_id == "tab_1"


def test_target_plan_proposal_clamps_stop_loss_and_sanitizes_strategies():
    proposal = TargetPlanProposal(
        total_target_ngn=15000.0,
        days=3,
        daily_target_ngn=5000.0,
        recommended_daily_stop_loss_ngn=25000.0,  # Exceeds 30% of 40,000 NGN (12,000)
        splits=[
            PlannedGameSplit(
                provider_id="sportybet",
                game_id="aviator",
                strategy_id="unknown_strat",
                allocated_amount_ngn=15000.0,
                rationale="Main crash split",
            )
        ],
        summary_message="3-day target plan",
    )
    cfg = SimpleNamespace(max_wallet_risk_percent=30)

    validated, adjusted, reason = HardRiskValidator.validate_target_plan_proposal(
        proposal=proposal,
        wallet_balances={"sportybet": 40000.0},
        available_strategy_ids=["strat_safe"],
        config=cfg,
    )

    assert adjusted is True
    assert validated.recommended_daily_stop_loss_ngn == 12000.0
    assert validated.splits[0].strategy_id == "strat_safe"
    assert "30%" in reason


def test_provider_factory_supports_google_openrouter_tokenrouter_and_rejects_others():
    assert parse_model_spec("google:gemini-2.5-flash") == ("google", "gemini-2.5-flash")
    assert parse_model_spec("openrouter:google/gemini-2.5-pro") == (
        "openrouter",
        "google/gemini-2.5-pro",
    )
    assert parse_model_spec("tokenrouter:z-ai/glm-5.3-free") == (
        "tokenrouter",
        "z-ai/glm-5.3-free",
    )

    with pytest.raises(ProviderConfigurationError):
        parse_model_spec("openai:gpt-4o")

    with pytest.raises(ProviderConfigurationError):
        parse_model_spec("anthropic:claude-3-5-sonnet")


def test_free_models_report_zero_usd_cost():
    assert is_free_model("tokenrouter:z-ai/glm-5.3-free") is True
    assert is_free_model("tokenrouter:deepseek/deepseek-v4.1-flash-1017-free") is True
    assert is_free_model("tokenrouter:nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free") is True
    assert is_free_model("openrouter:openrouter/free") is True
    assert is_free_model("google:gemini-2.5-flash") is False

    fake_result = SimpleNamespace(
        usage=lambda: SimpleNamespace(input_tokens=5000, output_tokens=1200),
        new_messages=lambda: [],
    )
    metrics = extract_usage_and_cost(fake_result, "tokenrouter:z-ai/glm-5.3-free")
    assert metrics.prompt_tokens == 5000
    assert metrics.completion_tokens == 1200
    assert metrics.estimated_cost_usd == Decimal("0.000000")


def test_build_terbet_model_routes_to_tokenrouter_and_prefers_free_when_enabled(settings):
    settings.GOOGLE_API_KEY = ""
    settings.OPENROUTER_API_KEY = ""
    settings.TOKENROUTER_API_KEY = "tr_test_dummy_key_12345"
    settings.TOKENROUTER_BASE_URL = "https://api.tokenrouter.com/v1"

    model, label = build_terbet_model(
        "google:gemini-2.5-flash",
        "openrouter:google/gemini-2.5-flash",
        extra_fallbacks=["tokenrouter:z-ai/glm-5.3-free"],
        prefer_free=False,
    )
    assert label == "tokenrouter:z-ai/glm-5.3-free"
    assert model is not None

    # With prefer_free=True and both keys configured, free model comes first in FallbackModel
    settings.GOOGLE_API_KEY = "test_google_dummy_key"
    fallback_model, primary_label = build_terbet_model(
        "google:gemini-2.5-flash",
        "openrouter:google/gemini-2.5-flash",
        extra_fallbacks=["tokenrouter:z-ai/glm-5.3-free"],
        prefer_free=True,
    )
    assert primary_label == "tokenrouter:z-ai/glm-5.3-free"
    assert fallback_model is not None


def test_evaluate_hard_ceilings_checks_max_base_stake_steps_and_stop_losses():
    cfg = SimpleNamespace(
        max_steps_ceiling=6,
        max_base_stake=Decimal("200.00"),
        max_account_daily_stop_loss=Decimal("18500.00"),
        max_fleet_daily_stop_loss=Decimal("37000.00"),
        max_single_bet_cap=Decimal("15000.00"),
    )

    clean = HardRiskValidator.evaluate_hard_ceilings(
        base_stake="200.00",
        max_steps=6,
        account_daily_stop_loss="18500.00",
        fleet_daily_stop_loss="37000.00",
        orchestrator_config=cfg,
    )
    assert clean == []

    violations = HardRiskValidator.evaluate_hard_ceilings(
        base_stake="250.00",
        max_steps=8,
        account_daily_stop_loss="25000.00",
        fleet_daily_stop_loss="50000.00",
        orchestrator_config=cfg,
    )
    assert len(violations) == 4
    assert any("base_stake" in v and "200.00" in v for v in violations)
    assert any("max_steps" in v and "6" in v for v in violations)
    assert any("account_daily_stop_loss" in v for v in violations)
    assert any("fleet_daily_stop_loss" in v for v in violations)


def test_sanitize_execution_plan_clamps_ceiling_breaches_and_flags_copilot_gate():
    from terbet_agent.schemas import AutonomousStep

    cfg = SimpleNamespace(
        max_steps_ceiling=5,
        max_base_stake=Decimal("200.00"),
        max_account_daily_stop_loss=Decimal("15000.00"),
        max_fleet_daily_stop_loss=Decimal("30000.00"),
        max_single_bet_cap=Decimal("10000.00"),
    )
    steps = [
        AutonomousStep(
            command="UPDATE_TAB_STRATEGY_OVERRIDE",
            tab_id="tab_bc",
            base_stake_ngn=350.0,
            max_steps=7,
            auto_cashout_odds=1.5,
            reason="Scale up",
        ),
        AutonomousStep(
            command="UPDATE_ACCOUNT_SLICE",
            provider_id="BC_GAME",
            account_daily_stop_loss_ngn=22000.0,
            reason="Increase slice stop-loss",
        ),
        AutonomousStep(
            command="UPDATE_ORCHESTRATOR_CONFIG",
            fleet_daily_stop_loss_ngn=45000.0,
            reason="Raise fleet stop-loss",
        ),
    ]

    sanitized, adjusted, _ = HardRiskValidator.sanitize_execution_plan(
        steps,
        available_strategy_ids=["strat_default"],
        wallet_balances={"BC_GAME": 50000.0},
        orchestrator_config=cfg,
    )
    requires_confirm, all_violations = HardRiskValidator.collect_plan_ceiling_summary(sanitized)

    assert adjusted is True
    assert requires_confirm is True
    assert len(all_violations) == 4
    assert sanitized[0].base_stake_ngn == 200.0
    assert sanitized[0].max_steps == 5
    assert sanitized[0].requires_copilot_confirmation is True
    assert sanitized[1].account_daily_stop_loss_ngn == 15000.0
    assert sanitized[2].fleet_daily_stop_loss_ngn == 30000.0

