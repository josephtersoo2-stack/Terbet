"""Synchronous REST API views for the TerBet VPS worker fleet control plane."""

from __future__ import annotations

import csv
from datetime import timedelta
from decimal import Decimal
import logging
import time

from django.contrib.auth import get_user_model
from django.db import transaction
from django.db.models import Q
from django.http import FileResponse, Http404, StreamingHttpResponse
from django.urls import reverse
from django.utils import timezone
from rest_framework import status
from rest_framework.parsers import FormParser, MultiPartParser
from rest_framework.permissions import IsAdminUser, IsAuthenticated
from rest_framework.response import Response
from rest_framework.views import APIView

from api.models import CloudBetLedger
from api.realtime.publisher import get_realtime_publisher
from terbet_risk_core import build_schedule, max_ladder_exposure
from worker_fleet.auth import IsWorkerPrincipal, WorkerBearerTokenAuthentication
from worker_fleet.models import (
    ProviderRoundHistory,
    WorkerAccountState,
    WorkerCommand,
    WorkerEventSync,
    WorkerFleetPolicy,
    WorkerInstance,
    WorkerPolicyAuditLog,
    WorkerProviderPolicy,
    WorkerSnapshot,
    publish_fleet_event,
)
from worker_fleet.serializers import (
    DEFAULT_PROVIDER_GAMES,
    DashboardFleetPolicySerializer,
    DashboardProviderPolicySerializer,
    WorkerCommandAckSerializer,
    WorkerHeartbeatSerializer,
    WorkerOutboxBatchSerializer,
    WorkerSnapshotUploadSerializer,
    build_default_policy_payload,
)

logger = logging.getLogger(__name__)


def _resolve_ledger_user(worker: WorkerInstance, payload: dict):
    """Resolve owning user for synced CloudBetLedger rows."""
    user_model = get_user_model()
    if payload.get("user_id"):
        u = user_model.objects.filter(pk=payload["user_id"]).first()
        if u is not None:
            return u
    if payload.get("username"):
        u = user_model.objects.filter(username=payload["username"]).first()
        if u is not None:
            return u
    if worker.ledger_user_id:
        return worker.ledger_user
    return user_model.objects.filter(is_superuser=True).order_by("id").first() or (
        user_model.objects.filter(is_staff=True).order_by("id").first()
    )


def _route_outbox_event(worker: WorkerInstance, event_id: str, event_type: str, payload: dict) -> None:
    """Route validated outbox events to ProviderRoundHistory or CloudBetLedger."""
    if event_type == "round":
        ProviderRoundHistory.objects.get_or_create(
            provider=str(payload["provider"]),
            game=str(payload["game"]),
            round_id=str(payload["round_id"]),
            defaults={
                "crash_multiplier": Decimal(str(payload["crash_multiplier"])),
                "source_ts": str(payload.get("source_ts") or ""),
                "receive_ts": str(payload.get("receive_ts") or ""),
                "data_source": str(payload.get("data_source") or "ws"),
                "validity_status": str(payload.get("validity_status") or "VALID"),
            },
        )
        return

    if event_type == "bet_settled":
        mode = str(payload.get("execution_mode") or "PAPER").upper()[:8]
        # Route LIVE (or explicitly flagged) settled bets into existing CloudBetLedger
        if mode != "LIVE" and not payload.get("write_to_ledger"):
            return
        ledger_user = _resolve_ledger_user(worker, payload)
        if ledger_user is None:
            logger.warning(
                "Skipping CloudBetLedger write for event %s: no ledger_user configured",
                event_id,
            )
            return
        ledger_id = str(payload.get("idempotency_key") or event_id)[:64]
        CloudBetLedger.objects.get_or_create(
            id=ledger_id,
            defaults={
                "user": ledger_user,
                "tab_id": str(payload.get("tab_id") or f"{payload.get('provider','')}:{payload.get('game','')}")[:64],
                "provider_id": str(payload.get("provider") or payload.get("provider_id") or "")[:64],
                "game_id": str(payload.get("game") or payload.get("game_id") or "")[:64],
                "strategy_id": str(payload.get("strategy_id") or "vps-worker")[:64],
                "strategy_name": str(payload.get("strategy_name") or "VPS Worker")[:128],
                "target_split_id": payload.get("target_split_id"),
                "execution_mode": mode,
                "timestamp": int(payload.get("timestamp_ms") or int(time.time() * 1000)),
                "stake": Decimal(str(payload.get("stake_ngn") or payload.get("stake") or "0.00")),
                "target_odds": Decimal(str(payload.get("target_odds") or "1.50")),
                "crash_multiplier": Decimal(str(payload.get("crash_multiplier") or "0.00")),
                "result": str(payload.get("result") or "LOSS").upper()[:8],
                "pnl": Decimal(str(payload.get("pnl_ngn") or payload.get("pnl") or "0.00")),
                "balance_after": Decimal(
                    str(payload.get("post_balance_ngn") or payload.get("balance_after") or "0.00")
                ),
                "martingale_step": int(payload.get("step") or payload.get("martingale_step") or 1),
            },
        )
        return

    if event_type == "reconciliation_alert":
        publish_fleet_event(
            "RECONCILIATION_ALERT",
            {"worker_id": worker.worker_id, "event_id": event_id, **payload},
        )


class BaseWorkerAPIView(APIView):
    authentication_classes = [WorkerBearerTokenAuthentication]
    permission_classes = [IsWorkerPrincipal]
    throttle_classes = []


class WorkerConfigView(BaseWorkerAPIView):
    """GET /terbet-api/v1/worker/config/ — returns active policy, resolved schedule, and provider modes."""

    def get(self, request):
        policy = WorkerFleetPolicy.get_active()
        if policy is None:
            return Response(
                {"detail": "No active WorkerFleetPolicy configured."},
                status=status.HTTP_503_SERVICE_UNAVAILABLE,
            )

        risk_cfg = policy.to_risk_config()
        ceilings = policy.to_backend_ceilings()
        watchdog = policy.to_watchdog_config()
        cold_wave = policy.to_cold_wave_policy()
        effective = policy.resolve_effective()
        schedule = [str(s) for s in build_schedule(effective, enforce_single_bet_cap=True)]
        exposure_cap = str(max_ladder_exposure(effective, enforce_single_bet_cap=True))

        from worker_fleet.crypto import EncryptionKeyMissingError, SecretDecryptionError

        try:
            providers = [
                p.to_payload(include_proxy_secrets=True)
                for p in WorkerProviderPolicy.objects.all().order_by("provider")
            ]
        except (EncryptionKeyMissingError, SecretDecryptionError) as exc:
            return Response(
                {"detail": str(exc)},
                status=status.HTTP_500_INTERNAL_SERVER_ERROR,
            )

        return Response(
            {
                "config_version": policy.config_version,
                "policy_name": policy.name,
                "updated_at": policy.updated_at.isoformat(),
                "risk_config": risk_cfg.to_dict(),
                "backend_ceilings": ceilings.to_dict(),
                "effective_config": effective.to_dict(),
                "effective_schedule_ngn": schedule,
                "max_ladder_exposure_ngn": exposure_cap,
                "watchdog_config": watchdog.to_dict(),
                "cold_wave_policy": cold_wave.to_dict(),
                "providers": providers,
            }
        )


def _mark_account_stopped(acc: WorkerAccountState) -> None:
    """Clear stale browser_running/WS/panel flags so stopped providers render cleanly as Stopped."""
    changed = acc.state != "STOPPED"
    tel = dict(acc.tab_telemetry_json or {})
    games = [g for g in (acc.tab1_game, acc.tab2_game) if g]
    for g in set(list(tel.keys()) + games):
        existing = dict(tel.get(g) or {})
        if (
            existing.get("browser_running")
            or existing.get("game_open")
            or existing.get("panel_ready")
            or existing.get("panel_status") != "STOPPED"
            or existing.get("state") != "STOPPED"
            or existing.get("ws_connected")
        ):
            changed = True
        existing.update(
            {
                "game": g,
                "browser_running": False,
                "game_open": False,
                "ws_connected": False,
                "panel_ready": False,
                "panel_config_version": None,
                "auth_verified": False,
                "balance_verified": False,
                "panel_status": "STOPPED",
                "panel_detail": "Browser stopped.",
                "state": "STOPPED",
            }
        )
        tel[g] = existing
    if changed:
        acc.state = "STOPPED"
        acc.tab_telemetry_json = tel
        acc.save(update_fields=["state", "tab_telemetry_json", "updated_at"])


class WorkerHeartbeatView(BaseWorkerAPIView):
    """POST /terbet-api/v1/worker/heartbeat/ — atomically updates WorkerInstance and account states."""

    def post(self, request):
        serializer = WorkerHeartbeatSerializer(data=request.data)
        serializer.is_valid(raise_exception=True)
        data = serializer.validated_data
        now = timezone.now()

        with transaction.atomic():
            worker, _ = WorkerInstance.objects.update_or_create(
                worker_id=data["worker_id"],
                defaults={
                    "hostname": data["hostname"],
                    "git_commit": data["git_commit"],
                    "config_version": data["config_version"],
                    "status": data["status"],
                    "last_heartbeat_at": now,
                    "cpu_pct": data["cpu_pct"],
                    "ram_used_mb": data["ram_used_mb"],
                    "disk_used_pct": data["disk_used_pct"],
                    "uptime_sec": data["uptime_sec"],
                    "is_emergency_stopped": data["is_emergency_stopped"],
                },
            )

            reported_providers: set[str] = set()
            for acc in data.get("accounts", []):
                reported_providers.add(acc["provider"])
                WorkerAccountState.objects.update_or_create(
                    worker=worker,
                    provider=acc["provider"],
                    defaults={
                        "mode": acc["mode"],
                        "tab1_game": acc["tab1_game"],
                        "tab2_game": acc["tab2_game"],
                        "auth_ok": acc["auth_ok"],
                        "proxy_exit_ip": acc["proxy_exit_ip"],
                        "balance_ngn": acc["balance_ngn"],
                        "daily_pnl_ngn": acc["daily_pnl_ngn"],
                        "active_step": acc["active_step"],
                        "state": acc["state"],
                        "tab1_ws_age_sec": acc.get("tab1_ws_age_sec"),
                        "tab2_ws_age_sec": acc.get("tab2_ws_age_sec"),
                        "tab_telemetry_json": acc.get("tab_telemetry_json") or {},
                    },
                )

            # Reconcile stale DB account rows for providers no longer running in the worker
            stale_qs = WorkerAccountState.objects.filter(worker=worker)
            if reported_providers:
                stale_qs = stale_qs.exclude(provider__in=reported_providers)
            for stale_acc in stale_qs:
                _mark_account_stopped(stale_acc)

        policy = WorkerFleetPolicy.get_active()
        return Response(
            {
                "ok": True,
                "worker_id": worker.worker_id,
                "server_time": now.isoformat(),
                "active_config_version": policy.config_version if policy else None,
            }
        )


class WorkerOutboxBatchView(BaseWorkerAPIView):
    """POST /terbet-api/v1/worker/outbox/batch/ — idempotent batch ingestion."""

    def post(self, request):
        serializer = WorkerOutboxBatchSerializer(data=request.data)
        serializer.is_valid(raise_exception=True)
        data = serializer.validated_data

        worker, _ = WorkerInstance.objects.get_or_create(
            worker_id=data["worker_id"],
            defaults={"status": "ONLINE", "last_heartbeat_at": timezone.now()},
        )

        acked_ids: list[str] = []
        for item in data["events"]:
            event_id = item["event_id"]
            event_type = item["event_type"]
            payload = item["payload"]
            with transaction.atomic():
                _, created = WorkerEventSync.objects.get_or_create(
                    event_id=event_id,
                    defaults={
                        "worker": worker,
                        "event_type": event_type,
                        "payload_json": payload,
                    },
                )
                if created:
                    _route_outbox_event(worker, event_id, event_type, payload)
            acked_ids.append(event_id)

        return Response({"acked_event_ids": acked_ids})


class WorkerCommandAckView(BaseWorkerAPIView):
    """POST /terbet-api/v1/worker/commands/ack/ — records command execution result and latency."""

    def post(self, request):
        serializer = WorkerCommandAckSerializer(data=request.data)
        serializer.is_valid(raise_exception=True)
        data = serializer.validated_data

        cmd = WorkerCommand.objects.select_related("worker").filter(
            command_id=data["command_id"],
            worker__worker_id=data["worker_id"],
        ).first()
        if cmd is None:
            return Response(
                {"detail": "Command not found for worker."},
                status=status.HTTP_404_NOT_FOUND,
            )

        now = timezone.now()
        round_trip_ms = data.get("round_trip_ms")
        if round_trip_ms is None and cmd.issued_at is not None:
            round_trip_ms = max(0, int((now - cmd.issued_at).total_seconds() * 1000))

        cmd.status = data["status"]
        cmd.acked_at = now
        cmd.ack_payload_json = data["ack_payload"]
        cmd.round_trip_ms = round_trip_ms
        cmd.save(update_fields=["status", "acked_at", "ack_payload_json", "round_trip_ms"])

        if cmd.command_type == "STOP_PROVIDER" and cmd.status == "ACKED":
            stopped_pid = str(
                (cmd.ack_payload_json or {}).get("provider")
                or (cmd.payload_json or {}).get("provider")
                or ""
            ).strip().lower()
            if stopped_pid:
                acc = WorkerAccountState.objects.filter(worker=cmd.worker, provider=stopped_pid).first()
                if acc is not None:
                    _mark_account_stopped(acc)

        return Response(
            {
                "ok": True,
                "command_id": str(cmd.command_id),
                "status": cmd.status,
                "round_trip_ms": cmd.round_trip_ms,
            }
        )


class WorkerSnapshotUploadView(BaseWorkerAPIView):
    """POST /terbet-api/v1/worker/snapshots/ — authenticated multipart JPEG upload."""

    parser_classes = [MultiPartParser, FormParser]

    def post(self, request):
        serializer = WorkerSnapshotUploadSerializer(data=request.data)
        serializer.is_valid(raise_exception=True)
        data = serializer.validated_data

        worker, _ = WorkerInstance.objects.get_or_create(
            worker_id=data["worker_id"],
            defaults={"status": "ONLINE", "last_heartbeat_at": timezone.now()},
        )
        snapshot = WorkerSnapshot.objects.create(
            worker=worker,
            provider=data["provider"],
            game=data["game"],
            trigger_reason=data["trigger_reason"],
            image=data["image"],
        )
        image_path = reverse("worker-snapshot-image", kwargs={"snapshot_id": snapshot.pk})
        image_url = request.build_absolute_uri(image_path)
        return Response(
            {
                "id": snapshot.pk,
                "worker_id": worker.worker_id,
                "provider": snapshot.provider,
                "game": snapshot.game,
                "trigger_reason": snapshot.trigger_reason,
                "url": image_url,
                "captured_at": snapshot.captured_at.isoformat(),
            },
            status=status.HTTP_201_CREATED,
        )


class WorkerSnapshotImageView(APIView):
    """Staff-only authenticated preview endpoint for diagnostic JPEG snapshots."""

    permission_classes = [IsAdminUser]

    def get(self, request, snapshot_id: int):
        snapshot = WorkerSnapshot.objects.filter(pk=snapshot_id).first()
        if snapshot is None or not snapshot.image:
            raise Http404("Snapshot not found.")
        return FileResponse(snapshot.image.open("rb"), content_type="image/jpeg")


class WorkerPendingCommandsView(BaseWorkerAPIView):
    """GET /terbet-api/v1/worker/commands/pending/ — REST fallback queue complementing Ably push."""

    def get(self, request):
        worker_id = (request.query_params.get("worker_id") or "").strip()
        if not worker_id:
            return Response({"commands": []})
        now = timezone.now()
        cmds = (
            WorkerCommand.objects.select_related("worker")
            .filter(worker__worker_id=worker_id, status="PENDING")
            .filter(Q(expires_at__isnull=True) | Q(expires_at__gt=now))
            .order_by("issued_at")[:25]
        )
        return Response(
            {
                "commands": [
                    {
                        "command_id": str(c.command_id),
                        "worker_id": c.worker.worker_id,
                        "command_type": c.command_type,
                        "payload": c.payload_json,
                        "issued_at": c.issued_at.isoformat() if c.issued_at else None,
                        "expires_at": c.expires_at.isoformat() if c.expires_at else None,
                    }
                    for c in cmds
                ]
            }
        )


def _serialize_command(cmd: WorkerCommand) -> dict:
    return {
        "command_id": str(cmd.command_id),
        "worker_id": cmd.worker.worker_id,
        "command_type": cmd.command_type,
        "payload_json": cmd.payload_json,
        "status": cmd.status,
        "issued_by": cmd.issued_by,
        "issued_at": cmd.issued_at.isoformat() if cmd.issued_at else None,
        "expires_at": cmd.expires_at.isoformat() if cmd.expires_at else None,
        "acked_at": cmd.acked_at.isoformat() if cmd.acked_at else None,
        "ack_payload_json": cmd.ack_payload_json,
        "round_trip_ms": cmd.round_trip_ms,
    }


class DashboardWorkerOverviewView(APIView):
    """GET /terbet-api/v1/worker/dashboard/overview/ — staff-only React VPS Fleet hydration."""

    permission_classes = [IsAdminUser]

    def get(self, request):
        now = timezone.now()
        policy = WorkerFleetPolicy.get_active()
        offline_threshold_sec = policy.worker_offline_threshold_sec if policy else 45

        policy_payload = None
        if policy is not None:
            effective = policy.resolve_effective()
            schedule = [str(s) for s in build_schedule(effective, enforce_single_bet_cap=True)]
            exposure_cap = str(max_ladder_exposure(effective, enforce_single_bet_cap=True))
            policy_payload = {
                "name": policy.name,
                "config_version": policy.config_version,
                "updated_at": policy.updated_at.isoformat(),
                "effective_fleet_daily_stop_loss": str(effective.fleet_daily_stop_loss),
                "effective_fleet_daily_profit_target": str(effective.fleet_daily_profit_target),
                "effective_per_provider_profit_lock": str(effective.per_provider_profit_lock),
                "effective_account_daily_stop_loss": str(effective.account_daily_stop_loss),
                "effective_max_steps": effective.max_steps,
                "effective_schedule_ngn": schedule,
                "max_ladder_exposure_ngn": exposure_cap,
                "worker_offline_threshold_sec": offline_threshold_sec,
                "ws_stale_threshold_sec": policy.ws_stale_threshold_sec,
                "providers": [p.to_payload() for p in WorkerProviderPolicy.objects.all().order_by("provider")],
            }

        workers_payload = []
        accounts_payload = []
        fleet_daily_pnl = Decimal("0.00")
        fleet_loss_used = Decimal("0.00")

        for worker in WorkerInstance.objects.prefetch_related("accounts").all():
            hb_age_sec = (
                max(0.0, (now - worker.last_heartbeat_at).total_seconds())
                if worker.last_heartbeat_at is not None
                else None
            )
            is_online = (hb_age_sec is not None) and (hb_age_sec <= offline_threshold_sec)
            computed_status = "OFFLINE" if not is_online else worker.status
            workers_payload.append(
                {
                    "worker_id": worker.worker_id,
                    "hostname": worker.hostname,
                    "git_commit": worker.git_commit,
                    "config_version": worker.config_version,
                    "status": worker.status,
                    "computed_status": computed_status,
                    "is_online": is_online,
                    "heartbeat_age_sec": round(hb_age_sec, 2) if hb_age_sec is not None else None,
                    "last_heartbeat_at": worker.last_heartbeat_at.isoformat() if worker.last_heartbeat_at else None,
                    "cpu_pct": str(worker.cpu_pct),
                    "ram_used_mb": worker.ram_used_mb,
                    "disk_used_pct": str(worker.disk_used_pct),
                    "uptime_sec": worker.uptime_sec,
                    "is_emergency_stopped": worker.is_emergency_stopped,
                }
            )
            for acc in worker.accounts.all():
                fleet_daily_pnl += acc.daily_pnl_ngn
                if acc.daily_pnl_ngn < Decimal("0.00"):
                    fleet_loss_used += -acc.daily_pnl_ngn
                accounts_payload.append(
                    {
                        "worker_id": worker.worker_id,
                        "provider": acc.provider,
                        "mode": acc.mode,
                        "tab1_game": acc.tab1_game,
                        "tab2_game": acc.tab2_game,
                        "auth_ok": acc.auth_ok,
                        "proxy_exit_ip": acc.proxy_exit_ip,
                        "balance_ngn": str(acc.balance_ngn),
                        "daily_pnl_ngn": str(acc.daily_pnl_ngn),
                        "active_step": acc.active_step,
                        "state": acc.state,
                        "tab1_ws_age_sec": str(acc.tab1_ws_age_sec) if acc.tab1_ws_age_sec is not None else None,
                        "tab2_ws_age_sec": str(acc.tab2_ws_age_sec) if acc.tab2_ws_age_sec is not None else None,
                        "tab_telemetry_json": acc.tab_telemetry_json or {},
                        "updated_at": acc.updated_at.isoformat(),
                    }
                )

        recent_commands = [
            _serialize_command(c)
            for c in WorkerCommand.objects.select_related("worker").all()[:30]
        ]

        recent_snapshots = []
        for snap in WorkerSnapshot.objects.select_related("worker").all()[:24]:
            img_path = reverse("worker-dashboard-snapshot-image", kwargs={"snapshot_id": snap.pk})
            recent_snapshots.append(
                {
                    "id": snap.pk,
                    "worker_id": snap.worker.worker_id,
                    "provider": snap.provider,
                    "game": snap.game,
                    "trigger_reason": snap.trigger_reason,
                    "image_url": img_path,
                    "captured_at": snap.captured_at.isoformat(),
                }
            )

        return Response(
            {
                "server_time": now.isoformat(),
                "policy": policy_payload,
                "fleet_summary": {
                    "fleet_daily_pnl_ngn": str(fleet_daily_pnl),
                    "exposure_used_ngn": str(fleet_loss_used),
                },
                "workers": workers_payload,
                "accounts": accounts_payload,
                "commands": recent_commands,
                "snapshots": recent_snapshots,
            }
        )


ALLOWED_DASHBOARD_COMMANDS = frozenset(
    {
        "PING_WORKER",
        "PAUSE_SINGLE_TAB",
        "PAUSE_ACCOUNT",
        "RESET_TAB_STEP",
        "FORCE_FLEET_PAUSE",
        "EMERGENCY_STOP",
        "CAPTURE_SNAPSHOT",
        "SET_MODE",
        "RESUME",
        "CONFIG_UPDATED",
        "START_LOGIN_SESSION",
        "STOP_LOGIN_SESSION",
        "LAUNCH_BROWSERS",
        "STOP_PROVIDER",
        "SETUP_PANELS",
        "START_WORKING",
    }
)


class DashboardWorkerCommandView(APIView):
    """POST /terbet-api/v1/worker/dashboard/commands/ — create and publish a worker command."""

    permission_classes = [IsAdminUser]

    def post(self, request):
        worker_id = str(request.data.get("worker_id") or "").strip()
        command_type = str(request.data.get("command_type") or "").strip().upper()
        payload = request.data.get("payload_json") or {}
        if not isinstance(payload, dict):
            return Response({"detail": "payload_json must be an object."}, status=status.HTTP_400_BAD_REQUEST)
        ttl_sec = max(10, min(600, int(request.data.get("ttl_sec") or 120)))

        if command_type not in ALLOWED_DASHBOARD_COMMANDS:
            return Response(
                {"detail": f"Unsupported command_type: {command_type!r}"},
                status=status.HTTP_400_BAD_REQUEST,
            )

        worker = WorkerInstance.objects.filter(worker_id=worker_id).first()
        if worker is None:
            return Response({"detail": "Worker not found."}, status=status.HTTP_404_NOT_FOUND)

        now = timezone.now()
        issued_by = getattr(request.user, "username", "admin") or "admin"

        if command_type == "SET_MODE":
            pid = str(payload.get("provider") or "").strip().lower()
            raw_mode = str(payload.get("mode") or "").strip().upper()
            if pid not in ("bcgame", "football", "ilotbet"):
                return Response({"detail": f"Invalid provider: {pid!r}"}, status=status.HTTP_400_BAD_REQUEST)
            if raw_mode not in ("OBSERVE_ONLY", "PAPER", "LIVE"):
                return Response({"detail": f"Invalid mode: {raw_mode!r}"}, status=status.HTTP_400_BAD_REQUEST)
            payload = {**payload, "provider": pid, "mode": raw_mode}
            default_g1 = {"bcgame": "crash", "football": "super_hero", "ilotbet": "best_aviator"}[pid]
            default_g2 = "" if pid == "bcgame" else "aviator"
            prov_obj, _ = WorkerProviderPolicy.objects.get_or_create(
                provider=pid,
                defaults={"game_1": default_g1, "game_2": default_g2, "mode": raw_mode, "enabled": True},
            )
            if prov_obj.mode != raw_mode:
                old_mode = prov_obj.mode
                prov_obj.mode = raw_mode
                prov_obj.save(update_fields=["mode", "updated_at"])
                policy = WorkerFleetPolicy.get_active()
                if policy is not None:
                    policy.config_version = (policy.config_version or 1) + 1
                    policy.updated_by = issued_by
                    policy.save(update_fields=["config_version", "updated_by", "updated_at"])
                    WorkerPolicyAuditLog.objects.create(
                        policy=policy,
                        config_version=policy.config_version,
                        changed_by=issued_by,
                        diff_json={f"provider.{pid}.mode": {"old": old_mode, "new": raw_mode}},
                    )
            WorkerAccountState.objects.filter(worker=worker, provider=pid).update(mode=raw_mode)

        cmd = WorkerCommand.objects.create(
            worker=worker,
            command_type=command_type,
            payload_json=payload,
            status="PENDING",
            issued_by=issued_by,
            issued_at=now,
            expires_at=now + timedelta(seconds=ttl_sec),
        )
        if command_type == "EMERGENCY_STOP":
            worker.is_emergency_stopped = True
            worker.save(update_fields=["is_emergency_stopped", "updated_at"])

        publish_fleet_event(
            "WORKER_COMMAND",
            {
                "command_id": str(cmd.command_id),
                "worker_id": worker.worker_id,
                "command_type": command_type,
                "payload": cmd.payload_json,
                "issued_at": now.isoformat(),
                "expires_at": cmd.expires_at.isoformat() if cmd.expires_at else None,
            },
        )
        return Response(_serialize_command(cmd), status=status.HTTP_201_CREATED)


class DashboardRealtimeTokenView(APIView):
    """POST /terbet-api/v1/worker/dashboard/realtime-token/ — scoped Ably token for terbet:worker-fleet."""

    permission_classes = [IsAdminUser]

    def post(self, request):
        client_id = f"admin-vps:{request.user.pk}"
        capability = {"terbet:worker-fleet": ["subscribe", "presence"]}
        publisher = get_realtime_publisher()
        if (request.data or {}).get("exchange"):
            try:
                return Response(
                    publisher.request_token_details(client_id=client_id, capability=capability),
                    status=status.HTTP_200_OK,
                )
            except Exception:
                logger.exception("Failed Ably token exchange for %s", client_id)
        return Response(
            publisher.create_token_request(client_id=client_id, capability=capability),
            status=status.HTTP_200_OK,
        )


class WorkerHealthView(BaseWorkerAPIView):
    """GET /terbet-api/v1/worker/health/<worker_id>/ — deploy & uptime health check."""

    def get(self, request, worker_id: str):
        worker = (
            WorkerInstance.objects.prefetch_related("accounts")
            .filter(worker_id=worker_id)
            .first()
        )
        if worker is None:
            return Response(
                {"detail": f"Worker {worker_id!r} not found."},
                status=status.HTTP_404_NOT_FOUND,
            )

        now = timezone.now()
        policy = WorkerFleetPolicy.get_active()
        offline_threshold_sec = policy.worker_offline_threshold_sec if policy else 45

        if worker.last_heartbeat_at is None:
            hb_age_sec = None
            computed_status = "OFFLINE"
        else:
            hb_age_sec = round(max(0.0, (now - worker.last_heartbeat_at).total_seconds()), 2)
            if hb_age_sec > offline_threshold_sec:
                computed_status = "OFFLINE"
            else:
                computed_status = worker.status if worker.status in ("ONLINE", "DEGRADED", "OFFLINE") else "ONLINE"

        provider_states = [
            {
                "provider": acc.provider,
                "mode": acc.mode,
                "state": acc.state,
                "auth_ok": acc.auth_ok,
            }
            for acc in worker.accounts.all().order_by("provider")
        ]

        return Response(
            {
                "worker_id": worker.worker_id,
                "status": computed_status,
                "git_commit": worker.git_commit,
                "config_version": worker.config_version,
                "last_heartbeat_at": worker.last_heartbeat_at.isoformat() if worker.last_heartbeat_at else None,
                "heartbeat_age_sec": hb_age_sec,
                "is_emergency_stopped": worker.is_emergency_stopped,
                "provider_states": provider_states,
            }
        )


def _serialize_all_providers() -> list[dict]:
    existing = {p.provider: p for p in WorkerProviderPolicy.objects.all()}
    result: list[dict] = []
    for provider_id, (default_g1, default_g2) in DEFAULT_PROVIDER_GAMES.items():
        obj = existing.get(provider_id)
        if obj is not None:
            result.append(DashboardProviderPolicySerializer(obj).data)
        else:
            result.append(
                {
                    "provider": provider_id,
                    "enabled": True,
                    "mode": "OBSERVE_ONLY",
                    "game_1": default_g1,
                    "game_2": default_g2,
                    "override_base_stake": None,
                    "override_profit_lock": None,
                    "override_account_stop_loss": None,
                    "override_max_steps": None,
                    "proxy_enabled": False,
                    "proxy_server": "",
                    "proxy_username": "",
                    "proxy_bypass": "",
                    "proxy_configured": False,
                    "has_proxy_password": False,
                    "proxy_updated_at": None,
                    "updated_at": None,
                }
            )
    return result


class DashboardFleetPolicyView(APIView):
    """GET/PUT/PATCH /terbet-api/v1/worker/dashboard/policy/ — staff-only full policy editor."""

    permission_classes = [IsAdminUser]

    def get(self, request):
        policy = WorkerFleetPolicy.get_active()
        if policy is None:
            return Response(
                {
                    "configured": False,
                    "policy": None,
                    "defaults": build_default_policy_payload(),
                }
            )
        return Response(
            {
                "configured": True,
                "policy": DashboardFleetPolicySerializer(policy).data,
            }
        )

    def _upsert(self, request, *, partial: bool):
        policy = WorkerFleetPolicy.get_active()
        is_create = policy is None
        serializer = DashboardFleetPolicySerializer(
            instance=policy,
            data=request.data,
            partial=(partial and not is_create),
        )
        serializer.is_valid(raise_exception=True)

        actor = getattr(request.user, "username", None) or str(request.user)
        if is_create:
            instance = WorkerFleetPolicy(is_active=True, config_version=1)
            defaults = build_default_policy_payload()
            for field_name, val in defaults.items():
                if hasattr(instance, field_name) and field_name not in ("config_version", "updated_at", "updated_by"):
                    setattr(instance, field_name, val)
        else:
            instance = policy

        for field_name, value in serializer.validated_data.items():
            setattr(instance, field_name, value)
        instance.is_active = True
        instance.save(changed_by=actor)

        return Response(
            {
                "configured": True,
                "policy": DashboardFleetPolicySerializer(instance).data,
            },
            status=status.HTTP_201_CREATED if is_create else status.HTTP_200_OK,
        )

    def put(self, request):
        return self._upsert(request, partial=False)

    def patch(self, request):
        return self._upsert(request, partial=True)


class DashboardProviderPoliciesView(APIView):
    """GET/PUT /terbet-api/v1/worker/dashboard/providers/ — staff-only per-provider modes & overrides."""

    permission_classes = [IsAdminUser]

    def get(self, request):
        policy = WorkerFleetPolicy.get_active()
        return Response(
            {
                "providers": _serialize_all_providers(),
                "config_version": policy.config_version if policy else None,
            }
        )

    def put(self, request):
        raw_items = (
            request.data.get("providers")
            if isinstance(request.data, dict)
            else request.data
        )
        if not isinstance(raw_items, list) or not raw_items:
            return Response(
                {"detail": "Expected a non-empty list of providers under 'providers'."},
                status=status.HTTP_400_BAD_REQUEST,
            )

        serializer = DashboardProviderPolicySerializer(data=raw_items, many=True)
        serializer.is_valid(raise_exception=True)

        seen: set[str] = set()
        for item in serializer.validated_data:
            pid = item["provider"]
            if pid in seen:
                return Response(
                    {"detail": f"Duplicate provider entry: {pid!r}."},
                    status=status.HTTP_400_BAD_REQUEST,
                )
            seen.add(pid)

        from worker_fleet.crypto import encrypt_secret, redact_proxy_server_label

        actor = getattr(request.user, "username", None) or str(request.user)
        provider_diffs: dict[str, dict] = {}
        new_version = None
        now = timezone.now()

        with transaction.atomic():
            for item in serializer.validated_data:
                pid = item["provider"]
                default_g1, default_g2 = DEFAULT_PROVIDER_GAMES[pid]
                previous = WorkerProviderPolicy.objects.filter(provider=pid).first()
                new_password = item.get("proxy_password") or ""
                clear_password = bool(item.get("clear_proxy_password", False))

                if clear_password:
                    encrypted_pw = ""
                    pw_action = "password cleared"
                elif new_password:
                    encrypted_pw = encrypt_secret(new_password)
                    pw_action = "password rotated"
                else:
                    encrypted_pw = previous.proxy_password_encrypted if previous else ""
                    pw_action = ""

                proxy_fields_changed = False
                if previous is None:
                    proxy_fields_changed = bool(item.get("proxy_enabled") or item.get("proxy_server") or encrypted_pw)
                else:
                    proxy_fields_changed = (
                        previous.proxy_enabled != item.get("proxy_enabled", False)
                        or previous.proxy_server != (item.get("proxy_server") or "")
                        or previous.proxy_username != (item.get("proxy_username") or "")
                        or previous.proxy_bypass != (item.get("proxy_bypass") or "")
                        or bool(pw_action)
                    )

                defaults = {
                    "enabled": item.get("enabled", True),
                    "mode": item.get("mode", "OBSERVE_ONLY"),
                    "game_1": item.get("game_1", default_g1),
                    "game_2": (item.get("game_2") if "game_2" in item else default_g2) or "",
                    "override_base_stake": item.get("override_base_stake"),
                    "override_profit_lock": item.get("override_profit_lock"),
                    "override_account_stop_loss": item.get("override_account_stop_loss"),
                    "override_max_steps": item.get("override_max_steps"),
                    "proxy_enabled": item.get("proxy_enabled", False),
                    "proxy_server": item.get("proxy_server") or "",
                    "proxy_username": item.get("proxy_username") or "",
                    "proxy_password_encrypted": encrypted_pw,
                    "proxy_bypass": item.get("proxy_bypass") or "",
                    "proxy_updated_at": now if proxy_fields_changed else (previous.proxy_updated_at if previous else None),
                }
                obj, created = WorkerProviderPolicy.objects.update_or_create(
                    provider=pid,
                    defaults=defaults,
                )
                if created:
                    audit_entry = obj.to_payload(include_proxy_secrets=False)
                    audit_entry["proxy_server"] = redact_proxy_server_label(obj.proxy_server)
                    if obj.proxy_username:
                        audit_entry["proxy_username"] = "configured"
                    if pw_action:
                        audit_entry["proxy_password"] = pw_action
                    provider_diffs[f"provider:{pid}"] = {"old": None, "new": audit_entry}
                else:
                    changed = {}
                    for k in (
                        "enabled",
                        "mode",
                        "game_1",
                        "game_2",
                        "override_base_stake",
                        "override_profit_lock",
                        "override_account_stop_loss",
                        "override_max_steps",
                        "proxy_enabled",
                        "proxy_server",
                        "proxy_username",
                        "proxy_bypass",
                    ):
                        old_v = getattr(previous, k)
                        new_v = getattr(obj, k)
                        if old_v != new_v:
                            if k == "proxy_server":
                                changed[k] = {
                                    "old": redact_proxy_server_label(str(old_v)),
                                    "new": redact_proxy_server_label(str(new_v)),
                                }
                            elif k == "proxy_username":
                                changed[k] = "username updated" if new_v else "username cleared"
                            else:
                                changed[k] = {
                                    "old": str(old_v) if old_v is not None else None,
                                    "new": str(new_v) if new_v is not None else None,
                                }
                    if pw_action:
                        changed["proxy_password"] = pw_action
                    if changed:
                        provider_diffs[f"provider:{pid}"] = changed

            active_policy = WorkerFleetPolicy.get_active()
            if active_policy is not None:
                new_version = int(active_policy.config_version) + 1
                WorkerFleetPolicy.objects.filter(pk=active_policy.pk).update(
                    config_version=new_version,
                    updated_by=actor,
                    updated_at=now,
                )
                WorkerPolicyAuditLog.objects.create(
                    policy=active_policy,
                    config_version=new_version,
                    diff_json=provider_diffs or {"providers": "saved"},
                    changed_by=actor,
                )
                policy_id = active_policy.pk
                transaction.on_commit(
                    lambda: publish_fleet_event(
                        "CONFIG_UPDATED",
                        {
                            "policy_id": policy_id,
                            "config_version": new_version,
                            "is_active": True,
                            "changed_fields": sorted(provider_diffs.keys()) or ["providers"],
                        },
                    )
                )
            else:
                transaction.on_commit(
                    lambda: publish_fleet_event(
                        "CONFIG_UPDATED",
                        {
                            "policy_id": None,
                            "config_version": None,
                            "is_active": False,
                            "changed_fields": sorted(provider_diffs.keys()) or ["providers"],
                        },
                    )
                )

        return Response(
            {
                "providers": _serialize_all_providers(),
                "config_version": new_version,
            },
            status=status.HTTP_200_OK,
        )


class DashboardParseProxyView(APIView):
    """POST /terbet-api/v1/worker/dashboard/providers/parse-proxy/ — normalize quick-paste proxy."""

    permission_classes = [IsAdminUser]

    def post(self, request):
        from worker_fleet.crypto import parse_proxy_string

        raw = str((request.data or {}).get("raw") or "")
        try:
            parsed = parse_proxy_string(raw)
        except ValueError as exc:
            return Response({"detail": str(exc)}, status=status.HTTP_400_BAD_REQUEST)
        return Response(parsed, status=status.HTTP_200_OK)


_VALID_PROVIDERS = frozenset({"bcgame", "football", "ilotbet"})
_LOGIN_SESSION_IDLE_MINUTES = 10
_LOGIN_SESSION_CONNECT_SECONDS = 90
_WORKER_ALLOWED_LOGIN_STATUSES = frozenset({"READY", "ACTIVE", "CLOSING", "CLOSED", "EXPIRED", "FAILED"})


def _expire_stale_login_sessions(provider: str, now) -> None:
    from worker_fleet.models import ACTIVE_LOGIN_SESSION_STATUSES, WorkerLoginSession

    WorkerLoginSession.objects.filter(
        provider=provider,
        status__in=ACTIVE_LOGIN_SESSION_STATUSES,
        expires_at__lte=now,
    ).update(status="EXPIRED", token_encrypted="", closed_at=now)


def _build_vnc_ws_url(raw_token: str) -> str:
    from urllib.parse import parse_qsl, urlencode, urlparse, urlunparse
    from django.conf import settings

    base_url = str(getattr(settings, "TERBET_VNC_PUBLIC_WSS_URL", "wss://vnc.tersoo.name.ng/websockify") or "").strip()
    parsed = urlparse(base_url)
    query_items = dict(parse_qsl(parsed.query, keep_blank_values=True))
    query_items["token"] = raw_token
    return urlunparse((parsed.scheme, parsed.netloc, parsed.path, parsed.params, urlencode(query_items), ""))


def _dispatch_worker_command(worker: WorkerInstance, command_type: str, payload: dict, issued_by: str, ttl_sec: int = 120):
    now = timezone.now()
    cmd = WorkerCommand.objects.create(
        worker=worker,
        command_type=command_type,
        payload_json=payload,
        status="PENDING",
        issued_by=issued_by,
        issued_at=now,
        expires_at=now + timedelta(seconds=ttl_sec),
    )
    transaction.on_commit(
        lambda: publish_fleet_event(
            "WORKER_COMMAND",
            {
                "command_id": str(cmd.command_id),
                "worker_id": worker.worker_id,
                "command_type": command_type,
                "payload": cmd.payload_json,
                "issued_at": now.isoformat(),
                "expires_at": cmd.expires_at.isoformat() if cmd.expires_at else None,
            },
        )
    )
    return cmd


class DashboardProviderLoginSessionView(APIView):
    """GET/POST /terbet-api/v1/worker/dashboard/providers/<provider>/login-session/."""

    permission_classes = [IsAdminUser]

    def get(self, request, provider: str):
        from worker_fleet.models import WorkerLoginSession

        pid = provider.strip().lower()
        if pid not in _VALID_PROVIDERS:
            return Response({"detail": f"Unknown provider: {pid!r}."}, status=status.HTTP_404_NOT_FOUND)
        now = timezone.now()
        _expire_stale_login_sessions(pid, now)
        session = WorkerLoginSession.objects.filter(provider=pid).order_by("-created_at", "-id").first()
        return Response({"session": session.to_status_payload() if session else None}, status=status.HTTP_200_OK)

    def post(self, request, provider: str):
        import hashlib
        import secrets
        from worker_fleet.crypto import EncryptionKeyMissingError, encrypt_secret
        from worker_fleet.models import (
            ACTIVE_LOGIN_SESSION_STATUSES,
            WorkerAccountState,
            WorkerLoginSession,
        )

        pid = provider.strip().lower()
        if pid not in _VALID_PROVIDERS:
            return Response({"detail": f"Unknown provider: {pid!r}."}, status=status.HTTP_404_NOT_FOUND)

        body = request.data or {}
        force_pause = bool(body.get("force_pause", False))
        requested_worker_id = str(body.get("worker_id") or "").strip()
        if requested_worker_id:
            worker = WorkerInstance.objects.filter(worker_id=requested_worker_id).first()
        else:
            worker = WorkerInstance.objects.order_by("-last_heartbeat_at", "-id").first()
        if worker is None:
            return Response({"detail": "No VPS worker instance registered yet."}, status=status.HTTP_409_CONFLICT)

        now = timezone.now()
        actor = getattr(request.user, "username", None) or str(request.user)

        with transaction.atomic():
            _expire_stale_login_sessions(pid, now)

            if WorkerLoginSession.objects.filter(provider=pid, status__in=ACTIVE_LOGIN_SESSION_STATUSES).exists():
                return Response(
                    {"detail": f"A login session is already active for {pid}."},
                    status=status.HTTP_409_CONFLICT,
                )

            if not force_pause and WorkerAccountState.objects.filter(provider=pid, active_step__gt=0).exists():
                return Response(
                    {"detail": f"{pid} has an active open ladder; pass force_pause=true to pause and open login."},
                    status=status.HTTP_409_CONFLICT,
                )

            raw_token = secrets.token_urlsafe(32)
            token_hash = hashlib.sha256(raw_token.encode("utf-8")).hexdigest()
            try:
                token_encrypted = encrypt_secret(raw_token)
            except EncryptionKeyMissingError as exc:
                return Response({"detail": str(exc)}, status=status.HTTP_500_INTERNAL_SERVER_ERROR)

            expires_at = now + timedelta(minutes=_LOGIN_SESSION_IDLE_MINUTES)
            connect_deadline = now + timedelta(seconds=_LOGIN_SESSION_CONNECT_SECONDS)
            session = WorkerLoginSession.objects.create(
                provider=pid,
                requested_by=actor,
                token_hash=token_hash,
                token_encrypted=token_encrypted,
                status="REQUESTED",
                expires_at=expires_at,
                connect_deadline=connect_deadline,
            )

            # Command and Ably payload carry ONLY session_id + provider — NEVER the raw token.
            _dispatch_worker_command(
                worker,
                "START_LOGIN_SESSION",
                {"session_id": str(session.session_id), "provider": pid, "force_pause": force_pause},
                issued_by=actor,
                ttl_sec=120,
            )

        return Response(
            {
                "session_id": str(session.session_id),
                "provider": pid,
                "status": session.status,
                "ws_url": _build_vnc_ws_url(raw_token),
                "expires_at": expires_at.isoformat(),
                "connect_deadline": connect_deadline.isoformat(),
            },
            status=status.HTTP_201_CREATED,
        )


class DashboardProviderLoginSessionCloseView(APIView):
    """POST /terbet-api/v1/worker/dashboard/providers/<provider>/login-session/close/."""

    permission_classes = [IsAdminUser]

    def post(self, request, provider: str):
        from worker_fleet.models import ACTIVE_LOGIN_SESSION_STATUSES, WorkerLoginSession

        pid = provider.strip().lower()
        if pid not in _VALID_PROVIDERS:
            return Response({"detail": f"Unknown provider: {pid!r}."}, status=status.HTTP_404_NOT_FOUND)

        now = timezone.now()
        actor = getattr(request.user, "username", None) or str(request.user)
        with transaction.atomic():
            _expire_stale_login_sessions(pid, now)
            session = (
                WorkerLoginSession.objects.select_for_update()
                .filter(provider=pid, status__in=ACTIVE_LOGIN_SESSION_STATUSES)
                .order_by("-created_at", "-id")
                .first()
            )
            if session is None:
                return Response({"session": None, "detail": "No active login session."}, status=status.HTTP_200_OK)

            session.token_encrypted = ""
            session.status = "CLOSING"
            session.save(update_fields=["token_encrypted", "status"])

            worker = WorkerInstance.objects.order_by("-last_heartbeat_at", "-id").first()
            if worker is not None:
                _dispatch_worker_command(
                    worker,
                    "STOP_LOGIN_SESSION",
                    {"session_id": str(session.session_id), "provider": pid},
                    issued_by=actor,
                    ttl_sec=60,
                )

        return Response({"session": session.to_status_payload()}, status=status.HTTP_200_OK)


class WorkerLoginSessionClaimView(BaseWorkerAPIView):
    """POST /terbet-api/v1/worker/login-sessions/<session_id>/claim/ — atomic one-time token claim."""

    def post(self, request, session_id):
        from worker_fleet.crypto import EncryptionKeyMissingError, SecretDecryptionError, decrypt_secret
        from worker_fleet.models import TERMINAL_LOGIN_SESSION_STATUSES, WorkerLoginSession

        now = timezone.now()
        with transaction.atomic():
            session = (
                WorkerLoginSession.objects.select_for_update()
                .filter(session_id=session_id)
                .first()
            )
            if session is None:
                return Response({"detail": "Login session not found."}, status=status.HTTP_404_NOT_FOUND)

            if session.status in TERMINAL_LOGIN_SESSION_STATUSES or session.status == "CLOSING":
                if session.token_encrypted:
                    session.token_encrypted = ""
                    session.save(update_fields=["token_encrypted"])
                return Response(
                    {"detail": f"Login session is {session.status} and cannot be claimed."},
                    status=status.HTTP_410_GONE,
                )

            if session.expires_at <= now:
                session.status = "EXPIRED"
                session.token_encrypted = ""
                session.closed_at = now
                session.save(update_fields=["status", "token_encrypted", "closed_at"])
                return Response({"detail": "Login session expired."}, status=status.HTTP_410_GONE)

            if session.claimed_at is not None or not session.token_encrypted:
                return Response(
                    {"detail": "Login session token has already been claimed."},
                    status=status.HTTP_409_CONFLICT,
                )

            try:
                raw_token = decrypt_secret(session.token_encrypted)
            except (EncryptionKeyMissingError, SecretDecryptionError) as exc:
                return Response({"detail": str(exc)}, status=status.HTTP_500_INTERNAL_SERVER_ERROR)

            session.claimed_at = now
            session.token_encrypted = ""
            session.save(update_fields=["claimed_at", "token_encrypted"])

        return Response(
            {
                "session_id": str(session.session_id),
                "provider": session.provider,
                "token": raw_token,
                "expires_at": session.expires_at.isoformat(),
                "connect_deadline": session.connect_deadline.isoformat(),
            },
            status=status.HTTP_200_OK,
        )


class WorkerLoginSessionStatusView(BaseWorkerAPIView):
    """POST /terbet-api/v1/worker/login-sessions/<session_id>/status/ — report session lifecycle state."""

    def post(self, request, session_id):
        from worker_fleet.models import TERMINAL_LOGIN_SESSION_STATUSES, WorkerLoginSession

        body = request.data or {}
        next_status = str(body.get("status") or "").strip().upper()
        if next_status not in _WORKER_ALLOWED_LOGIN_STATUSES:
            return Response(
                {"detail": f"Invalid status {next_status!r}."},
                status=status.HTTP_400_BAD_REQUEST,
            )

        now = timezone.now()
        with transaction.atomic():
            session = (
                WorkerLoginSession.objects.select_for_update()
                .filter(session_id=session_id)
                .first()
            )
            if session is None:
                return Response({"detail": "Login session not found."}, status=status.HTTP_404_NOT_FOUND)

            session.status = next_status
            if "auth_verified" in body:
                session.auth_verified = bool(body.get("auth_verified"))
            if "status_note" in body and body.get("status_note") is not None:
                session.status_note = str(body.get("status_note"))[:255]
            update_fields = ["status", "auth_verified", "status_note"]
            if next_status in TERMINAL_LOGIN_SESSION_STATUSES:
                session.token_encrypted = ""
                session.closed_at = now
                update_fields.extend(["token_encrypted", "closed_at"])
            session.save(update_fields=update_fields)

        return Response({"session": session.to_status_payload()}, status=status.HTTP_200_OK)


def _filter_round_history(query_params):
    """Apply optional provider, game, and ISO date filters to ProviderRoundHistory."""
    from django.utils.dateparse import parse_date

    qs = ProviderRoundHistory.objects.all()
    provider = str(query_params.get("provider") or "").strip().lower()
    game = str(query_params.get("game") or "").strip().lower()
    date_from = str(query_params.get("date_from") or "").strip()
    date_to = str(query_params.get("date_to") or "").strip()

    if provider:
        qs = qs.filter(provider=provider)
    if game:
        qs = qs.filter(game=game)
    if date_from:
        parsed_from = parse_date(date_from)
        if parsed_from is not None:
            qs = qs.filter(created_at__date__gte=parsed_from)
    if date_to:
        parsed_to = parse_date(date_to)
        if parsed_to is not None:
            qs = qs.filter(created_at__date__lte=parsed_to)
    return qs


class DashboardWorkerFeedsView(APIView):
    """GET /terbet-api/v1/worker/dashboard/feeds/ — per-game summary and recent saved odds rounds."""

    permission_classes = [IsAdminUser]

    def get(self, request):
        from django.db.models import Count, Max

        try:
            limit = max(1, min(500, int(request.query_params.get("limit") or 100)))
        except (TypeError, ValueError):
            limit = 100

        base_qs = _filter_round_history(request.query_params)
        total_matching = base_qs.count()

        summary_rows = (
            ProviderRoundHistory.objects.values("provider", "game")
            .annotate(total_rounds=Count("id"), last_seen_at=Max("created_at"), last_pk=Max("id"))
            .order_by("provider", "game")
        )
        latest_ids = [r["last_pk"] for r in summary_rows if r.get("last_pk")]
        latest_by_id = {
            obj.pk: obj for obj in ProviderRoundHistory.objects.filter(pk__in=latest_ids)
        }
        summary = []
        for row in summary_rows:
            latest = latest_by_id.get(row["last_pk"])
            summary.append(
                {
                    "provider": row["provider"],
                    "game": row["game"],
                    "total_rounds": row["total_rounds"],
                    "latest_round_id": latest.round_id if latest else None,
                    "latest_multiplier": str(latest.crash_multiplier) if latest else None,
                    "last_seen_at": row["last_seen_at"].isoformat() if row["last_seen_at"] else None,
                }
            )

        rounds = [
            {
                "id": r.pk,
                "provider": r.provider,
                "game": r.game,
                "round_id": r.round_id,
                "crash_multiplier": str(r.crash_multiplier),
                "source_ts": r.source_ts,
                "receive_ts": r.receive_ts,
                "data_source": r.data_source,
                "validity_status": r.validity_status,
                "created_at": r.created_at.isoformat(),
            }
            for r in base_qs.order_by("-created_at", "-id")[:limit]
        ]

        return Response(
            {
                "server_time": timezone.now().isoformat(),
                "total_matching": total_matching,
                "limit": limit,
                "summary": summary,
                "rounds": rounds,
            }
        )


class DashboardWorkerFeedsExportView(APIView):
    """GET /terbet-api/v1/worker/dashboard/feeds/export/?format=csv|json — export saved odds feeds."""

    permission_classes = [IsAdminUser]

    def get(self, request):
        import csv
        import json
        from django.http import HttpResponse, StreamingHttpResponse

        export_fmt = str(
            request.query_params.get("export_format")
            or request.query_params.get("format")
            or "csv"
        ).strip().lower()
        if export_fmt not in ("csv", "json"):
            return Response(
                {"detail": "format must be 'csv' or 'json'."},
                status=status.HTTP_400_BAD_REQUEST,
            )

        qs = _filter_round_history(request.query_params).order_by("-created_at", "-id")
        provider_tag = str(request.query_params.get("provider") or "all").strip().lower()
        game_tag = str(request.query_params.get("game") or "all").strip().lower()
        safe_provider = "".join(c for c in provider_tag if c.isalnum() or c in ("_", "-")) or "all"
        safe_game = "".join(c for c in game_tag if c.isalnum() or c in ("_", "-")) or "all"
        stamp = timezone.now().strftime("%Y%m%d_%H%M%S")
        filename = f"terbet_feeds_{safe_provider}_{safe_game}_{stamp}.{export_fmt}"

        if export_fmt == "json":
            rows = [
                {
                    "provider": r.provider,
                    "game": r.game,
                    "round_id": r.round_id,
                    "crash_multiplier": str(r.crash_multiplier),
                    "source_ts": r.source_ts,
                    "receive_ts": r.receive_ts,
                    "data_source": r.data_source,
                    "validity_status": r.validity_status,
                    "created_at": r.created_at.isoformat(),
                }
                for r in qs.iterator(chunk_size=1000)
            ]
            resp = HttpResponse(
                json.dumps(
                    {
                        "exported_at": timezone.now().isoformat(),
                        "count": len(rows),
                        "filters": {"provider": provider_tag, "game": game_tag},
                        "rounds": rows,
                    },
                    indent=2,
                ),
                content_type="application/json; charset=utf-8",
            )
            resp["Content-Disposition"] = f'attachment; filename="{filename}"'
            return resp

        class _Echo:
            def write(self, value: str) -> str:
                return value

        def _csv_stream():
            writer = csv.writer(_Echo())
            yield writer.writerow(
                [
                    "provider",
                    "game",
                    "round_id",
                    "crash_multiplier",
                    "source_ts",
                    "receive_ts",
                    "data_source",
                    "validity_status",
                    "created_at",
                ]
            )
            for r in qs.iterator(chunk_size=1000):
                yield writer.writerow(
                    [
                        r.provider,
                        r.game,
                        r.round_id,
                        str(r.crash_multiplier),
                        r.source_ts,
                        r.receive_ts,
                        r.data_source,
                        r.validity_status,
                        r.created_at.isoformat(),
                    ]
                )

        resp = StreamingHttpResponse(_csv_stream(), content_type="text/csv; charset=utf-8")
        resp["Content-Disposition"] = f'attachment; filename="{filename}"'
        return resp


def _query_streaks_from_request(request) -> dict:
    from worker_fleet.streaks import compute_streaks_analytics, parse_threshold

    params = request.query_params
    threshold = parse_threshold(params.get("threshold"), default=Decimal("1.50"))
    provider = (params.get("provider") or "").strip().lower()
    game = (params.get("game") or "").strip().lower()
    date_from = (params.get("date_from") or "").strip() or None
    date_to = (params.get("date_to") or "").strip() or None
    include_mock = str(params.get("include_mock") or "").strip().lower() in ("1", "true", "yes")
    try:
        min_streak = max(1, min(50, int(params.get("min_streak") or 1)))
    except ValueError:
        min_streak = 1
    try:
        limit = max(1, min(500, int(params.get("limit") or 200)))
    except ValueError:
        limit = 200

    qs = ProviderRoundHistory.objects.all()
    if provider:
        qs = qs.filter(provider=provider)
    if game:
        qs = qs.filter(game=game)

    policy = WorkerFleetPolicy.get_active()
    if policy is not None:
        eff = policy.resolve_effective()
        max_steps = eff.max_steps
        schedule_ngn = [str(s) for s in build_schedule(eff, enforce_single_bet_cap=True)]
    else:
        max_steps = 6
        schedule_ngn = []

    return compute_streaks_analytics(
        qs.iterator(chunk_size=1000),
        threshold=threshold,
        include_mock=include_mock,
        min_streak=min_streak,
        limit=limit,
        date_from=date_from,
        date_to=date_to,
        max_steps=max_steps,
        schedule_ngn=schedule_ngn,
    )


class DashboardWorkerStreaksView(APIView):
    """GET /terbet-api/v1/worker/dashboard/streaks/ — sequential cold-streak & break-even analytics."""

    permission_classes = [IsAdminUser]

    def get(self, request):
        try:
            payload = _query_streaks_from_request(request)
        except ValueError as exc:
            return Response({"detail": str(exc)}, status=status.HTTP_400_BAD_REQUEST)
        payload["server_time"] = timezone.now().isoformat()
        return Response(payload)


class DashboardWorkerStreaksExportView(APIView):
    """GET /terbet-api/v1/worker/dashboard/streaks/export/ — export computed streak log as CSV."""

    permission_classes = [IsAdminUser]

    def get(self, request):
        try:
            # Allow exporting up to 500 streaks
            payload = _query_streaks_from_request(request)
        except ValueError as exc:
            return Response({"detail": str(exc)}, status=status.HTTP_400_BAD_REQUEST)

        provider = (request.query_params.get("provider") or "all").strip().lower() or "all"
        threshold = payload["threshold"].replace(".", "_")
        filename = f"terbet_streaks_{provider}_lt_{threshold}x.csv"

        class _Echo:
            def write(self, value: str) -> str:
                return value

        def _csv_stream():
            writer = csv.writer(_Echo())
            yield writer.writerow(
                [
                    "provider",
                    "game",
                    "date_wat",
                    "start_at_wat",
                    "end_at_wat",
                    "duration_sec",
                    "streak_length",
                    "status",
                    "start_round_id",
                    "end_round_id",
                    "min_multiplier",
                    "avg_multiplier",
                    "multipliers",
                    "break_even_round_id",
                    "break_even_multiplier",
                    "break_even_at_wat",
                ]
            )
            for s in payload["streaks"]:
                yield writer.writerow(
                    [
                        s["provider"],
                        s["game"],
                        s["date_wat"],
                        s["start_at"],
                        s["end_at"],
                        s["duration_sec"],
                        s["length"],
                        s["status"],
                        s["start_round_id"],
                        s["end_round_id"],
                        s["min_multiplier"],
                        s["avg_multiplier"],
                        " | ".join(s["multipliers"]),
                        s["break_even_round_id"] or "",
                        s["break_even_multiplier"] or "",
                        s["break_even_at"] or "",
                    ]
                )

        resp = StreamingHttpResponse(_csv_stream(), content_type="text/csv; charset=utf-8")
        resp["Content-Disposition"] = f'attachment; filename="{filename}"'
        return resp




