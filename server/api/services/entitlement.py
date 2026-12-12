import base64
from datetime import timedelta
import hashlib
import hmac
import json
from typing import Any

from django.conf import settings
from django.db import transaction
from django.utils import timezone

from api.models import UserDevice, UserSubscription

ENTITLED_STATUSES = ("ACTIVE", "GRACE_PERIOD")
OFFLINE_GRACE_HOURS = 24


class SeatCapExceededError(Exception):
    """Raised when activating a subscription would exceed MAX_SUBSCRIBER_SEATS."""

    code = "SEAT_CAP_EXCEEDED"


class DeviceLimitReachedError(Exception):
    """Raised when a user tries to bind more devices than their plan allows."""

    code = "DEVICE_LIMIT_REACHED"


class InvalidEntitlementTokenError(Exception):
    """Raised when an offline entitlement token has a bad signature or is expired."""

    code = "INVALID_ENTITLEMENT_TOKEN"


def active_seat_count(excluding_subscription_id: int | None = None) -> int:
    qs = UserSubscription.objects.filter(status__in=ENTITLED_STATUSES)
    if excluding_subscription_id is not None:
        qs = qs.exclude(pk=excluding_subscription_id)
    return qs.count()


def enforce_seat_cap(excluding_subscription_id: int | None = None) -> int:
    """Ensure active + grace seats stay strictly below MAX_SUBSCRIBER_SEATS."""
    max_seats = int(getattr(settings, "MAX_SUBSCRIBER_SEATS", 100))
    current = active_seat_count(excluding_subscription_id=excluding_subscription_id)
    if current >= max_seats:
        raise SeatCapExceededError(
            f"Maximum active subscriber seat capacity ({max_seats}) reached."
        )
    return current


@transaction.atomic
def activate_or_extend_subscription(
    subscription: UserSubscription,
    days: int = 30,
) -> UserSubscription:
    """Activate or extend a subscription by `days`, enforcing the 100-seat cap atomically."""
    if subscription.status not in ENTITLED_STATUSES:
        enforce_seat_cap(excluding_subscription_id=subscription.pk)

    now = timezone.now()
    base_end = (
        subscription.current_period_end
        if subscription.current_period_end and subscription.current_period_end > now
        else now
    )
    if subscription.status not in ENTITLED_STATUSES:
        subscription.current_period_start = now
    subscription.status = "ACTIVE"
    subscription.current_period_end = base_end + timedelta(days=days)
    subscription.save(
        update_fields=[
            "status",
            "current_period_start",
            "current_period_end",
            "updated_at",
        ]
    )
    return subscription


@transaction.atomic
def create_active_subscription(
    *,
    user,
    plan,
    days: int = 30,
    status: str = "ACTIVE",
) -> UserSubscription:
    """Create a new entitled subscription while enforcing the active seat cap."""
    if status in ENTITLED_STATUSES:
        enforce_seat_cap()
    now = timezone.now()
    return UserSubscription.objects.create(
        user=user,
        plan=plan,
        status=status,
        current_period_start=now,
        current_period_end=now + timedelta(days=days),
    )


def _b64url_encode(raw: bytes) -> str:
    return base64.urlsafe_b64encode(raw).rstrip(b"=").decode("ascii")


def _b64url_decode(encoded: str) -> bytes:
    padding = "=" * (-len(encoded) % 4)
    return base64.urlsafe_b64decode(encoded + padding)


def _signing_secret_bytes() -> bytes:
    secret = getattr(settings, "ENTITLEMENT_SIGNING_SECRET", None) or settings.SECRET_KEY
    return str(secret).encode("utf-8")


def issue_offline_grace_token(user, subscription: UserSubscription | None) -> str:
    """Generate an HMAC-SHA256 signed compact token valid for 24h offline grace."""
    now = timezone.now()
    expires_at = now + timedelta(hours=OFFLINE_GRACE_HOURS)
    if subscription is not None:
        sub_status = subscription.status
        ai_limit = subscription.plan.ai_daily_call_limit
    elif getattr(user, "is_staff", False) or getattr(user, "is_superuser", False):
        sub_status = "ACTIVE"
        ai_limit = 500
    else:
        sub_status = "EXPIRED"
        ai_limit = 0
    payload = {
        "user_id": user.pk,
        "status": sub_status,
        "issued_at": int(now.timestamp()),
        "expires_at": int(expires_at.timestamp()),
        "ai_daily_call_limit": ai_limit,
    }
    payload_bytes = json.dumps(
        payload,
        sort_keys=True,
        separators=(",", ":"),
    ).encode("utf-8")
    payload_b64 = _b64url_encode(payload_bytes)
    signature = hmac.new(
        _signing_secret_bytes(),
        payload_b64.encode("ascii"),
        hashlib.sha256,
    ).digest()
    sig_b64 = _b64url_encode(signature)
    return f"{payload_b64}.{sig_b64}"


def verify_offline_grace_token(token: str) -> dict[str, Any]:
    """Verify signature and expiration of an offline grace token."""
    if not token or "." not in token:
        raise InvalidEntitlementTokenError("Malformed entitlement token.")
    parts = token.split(".")
    if len(parts) != 2:
        raise InvalidEntitlementTokenError("Malformed entitlement token.")

    payload_b64, sig_b64 = parts
    expected_sig = hmac.new(
        _signing_secret_bytes(),
        payload_b64.encode("ascii"),
        hashlib.sha256,
    ).digest()
    expected_sig_b64 = _b64url_encode(expected_sig)
    if not hmac.compare_digest(expected_sig_b64, sig_b64):
        raise InvalidEntitlementTokenError("Invalid entitlement token signature.")

    try:
        payload_bytes = _b64url_decode(payload_b64)
        payload = json.loads(payload_bytes.decode("utf-8"))
    except Exception as exc:
        raise InvalidEntitlementTokenError("Unable to decode entitlement token.") from exc

    expires_at = payload.get("expires_at")
    if not isinstance(expires_at, int) or expires_at < int(timezone.now().timestamp()):
        raise InvalidEntitlementTokenError("Offline entitlement token has expired.")

    return payload


@transaction.atomic
def bind_or_verify_device(
    user,
    device_uuid: str,
    meta: dict[str, Any] | None = None,
    subscription: UserSubscription | None = None,
) -> UserDevice:
    """Bind or update a device while strictly enforcing subscription.plan.max_devices."""
    meta = meta or {}
    sub = subscription or getattr(user, "subscription", None)
    is_admin = bool(getattr(user, "is_staff", False) or getattr(user, "is_superuser", False))
    if sub is not None:
        max_devices = max(sub.plan.max_devices, 5) if is_admin else sub.plan.max_devices
    else:
        max_devices = 5 if is_admin else 1

    existing = UserDevice.objects.filter(user=user, device_uuid=device_uuid).first()
    if existing is not None:
        if not existing.is_active:
            active_count = UserDevice.objects.filter(user=user, is_active=True).count()
            if active_count >= max_devices:
                raise DeviceLimitReachedError(
                    "Contact admin to reset your bound device."
                )
            existing.is_active = True

        existing.device_model = str(meta.get("device_model", existing.device_model))[:128]
        existing.android_version = str(
            meta.get("android_version", existing.android_version)
        )[:32]
        if "app_version_code" in meta and meta["app_version_code"] is not None:
            existing.app_version_code = max(1, int(meta["app_version_code"]))
        existing.save(
            update_fields=[
                "is_active",
                "device_model",
                "android_version",
                "app_version_code",
                "last_active_at",
            ]
        )
        return existing

    active_count = UserDevice.objects.filter(user=user, is_active=True).count()
    if active_count >= max_devices:
        raise DeviceLimitReachedError("Contact admin to reset your bound device.")

    return UserDevice.objects.create(
        user=user,
        device_uuid=device_uuid,
        device_model=str(meta.get("device_model", ""))[:128],
        android_version=str(meta.get("android_version", ""))[:32],
        app_version_code=max(1, int(meta.get("app_version_code") or 1)),
        is_active=True,
    )
