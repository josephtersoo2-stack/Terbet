from collections import defaultdict
import csv
from datetime import datetime, timedelta
from decimal import Decimal
import logging

from django.conf import settings
from django.contrib.auth import authenticate, get_user_model
from django.db.models import Sum
from django.http import StreamingHttpResponse
from django.shortcuts import get_object_or_404
from django.utils import timezone
from drf_spectacular.utils import OpenApiParameter, extend_schema
from rest_framework import status
from rest_framework.permissions import AllowAny, IsAdminUser
from rest_framework.response import Response
from rest_framework.views import APIView
from rest_framework_simplejwt.token_blacklist.models import (
    BlacklistedToken,
    OutstandingToken,
)
from rest_framework_simplejwt.tokens import RefreshToken

from api.models import (
    AiDecisionLog,
    AiPromptConfig,
    AppClientConfig,
    BotLiveSession,
    CloudBetLedger,
    CloudStrategy,
    CloudTarget,
    CloudTargetSplit,
    RemoteCommandLog,
    UserDevice,
    UserOrchestratorConfig,
    UserPrivateFile,
    UserProfile,
)
from api.realtime.publisher import get_realtime_publisher
from api.serializers import (
    AdminLoginRequestSerializer,
    AdminLoginResponseSerializer,
    BotLiveSessionSerializer,
    CloudBetLedgerSyncSerializer,
    CloudStrategySyncSerializer,
    CloudTargetSplitSyncSerializer,
    CloudTargetSyncSerializer,
    RemoteCommandLogSerializer,
    RemoteCommandRequestSerializer,
    SubscriptionSummarySerializer,
    UserDeviceSerializer,
    UserOrchestratorConfigSerializer,
    UserPrivateFileSerializer,
)
from api.services.entitlement import active_seat_count
from api.views.auth import _build_user_me_payload
from api.views.ota import serialize_app_client_config
from terbet_agent.provider_factory import (
    DEFAULT_TOKENROUTER_BASE_URL,
    ProviderConfigurationError,
    fetch_live_provider_models,
    get_active_prompt_config,
    parse_model_spec,
)

logger = logging.getLogger(__name__)
User = get_user_model()

STALE_HEARTBEAT_SECONDS = 90
CSV_FORMULA_PREFIXES = ("=", "+", "-", "@", "\t", "\r")


def _safe_csv_cell(value: str) -> str:
    text = "" if value is None else str(value)
    if text and text[0] in CSV_FORMULA_PREFIXES:
        return f"'{text}"
    return text


class _EchoBuffer:
    def write(self, value: str) -> str:
        return value


class AdminLoginView(APIView):
    """Staff-only JWT login for the React + Vite Admin Dashboard."""

    permission_classes = [AllowAny]
    authentication_classes = []

    @extend_schema(
        summary="Staff-only JWT login for the React Admin Dashboard",
        request=AdminLoginRequestSerializer,
        responses={200: AdminLoginResponseSerializer},
    )
    def post(self, request):
        serializer = AdminLoginRequestSerializer(data=request.data)
        serializer.is_valid(raise_exception=True)
        data = serializer.validated_data

        resolved_username = data["username"]
        raw_email = data["email"]
        if not resolved_username and raw_email:
            matched = User.objects.filter(email__iexact=raw_email).first()
            resolved_username = matched.username if matched else ""
        elif "@" in resolved_username and not User.objects.filter(username=resolved_username).exists():
            matched = User.objects.filter(email__iexact=resolved_username).first()
            if matched:
                resolved_username = matched.username

        user = authenticate(
            request=request,
            username=resolved_username,
            password=data["password"],
        )
        if user is None or not user.is_active:
            return Response(
                {
                    "code": "INVALID_CREDENTIALS",
                    "detail": "Invalid username/email or password.",
                },
                status=status.HTTP_401_UNAUTHORIZED,
            )

        if not (user.is_staff or user.is_superuser):
            return Response(
                {
                    "code": "ADMIN_REQUIRED",
                    "detail": "Staff privileges are required to access the Admin Console.",
                },
                status=status.HTTP_403_FORBIDDEN,
            )

        refresh_token = RefreshToken.for_user(user)
        user.last_login = timezone.now()
        user.save(update_fields=["last_login"])

        return Response(
            {
                "access": str(refresh_token.access_token),
                "refresh": str(refresh_token),
                "user": _build_user_me_payload(user),
            },
            status=status.HTTP_200_OK,
        )


class AdminFleetListView(APIView):
    """Returns all live subscriber device sessions for initial React dashboard load."""

    permission_classes = [IsAdminUser]

    @extend_schema(
        summary="List all live subscriber fleet sessions with seat utilization summary",
        responses={200: dict},
    )
    def get(self, request):
        sessions = list(
            BotLiveSession.objects.select_related(
                "user",
                "user__subscription",
                "user__subscription__plan",
                "device",
            ).order_by("-last_heartbeat_at")
        )
        now = timezone.now()
        stale_cutoff = now - timedelta(seconds=STALE_HEARTBEAT_SECONDS)

        serialized = []
        counts = {
            "RUNNING": 0,
            "ONLINE_IDLE": 0,
            "PAUSED": 0,
            "DESYNC_HOLD": 0,
            "ERROR": 0,
            "OFFLINE": 0,
        }
        total_profit = Decimal("0.00")

        for session in sessions:
            row = BotLiveSessionSerializer(session).data
            is_stale = session.last_heartbeat_at < stale_cutoff
            effective_status = (
                "OFFLINE"
                if is_stale and session.status in ("RUNNING", "ONLINE_IDLE")
                else session.status
            )
            row["is_stale"] = is_stale
            row["effective_status"] = effective_status
            serialized.append(row)
            counts[effective_status] = counts.get(effective_status, 0) + 1
            total_profit += session.session_profit

        max_seats = int(getattr(settings, "MAX_SUBSCRIBER_SEATS", 100))
        return Response(
            {
                "summary": {
                    "total_sessions": len(serialized),
                    "running": counts["RUNNING"],
                    "online_idle": counts["ONLINE_IDLE"],
                    "paused": counts["PAUSED"],
                    "desync_hold": counts["DESYNC_HOLD"],
                    "error": counts["ERROR"],
                    "offline": counts["OFFLINE"],
                    "active_seats": active_seat_count(),
                    "max_seats": max_seats,
                    "fleet_session_profit": f"{total_profit:.2f}",
                },
                "sessions": serialized,
                "server_time": now.isoformat(),
            },
            status=status.HTTP_200_OK,
        )


class AdminUserDetailView(APIView):
    """Returns a subscriber's targets/splits, strategies, recent ledger, private files, and live state."""

    permission_classes = [IsAdminUser]

    @extend_schema(
        summary="Inspect subscriber details, live sessions, targets/splits, strategies, recent ledger, and private files",
        responses={200: dict},
    )
    def get(self, request, user_id: int):
        target_user = get_object_or_404(User, pk=user_id)
        profile, _ = UserProfile.objects.get_or_create(user=target_user)
        subscription = getattr(target_user, "subscription", None)
        devices = target_user.devices.all().order_by("-last_active_at")
        live_sessions = BotLiveSession.objects.filter(user=target_user).select_related(
            "user", "user__subscription", "user__subscription__plan", "device"
        )
        targets = CloudTarget.objects.filter(user=target_user).order_by("-updated_at")[:20]
        splits = CloudTargetSplit.objects.filter(user=target_user).order_by("-updated_at")[:50]
        strategies = CloudStrategy.objects.filter(
            user=target_user, is_deleted=False
        ).order_by("-updated_at")[:50]
        recent_ledger = CloudBetLedger.objects.filter(user=target_user).order_by("-timestamp")[:50]
        private_files = UserPrivateFile.objects.filter(user=target_user).order_by("-created_at")[:50]
        recent_commands = RemoteCommandLog.objects.filter(
            target_device__user=target_user
        ).select_related("issued_by", "target_device").order_by("-created_at")[:20]
        orchestrator_cfg = UserOrchestratorConfig.get_for_user(target_user)

        return Response(
            {
                "user": {
                    "id": target_user.pk,
                    "username": target_user.username,
                    "email": target_user.email or "",
                    "phone_number": profile.phone_number,
                    "is_active": target_user.is_active,
                    "date_joined": target_user.date_joined.isoformat(),
                    "last_login": (
                        target_user.last_login.isoformat() if target_user.last_login else None
                    ),
                },
                "subscription": (
                    SubscriptionSummarySerializer(subscription).data if subscription else None
                ),
                "orchestrator_config": UserOrchestratorConfigSerializer(orchestrator_cfg).data,
                "devices": UserDeviceSerializer(devices, many=True).data,
                "live_sessions": BotLiveSessionSerializer(live_sessions, many=True).data,
                "targets": CloudTargetSyncSerializer(targets, many=True).data,
                "target_splits": CloudTargetSplitSyncSerializer(splits, many=True).data,
                "strategies": CloudStrategySyncSerializer(strategies, many=True).data,
                "recent_ledger": CloudBetLedgerSyncSerializer(recent_ledger, many=True).data,
                "private_files": UserPrivateFileSerializer(private_files, many=True).data,
                "recent_commands": RemoteCommandLogSerializer(recent_commands, many=True).data,
            },
            status=status.HTTP_200_OK,
        )


class AdminDeviceCommandView(APIView):
    """Logs RemoteCommandLog and publishes 2-way remote control commands to device:<uuid>:commands."""

    permission_classes = [IsAdminUser]

    @extend_schema(
        summary="Issue a 2-way remote command to a subscriber device (with FORCE_LOGOUT token revocation)",
        request=RemoteCommandRequestSerializer,
        responses={201: dict},
    )
    def post(self, request, device_uuid: str):
        serializer = RemoteCommandRequestSerializer(data=request.data)
        serializer.is_valid(raise_exception=True)
        command = serializer.validated_data["command"]
        payload_json = serializer.validated_data.get("payload_json", {})

        device = (
            UserDevice.objects.select_related("user")
            .filter(device_uuid=device_uuid, is_active=True)
            .first()
            or UserDevice.objects.select_related("user")
            .filter(device_uuid=device_uuid)
            .order_by("-last_active_at")
            .first()
        )
        if device is None:
            return Response(
                {"code": "DEVICE_NOT_FOUND", "detail": f"Device '{device_uuid}' not found."},
                status=status.HTTP_404_NOT_FOUND,
            )

        log_entry = RemoteCommandLog.objects.create(
            issued_by=request.user,
            target_device=device,
            command=command,
            payload_json=payload_json,
        )

        tokens_blacklisted = 0
        if command == "FORCE_LOGOUT":
            outstanding = OutstandingToken.objects.filter(user=device.user)
            for token in outstanding:
                _, created = BlacklistedToken.objects.get_or_create(token=token)
                if created:
                    tokens_blacklisted += 1

        session = BotLiveSession.objects.filter(device=device).first()
        if session is not None:
            if command == "FORCE_LOGOUT":
                session.status = "OFFLINE"
                session.last_event_text = f"FORCE_LOGOUT by {request.user.username}"
                session.save(update_fields=["status", "last_event_text", "last_heartbeat_at"])
            elif command in ("REMOTE_PAUSE", "REMOTE_EMERGENCY_STOP", "FORCE_FLEET_PAUSE"):
                session.status = "PAUSED"
                session.last_event_text = f"{command} by {request.user.username}"
                session.save(update_fields=["status", "last_event_text", "last_heartbeat_at"])
            elif command in ("PAUSE_SINGLE_TAB", "RESET_TAB_STEP"):
                target_tab = str(payload_json.get("tab_id") or payload_json.get("provider_id") or "tab")
                session.last_event_text = f"{command} ({target_tab}) by {request.user.username}"[:255]
                session.save(update_fields=["last_event_text", "last_heartbeat_at"])

        now_iso = timezone.now().isoformat()
        publisher = get_realtime_publisher()
        try:
            publisher.publish(
                f"device:{device.device_uuid}:commands",
                command,
                {
                    "command_id": str(log_entry.id),
                    "command": command,
                    "payload": payload_json,
                    "issued_by": request.user.username,
                    "timestamp": now_iso,
                },
            )
            if session is not None:
                fleet_data = BotLiveSessionSerializer(session).data
                publisher.publish(
                    "admin:fleet",
                    "STATE_EVENT",
                    {
                        **fleet_data,
                        "live_balance": str(session.live_balance),
                        "session_profit": str(session.session_profit),
                        "fleet_pnl": str(session.fleet_pnl),
                        "fleet_stop_loss_remaining": str(session.fleet_stop_loss_remaining),
                        "arbitration_mode": session.arbitration_mode,
                        "tab_summaries": session.tab_summaries_json,
                        "event_type": command,
                        "message": session.last_event_text,
                        "timestamp": now_iso,
                    },
                )
        except Exception:
            logger.exception("Failed publishing remote command %s to %s", command, device_uuid)

        return Response(
            {
                **RemoteCommandLogSerializer(log_entry).data,
                "tokens_blacklisted": tokens_blacklisted,
            },
            status=status.HTTP_201_CREATED,
        )


class AdminAnalyticsOverviewView(APIView):
    """Returns platform-wide & per-provider P&L, seat count, win rate, drawdown, and monthly heatmap."""

    permission_classes = [IsAdminUser]

    @extend_schema(
        summary="Aggregated platform-wide and per-provider analytics overview",
        parameters=[
            OpenApiParameter(
                name="execution_mode",
                type=str,
                required=False,
                description="Filter by REAL, PAPER, or ALL (default ALL).",
            ),
            OpenApiParameter(
                name="days",
                type=int,
                required=False,
                description="Rolling window in days (default 30, max 365).",
            ),
        ],
        responses={200: dict},
    )
    def get(self, request):
        mode = (request.query_params.get("execution_mode") or "ALL").upper()
        try:
            days = max(1, min(365, int(request.query_params.get("days", "30"))))
        except ValueError:
            days = 30

        now = timezone.now()
        since_dt = now - timedelta(days=days)
        since_ms = int(since_dt.timestamp() * 1000)

        qs = CloudBetLedger.objects.filter(timestamp__gte=since_ms).order_by("timestamp")
        if mode in ("REAL", "PAPER"):
            qs = qs.filter(execution_mode=mode)

        total_bets = 0
        wins = 0
        losses = 0
        total_staked = Decimal("0.00")
        net_pnl = Decimal("0.00")

        running_equity = Decimal("0.00")
        peak_equity = Decimal("0.00")
        max_drawdown = Decimal("0.00")

        provider_stats: dict[str, dict] = defaultdict(
            lambda: {
                "bets": 0,
                "wins": 0,
                "total_staked": Decimal("0.00"),
                "net_pnl": Decimal("0.00"),
            }
        )
        daily_stats: dict[str, dict] = defaultdict(
            lambda: {"bets": 0, "wins": 0, "net_pnl": Decimal("0.00")}
        )

        local_tz = timezone.get_current_timezone()
        for row in qs.values(
            "provider_id", "result", "stake", "pnl", "timestamp"
        ).iterator(chunk_size=1000):
            total_bets += 1
            is_win = row["result"] == "WIN"
            if is_win:
                wins += 1
            else:
                losses += 1

            stake = row["stake"] or Decimal("0.00")
            pnl = row["pnl"] or Decimal("0.00")
            total_staked += stake
            net_pnl += pnl

            running_equity += pnl
            if running_equity > peak_equity:
                peak_equity = running_equity
            drawdown = peak_equity - running_equity
            if drawdown > max_drawdown:
                max_drawdown = drawdown

            p = provider_stats[row["provider_id"]]
            p["bets"] += 1
            if is_win:
                p["wins"] += 1
            p["total_staked"] += stake
            p["net_pnl"] += pnl

            day_str = datetime.fromtimestamp(
                row["timestamp"] / 1000.0, tz=local_tz
            ).strftime("%Y-%m-%d")
            d = daily_stats[day_str]
            d["bets"] += 1
            if is_win:
                d["wins"] += 1
            d["net_pnl"] += pnl

        win_rate = round((wins / total_bets) * 100, 2) if total_bets else 0.0
        roi_pct = (
            round(float((net_pnl / total_staked) * Decimal("100")), 2)
            if total_staked > 0
            else 0.0
        )

        by_provider = []
        for provider_id, stats in sorted(
            provider_stats.items(), key=lambda kv: kv[1]["net_pnl"], reverse=True
        ):
            p_win_rate = round((stats["wins"] / stats["bets"]) * 100, 2) if stats["bets"] else 0.0
            p_roi = (
                round(float((stats["net_pnl"] / stats["total_staked"]) * Decimal("100")), 2)
                if stats["total_staked"] > 0
                else 0.0
            )
            by_provider.append(
                {
                    "provider_id": provider_id,
                    "bets": stats["bets"],
                    "wins": stats["wins"],
                    "win_rate_pct": p_win_rate,
                    "total_staked": f"{stats['total_staked']:.2f}",
                    "net_pnl": f"{stats['net_pnl']:.2f}",
                    "roi_pct": p_roi,
                }
            )

        daily_pnl = []
        cumulative = Decimal("0.00")
        for day_str in sorted(daily_stats.keys()):
            d = daily_stats[day_str]
            cumulative += d["net_pnl"]
            daily_pnl.append(
                {
                    "date": day_str,
                    "bets": d["bets"],
                    "wins": d["wins"],
                    "net_pnl": float(d["net_pnl"]),
                    "cumulative_pnl": float(cumulative),
                }
            )

        today = timezone.localdate()
        monthly_heatmap = []
        for offset in range(34, -1, -1):
            day = today - timedelta(days=offset)
            day_key = day.isoformat()
            d = daily_stats.get(day_key)
            if not d or d["bets"] == 0:
                cell_status = "NONE"
                day_pnl = 0.0
                day_bets = 0
            else:
                day_pnl = float(d["net_pnl"])
                day_bets = d["bets"]
                if d["net_pnl"] > 0:
                    cell_status = "HIT"
                elif d["net_pnl"] < 0:
                    cell_status = "MISS"
                else:
                    cell_status = "FLAT"
            monthly_heatmap.append(
                {
                    "date": day_key,
                    "bets": day_bets,
                    "net_pnl": day_pnl,
                    "status": cell_status,
                }
            )

        max_seats = int(getattr(settings, "MAX_SUBSCRIBER_SEATS", 100))
        return Response(
            {
                "window_days": days,
                "execution_mode": mode,
                "active_seats": active_seat_count(),
                "max_seats": max_seats,
                "total_bets": total_bets,
                "wins": wins,
                "losses": losses,
                "win_rate_pct": win_rate,
                "total_staked": f"{total_staked:.2f}",
                "net_pnl": f"{net_pnl:.2f}",
                "roi_pct": roi_pct,
                "max_drawdown": f"{max_drawdown:.2f}",
                "by_provider": by_provider,
                "daily_pnl": daily_pnl,
                "monthly_heatmap": monthly_heatmap,
            },
            status=status.HTTP_200_OK,
        )


class AdminAnalyticsCsvExportView(APIView):
    """Streams filtered CloudBetLedger rows as text/csv for staff audits."""

    permission_classes = [IsAdminUser]

    @extend_schema(
        summary="Stream filtered CloudBetLedger rows as text/csv",
        parameters=[
            OpenApiParameter(name="execution_mode", type=str, required=False),
            OpenApiParameter(name="provider_id", type=str, required=False),
            OpenApiParameter(name="user_id", type=int, required=False),
            OpenApiParameter(name="days", type=int, required=False),
        ],
        responses={200: bytes},
    )
    def get(self, request):
        qs = CloudBetLedger.objects.select_related("user").order_by("-timestamp")

        mode = (request.query_params.get("execution_mode") or "").upper()
        if mode in ("REAL", "PAPER"):
            qs = qs.filter(execution_mode=mode)

        provider_id = (request.query_params.get("provider_id") or "").strip()
        if provider_id:
            qs = qs.filter(provider_id=provider_id)

        raw_user_id = (request.query_params.get("user_id") or "").strip()
        if raw_user_id.isdigit():
            qs = qs.filter(user_id=int(raw_user_id))

        raw_days = (request.query_params.get("days") or "").strip()
        if raw_days.isdigit():
            days = max(1, min(365, int(raw_days)))
            since_ms = int((timezone.now() - timedelta(days=days)).timestamp() * 1000)
            qs = qs.filter(timestamp__gte=since_ms)

        def row_generator():
            writer = csv.writer(_EchoBuffer())
            yield writer.writerow(
                [
                    "id",
                    "username",
                    "timestamp",
                    "execution_mode",
                    "provider_id",
                    "game_id",
                    "strategy_name",
                    "stake",
                    "target_odds",
                    "crash_multiplier",
                    "result",
                    "pnl",
                    "balance_after",
                    "martingale_step",
                ]
            )
            for item in qs.iterator(chunk_size=500):
                yield writer.writerow(
                    [
                        _safe_csv_cell(item.id),
                        _safe_csv_cell(item.user.username),
                        item.timestamp,
                        item.execution_mode,
                        _safe_csv_cell(item.provider_id),
                        _safe_csv_cell(item.game_id),
                        _safe_csv_cell(item.strategy_name),
                        f"{item.stake:.2f}",
                        f"{item.target_odds:.2f}",
                        f"{item.crash_multiplier:.2f}",
                        item.result,
                        f"{item.pnl:.2f}",
                        f"{item.balance_after:.2f}",
                        item.martingale_step,
                    ]
                )

        response = StreamingHttpResponse(row_generator(), content_type="text/csv")
        response["Content-Disposition"] = 'attachment; filename="terbet_ledger_export.csv"'
        response["X-Content-Type-Options"] = "nosniff"
        return response


class AdminRealtimeHealthView(APIView):
    """Staff-only live diagnostic check for Ably config, HMAC signing, and token exchange."""

    permission_classes = [IsAdminUser]

    @extend_schema(
        summary="Test configured Ably API key and server-to-Ably token exchange",
        responses={200: dict},
    )
    def get(self, request):
        driver = (getattr(settings, "REALTIME_DRIVER", "noop") or "noop").strip().lower()
        raw_key = (getattr(settings, "ABLY_API_KEY", "") or "").strip()
        key_configured = bool(raw_key and ":" in raw_key)
        key_name = raw_key.split(":", 1)[0] if key_configured else ""

        publisher = get_realtime_publisher()
        probe = publisher.verify_connection(
            client_id=f"admin-health:{request.user.pk}",
            capability={
                "admin:fleet": ["subscribe", "presence"],
                "device:*:commands": ["publish"],
            },
        )
        return Response(
            {
                "driver": driver,
                "key_configured": key_configured,
                "key_name": key_name,
                "server_time_ms": int(timezone.now().timestamp() * 1000),
                "server_time_iso": timezone.now().isoformat(),
                "ably_exchange_ok": bool(probe.get("ok")),
                "ably_status_code": probe.get("status_code"),
                "granted_capability": probe.get("granted_capability", ""),
                "error": probe.get("error"),
            },
            status=status.HTTP_200_OK,
        )


REQUIRED_MODEL_SLOTS = (
    "fast_decision_primary",
    "fast_decision_fallback",
    "vision_navigator_primary",
    "vision_navigator_fallback",
    "planner_primary",
    "planner_fallback",
)
OPTIONAL_MODEL_SLOTS = (
    "fast_decision_free_fallback",
    "vision_navigator_free_fallback",
    "planner_free_fallback",
)
PROMPT_TEXT_FIELDS = (
    "planner_system_prompt",
    "decision_system_prompt",
    "vision_system_prompt",
)


def _serialize_admin_ai_config(cfg: AiPromptConfig) -> dict:
    today_start = timezone.now().replace(hour=0, minute=0, second=0, microsecond=0)
    today_qs = AiDecisionLog.objects.filter(created_at__gte=today_start)
    calls_today = today_qs.count()
    blocked_today = today_qs.filter(was_blocked_by_risk_policy=True).count()
    spend_agg = today_qs.aggregate(total=Sum("estimated_cost_usd"))
    spend_today = spend_agg.get("total") or Decimal("0.000000")

    return {
        "id": cfg.pk,
        "name": cfg.name,
        "is_active": cfg.is_active,
        "prefer_free_models": bool(cfg.prefer_free_models),
        "fast_decision_primary": cfg.fast_decision_primary,
        "fast_decision_fallback": cfg.fast_decision_fallback,
        "fast_decision_free_fallback": cfg.fast_decision_free_fallback,
        "vision_navigator_primary": cfg.vision_navigator_primary,
        "vision_navigator_fallback": cfg.vision_navigator_fallback,
        "vision_navigator_free_fallback": cfg.vision_navigator_free_fallback,
        "planner_primary": cfg.planner_primary,
        "planner_fallback": cfg.planner_fallback,
        "planner_free_fallback": cfg.planner_free_fallback,
        "planner_system_prompt": cfg.planner_system_prompt,
        "decision_system_prompt": cfg.decision_system_prompt,
        "vision_system_prompt": cfg.vision_system_prompt,
        "min_dwell_rounds_before_switch": cfg.min_dwell_rounds_before_switch,
        "max_wallet_risk_percent": cfg.max_wallet_risk_percent,
        "updated_at": cfg.updated_at.isoformat() if cfg.updated_at else None,
        "providers": {
            "google": {
                "configured": bool((getattr(settings, "GOOGLE_API_KEY", "") or "").strip()),
                "env_var": "GOOGLE_API_KEY",
            },
            "openrouter": {
                "configured": bool((getattr(settings, "OPENROUTER_API_KEY", "") or "").strip()),
                "env_var": "OPENROUTER_API_KEY",
            },
            "tokenrouter": {
                "configured": bool((getattr(settings, "TOKENROUTER_API_KEY", "") or "").strip()),
                "env_var": "TOKENROUTER_API_KEY",
                "base_url": (
                    getattr(settings, "TOKENROUTER_BASE_URL", "")
                    or DEFAULT_TOKENROUTER_BASE_URL
                ),
            },
        },
        "today_stats": {
            "calls_today": calls_today,
            "blocked_today": blocked_today,
            "estimated_cost_usd_today": f"{spend_today:.6f}",
        },
    }


def _validate_model_spec_field(raw_value, *, allow_blank: bool) -> str:
    if not isinstance(raw_value, str):
        raise ValueError("Model spec must be a string.")
    cleaned = raw_value.strip()
    if not cleaned:
        if allow_blank:
            return ""
        raise ValueError("This model slot cannot be blank.")
    if len(cleaned) > 128:
        raise ValueError("Model spec must be 128 characters or fewer.")
    parts = [part.strip() for part in cleaned.split(",") if part.strip()]
    if not parts:
        if allow_blank:
            return ""
        raise ValueError("This model slot cannot be blank.")
    for part in parts:
        try:
            parse_model_spec(part)
        except ProviderConfigurationError as exc:
            raise ValueError(str(exc)) from exc
    return ", ".join(parts)


class AdminAiConfigView(APIView):
    """Staff-only read & update endpoint for active AiPromptConfig routing, prompts, and guardrails."""

    permission_classes = [IsAdminUser]

    @extend_schema(
        summary="Get active AI Agent routing config, prompts, provider status, and today usage stats",
        responses={200: dict},
    )
    def get(self, request):
        cfg = get_active_prompt_config()
        return Response(_serialize_admin_ai_config(cfg), status=status.HTTP_200_OK)

    @extend_schema(
        summary="Update active AI Agent routing models, free-first mode, system prompts, and guardrails",
        request=dict,
        responses={200: dict},
    )
    def patch(self, request):
        if not isinstance(request.data, dict):
            return Response(
                {"code": "VALIDATION_ERROR", "detail": "Request body must be a JSON object."},
                status=status.HTTP_400_BAD_REQUEST,
            )

        cfg = get_active_prompt_config()
        errors: dict[str, str] = {}
        updated_fields: list[str] = []

        if "prefer_free_models" in request.data:
            raw_bool = request.data["prefer_free_models"]
            if not isinstance(raw_bool, bool):
                errors["prefer_free_models"] = "Must be a boolean."
            else:
                cfg.prefer_free_models = raw_bool
                updated_fields.append("prefer_free_models")

        if "name" in request.data:
            raw_name = request.data["name"]
            if not isinstance(raw_name, str) or not raw_name.strip() or len(raw_name.strip()) > 64:
                errors["name"] = "Name must be a non-empty string (max 64 characters)."
            else:
                cfg.name = raw_name.strip()
                updated_fields.append("name")

        for field_name in REQUIRED_MODEL_SLOTS:
            if field_name in request.data:
                try:
                    validated = _validate_model_spec_field(
                        request.data[field_name], allow_blank=False
                    )
                    setattr(cfg, field_name, validated)
                    updated_fields.append(field_name)
                except ValueError as exc:
                    errors[field_name] = str(exc)

        for field_name in OPTIONAL_MODEL_SLOTS:
            if field_name in request.data:
                try:
                    validated = _validate_model_spec_field(
                        request.data[field_name], allow_blank=True
                    )
                    setattr(cfg, field_name, validated)
                    updated_fields.append(field_name)
                except ValueError as exc:
                    errors[field_name] = str(exc)

        for field_name in PROMPT_TEXT_FIELDS:
            if field_name in request.data:
                raw_text = request.data[field_name]
                if not isinstance(raw_text, str) or not raw_text.strip():
                    errors[field_name] = "System prompt must be a non-empty string."
                elif len(raw_text) > 8000:
                    errors[field_name] = "System prompt must be 8000 characters or fewer."
                else:
                    setattr(cfg, field_name, raw_text.strip())
                    updated_fields.append(field_name)

        if "min_dwell_rounds_before_switch" in request.data:
            raw_dwell = request.data["min_dwell_rounds_before_switch"]
            if isinstance(raw_dwell, bool) or not isinstance(raw_dwell, int):
                errors["min_dwell_rounds_before_switch"] = "Must be an integer."
            elif raw_dwell < 0 or raw_dwell > 100:
                errors["min_dwell_rounds_before_switch"] = "Must be between 0 and 100."
            else:
                cfg.min_dwell_rounds_before_switch = raw_dwell
                updated_fields.append("min_dwell_rounds_before_switch")

        if "max_wallet_risk_percent" in request.data:
            raw_risk = request.data["max_wallet_risk_percent"]
            if isinstance(raw_risk, bool) or not isinstance(raw_risk, int):
                errors["max_wallet_risk_percent"] = "Must be an integer."
            elif raw_risk < 1 or raw_risk > 100:
                errors["max_wallet_risk_percent"] = "Must be between 1 and 100."
            else:
                cfg.max_wallet_risk_percent = raw_risk
                updated_fields.append("max_wallet_risk_percent")

        if errors:
            return Response(
                {
                    "code": "VALIDATION_ERROR",
                    "detail": "One or more AI configuration fields are invalid.",
                    "errors": errors,
                },
                status=status.HTTP_400_BAD_REQUEST,
            )

        if updated_fields:
            cfg.save(update_fields=[*updated_fields, "updated_at"])

        return Response(_serialize_admin_ai_config(cfg), status=status.HTTP_200_OK)


class AdminAiLiveModelsView(APIView):
    """Staff-only live model discovery directly from Google Gemini, OpenRouter, and TokenRouter."""

    permission_classes = [IsAdminUser]

    @extend_schema(
        summary="Pull live available models directly from Google Gemini, OpenRouter, and TokenRouter APIs",
        parameters=[
            OpenApiParameter(
                name="provider",
                type=str,
                required=False,
                description="Filter to all, google, openrouter, or tokenrouter (default all).",
            ),
            OpenApiParameter(
                name="refresh",
                type=bool,
                required=False,
                description="Bypass short cache and pull fresh catalogs directly from providers.",
            ),
        ],
        responses={200: dict},
    )
    def get(self, request):
        provider_filter = (request.query_params.get("provider") or "all").strip().lower()
        refresh_raw = (request.query_params.get("refresh") or "false").strip().lower()
        force_refresh = refresh_raw in ("1", "true", "yes")
        payload = fetch_live_provider_models(
            provider_filter=provider_filter,
            force_refresh=force_refresh,
        )
        return Response(payload, status=status.HTTP_200_OK)


class AdminAiDecisionLogsView(APIView):
    """Staff-only recent AI decision audit trail (tokens, USD cost, latency, risk blocks)."""

    permission_classes = [IsAdminUser]

    @extend_schema(
        summary="List recent AI decision logs for staff audit and cost monitoring",
        parameters=[
            OpenApiParameter(name="limit", type=int, required=False),
            OpenApiParameter(name="task_type", type=str, required=False),
            OpenApiParameter(name="blocked_only", type=bool, required=False),
        ],
        responses={200: dict},
    )
    def get(self, request):
        try:
            limit = max(1, min(100, int(request.query_params.get("limit", "50"))))
        except ValueError:
            limit = 50

        qs = AiDecisionLog.objects.select_related("user").order_by("-created_at")

        task_type = (request.query_params.get("task_type") or "").strip().upper()
        if task_type in ("PLAN", "DECIDE", "VISION", "CHAT"):
            qs = qs.filter(task_type=task_type)

        blocked_raw = (request.query_params.get("blocked_only") or "").strip().lower()
        if blocked_raw in ("1", "true", "yes"):
            qs = qs.filter(was_blocked_by_risk_policy=True)

        rows = []
        for item in qs[:limit]:
            rows.append(
                {
                    "id": str(item.id),
                    "username": item.user.username,
                    "task_type": item.task_type,
                    "model_used": item.model_used,
                    "was_blocked_by_risk_policy": item.was_blocked_by_risk_policy,
                    "risk_block_reason": item.risk_block_reason,
                    "prompt_tokens": item.prompt_tokens,
                    "completion_tokens": item.completion_tokens,
                    "estimated_cost_usd": f"{item.estimated_cost_usd:.6f}",
                    "latency_ms": item.latency_ms,
                    "created_at": item.created_at.isoformat(),
                }
            )

        return Response(
            {
                "count": len(rows),
                "logs": rows,
            },
            status=status.HTTP_200_OK,
        )


class AdminAppConfigView(APIView):
    """Staff-only read & update endpoint for Android app UI flags (show/hide homepage, copy)."""

    permission_classes = [IsAdminUser]

    @extend_schema(
        summary="Get remote Android app UI configuration (homepage visibility, headline, announcement)",
        responses={200: dict},
    )
    def get(self, request):
        cfg = AppClientConfig.get_solo()
        return Response(serialize_app_client_config(cfg), status=status.HTTP_200_OK)

    @extend_schema(
        summary="Update remote Android app UI configuration (show/hide homepage, headline, announcement)",
        request=dict,
        responses={200: dict},
    )
    def patch(self, request):
        if not isinstance(request.data, dict):
            return Response(
                {"code": "VALIDATION_ERROR", "detail": "Request body must be a JSON object."},
                status=status.HTTP_400_BAD_REQUEST,
            )

        cfg = AppClientConfig.get_solo()
        errors: dict[str, str] = {}
        updated_fields: list[str] = []

        if "show_homepage_on_app" in request.data:
            raw_flag = request.data["show_homepage_on_app"]
            if not isinstance(raw_flag, bool):
                errors["show_homepage_on_app"] = "Must be a boolean."
            else:
                cfg.show_homepage_on_app = raw_flag
                updated_fields.append("show_homepage_on_app")

        if "homepage_headline" in request.data:
            raw_headline = request.data["homepage_headline"]
            if not isinstance(raw_headline, str) or not raw_headline.strip():
                errors["homepage_headline"] = "Headline must be a non-empty string."
            elif len(raw_headline.strip()) > 120:
                errors["homepage_headline"] = "Headline must be 120 characters or fewer."
            else:
                cfg.homepage_headline = raw_headline.strip()
                updated_fields.append("homepage_headline")

        if "homepage_announcement" in request.data:
            raw_notice = request.data["homepage_announcement"]
            if not isinstance(raw_notice, str):
                errors["homepage_announcement"] = "Announcement must be a string."
            elif len(raw_notice.strip()) > 240:
                errors["homepage_announcement"] = "Announcement must be 240 characters or fewer."
            else:
                cfg.homepage_announcement = raw_notice.strip()
                updated_fields.append("homepage_announcement")

        if errors:
            return Response(
                {
                    "code": "VALIDATION_ERROR",
                    "detail": "One or more app configuration fields are invalid.",
                    "errors": errors,
                },
                status=status.HTTP_400_BAD_REQUEST,
            )

        if updated_fields:
            cfg.save(update_fields=[*updated_fields, "updated_at"])

        return Response(serialize_app_client_config(cfg), status=status.HTTP_200_OK)


