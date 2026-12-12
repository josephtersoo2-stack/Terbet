import hmac

from django.conf import settings
from rest_framework.permissions import BasePermission

from api.services.entitlement import active_seat_count


class HasValidProvisioningKey(BasePermission):
    """Validates X-Provisioning-Key header in constant time when configured."""

    message = "Invalid or missing provisioning key."

    def has_permission(self, request, view) -> bool:
        configured = getattr(settings, "PROVISIONING_KEY", "") or ""
        if not configured:
            return True
        provided = request.headers.get("X-Provisioning-Key", "")
        if not provided:
            return False
        return hmac.compare_digest(configured.encode("utf-8"), provided.encode("utf-8"))


class IsActiveSubscriber(BasePermission):
    """Allows access only to authenticated users with an entitled subscription (or staff)."""

    message = "An active TerBet subscription is required."

    def has_permission(self, request, view) -> bool:
        user = getattr(request, "user", None)
        if not user or not user.is_authenticated:
            return False
        if user.is_staff or user.is_superuser:
            return True
        subscription = getattr(user, "subscription", None)
        return bool(subscription and subscription.is_entitled)


class IsOwnerOrStaff(BasePermission):
    """Object-level permission allowing only the owning user or staff."""

    message = "You do not have permission to access this resource."

    def has_permission(self, request, view) -> bool:
        user = getattr(request, "user", None)
        return bool(user and user.is_authenticated)

    def has_object_permission(self, request, view, obj) -> bool:
        user = getattr(request, "user", None)
        if not user or not user.is_authenticated:
            return False
        if user.is_staff or user.is_superuser:
            return True
        owner_id = getattr(obj, "user_id", None)
        return owner_id is not None and owner_id == user.pk


class EnforceSeatCap(BasePermission):
    """Blocks seat-allocating requests when active seats reach MAX_SUBSCRIBER_SEATS."""

    message = "Maximum subscriber capacity reached."

    def has_permission(self, request, view) -> bool:
        max_seats = int(getattr(settings, "MAX_SUBSCRIBER_SEATS", 100))
        return active_seat_count() < max_seats
