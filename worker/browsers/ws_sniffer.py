"""WebSocket frame sniffer, Decimal validator, and WatchdogConfig-driven recovery loop."""

from __future__ import annotations

import asyncio
from collections import deque
from collections.abc import Awaitable, Callable
from dataclasses import dataclass
from decimal import Decimal, InvalidOperation
import logging
import time
from typing import Any

from terbet_risk_core import TabState, WatchdogConfig

logger = logging.getLogger(__name__)


def parse_crash_multiplier(raw_value: Any) -> Decimal | None:
    """Parse a crash multiplier strictly as a positive finite Decimal (never float)."""
    if raw_value is None or isinstance(raw_value, bool):
        return None
    try:
        # Convert JSON-decoded numbers via str() so we never perform float math
        dec = raw_value if isinstance(raw_value, Decimal) else Decimal(str(raw_value).strip())
    except (InvalidOperation, ValueError, TypeError):
        return None
    if not dec.is_finite() or dec <= Decimal("0"):
        return None
    return dec.quantize(Decimal("0.01"))


@dataclass(frozen=True)
class DecodedRoundEvent:
    """Parsed WebSocket frame normalized across sportsbook providers."""

    round_id: str
    crash_multiplier: Decimal | None = None
    source_ts: str | None = None
    phase: str = "SETTLED"  # SETTLED | BETTING_OPEN | FLYING | HEARTBEAT
    next_round_id: str | None = None
    raw: dict[str, Any] | None = None


FrameParser = Callable[[str | bytes], DecodedRoundEvent | None]
RoundCallback = Callable[[DecodedRoundEvent], Awaitable[None]]
WindowCallback = Callable[[str], Awaitable[None]]
AlertCallback = Callable[[str, str, TabState, str, bytes | None], Awaitable[None]]
CaptureCallback = Callable[[str, str], Awaitable[bytes | None]]
OverlayDetector = Callable[[Any], Awaitable[bool]]
AuthDetector = Callable[[Any], Awaitable[str | None]]
ReloadFn = Callable[[Any], Awaitable[None]]


async def default_connection_overlay_detector(page: Any, text_marker: str = "Connection...") -> bool:
    """Return True if a visible Connection... overlay exists in page or any iframe."""
    for frame in getattr(page, "frames", [page]):
        try:
            found = await frame.evaluate(
                """(marker) => {
                    const bodyText = document.body ? document.body.innerText : '';
                    if (!bodyText || !bodyText.includes(marker)) return false;
                    const els = Array.from(document.querySelectorAll('[data-overlay="connection"], .connection-overlay, [role="alert"], div, span'));
                    for (const el of els) {
                        if (!el.textContent || !el.textContent.includes(marker)) continue;
                        const style = window.getComputedStyle(el);
                        const rect = el.getBoundingClientRect();
                        if (style.display !== 'none' && style.visibility !== 'hidden' && style.opacity !== '0' && rect.width > 0 && rect.height > 0) {
                            return true;
                        }
                    }
                    return false;
                }""",
                text_marker,
            )
            if found:
                return True
        except Exception:
            continue
    return False


async def default_auth_wall_detector(page: Any, markers: tuple[str, ...] = ("CAPTCHA", "verify you are human", "Log in to continue", "Sign in required", "please login to start game", "login to start")) -> str | None:
    """Detect visible login walls or CAPTCHAs in page or nested iframes without bypassing."""
    for frame in getattr(page, "frames", [page]):
        try:
            hit = await frame.evaluate(
                """(markers) => {
                    const attrEl = document.querySelector('[data-auth-wall="true"], [data-captcha="true"]');
                    if (attrEl) {
                        const style = window.getComputedStyle(attrEl);
                        if (style.display !== 'none' && style.visibility !== 'hidden') {
                            return attrEl.getAttribute('data-auth-reason') || 'auth_or_captcha_wall';
                        }
                    }
                    const overlays = Array.from(document.querySelectorAll('[role="dialog"], [role="alertdialog"], .modal, .captcha-overlay, .login-modal, .auth-modal'));
                    for (const el of overlays) {
                        const style = window.getComputedStyle(el);
                        const rect = el.getBoundingClientRect();
                        if (style.display === 'none' || style.visibility === 'hidden' || style.opacity === '0' || rect.width === 0 || rect.height === 0) continue;
                        const text = (el.innerText || '').toLowerCase();
                        for (const m of markers) {
                            if (text.includes(m.toLowerCase())) return m;
                        }
                    }
                    return null;
                }""",
                list(markers),
            )
            if hit:
                return str(hit)
        except Exception:
            continue
    return None


@dataclass
class TabWatchdogStatus:
    """Live per-tab WebSocket and watchdog telemetry."""

    provider: str
    game: str
    last_ws_frame_at: float
    last_round_at: float | None = None
    last_round_id: str | None = None
    last_live_multiplier: Decimal | None = None
    ws_open_count: int = 0
    ws_frame_count: int = 0
    connection_overlay_since: float | None = None
    reload_attempts: int = 0
    last_reload_at: float | None = None
    duplicate_rounds_seen: int = 0
    invalid_frames_rejected: int = 0
    halted_state: TabState | None = None

    def ws_frame_age_sec(self, now: float | None = None) -> Decimal:
        current = time.monotonic() if now is None else now
        age = max(0.0, current - self.last_ws_frame_at)
        return Decimal(f"{age:.2f}")


class WebSocketSniffer:
    """Hooks page.on('websocket') and manages WatchdogConfig-driven reload/halt recovery."""

    def __init__(
        self,
        *,
        provider: str,
        game: str,
        parser: FrameParser,
        watchdog: WatchdogConfig,
        on_round: RoundCallback | None = None,
        on_betting_window: WindowCallback | None = None,
        on_alert: AlertCallback | None = None,
        capture_jpeg: CaptureCallback | None = None,
        detect_overlay: OverlayDetector | None = None,
        detect_auth_wall: AuthDetector | None = None,
        reload_fn: ReloadFn | None = None,
        max_seen_rounds: int = 1000,
    ) -> None:
        self.provider = provider
        self.game = game
        self.parser = parser
        self.watchdog = watchdog
        self.on_round = on_round
        self.on_betting_window = on_betting_window
        self.on_alert = on_alert
        self.capture_jpeg = capture_jpeg
        self.detect_overlay = detect_overlay or default_connection_overlay_detector
        self.detect_auth_wall = detect_auth_wall or default_auth_wall_detector
        self.reload_fn = reload_fn
        self.status = TabWatchdogStatus(
            provider=provider,
            game=game,
            last_ws_frame_at=time.monotonic(),
        )
        self._page: Any = None
        self._seen_order: deque[str] = deque(maxlen=max_seen_rounds)
        self._seen_set: set[str] = set()
        self._tasks: set[asyncio.Task[Any]] = set()
        self._attached = False

    def update_watchdog(self, watchdog: WatchdogConfig) -> None:
        self.watchdog = watchdog

    def attach(self, page: Any) -> None:
        """Attach WebSocket listeners to a Patchright/Playwright Page."""
        self._page = page
        if self._attached:
            return
        self._attached = True
        self.status.last_ws_frame_at = time.monotonic()

        def _on_ws(ws: Any) -> None:
            self.status.ws_open_count += 1

            def _on_frame(payload: str | bytes) -> None:
                task = asyncio.create_task(self.handle_frame(payload))
                self._tasks.add(task)
                task.add_done_callback(self._tasks.discard)

            ws.on("framereceived", _on_frame)

        page.on("websocket", _on_ws)

    def _record_seen_round(self, round_id: str) -> bool:
        """Return True if newly seen, False if duplicate."""
        if round_id in self._seen_set:
            return False
        if len(self._seen_order) == self._seen_order.maxlen:
            oldest = self._seen_order.popleft()
            self._seen_set.discard(oldest)
        self._seen_order.append(round_id)
        self._seen_set.add(round_id)
        return True

    async def handle_frame(self, payload: str | bytes, *, now: float | None = None) -> DecodedRoundEvent | None:
        """Decode and validate a single incoming WebSocket frame."""
        current = time.monotonic() if now is None else now
        try:
            event = self.parser(payload)
        except Exception as exc:
            self.status.invalid_frames_rejected += 1
            logger.debug("Rejected malformed WS frame on %s/%s: %s", self.provider, self.game, exc)
            return None

        if event is None:
            self.status.invalid_frames_rejected += 1
            return None

        # Any valid parsed frame refreshes feed liveness
        self.status.last_ws_frame_at = current
        self.status.ws_frame_count += 1
        self.status.connection_overlay_since = None

        if event.phase == "FLYING" and event.raw and event.raw.get("live_multiplier"):
            live_mult = parse_crash_multiplier(event.raw.get("live_multiplier"))
            if live_mult is not None:
                self.status.last_live_multiplier = live_mult

        if event.phase == "HEARTBEAT":
            return event

        if event.phase == "BETTING_OPEN":
            if self.on_betting_window is not None and event.round_id:
                await self.on_betting_window(event.round_id)
            return event

        if event.phase == "SETTLED":
            if not event.round_id or event.crash_multiplier is None:
                self.status.invalid_frames_rejected += 1
                return None
            if not event.crash_multiplier.is_finite() or event.crash_multiplier <= Decimal("0"):
                self.status.invalid_frames_rejected += 1
                return None
            if not self._record_seen_round(event.round_id):
                self.status.duplicate_rounds_seen += 1
                return None
            self.status.last_round_at = current
            self.status.last_round_id = event.round_id
            if self.on_round is not None:
                await self.on_round(event)
            return event

        return event

    async def _halt(self, state: TabState, reason: str) -> TabState:
        self.status.halted_state = state
        jpeg: bytes | None = None
        if self.capture_jpeg is not None:
            try:
                jpeg = await self.capture_jpeg(self.provider, self.game)
            except Exception as exc:
                logger.warning("Failed diagnostic JPEG capture on %s/%s: %s", self.provider, self.game, exc)
        if self.on_alert is not None:
            await self.on_alert(self.provider, self.game, state, reason, jpeg)
        return state

    async def check_once(self, *, now: float | None = None) -> TabState | None:
        """Evaluate auth walls, Connection... overlay, and WS staleness once."""
        if self.status.halted_state is not None:
            return self.status.halted_state

        current = time.monotonic() if now is None else now
        page = self._page

        # 1. Auth / CAPTCHA wall check (never bypass!)
        if page is not None:
            auth_hit = await self.detect_auth_wall(page)
            if auth_hit:
                return await self._halt(TabState.AUTH_REQUIRED, f"auth_wall_detected:{auth_hit}")

        # 2. Connection... overlay persistence check
        overlay_expired = False
        if page is not None:
            overlay_visible = await self.detect_overlay(page)
            if overlay_visible:
                if self.status.connection_overlay_since is None:
                    self.status.connection_overlay_since = current
                elif current - self.status.connection_overlay_since >= self.watchdog.connection_overlay_threshold_sec:
                    overlay_expired = True
            else:
                self.status.connection_overlay_since = None

        # 3. WS frame staleness check
        ws_stale = (current - self.status.last_ws_frame_at) > self.watchdog.ws_stale_threshold_sec
        if not ws_stale and not overlay_expired:
            return None

        reason = (
            f"connection_overlay_persisted>{self.watchdog.connection_overlay_threshold_sec}s"
            if overlay_expired
            else f"ws_stale>{self.watchdog.ws_stale_threshold_sec}s"
        )

        # Wait out reload cooldown between reload attempts (and before final halt)
        if self.status.last_reload_at is not None:
            if (current - self.status.last_reload_at) < self.watchdog.reload_cooldown_sec:
                return None

        if self.status.reload_attempts < self.watchdog.max_tab_reload_attempts:
            self.status.reload_attempts += 1
            self.status.last_reload_at = current
            self.status.connection_overlay_since = None
            if page is not None:
                try:
                    if self.reload_fn is not None:
                        await self.reload_fn(page)
                    else:
                        await page.reload(wait_until="domcontentloaded")
                except Exception as exc:
                    logger.warning("Tab reload #%d failed on %s/%s: %s", self.status.reload_attempts, self.provider, self.game, exc)
            return None

        return await self._halt(
            TabState.STALE_FEED,
            f"{reason}_after_{self.status.reload_attempts}_reloads",
        )

    async def run_watchdog(self, *, poll_interval_sec: float | None = None) -> TabState | None:
        """Continuously monitor tab health until halted or cancelled."""
        while self.status.halted_state is None:
            interval = poll_interval_sec
            if interval is None:
                interval = min(
                    1.0,
                    max(
                        0.05,
                        min(
                            self.watchdog.ws_stale_threshold_sec,
                            self.watchdog.connection_overlay_threshold_sec,
                        )
                        / 4.0,
                    ),
                )
            result = await self.check_once()
            if result is not None:
                return result
            await asyncio.sleep(interval)
        return self.status.halted_state

    async def drain_tasks(self) -> None:
        if self._tasks:
            await asyncio.gather(*list(self._tasks), return_exceptions=True)
