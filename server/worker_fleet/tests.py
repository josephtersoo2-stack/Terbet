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


@pytest.mark.django_db
def test_dashboard_policy_and_providers_crud_validation_and_audit(settings, django_capture_on_commit_callbacks):
    settings.TERBET_WORKER_API_TOKEN = WORKER_TOKEN
    user_model = get_user_model()
    normal_user = user_model.objects.create_user("sub_user", "s@example.com", "pw123456")
    staff = user_model.objects.create_superuser("boss", "boss@example.com", "pw123456")

    policy_url = reverse("worker-dashboard-policy")
    providers_url = reverse("worker-dashboard-providers")
    client = APIClient()

    # 1. Auth enforcement: unauthenticated, worker bearer token, and non-staff rejected
    assert client.get(policy_url).status_code == 401
    assert client.get(providers_url).status_code == 401
    assert client.get(policy_url, **_worker_headers()).status_code == 401
    assert client.put(providers_url, {"providers": []}, format="json").status_code == 401

    client.force_authenticate(user=normal_user)
    assert client.get(policy_url).status_code == 403
    assert client.put(policy_url, {}, format="json").status_code == 403
    assert client.get(providers_url).status_code == 403
    assert client.put(providers_url, {"providers": []}, format="json").status_code == 403

    # 2. Staff GET when unconfigured returns defaults from terbet_risk_core
    client.force_authenticate(user=staff)
    get_unconf = client.get(policy_url)
    assert get_unconf.status_code == 200
    body0 = get_unconf.json()
    assert body0["configured"] is False
    assert body0["policy"] is None
    assert body0["defaults"]["base_stake"] == "50.00"
    assert body0["defaults"]["max_single_ladder_exposure"] == "18200.00"
    assert len(body0["defaults"]["effective_schedule"]) == 6

    # 3. PUT creates active WorkerFleetPolicy (config_version=1, audit log written, Decimal strings)
    create_payload = dict(body0["defaults"])
    for ro in ("config_version", "updated_by", "updated_at", "effective_schedule", "max_single_ladder_exposure"):
        create_payload.pop(ro, None)
    with patch("worker_fleet.models.publish_fleet_event") as mock_pub:
        with django_capture_on_commit_callbacks(execute=True):
            put_res = client.put(policy_url, create_payload, format="json")
    assert put_res.status_code == 201
    created_policy = put_res.json()["policy"]
    assert put_res.json()["configured"] is True
    assert created_policy["config_version"] == 1
    assert created_policy["base_stake"] == "50.00"
    assert isinstance(created_policy["base_stake"], str)
    assert created_policy["effective_schedule"] == ["50.00", "150.00", "450.00", "1350.00", "4050.00", "12150.00"]
    assert created_policy["max_single_ladder_exposure"] == "18200.00"
    assert WorkerPolicyAuditLog.objects.filter(config_version=1, changed_by="boss").count() == 1
    assert mock_pub.called

    # 4. PATCH updates fields cleanly (config_version=2, schedule recomputed)
    with patch("worker_fleet.models.publish_fleet_event") as mock_pub_patch:
        with django_capture_on_commit_callbacks(execute=True):
            patch_res = client.patch(
                policy_url,
                {"base_stake": "100.00", "progression_multiplier": "2", "max_steps": 5},
                format="json",
            )
    assert patch_res.status_code == 200
    patched_policy = patch_res.json()["policy"]
    assert patched_policy["config_version"] == 2
    assert patched_policy["effective_schedule"] == ["100.00", "200.00", "400.00", "800.00", "1600.00"]
    assert patched_policy["max_single_ladder_exposure"] == "3100.00"
    assert WorkerPolicyAuditLog.objects.filter(config_version=2, changed_by="boss").count() == 1
    assert mock_pub_patch.called

    # 5. Invalid risk combinations return HTTP 400 with field errors
    bad_cap = client.patch(policy_url, {"base_stake": "50.00", "progression_multiplier": "3", "max_steps": 6, "max_single_bet_cap": "5000.00"}, format="json")
    assert bad_cap.status_code == 400
    assert "max_single_bet_cap" in bad_cap.json()

    bad_wd = client.patch(policy_url, {"heartbeat_interval_sec": 30, "worker_offline_threshold_sec": 15}, format="json")
    assert bad_wd.status_code == 400
    assert "worker_offline_threshold_sec" in bad_wd.json()

    bad_cw = client.patch(policy_url, {"cold_wave_observation_window": 3, "cold_wave_min_cold_count": 5}, format="json")
    assert bad_cw.status_code == 400
    assert "cold_wave_min_cold_count" in bad_cw.json()

    # 5b. Entry trigger (< 2.00) and auto cash out (1.50) update independently; <= 1.00 rejected
    sep_res = client.patch(
        policy_url,
        {"trigger_threshold_multiplier": "2.00", "auto_cashout_multiplier": "1.50"},
        format="json",
    )
    assert sep_res.status_code == 200
    sep_pol = sep_res.json()["policy"]
    assert sep_pol["trigger_threshold_multiplier"] == "2.00"
    assert sep_pol["auto_cashout_multiplier"] == "1.50"

    bad_ac = client.patch(policy_url, {"auto_cashout_multiplier": "1.00"}, format="json")
    assert bad_ac.status_code == 400
    assert "auto_cashout_multiplier" in bad_ac.json()

    # 6. GET /dashboard/providers/ fills defaults for all 3 providers
    prov_get = client.get(providers_url)
    assert prov_get.status_code == 200
    provs = prov_get.json()["providers"]
    assert [p["provider"] for p in provs] == ["bcgame", "football", "ilotbet"]
    assert all(p["mode"] == "OBSERVE_ONLY" and p["enabled"] is True for p in provs)

    # 7. PUT /dashboard/providers/ upserts all 3, maps empty strings to None, bumps config_version -> 3
    prov_payload = {
        "providers": [
            {
                "provider": "bcgame",
                "enabled": True,
                "mode": "PAPER",
                "game_1": "crash",
                "game_2": "limbo",
                "override_base_stake": "75.00",
                "override_profit_lock": "",
                "override_account_stop_loss": "   ",
                "override_max_steps": "",
            },
            {
                "provider": "football",
                "enabled": True,
                "mode": "OBSERVE_ONLY",
                "game_1": "super_hero",
                "game_2": "game_2",
                "override_base_stake": "",
                "override_profit_lock": "2000.00",
                "override_account_stop_loss": None,
                "override_max_steps": 5,
            },
            {
                "provider": "ilotbet",
                "enabled": False,
                "mode": "LIVE",
                "game_1": "best_aviator",
                "game_2": "game_2",
                "override_base_stake": None,
                "override_profit_lock": None,
                "override_account_stop_loss": None,
                "override_max_steps": None,
            },
        ]
    }
    with patch("worker_fleet.views.publish_fleet_event") as mock_pub_prov:
        with django_capture_on_commit_callbacks(execute=True):
            prov_put = client.put(providers_url, prov_payload, format="json")
    assert prov_put.status_code == 200
    assert prov_put.json()["config_version"] == 4
    assert mock_pub_prov.called
    saved_map = {p["provider"]: p for p in prov_put.json()["providers"]}
    assert saved_map["bcgame"]["mode"] == "PAPER"
    assert saved_map["bcgame"]["override_base_stake"] == "75.00"
    assert saved_map["bcgame"]["override_profit_lock"] is None
    assert saved_map["bcgame"]["override_account_stop_loss"] is None
    assert saved_map["bcgame"]["override_max_steps"] is None
    assert saved_map["football"]["override_max_steps"] == 5
    assert saved_map["ilotbet"]["enabled"] is False
    assert saved_map["ilotbet"]["mode"] == "LIVE"
    assert WorkerProviderPolicy.objects.count() == 3
    assert WorkerPolicyAuditLog.objects.filter(config_version=4, changed_by="boss").count() == 1


@pytest.mark.django_db
def test_optional_game2_and_five_game_roster(settings):
    settings.TERBET_WORKER_API_TOKEN = WORKER_TOKEN
    staff = get_user_model().objects.create_superuser("ops_p1", "p1@example.com", "pw123456")
    client = APIClient()
    client.force_authenticate(user=staff)
    providers_url = reverse("worker-dashboard-providers")

    # Defaults reflect the active 5-game roster (bcgame single-tab)
    resp = client.get(providers_url)
    assert resp.status_code == 200
    by_id = {p["provider"]: p for p in resp.json()["providers"]}
    assert (by_id["bcgame"]["game_1"], by_id["bcgame"]["game_2"]) == ("crash", "")
    assert (by_id["football"]["game_1"], by_id["football"]["game_2"]) == ("super_hero", "aviator")
    assert (by_id["ilotbet"]["game_1"], by_id["ilotbet"]["game_2"]) == ("best_aviator", "aviator")

    # Blank game_2, whitespace game_2, and null game_2 save cleanly as ""
    payload = {
        "providers": [
            {"provider": "bcgame", "enabled": True, "mode": "OBSERVE_ONLY", "game_1": "crash", "game_2": ""},
            {"provider": "football", "enabled": True, "mode": "PAPER", "game_1": "super_hero", "game_2": "aviator"},
            {"provider": "ilotbet", "enabled": True, "mode": "PAPER", "game_1": "best_aviator", "game_2": "aviator"},
        ]
    }
    put_res = client.put(providers_url, payload, format="json")
    assert put_res.status_code == 200, put_res.json()
    bc = WorkerProviderPolicy.objects.get(provider="bcgame")
    assert bc.game_2 == ""

    # Null/whitespace game_2 also normalized to ""
    put_null = client.put(
        providers_url,
        {"providers": [{"provider": "bcgame", "enabled": True, "mode": "OBSERVE_ONLY", "game_1": "crash", "game_2": None}]},
        format="json",
    )
    assert put_null.status_code == 200
    assert WorkerProviderPolicy.objects.get(provider="bcgame").game_2 == ""

    # Blank game_1 rejected with 400
    bad_g1 = client.put(
        providers_url,
        {"providers": [{"provider": "bcgame", "enabled": True, "mode": "OBSERVE_ONLY", "game_1": "   ", "game_2": ""}]},
        format="json",
    )
    assert bad_g1.status_code == 400
    assert "game_1" in str(bad_g1.json())


@pytest.mark.django_db
def test_encrypted_provider_proxy_settings_and_secret_separation(settings, django_capture_on_commit_callbacks):
    from cryptography.fernet import Fernet

    settings.TERBET_WORKER_API_TOKEN = WORKER_TOKEN
    staff = get_user_model().objects.create_superuser("proxy_admin", "pa@example.com", "pw123456")
    staff_client = APIClient()
    staff_client.force_authenticate(user=staff)

    worker_client = APIClient()
    worker_client.credentials(HTTP_AUTHORIZATION=f"Bearer {WORKER_TOKEN}")

    policy_url = reverse("worker-dashboard-policy")
    providers_url = reverse("worker-dashboard-providers")
    parse_url = reverse("worker-dashboard-parse-proxy")
    config_url = reverse("worker-config")
    overview_url = reverse("worker-dashboard-overview")

    # Seed active fleet policy so config_version bumps and audit logs record cleanly
    defaults_payload = staff_client.get(policy_url).json()["defaults"]
    defaults_payload["base_stake"] = "50.00"
    seed_res = staff_client.put(policy_url, defaults_payload, format="json")
    assert seed_res.status_code in (200, 201), seed_res.json()

    # 1. Deploy-order guard: unset encryption key still allows non-proxy saves
    settings.TERBET_PROXY_ENCRYPTION_KEY = ""
    non_proxy_res = staff_client.put(
        providers_url,
        {"providers": [{"provider": "bcgame", "enabled": True, "mode": "PAPER", "game_1": "crash", "game_2": ""}]},
        format="json",
    )
    assert non_proxy_res.status_code == 200, non_proxy_res.json()

    # Saving a real proxy password with unset key MUST fail loudly (never store plaintext)
    missing_key_res = staff_client.put(
        providers_url,
        {
            "providers": [
                {
                    "provider": "bcgame",
                    "enabled": True,
                    "mode": "PAPER",
                    "game_1": "crash",
                    "game_2": "",
                    "proxy_enabled": True,
                    "proxy_server": "http://ng-proxy.example.com:8080",
                    "proxy_username": "acct_user_secret",
                    "proxy_password": "super-secret-password-1",
                }
            ]
        },
        format="json",
    )
    assert missing_key_res.status_code == 400
    assert "super-secret-password-1" not in WorkerProviderPolicy.objects.get(provider="bcgame").proxy_password_encrypted

    # 2. Quick-paste parser supports both formats and rejects authenticated SOCKS5
    p1 = staff_client.post(parse_url, {"raw": "http://nguser:ngpass@10.20.30.40:8080"}, format="json")
    assert p1.status_code == 200
    assert p1.json() == {"server": "http://10.20.30.40:8080", "username": "nguser", "password": "ngpass"}

    p2 = staff_client.post(parse_url, {"raw": "10.20.30.40:9090:nguser2:ngpass:with:colon"}, format="json")
    assert p2.status_code == 200
    assert p2.json() == {
        "server": "http://10.20.30.40:9090",
        "username": "nguser2",
        "password": "ngpass:with:colon",
    }

    p_socks = staff_client.post(parse_url, {"raw": "socks5://u:p@10.20.30.40:1080"}, format="json")
    assert p_socks.status_code == 400

    # 3. With encryption key set, encrypt password, reject authenticated socks5://, never leak to staff/Ably/audit
    settings.TERBET_PROXY_ENCRYPTION_KEY = Fernet.generate_key().decode("ascii")

    bad_socks_save = staff_client.put(
        providers_url,
        {
            "providers": [
                {
                    "provider": "bcgame",
                    "enabled": True,
                    "mode": "PAPER",
                    "game_1": "crash",
                    "game_2": "",
                    "proxy_enabled": True,
                    "proxy_server": "socks5://ng.example.com:1080",
                    "proxy_username": "u",
                    "proxy_password": "p",
                }
            ]
        },
        format="json",
    )
    assert bad_socks_save.status_code == 400

    secret_pw = "UltraSecretProxyPw!99"
    secret_user = "ng_res_session_xyz"
    with patch("worker_fleet.views.publish_fleet_event") as mock_pub:
        with django_capture_on_commit_callbacks(execute=True):
            save_res = staff_client.put(
                providers_url,
                {
                    "providers": [
                        {
                            "provider": "bcgame",
                            "enabled": True,
                            "mode": "PAPER",
                            "game_1": "crash",
                            "game_2": "",
                            "proxy_enabled": True,
                            "proxy_server": "http://ng-proxy.example.com:8080",
                            "proxy_username": secret_user,
                            "proxy_password": secret_pw,
                            "proxy_bypass": "127.0.0.1,localhost",
                        }
                    ]
                },
                format="json",
            )
    assert save_res.status_code == 200, save_res.json()
    bc = WorkerProviderPolicy.objects.get(provider="bcgame")
    assert bc.proxy_password_encrypted != ""
    assert secret_pw not in bc.proxy_password_encrypted
    assert bc.proxy_updated_at is not None

    # Ably broadcast contains zero proxy secrets
    for call in mock_pub.call_args_list:
        assert secret_pw not in str(call)
        assert secret_user not in str(call)

    # Audit log redacts username and password
    audit_blob = " ".join(str(a.diff_json) for a in WorkerPolicyAuditLog.objects.all())
    assert secret_pw not in audit_blob
    assert secret_user not in audit_blob
    assert "password rotated" in audit_blob

    # Staff GET /dashboard/providers/ and /overview/ NEVER leak encrypted or plaintext secret
    dash_get = staff_client.get(providers_url)
    assert dash_get.status_code == 200
    assert secret_pw not in str(dash_get.json())
    assert bc.proxy_password_encrypted not in str(dash_get.json())
    bc_dash = {p["provider"]: p for p in dash_get.json()["providers"]}["bcgame"]
    assert bc_dash["proxy_configured"] is True
    assert bc_dash["has_proxy_password"] is True
    assert "proxy_password" not in bc_dash
    assert "proxy_password_encrypted" not in bc_dash

    ov_get = staff_client.get(overview_url)
    assert ov_get.status_code == 200
    assert secret_pw not in str(ov_get.json())
    assert bc.proxy_password_encrypted not in str(ov_get.json())

    # 4. Worker GET /worker/config/ decrypts strictly for valid bearer token
    bad_worker = APIClient()
    bad_worker.credentials(HTTP_AUTHORIZATION="Bearer wrong-token")
    assert bad_worker.get(config_url).status_code in (401, 403)

    worker_cfg = worker_client.get(config_url)
    assert worker_cfg.status_code == 200
    bc_worker = {p["provider"]: p for p in worker_cfg.json()["providers"]}["bcgame"]
    assert bc_worker["proxy"] == {
        "enabled": True,
        "server": "http://ng-proxy.example.com:8080",
        "username": secret_user,
        "password": secret_pw,
        "bypass": "127.0.0.1,localhost",
    }

    # 5. Blank proxy_password preserves existing encrypted password
    keep_res = staff_client.put(
        providers_url,
        {
            "providers": [
                {
                    "provider": "bcgame",
                    "enabled": True,
                    "mode": "PAPER",
                    "game_1": "crash",
                    "game_2": "",
                    "proxy_enabled": True,
                    "proxy_server": "http://ng-proxy.example.com:8080",
                    "proxy_username": secret_user,
                    "proxy_password": "",
                    "proxy_bypass": "127.0.0.1,localhost",
                }
            ]
        },
        format="json",
    )
    assert keep_res.status_code == 200
    bc.refresh_from_db()
    assert bc.proxy_password_encrypted != ""
    assert worker_client.get(config_url).json()["providers"][0]["proxy"]["password"] == secret_pw

    # 6. clear_proxy_password=True wipes ciphertext
    clear_res = staff_client.put(
        providers_url,
        {
            "providers": [
                {
                    "provider": "bcgame",
                    "enabled": True,
                    "mode": "PAPER",
                    "game_1": "crash",
                    "game_2": "",
                    "proxy_enabled": True,
                    "proxy_server": "http://ng-proxy.example.com:8080",
                    "proxy_username": "",
                    "clear_proxy_password": True,
                }
            ]
        },
        format="json",
    )
    assert clear_res.status_code == 200
    bc.refresh_from_db()
    assert bc.proxy_password_encrypted == ""
    assert bc.has_proxy_password is False


@pytest.mark.django_db
def test_login_session_lifecycle_one_time_claim_and_guards(settings, django_capture_on_commit_callbacks):
    from datetime import timedelta
    from cryptography.fernet import Fernet
    from django.utils import timezone
    from worker_fleet.models import WorkerLoginSession

    settings.TERBET_WORKER_API_TOKEN = WORKER_TOKEN
    settings.TERBET_PROXY_ENCRYPTION_KEY = Fernet.generate_key().decode("ascii")
    settings.TERBET_VNC_PUBLIC_WSS_URL = "wss://vnc.tersoo.name.ng/websockify"

    worker = WorkerInstance.objects.create(
        worker_id="login-worker-01",
        status="ONLINE",
        last_heartbeat_at=timezone.now(),
    )
    WorkerAccountState.objects.create(
        worker=worker,
        provider="ilotbet",
        mode="PAPER",
        tab1_game="best_aviator",
        tab2_game="aviator",
        active_step=2,
        state="IN_LADDER",
    )

    staff = get_user_model().objects.create_superuser("login_admin", "la@example.com", "pw123456")
    regular = get_user_model().objects.create_user("viewer", "v@example.com", "pw123456")

    anon_client = APIClient()
    reg_client = APIClient()
    reg_client.force_authenticate(user=regular)
    staff_client = APIClient()
    staff_client.force_authenticate(user=staff)
    worker_client = APIClient()
    worker_client.credentials(HTTP_AUTHORIZATION=f"Bearer {WORKER_TOKEN}")

    start_url = reverse("worker-dashboard-login-session", kwargs={"provider": "ilotbet"})
    close_url = reverse("worker-dashboard-login-session-close", kwargs={"provider": "ilotbet"})

    # 1. Auth enforcement
    assert anon_client.post(start_url).status_code in (401, 403)
    assert reg_client.post(start_url).status_code in (401, 403)

    # 2. Active open ladder blocks login without force_pause=true (HTTP 409)
    conflict_ladder = staff_client.post(start_url, {"force_pause": False}, format="json")
    assert conflict_ladder.status_code == 409

    # 3. Starting with force_pause=true succeeds, returns ws_url ONCE, never leaks raw token to Ably/command/GET
    with patch("worker_fleet.views.publish_fleet_event") as mock_pub:
        with django_capture_on_commit_callbacks(execute=True):
            started = staff_client.post(start_url, {"force_pause": True}, format="json")
    assert started.status_code == 201, started.json()
    body = started.json()
    session_id = body["session_id"]
    ws_url = body["ws_url"]
    assert ws_url.startswith("wss://vnc.tersoo.name.ng/websockify?token=")
    raw_token = ws_url.split("token=", 1)[1]
    assert len(raw_token) >= 20

    # Raw token MUST NOT appear in WorkerCommand or Ably publish payload or DB plaintext
    cmd = WorkerCommand.objects.filter(command_type="START_LOGIN_SESSION").first()
    assert cmd is not None
    assert raw_token not in str(cmd.payload_json)
    assert raw_token not in str(mock_pub.call_args_list)
    db_sess = WorkerLoginSession.objects.get(session_id=session_id)
    assert db_sess.token_encrypted != ""
    assert raw_token not in db_sess.token_encrypted
    assert raw_token != db_sess.token_hash

    # GET status never exposes token, token_hash, or token_encrypted
    status_get = staff_client.get(start_url)
    assert status_get.status_code == 200
    assert raw_token not in str(status_get.json())
    assert db_sess.token_hash not in str(status_get.json())
    assert db_sess.token_encrypted not in str(status_get.json())

    # Duplicate active session on same provider returns HTTP 409
    dup = staff_client.post(start_url, {"force_pause": True}, format="json")
    assert dup.status_code == 409

    # 4. Atomic one-time worker claim requires worker bearer token and wipes token_encrypted immediately
    claim_url = reverse("worker-login-session-claim", kwargs={"session_id": session_id})
    status_url = reverse("worker-login-session-status", kwargs={"session_id": session_id})
    assert anon_client.post(claim_url).status_code in (401, 403)
    assert staff_client.post(claim_url).status_code in (401, 403)

    claim1 = worker_client.post(claim_url)
    assert claim1.status_code == 200
    assert claim1.json()["token"] == raw_token
    db_sess.refresh_from_db()
    assert db_sess.claimed_at is not None
    assert db_sess.token_encrypted == ""

    # Second claim MUST be rejected with HTTP 409
    claim2 = worker_client.post(claim_url)
    assert claim2.status_code == 409

    # Status updates work and close endpoint dispatches STOP_LOGIN_SESSION
    st_ready = worker_client.post(status_url, {"status": "READY", "status_note": "display :103"}, format="json")
    assert st_ready.status_code == 200
    assert st_ready.json()["session"]["status"] == "READY"

    with patch("worker_fleet.views.publish_fleet_event") as mock_pub_close:
        with django_capture_on_commit_callbacks(execute=True):
            closed_res = staff_client.post(close_url, {}, format="json")
    assert closed_res.status_code == 200
    assert closed_res.json()["session"]["status"] == "CLOSING"
    assert WorkerCommand.objects.filter(command_type="STOP_LOGIN_SESSION").exists()
    assert mock_pub_close.called

    # Claiming a CLOSING session returns HTTP 410
    assert worker_client.post(claim_url).status_code == 410

    st_closed = worker_client.post(
        status_url,
        {"status": "CLOSED", "auth_verified": True, "status_note": "ok"},
        format="json",
    )
    assert st_closed.status_code == 200
    assert st_closed.json()["session"]["auth_verified"] is True
    assert st_closed.json()["session"]["closed_at"] is not None

    # 5. Expiry check wipes unclaimed token_encrypted and returns HTTP 410 on claim
    start2 = staff_client.post(
        reverse("worker-dashboard-login-session", kwargs={"provider": "bcgame"}),
        {},
        format="json",
    )
    assert start2.status_code == 201
    sid2 = start2.json()["session_id"]
    WorkerLoginSession.objects.filter(session_id=sid2).update(
        expires_at=timezone.now() - timedelta(seconds=5)
    )
    expired_claim = worker_client.post(reverse("worker-login-session-claim", kwargs={"session_id": sid2}))
    assert expired_claim.status_code == 410
    s2 = WorkerLoginSession.objects.get(session_id=sid2)
    assert s2.status == "EXPIRED"
    assert s2.token_encrypted == ""


@pytest.mark.django_db
def test_tab_telemetry_and_launcher_commands(settings):
    settings.TERBET_WORKER_API_TOKEN = "worker-secret-ops"
    staff = get_user_model().objects.create_user(
        username="ops_staff", password="pw", is_staff=True
    )
    staff_client = APIClient()
    staff_client.force_authenticate(user=staff)

    worker_client = APIClient()
    worker_client.credentials(HTTP_AUTHORIZATION="Bearer worker-secret-ops")

    # 1. Heartbeat saves tab_telemetry_json cleanly
    hb_res = worker_client.post(
        reverse("worker-heartbeat"),
        {
            "worker_id": "vps-ops-01",
            "status": "ONLINE",
            "accounts": [
                {
                    "provider": "football",
                    "mode": "OBSERVE_ONLY",
                    "tab1_game": "super_hero",
                    "tab2_game": "aviator",
                    "auth_ok": True,
                    "balance_ngn": "40.00",
                    "state": "OBSERVING",
                    "tab_telemetry_json": {
                        "super_hero": {
                            "game": "super_hero",
                            "browser_running": True,
                            "game_open": True,
                            "ws_connected": True,
                            "ws_frame_count": 12,
                            "panel_ready": True,
                            "panel_status": "READY",
                            "rounds_captured": 3,
                            "last_multiplier": "1.58",
                        }
                    },
                }
            ],
        },
        format="json",
    )
    assert hb_res.status_code == 200

    ov = staff_client.get(reverse("worker-dashboard-overview"))
    assert ov.status_code == 200
    acc = ov.json()["accounts"][0]
    assert acc["tab_telemetry_json"]["super_hero"]["panel_status"] == "READY"
    assert acc["tab_telemetry_json"]["super_hero"]["ws_frame_count"] == 12

    # 2. All 4 new lifecycle commands accepted by dashboard command endpoint
    cmd_url = reverse("worker-dashboard-commands")
    for ctype, payload in [
        ("LAUNCH_BROWSERS", {"providers": [{"provider": "football", "game_1": "super_hero", "game_2": "aviator"}]}),
        ("SETUP_PANELS", {"sync_config": True}),
        ("START_WORKING", {"manual_resume_approved": True}),
        ("STOP_PROVIDER", {"provider": "football"}),
    ]:
        res = staff_client.post(
            cmd_url,
            {"worker_id": "vps-ops-01", "command_type": ctype, "payload_json": payload},
            format="json",
        )
        assert res.status_code == 201, f"{ctype} failed: {res.content}"
        assert res.json()["command_type"] == ctype


@pytest.mark.django_db
def test_dashboard_feeds_and_exports():
    import json

    staff = get_user_model().objects.create_user(
        username="feed_staff", password="pw", is_staff=True
    )
    regular = get_user_model().objects.create_user(
        username="feed_user", password="pw", is_staff=False
    )

    ProviderRoundHistory.objects.create(
        provider="football", game="super_hero", round_id="5776744", crash_multiplier=Decimal("1.00")
    )
    ProviderRoundHistory.objects.create(
        provider="football", game="super_hero", round_id="5776745", crash_multiplier=Decimal("2.45")
    )
    ProviderRoundHistory.objects.create(
        provider="bcgame", game="crash", round_id="88001", crash_multiplier=Decimal("1.83")
    )

    feeds_url = reverse("worker-dashboard-feeds")
    export_url = reverse("worker-dashboard-feeds-export")

    anon = APIClient()
    assert anon.get(feeds_url).status_code in (401, 403)
    assert anon.get(export_url).status_code in (401, 403)

    non_staff = APIClient()
    non_staff.force_authenticate(user=regular)
    assert non_staff.get(feeds_url).status_code == 403
    assert non_staff.get(export_url).status_code == 403

    staff_client = APIClient()
    staff_client.force_authenticate(user=staff)

    res = staff_client.get(feeds_url, {"provider": "football", "game": "super_hero"})
    assert res.status_code == 200
    body = res.json()
    assert body["total_matching"] == 2
    assert len(body["summary"]) == 2
    assert body["rounds"][0]["crash_multiplier"] in ("2.45", "1.00")

    # CSV export
    csv_res = staff_client.get(export_url, {"export_format": "csv", "provider": "bcgame"})
    assert csv_res.status_code == 200
    assert "text/csv" in csv_res["Content-Type"]
    assert "attachment;" in csv_res["Content-Disposition"]
    csv_text = b"".join(csv_res.streaming_content).decode("utf-8")
    assert "provider,game,round_id,crash_multiplier" in csv_text
    assert "bcgame,crash,88001,1.83" in csv_text
    assert "super_hero" not in csv_text

    # JSON export
    json_res = staff_client.get(export_url, {"export_format": "json", "provider": "football"})
    assert json_res.status_code == 200
    assert "application/json" in json_res["Content-Type"]
    payload = json.loads(json_res.content.decode("utf-8"))
    assert payload["count"] == 2
    assert all(r["provider"] == "football" for r in payload["rounds"])

    # Invalid format rejected
    assert staff_client.get(export_url, {"export_format": "xml"}).status_code == 400


@pytest.mark.django_db
def test_dashboard_set_mode_persists_provider_policy_and_validates():
    staff = get_user_model().objects.create_superuser("ops_mode", "m@example.com", "pw123456")
    policy = WorkerFleetPolicy.objects.create(name="Mode Test Policy", config_version=1, is_active=True)
    worker = WorkerInstance.objects.create(worker_id="terbet-mode-01", hostname="vps", git_commit="abc")
    prov = WorkerProviderPolicy.objects.create(provider="bcgame", game_1="crash", game_2="", mode="OBSERVE_ONLY", enabled=True)
    WorkerAccountState.objects.create(worker=worker, provider="bcgame", mode="OBSERVE_ONLY", tab1_game="crash", tab2_game="")

    client = APIClient()
    client.force_authenticate(user=staff)
    cmd_url = reverse("worker-dashboard-commands")

    # Invalid provider / mode rejected
    assert client.post(cmd_url, {"worker_id": "terbet-mode-01", "command_type": "SET_MODE", "payload_json": {"provider": "bad", "mode": "PAPER"}}, format="json").status_code == 400
    assert client.post(cmd_url, {"worker_id": "terbet-mode-01", "command_type": "SET_MODE", "payload_json": {"provider": "bcgame", "mode": "YOLO"}}, format="json").status_code == 400

    # Valid SET_MODE persists mode, updates account row, bumps config_version, and logs audit entry
    with patch("worker_fleet.views.publish_fleet_event"):
        res = client.post(
            cmd_url,
            {"worker_id": "terbet-mode-01", "command_type": "SET_MODE", "payload_json": {"provider": "bcgame", "mode": "PAPER"}},
            format="json",
        )
    assert res.status_code == 201
    prov.refresh_from_db()
    policy.refresh_from_db()
    assert prov.mode == "PAPER"
    assert policy.config_version == 2
    assert WorkerAccountState.objects.get(worker=worker, provider="bcgame").mode == "PAPER"
    assert WorkerPolicyAuditLog.objects.filter(policy=policy, config_version=2, changed_by="ops_mode").count() == 1


@pytest.mark.django_db
def test_stopped_providers_reconciled_on_heartbeat_and_stop_ack(settings):
    settings.TERBET_WORKER_API_TOKEN = WORKER_TOKEN
    worker = WorkerInstance.objects.create(worker_id="terbet-stop-01", hostname="vps", git_commit="abc")
    WorkerAccountState.objects.create(
        worker=worker,
        provider="football",
        mode="OBSERVE_ONLY",
        tab1_game="super_hero",
        tab2_game="aviator",
        state="OBSERVING",
        tab_telemetry_json={"super_hero": {"browser_running": True, "panel_ready": True, "state": "OBSERVING"}},
    )
    WorkerAccountState.objects.create(
        worker=worker,
        provider="ilotbet",
        mode="OBSERVE_ONLY",
        tab1_game="best_aviator",
        tab2_game="aviator",
        state="OBSERVING",
        tab_telemetry_json={"best_aviator": {"browser_running": True, "panel_ready": False, "state": "OBSERVING"}},
    )
    client = APIClient()
    # 1. Heartbeat omitting football marks football STOPPED immediately
    hb = client.post(
        reverse("worker-heartbeat"),
        {
            "worker_id": "terbet-stop-01",
            "hostname": "vps",
            "git_commit": "abc",
            "config_version": 1,
            "status": "ONLINE",
            "accounts": [
                {
                    "provider": "ilotbet",
                    "mode": "OBSERVE_ONLY",
                    "tab1_game": "best_aviator",
                    "tab2_game": "aviator",
                    "auth_ok": True,
                    "proxy_exit_ip": "",
                    "balance_ngn": "100.00",
                    "daily_pnl_ngn": "0.00",
                    "active_step": 0,
                    "state": "OBSERVING",
                    "tab_telemetry_json": {"best_aviator": {"browser_running": True, "state": "OBSERVING"}},
                }
            ],
        },
        format="json",
        **_worker_headers(),
    )
    assert hb.status_code == 200
    fb = WorkerAccountState.objects.get(worker=worker, provider="football")
    assert fb.state == "STOPPED"
    assert fb.tab_telemetry_json["super_hero"]["browser_running"] is False
    assert fb.tab_telemetry_json["super_hero"]["panel_status"] == "STOPPED"

    # 2. STOP_PROVIDER ACK immediately marks ilotbet STOPPED even before next heartbeat
    cmd = WorkerCommand.objects.create(
        worker=worker,
        command_type="STOP_PROVIDER",
        payload_json={"provider": "ilotbet"},
        status="PENDING",
    )
    ack = client.post(
        reverse("worker-commands-ack"),
        {
            "worker_id": "terbet-stop-01",
            "command_id": str(cmd.command_id),
            "status": "ACKED",
            "ack_payload": {"provider": "ilotbet", "stopped": True},
        },
        format="json",
        **_worker_headers(),
    )
    assert ack.status_code == 200
    il = WorkerAccountState.objects.get(worker=worker, provider="ilotbet")
    assert il.state == "STOPPED"
    assert il.tab_telemetry_json["best_aviator"]["browser_running"] is False


@pytest.mark.django_db
def test_dashboard_odds_streaks_gap_detection_breakeven_and_export():
    staff = get_user_model().objects.create_superuser("ops_str", "s@example.com", "pw123456")
    WorkerFleetPolicy.objects.create(name="Streak Policy", max_steps=3, base_stake=Decimal("10.00"), progression_multiplier=Decimal("3"), is_active=True)

    # Mock rows (must be excluded by default)
    ProviderRoundHistory.objects.create(provider="ilotbet", game="best_aviator", round_id="dr-il-1", crash_multiplier=Decimal("1.01"), receive_ts="2026-12-30T01:00:00+00:00")
    ProviderRoundHistory.objects.create(provider="bcgame", game="crash", round_id="dr2-bc-1", crash_multiplier=Decimal("1.01"), receive_ts="2026-12-30T01:00:00+00:00")

    # Real sequence on bcgame/crash:
    # 100 (1.10), 101 (1.20), 102 (1.40) -> 103 (2.10) => BROKEN_EVEN len=3
    # GAP jump 103 -> 110
    # 110 (1.05), 111 (1.15) -> 112 (1.60) => BROKEN_EVEN len=2
    # 113 (1.12) => ONGOING len=1
    seq = [
        ("100", "1.10", "2026-12-30T02:00:00+00:00"),
        ("101", "1.20", "2026-12-30T02:00:15+00:00"),
        ("102", "1.40", "2026-12-30T02:00:30+00:00"),
        ("103", "2.10", "2026-12-30T02:00:45+00:00"),
        ("110", "1.05", "2026-12-30T02:05:00+00:00"),
        ("111", "1.15", "2026-12-30T02:05:15+00:00"),
        ("112", "1.60", "2026-12-30T02:05:30+00:00"),
        ("113", "1.12", "2026-12-30T02:05:45+00:00"),
    ]
    for rid, mult, ts in seq:
        ProviderRoundHistory.objects.create(provider="bcgame", game="crash", round_id=rid, crash_multiplier=Decimal(mult), receive_ts=ts)

    client = APIClient()
    streaks_url = reverse("worker-dashboard-streaks")
    export_url = reverse("worker-dashboard-streaks-export")
    assert client.get(streaks_url).status_code == 401

    client.force_authenticate(user=staff)
    assert client.get(streaks_url, {"threshold": "1.00"}).status_code == 400

    res = client.get(streaks_url, {"threshold": "1.50"})
    assert res.status_code == 200
    body = res.json()
    assert body["timezone"] == "Africa/Lagos"
    assert body["overview"]["total_rounds"] == 8  # mock rows excluded!
    assert body["overview"]["cold_rounds"] == 6
    assert body["overview"]["max_streak"] == 3
    assert body["overview"]["gap_count"] == 1
    assert body["overview"]["break_even_count"] == 2
    gs = body["game_summaries"][0]
    assert gs["current_streak"] == 1
    assert gs["current_streak_multipliers"] == ["1.12"]
    assert gs["last_streak"]["status"] == "ONGOING"
    assert gs["last_streak"]["multipliers"] == ["1.12"]
    assert body["streaks"][0]["status"] == "ONGOING"
    assert body["streaks"][1]["length"] == 2 and body["streaks"][1]["break_even_multiplier"] == "1.60"
    assert body["streaks"][2]["length"] == 3 and body["streaks"][2]["break_even_multiplier"] == "2.10"
    assert [e["multiplier"] for e in body["streaks"][2]["round_entries"]] == ["1.10", "1.20", "1.40"]
    assert [e["round_id"] for e in body["streaks"][2]["round_entries"]] == ["100", "101", "102"]
    assert body["overview"]["matching_cold_events"] == 6
    assert [e["round_id"] for e in body["cold_events"]] == ["113", "111", "110", "102", "101", "100"]
    assert body["cold_events"][0]["run_index"] == 1 and body["cold_events"][0]["run_status"] == "ONGOING"
    assert body["cold_events"][3]["run_index"] == 3 and body["cold_events"][3]["break_even_multiplier"] == "2.10"

    # CSV export
    csv_res = client.get(export_url, {"threshold": "1.50", "provider": "bcgame"})
    assert csv_res.status_code == 200
    csv_text = b"".join(csv_res.streaming_content).decode("utf-8")
    assert "streak_length" in csv_text
    assert "BROKEN_EVEN" in csv_text
    assert "2.10" in csv_text


