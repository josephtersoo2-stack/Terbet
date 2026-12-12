from datetime import timedelta
from decimal import Decimal

from django.contrib.auth import get_user_model
from django.core.cache import cache
from django.utils import timezone
import pytest
from rest_framework.test import APIClient

from api.models import SubscriptionPlan, UserSubscription

User = get_user_model()


@pytest.fixture(autouse=True)
def clear_django_cache():
    """Prevent LocMemCache throttle and OTA cache leakage across tests."""
    cache.clear()
    yield
    cache.clear()


@pytest.fixture
def api_client():
    return APIClient()


@pytest.fixture
def pro_plan(db):
    return SubscriptionPlan.objects.create(
        name="Pro Monthly",
        monthly_price_ngn=Decimal("15000.00"),
        max_devices=1,
        ai_daily_call_limit=100,
        daily_usd_cap_per_user=Decimal("0.5000"),
        is_active=True,
    )


@pytest.fixture
def make_subscriber(db, pro_plan):
    def _factory(
        username: str,
        password: str = "StrongPass123!",
        email: str | None = None,
        status: str = "ACTIVE",
        days_valid: int = 30,
        plan: SubscriptionPlan | None = None,
    ):
        user = User.objects.create_user(
            username=username,
            email=email or f"{username}@terbet.test",
            password=password,
        )
        now = timezone.now()
        sub = UserSubscription.objects.create(
            user=user,
            plan=plan or pro_plan,
            status=status,
            current_period_start=now,
            current_period_end=now + timedelta(days=days_valid),
        )
        return user, sub

    return _factory
