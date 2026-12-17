from io import StringIO
from unittest.mock import patch

from django.core.files.uploadedfile import SimpleUploadedFile
from django.core.management import call_command
from pydantic_ai.models.test import TestModel
import pytest

from api.models import (
    AiDecisionLog,
    AiEpisodicMemory,
    AiPromptConfig,
    CloudStrategy,
    CloudTarget,
    CloudTargetSplit,
)
from terbet_agent.agents import override_agent_model


def _world_state_payload(
    *,
    has_in_flight_bet: bool = False,
    current_step: int = 1,
    rounds_since_last_switch: int = 12,
) -> dict:
    return {
        "autonomy_mode": "FULL_AUTOPILOT",
        "daily_target_ngn": 10000.0,
        "daily_current_pnl_ngn": 500.0,
        "global_daily_stop_loss_ngn": 4000.0,
        "martingale_switch_policy": "FINISH_RECOVERY",
        "open_tabs": [
            {
                "tab_id": "tab_sporty_1",
                "provider_id": "sportybet",
                "game_id": "aviator",
                "is_active_staking": True,
                "is_running": True,
                "has_in_flight_bet": has_in_flight_bet,
                "current_step": current_step,
                "max_steps": 6,
                "rounds_since_last_switch": rounds_since_last_switch,
                "live_balance_ngn": 30000.0,
                "split_remaining_ngn": 5000.0,
                "assigned_strategy_id": "strat_main",
                "recent_multipliers": [1.8, 2.5, 1.4, 3.1, 2.2],
                "cold_1x_count_last_10": 1,
                "trigger_proximity_score": 0.7,
            },
            {
                "tab_id": "tab_bet9ja_2",
                "provider_id": "bet9ja",
                "game_id": "super_hero",
                "is_active_staking": False,
                "is_running": True,
                "has_in_flight_bet": False,
                "current_step": 1,
                "max_steps": 6,
                "rounds_since_last_switch": 18,
                "live_balance_ngn": 20000.0,
                "split_remaining_ngn": 4500.0,
                "assigned_strategy_id": "strat_main",
                "recent_multipliers": [2.4, 3.2, 1.9, 2.7, 4.0],
                "cold_1x_count_last_10": 0,
                "trigger_proximity_score": 0.9,
            },
        ],
        "available_strategy_ids": ["strat_main"],
    }


@pytest.mark.django_db
def test_agent_endpoints_reject_unauthenticated_and_expired_subscribers(
    api_client, make_subscriber
):
    anon_resp = api_client.get("/terbet-api/v1/agent/quota/")
    assert anon_resp.status_code == 401

    expired_user, _ = make_subscriber("expired_agent_user", status="EXPIRED", days_valid=-1)
    api_client.force_authenticate(user=expired_user)
    forbidden_resp = api_client.get("/terbet-api/v1/agent/quota/")
    assert forbidden_resp.status_code == 403


@pytest.mark.django_db
def test_agent_plan_endpoint_with_auto_apply_full_autopilot(api_client, make_subscriber):
    user, _ = make_subscriber("planner_user")
    CloudStrategy.objects.create(
        id="strat_main",
        user=user,
        name="Safe 2x",
        strategy_type="MARTINGALE",
        config_json={"base_stake": 100, "target_odds": 2.0},
        updated_at=1700000000000,
    )
    api_client.force_authenticate(user=user)

    test_model = TestModel(
        custom_output_args={
            "total_target_ngn": 10000.0,
            "days": 3,
            "daily_target_ngn": 3333.33,
            "recommended_daily_stop_loss_ngn": 15000.0,  # Will be clamped to 30% of 30,000 (9,000)
            "splits": [
                {
                    "provider_id": "sportybet",
                    "game_id": "aviator",
                    "strategy_id": "strat_main",
                    "allocated_amount_ngn": 6000.0,
                    "rationale": "Primary liquid crash lobby",
                },
                {
                    "provider_id": "bet9ja",
                    "game_id": "super_hero",
                    "strategy_id": "strat_main",
                    "allocated_amount_ngn": 4000.0,
                    "rationale": "Secondary diversification split",
                },
            ],
            "summary_message": "Balanced 3-day ₦10,000 plan.",
        }
    )

    with override_agent_model(test_model):
        resp = api_client.post(
            "/terbet-api/v1/agent/plan/",
            {
                "prompt": "Make 10,000 naira in 3 days safely",
                "wallet_balances": {"sportybet": 20000.0, "bet9ja": 10000.0},
                "auto_apply": True,
                "autonomy_mode": "FULL_AUTOPILOT",
            },
            format="json",
        )

    assert resp.status_code == 200
    assert resp.data["was_adjusted_by_risk_policy"] is True
    assert resp.data["proposal"]["recommended_daily_stop_loss_ngn"] == 9000.0
    assert resp.data["applied_target_id"] is not None

    target = CloudTarget.objects.get(id=resp.data["applied_target_id"], user=user)
    assert target.status == "ACTIVE"
    assert CloudTargetSplit.objects.filter(target=target, user=user).count() == 2
    assert AiDecisionLog.objects.filter(user=user, task_type="PLAN").count() == 1


@pytest.mark.django_db
def test_agent_decide_blocks_mid_bet_switch_logs_memory_and_publishes_ably(
    api_client, make_subscriber
):
    user, _ = make_subscriber("decider_user")
    api_client.force_authenticate(user=user)

    unsafe_switch_model = TestModel(
        custom_output_args={
            "action": {
                "command": "SWITCH_TAB",
                "from_tab_id": "tab_sporty_1",
                "to_tab_id": "tab_bet9ja_2",
                "reason": "Bet9ja has higher trigger proximity.",
            }
        }
    )

    with (
        override_agent_model(unsafe_switch_model),
        patch("api.views.agent._safe_publish") as mock_publish,
    ):
        resp = api_client.post(
            "/terbet-api/v1/agent/decide/",
            _world_state_payload(has_in_flight_bet=True),
            format="json",
        )

    assert resp.status_code == 200
    assert resp.data["was_blocked_by_risk_policy"] is True
    assert resp.data["raw_action"]["command"] == "SWITCH_TAB"
    assert resp.data["action"]["command"] == "HOLD"
    assert "In-flight bet" in resp.data["risk_block_reason"]

    log = AiDecisionLog.objects.get(id=resp.data["decision_log_id"])
    assert log.task_type == "DECIDE"
    assert log.was_blocked_by_risk_policy is True
    assert AiEpisodicMemory.objects.filter(user=user, action_command="HOLD").count() == 1

    mock_publish.assert_called_once()
    channel, event_name, payload = mock_publish.call_args[0]
    assert channel == f"user:{user.pk}:events"
    assert event_name == "AI_DECISION"
    assert payload["command"] == "HOLD"
    assert payload["was_blocked_by_risk_policy"] is True


@pytest.mark.django_db
def test_agent_vision_validates_jpeg_and_rejects_bad_or_oversized_uploads(
    api_client, make_subscriber
):
    user, _ = make_subscriber("vision_user")
    api_client.force_authenticate(user=user)

    # 1. Reject invalid magic bytes
    bad_file = SimpleUploadedFile("fake.jpg", b"NOT_A_REAL_JPEG", content_type="image/jpeg")
    bad_resp = api_client.post(
        "/terbet-api/v1/agent/vision/",
        {
            "screenshot": bad_file,
            "target_game": "aviator",
            "provider_id": "footballcom",
            "step_index": "0",
        },
        format="multipart",
    )
    assert bad_resp.status_code == 400
    assert bad_resp.data["code"] == "INVALID_IMAGE_FORMAT"

    # 2. Reject oversized (> 400KB) upload
    huge_jpeg = SimpleUploadedFile(
        "huge.jpg",
        b"\xff\xd8\xff\xe0" + (b"\x00" * (401 * 1024)),
        content_type="image/jpeg",
    )
    huge_resp = api_client.post(
        "/terbet-api/v1/agent/vision/",
        {
            "screenshot": huge_jpeg,
            "target_game": "aviator",
            "provider_id": "footballcom",
            "step_index": "0",
        },
        format="multipart",
    )
    assert huge_resp.status_code == 400
    assert huge_resp.data["code"] == "SCREENSHOT_TOO_LARGE"

    # 3. Valid compressed JPEG returns normalized VisionAction
    valid_jpeg = SimpleUploadedFile(
        "lobby.jpg",
        b"\xff\xd8\xff\xe0\x00\x10JFIF\x00\x01\x01\x00\x00\x01\x00\x01\x00\x00\xff\xd9",
        content_type="image/jpeg",
    )
    vision_model = TestModel(
        custom_output_args={
            "action": "TAP",
            "x_norm": 512,
            "y_norm": 340,
            "detected_blocker": "PROMO_POPUP",
            "reason": "Dismiss welcome promo banner before tapping Aviator.",
        }
    )

    with override_agent_model(vision_model):
        ok_resp = api_client.post(
            "/terbet-api/v1/agent/vision/",
            {
                "screenshot": valid_jpeg,
                "target_game": "aviator",
                "provider_id": "footballcom",
                "step_index": "1",
            },
            format="multipart",
        )

    assert ok_resp.status_code == 200
    assert ok_resp.data["vision_action"]["action"] == "TAP"
    assert ok_resp.data["vision_action"]["x_norm"] == 512
    assert ok_resp.data["vision_action"]["y_norm"] == 340
    assert ok_resp.data["vision_action"]["detected_blocker"] == "PROMO_POPUP"
    assert AiDecisionLog.objects.filter(user=user, task_type="VISION").count() == 1


@pytest.mark.django_db
def test_agent_chat_endpoint_returns_reply_and_logs_decision(api_client, make_subscriber):
    user, _ = make_subscriber("chat_user")
    api_client.force_authenticate(user=user)

    chat_model = TestModel(
        call_tools=[],
        custom_output_args={
            "reply": "Understood — I will pause Super Hero for 10 rounds and keep Aviator conservative.",
            "steering_note": "Pause Super Hero and stay conservative today.",
            "suggested_action": {
                "command": "PAUSE_TAB",
                "tab_id": "tab_bet9ja_2",
                "cooldown_rounds": 10,
                "reason": "Subscriber requested a temporary pause on Super Hero.",
            },
        }
    )

    with override_agent_model(chat_model):
        resp = api_client.post(
            "/terbet-api/v1/agent/chat/",
            {
                "message": "Pause Super Hero for a bit and stay conservative today",
                "tab_id": "tab_bet9ja_2",
                "autonomy_mode": "SUPERVISED",
            },
            format="json",
        )

    assert resp.status_code == 200
    assert "Super Hero" in resp.data["reply"]
    assert resp.data["suggested_action"]["command"] == "PAUSE_TAB"
    assert AiDecisionLog.objects.filter(user=user, task_type="CHAT").count() == 1


@pytest.mark.django_db
def test_ai_prompt_config_singleton_deactivates_previous_active_row():
    first = AiPromptConfig.objects.create(name="v1", is_active=True)
    second = AiPromptConfig.objects.create(name="v2", is_active=True)
    first.refresh_from_db()

    assert first.is_active is False
    assert second.is_active is True


@pytest.mark.django_db
def test_run_agent_eval_dry_run_management_command():
    out = StringIO()
    call_command("run_agent_eval", "--dry-run", "--limit", "5", stdout=out)
    output_text = out.getvalue()

    assert "DRY-RUN (TestModel, $0.00)" in output_text
    assert "Schema Validity Rate         : 100.0%" in output_text
    assert "Cases Evaluated              : 5" in output_text


@pytest.mark.django_db
def test_agent_models_endpoint_lists_tokenrouter_and_free_models(api_client, make_subscriber):
    user, _ = make_subscriber("models_catalog_user")
    api_client.force_authenticate(user=user)

    resp = api_client.get("/terbet-api/v1/agent/models/")
    assert resp.status_code == 200
    assert set(resp.data["providers"].keys()) == {"google", "openrouter", "tokenrouter"}

    free_specs = {m["spec"] for m in resp.data["free_models"]}
    assert "tokenrouter:z-ai/glm-5.3-free" in free_specs
    assert "tokenrouter:deepseek/deepseek-v4.1-flash-1017-free" in free_specs
    assert "openrouter:openrouter/free" in free_specs


@pytest.mark.django_db
def test_agent_chat_returns_sanitized_autonomous_execution_plan(api_client, make_subscriber):
    user, _ = make_subscriber("autonomous_exec_user")
    api_client.force_authenticate(user=user)

    chat_model = TestModel(
        call_tools=[],
        custom_output_args={
            "reply": "Launching your ₦500 daily profit mission on Football.com now.",
            "steering_note": "Target ₦500 today on Football.com",
            "execution_plan": [
                {
                    "command": "CREATE_TARGET",
                    "target_amount_ngn": 500.0,
                    "days": 1,
                    "stop_loss_ngn": 5000.0,  # Exceeds 30% of 10,000 wallet -> clamped to 3,000
                    "provider_id": "",  # Defaults to FOOTBALL_COM
                    "game_id": "AUTO_CRASH",
                    "strategy_id": "nonexistent_strat",  # Mapped to strat_triggered_martingale
                    "reason": "Create ₦500 daily target",
                },
                {
                    "command": "CONFIGURE_STRATEGY",
                    "strategy_id": "strat_triggered_martingale",
                    "base_stake_ngn": 50.0,
                    "target_odds": 1.5,
                    "take_profit_ngn": 500.0,
                    "stop_loss_ngn": 300.0,
                    "reason": "Tune stake for ₦500 target",
                },
                {
                    "command": "OPEN_PROVIDER",
                    "provider_id": "FOOTBALL_COM",
                    "game_id": "AUTO_CRASH",
                    "strategy_id": "strat_triggered_martingale",
                    "reason": "Open Football.com lobby",
                },
                {
                    "command": "LAUNCH_GAME_VISION",
                    "provider_id": "FOOTBALL_COM",
                    "target_game": "AUTO_CRASH",
                    "reason": "Scan crash games and enter best game",
                },
                {
                    "command": "START_AUTOPILOT",
                    "provider_id": "FOOTBALL_COM",
                    "strategy_id": "strat_triggered_martingale",
                    "reason": "Start live automated strategy",
                },
            ],
        }
    )

    with override_agent_model(chat_model):
        resp = api_client.post(
            "/terbet-api/v1/agent/chat/",
            {
                "message": "I need a profit of 500 today",
                "autonomy_mode": "FULL_AUTOPILOT",
                "wallet_balances": {"FOOTBALL_COM": 10000.0},
                "client_strategies": [
                    {
                        "id": "strat_triggered_martingale",
                        "name": "Triggered Martingale",
                        "type": "MARTINGALE",
                        "base_stake_ngn": 100.0,
                        "target_odds": 1.5,
                    }
                ],
                "available_providers": [
                    {
                        "provider_id": "FOOTBALL_COM",
                        "display_name": "Football.com",
                        "base_url": "https://www.football.com/ng/games",
                    }
                ],
            },
            format="json",
        )

    assert resp.status_code == 200
    assert resp.data["was_adjusted_by_risk_policy"] is True
    plan = resp.data["execution_plan"]
    assert len(plan) == 5
    assert plan[0]["command"] == "CREATE_TARGET"
    assert plan[0]["provider_id"] == "FOOTBALL_COM"
    assert plan[0]["strategy_id"] == "strat_triggered_martingale"
    assert plan[0]["stop_loss_ngn"] == 3000.0
    assert plan[3]["command"] == "LAUNCH_GAME_VISION"
    assert plan[3]["target_game"] == "AUTO_CRASH"


@pytest.mark.django_db
def test_agent_vision_auto_crash_returns_selected_game_name(api_client, make_subscriber):
    user, _ = make_subscriber("vision_autocrash_user")
    api_client.force_authenticate(user=user)

    valid_jpeg = SimpleUploadedFile(
        "lobby.jpg",
        b"\xff\xd8\xff\xe0\x00\x10JFIF\x00\x01\x01\x00\x00\x01\x00\x01\x00\x00\xff\xd9",
        content_type="image/jpeg",
    )
    vision_model = TestModel(
        custom_output_args={
            "action": "TAP",
            "x_norm": 480,
            "y_norm": 620,
            "detected_blocker": "NONE",
            "selected_game_name": "Aviator",
            "reason": "Detected Aviator crash game tile on Football.com lobby.",
        }
    )

    with override_agent_model(vision_model):
        resp = api_client.post(
            "/terbet-api/v1/agent/vision/",
            {
                "screenshot": valid_jpeg,
                "target_game": "AUTO_CRASH",
                "provider_id": "FOOTBALL_COM",
                "step_index": "0",
            },
            format="multipart",
        )

    assert resp.status_code == 200
    assert resp.data["vision_action"]["action"] == "TAP"
    assert resp.data["vision_action"]["selected_game_name"] == "Aviator"


@pytest.mark.django_db
def test_agent_chat_guarantees_create_target_and_auto_real_mode_when_funded(
    api_client, make_subscriber
):
    user, _ = make_subscriber("guaranteed_target_user")
    api_client.force_authenticate(user=user)

    # Simulate a lite/free LLM that forgot CREATE_TARGET and omitted execution_mode
    chat_model = TestModel(
        call_tools=[],
        custom_output_args={
            "reply": "Opening Football.com and launching Aviator now.",
            "steering_note": "Make 500 profit today",
            "execution_plan": [
                {
                    "command": "OPEN_PROVIDER",
                    "provider_id": "FOOTBALL_COM",
                    "reason": "Open Football.com lobby",
                },
                {
                    "command": "LAUNCH_GAME_VISION",
                    "provider_id": "FOOTBALL_COM",
                    "reason": "Enter Aviator",
                },
                {
                    "command": "START_AUTOPILOT",
                    "provider_id": "FOOTBALL_COM",
                    "reason": "Start autopilot",
                },
            ],
        }
    )

    with override_agent_model(chat_model):
        resp = api_client.post(
            "/terbet-api/v1/agent/chat/",
            {
                "message": "I need a profit of 500 today",
                "autonomy_mode": "FULL_AUTOPILOT",
                "wallet_balances": {"FOOTBALL_COM": 2065.80},
                "client_strategies": [
                    {
                        "id": "strat_triggered_martingale",
                        "name": "Triggered Martingale",
                        "type": "MARTINGALE",
                        "base_stake_ngn": 100.0,
                        "target_odds": 1.5,
                    }
                ],
                "available_providers": [
                    {
                        "provider_id": "FOOTBALL_COM",
                        "display_name": "Football.com",
                        "base_url": "https://www.football.com/ng/games",
                    }
                ],
            },
            format="json",
        )

    assert resp.status_code == 200
    plan = resp.data["execution_plan"]
    assert plan[0]["command"] == "CREATE_TARGET"
    assert plan[0]["target_amount_ngn"] == 500.0
    assert plan[0]["game_id"] == "AVIATOR"
    start_steps = [s for s in plan if s["command"] == "START_AUTOPILOT"]
    assert len(start_steps) == 1
    assert start_steps[0]["execution_mode"] == "REAL"


@pytest.mark.django_db
def test_vision_navigator_always_pins_google_gemini_3_8_even_when_prefer_free_enabled():
    from terbet_agent.agents import AgentRunOutcome, run_vision_navigator
    from terbet_agent.schemas import VisionAction

    AiPromptConfig.objects.create(
        name="free_mode_test",
        is_active=True,
        prefer_free_models=True,
        vision_navigator_primary="google:gemini-2.5-flash",
        vision_navigator_free_fallback="openrouter:openrouter/free",
    )

    fake_action = VisionAction(
        action="TAP",
        x_norm=250,
        y_norm=400,
        selected_game_name="Aviator",
        reason="Tap Aviator tile",
    )
    fake_outcome = AgentRunOutcome(
        output=fake_action,
        model_used="google:gemini-3.8-flash",
        prompt_tokens=100,
        completion_tokens=40,
        estimated_cost_usd=0.0001,
        latency_ms=120,
    )

    with patch("terbet_agent.agents._execute_agent_sync", return_value=fake_outcome) as mock_exec:
        outcome = run_vision_navigator(
            image_bytes=b"\xff\xd8\xff\xe0\xff\xd9",
            media_type="image/jpeg",
            target_game="AVIATOR",
            provider_id="FOOTBALL_COM",
            step_index=0,
        )

    assert outcome.output.action == "TAP"
    assert outcome.model_used == "google:gemini-3.8-flash"
    _, kwargs = mock_exec.call_args
    assert kwargs["primary_spec"] == "google:gemini-3.8-flash"
    assert kwargs["prefer_free"] is False


@pytest.mark.django_db
def test_agent_chat_tools_populate_orchestrator_steps_and_flag_copilot_ceiling_breach(
    api_client,
    make_subscriber,
):
    from api.models import UserOrchestratorConfig

    user, _ = make_subscriber("copilot_tool_user")
    cfg = UserOrchestratorConfig.get_for_user(user)
    cfg.max_base_stake = "200.00"
    cfg.max_steps_ceiling = 6
    cfg.save()
    api_client.force_authenticate(user=user)

    def _fake_chat_runner(**kwargs):
        from terbet_agent.agents import AgentRunOutcome
        from terbet_agent.risk_policy import HardRiskValidator
        from terbet_agent.schemas import AgentChatResponse, AutonomousStep
        from decimal import Decimal

        v_stake = HardRiskValidator.evaluate_hard_ceilings(
            base_stake=300.0,
            max_steps=6,
            orchestrator_config=kwargs["orchestrator_config"],
        )
        return AgentRunOutcome(
            output=AgentChatResponse(
                reply="Setting Hybrid handover, tab stake override, account slice, and pausing tab_ilot.",
                steering_note="Apply multi-tab adjustments",
                execution_plan=[
                    AutonomousStep(
                        command="UPDATE_ORCHESTRATOR_CONFIG",
                        arbitration_mode="HYBRID_STEP_HANDOVER",
                        fleet_daily_target_ngn=6000.0,
                        reason="Switch to hybrid handover",
                    ),
                    AutonomousStep(
                        command="UPDATE_TAB_STRATEGY_OVERRIDE",
                        tab_id="tab_bc",
                        base_stake_ngn=300.0,
                        max_steps=6,
                        requires_copilot_confirmation=bool(v_stake),
                        ceiling_violations=v_stake,
                        reason="Raise stake above ceiling",
                    ),
                    AutonomousStep(
                        command="UPDATE_ACCOUNT_SLICE",
                        provider_id="FOOTBALL_COM",
                        daily_profit_slice_target_ngn=1800.0,
                        reason="Adjust daily slice target",
                    ),
                    AutonomousStep(
                        command="CONTROL_TAB_LIFECYCLE",
                        tab_id="tab_ilot",
                        lifecycle_action="PAUSE",
                        reason="Pause iLotBet tab",
                    ),
                ],
            ),
            model_used="test:mock",
            prompt_tokens=150,
            completion_tokens=90,
            estimated_cost_usd=Decimal("0.000000"),
            latency_ms=80,
        )

    with patch("api.views.agent.run_agent_chat", side_effect=_fake_chat_runner):
        resp = api_client.post(
            "/terbet-api/v1/agent/chat/",
            {
                "message": "Switch to hybrid mode, raise BC.Game stake to 300, set Football slice to 1800, pause iLotBet",
                "autonomy_mode": "FULL_AUTOPILOT",
                "wallet_balances": {"BC_GAME": 50000.0, "FOOTBALL_COM": 50000.0},
            },
            format="json",
        )

    assert resp.status_code == 200
    assert resp.data["requires_copilot_confirmation"] is True
    assert len(resp.data["ceiling_violations"]) >= 1
    assert any("200.00" in v for v in resp.data["ceiling_violations"])
    assert len(resp.data["execution_plan"]) == 4
    # Stake was clamped to max_base_stake ceiling (200.00) pending Co-Pilot confirmation
    assert resp.data["execution_plan"][1]["base_stake_ngn"] == 200.0
    assert resp.data["execution_plan"][3]["lifecycle_action"] == "PAUSE"


@pytest.mark.django_db
def test_run_agent_chat_with_testmodel_invokes_all_four_registered_tools(make_subscriber):
    from api.models import UserOrchestratorConfig
    from terbet_agent.agents import run_agent_chat

    user, _ = make_subscriber("tool_exec_user")
    orch_cfg = UserOrchestratorConfig.get_for_user(user)
    tool_model = TestModel(
        call_tools=[
            "update_orchestrator_config",
            "update_tab_strategy_override",
            "update_account_slice",
            "control_tab_lifecycle",
        ],
        custom_output_args={
            "reply": "Executed all 4 orchestrator tools.",
            "steering_note": "Fleet reconfigured",
            "execution_plan": [],
        },
    )

    outcome = run_agent_chat(
        message="Update orchestrator, tab stake, slice target, and pause tab",
        autonomy_mode="FULL_AUTOPILOT",
        tab_id="tab_bc",
        recent_decisions=[],
        episodic_memories=[],
        live_sessions=[],
        orchestrator_config=orch_cfg,
        model_override=tool_model,
    )

    cmds = [s.command for s in outcome.output.execution_plan]
    assert "UPDATE_ORCHESTRATOR_CONFIG" in cmds
    assert "UPDATE_TAB_STRATEGY_OVERRIDE" in cmds
    assert "UPDATE_ACCOUNT_SLICE" in cmds
    assert "CONTROL_TAB_LIFECYCLE" in cmds





