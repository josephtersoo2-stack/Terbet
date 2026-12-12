from datetime import timedelta

from django.contrib.auth import get_user_model
from django.utils import timezone
import pytest

from api.models import UserDevice, UserSubscription
from api.services.entitlement import (
    InvalidEntitlementTokenError,
    SeatCapExceededError,
    activate_or_extend_subscription,
    create_active_subscription,
    issue_offline_grace_token,
    verify_offline_grace_token,
)

User = get_user_model()


@pytest.mark.django_db
def test_health_endpoint_returns_200(api_client):
    resp = api_client.get("/terbet-api/v1/health/")
    assert resp.status_code == 200
    body = resp.json()
    assert body["status"] == "ok"
    assert body["db"] == "ok"
    assert body["cache"] == "ok"
    assert "timestamp" in body


@pytest.mark.django_db
def test_101st_active_seat_is_blocked(settings, pro_plan):
    settings.MAX_SUBSCRIBER_SEATS = 100
    now = timezone.now()
    period_end = now + timedelta(days=30)

    users = [
        User(username=f"seat_user_{i}", email=f"seat_{i}@terbet.test", password="!")
        for i in range(100)
    ]
    User.objects.bulk_create(users)
    created_users = list(
        User.objects.filter(username__startswith="seat_user_").order_by("id")
    )
    assert len(created_users) == 100

    UserSubscription.objects.bulk_create(
        [
            UserSubscription(
                user=u,
                plan=pro_plan,
                status="ACTIVE",
                current_period_start=now,
                current_period_end=period_end,
            )
            for u in created_users
        ]
    )

    user_101 = User.objects.create_user(
        username="seat_user_101",
        email="seat_101@terbet.test",
        password="StrongPassword123!",
    )
    with pytest.raises(SeatCapExceededError):
        create_active_subscription(user=user_101, plan=pro_plan, days=30)

    expired_sub = UserSubscription.objects.create(
        user=user_101,
        plan=pro_plan,
        status="EXPIRED",
        current_period_start=now - timedelta(days=40),
        current_period_end=now - timedelta(days=10),
    )
    with pytest.raises(SeatCapExceededError):
        activate_or_extend_subscription(expired_sub, days=30)


@pytest.mark.django_db
def test_second_device_login_rejected_with_403_device_limit_reached(
    api_client,
    make_subscriber,
    settings,
):
    settings.PROVISIONING_KEY = ""
    user, _ = make_subscriber("device_tester", password="MyPassword123!")

    first = api_client.post(
        "/terbet-api/v1/auth/login/",
        {
            "username": "device_tester",
            "password": "MyPassword123!",
            "device_uuid": "android-device-001",
            "device_model": "Pixel 8",
            "android_version": "15",
            "app_version_code": 12,
        },
        format="json",
    )
    assert first.status_code == 200
    first_data = first.json()
    assert "access" in first_data
    assert "refresh" in first_data
    assert "offline_entitlement_token" in first_data

    # Second device while Device 1 is active must be rejected with 403 DEVICE_LIMIT_REACHED
    second = api_client.post(
        "/terbet-api/v1/auth/login/",
        {
            "username": "device_tester",
            "password": "MyPassword123!",
            "device_uuid": "android-device-002",
            "device_model": "Galaxy S24",
            "android_version": "14",
            "app_version_code": 12,
        },
        format="json",
    )
    assert second.status_code == 403
    second_data = second.json()
    assert second_data["code"] == "DEVICE_LIMIT_REACHED"
    assert "reset your bound device" in second_data["detail"].lower()

    # After admin unbinds Device 1, Device 2 succeeds
    UserDevice.objects.filter(user=user, device_uuid="android-device-001").update(
        is_active=False
    )
    retry = api_client.post(
        "/terbet-api/v1/auth/login/",
        {
            "username": "device_tester",
            "password": "MyPassword123!",
            "device_uuid": "android-device-002",
        },
        format="json",
    )
    assert retry.status_code == 200


@pytest.mark.django_db
def test_offline_grace_token_validates_and_rejects_tampering(make_subscriber):
    user, sub = make_subscriber("grace_user")
    token = issue_offline_grace_token(user, sub)

    claims = verify_offline_grace_token(token)
    assert claims["user_id"] == user.pk
    assert claims["status"] == "ACTIVE"
    assert claims["ai_daily_call_limit"] == sub.plan.ai_daily_call_limit
    assert claims["expires_at"] > int(timezone.now().timestamp())

    # Flip one character in the signature
    tampered = token[:-1] + ("A" if token[-1] != "A" else "B")
    with pytest.raises(InvalidEntitlementTokenError):
        verify_offline_grace_token(tampered)


@pytest.mark.django_db
def test_refresh_and_me_without_provisioning_key_header(api_client, make_subscriber, settings):
    settings.PROVISIONING_KEY = "terbet-prov-secret"
    make_subscriber("alpha_trader", password="Password1234!")

    # Subscribers can sign in directly from the mobile app without needing a hardcoded provisioning key
    login_resp = api_client.post(
        "/terbet-api/v1/auth/login/",
        {
            "email": "alpha_trader@terbet.test",
            "password": "Password1234!",
            "device_uuid": "dev-alpha-1",
        },
        format="json",
    )
    assert login_resp.status_code == 200
    tokens = login_resp.json()

    # Verify /auth/me/
    api_client.credentials(HTTP_AUTHORIZATION=f"Bearer {tokens['access']}")
    me_resp = api_client.get("/terbet-api/v1/auth/me/")
    assert me_resp.status_code == 200
    me_data = me_resp.json()
    assert me_data["username"] == "alpha_trader"
    assert me_data["subscription"]["status"] == "ACTIVE"
    assert me_data["remaining_daily_ai_quota"] == 100
    assert len(me_data["devices"]) == 1

    # Verify /auth/refresh/ rotates refresh token and re-issues offline token
    api_client.credentials()
    refresh_resp = api_client.post(
        "/terbet-api/v1/auth/refresh/",
        {"refresh": tokens["refresh"]},
        format="json",
    )
    assert refresh_resp.status_code == 200
    refreshed = refresh_resp.json()
    assert "access" in refreshed
    assert refreshed["refresh"] != tokens["refresh"]
    claims = verify_offline_grace_token(refreshed["offline_entitlement_token"])
    assert claims["status"] == "ACTIVE"


@pytest.mark.django_db
def test_staff_admin_can_login_without_subscription(api_client, settings):
    settings.PROVISIONING_KEY = "configured-prod-secret"
    User.objects.create_superuser(
        username="admin_tester",
        email="admin_tester@terbet.test",
        password="AdminStrongPassword123!",
    )

    resp = api_client.post(
        "/terbet-api/v1/auth/login/",
        {
            "username": "admin_tester",
            "password": "AdminStrongPassword123!",
            "device_uuid": "admin-pixel-01",
            "device_model": "Pixel 9",
        },
        format="json",
    )
    assert resp.status_code == 200
    body = resp.json()
    assert "access" in body
    assert "refresh" in body
    assert body["user"]["is_superuser"] is True
    assert body["user"]["subscription"]["status"] == "ACTIVE"
    claims = verify_offline_grace_token(body["offline_entitlement_token"])
    assert claims["status"] == "ACTIVE"


@pytest.mark.django_db
def test_register_creates_trial_binds_device_and_rejects_duplicates(api_client, pro_plan):
    resp = api_client.post(
        "/terbet-api/v1/auth/register/",
        {
            "username": "new_trader_01",
            "email": "NewTrader01@TerBet.Test",
            "password": "SafePassword2026!",
            "phone_number": "+2348012345678",
            "device_uuid": "reg-device-001",
            "device_model": "Samsung S24",
            "android_version": "15",
            "app_version_code": 1,
        },
        format="json",
    )
    assert resp.status_code == 201
    body = resp.json()
    assert "access" in body
    assert "refresh" in body
    assert body["user"]["username"] == "new_trader_01"
    assert body["user"]["email"] == "newtrader01@terbet.test"
    assert body["user"]["is_staff"] is False
    assert body["user"]["subscription"]["status"] == "ACTIVE"
    assert len(body["user"]["devices"]) == 1

    # Duplicate email rejected with 400 EMAIL_TAKEN
    dup_email = api_client.post(
        "/terbet-api/v1/auth/register/",
        {
            "username": "another_user",
            "email": "newtrader01@terbet.test",
            "password": "SafePassword2026!",
            "device_uuid": "reg-device-002",
        },
        format="json",
    )
    assert dup_email.status_code == 400
    assert dup_email.json()["code"] == "EMAIL_TAKEN"

