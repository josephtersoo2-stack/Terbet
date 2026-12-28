"""Synchronous REST API views for the TerBet VPS worker fleet control plane."""

from __future__ import annotations

from decimal import Decimal
import logging
import time

from django.contrib.auth import get_user_model
from django.db import transaction
from django.http import FileResponse, Http404
from django.urls import reverse
from django.utils import timezone
from rest_framework import status
from rest_framework.parsers import FormParser, MultiPartParser
from rest_framework.permissions import IsAdminUser, IsAuthenticated
from rest_framework.response import Response
from rest_framework.views import APIView

from api.models import CloudBetLedger
from terbet_risk_core import build_schedule, max_ladder_exposure
from worker_fleet.auth import WorkerBearerTokenAuthentication
from worker_fleet.models import (
    ProviderRoundHistory,
    WorkerAccountState,
    WorkerCommand,
    WorkerEventSync,
    WorkerFleetPolicy,
    WorkerInstance,
    WorkerProviderPolicy,
    WorkerSnapshot,
    publish_fleet_event,
)
from worker_fleet.serializers import (
    WorkerCommandAckSerializer,
    WorkerHeartbeatSerializer,
    WorkerOutboxBatchSerializer,
    WorkerSnapshotUploadSerializer,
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
    permission_classes = [IsAuthenticated]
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

        providers = [p.to_payload() for p in WorkerProviderPolicy.objects.all().order_by("provider")]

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

            for acc in data.get("accounts", []):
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
                    },
                )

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
