from datetime import timedelta
from decimal import Decimal
from unittest.mock import patch

from django.utils import timezone
from pydantic_ai.models.test import TestModel
import pytest

from api.models import AiDecisionLog, SubscriptionPlan, UserProfile
from terbet_agent.agents import override_agent_model
from terbet_agent.quota_service import QuotaExceededError, enforce_quota, get_quota_status


def _sample_world_state() -> dict:
    return {
        "autonomy_mode": "COPILOT",
        "daily_target_ngn": 5000.0,
        "daily_current_pnl_ngn": 200.0,
        "global_daily_stop_loss_ngn": 3000.0,
        "martingale_switch_policy": "FINISH_RECOVERY",
        "open_tabs": [
            {
                "tab_id": "tab_1",
                "provider_id": "sportybet",
                "game_id": "aviator",
                "is_active_staking": True,
                "is_running": True,
                "has_in_flight_bet": False,
                "current_step": 1,
                "max_steps": 6,
                "rounds_since_last_switch": 12,
                "live_balance_ngn": 20000.0,
                "split_remaining_ngn": 4800.0,
                "assigned_strategy_id": "strat_1",
                "recent_multipliers": [2.1, 1.8, 3.0],
                "cold_1x_count_last_10": 0,
                "trigger_proximity_score": 0.65,
            }
        ],
        "available_strategy_ids": ["strat_1"],
    }


@pytest.mark.django_db
def test_quota_returns_429_when_daily_call_limit_exceeded(api_client, make_subscriber):
    tight_plan = SubscriptionPlan.objects.create(
        name="Starter AI",
        monthly_price_ngn=Decimal("5000.00"),
        max_devices=1,
        ai_daily_call_limit=2,
        daily_usd_cap_per_user=Decimal("1.0000"),
        is_active=True,
    )
    user, _ = make_subscriber("quota_calls_user", plan=tight_plan)
    UserProfile.objects.create(
        user=user,
        ai_calls_used_today=2,
        ai_calls_reset_date=timezone.localdate(),
    )

    api_client.force_authenticate(user=user)
    resp = api_client.post(
        "/terbet-api/v1/agent/decide/",
        _sample_world_state(),
        format="json",
    )

    assert resp.status_code == 429
    assert resp.data["code"] == "AI_DAILY_CALL_LIMIT_EXCEEDED"
    assert resp.data["quota"]["calls_used_today"] == 2
    assert resp.data["quota"]["daily_call_limit"] == 2


@pytest.mark.django_db
def test_quota_returns_429_when_daily_usd_cap_exceeded(api_client, make_subscriber):
    tight_plan = SubscriptionPlan.objects.create(
        name="Tight USD Cap",
        monthly_price_ngn=Decimal("10000.00"),
        max_devices=1,
        ai_daily_call_limit=100,
        daily_usd_cap_per_user=Decimal("0.1000"),
        is_active=True,
    )
    user, _ = make_subscriber("quota_usd_user", plan=tight_plan)
    AiDecisionLog.objects.create(
        user=user,
        task_type="PLAN",
        model_used="google:gemini-2.5-pro",
        estimated_cost_usd=Decimal("0.100000"),
    )

    api_client.force_authenticate(user=user)
    resp = api_client.post(
        "/terbet-api/v1/agent/decide/",
        _sample_world_state(),
        format="json",
    )

    assert resp.status_code == 429
    assert resp.data["code"] == "AI_DAILY_USD_CAP_EXCEEDED"
    assert Decimal(resp.data["quota"]["usd_spent_today_usd"]) >= Decimal("0.100000")


@pytest.mark.django_db
def test_quota_resets_automatically_on_new_day(make_subscriber):
    user, _ = make_subscriber("quota_reset_user")
    yesterday = timezone.localdate() - timedelta(days=1)
    UserProfile.objects.create(
        user=user,
        ai_calls_used_today=999,
        ai_calls_reset_date=yesterday,
    )

    status = enforce_quota(user)
    assert status.calls_used_today == 0
    assert status.calls_remaining_today == 100


@pytest.mark.django_db
def test_quota_degrades_gracefully_when_redis_cache_fails(api_client, make_subscriber):
    """Harmonweb cPanel production runs with degraded Redis; quota guard MUST never HTTP 500."""
    user, _ = make_subscriber("redis_down_user")
    api_client.force_authenticate(user=user)

    mock_model = TestModel(
        custom_output_args={
            "action": {
                "command": "HOLD",
                "reason": "Steady run with Redis offline.",
            }
        }
    )

    class _FailingCache:
        def get(self, *args, **kwargs):
            raise ConnectionError("Redis offline")

        def set(self, *args, **kwargs):
            raise ConnectionError("Redis offline")

    with (
        patch("terbet_agent.quota_service.cache", _FailingCache()),
        override_agent_model(mock_model),
    ):
        quota_resp = api_client.get("/terbet-api/v1/agent/quota/")
        assert quota_resp.status_code == 200
        assert quota_resp.data["cache_backend_healthy"] is False

        decide_resp = api_client.post(
            "/terbet-api/v1/agent/decide/",
            _sample_world_state(),
            format="json",
        )
        assert decide_resp.status_code == 200
        assert decide_resp.data["action"]["command"] == "HOLD"
        assert decide_resp.data["quota"]["calls_used_today"] == 1


@pytest.mark.django_db
def test_enforce_quota_raises_for_direct_service_call(make_subscriber):
    tight_plan = SubscriptionPlan.objects.create(
        name="Zero Call Cap",
        monthly_price_ngn=Decimal("1000.00"),
        max_devices=1,
        ai_daily_call_limit=1,
        daily_usd_cap_per_user=Decimal("0.0500"),
        is_active=True,
    )
    user, _ = make_subscriber("direct_quota_user", plan=tight_plan)
    UserProfile.objects.create(
        user=user,
        ai_calls_used_today=1,
        ai_calls_reset_date=timezone.localdate(),
    )

    status = get_quota_status(user)
    assert status.calls_remaining_today == 0

    with pytest.raises(QuotaExceededError) as exc_info:
        enforce_quota(user)
    assert exc_info.value.status_code == 429
