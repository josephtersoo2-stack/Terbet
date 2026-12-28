"""Full E2E tests: real Django HTTP server + real worker/main.py + Apostate Xvfb + SIGKILL recovery."""

from __future__ import annotations

import asyncio
from datetime import datetime, timedelta, timezone
from decimal import Decimal
import json
import os
from pathlib import Path
import signal
import socket
import sqlite3
import subprocess
import sys
import time
import urllib.error
import urllib.request
import uuid

import pytest

from terbet_risk_core import (
    BackendCeilings,
    JournalStatus,
    RiskConfig,
    TabState,
    resolve_effective_config,
)
from worker.comms.ably_client import AblyFleetClient, NoopAblyTransport
from worker.config import RemoteConfigBundle, apply_hot_reload
from worker.persistence import BetJournalRepository, SqliteDatabase
from worker.tests.mock_providers import ALL_GAMES, MockProviderServer

REPO_ROOT = Path(__file__).resolve().parents[2]
SERVER_DIR = REPO_ROOT / "server"
WORKER_TOKEN = "e2e-worker-secret-token-phase4"
ADMIN_USER = "e2e_admin"
ADMIN_PASS = "E2eAdminPass123!"
WORKER_ID = "terbet-e2e-01"
JPEG_MAGIC = b"\xff\xd8\xff"


def _free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


def _server_python() -> str:
    env_py = os.environ.get("TERBET_SERVER_PYTHON")
    if env_py:
        return env_py
    candidate = Path("/tmp/terbet-p4-server/bin/python")
    if candidate.exists():
        return str(candidate)
    return sys.executable


def _http_json(
    method: str,
    url: str,
    *,
    headers: dict[str, str] | None = None,
    payload: dict | None = None,
    timeout: float = 5.0,
) -> tuple[int, dict]:
    data = json.dumps(payload).encode("utf-8") if payload is not None else None
    req_headers = {"Accept": "application/json", **(headers or {})}
    if data is not None:
        req_headers["Content-Type"] = "application/json"
    req = urllib.request.Request(url, data=data, method=method, headers=req_headers)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as resp:
            return resp.status, json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as exc:
        body = exc.read().decode("utf-8", errors="replace")
        try:
            parsed = json.loads(body)
        except Exception:
            parsed = {"raw": body}
        return exc.code, parsed


def _http_bytes(url: str, *, headers: dict[str, str] | None = None, timeout: float = 5.0) -> tuple[int, bytes]:
    req = urllib.request.Request(url, method="GET", headers=headers or {})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return resp.status, resp.read()


def _wait_sync(predicate, *, timeout: float = 20.0, interval: float = 0.25, desc: str = "condition") -> None:
    deadline = time.monotonic() + timeout
    last_err: Exception | None = None
    while time.monotonic() < deadline:
        try:
            if predicate():
                return
        except Exception as exc:
            last_err = exc
        time.sleep(interval)
    raise AssertionError(f"Timed out waiting for {desc} (last_err={last_err})")


async def _wait_async(predicate, *, timeout: float = 30.0, interval: float = 0.25, desc: str = "condition") -> None:
    deadline = time.monotonic() + timeout
    last_err: Exception | None = None
    while time.monotonic() < deadline:
        try:
            res = await asyncio.to_thread(predicate)
            if res:
                return
        except Exception as exc:
            last_err = exc
        await asyncio.sleep(interval)
    raise AssertionError(f"Timed out waiting for {desc} (last_err={last_err})")


def _django_env(db_path: Path, media_dir: Path) -> dict[str, str]:
    env = os.environ.copy()
    env.update(
        {
            "DJANGO_SETTINGS_MODULE": "terbet_backend.settings",
            "DJANGO_ALLOWED_HOSTS": "127.0.0.1,localhost,testserver",
            "DJANGO_SECRET_KEY": "e2e-test-secret-key-not-for-prod",
            "TERBET_WORKER_API_TOKEN": WORKER_TOKEN,
            "PRIVATE_MEDIA_ROOT": str(media_dir),
            "REALTIME_DRIVER": "noop",
            "PYTHONUNBUFFERED": "1",
        }
    )
    # Override SQLite path via inline startup wrapper (keeps settings.py untouched)
    env["E2E_DB_PATH"] = str(db_path)
    return env


def _bootstrap_django_db(server_py: str, db_path: Path, media_dir: Path) -> None:
    script = f"""
import os, django
from pathlib import Path
os.environ['DJANGO_SETTINGS_MODULE'] = 'terbet_backend.settings'
django.setup()
from django.conf import settings
from django.db import connections
settings.DATABASES['default']['NAME'] = Path(r'{db_path}')
connections.databases['default']['NAME'] = str(Path(r'{db_path}'))
connections.close_all()
settings.PRIVATE_MEDIA_ROOT = Path(r'{media_dir}')
from django.core.management import call_command
call_command('migrate', '--noinput', verbosity=0)
from django.contrib.auth import get_user_model
from worker_fleet.models import WorkerFleetPolicy, WorkerProviderPolicy
User = get_user_model()
if not User.objects.filter(username='{ADMIN_USER}').exists():
    User.objects.create_superuser('{ADMIN_USER}', 'admin@example.com', '{ADMIN_PASS}')
WorkerFleetPolicy.objects.create(
    name='E2E Fast Policy',
    heartbeat_interval_sec=1,
    worker_offline_threshold_sec=10,
    ws_stale_threshold_sec=30,
    connection_overlay_threshold_sec=15,
    max_tab_reload_attempts=2,
    reload_cooldown_sec=5,
)
for p, g1, g2 in [('bcgame', 'crash', 'game_2'), ('football', 'super_hero', 'game_2'), ('ilotbet', 'best_aviator', 'game_2')]:
    WorkerProviderPolicy.objects.create(provider=p, enabled=True, mode='PAPER', game_1=g1, game_2=g2)
print('SEED_OK')
"""
    res = subprocess.run(
        [server_py, "-c", script],
        cwd=str(SERVER_DIR),
        env=_django_env(db_path, media_dir),
        capture_output=True,
        text=True,
        timeout=45,
    )
    assert res.returncode == 0 and "SEED_OK" in res.stdout, f"stdout={res.stdout} stderr={res.stderr}"


def _start_django_server(server_py: str, port: int, db_path: Path, media_dir: Path) -> subprocess.Popen:
    runner = f"""
import os, django
from pathlib import Path
os.environ['DJANGO_SETTINGS_MODULE'] = 'terbet_backend.settings'
django.setup()
from django.conf import settings
from django.db import connections
settings.DATABASES['default']['NAME'] = Path(r'{db_path}')
connections.databases['default']['NAME'] = str(Path(r'{db_path}'))
connections.close_all()
settings.PRIVATE_MEDIA_ROOT = Path(r'{media_dir}')
from django.core.servers.basehttp import WSGIServer, WSGIRequestHandler, get_internal_wsgi_application
app = get_internal_wsgi_application()
class QuietHandler(WSGIRequestHandler):
    def log_message(self, format, *args):
        pass
httpd = WSGIServer(('127.0.0.1', {port}), QuietHandler)
httpd.set_app(app)
print('DJANGO_READY', flush=True)
httpd.serve_forever()
"""
    proc = subprocess.Popen(
        [server_py, "-c", runner],
        cwd=str(SERVER_DIR),
        env=_django_env(db_path, media_dir),
        stdout=subprocess.PIPE,
        stderr=subprocess.PIPE,
        text=True,
    )
    assert proc.stdout is not None
    line = proc.stdout.readline().strip()
    assert line == "DJANGO_READY", f"Django server failed to start: {line!r} stderr={proc.stderr.read() if proc.stderr else ''}"
    return proc


def _stop_proc(proc: subprocess.Popen, *, sig: int = signal.SIGTERM, timeout: float = 10.0) -> int:
    if proc.poll() is not None:
        return proc.returncode
    os.kill(proc.pid, sig)
    try:
        return proc.wait(timeout=timeout)
    except subprocess.TimeoutExpired:
        os.kill(proc.pid, signal.SIGKILL)
        return proc.wait(timeout=5)


def _query_django_db(server_py: str, db_path: Path, media_dir: Path, expr: str) -> str:
    code = f"""
import os, json, django
from pathlib import Path
os.environ['DJANGO_SETTINGS_MODULE'] = 'terbet_backend.settings'
django.setup()
from django.conf import settings
from django.db import connections
settings.DATABASES['default']['NAME'] = Path(r'{db_path}')
connections.databases['default']['NAME'] = str(Path(r'{db_path}'))
connections.close_all()
from worker_fleet.models import ProviderRoundHistory, WorkerEventSync, WorkerCommand, WorkerInstance, WorkerAccountState, WorkerSnapshot
{expr}
"""
    res = subprocess.run(
        [server_py, "-c", code],
        cwd=str(SERVER_DIR),
        env=_django_env(db_path, media_dir),
        capture_output=True,
        text=True,
        timeout=20,
    )
    assert res.returncode == 0, f"stdout={res.stdout} stderr={res.stderr}"
    return res.stdout.strip()


def _start_worker_subprocess(
    *,
    django_port: int,
    mock_port: int,
    worker_db: Path,
    profiles_dir: Path,
) -> subprocess.Popen:
    env = os.environ.copy()
    env.update(
        {
            "PYTHONPATH": str(REPO_ROOT),
            "TERBET_WORKER_ID": WORKER_ID,
            "TERBET_API_BASE_URL": f"http://127.0.0.1:{django_port}",
            "TERBET_WORKER_API_TOKEN": WORKER_TOKEN,
            "TERBET_PROFILES_DIR": str(profiles_dir),
            "TERBET_DB_PATH": str(worker_db),
            "TERBET_GIT_COMMIT": "phase4e2e",
            "TERBET_HEADLESS": "false",
            "TERBET_MOCK_BASE_URL": f"http://127.0.0.1:{mock_port}",
            "TERBET_COMMAND_POLL_INTERVAL_SEC": "0.4",
            "TERBET_OUTBOX_FLUSH_INTERVAL_SEC": "0.5",
            "TERBET_OUTBOX_BACKOFF_SEC": "1",
            "PYTHONUNBUFFERED": "1",
        }
    )
    return subprocess.Popen(
        [sys.executable, "-m", "worker.main"],
        cwd=str(REPO_ROOT),
        env=env,
        stdout=subprocess.PIPE,
        stderr=subprocess.STDOUT,
        text=True,
    )


def test_hot_reload_and_ably_throttle_and_replay_protection(tmp_path: Path):
    """Fast unit verification for safe hot-reload semantics, tick throttling, and command replay guard."""
    def _bundle(version: int, base_stake: str, fleet_sl: str) -> RemoteConfigBundle:
        rc = RiskConfig.from_dict({"base_stake": base_stake, "fleet_daily_stop_loss": fleet_sl})
        bc = BackendCeilings.from_dict({"max_fleet_daily_stop_loss": fleet_sl})
        eff = resolve_effective_config(rc, bc, config_version=version)
        return RemoteConfigBundle(
            config_version=version,
            policy_name="Test",
            updated_at="2026-12-28T00:00:00Z",
            risk_config=rc,
            backend_ceilings=bc,
            effective_config=eff,
            watchdog_config=__import__("terbet_risk_core").WatchdogConfig(),
            cold_wave_policy=__import__("terbet_risk_core").ColdWavePolicy(),
            providers={},
        )

    b1 = _bundle(1, "50.00", "37000.00")
    b_looser = _bundle(2, "100.00", "37000.00")
    b_tighter = _bundle(3, "50.00", "20000.00")

    # Stake change defers when a bet is in flight
    applied, deferred = apply_hot_reload(current_bundle=b1, incoming_bundle=b_looser, has_active_in_flight_bet=True)
    assert deferred is True
    assert applied.config_version == 1

    # Tighter stop-loss ceiling applies immediately even during an in-flight bet
    applied2, deferred2 = apply_hot_reload(current_bundle=b1, incoming_bundle=b_tighter, has_active_in_flight_bet=True)
    assert deferred2 is False
    assert applied2.effective_config.fleet_daily_stop_loss == Decimal("20000.00")

    async def _check_ably():
        with SqliteDatabase(tmp_path / "ably.db") as db:
            transport = NoopAblyTransport()
            client = AblyFleetClient(worker_id=WORKER_ID, db=db, transport=transport, tick_throttle_sec=1.0)
            executed: list[str] = []

            async def _cmd_handler(cmd):
                executed.append(cmd["command_id"])
                return "ACKED", {"ok": True}

            await client.start(on_command=_cmd_handler, on_config_updated=lambda _d: asyncio.sleep(0))

            # Tick throttling: 2nd tick inside 1s is dropped
            assert await client.publish_multiplier_tick(
                provider="bcgame", game="crash", round_id="R1", multiplier="1.20", state="OBSERVING", ws_age_sec="0.1", now_monotonic=10.0
            ) is True
            assert await client.publish_multiplier_tick(
                provider="bcgame", game="crash", round_id="R1", multiplier="1.30", state="OBSERVING", ws_age_sec="0.2", now_monotonic=10.5
            ) is False
            assert await client.publish_multiplier_tick(
                provider="bcgame", game="crash", round_id="R1", multiplier="1.40", state="OBSERVING", ws_age_sec="0.3", now_monotonic=11.1
            ) is True

            # Replay protection & expiry rejection
            cid = str(uuid.uuid4())
            cmd = {"command_id": cid, "worker_id": WORKER_ID, "command_type": "PING_WORKER"}
            res1 = await client.process_command(cmd)
            res2 = await client.process_command(cmd)
            assert res1 is not None and res1[0] == "ACKED"
            assert res2 is None
            assert executed == [cid]

            exp_cmd = {
                "command_id": str(uuid.uuid4()),
                "worker_id": WORKER_ID,
                "command_type": "PING_WORKER",
                "expires_at": (datetime.now(timezone.utc) - timedelta(seconds=30)).isoformat(),
            }
            exp_res = await client.process_command(exp_cmd)
            assert exp_res is not None and exp_res[0] == "EXPIRED"
            await client.close()

    asyncio.run(_check_ably())


@pytest.mark.asyncio
async def test_real_django_worker_apostate_and_sigkill_recovery(tmp_path: Path):
    """End-to-end test: real Django HTTP + real worker/main.py + Apostate Xvfb + SIGKILL crash recovery."""
    server_py = _server_python()
    django_db = tmp_path / "django.sqlite3"
    media_dir = tmp_path / "private_media"
    media_dir.mkdir()
    worker_db = tmp_path / "worker.db"
    profiles_dir = tmp_path / "profiles"
    django_port = _free_port()
    base_api = f"http://127.0.0.1:{django_port}/terbet-api/v1"

    _bootstrap_django_db(server_py, django_db, media_dir)
    django_proc = _start_django_server(server_py, django_port, django_db, media_dir)
    worker_proc: subprocess.Popen | None = None
    worker_proc_2: subprocess.Popen | None = None

    async with MockProviderServer() as mock:
        try:
            # Authenticate as staff admin (dashboard JWT — NEVER using worker bearer token)
            code, login = _http_json(
                "POST",
                f"{base_api}/admin-api/auth/login/",
                payload={"username": ADMIN_USER, "password": ADMIN_PASS},
            )
            assert code == 200, login
            admin_headers = {"Authorization": f"Bearer {login['access']}"}

            # Start real worker/main.py subprocess
            worker_proc = _start_worker_subprocess(
                django_port=django_port,
                mock_port=mock.port,
                worker_db=worker_db,
                profiles_dir=profiles_dir,
            )

            # 1. Wait for worker ONLINE heartbeat with all 3 providers / 6 tabs
            def _worker_online() -> bool:
                c, ov = _http_json("GET", f"{base_api}/worker/dashboard/overview/", headers=admin_headers)
                if c != 200 or not ov["workers"]:
                    return False
                w = ov["workers"][0]
                return w["worker_id"] == WORKER_ID and w["is_online"] is True and len(ov["accounts"]) == 3

            await _wait_async(_worker_online, timeout=45.0, desc="worker ONLINE heartbeat")
            await mock.wait_for_all_ws(ALL_GAMES, timeout=15.0)

            # 2. Push rounds on all 6 games -> verify outbox sync to ProviderRoundHistory
            for p, g in ALL_GAMES:
                await mock.push_round(p, g, "E2E-R1", "2.40")
                await mock.push_round(p, g, "E2E-R1", "2.40")  # duplicate

            def _rounds_synced() -> bool:
                out = _query_django_db(server_py, django_db, media_dir, "print(ProviderRoundHistory.objects.count())")
                return int(out) == 6

            await _wait_async(_rounds_synced, timeout=15.0, desc="6 unique rounds synced to ProviderRoundHistory")

            # 3. PING_WORKER command -> ACKED with round_trip_ms stored in WorkerCommand
            c, ping_cmd = await asyncio.to_thread(
                lambda: _http_json(
                    "POST",
                    f"{base_api}/worker/dashboard/commands/",
                    headers=admin_headers,
                    payload={"worker_id": WORKER_ID, "command_type": "PING_WORKER"},
                )
            )
            assert c == 201, ping_cmd
            ping_id = ping_cmd["command_id"]

            def _cmd_acked(cid: str) -> bool:
                _, ov = _http_json("GET", f"{base_api}/worker/dashboard/overview/", headers=admin_headers)
                match = next((x for x in ov["commands"] if x["command_id"] == cid), None)
                return bool(match and match["status"] == "ACKED" and match["round_trip_ms"] is not None)

            await _wait_async(lambda: _cmd_acked(ping_id), timeout=15.0, desc="PING_WORKER ACK")

            # 4. CAPTURE_SNAPSHOT -> real Apostate JPEG uploaded & served via dashboard endpoint
            c, snap_cmd = await asyncio.to_thread(
                lambda: _http_json(
                    "POST",
                    f"{base_api}/worker/dashboard/commands/",
                    headers=admin_headers,
                    payload={"worker_id": WORKER_ID, "command_type": "CAPTURE_SNAPSHOT", "payload_json": {"provider": "bcgame", "game": "crash"}},
                )
            )
            assert c == 201, snap_cmd
            snap_cmd_id = snap_cmd["command_id"]
            await _wait_async(lambda: _cmd_acked(snap_cmd_id), timeout=20.0, desc="CAPTURE_SNAPSHOT ACK")

            _, ov = await asyncio.to_thread(
                lambda: _http_json("GET", f"{base_api}/worker/dashboard/overview/", headers=admin_headers)
            )
            assert len(ov["snapshots"]) >= 1
            snap_url = f"http://127.0.0.1:{django_port}{ov['snapshots'][0]['image_url']}"
            img_status, img_bytes = await asyncio.to_thread(lambda: _http_bytes(snap_url, headers=admin_headers))
            assert img_status == 200
            assert img_bytes.startswith(JPEG_MAGIC)
            assert len(img_bytes) <= 512 * 1024

            # 5. Simulated Django outage -> queue locally in SQLite WAL -> restart Django -> flush with zero duplicates
            _stop_proc(django_proc, sig=signal.SIGTERM)
            await mock.push_round("bcgame", "crash", "E2E-OUTAGE-1", "3.10")
            await mock.push_round("ilotbet", "best_aviator", "E2E-OUTAGE-2", "1.85")
            await asyncio.sleep(1.5)

            django_proc = await asyncio.to_thread(_start_django_server, server_py, django_port, django_db, media_dir)

            def _outage_flushed() -> bool:
                out = _query_django_db(server_py, django_db, media_dir, "print(ProviderRoundHistory.objects.count())")
                return int(out) == 8

            await _wait_async(_outage_flushed, timeout=20.0, desc="outage rounds flushed to Django")

            # 6. Inject in-flight SUBMITTING bet journal row + SIGKILL worker subprocess
            with SqliteDatabase(worker_db) as wdb:
                journal = BetJournalRepository(wdb)
                wdb.upsert_ladder(
                    ladder_id="L-CRASH-1",
                    provider="bcgame",
                    game="crash",
                    current_step=1,
                    total_staked_ngn=Decimal("50.00"),
                    status="OPEN",
                )
                journal.prepare(
                    idempotency_key="ik-sigkill-1",
                    ladder_id="L-CRASH-1",
                    provider="bcgame",
                    game="crash",
                    round_id="R-CRASH",
                    step=1,
                    stake_ngn=Decimal("50.00"),
                    pre_balance_ngn=Decimal("50000.00"),
                )
                journal.mark_submitting("ik-sigkill-1")

            kill_rc = _stop_proc(worker_proc, sig=signal.SIGKILL)
            assert kill_rc == -signal.SIGKILL
            worker_proc = None

            # 7. Boot fresh worker subprocess against same SQLite DB -> must lock bcgame in RECONCILIATION_REQUIRED
            worker_proc_2 = _start_worker_subprocess(
                django_port=django_port,
                mock_port=mock.port,
                worker_db=worker_db,
                profiles_dir=profiles_dir,
            )

            def _bcgame_reconcile_locked() -> bool:
                _, ov2 = _http_json("GET", f"{base_api}/worker/dashboard/overview/", headers=admin_headers)
                acc = next((a for a in ov2["accounts"] if a["provider"] == "bcgame"), None)
                return bool(acc and acc["state"] == TabState.RECONCILIATION_REQUIRED.value)

            await _wait_async(_bcgame_reconcile_locked, timeout=45.0, desc="bcgame locked in RECONCILIATION_REQUIRED after SIGKILL")

            alert_count = int(
                await asyncio.to_thread(
                    _query_django_db,
                    server_py,
                    django_db,
                    media_dir,
                    "print(WorkerEventSync.objects.filter(event_type='reconciliation_alert').count())",
                )
            )
            assert alert_count >= 1

            # RESUME must be REJECTED while unresolved reconciliation exists
            c, resume_cmd = await asyncio.to_thread(
                lambda: _http_json(
                    "POST",
                    f"{base_api}/worker/dashboard/commands/",
                    headers=admin_headers,
                    payload={"worker_id": WORKER_ID, "command_type": "RESUME", "payload_json": {"provider": "bcgame", "manual_resume_approved": True}},
                )
            )
            assert c == 201
            resume_id = resume_cmd["command_id"]

            def _resume_rejected() -> bool:
                _, ov3 = _http_json("GET", f"{base_api}/worker/dashboard/overview/", headers=admin_headers)
                match = next((x for x in ov3["commands"] if x["command_id"] == resume_id), None)
                return bool(match and match["status"] == "REJECTED")

            await _wait_async(_resume_rejected, timeout=15.0, desc="RESUME rejected during RECONCILIATION_REQUIRED")

            # EMERGENCY_STOP persists across restart
            c, estop_cmd = await asyncio.to_thread(
                lambda: _http_json(
                    "POST",
                    f"{base_api}/worker/dashboard/commands/",
                    headers=admin_headers,
                    payload={"worker_id": WORKER_ID, "command_type": "EMERGENCY_STOP"},
                )
            )
            assert c == 201
            await _wait_async(lambda: _cmd_acked(estop_cmd["command_id"]), timeout=15.0, desc="EMERGENCY_STOP ACK")

            _stop_proc(worker_proc_2, sig=signal.SIGTERM)
            worker_proc_2 = None

            with sqlite3.connect(str(worker_db)) as conn:
                val = conn.execute("SELECT value_json FROM worker_kv WHERE key='emergency_stop'").fetchone()
                assert val is not None and json.loads(val[0]) is True

        finally:
            if worker_proc is not None:
                _stop_proc(worker_proc, sig=signal.SIGKILL)
            if worker_proc_2 is not None:
                _stop_proc(worker_proc_2, sig=signal.SIGKILL)
            _stop_proc(django_proc, sig=signal.SIGTERM)
