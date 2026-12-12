from dataclasses import dataclass
from datetime import datetime, time
from decimal import Decimal
import logging
from typing import Any

from django.core.cache import cache
from django.db import transaction
from django.db.models import Sum
from django.utils import timezone

from api.models import AiDecisionLog, UserProfile

logger = logging.getLogger(__name__)

STAFF_DEFAULT_DAILY_CALL_LIMIT = 500
STAFF_DEFAULT_DAILY_USD_CAP = Decimal("5.0000")
FALLBACK_DAILY_CALL_LIMIT = 100
FALLBACK_DAILY_USD_CAP = Decimal("0.5000")
QUOTA_CACHE_TTL_SECONDS = 300


@dataclass(frozen=True)
class QuotaStatus:
    plan_name: str
    daily_call_limit: int
    calls_used_today: int
    calls_remaining_today: int
    daily_usd_cap: Decimal
    usd_spent_today: Decimal
    usd_remaining_today: Decimal
    reset_date: str
    cache_backend_healthy: bool = True

    def to_dict(self) -> dict[str, Any]:
        return {
            "plan_name": self.plan_name,
            "daily_call_limit": self.daily_call_limit,
            "calls_used_today": self.calls_used_today,
            "calls_remaining_today": self.calls_remaining_today,
            "daily_usd_cap_usd": f"{self.daily_usd_cap:.4f}",
            "usd_spent_today_usd": f"{self.usd_spent_today:.6f}",
            "usd_remaining_today_usd": f"{self.usd_remaining_today:.6f}",
            "reset_date": self.reset_date,
            "cache_backend_healthy": self.cache_backend_healthy,
        }


class QuotaExceededError(Exception):
    """Raised when a subscriber exceeds either their daily AI call cap or daily USD cap."""

    status_code = 429

    def __init__(self, code: str, detail: str, quota_status: QuotaStatus):
        super().__init__(detail)
        self.code = code
        self.detail = detail
        self.quota_status = quota_status


def _cache_key(user_id: int, date_iso: str) -> str:
    return f"terbet:ai_quota:{user_id}:{date_iso}"


def _resolve_plan_limits(user) -> tuple[str, int, Decimal]:
    subscription = getattr(user, "subscription", None)
    if subscription is not None and getattr(subscription, "plan", None) is not None:
        plan = subscription.plan
        return (
            plan.name,
            int(plan.ai_daily_call_limit),
            Decimal(plan.daily_usd_cap_per_user),
        )
    if getattr(user, "is_staff", False) or getattr(user, "is_superuser", False):
        return (
            "Staff",
            STAFF_DEFAULT_DAILY_CALL_LIMIT,
            STAFF_DEFAULT_DAILY_USD_CAP,
        )
    return ("Default", FALLBACK_DAILY_CALL_LIMIT, FALLBACK_DAILY_USD_CAP)


def _today_start_dt():
    today = timezone.localdate()
    naive_start = datetime.combine(today, time.min)
    return today, timezone.make_aware(naive_start, timezone.get_current_timezone())


def _safe_cache_set(key: str, value: dict[str, Any]) -> bool:
    try:
        cache.set(key, value, timeout=QUOTA_CACHE_TTL_SECONDS)
        return True
    except Exception:
        logger.debug("Redis/cache unavailable during AI quota write; using MySQL fallback.")
        return False


def _safe_cache_get(key: str) -> tuple[Any, bool]:
    try:
        return cache.get(key), True
    except Exception:
        logger.debug("Redis/cache unavailable during AI quota read; using MySQL fallback.")
        return None, False


def get_quota_status(user) -> QuotaStatus:
    """
    Compute today's authoritative AI call & USD spend quota for a user.

    MySQL (`UserProfile` + `AiDecisionLog`) is always authoritative so degraded Redis
    on cPanel shared hosting never causes HTTP 500 errors or quota bypasses.
    """
    plan_name, daily_call_limit, daily_usd_cap = _resolve_plan_limits(user)
    today, day_start = _today_start_dt()
    today_iso = today.isoformat()

    profile, _ = UserProfile.objects.get_or_create(user=user)
    if profile.ai_calls_reset_date != today:
        calls_used = 0
    else:
        calls_used = int(profile.ai_calls_used_today or 0)

    usd_agg = AiDecisionLog.objects.filter(
        user=user,
        created_at__gte=day_start,
    ).aggregate(total=Sum("estimated_cost_usd"))
    usd_spent = Decimal(usd_agg["total"] or Decimal("0.000000"))

    # Best-effort Redis check / write (never fatal if Redis is down on cPanel)
    cache_key = _cache_key(user.pk, today_iso)
    cached_val, cache_ok = _safe_cache_get(cache_key)
    if cache_ok and isinstance(cached_val, dict):
        # Take max between DB and cache to guard against race conditions across workers
        calls_used = max(calls_used, int(cached_val.get("calls", 0) or 0))
        try:
            usd_spent = max(
                usd_spent,
                Decimal(str(cached_val.get("usd", "0.000000"))),
            )
        except Exception:
            pass
    elif cache_ok:
        cache_ok = _safe_cache_set(
            cache_key,
            {"calls": calls_used, "usd": f"{usd_spent:.6f}"},
        )

    calls_remaining = max(0, daily_call_limit - calls_used)
    usd_remaining = max(Decimal("0.000000"), daily_usd_cap - usd_spent)

    return QuotaStatus(
        plan_name=plan_name,
        daily_call_limit=daily_call_limit,
        calls_used_today=calls_used,
        calls_remaining_today=calls_remaining,
        daily_usd_cap=daily_usd_cap,
        usd_spent_today=usd_spent,
        usd_remaining_today=usd_remaining,
        reset_date=today_iso,
        cache_backend_healthy=cache_ok,
    )


def enforce_quota(user) -> QuotaStatus:
    """Verify the user has remaining daily call and USD budget; raise QuotaExceededError (429) if not."""
    status = get_quota_status(user)
    if status.calls_used_today >= status.daily_call_limit:
        raise QuotaExceededError(
            code="AI_DAILY_CALL_LIMIT_EXCEEDED",
            detail=(
                f"Daily AI call limit reached ({status.calls_used_today}/{status.daily_call_limit} calls). "
                "Quota resets at 00:00 WAT."
            ),
            quota_status=status,
        )
    if status.usd_spent_today >= status.daily_usd_cap:
        raise QuotaExceededError(
            code="AI_DAILY_USD_CAP_EXCEEDED",
            detail=(
                f"Daily AI spend cap reached (${status.usd_spent_today:.4f}/${status.daily_usd_cap:.4f} USD). "
                "Quota resets at 00:00 WAT."
            ),
            quota_status=status,
        )
    return status


def record_quota_usage(user, estimated_cost_usd: Decimal = Decimal("0.000000")) -> QuotaStatus:
    """
    Atomically increment `UserProfile.ai_calls_used_today` in MySQL and refresh best-effort Redis cache.
    Should be called after `AiDecisionLog` has been persisted for the request.
    """
    today, day_start = _today_start_dt()
    today_iso = today.isoformat()

    with transaction.atomic():
        profile, _ = UserProfile.objects.select_for_update().get_or_create(user=user)
        if profile.ai_calls_reset_date != today:
            profile.ai_calls_used_today = 1
            profile.ai_calls_reset_date = today
        else:
            profile.ai_calls_used_today = int(profile.ai_calls_used_today or 0) + 1
        profile.save(update_fields=["ai_calls_used_today", "ai_calls_reset_date", "updated_at"])
        new_calls = profile.ai_calls_used_today

    usd_agg = AiDecisionLog.objects.filter(
        user=user,
        created_at__gte=day_start,
    ).aggregate(total=Sum("estimated_cost_usd"))
    new_usd = Decimal(usd_agg["total"] or Decimal("0.000000"))
    if new_usd < estimated_cost_usd:
        new_usd = estimated_cost_usd

    cache_ok = _safe_cache_set(
        _cache_key(user.pk, today_iso),
        {"calls": new_calls, "usd": f"{new_usd:.6f}"},
    )

    plan_name, daily_call_limit, daily_usd_cap = _resolve_plan_limits(user)
    return QuotaStatus(
        plan_name=plan_name,
        daily_call_limit=daily_call_limit,
        calls_used_today=new_calls,
        calls_remaining_today=max(0, daily_call_limit - new_calls),
        daily_usd_cap=daily_usd_cap,
        usd_spent_today=new_usd,
        usd_remaining_today=max(Decimal("0.000000"), daily_usd_cap - new_usd),
        reset_date=today_iso,
        cache_backend_healthy=cache_ok,
    )
