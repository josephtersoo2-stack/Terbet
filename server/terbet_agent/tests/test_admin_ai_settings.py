from decimal import Decimal
from unittest.mock import patch

from django.contrib.auth import get_user_model
import pytest
from rest_framework_simplejwt.tokens import RefreshToken

from api.models import AiDecisionLog, AiPromptConfig

User = get_user_model()


def _auth_headers(user) -> dict[str, str]:
    token = RefreshToken.for_user(user).access_token
    return {"HTTP_AUTHORIZATION": f"Bearer {token}"}


class _FakeHttpResponse:
    def __init__(self, status_code: int, payload: dict):
        self.status_code = status_code
        self._payload = payload

    def json(self):
        return self._payload


@pytest.mark.django_db
def test_non_staff_receives_403_on_admin_ai_endpoints(api_client, make_subscriber):
    subscriber, _ = make_subscriber("ai_regular_user", password="UserPass123!")
    headers = _auth_headers(subscriber)

    assert api_client.get("/terbet-api/v1/admin-api/ai/config/", **headers).status_code == 403
    assert (
        api_client.patch(
            "/terbet-api/v1/admin-api/ai/config/",
            {"prefer_free_models": True},
            format="json",
            **headers,
        ).status_code
        == 403
    )
    assert (
        api_client.get("/terbet-api/v1/admin-api/ai/models/live/", **headers).status_code
        == 403
    )
    assert api_client.get("/terbet-api/v1/admin-api/ai/logs/", **headers).status_code == 403


@pytest.mark.django_db
def test_staff_can_read_and_update_ai_config(api_client):
    admin = User.objects.create_superuser(
        username="ai_ops_admin",
        email="ai_ops@tersoo.name.ng",
        password="AdminStrongPassword123!",
    )
    headers = _auth_headers(admin)

    get_resp = api_client.get("/terbet-api/v1/admin-api/ai/config/", **headers)
    assert get_resp.status_code == 200
    body = get_resp.json()
    assert "fast_decision_primary" in body
    assert "providers" in body
    assert "google" in body["providers"]
    assert "openrouter" in body["providers"]
    assert "tokenrouter" in body["providers"]
    assert "today_stats" in body

    patch_resp = api_client.patch(
        "/terbet-api/v1/admin-api/ai/config/",
        {
            "prefer_free_models": True,
            "fast_decision_primary": "tokenrouter:z-ai/glm-5.3-flash",
            "fast_decision_free_fallback": "tokenrouter:z-ai/glm-5.3-free",
            "vision_navigator_free_fallback": "",
            "planner_system_prompt": "Custom risk-first planner prompt.",
            "min_dwell_rounds_before_switch": 15,
            "max_wallet_risk_percent": 25,
        },
        format="json",
        **headers,
    )
    assert patch_resp.status_code == 200
    updated = patch_resp.json()
    assert updated["prefer_free_models"] is True
    assert updated["fast_decision_primary"] == "tokenrouter:z-ai/glm-5.3-flash"
    assert updated["fast_decision_free_fallback"] == "tokenrouter:z-ai/glm-5.3-free"
    assert updated["vision_navigator_free_fallback"] == ""
    assert updated["min_dwell_rounds_before_switch"] == 15
    assert updated["max_wallet_risk_percent"] == 25

    cfg = AiPromptConfig.objects.filter(is_active=True).first()
    assert cfg is not None
    assert cfg.prefer_free_models is True
    assert cfg.fast_decision_primary == "tokenrouter:z-ai/glm-5.3-flash"


@pytest.mark.django_db
def test_staff_ai_config_rejects_unsupported_provider_and_bad_bounds(api_client):
    admin = User.objects.create_superuser(
        username="ai_ops_validator",
        email="ai_val@tersoo.name.ng",
        password="AdminStrongPassword123!",
    )
    headers = _auth_headers(admin)

    bad_resp = api_client.patch(
        "/terbet-api/v1/admin-api/ai/config/",
        {
            "fast_decision_primary": "openai:gpt-4o",
            "planner_primary": "",
            "max_wallet_risk_percent": 150,
            "min_dwell_rounds_before_switch": -2,
        },
        format="json",
        **headers,
    )
    assert bad_resp.status_code == 400
    payload = bad_resp.json()
    assert payload["code"] == "VALIDATION_ERROR"
    assert "fast_decision_primary" in payload["errors"]
    assert "planner_primary" in payload["errors"]
    assert "max_wallet_risk_percent" in payload["errors"]
    assert "min_dwell_rounds_before_switch" in payload["errors"]


@pytest.mark.django_db
def test_staff_live_provider_models_discovery_all_three_providers(api_client, settings):
    admin = User.objects.create_superuser(
        username="ai_live_admin",
        email="ai_live@tersoo.name.ng",
        password="AdminStrongPassword123!",
    )
    headers = _auth_headers(admin)

    settings.GOOGLE_API_KEY = "AIza-test-google-key"
    settings.OPENROUTER_API_KEY = "sk-or-test-key"
    settings.TOKENROUTER_API_KEY = "tr-test-key"
    settings.TOKENROUTER_BASE_URL = "https://api.tokenrouter.com/v1"

    captured_calls: list[tuple[str, dict]] = []

    def _fake_get(self, url, params=None, headers=None, **kwargs):
        captured_calls.append((url, dict(headers or {})))
        if "generativelanguage.googleapis.com" in url:
            # Verify key is passed via header and NOT query params
            assert (headers or {}).get("x-goog-api-key") == "AIza-test-google-key"
            assert "key" not in (params or {})
            return _FakeHttpResponse(
                200,
                {
                    "models": [
                        {
                            "name": "models/gemini-2.5-flash",
                            "displayName": "Gemini 2.5 Flash",
                            "inputTokenLimit": 1048576,
                            "supportedGenerationMethods": ["generateContent"],
                        },
                        {
                            "name": "models/text-embedding-004",
                            "displayName": "Embedding 004",
                            "supportedGenerationMethods": ["embedContent"],
                        },
                    ]
                },
            )
        if "openrouter.ai" in url:
            return _FakeHttpResponse(
                200,
                {
                    "data": [
                        {
                            "id": "openrouter/free",
                            "name": "OpenRouter Free Auto",
                            "context_length": 200000,
                            "pricing": {"prompt": "0", "completion": "0"},
                            "architecture": {"input_modalities": ["text", "image"]},
                        },
                        {
                            "id": "google/gemini-2.5-pro",
                            "name": "Google: Gemini 2.5 Pro",
                            "context_length": 1000000,
                            "pricing": {"prompt": "0.00000125", "completion": "0.00001"},
                            "architecture": {"input_modalities": ["text", "image"]},
                        },
                    ]
                },
            )
        if "api.tokenrouter.com" in url:
            assert (headers or {}).get("Authorization") == "Bearer tr-test-key"
            return _FakeHttpResponse(
                200,
                {
                    "object": "list",
                    "data": [
                        {
                            "id": "z-ai/glm-5.3-free",
                            "name": "GLM-5.3 Free",
                            "context_length": 131072,
                            "pricing": {"prompt": 0, "completion": 0},
                            "capabilities": {"vision": False},
                        },
                        {
                            "id": "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free",
                            "name": "Nemotron Omni Free",
                            "context_length": 128000,
                            "pricing": {"prompt": 0, "completion": 0},
                            "capabilities": {"vision": True},
                        },
                    ],
                },
            )
        raise AssertionError(f"Unexpected outbound URL: {url}")

    with patch("terbet_agent.provider_factory.httpx.Client.get", new=_fake_get):
        resp = api_client.get(
            "/terbet-api/v1/admin-api/ai/models/live/?refresh=true",
            **headers,
        )

    assert resp.status_code == 200
    data = resp.json()
    assert data["providers"]["google"]["ok"] is True
    assert data["providers"]["google"]["count"] == 1
    assert data["providers"]["openrouter"]["ok"] is True
    assert data["providers"]["openrouter"]["count"] == 2
    assert data["providers"]["tokenrouter"]["ok"] is True
    assert data["providers"]["tokenrouter"]["count"] == 2

    specs = {m["spec"]: m for m in data["models"]}
    assert "google:gemini-2.5-flash" in specs
    assert "google:text-embedding-004" not in specs
    assert specs["openrouter:openrouter/free"]["is_free"] is True
    assert specs["openrouter:openrouter/free"]["supports_vision"] is True
    assert specs["tokenrouter:z-ai/glm-5.3-free"]["is_free"] is True
    assert specs["tokenrouter:nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free"]["supports_vision"] is True


@pytest.mark.django_db
def test_tokenrouter_live_fetch_blocks_ssrf_private_url(api_client, settings):
    admin = User.objects.create_superuser(
        username="ai_ssrf_admin",
        email="ai_ssrf@tersoo.name.ng",
        password="AdminStrongPassword123!",
    )
    headers = _auth_headers(admin)

    settings.TOKENROUTER_API_KEY = "tr-test-key"
    settings.TOKENROUTER_BASE_URL = "http://127.0.0.1:8080/v1"

    resp = api_client.get(
        "/terbet-api/v1/admin-api/ai/models/live/?provider=tokenrouter&refresh=true",
        **headers,
    )
    assert resp.status_code == 200
    tr_status = resp.json()["providers"]["tokenrouter"]
    assert tr_status["ok"] is False
    assert "https://" in (tr_status["error"] or "")


@pytest.mark.django_db
def test_staff_can_list_and_filter_ai_decision_logs(api_client, make_subscriber):
    admin = User.objects.create_superuser(
        username="ai_logs_admin",
        email="ai_logs@tersoo.name.ng",
        password="AdminStrongPassword123!",
    )
    subscriber, _ = make_subscriber("ai_logged_sub", password="SubPass123!")

    AiDecisionLog.objects.create(
        user=subscriber,
        task_type="DECIDE",
        model_used="tokenrouter:z-ai/glm-5.3-free",
        was_blocked_by_risk_policy=True,
        risk_block_reason="In-flight bet guard",
        prompt_tokens=300,
        completion_tokens=45,
        estimated_cost_usd=Decimal("0.000000"),
        latency_ms=410,
    )
    AiDecisionLog.objects.create(
        user=subscriber,
        task_type="PLAN",
        model_used="google:gemini-2.5-pro",
        was_blocked_by_risk_policy=False,
        prompt_tokens=900,
        completion_tokens=220,
        estimated_cost_usd=Decimal("0.003325"),
        latency_ms=1120,
    )

    headers = _auth_headers(admin)
    resp = api_client.get("/terbet-api/v1/admin-api/ai/logs/?blocked_only=true", **headers)
    assert resp.status_code == 200
    body = resp.json()
    assert body["count"] == 1
    assert body["logs"][0]["task_type"] == "DECIDE"
    assert body["logs"][0]["was_blocked_by_risk_policy"] is True
    assert body["logs"][0]["model_used"] == "tokenrouter:z-ai/glm-5.3-free"
