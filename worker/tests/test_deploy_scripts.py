"""Unit tests for Phase 5 deployment scripts: verify_deploy_health.py and safe_daily_restart.sh."""

from __future__ import annotations

from decimal import Decimal
import http.server
import json
import os
from pathlib import Path
import socketserver
import subprocess
import sys
import threading

from worker.persistence import BetJournalRepository, SqliteDatabase

REPO_ROOT = Path(__file__).resolve().parents[2]
VERIFY_SCRIPT = REPO_ROOT / "deploy" / "verify_deploy_health.py"
RESTART_SCRIPT = REPO_ROOT / "deploy" / "safe_daily_restart.sh"
SECRET_TOKEN = "super-secret-health-token-do-not-leak"


class _HealthMockServer:
    def __init__(self, payload: dict, status_code: int = 200) -> None:
        self.payload = payload
        self.status_code = status_code
        self.received_auth: str | None = None
        parent = self

        class Handler(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                parent.received_auth = self.headers.get("Authorization")
                body = json.dumps(parent.payload).encode("utf-8")
                self.send_response(parent.status_code)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def log_message(self, *args):
                pass

        self._httpd = socketserver.TCPServer(("127.0.0.1", 0), Handler)
        self.port = self._httpd.server_address[1]
        self._thread = threading.Thread(target=self._httpd.serve_forever, daemon=True)

    def __enter__(self) -> _HealthMockServer:
        self._thread.start()
        return self

    def __exit__(self, *args: object) -> None:
        self._httpd.shutdown()
        self._httpd.server_close()


def _run_verify(port: int, expected_commit: str, *, token: str = SECRET_TOKEN, timeout: int = 2) -> subprocess.CompletedProcess:
    env = os.environ.copy()
    env["TERBET_WORKER_API_TOKEN"] = token
    return subprocess.run(
        [
            sys.executable,
            str(VERIFY_SCRIPT),
            "--api-base-url",
            f"http://127.0.0.1:{port}",
            "--worker-id",
            "terbet-vps-01",
            "--expected-commit",
            expected_commit,
            "--timeout",
            str(timeout),
            "--interval",
            "0.2",
        ],
        env=env,
        capture_output=True,
        text=True,
        timeout=15,
    )


def test_verify_deploy_health_success_stale_offline_and_no_secret_leak():
    ok_payload = {
        "worker_id": "terbet-vps-01",
        "status": "ONLINE",
        "git_commit": "abcdef123456",
        "heartbeat_age_sec": 5.2,
    }
    with _HealthMockServer(ok_payload) as srv:
        res = _run_verify(srv.port, "abcdef123456")
        assert res.returncode == 0
        assert "OK:" in res.stdout
        assert SECRET_TOKEN not in res.stdout
        assert SECRET_TOKEN not in res.stderr
        assert srv.received_auth == f"Bearer {SECRET_TOKEN}"

    # Stale commit -> exit 1
    with _HealthMockServer(ok_payload) as srv:
        res = _run_verify(srv.port, "999999999999", timeout=1)
        assert res.returncode == 1
        assert "git_commit" in res.stderr
        assert SECRET_TOKEN not in res.stdout
        assert SECRET_TOKEN not in res.stderr

    # OFFLINE status -> exit 1
    offline_payload = {**ok_payload, "status": "OFFLINE", "heartbeat_age_sec": 90.0}
    with _HealthMockServer(offline_payload) as srv:
        res = _run_verify(srv.port, "abcdef123456", timeout=1)
        assert res.returncode == 1
        assert "OFFLINE" in res.stderr
        assert SECRET_TOKEN not in res.stdout
        assert SECRET_TOKEN not in res.stderr


def test_safe_daily_restart_dry_run_guards(tmp_path: Path):
    db_path = tmp_path / "worker.db"
    with SqliteDatabase(db_path) as db:
        # 1. Idle DB -> restart permitted
        res_idle = subprocess.run(
            ["bash", str(RESTART_SCRIPT), "--db", str(db_path), "--dry-run"],
            capture_output=True,
            text=True,
            timeout=10,
        )
        assert res_idle.returncode == 0
        assert "restart permitted" in res_idle.stdout

        # 2. Open ladder -> restart blocked
        db.upsert_ladder(
            ladder_id="L-OPEN-1",
            provider="bcgame",
            game="crash",
            current_step=2,
            total_staked_ngn=Decimal("200.00"),
            status="OPEN",
        )
        res_open = subprocess.run(
            ["bash", str(RESTART_SCRIPT), "--db", str(db_path), "--dry-run"],
            capture_output=True,
            text=True,
            timeout=10,
        )
        assert res_open.returncode == 0
        assert "SKIPPED" in res_open.stdout
        assert "open_ladders=1" in res_open.stdout

        # 3. Closed ladder but SUBMITTING/UNKNOWN bet -> restart still blocked
        db.upsert_ladder(
            ladder_id="L-OPEN-1",
            provider="bcgame",
            game="crash",
            current_step=2,
            total_staked_ngn=Decimal("200.00"),
            status="CLOSED",
        )
        journal = BetJournalRepository(db)
        journal.prepare(
            idempotency_key="ik-sub-guard",
            ladder_id="L-OPEN-1",
            provider="bcgame",
            game="crash",
            round_id="R-55",
            step=2,
            stake_ngn=Decimal("150.00"),
        )
        journal.mark_submitting("ik-sub-guard")

        res_sub = subprocess.run(
            ["bash", str(RESTART_SCRIPT), "--db", str(db_path), "--dry-run"],
            capture_output=True,
            text=True,
            timeout=10,
        )
        assert res_sub.returncode == 0
        assert "SKIPPED" in res_sub.stdout
        assert "unresolved_bets=1" in res_sub.stdout
