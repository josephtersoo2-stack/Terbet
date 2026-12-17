from decimal import Decimal
import time

from django.contrib.auth import get_user_model
import pytest
from rest_framework_simplejwt.token_blacklist.models import BlacklistedToken
from rest_framework_simplejwt.tokens import RefreshToken

from api.models import (
    BotLiveSession,
    CloudBetLedger,
    CloudStrategy,
    RemoteCommandLog,
    UserDevice,
)

User = get_user_model()


@pytest.fixture
def staff_admin(db):
    return User.objects.create_superuser(
        username="ops_admin",
        email="ops@tersoo.name.ng",
        password="AdminStrongPassword123!",
    )


@pytest.mark.django_db
def test_cloud_strategy_plural_label():
    assert CloudStrategy._meta.verbose_name_plural == "Cloud strategies"


@pytest.mark.django_db
def test_non_staff_receives_403_on_all_admin_api_endpoints(
    api_client,
    make_subscriber,
):
    subscriber, _ = make_subscriber("normal_sub", password="SubPassword123!")
    device = UserDevice.objects.create(
        user=subscriber,
        device_uuid="dev-normal-001",
        device_model="Pixel 8",
        is_active=True,
    )

    # Admin login must reject non-staff with 403
    login_resp = api_client.post(
        "/terbet-api/v1/admin-api/auth/login/",
        {"username": "normal_sub", "password": "SubPassword123!"},
        format="json",
    )
    assert login_resp.status_code == 403
    assert login_resp.json()["code"] == "ADMIN_REQUIRED"

    api_client.force_authenticate(user=subscriber)
    assert api_client.get("/terbet-api/v1/admin-api/fleet/").status_code == 403
    assert (
        api_client.get(f"/terbet-api/v1/admin-api/users/{subscriber.pk}/detail/").status_code
        == 403
    )
    assert (
        api_client.post(
            f"/terbet-api/v1/admin-api/devices/{device.device_uuid}/command/",
            {"command": "REMOTE_PAUSE"},
            format="json",
        ).status_code
        == 403
    )
    assert (
        api_client.get("/terbet-api/v1/admin-api/analytics/overview/").status_code
        == 403
    )
    assert (
        api_client.get("/terbet-api/v1/admin-api/analytics/export.csv").status_code
        == 403
    )


@pytest.mark.django_db
def test_scoped_ably_token_capabilities_for_admin_and_subscriber(
    api_client,
    staff_admin,
    make_subscriber,
    settings,
):
    settings.REALTIME_DRIVER = "noop"
    subscriber, _ = make_subscriber("sub_ably")
    device = UserDevice.objects.create(
        user=subscriber,
        device_uuid="dev-ably-99",
        is_active=True,
    )

    # Staff admin capability
    api_client.force_authenticate(user=staff_admin)
    admin_resp = api_client.post("/terbet-api/v1/realtime/token/", {}, format="json")
    assert admin_resp.status_code == 200
    admin_token = admin_resp.json()
    assert admin_token["clientId"] == f"admin:{staff_admin.pk}"
    assert admin_token["capability"] == {
        "admin:fleet": ["subscribe", "presence"],
        "device:*:commands": ["publish"],
    }

    # Subscriber capability (strictly scoped)
    api_client.force_authenticate(user=subscriber)
    sub_resp = api_client.post(
        "/terbet-api/v1/realtime/token/",
        {"device_uuid": device.device_uuid},
        format="json",
    )
    assert sub_resp.status_code == 200
    sub_token = sub_resp.json()
    assert sub_token["clientId"] == f"user:{subscriber.pk}:device:{device.device_uuid}"
    assert sub_token["capability"] == {
        f"user:{subscriber.pk}:events": ["publish", "subscribe"],
        f"device:{device.device_uuid}:commands": ["subscribe"],
        "admin:fleet": ["presence"],
    }
    assert "device:*:commands" not in sub_token["capability"]
    assert "subscribe" not in sub_token["capability"]["admin:fleet"]


@pytest.mark.django_db
def test_heartbeat_event_and_force_logout_blacklists_tokens(
    api_client,
    staff_admin,
    make_subscriber,
    settings,
):
    settings.REALTIME_DRIVER = "noop"
    subscriber, _ = make_subscriber("fleet_sub")
    device = UserDevice.objects.create(
        user=subscriber,
        device_uuid="dev-fleet-01",
        device_model="Samsung S24",
        android_version="15",
        app_version_code=14,
        is_active=True,
    )

    # Issue a refresh token for subscriber so OutstandingToken exists
    refresh = RefreshToken.for_user(subscriber)
    refresh_str = str(refresh)

    # Subscriber posts heartbeat
    api_client.force_authenticate(user=subscriber)
    hb_resp = api_client.post(
        "/terbet-api/v1/realtime/heartbeat/",
        {
            "device_uuid": device.device_uuid,
            "status": "RUNNING",
            "provider_id": "FOOTBALL_COM",
            "game_id": "AVIATOR",
            "strategy_name": "Triggered Martingale",
            "execution_mode": "REAL",
            "current_step": 2,
            "max_steps": 6,
            "live_balance": "42500.00",
            "session_profit": "3200.00",
            "open_tabs_count": 2,
            "last_event_text": "Bet settled +₦1,200",
        },
        format="json",
    )
    assert hb_resp.status_code == 200
    assert BotLiveSession.objects.filter(device=device, status="RUNNING").exists()

    # Subscriber posts discrete state event
    ev_resp = api_client.post(
        "/terbet-api/v1/realtime/event/",
        {
            "device_uuid": device.device_uuid,
            "event_type": "TARGET_HIT",
            "message": "Daily target ₦10,000 reached",
            "session_profit": "10000.00",
        },
        format="json",
    )
    assert ev_resp.status_code == 200
    assert ev_resp.json()["status"] == "PAUSED"

    # Admin inspects fleet & user detail
    api_client.force_authenticate(user=staff_admin)
    fleet_resp = api_client.get("/terbet-api/v1/admin-api/fleet/")
    assert fleet_resp.status_code == 200
    fleet_data = fleet_resp.json()
    assert fleet_data["summary"]["total_sessions"] == 1
    assert fleet_data["sessions"][0]["username"] == "fleet_sub"

    detail_resp = api_client.get(
        f"/terbet-api/v1/admin-api/users/{subscriber.pk}/detail/"
    )
    assert detail_resp.status_code == 200
    assert detail_resp.json()["user"]["username"] == "fleet_sub"

    # Admin issues FORCE_LOGOUT remote command
    cmd_resp = api_client.post(
        f"/terbet-api/v1/admin-api/devices/{device.device_uuid}/command/",
        {"command": "FORCE_LOGOUT", "payload_json": {"reason": "Account review"}},
        format="json",
    )
    assert cmd_resp.status_code == 201
    cmd_body = cmd_resp.json()
    assert cmd_body["command"] == "FORCE_LOGOUT"
    assert cmd_body["tokens_blacklisted"] >= 1
    assert RemoteCommandLog.objects.filter(
        target_device=device, command="FORCE_LOGOUT", issued_by=staff_admin
    ).exists()
    assert BlacklistedToken.objects.filter(token__user=subscriber).exists()

    # Subscriber's old refresh token is now rejected
    api_client.force_authenticate(user=None)
    refresh_attempt = api_client.post(
        "/terbet-api/v1/auth/refresh/",
        {"refresh": refresh_str},
        format="json",
    )
    assert refresh_attempt.status_code == 401


@pytest.mark.django_db
def test_admin_analytics_overview_and_csv_export(
    api_client,
    staff_admin,
    make_subscriber,
):
    subscriber, _ = make_subscriber("analytics_sub")
    now_ms = int(time.time() * 1000)

    CloudBetLedger.objects.create(
        id="an-1",
        user=subscriber,
        tab_id="tab-1",
        provider_id="FOOTBALL_COM",
        game_id="AVIATOR",
        strategy_id="s1",
        strategy_name="=EVIL_FORMULA()",
        execution_mode="REAL",
        timestamp=now_ms - 5000,
        stake=Decimal("1000.00"),
        target_odds=Decimal("2.00"),
        crash_multiplier=Decimal("2.50"),
        result="WIN",
        pnl=Decimal("1000.00"),
        balance_after=Decimal("11000.00"),
        martingale_step=1,
    )
    CloudBetLedger.objects.create(
        id="an-2",
        user=subscriber,
        tab_id="tab-1",
        provider_id="SPORTYBET",
        game_id="AVIATOR",
        strategy_id="s1",
        strategy_name="Martingale",
        execution_mode="REAL",
        timestamp=now_ms - 1000,
        stake=Decimal("500.00"),
        target_odds=Decimal("2.00"),
        crash_multiplier=Decimal("1.10"),
        result="LOSS",
        pnl=Decimal("-500.00"),
        balance_after=Decimal("10500.00"),
        martingale_step=2,
    )

    api_client.force_authenticate(user=staff_admin)
    overview = api_client.get("/terbet-api/v1/admin-api/analytics/overview/?days=30")
    assert overview.status_code == 200
    data = overview.json()
    assert data["total_bets"] == 2
    assert data["wins"] == 1
    assert data["losses"] == 1
    assert data["net_pnl"] == "500.00"
    assert data["max_drawdown"] == "500.00"
    assert len(data["by_provider"]) == 2
    assert len(data["monthly_heatmap"]) == 35

    csv_resp = api_client.get("/terbet-api/v1/admin-api/analytics/export.csv")
    assert csv_resp.status_code == 200
    assert "text/csv" in csv_resp["Content-Type"]
    csv_text = b"".join(csv_resp.streaming_content).decode("utf-8")
    assert "an-1" in csv_text
    assert "'=EVIL_FORMULA()" in csv_text


@pytest.mark.django_db
def test_ably_publisher_signs_valid_token_request(api_client, staff_admin, settings):
    settings.REALTIME_DRIVER = "ably"
    settings.ABLY_API_KEY = "app123.key456:secretValue78901234567890"

    api_client.force_authenticate(user=staff_admin)
    resp = api_client.post("/terbet-api/v1/realtime/token/", {}, format="json")
    assert resp.status_code == 200
    body = resp.json()
    assert body["keyName"] == "app123.key456"
    assert body["clientId"] == f"admin:{staff_admin.pk}"
    assert body["ttl"] == 3600000
    assert isinstance(body["capability"], str)
    assert '"admin:fleet":["presence","subscribe"]' in body["capability"]
    assert len(body["nonce"]) >= 16
    assert isinstance(body["timestamp"], int)
    assert isinstance(body["mac"], str) and len(body["mac"]) > 20


@pytest.mark.django_db
def test_admin_realtime_health_endpoint_staff_only(
    api_client,
    staff_admin,
    make_subscriber,
    settings,
):
    settings.REALTIME_DRIVER = "noop"
    settings.ABLY_API_KEY = ""
    subscriber, _ = make_subscriber("health_sub")

    api_client.force_authenticate(user=subscriber)
    assert api_client.get("/terbet-api/v1/admin-api/realtime/health/").status_code == 403

    api_client.force_authenticate(user=staff_admin)
    resp = api_client.get("/terbet-api/v1/admin-api/realtime/health/")
    assert resp.status_code == 200
    data = resp.json()
    assert data["driver"] == "noop"
    assert data["key_configured"] is False
    assert data["ably_exchange_ok"] is False


@pytest.mark.django_db
def test_app_client_config_public_read_and_staff_toggle(
    api_client,
    staff_admin,
    make_subscriber,
):
    subscriber, _ = make_subscriber("cfg_sub")

    # Public GET works unauthenticated and defaults to showing homepage
    public_resp = api_client.get("/terbet-api/v1/app/config/")
    assert public_resp.status_code == 200
    assert public_resp.json()["show_homepage_on_app"] is True

    # Non-staff cannot read or mutate admin app config
    api_client.force_authenticate(user=subscriber)
    assert api_client.get("/terbet-api/v1/admin-api/app/config/").status_code == 403
    assert (
        api_client.patch(
            "/terbet-api/v1/admin-api/app/config/",
            {"show_homepage_on_app": False},
            format="json",
        ).status_code
        == 403
    )

    # Staff admin can toggle homepage off and update copy; cache invalidates immediately
    api_client.force_authenticate(user=staff_admin)
    patch_resp = api_client.patch(
        "/terbet-api/v1/admin-api/app/config/",
        {
            "show_homepage_on_app": False,
            "homepage_headline": "TerBet Quant Desk",
            "homepage_announcement": "Live WAT Risk Shield Active",
        },
        format="json",
    )
    assert patch_resp.status_code == 200
    assert patch_resp.json()["show_homepage_on_app"] is False
    assert patch_resp.json()["homepage_headline"] == "TerBet Quant Desk"
    assert patch_resp.json()["homepage_announcement"] == "Live WAT Risk Shield Active"

    api_client.force_authenticate(user=None)
    updated_public = api_client.get("/terbet-api/v1/app/config/")
    assert updated_public.status_code == 200
    assert updated_public.json()["show_homepage_on_app"] is False
    assert updated_public.json()["homepage_headline"] == "TerBet Quant Desk"


@pytest.mark.django_db
def test_heartbeat_sanitizes_compact_tab_summaries_and_admin_dispatches_tab_commands(
    api_client,
    staff_admin,
    make_subscriber,
    settings,
):
    settings.REALTIME_DRIVER = "noop"
    subscriber, _ = make_subscriber("fleet_tabs_sub")
    device = UserDevice.objects.create(
        user=subscriber,
        device_uuid="dev-tabs-01",
        device_model="Pixel 9",
        android_version="15",
        app_version_code=20,
        is_active=True,
    )

    api_client.force_authenticate(user=subscriber)
    hb_resp = api_client.post(
        "/terbet-api/v1/realtime/heartbeat/",
        {
            "device_uuid": device.device_uuid,
            "status": "RUNNING",
            "provider_id": "BC_GAME",
            "game_id": "AVIATOR",
            "strategy_name": "Triggered Martingale",
            "execution_mode": "REAL",
            "current_step": 3,
            "max_steps": 6,
            "live_balance": "49200.00",
            "session_profit": "1200.00",
            "open_tabs_count": 3,
            "arbitration_mode": "PARALLEL_PER_WALLET",
            "fleet_pnl": "1850.00",
            "fleet_stop_loss_remaining": "35150.00",
            "tab_summaries": [
                {
                    "tab_id": "tab-bc",
                    "provider_id": "BC_GAME",
                    "game_id": "AVIATOR",
                    "tab_state": "ACTIVE_CYCLE",
                    "martingale_step": 3,
                    "max_steps": 6,
                    "current_stake": "400.00",
                    "slice_pnl": "-300.00",
                    "slice_target": "1700.00",
                    "cooloff_progress": "",
                    "live_balance": "49200.00",
                    "round_history": [1.2, 1.4, 2.5],  # Must be stripped by sanitizer
                }
            ],
        },
        format="json",
    )
    assert hb_resp.status_code == 200
    hb_body = hb_resp.json()
    assert hb_body["arbitration_mode"] == "PARALLEL_PER_WALLET"
    assert hb_body["fleet_pnl"] == "1850.00"
    assert hb_body["fleet_stop_loss_remaining"] == "35150.00"
    assert len(hb_body["tab_summaries"]) == 1
    assert "round_history" not in hb_body["tab_summaries"][0]
    assert hb_body["tab_summaries"][0]["tab_state"] == "ACTIVE_CYCLE"

    ev_resp = api_client.post(
        "/terbet-api/v1/realtime/event/",
        {
            "device_uuid": device.device_uuid,
            "event_type": "COLD_WAVE_PARKED",
            "provider_id": "BC_GAME",
            "message": "Parked at Step 3 (cooloff 0/5)",
            "fleet_pnl": "1400.00",
        },
        format="json",
    )
    assert ev_resp.status_code == 200
    assert ev_resp.json()["status"] == "RUNNING"

    api_client.force_authenticate(user=staff_admin)
    detail_resp = api_client.get(f"/terbet-api/v1/admin-api/users/{subscriber.pk}/detail/")
    assert detail_resp.status_code == 200
    assert "orchestrator_config" in detail_resp.json()
    assert detail_resp.json()["orchestrator_config"]["max_base_stake"] == "200.00"

    pause_tab = api_client.post(
        f"/terbet-api/v1/admin-api/devices/{device.device_uuid}/command/",
        {
            "command": "PAUSE_SINGLE_TAB",
            "payload_json": {"tab_id": "tab-bc", "provider_id": "BC_GAME"},
        },
        format="json",
    )
    assert pause_tab.status_code == 201
    assert pause_tab.json()["command"] == "PAUSE_SINGLE_TAB"

    reset_tab = api_client.post(
        f"/terbet-api/v1/admin-api/devices/{device.device_uuid}/command/",
        {
            "command": "RESET_TAB_STEP",
            "payload_json": {"tab_id": "tab-bc", "provider_id": "BC_GAME"},
        },
        format="json",
    )
    assert reset_tab.status_code == 201

    fleet_pause = api_client.post(
        f"/terbet-api/v1/admin-api/devices/{device.device_uuid}/command/",
        {"command": "FORCE_FLEET_PAUSE", "payload_json": {"reason": "Volatility spike"}},
        format="json",
    )
    assert fleet_pause.status_code == 201
    session = BotLiveSession.objects.get(device=device)
    assert session.status == "PAUSED"




