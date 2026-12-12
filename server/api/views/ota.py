from django.core.cache import cache
from drf_spectacular.utils import OpenApiParameter, extend_schema
from rest_framework import status
from rest_framework.exceptions import ValidationError
from rest_framework.permissions import AllowAny, IsAuthenticated
from rest_framework.response import Response
from rest_framework.views import APIView

from api.models import (
    APP_CLIENT_CONFIG_CACHE_KEY,
    OTA_SELECTOR_CACHE_KEY,
    AppClientConfig,
    AppRelease,
    OtaSelector,
)
from api.permissions import IsActiveSubscriber
from api.serializers import (
    AppReleaseResponseSerializer,
    OtaSelectorResponseSerializer,
)

OTA_CACHE_TTL_SECONDS = 300
APP_CONFIG_CACHE_TTL_SECONDS = 30


def _get_cached_active_selector() -> dict | None:
    cached = cache.get(OTA_SELECTOR_CACHE_KEY)
    if cached is not None:
        return None if cached.get("_empty") else cached

    selector = OtaSelector.objects.filter(is_active=True).order_by("-updated_at").first()
    if selector is None:
        cache.set(OTA_SELECTOR_CACHE_KEY, {"_empty": True}, timeout=OTA_CACHE_TTL_SECONDS)
        return None

    data = {
        "config_version": selector.config_version,
        "min_app_version_code": selector.min_app_version_code,
        "payload_json": selector.payload_json,
        "sha256": selector.sha256,
    }
    cache.set(OTA_SELECTOR_CACHE_KEY, data, timeout=OTA_CACHE_TTL_SECONDS)
    return data


class LatestOtaSelectorView(APIView):
    permission_classes = [IsActiveSubscriber]

    @extend_schema(
        summary="Fetch latest active OTA DOM selector bundle (Redis-cached 5 min TTL)",
        parameters=[
            OpenApiParameter(
                name="current_version",
                type=str,
                required=False,
                description="Client's currently cached OTA config_version (e.g. v2.4).",
            ),
        ],
        responses={200: OtaSelectorResponseSerializer},
    )
    def get(self, request):
        active = _get_cached_active_selector()
        if active is None:
            return Response(
                {"has_update": False, "config_version": None},
                status=status.HTTP_200_OK,
            )

        etag = f'"{active["sha256"]}"'
        if_none_match = request.headers.get("If-None-Match", "").strip()
        if if_none_match and if_none_match in (etag, active["sha256"]):
            resp = Response(status=status.HTTP_304_NOT_MODIFIED)
            resp["ETag"] = etag
            return resp

        current_version = request.query_params.get("current_version", "").strip()
        if current_version and current_version == active["config_version"]:
            resp = Response(
                {
                    "has_update": False,
                    "config_version": active["config_version"],
                },
                status=status.HTTP_200_OK,
            )
            resp["ETag"] = etag
            return resp

        resp = Response(
            {
                "has_update": True,
                "config_version": active["config_version"],
                "min_app_version_code": active["min_app_version_code"],
                "payload_json": active["payload_json"],
                "sha256": active["sha256"],
            },
            status=status.HTTP_200_OK,
        )
        resp["ETag"] = etag
        return resp


class AppVersionCheckView(APIView):
    permission_classes = [IsAuthenticated]

    @extend_schema(
        summary="Check for a newer active TerBet Android APK release",
        parameters=[
            OpenApiParameter(
                name="current_code",
                type=int,
                required=False,
                description="Installed Android versionCode (default 0).",
            ),
        ],
        responses={200: AppReleaseResponseSerializer},
    )
    def get(self, request):
        raw_code = request.query_params.get("current_code", "0")
        try:
            current_code = max(0, int(raw_code))
        except ValueError:
            raise ValidationError(
                {"current_code": "Query parameter 'current_code' must be an integer."}
            )

        latest = AppRelease.objects.filter(is_active=True).order_by("-version_code").first()
        if latest is None or latest.version_code <= current_code:
            return Response({"has_update": False}, status=status.HTTP_200_OK)

        return Response(
            {
                "has_update": True,
                "version_code": latest.version_code,
                "version_name": latest.version_name,
                "apk_download_url": latest.apk_download_url,
                "apk_sha256": latest.apk_sha256,
                "is_mandatory": latest.is_mandatory,
                "changelog": latest.changelog,
            },
            status=status.HTTP_200_OK,
        )


def serialize_app_client_config(cfg: AppClientConfig) -> dict:
    return {
        "show_homepage_on_app": bool(cfg.show_homepage_on_app),
        "homepage_headline": cfg.homepage_headline,
        "homepage_announcement": cfg.homepage_announcement,
        "updated_at": cfg.updated_at.isoformat() if cfg.updated_at else None,
    }


class AppClientConfigView(APIView):
    """Public remote UI configuration endpoint for the TerBet Android app."""

    permission_classes = [AllowAny]
    authentication_classes = []

    @extend_schema(
        summary="Fetch remote Android app client UI flags (e.g. show/hide homepage)",
        responses={200: dict},
    )
    def get(self, request):
        cached = cache.get(APP_CLIENT_CONFIG_CACHE_KEY)
        if isinstance(cached, dict):
            return Response(cached, status=status.HTTP_200_OK)

        cfg = AppClientConfig.get_solo()
        payload = serialize_app_client_config(cfg)
        cache.set(APP_CLIENT_CONFIG_CACHE_KEY, payload, timeout=APP_CONFIG_CACHE_TTL_SECONDS)
        return Response(payload, status=status.HTTP_200_OK)

