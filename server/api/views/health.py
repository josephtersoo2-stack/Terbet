from django.core.cache import cache
from django.db import connection
from django.utils import timezone
from drf_spectacular.utils import extend_schema
from rest_framework import status
from rest_framework.permissions import AllowAny
from rest_framework.response import Response
from rest_framework.views import APIView

from api.serializers import HealthResponseSerializer


class HealthCheckView(APIView):
    permission_classes = [AllowAny]
    authentication_classes = []

    @extend_schema(
        summary="Health check (DB + Redis cache ping)",
        responses={200: HealthResponseSerializer},
    )
    def get(self, request):
        db_status = "ok"
        cache_status = "ok"
        http_status = status.HTTP_200_OK

        try:
            with connection.cursor() as cursor:
                cursor.execute("SELECT 1")
                cursor.fetchone()
        except Exception:
            db_status = "error"
            http_status = status.HTTP_503_SERVICE_UNAVAILABLE

        try:
            cache.set("terbet_health_ping", "ok", timeout=15)
            if cache.get("terbet_health_ping") != "ok":
                cache_status = "degraded"
        except Exception:
            cache_status = "degraded"

        overall = "ok" if db_status == "ok" else "error"
        payload = {
            "status": overall,
            "db": db_status,
            "cache": cache_status,
            "version": "1.0.0",
            "timestamp": timezone.now(),
        }
        return Response(payload, status=http_status)
