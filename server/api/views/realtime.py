import logging

from django.utils import timezone
from drf_spectacular.utils import extend_schema
from rest_framework import status
from rest_framework.permissions import IsAuthenticated
from rest_framework.response import Response
from rest_framework.views import APIView

from api.models import BotLiveSession, UserDevice
from api.permissions import IsActiveSubscriber
from api.realtime.publisher import get_realtime_publisher
from api.serializers import (
    BotLiveSessionSerializer,
    RealtimeEventRequestSerializer,
    RealtimeHeartbeatRequestSerializer,
    RealtimeTokenRequestSerializer,
)

logger = logging.getLogger(__name__)

EVENT_STATUS_MAP = {
    "SESSION_STARTED": "RUNNING",
    "TRIGGER_MET": "RUNNING",
    "TRIGGER_EXPIRED": "RUNNING",
    "BET_PLACED": "RUNNING",
    "BET_SETTLED": "RUNNING",
    "COLD_WAVE_PARKED": "RUNNING",
    "COLD_WAVE_RESUMED": "RUNNING",
    "SLICE_LOCKED": "RUNNING",
    "TAB_PAUSED": "RUNNING",
    "TAB_STEP_RESET": "RUNNING",
    "TARGET_HIT": "PAUSED",
    "STOP_LOSS_HIT": "PAUSED",
    "DESYNC_PAUSED": "DESYNC_HOLD",
    "DOM_BREAK": "ERROR",
    "EMERGENCY_STOP": "PAUSED",
}


def _sanitize_tab_summaries(raw_items) -> list[dict]:
    """Keep tab_summaries compact (summary metrics only, max 12 tabs, no round history)."""
    sanitized: list[dict] = []
    for item in (raw_items or [])[:12]:
        if not isinstance(item, dict):
            continue
        sanitized.append(
            {
                "tab_id": str(item.get("tab_id", ""))[:64],
                "provider_id": str(item.get("provider_id", ""))[:64],
                "game_id": str(item.get("game_id", ""))[:64],
                "tab_state": str(item.get("tab_state", "IDLE"))[:32],
                "martingale_step": int(item.get("martingale_step", 1) or 0),
                "max_steps": int(item.get("max_steps", 6) or 1),
                "current_stake": str(item.get("current_stake", "0.00")),
                "slice_pnl": str(item.get("slice_pnl", "0.00")),
                "slice_target": str(item.get("slice_target", "1700.00")),
                "cooloff_progress": str(item.get("cooloff_progress", ""))[:32],
                "live_balance": str(item.get("live_balance", "0.00")),
            }
        )
    return sanitized


def _safe_publish(channel: str, event_name: str, payload: dict) -> None:
    try:
        get_realtime_publisher().publish(channel, event_name, payload)
    except Exception:
        logger.exception("Realtime publish failed for channel=%s event=%s", channel, event_name)


class RealtimeTokenView(APIView):
    """Issues a scoped Ably TokenRequest JSON based on user role."""

    permission_classes = [IsAuthenticated]

    @extend_schema(
        summary="Issue a role-scoped Ably TokenRequest for real-time pub/sub",
        request=RealtimeTokenRequestSerializer,
        responses={200: dict},
    )
    def post(self, request):
        serializer = RealtimeTokenRequestSerializer(data=request.data or {})
        serializer.is_valid(raise_exception=True)
        requested_device_uuid = (serializer.validated_data.get("device_uuid") or "").strip()

        user = request.user
        if user.is_staff or user.is_superuser:
            client_id = f"admin:{user.pk}"
            capability = {
                "admin:fleet": ["subscribe", "presence"],
                "device:*:commands": ["publish"],
            }
        else:
            subscription = getattr(user, "subscription", None)
            if subscription is None or not subscription.is_entitled:
                return Response(
                    {
                        "code": "SUBSCRIPTION_REQUIRED",
                        "detail": "An active TerBet subscription is required for real-time relay.",
                    },
                    status=status.HTTP_403_FORBIDDEN,
                )

            device_qs = UserDevice.objects.filter(user=user, is_active=True)
            if requested_device_uuid:
                device = device_qs.filter(device_uuid=requested_device_uuid).first()
            else:
                device = device_qs.order_by("-last_active_at").first()

            if device is None:
                return Response(
                    {
                        "code": "DEVICE_NOT_BOUND",
                        "detail": "No active bound device found for this account.",
                    },
                    status=status.HTTP_403_FORBIDDEN,
                )

            client_id = f"user:{user.pk}:device:{device.device_uuid}"
            capability = {
                f"user:{user.pk}:events": ["publish", "subscribe"],
                f"device:{device.device_uuid}:commands": ["subscribe"],
                "admin:fleet": ["presence"],
            }

        publisher = get_realtime_publisher()
        if serializer.validated_data.get("exchange"):
            try:
                token_details = publisher.request_token_details(
                    client_id=client_id,
                    capability=capability,
                )
                return Response(token_details, status=status.HTTP_200_OK)
            except Exception:
                logger.exception(
                    "Server-side Ably token exchange failed for client_id=%s; falling back to TokenRequest",
                    client_id,
                )

        token_request = publisher.create_token_request(
            client_id=client_id,
            capability=capability,
        )
        return Response(token_request, status=status.HTTP_200_OK)


class RealtimeHeartbeatView(APIView):
    """Upserts BotLiveSession and broadcasts a compact 10s heartbeat to admin:fleet."""

    permission_classes = [IsActiveSubscriber]

    @extend_schema(
        summary="Upsert live device session state and broadcast HEARTBEAT to admin:fleet",
        request=RealtimeHeartbeatRequestSerializer,
        responses={200: BotLiveSessionSerializer},
    )
    def post(self, request):
        serializer = RealtimeHeartbeatRequestSerializer(data=request.data)
        serializer.is_valid(raise_exception=True)
        data = serializer.validated_data

        device = UserDevice.objects.filter(
            user=request.user,
            device_uuid=data["device_uuid"],
            is_active=True,
        ).first()
        if device is None:
            return Response(
                {
                    "code": "DEVICE_NOT_BOUND",
                    "detail": "Device is not bound to this account.",
                },
                status=status.HTTP_403_FORBIDDEN,
            )

        computed_status = data["status"]
        if data.get("is_running") is False and computed_status == "RUNNING":
            computed_status = "ONLINE_IDLE"

        last_event_text = data.get("last_event_text") or data.get("active_tab_title") or ""
        tab_summaries = _sanitize_tab_summaries(data.get("tab_summaries", []))

        session, _ = BotLiveSession.objects.update_or_create(
            device=device,
            defaults={
                "user": request.user,
                "status": computed_status,
                "provider_id": data["provider_id"],
                "game_id": data["game_id"],
                "strategy_name": data["strategy_name"],
                "execution_mode": data["execution_mode"],
                "current_step": data["current_step"],
                "max_steps": data["max_steps"],
                "live_balance": data["live_balance"],
                "session_profit": data["session_profit"],
                "open_tabs_count": data["open_tabs_count"],
                "arbitration_mode": data.get("arbitration_mode", "PARALLEL_PER_WALLET"),
                "fleet_pnl": data.get("fleet_pnl", data["session_profit"]),
                "fleet_stop_loss_remaining": data.get("fleet_stop_loss_remaining", "37000.00"),
                "tab_summaries_json": tab_summaries,
                "last_event_text": last_event_text[:255],
            },
        )

        serialized = BotLiveSessionSerializer(session).data
        _safe_publish(
            "admin:fleet",
            "HEARTBEAT",
            {
                **serialized,
                "live_balance": str(session.live_balance),
                "session_profit": str(session.session_profit),
                "fleet_pnl": str(session.fleet_pnl),
                "fleet_stop_loss_remaining": str(session.fleet_stop_loss_remaining),
                "arbitration_mode": session.arbitration_mode,
                "tab_summaries": session.tab_summaries_json,
                "active_tab_title": data.get("active_tab_title", ""),
                "is_running": session.status == "RUNNING",
                "timestamp": timezone.now().isoformat(),
            },
        )
        return Response(serialized, status=status.HTTP_200_OK)


class RealtimeEventView(APIView):
    """Publishes discrete state transitions to admin:fleet and user:<id>:events."""

    permission_classes = [IsActiveSubscriber]

    @extend_schema(
        summary="Publish discrete state transition event to admin:fleet and user:<id>:events",
        request=RealtimeEventRequestSerializer,
        responses={200: dict},
    )
    def post(self, request):
        serializer = RealtimeEventRequestSerializer(data=request.data)
        serializer.is_valid(raise_exception=True)
        data = serializer.validated_data

        device = UserDevice.objects.filter(
            user=request.user,
            device_uuid=data["device_uuid"],
            is_active=True,
        ).first()
        if device is None:
            return Response(
                {
                    "code": "DEVICE_NOT_BOUND",
                    "detail": "Device is not bound to this account.",
                },
                status=status.HTTP_403_FORBIDDEN,
            )

        event_type = data["event_type"]
        next_status = data.get("status") or EVENT_STATUS_MAP.get(event_type, "RUNNING")
        event_text = data.get("message") or event_type.replace("_", " ").title()

        session, _ = BotLiveSession.objects.get_or_create(
            device=device,
            defaults={"user": request.user, "status": next_status},
        )
        session.status = next_status
        session.last_event_text = event_text[:255]
        if data.get("provider_id"):
            session.provider_id = data["provider_id"]
        if data.get("game_id"):
            session.game_id = data["game_id"]
        if data.get("strategy_name"):
            session.strategy_name = data["strategy_name"]
        if data.get("execution_mode"):
            session.execution_mode = data["execution_mode"]
        if "live_balance" in data:
            session.live_balance = data["live_balance"]
        if "session_profit" in data:
            session.session_profit = data["session_profit"]
        if data.get("arbitration_mode"):
            session.arbitration_mode = data["arbitration_mode"]
        if "fleet_pnl" in data:
            session.fleet_pnl = data["fleet_pnl"]
        if "fleet_stop_loss_remaining" in data:
            session.fleet_stop_loss_remaining = data["fleet_stop_loss_remaining"]
        if "tab_summaries" in data:
            session.tab_summaries_json = _sanitize_tab_summaries(data["tab_summaries"])
        session.save()

        now_iso = timezone.now().isoformat()
        serialized = BotLiveSessionSerializer(session).data
        event_payload = {
            **serialized,
            "live_balance": str(session.live_balance),
            "session_profit": str(session.session_profit),
            "fleet_pnl": str(session.fleet_pnl),
            "fleet_stop_loss_remaining": str(session.fleet_stop_loss_remaining),
            "arbitration_mode": session.arbitration_mode,
            "tab_summaries": session.tab_summaries_json,
            "event_type": event_type,
            "message": event_text,
            "metadata": data.get("metadata", {}),
            "timestamp": now_iso,
        }
        _safe_publish("admin:fleet", "STATE_EVENT", event_payload)
        _safe_publish(f"user:{request.user.pk}:events", event_type, event_payload)

        return Response(
            {
                "published": True,
                "event_type": event_type,
                "status": session.status,
                "timestamp": now_iso,
            },
            status=status.HTTP_200_OK,
        )
