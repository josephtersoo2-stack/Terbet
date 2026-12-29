"""On-demand embedded noVNC login session manager with strict Chromium/Xvfb teardown ordering."""

from __future__ import annotations

import asyncio
from collections.abc import Awaitable, Callable
from dataclasses import dataclass
from datetime import datetime, timezone
import logging
import os
from pathlib import Path
import subprocess
import tempfile
from typing import Any

import apostate

from worker.providers.shell import DEFAULT_PROVIDER_SHELLS
from worker.proxy import ResolvedProxy, redact_proxy_secrets

logger = logging.getLogger(__name__)

_PROVIDER_DISPLAY_OFFSET: dict[str, int] = {
    "bcgame": 0,   # :101, port 5911
    "football": 1, # :102, port 5912
    "ilotbet": 2,  # :103, port 5913
}


def _parse_iso(raw: str | None) -> datetime | None:
    if not raw:
        return None
    cleaned = raw.strip()
    if cleaned.endswith("Z"):
        cleaned = f"{cleaned[:-1]}+00:00"
    try:
        dt = datetime.fromisoformat(cleaned)
    except ValueError:
        return None
    if dt.tzinfo is None:
        dt = dt.replace(tzinfo=timezone.utc)
    return dt


class VncTokenFile:
    """Atomic 0600 websockify TokenFile writer (`<token>: 127.0.0.1:<port>`)."""

    def __init__(self, path: Path) -> None:
        self.path = Path(path)

    def _read_lines(self) -> list[str]:
        if not self.path.exists():
            return []
        try:
            return [ln.strip() for ln in self.path.read_text(encoding="utf-8").splitlines() if ln.strip()]
        except OSError:
            return []

    def _atomic_write(self, lines: list[str]) -> None:
        self.path.parent.mkdir(parents=True, exist_ok=True)
        content = ("\n".join(lines) + "\n") if lines else ""
        fd, tmp_name = tempfile.mkstemp(prefix=".vnc_tokens_", dir=str(self.path.parent))
        try:
            os.fchmod(fd, 0o600)
            with os.fdopen(fd, "w", encoding="utf-8") as fh:
                fh.write(content)
                fh.flush()
                os.fsync(fh.fileno())
            os.replace(tmp_name, self.path)
            os.chmod(self.path, 0o600)
        except Exception:
            try:
                os.unlink(tmp_name)
            except OSError:
                pass
            raise

    def upsert(self, token: str, port: int) -> None:
        target = f"127.0.0.1:{int(port)}"
        existing = [ln for ln in self._read_lines() if not ln.endswith(f": {target}") and not ln.startswith(f"{token}:")]
        existing.append(f"{token}: {target}")
        self._atomic_write(existing)

    def remove(self, token: str) -> None:
        remaining = [ln for ln in self._read_lines() if not ln.startswith(f"{token}:")]
        self._atomic_write(remaining)


@dataclass
class ActiveLoginSession:
    session_id: str
    provider: str
    token: str
    display: int
    port: int
    expires_at: datetime | None
    connect_deadline: datetime | None
    xvfb_proc: Any = None
    x11vnc_proc: Any = None
    browser_context: Any = None
    watcher_task: asyncio.Task[Any] | None = None
    connected: bool = False


class LoginSessionManager:
    """Coordinates exclusive profile handoff between the worker browser and a temporary noVNC login browser.

    Strict teardown ordering (always executed in this exact sequence):
      1. Remove token from websockify TokenFile immediately (blocks new WS opens).
      2. Stop x11vnc.
      3. Close login Chromium persistent context cleanly and wait for exit (flushes cookies/storage).
      4. Terminate login Xvfb display.
      5. Relaunch provider worker context via ProviderShell, verify session + NGN, report status.
    """

    def __init__(
        self,
        *,
        profiles_dir: Path,
        token_file: Path,
        django_client: Any,
        resolve_proxy: Callable[[str], ResolvedProxy],
        close_worker_context: Callable[[str], Awaitable[None]],
        relaunch_worker_context: Callable[[str], Awaitable[bool]],
        verify_provider_session: Callable[[str], Awaitable[tuple[bool, str]]] | None = None,
        port_base: int = 5911,
        display_base: int = 101,
        cache_dir: Path | None = None,
        spawn_xvfb: Callable[[int], Awaitable[Any]] | None = None,
        spawn_x11vnc: Callable[[int, int], Awaitable[Any]] | None = None,
        stop_process: Callable[[Any, str], Awaitable[None]] | None = None,
        launch_login_context: Callable[[str, Path, ResolvedProxy, int, str], Awaitable[Any]] | None = None,
    ) -> None:
        self.profiles_dir = Path(profiles_dir)
        self.token_store = VncTokenFile(token_file)
        self.django = django_client
        self.resolve_proxy = resolve_proxy
        self.close_worker_context = close_worker_context
        self.relaunch_worker_context = relaunch_worker_context
        self.verify_provider_session = verify_provider_session
        self.port_base = int(port_base)
        self.display_base = int(display_base)
        self.cache_dir = Path(cache_dir) if cache_dir else None

        self._spawn_xvfb = spawn_xvfb or self._default_spawn_xvfb
        self._spawn_x11vnc = spawn_x11vnc or self._default_spawn_x11vnc
        self._stop_process = stop_process or self._default_stop_process
        self._launch_login_context = launch_login_context or self._default_launch_login_context

        self._sessions: dict[str, ActiveLoginSession] = {}
        self._display_lock = asyncio.Lock()
        self._lifecycle_lock = asyncio.Lock()

    @property
    def active_providers(self) -> set[str]:
        return set(self._sessions.keys())

    def has_active_session(self, provider: str) -> bool:
        return provider in self._sessions

    def _display_and_port(self, provider: str) -> tuple[int, int]:
        offset = _PROVIDER_DISPLAY_OFFSET.get(provider, 0)
        return self.display_base + offset, self.port_base + offset

    async def _default_spawn_xvfb(self, display: int) -> subprocess.Popen[bytes]:
        proc = subprocess.Popen(
            ["Xvfb", f":{display}", "-screen", "0", "1280x800x24", "-nolisten", "tcp"],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        await asyncio.sleep(0.6)
        if proc.poll() is not None:
            raise RuntimeError(f"Xvfb :{display} exited immediately with code {proc.returncode}")
        return proc

    async def _default_spawn_x11vnc(self, display: int, port: int) -> subprocess.Popen[bytes]:
        proc = subprocess.Popen(
            [
                "x11vnc",
                "-display",
                f":{display}",
                "-localhost",
                "-rfbport",
                str(port),
                "-nopw",
                "-forever",
                "-shared",
                "-noxdamage",
                "-wait",
                "10",
                "-defer",
                "10",
                "-quiet",
            ],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        await asyncio.sleep(0.5)
        if proc.poll() is not None:
            raise RuntimeError(f"x11vnc :{display} -> {port} exited immediately with code {proc.returncode}")
        return proc

    async def _default_stop_process(self, proc: Any, name: str) -> None:
        if proc is None:
            return
        try:
            if proc.poll() is None:
                proc.terminate()
                try:
                    await asyncio.to_thread(proc.wait, 5)
                except subprocess.TimeoutExpired:
                    proc.kill()
                    await asyncio.to_thread(proc.wait, 3)
        except Exception as exc:
            logger.warning("Failed stopping %s: %s", name, exc)

    async def _default_launch_login_context(
        self,
        provider: str,
        profile_dir: Path,
        resolved_proxy: ResolvedProxy,
        display: int,
        login_url: str,
    ) -> Any:
        profile_dir.mkdir(parents=True, exist_ok=True)
        kwargs: dict[str, Any] = {
            "fingerprint_platform": "windows",
            "timezone": "Africa/Lagos",
            "locale": "en-NG",
            "geoip": resolved_proxy.is_configured,
            "headless": False,
            "args": [
                "--window-position=0,0",
                "--window-size=1280,800",
                "--start-maximized",
                "--disable-infobars",
            ],
            "context_options": {
                "timezone_id": "Africa/Lagos",
                "locale": "en-NG",
                "no_viewport": True,
            },
        }
        pw_proxy = resolved_proxy.to_playwright_proxy()
        if pw_proxy is not None:
            kwargs["proxy"] = pw_proxy
        if self.cache_dir is not None:
            kwargs["cache_dir"] = str(self.cache_dir)

        async with self._display_lock:
            old_display = os.environ.get("DISPLAY")
            os.environ["DISPLAY"] = f":{display}"
            try:
                ctx = await apostate.launch_persistent_context_async(profile_dir, **kwargs)
            finally:
                if old_display is None:
                    os.environ.pop("DISPLAY", None)
                else:
                    os.environ["DISPLAY"] = old_display

        pages = list(ctx.pages)
        page = pages[0] if pages else await ctx.new_page()
        await page.goto(login_url, wait_until="domcontentloaded")
        return ctx

    async def start_session(self, *, session_id: str, provider: str) -> dict[str, Any]:
        """Claim one-time token, hand off profile exclusively, start Xvfb/Chromium/x11vnc, mark READY."""
        pid = provider.strip().lower()
        async with self._lifecycle_lock:
            if pid in self._sessions:
                raise RuntimeError(f"Login session already active for {pid}")

            claim = await self.django.claim_login_session(session_id)
            raw_token = str(claim["token"])
            expires_at = _parse_iso(claim.get("expires_at"))
            connect_deadline = _parse_iso(claim.get("connect_deadline"))
            display, port = self._display_and_port(pid)
            shell_cfg = DEFAULT_PROVIDER_SHELLS[pid]
            resolved_proxy = self.resolve_proxy(pid)

            active = ActiveLoginSession(
                session_id=session_id,
                provider=pid,
                token=raw_token,
                display=display,
                port=port,
                expires_at=expires_at,
                connect_deadline=connect_deadline,
            )
            self._sessions[pid] = active

            try:
                # Never touch SingletonLock — cleanly close worker context and wait for exit first.
                await self.close_worker_context(pid)
                active.xvfb_proc = await self._spawn_xvfb(display)
                active.browser_context = await self._launch_login_context(
                    pid,
                    self.profiles_dir / pid,
                    resolved_proxy,
                    display,
                    shell_cfg.login_url,
                )
                active.x11vnc_proc = await self._spawn_x11vnc(display, port)
                self.token_store.upsert(raw_token, port)
                await self.django.update_login_session_status(
                    session_id,
                    "READY",
                    status_note=f"display :{display} ready",
                )
                active.watcher_task = asyncio.create_task(
                    self._watch_expiry(pid, session_id),
                    name=f"login-watch:{pid}",
                )
                return {
                    "session_id": session_id,
                    "provider": pid,
                    "status": "READY",
                    "display": display,
                }
            except Exception as exc:
                safe_msg = redact_proxy_secrets(str(exc), (resolved_proxy.password, resolved_proxy.username, raw_token))
                logger.error("Failed starting login session for %s: %s", pid, safe_msg)
                await self._teardown_locked(active, final_status="FAILED", note=safe_msg[:200])
                raise

    async def _watch_expiry(self, provider: str, session_id: str) -> None:
        while True:
            active = self._sessions.get(provider)
            if active is None or active.session_id != session_id:
                return
            now = datetime.now(timezone.utc)
            if active.expires_at is not None and now >= active.expires_at:
                logger.info("Login session %s for %s hit idle expiry; closing", session_id, provider)
                await self.stop_session(provider=provider, final_status="EXPIRED", note="idle timeout")
                return
            await asyncio.sleep(1.0)

    async def stop_session(
        self,
        *,
        provider: str,
        session_id: str | None = None,
        final_status: str = "CLOSED",
        note: str = "closed by operator",
    ) -> bool:
        pid = provider.strip().lower()
        async with self._lifecycle_lock:
            active = self._sessions.get(pid)
            if active is None:
                return False
            if session_id and active.session_id != session_id:
                return False
            if active.watcher_task is not None and active.watcher_task is not asyncio.current_task():
                active.watcher_task.cancel()
            await self._teardown_locked(active, final_status=final_status, note=note)
            return True

    async def _teardown_locked(self, active: ActiveLoginSession, *, final_status: str, note: str) -> None:
        pid = active.provider
        # Step 1: immediately remove websockify token so no new connection can open.
        try:
            self.token_store.remove(active.token)
        except Exception as exc:
            logger.warning("Failed removing VNC token for %s: %s", pid, exc)

        # Step 2: stop x11vnc.
        await self._stop_process(active.x11vnc_proc, f"x11vnc:{pid}")
        active.x11vnc_proc = None

        # Step 3: cleanly close login Chromium context BEFORE killing Xvfb so cookies flush to disk.
        if active.browser_context is not None:
            try:
                await active.browser_context.close()
            except Exception as exc:
                logger.warning("Failed closing login Chromium for %s: %s", pid, exc)
            active.browser_context = None

        # Step 4: terminate login Xvfb display.
        await self._stop_process(active.xvfb_proc, f"xvfb:{pid}")
        active.xvfb_proc = None

        self._sessions.pop(pid, None)

        # Step 5: relaunch normal provider worker context and verify session + NGN balance.
        auth_verified = False
        relaunch_note = note
        try:
            await self.relaunch_worker_context(pid)
            if self.verify_provider_session is not None:
                auth_verified, verify_note = await self.verify_provider_session(pid)
                relaunch_note = f"{note}; {verify_note}" if verify_note else note
        except Exception as exc:
            logger.error("Failed relaunching worker context after login for %s: %s", pid, exc)
            relaunch_note = f"{note}; relaunch_error"

        try:
            await self.django.update_login_session_status(
                active.session_id,
                final_status,
                auth_verified=auth_verified,
                status_note=relaunch_note[:255],
            )
        except Exception as exc:
            logger.warning("Failed reporting login session %s status=%s: %s", active.session_id, final_status, exc)

    async def close_all(self) -> None:
        for pid in list(self._sessions.keys()):
            await self.stop_session(provider=pid, final_status="CLOSED", note="worker shutdown")
