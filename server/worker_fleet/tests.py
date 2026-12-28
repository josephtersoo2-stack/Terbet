"""Comprehensive tests for server/worker_fleet/ control plane, admin, and health cron."""

from __future__ import annotations

from datetime import timedelta
from decimal import Decimal
from io import StringIO
from unittest.mock import patch

from django.contrib import admin
from django.contrib.auth import get_user_model
from django.core.exceptions import ValidationError
from django.core.files.uploadedfile import SimpleUploadedFile
from django.core.management import call_command
from django.test import RequestFactory
from django.urls import reverse
from django.utils import timezone
import pytest
from rest_framework.test import APIClient

from api.models import CloudBetLedger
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
)

WORKER_TOKEN = "test-worker-secret-token-xyz"
VALID_JPEG_BYTES = b"\xff\xd8\xff\xe0\x00\x10JFIF\x00\x01\x01\x00\x00\x01\x00\x01\x00\x00\xff\xd9"


def _worker_headers(token: str = WORKER_TOKEN) -> dict[str, str]:
    return {"HTTP_AUTHORIZATION": f"Bearer {token}"}


@pytest.mark.django_db
def test_worker_auth_fails_closed_and_rejects_bad_tokens(settings):
    client = APIClient()
    url = reverse("worker-config")

    settings.TERBET_WORKER_API_TOKEN = ""
    assert client.get(url, **_worker_headers("anything")).status_code == 401

    settings.TERBET_WORKER_API_TOKEN = WORKER_TOKEN
    assert client.get(url).status_code == 401
    assert client.get(url, **_worker_headers("wrong-token")).status_code == 401

    WorkerFleetPolicy.objects.create(name="Active")
    assert client.get(url, **_worker_headers()).status_code == 200


@pytest.mark.django_db
def test_policy_edit_validates_increments_version_audits_and_publishes(settings):
    settings.TERBET_WORKER_API_TOKEN = WORKER_TOKEN
    published: list[tuple[str, str, dict]] = []

    def fake_publish(event_name, data):
        published.append(("terbet:worker-fleet", event_name, data))

    with patch("worker_fleet.models.publish_fleet_event", side_effect=fake_publish):
        policy = WorkerFleetPolicy.objects.create(name="Seed Policy")
        assert policy.config_version == 1
        assert WorkerPolicyAuditLog.objects.filter(policy=policy).count() == 1

        # Invalid single-bet cap below Step 6 stake (12150) fails validation
        policy.max_single_bet_cap = Decimal("5000.00")
        with pytest.raises(ValidationError):
            policy.save()
        policy.refresh_from_db()
        assert policy.max_single_bet_cap == Decimal("15000.00")

        # Valid dynamic edit increments config_version and writes audit diff
        policy.base_stake = Decimal("100.00")
        policy.progression_multiplier = Decimal("2")
        policy.max_steps = 5
        policy.save(changed_by="ops_admin")

    policy.refresh_from_db()
    assert policy.config_version == 2
    assert WorkerPolicyAuditLog.objects.filter(policy=policy).count() == 2
    latest_log = WorkerPolicyAuditLog.objects.first()
    assert latest_log.config_version == 2
    assert latest_log.changed_by == "ops_admin"
    assert "base_stake" in latest_log.diff_json

    WorkerProviderPolicy.objects.create(provider="bcgame", game_1="crash", game_2="limbo")
    client = APIClient()
    resp = client.get(reverse("worker-config"), **_worker_headers())
    assert resp.status_code == 200
    body = resp.json()
    assert body["config_version"] == 2
    assert body["effective_schedule_ngn"] == ["100.00", "200.00", "400.00", "800.00", "1600.00"]
    assert body["max_ladder_exposure_ngn"] == "3100.00"
    assert body["providers"][0]["provider"] == "bcgame"
    assert body["providers"][0]["mode"] == "OBSERVE_ONLY"
    assert "watchdog_config" in body
    assert "cold_wave_policy" in body


@pytest.mark.django_db
def test_heartbeat_outbox_batch_idempotency_and_command_ack(settings):
    settings.TERBET_WORKER_API_TOKEN = WORKER_TOKEN
    user = get_user_model().objects.create_superuser("owner", "owner@example.com", "pw123456")
    WorkerFleetPolicy.objects.create()
    client = APIClient()

    # 1. Heartbeat
    hb_resp = client.post(
        reverse("worker-heartbeat"),
        data={
            "worker_id": "vps-01",
            "hostname": "contabo-6",
            "git_commit": "abc1234",
            "config_version": 1,
            "status": "ONLINE",
            "cpu_pct": "14.50",
            "ram_used_mb": 2048,
            "disk_used_pct": "12.25",
            "uptime_sec": 3600,
            "accounts": [
                {
                    "provider": "bcgame",
                    "mode": "PAPER",
                    "tab1_game": "crash",
                    "tab2_game": "limbo",
                    "auth_ok": True,
                    "proxy_exit_ip": "102.88.1.1",
                    "balance_ngn": "50000.00",
                    "daily_pnl_ngn": "350.00",
                    "active_step": 1,
                    "state": "OBSERVING",
                    "tab1_ws_age_sec": "1.20",
                    "tab2_ws_age_sec": "2.40",
                }
            ],
        },
        format="json",
        **_worker_headers(),
    )
    assert hb_resp.status_code == 200
    worker = WorkerInstance.objects.get(worker_id="vps-01")
    worker.ledger_user = user
    worker.save(update_fields=["ledger_user"])
    assert WorkerAccountState.objects.filter(worker=worker, provider="bcgame").count() == 1

    # 2. Outbox batch (round + LIVE bet_settled + PAPER bet_settled)
    batch_payload = {
        "worker_id": "vps-01",
        "events": [
            {
                "event_id": "evt-round-1",
                "event_type": "round",
                "payload": {
                    "provider": "bcgame",
                    "game": "crash",
                    "round_id": "R-1001",
                    "crash_multiplier": "2.35",
                    "data_source": "ws",
                    "validity_status": "VALID",
                },
            },
            {
                "event_id": "evt-bet-live-1",
                "event_type": "bet_settled",
                "payload": {
                    "idempotency_key": "ik-live-1",
                    "provider": "bcgame",
                    "game": "crash",
                    "execution_mode": "LIVE",
                    "stake_ngn": "50.00",
                    "target_odds": "1.50",
                    "crash_multiplier": "2.35",
                    "result": "WIN",
                    "pnl_ngn": "25.00",
                    "post_balance_ngn": "50025.00",
                    "step": 1,
                },
            },
            {
                "event_id": "evt-bet-paper-1",
                "event_type": "bet_settled",
                "payload": {
                    "idempotency_key": "ik-paper-1",
                    "provider": "ilotbet",
                    "game": "best_aviator",
                    "execution_mode": "PAPER",
                    "stake_ngn": "50.00",
                    "result": "WIN",
                    "pnl_ngn": "25.00",
                },
            },
        ],
    }
    res1 = client.post(reverse("worker-outbox-batch"), data=batch_payload, format="json", **_worker_headers())
    assert res1.status_code == 200
    assert res1.json()["acked_event_ids"] == ["evt-round-1", "evt-bet-live-1", "evt-bet-paper-1"]

    # Retry identical batch -> idempotent, zero duplicate rows
    res2 = client.post(reverse("worker-outbox-batch"), data=batch_payload, format="json", **_worker_headers())
    assert res2.status_code == 200
    assert res2.json()["acked_event_ids"] == ["evt-round-1", "evt-bet-live-1", "evt-bet-paper-1"]

    assert WorkerEventSync.objects.count() == 3
    assert ProviderRoundHistory.objects.count() == 1
    assert CloudBetLedger.objects.count() == 1
    ledger_row = CloudBetLedger.objects.get(pk="ik-live-1")
    assert ledger_row.user == user
    assert ledger_row.pnl == Decimal("25.00")

    # 3. Command ACK
    cmd = WorkerCommand.objects.create(worker=worker, command_type="PING_WORKER")
    ack_resp = client.post(
        reverse("worker-commands-ack"),
        data={
            "worker_id": "vps-01",
            "command_id": str(cmd.command_id),
            "status": "ACKED",
            "ack_payload": {"pong": True},
            "round_trip_ms": 142,
        },
        format="json",
        **_worker_headers(),
    )
    assert ack_resp.status_code == 200
    cmd.refresh_from_db()
    assert cmd.status == "ACKED"
    assert cmd.round_trip_ms == 142
    assert cmd.ack_payload_json == {"pong": True}


@pytest.mark.django_db
def test_snapshot_upload_validation_and_staff_only_image_access(settings, tmp_path):
    settings.TERBET_WORKER_API_TOKEN = WORKER_TOKEN
    settings.PRIVATE_MEDIA_ROOT = tmp_path
    staff = get_user_model().objects.create_superuser("staff", "staff@example.com", "pw123456")
    client = APIClient()

    # Non-JPEG rejected
    bad_file = SimpleUploadedFile("fake.jpg", b"NOT_A_JPEG_FILE", content_type="image/jpeg")
    bad_resp = client.post(
        reverse("worker-snapshots-upload"),
        data={"worker_id": "vps-01", "provider": "bcgame", "game": "crash", "trigger_reason": "MANUAL", "image": bad_file},
        format="multipart",
        **_worker_headers(),
    )
    assert bad_resp.status_code == 400

    # Valid JPEG accepted
    good_file = SimpleUploadedFile("snap.jpg", VALID_JPEG_BYTES, content_type="image/jpeg")
    good_resp = client.post(
        reverse("worker-snapshots-upload"),
        data={"worker_id": "vps-01", "provider": "bcgame", "game": "crash", "trigger_reason": "STEP4_PLUS", "image": good_file},
        format="multipart",
        **_worker_headers(),
    )
    assert good_resp.status_code == 201
    snap_id = good_resp.json()["id"]
    image_url = reverse("worker-snapshot-image", kwargs={"snapshot_id": snap_id})

    # Unauthenticated image access blocked
    assert client.get(image_url).status_code in (401, 403)

    # Staff session can view image
    client.force_authenticate(user=staff)
    img_resp = client.get(image_url)
    assert img_resp.status_code == 200
    assert img_resp["Content-Type"] == "image/jpeg"
    assert WorkerSnapshot.objects.count() == 1


@pytest.mark.django_db
def test_unfold_admin_registration_and_actions():
    for model in (
        WorkerFleetPolicy,
        WorkerProviderPolicy,
        WorkerInstance,
        WorkerAccountState,
        WorkerCommand,
        WorkerSnapshot,
        ProviderRoundHistory,
        WorkerPolicyAuditLog,
    ):
        assert model in admin.site._registry

    user = get_user_model().objects.create_superuser("adminuser", "a@example.com", "pw123456")
    worker = WorkerInstance.objects.create(worker_id="vps-admin-1", status="ONLINE")
    policy = WorkerFleetPolicy.objects.create()

    policy_admin = admin.site._registry[WorkerFleetPolicy]
    assert "Step 1: ₦50.00" in policy_admin.live_schedule_preview(policy)
    assert policy_admin.max_ladder_exposure_preview(policy) == "₦18200.00"

    worker_admin = admin.site._registry[WorkerInstance]
    rf = RequestFactory()
    request = rf.post("/admin/")
    request.user = user
    from django.contrib.messages.storage.fallback import FallbackStorage
    request.session = {}
    request._messages = FallbackStorage(request)

    qs = WorkerInstance.objects.filter(pk=worker.pk)
    with patch("worker_fleet.admin.publish_fleet_event"):
        worker_admin.action_ping_worker(request, qs)
        worker_admin.action_capture_all_snapshots(request, qs)
        worker_admin.action_force_fleet_pause(request, qs)
        worker_admin.action_emergency_stop(request, qs)

    worker.refresh_from_db()
    assert worker.is_emergency_stopped is True
    assert set(WorkerCommand.objects.values_list("command_type", flat=True)) == {
        "PING_WORKER",
        "CAPTURE_SNAPSHOT",
        "FORCE_FLEET_PAUSE",
        "EMERGENCY_STOP",
    }

    ProviderRoundHistory.objects.create(
        provider="bcgame", game="crash", round_id="CSV-1", crash_multiplier=Decimal("1.88")
    )
    round_admin = admin.site._registry[ProviderRoundHistory]
    csv_resp = round_admin.export_as_csv(request, ProviderRoundHistory.objects.all())
    assert csv_resp["Content-Type"] == "text/csv"
    assert b"CSV-1" in csv_resp.content


@pytest.mark.django_db
def test_check_worker_health_dry_run_and_cooldown():
    WorkerFleetPolicy.objects.create(worker_offline_threshold_sec=45)
    worker = WorkerInstance.objects.create(
        worker_id="vps-health-1",
        status="ONLINE",
        last_heartbeat_at=timezone.now() - timedelta(seconds=120),
    )
    WorkerAccountState.objects.create(
        worker=worker,
        provider="ilotbet",
        state="STALE_FEED",
    )

    out1 = StringIO()
    call_command("check_worker_health", "--dry-run", "--cooldown-sec", "600", stdout=out1)
    assert "[DRY-RUN ALERT]" in out1.getvalue()
    assert "heartbeat stale" in out1.getvalue()
    assert "ilotbet in STALE_FEED" in out1.getvalue()
    assert "triggered=1" in out1.getvalue()

    worker.refresh_from_db()
    assert worker.status == "OFFLINE"

    # Second run inside cooldown suppresses duplicate alert
    out2 = StringIO()
    call_command("check_worker_health", "--dry-run", "--cooldown-sec", "600", stdout=out2)
    assert "[SUPPRESSED]" in out2.getvalue()
    assert "suppressed=1" in out2.getvalue()

    # After cooldown expires, alert fires again
    worker.last_alert_sent_at = timezone.now() - timedelta(seconds=700)
    worker.save(update_fields=["last_alert_sent_at"])
    out3 = StringIO()
    call_command("check_worker_health", "--dry-run", "--cooldown-sec", "600", stdout=out3)
    assert "[DRY-RUN ALERT]" in out3.getvalue()
    assert "triggered=1" in out3.getvalue()


@pytest.mark.django_db
def test_dashboard_endpoints_auth_overview_commands_and_snapshot(settings, tmp_path):
    settings.TERBET_WORKER_API_TOKEN = WORKER_TOKEN
    settings.PRIVATE_MEDIA_ROOT = tmp_path
    user_model = get_user_model()
    normal_user = user_model.objects.create_user("normal", "n@example.com", "pw123456")
    staff = user_model.objects.create_superuser("ops", "ops@example.com", "pw123456")

    WorkerFleetPolicy.objects.create(
        name="Live Policy",
        fleet_daily_stop_loss=Decimal("25000.00"),
        max_fleet_daily_stop_loss=Decimal("25000.00"),
        fleet_daily_profit_target=Decimal("4000.00"),
    )
    worker = WorkerInstance.objects.create(
        worker_id="vps-dash-1",
        hostname="contabo-01",
        git_commit="def5678",
        config_version=1,
        status="ONLINE",
        last_heartbeat_at=timezone.now(),
        cpu_pct=Decimal("22.50"),
        ram_used_mb=1420,
        disk_used_pct=Decimal("18.10"),
        uptime_sec=7200,
    )
    WorkerAccountState.objects.create(
        worker=worker,
        provider="bcgame",
        mode="PAPER",
        tab1_game="crash",
        tab2_game="game_2",
        balance_ngn=Decimal("50000.00"),
        daily_pnl_ngn=Decimal("-1500.00"),
        state="OBSERVING",
        tab1_ws_age_sec=Decimal("1.10"),
        tab2_ws_age_sec=Decimal("2.30"),
    )
    snap = WorkerSnapshot.objects.create(
        worker=worker,
        provider="bcgame",
        game="crash",
        trigger_reason="MANUAL",
        image=SimpleUploadedFile("d.jpg", VALID_JPEG_BYTES, content_type="image/jpeg"),
    )

    client = APIClient()
    overview_url = reverse("worker-dashboard-overview")
    cmd_url = reverse("worker-dashboard-commands")
    token_url = reverse("worker-dashboard-realtime-token")
    img_url = reverse("worker-dashboard-snapshot-image", kwargs={"snapshot_id": snap.pk})

    # Unauthenticated & non-staff blocked (worker bearer token also rejected on dashboard endpoints)
    assert client.get(overview_url).status_code == 401
    assert client.get(overview_url, **_worker_headers()).status_code == 401
    client.force_authenticate(user=normal_user)
    assert client.get(overview_url).status_code == 403
    assert client.post(cmd_url, {"worker_id": "vps-dash-1", "command_type": "PING_WORKER"}, format="json").status_code == 403
    assert client.get(img_url).status_code == 403

    # Staff admin can read overview, issue command, fetch token, and read snapshot JPEG
    client.force_authenticate(user=staff)
    ov = client.get(overview_url)
    assert ov.status_code == 200
    body = ov.json()
    assert body["policy"]["effective_fleet_daily_stop_loss"] == "25000.00"
    assert body["policy"]["effective_fleet_daily_profit_target"] == "4000.00"
    assert body["fleet_summary"]["exposure_used_ngn"] == "1500.00"
    assert body["workers"][0]["is_online"] is True
    assert body["workers"][0]["computed_status"] == "ONLINE"
    assert body["accounts"][0]["provider"] == "bcgame"
    assert body["snapshots"][0]["image_url"] == img_url

    with patch("worker_fleet.views.publish_fleet_event") as mock_pub:
        cmd_res = client.post(
            cmd_url,
            {"worker_id": "vps-dash-1", "command_type": "PING_WORKER", "payload_json": {"note": "hi"}},
            format="json",
        )
    assert cmd_res.status_code == 201
    assert mock_pub.called
    cmd_id = cmd_res.json()["command_id"]

    # Worker pending-commands endpoint returns the queued command
    worker_client = APIClient()
    pending_res = worker_client.get(
        f"{reverse('worker-commands-pending')}?worker_id=vps-dash-1",
        **_worker_headers(),
    )
    assert pending_res.status_code == 200
    assert any(c["command_id"] == cmd_id for c in pending_res.json()["commands"])

    # Scoped dashboard realtime token grants only terbet:worker-fleet
    tok_res = client.post(token_url, {}, format="json")
    assert tok_res.status_code == 200
    assert tok_res.json()["capability"] == {"terbet:worker-fleet": ["subscribe", "presence"]}

    # Snapshot JPEG served cleanly
    img_res = client.get(img_url)
    assert img_res.status_code == 200
    assert img_res["Content-Type"] == "image/jpeg"
    assert b"".join(img_res.streaming_content).startswith(b"\xff\xd8\xff")


@pytest.mark.django_db
def test_worker_health_endpoint_auth_404_and_status(settings):
    settings.TERBET_WORKER_API_TOKEN = WORKER_TOKEN
    WorkerFleetPolicy.objects.create(worker_offline_threshold_sec=45)
    client = APIClient()

    # Auth enforced (missing / invalid token rejected)
    unknown_url = reverse("worker-health", kwargs={"worker_id": "does-not-exist"})
    assert client.get(unknown_url).status_code == 401
    assert client.get(unknown_url, **_worker_headers("wrong-token")).status_code == 401

    # Unknown worker -> 404
    assert client.get(unknown_url, **_worker_headers()).status_code == 404

    # Online worker with provider summary
    worker = WorkerInstance.objects.create(
        worker_id="terbet-vps-01",
        git_commit="deadbeef1234",
        config_version=3,
        status="ONLINE",
        last_heartbeat_at=timezone.now() - timedelta(seconds=10),
        is_emergency_stopped=False,
    )
    WorkerAccountState.objects.create(
        worker=worker,
        provider="bcgame",
        mode="OBSERVE_ONLY",
        state="OBSERVING",
        auth_ok=True,
    )
    health_url = reverse("worker-health", kwargs={"worker_id": "terbet-vps-01"})
    resp = client.get(health_url, **_worker_headers())
    assert resp.status_code == 200
    body = resp.json()
    assert body["worker_id"] == "terbet-vps-01"
    assert body["status"] == "ONLINE"
    assert body["git_commit"] == "deadbeef1234"
    assert body["config_version"] == 3
    assert body["heartbeat_age_sec"] is not None and body["heartbeat_age_sec"] <= 45
    assert body["is_emergency_stopped"] is False
    assert body["provider_states"] == [
        {"provider": "bcgame", "mode": "OBSERVE_ONLY", "state": "OBSERVING", "auth_ok": True}
    ]

    # Stale heartbeat -> server computes OFFLINE
    worker.last_heartbeat_at = timezone.now() - timedelta(seconds=120)
    worker.save(update_fields=["last_heartbeat_at"])
    resp_off = client.get(health_url, **_worker_headers())
    assert resp_off.status_code == 200
    assert resp_off.json()["status"] == "OFFLINE"
    assert resp_off.json()["heartbeat_age_sec"] > 45


