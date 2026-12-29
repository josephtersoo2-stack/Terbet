"""Worker bearer-token authentication using constant-time hmac.compare_digest."""

from __future__ import annotations

import hmac
from django.conf import settings
from rest_framework import authentication, exceptions, permissions


class WorkerPrincipal:
    """Lightweight authenticated principal representing a verified VPS worker."""

    is_authenticated = True
    is_staff = False
    is_superuser = False
    username = "terbet-vps-worker"


class IsWorkerPrincipal(permissions.BasePermission):
    """Ensure only requests authenticated via WorkerBearerTokenAuthentication may proceed."""

    message = "Worker bearer token authentication required."

    def has_permission(self, request, view) -> bool:
        return isinstance(request.user, WorkerPrincipal) and request.auth == "worker-bearer-token"


class WorkerBearerTokenAuthentication(authentication.BaseAuthentication):
    """Authenticates worker endpoints via Authorization: Bearer <TERBET_WORKER_API_TOKEN>.

    Fails closed when TERBET_WORKER_API_TOKEN is unset or empty.
    """

    keyword = "Bearer"

    def authenticate(self, request):
        expected = (getattr(settings, "TERBET_WORKER_API_TOKEN", "") or "").strip()
        if not expected:
            raise exceptions.AuthenticationFailed(
                "Worker API token is not configured on the server."
            )

        auth_header = request.META.get("HTTP_AUTHORIZATION", "")
        if not auth_header:
            raise exceptions.AuthenticationFailed("Missing Authorization header.")

        parts = auth_header.split(" ", 1)
        if len(parts) != 2 or parts[0] != self.keyword:
            raise exceptions.AuthenticationFailed("Authorization header must use Bearer scheme.")

        supplied = parts[1].strip()
        if not supplied or not hmac.compare_digest(supplied, expected):
            raise exceptions.AuthenticationFailed("Invalid worker bearer token.")

        return (WorkerPrincipal(), "worker-bearer-token")

    def authenticate_header(self, request) -> str:
        return self.keyword
