"""Phase 3 tests: VncTokenFile atomic 0600 permissions, strict teardown order, proxy passthrough, and idle timeout."""

from __future__ import annotations

import asyncio
from datetime import datetime, timedelta, timezone
from pathlib import Path
import stat
from types import SimpleNamespace
from unittest.mock import AsyncMock

import pytest

from worker.login_session import LoginSessionManager, VncTokenFile
from worker.proxy import ResolvedProxy


def test_vnc_token_file_format_and_0600_mode(tmp_path: Path):
    token_path = tmp_path / "run" / "vnc_tokens"
    store = VncTokenFile(token_path)

    store.upsert("tok-alpha", 5911)
    assert token_path.exists()
    mode = stat.S_IMODE(token_path.stat().st_mode)
    assert mode == 0o600
    assert token_path.read_text(encoding="utf-8") == "tok-alpha: 127.0.0.1:5911\n"

    # Replacing same port swaps token cleanly
    store.upsert("tok-beta", 5911)
    assert token_path.read_text(encoding="utf-8") == "tok-beta: 127.0.0.1:5911\n"

    # Second provider port coexists cleanly
    store.upsert("tok-gamma", 5912)
    lines = token_path.read_text(encoding="utf-8").splitlines()
    assert "tok-beta: 127.0.0.1:5911" in lines
    assert "tok-gamma: 127.0.0.1:5912" in lines

    store.remove("tok-beta")
    assert token_path.read_text(encoding="utf-8") == "tok-gamma: 127.0.0.1:5912\n"
    assert stat.S_IMODE(token_path.stat().st_mode) == 0o600


@pytest.mark.asyncio
async def test_login_session_strict_teardown_order_and_proxy_passthrough(tmp_path: Path):
    token_path = tmp_path / "vnc_tokens"
    events: list[str] = []
    captured_proxy: dict[str, ResolvedProxy] = {}

    class _FakeDjango:
        def __init__(self) -> None:
            self.statuses: list[tuple[str, str, bool | None]] = []

        async def claim_login_session(self, session_id: str) -> dict:
            events.append(f"claim:{session_id}")
            now = datetime.now(timezone.utc)
            return {
                "session_id": session_id,
                "provider": "ilotbet",
                "token": "one-time-tok-99",
                "expires_at": (now + timedelta(minutes=10)).isoformat(),
                "connect_deadline": (now + timedelta(seconds=90)).isoformat(),
            }

        async def update_login_session_status(
            self,
            session_id: str,
            status: str,
            *,
            auth_verified: bool | None = None,
            status_note: str | None = None,
        ) -> dict:
            self.statuses.append((status, status_note or "", auth_verified))
            events.append(f"status:{status}")
            return {}

    fake_django = _FakeDjango()
    ng_proxy = ResolvedProxy(
        source="db",
        server="http://102.89.1.1:8080",
        username="nguser",
        password="ngsecretpassword",
        bypass="127.0.0.1",
    )

    class _FakeLoginCtx:
        async def close(self) -> None:
            events.append("close_login_chromium")

    async def _spawn_xvfb(display: int):
        events.append(f"spawn_xvfb:{display}")
        return SimpleNamespace(name=f"xvfb:{display}")

    async def _spawn_x11vnc(display: int, port: int):
        events.append(f"spawn_x11vnc:{display}:{port}")
        return SimpleNamespace(name=f"x11vnc:{port}")

    async def _stop_proc(proc, name: str) -> None:
        events.append(f"stop_proc:{name}")

    async def _launch_login_ctx(provider: str, profile_dir: Path, resolved_proxy: ResolvedProxy, display: int, url: str):
        captured_proxy["resolved"] = resolved_proxy
        events.append(f"launch_login_chromium:{provider}:{display}")
        return _FakeLoginCtx()

    async def _close_worker_ctx(provider: str) -> None:
        events.append(f"close_worker_ctx:{provider}")

    async def _relaunch_worker_ctx(provider: str) -> bool:
        events.append(f"relaunch_worker_ctx:{provider}")
        return True

    async def _verify_session(provider: str) -> tuple[bool, str]:
        events.append(f"verify_session:{provider}")
        return True, "logged_in currency=NGN"

    mgr = LoginSessionManager(
        profiles_dir=tmp_path / "profiles",
        token_file=token_path,
        django_client=fake_django,
        resolve_proxy=lambda _p: ng_proxy,
        close_worker_context=_close_worker_ctx,
        relaunch_worker_context=_relaunch_worker_ctx,
        verify_provider_session=_verify_session,
        spawn_xvfb=_spawn_xvfb,
        spawn_x11vnc=_spawn_x11vnc,
        stop_process=_stop_proc,
        launch_login_context=_launch_login_ctx,
    )

    res = await mgr.start_session(session_id="sess-1", provider="ilotbet")
    assert res["status"] == "READY"
    assert res["display"] == 103
    assert captured_proxy["resolved"] == ng_proxy
    assert token_path.read_text(encoding="utf-8") == "one-time-tok-99: 127.0.0.1:5913\n"
    assert events.index("close_worker_ctx:ilotbet") < events.index("launch_login_chromium:ilotbet:103")

    # Instrument token removal into events so exact teardown order is asserted
    orig_remove = mgr.token_store.remove

    def _tracked_remove(token: str) -> None:
        events.append(f"remove_token:{token}")
        orig_remove(token)

    mgr.token_store.remove = _tracked_remove  # type: ignore[method-assign]
    events.clear()

    stopped = await mgr.stop_session(provider="ilotbet", session_id="sess-1")
    assert stopped is True
    assert token_path.read_text(encoding="utf-8") == ""

    assert events == [
        "remove_token:one-time-tok-99",
        "stop_proc:x11vnc:ilotbet",
        "close_login_chromium",
        "stop_proc:xvfb:ilotbet",
        "relaunch_worker_ctx:ilotbet",
        "verify_session:ilotbet",
        "status:CLOSED",
    ]
    assert fake_django.statuses[-1][0] == "CLOSED"
    assert fake_django.statuses[-1][2] is True


@pytest.mark.asyncio
async def test_login_session_idle_expiry_auto_teardown(tmp_path: Path):
    token_path = tmp_path / "vnc_tokens"
    statuses: list[str] = []

    class _FakeDjango:
        async def claim_login_session(self, session_id: str) -> dict:
            now = datetime.now(timezone.utc)
            return {
                "session_id": session_id,
                "provider": "bcgame",
                "token": "exp-tok-1",
                "expires_at": (now + timedelta(milliseconds=150)).isoformat(),
                "connect_deadline": (now + timedelta(seconds=10)).isoformat(),
            }

        async def update_login_session_status(self, _sid: str, status: str, **_kw) -> dict:
            statuses.append(status)
            return {}

    relaunch = AsyncMock(return_value=True)
    mgr = LoginSessionManager(
        profiles_dir=tmp_path / "profiles",
        token_file=token_path,
        django_client=_FakeDjango(),
        resolve_proxy=lambda _p: ResolvedProxy(source="direct"),
        close_worker_context=AsyncMock(return_value=None),
        relaunch_worker_context=relaunch,
        spawn_xvfb=AsyncMock(return_value=SimpleNamespace()),
        spawn_x11vnc=AsyncMock(return_value=SimpleNamespace()),
        stop_process=AsyncMock(return_value=None),
        launch_login_context=AsyncMock(return_value=SimpleNamespace(close=AsyncMock())),
    )

    await mgr.start_session(session_id="sess-exp", provider="bcgame")
    assert mgr.has_active_session("bcgame") is True
    await asyncio.sleep(1.3)
    assert mgr.has_active_session("bcgame") is False
    assert token_path.read_text(encoding="utf-8") == ""
    assert "EXPIRED" in statuses
    assert relaunch.await_count == 1
