"""Provider adapter abstractions, OBSERVE_ONLY/PAPER/LIVE execution, and risk wiring."""

from __future__ import annotations

import asyncio
from collections import deque
from collections.abc import Awaitable, Callable, Sequence
from dataclasses import dataclass, field
from datetime import datetime, timezone
from decimal import Decimal
import json
import logging
import os
import random
from typing import Any
import uuid

from terbet_risk_core import (
    ColdWavePolicy,
    EffectiveRiskConfig,
    FleetRiskManager,
    FleetRiskSnapshot,
    JournalStatus,
    ProviderMode,
    ProviderWalletLock,
    TabState,
    TabStateMachine,
    Trigger,
    TriggerStatus,
    WatchdogConfig,
    evaluate_cold_wave,
    evaluate_round_trigger,
    resolve_simultaneous_triggers,
)
from worker.browsers.ws_sniffer import (
    DecodedRoundEvent,
    FrameParser,
    WebSocketSniffer,
    parse_crash_multiplier,
)
from worker.persistence.bet_journal import BetJournalRepository, UnknownWagerRetryError
from worker.persistence.outbox import OutboxRepository
from worker.persistence.sqlite_db import SqliteDatabase

logger = logging.getLogger(__name__)


def make_json_crash_parser(
    *,
    expected_provider: str | None = None,
    round_keys: tuple[str, ...] = ("round_id", "roundId", "id"),
    multiplier_keys: tuple[str, ...] = ("crash_multiplier", "multiplier", "crash", "point"),
    next_round_keys: tuple[str, ...] = ("next_round_id", "nextRoundId"),
    ts_keys: tuple[str, ...] = ("source_ts", "ts", "timestamp"),
) -> FrameParser:
    """Build a strict JSON WebSocket frame parser returning Decimal multipliers."""

    def _parse(payload: str | bytes) -> DecodedRoundEvent | None:
        text = payload.decode("utf-8", errors="strict") if isinstance(payload, bytes) else payload
        data = json.loads(text)
        if not isinstance(data, dict):
            return None
        if expected_provider and data.get("provider") and str(data["provider"]) != expected_provider:
            return None

        msg_type = str(data.get("type") or data.get("phase") or "round").upper()
        if msg_type in ("HEARTBEAT", "PING", "TICK", "FLYING"):
            round_id = ""
            for k in round_keys:
                if data.get(k) is not None:
                    round_id = str(data[k])
                    break
            return DecodedRoundEvent(
                round_id=round_id,
                phase="HEARTBEAT" if msg_type in ("HEARTBEAT", "PING") else "FLYING",
                raw=data,
            )

        if msg_type in ("BETTING_OPEN", "WINDOW_OPEN", "NEW_ROUND"):
            round_id = ""
            for k in round_keys:
                if data.get(k) is not None:
                    round_id = str(data[k])
                    break
            if not round_id:
                return None
            return DecodedRoundEvent(round_id=round_id, phase="BETTING_OPEN", raw=data)

        round_id = ""
        for k in round_keys:
            if data.get(k) is not None:
                round_id = str(data[k]).strip()
                break
        if not round_id:
            return None

        raw_mult = None
        for k in multiplier_keys:
            if k in data and data[k] is not None:
                raw_mult = data[k]
                break
        mult = parse_crash_multiplier(raw_mult)
        if mult is None:
            return None

        next_round = None
        for k in next_round_keys:
            if data.get(k):
                next_round = str(data[k])
                break

        source_ts = None
        for k in ts_keys:
            if data.get(k) is not None:
                source_ts = str(data[k])
                break

        return DecodedRoundEvent(
            round_id=round_id,
            crash_multiplier=mult,
            source_ts=source_ts,
            phase="SETTLED",
            next_round_id=next_round,
            raw=data,
        )

    return _parse


@dataclass(frozen=True)
class ProviderTabSpec:
    """Configurable DOM selectors, URL, and frame parser for one game tab."""

    provider: str
    game: str
    url: str
    parser: FrameParser
    stake_input_selector: str = "#stake-input"
    bet_button_selector: str = "#bet-button"
    balance_selector: str = "#balance"
    connection_overlay_marker: str = "Connection..."
    extra_blocked_patterns: tuple[str, ...] = ()
    driver: Any = None


@dataclass
class ActivePaperBet:
    idempotency_key: str
    ladder_id: str
    game: str
    round_id: str
    step: int
    stake_ngn: Decimal
    target_odds: Decimal


@dataclass
class ProviderRuntimeTab:
    spec: ProviderTabSpec
    fsm: TabStateMachine = field(default_factory=lambda: TabStateMachine(TabState.STARTING))
    recent_multipliers: deque[Decimal] = field(default_factory=lambda: deque(maxlen=50))
    pending_trigger: Trigger | None = None
    active_bet: ActivePaperBet | None = None
    active_ladder_id: str | None = None
    current_step: int = 0
    ladder_total_staked_ngn: Decimal = Decimal("0.00")
    ladder_realized_pnl_ngn: Decimal = Decimal("0.00")
    sniffer: WebSocketSniffer | None = None
    browser_running: bool = False
    game_open: bool = False
    panel_ready: bool = False
    panel_status: str = "STOPPED"
    panel_detail: str = ""
    panel_config_version: int | None = None
    balance_verified: bool = False
    auth_verified: bool = False
    detected_currency: str = ""
    rounds_captured: int = 0
    last_feed_at: str | None = None
    lock: asyncio.Lock = field(default_factory=asyncio.Lock)


AlertHandler = Callable[[str, str, TabState, str, bytes | None], Awaitable[None]]
SnapshotProvider = Callable[[str, str], Awaitable[bytes | None]]
RiskSnapshotBuilder = Callable[[str], FleetRiskSnapshot]


class BaseProviderAdapter:
    """Connects one isolated provider context (1 or 2 tabs) to risk core + SQLite WAL persistence."""

    provider_id: str = ""
    default_game_1: str = ""
    default_game_2: str = ""

    def __init__(
        self,
        *,
        tabs: Sequence[ProviderTabSpec],
        mode: ProviderMode,
        db: SqliteDatabase,
        risk_manager: FleetRiskManager,
        wallet_lock: ProviderWalletLock,
        watchdog: WatchdogConfig,
        cold_wave_policy: ColdWavePolicy | None = None,
        starting_balance_ngn: Decimal = Decimal("50000.00"),
        journal: BetJournalRepository | None = None,
        outbox: OutboxRepository | None = None,
        risk_snapshot_builder: RiskSnapshotBuilder | None = None,
        capture_jpeg: SnapshotProvider | None = None,
        on_alert: AlertHandler | None = None,
        on_event: Callable[[str, dict[str, Any]], Awaitable[None]] | None = None,
        on_multiplier_tick: Callable[[str, str, str, Decimal, TabState, Decimal], Awaitable[None]] | None = None,
        on_auto_snapshot: Callable[[str, str, str], Awaitable[None]] | None = None,
        min_bet_click_delay_sec: float | None = None,
        max_bet_click_delay_sec: float | None = None,
    ) -> None:
        if not tabs:
            raise ValueError("Provider adapter requires at least 1 tab spec")
        self.provider_id = tabs[0].provider
        self.mode = mode
        self.db = db
        self.risk_manager = risk_manager
        self.wallet_lock = wallet_lock
        self.watchdog = watchdog
        self.cold_wave_policy = cold_wave_policy or ColdWavePolicy()
        self.balance_ngn = starting_balance_ngn
        self.daily_pnl_ngn = Decimal("0.00")
        self.outbox = outbox or OutboxRepository(db)
        self.journal = journal or BetJournalRepository(db, outbox=self.outbox)
        self.risk_snapshot_builder = risk_snapshot_builder
        self.capture_jpeg = capture_jpeg
        self.on_alert = on_alert
        self.on_event = on_event
        self.on_multiplier_tick = on_multiplier_tick
        self.on_auto_snapshot = on_auto_snapshot
        env_min = float(os.environ.get("TERBET_MIN_BET_CLICK_DELAY_SEC", "1.0"))
        env_max = float(os.environ.get("TERBET_MAX_BET_CLICK_DELAY_SEC", "2.0"))
        low = env_min if min_bet_click_delay_sec is None else float(min_bet_click_delay_sec)
        high = env_max if max_bet_click_delay_sec is None else float(max_bet_click_delay_sec)
        if low < 0.0 or high < low:
            raise ValueError(f"Invalid bet click delay range [{low}, {high}]")
        self.min_bet_click_delay_sec = low
        self.max_bet_click_delay_sec = high
        self.auth_ok = True
        self.provider_halted_state: TabState | None = None
        self.last_multiplier_by_game: dict[str, Decimal | None] = {t.game: None for t in tabs}
        self.last_round_id_by_game: dict[str, str] = {t.game: "" for t in tabs}

        self.tabs: dict[str, ProviderRuntimeTab] = {t.game: ProviderRuntimeTab(spec=t) for t in tabs}
        self._game_priority: tuple[str, ...] = tuple(t.game for t in tabs)
        self._pages: dict[str, Any] = {}

    def has_active_in_flight_bet(self) -> bool:
        return any(rt.active_bet is not None for rt in self.tabs.values())

    def update_runtime_policies(
        self,
        *,
        watchdog: WatchdogConfig | None = None,
        cold_wave_policy: ColdWavePolicy | None = None,
    ) -> None:
        if watchdog is not None:
            self.watchdog = watchdog
            for rt in self.tabs.values():
                if rt.sniffer is not None:
                    rt.sniffer.update_watchdog(watchdog)
        if cold_wave_policy is not None:
            self.cold_wave_policy = cold_wave_policy

    @property
    def effective_config(self) -> EffectiveRiskConfig:
        return self.risk_manager.effective

    def attach_pages(self, page_tab1: Any, page_tab2: Any | None = None) -> None:
        """Attach WebSocket sniffers to the provider's 1 or 2 isolated tabs."""
        self._pages = {self._game_priority[0]: page_tab1}
        if len(self._game_priority) > 1 and page_tab2 is not None:
            self._pages[self._game_priority[1]] = page_tab2

        for game, page in self._pages.items():
            rt = self.tabs[game]
            if rt.fsm.state == TabState.STARTING:
                rt.fsm.transition(TabState.CONNECTING)
                rt.fsm.transition(TabState.OBSERVING)

            async def _on_round(ev: DecodedRoundEvent, g: str = game) -> None:
                await self.handle_round_event(g, ev)

            async def _on_window(round_id: str, g: str = game) -> None:
                await self.handle_betting_window(g, round_id)

            async def _on_alert(provider: str, gname: str, state: TabState, reason: str, jpeg: bytes | None) -> None:
                await self._handle_watchdog_alert(provider, gname, state, reason, jpeg)

            sniffer = WebSocketSniffer(
                provider=self.provider_id,
                game=game,
                parser=rt.spec.parser,
                watchdog=self.watchdog,
                on_round=_on_round,
                on_betting_window=_on_window,
                on_alert=_on_alert,
                capture_jpeg=self.capture_jpeg,
            )
            sniffer.attach(page)
            rt.sniffer = sniffer
            rt.browser_running = True
            rt.game_open = True
            if rt.panel_status == "STOPPED":
                rt.panel_status = "WAITING_SETUP"
                rt.panel_detail = "Browser running; run Setup Panels to verify controls & balance."

    async def setup_tab_panel(self, game: str) -> dict[str, Any]:
        """Non-destructively verify game open, dismiss tutorial overlays, read NGN balance, and configure panel."""
        rt = self.tabs.get(game)
        page = self._pages.get(game)
        if rt is None or page is None:
            return {
                "game": game,
                "browser_running": False,
                "game_open": False,
                "panel_ready": False,
                "panel_status": "STOPPED",
                "panel_detail": "Browser tab is not running.",
            }

        rt.browser_running = True
        cur_url = ""
        try:
            cur_url = str(getattr(page, "url", "") or "")
        except Exception:
            cur_url = ""
        rt.game_open = bool(cur_url and not cur_url.startswith("about:"))

        if not rt.game_open:
            rt.panel_ready = False
            rt.panel_status = "ERROR"
            rt.panel_detail = "Tab has no game page loaded."
            return self.get_tab_telemetry(game)

        # 1. Dismiss harmless first-run tutorial popups (e.g. Super Hero "Got it")
        try:
            got_it = page.locator("button:has-text('Got it')").first
            if await got_it.count() > 0 and await got_it.is_visible():
                await got_it.click(timeout=2000)
        except Exception:
            pass

        # 2. Check for visible auth wall / CAPTCHA overlay
        if rt.sniffer is not None:
            try:
                auth_hit = await asyncio.wait_for(rt.sniffer.detect_auth_wall(page), timeout=3.0)
            except Exception:
                auth_hit = None
            if auth_hit:
                self.auth_ok = False
                rt.auth_verified = False
                rt.panel_ready = False
                rt.panel_config_version = None
                rt.panel_status = "AUTH_REQUIRED"
                rt.panel_detail = f"Auth/CAPTCHA visible: {auth_hit}"
                return self.get_tab_telemetry(game)
            self.auth_ok = True
            rt.auth_verified = True

        # 3. Locate active game frame/page once, then read balance independently of panel calibration
        active_cfg_version = self.effective_config.config_version
        driver = rt.spec.driver
        target = page
        if driver is not None and hasattr(driver, "open_game"):
            try:
                target = await asyncio.wait_for(driver.open_game(page), timeout=6.0)
            except Exception:
                target = page

        bal_found: Decimal | None = None
        if driver is not None:
            bal_roots: list[Any] = []
            seen_bal: set[int] = set()
            for candidate in [target, page, *(getattr(page, "frames", []) or [])]:
                if candidate is not None and id(candidate) not in seen_bal:
                    seen_bal.add(id(candidate))
                    bal_roots.append(candidate)
            for candidate in bal_roots:
                try:
                    bal_val = await asyncio.wait_for(driver.read_balance(candidate), timeout=2.0)
                    if bal_val is not None and bal_val >= Decimal("0"):
                        bal_found = bal_val.quantize(Decimal("0.01"))
                        break
                except Exception:
                    continue

        if bal_found is None:
            bal_found = await self._read_strict_header_ngn_balance(target, page)

        if bal_found is not None:
            self.balance_ngn = bal_found
            rt.detected_currency = "NGN"
            rt.balance_verified = True
        else:
            rt.balance_verified = False

        # 4. Run GamePanelDriver non-destructive panel setup (toggles/tabs only, zero bets)
        if driver is not None:
            try:
                await asyncio.wait_for(driver.ensure_panel_ready(target), timeout=5.0)
                rt.panel_ready = True
                rt.panel_config_version = active_cfg_version
                rt.panel_status = "READY"
                rt.panel_detail = f"Verified against policy v{active_cfg_version} (tabs, toggles & NGN OK)."
            except Exception as exc:
                msg = str(exc).strip()[:180] or type(exc).__name__
                ws_live = bool(rt.sniffer and rt.sniffer.status.ws_frame_count > 0)
                rt.panel_ready = False
                rt.panel_config_version = None
                rt.panel_status = "FEED_ONLY" if ws_live else "NEEDS_CALIBRATION"
                rt.panel_detail = f"Odds streaming active; panel needs calibration: {msg}" if ws_live else msg
        else:
            ws_live = bool(rt.sniffer and rt.sniffer.status.ws_frame_count > 0)
            rt.panel_ready = ws_live
            rt.panel_config_version = active_cfg_version if ws_live else None
            rt.panel_status = "READY" if ws_live else "WAITING_WS"
            rt.panel_detail = "Streaming live feed." if ws_live else "Waiting for WebSocket frames."

        return self.get_tab_telemetry(game)

    async def _read_strict_header_ngn_balance(self, target: Any, page: Any) -> Decimal | None:
        """Read wallet balance strictly from header/wallet HUD elements, ignoring BET buttons and promos."""
        js_reader = """() => {
            const BAD_ANCESTOR = '[class*="bet-btn" i], [class*="bet-control" i], [class*="bet-panel" i], [class*="bet-menu" i], [class*="stake" i], [class*="stake-chip" i], [class*="bet-chip" i], [class*="quick-bet" i], [class*="preset" i], [class*="promo" i], [class*="bonus" i], [class*="banner" i], [class*="modal" i], [role="dialog"], [role="alertdialog"]';
            const BAD_TEXT = /\\b(bet|place bet|stake|win|wins|bonus|free|freebet|coupon|min|max|jackpot|cashout|payout|deposit)\\b/i;
            const BAL_PREFIX_RE = /(?:NGN|₦)\\s*([0-9][0-9,]*(?:\\.[0-9]{1,2})?)/i;
            const BAL_SUFFIX_RE = /([0-9][0-9,]*(?:\\.[0-9]{1,2})?)\\s*(?:NGN|₦)/i;

            function matchBal(raw) {
                const m1 = raw.match(BAL_PREFIX_RE);
                if (m1) return m1[1];
                const m2 = raw.match(BAL_SUFFIX_RE);
                if (m2) return m2[1];
                return null;
            }

            function hasBadButtonAncestor(el) {
                if (!el || !el.closest) return false;
                const btn = el.closest('button, [role="button"]');
                if (!btn) return false;
                const bt = (btn.innerText || btn.textContent || '').replace(/\\s+/g, ' ').trim();
                return BAD_TEXT.test(bt);
            }

            function isVisibleTop(el, maxTop) {
                if (!el || typeof el.getBoundingClientRect !== 'function') return false;
                if (el.closest && el.closest(BAD_ANCESTOR)) return false;
                if (hasBadButtonAncestor(el)) return false;
                const style = window.getComputedStyle(el);
                if (style.display === 'none' || style.visibility === 'hidden' || style.opacity === '0') return false;
                const rect = el.getBoundingClientRect();
                if (rect.width <= 0 || rect.height <= 0) return false;
                return rect.top >= -4 && rect.top <= maxTop;
            }

            function extract(el) {
                const raw = (el.innerText || el.textContent || '').replace(/\\s+/g, ' ').trim();
                if (!raw || raw.length > 64) return null;
                if (BAD_TEXT.test(raw)) return null;
                return matchBal(raw);
            }

            // Priority 1: semantic wallet / balance selectors in top HUD (clickable pills allowed if no BET/bonus text)
            const semantic = document.querySelectorAll(
                '[data-field="balance"], [data-testid*="balance" i], [data-test*="balance" i], [class*="balance" i], [class*="wallet" i], header, nav'
            );
            for (const el of semantic) {
                if (!isVisibleTop(el, 220)) continue;
                const val = extract(el);
                if (val) return val;
            }

            // Priority 2: compact visible header box (handles stacked "NGN\\n40.00" and "2,523.00 NGN")
            const candidates = Array.from(document.querySelectorAll('div, span, a, p, button'))
                .filter((el) => isVisibleTop(el, 120));
            const hits = [];
            for (const el of candidates) {
                const raw = (el.innerText || '').replace(/\\s+/g, ' ').trim();
                if (!raw || raw.length > 32) continue;
                if (BAD_TEXT.test(raw)) continue;
                const val = matchBal(raw);
                if (val) {
                    const rect = el.getBoundingClientRect();
                    hits.push({ val, top: rect.top, len: raw.length });
                }
            }
            if (hits.length > 0) {
                hits.sort((a, b) => (a.len - b.len) || (a.top - b.top));
                return hits[0].val;
            }
            return null;
        }"""

        roots: list[Any] = []
        seen_ids: set[int] = set()
        for obj in [target, page, *(getattr(page, "frames", []) or [])]:
            if obj is not None and id(obj) not in seen_ids:
                url = str(getattr(obj, "url", "") or "")
                if url.startswith("about:") or url.startswith("data:"):
                    continue
                seen_ids.add(id(obj))
                roots.append(obj)

        for root in roots:
            try:
                raw_match = await asyncio.wait_for(root.evaluate(js_reader), timeout=2.5)
            except Exception:
                continue
            if not raw_match:
                continue
            try:
                cleaned = str(raw_match).replace(",", "").strip()
                parsed_bal = Decimal(cleaned).quantize(Decimal("0.01"))
                if parsed_bal >= Decimal("0"):
                    return parsed_bal
            except Exception:
                continue
        return None

    def get_tab_telemetry(self, game: str) -> dict[str, Any]:
        """Return JSON-serializable live status for one game tab."""
        rt = self.tabs[game]
        page = self._pages.get(game)
        cur_url = ""
        if page is not None:
            try:
                raw_url = str(getattr(page, "url", "") or "")
                # Strip query string so session tokens are never exported in telemetry
                cur_url = raw_url.split("?", 1)[0][:180]
            except Exception:
                cur_url = ""
        ws_age = str(rt.sniffer.status.ws_frame_age_sec()) if rt.sniffer else None
        ws_frames = rt.sniffer.status.ws_frame_count if rt.sniffer else 0
        ws_opens = rt.sniffer.status.ws_open_count if rt.sniffer else 0
        live_mult = (
            str(rt.sniffer.status.last_live_multiplier)
            if (rt.sniffer and rt.sniffer.status.last_live_multiplier is not None)
            else None
        )
        last_settled = self.last_multiplier_by_game.get(game)
        return {
            "game": game,
            "browser_running": rt.browser_running,
            "game_open": rt.game_open,
            "ws_connected": ws_frames > 0 or ws_opens > 0,
            "ws_frame_count": ws_frames,
            "ws_open_count": ws_opens,
            "ws_age_sec": ws_age,
            "panel_ready": rt.panel_ready,
            "panel_status": rt.panel_status,
            "panel_detail": rt.panel_detail,
            "panel_config_version": rt.panel_config_version,
            "balance_verified": rt.balance_verified,
            "auth_verified": rt.auth_verified,
            "detected_currency": rt.detected_currency,
            "rounds_captured": rt.rounds_captured,
            "last_round_id": self.last_round_id_by_game.get(game) or None,
            "last_multiplier": str(last_settled) if last_settled is not None else live_mult,
            "last_feed_at": rt.last_feed_at,
            "current_url": cur_url,
            "state": rt.fsm.state.value,
        }

    async def _handle_watchdog_alert(
        self,
        provider: str,
        game: str,
        state: TabState,
        reason: str,
        jpeg: bytes | None,
    ) -> None:
        if state == TabState.AUTH_REQUIRED:
            self.auth_ok = False
            self.provider_halted_state = TabState.AUTH_REQUIRED
            for rt in self.tabs.values():
                if rt.fsm.state != TabState.AUTH_REQUIRED:
                    rt.fsm.transition(TabState.AUTH_REQUIRED)
        else:
            rt = self.tabs[game]
            if rt.fsm.state != state:
                rt.fsm.transition(state)

        self.outbox.enqueue_event(
            "state_change",
            {
                "provider": provider,
                "game": game,
                "state": state.value,
                "reason": reason,
                "has_snapshot": jpeg is not None,
            },
        )
        if self.on_alert is not None:
            await self.on_alert(provider, game, state, reason, jpeg)

    async def handle_round_event(self, game: str, event: DecodedRoundEvent) -> None:
        """Persist every observed round (including skipped) and advance OBSERVE_ONLY/PAPER/LIVE."""
        assert event.crash_multiplier is not None
        rt = self.tabs[game]

        tick_payload: tuple[str, str, str, Decimal, TabState, Decimal] | None = None
        settle_event: tuple[str, dict[str, Any]] | None = None
        trigger_event: tuple[str, dict[str, Any]] | None = None

        async with rt.lock:
            with self.db.transaction() as conn:
                inserted = self.db.record_round(
                    provider=self.provider_id,
                    game=game,
                    round_id=event.round_id,
                    crash_multiplier=event.crash_multiplier,
                    source_ts=event.source_ts,
                    data_source="ws",
                    validity_status="VALID",
                    conn=conn,
                )
                if inserted:
                    self.outbox.enqueue_event(
                        "round",
                        {
                            "provider": self.provider_id,
                            "game": game,
                            "round_id": event.round_id,
                            "crash_multiplier": str(event.crash_multiplier),
                            "source_ts": event.source_ts or "",
                            "data_source": "ws",
                            "validity_status": "VALID",
                        },
                        conn=conn,
                    )

            if not inserted:
                return

            rt.rounds_captured += 1
            rt.last_feed_at = datetime.now(timezone.utc).isoformat()
            rt.recent_multipliers.append(event.crash_multiplier)
            self.last_multiplier_by_game[game] = event.crash_multiplier
            self.last_round_id_by_game[game] = event.round_id
            if self.on_multiplier_tick is not None:
                ws_age = rt.sniffer.status.ws_frame_age_sec() if rt.sniffer else Decimal("0.00")
                tick_payload = (
                    self.provider_id,
                    game,
                    event.round_id,
                    event.crash_multiplier,
                    rt.fsm.state,
                    ws_age,
                )

            # Settle active simulated/live bet atomically BEFORE any outbound await
            if rt.active_bet is not None and rt.active_bet.round_id == event.round_id:
                settle_event = self._settle_active_bet_sync(rt, event.crash_multiplier)

            # Evaluate round-bound trigger for the NEXT round (if eligible)
            if (
                self.mode != ProviderMode.OBSERVE_ONLY
                and self.provider_halted_state is None
                and event.next_round_id
                and rt.active_bet is None
                and rt.active_ladder_id is None
            ):
                trig = evaluate_round_trigger(
                    provider_id=self.provider_id,
                    game_id=game,
                    recent_multipliers=list(rt.recent_multipliers),
                    target_round_id=event.next_round_id,
                    effective=self.effective_config,
                    created_at=datetime.now(timezone.utc),
                )
                if trig is not None:
                    rt.pending_trigger = trig
                    self.db.record_trigger(
                        provider=self.provider_id,
                        game=game,
                        target_round_id=trig.target_round_id,
                        expiry_round_id=trig.expiry_round_id,
                        streak_count=trig.streak_count,
                        status=trig.status.value,
                    )
                    if rt.fsm.state == TabState.OBSERVING:
                        rt.fsm.transition(TabState.TRIGGER_READY)
                    trigger_event = (
                        "TRIGGER_READY",
                        {
                            "provider": self.provider_id,
                            "game": game,
                            "round_id": trig.target_round_id,
                            "streak_count": trig.streak_count,
                        },
                    )

        if tick_payload is not None and self.on_multiplier_tick is not None:
            await self.on_multiplier_tick(*tick_payload)
        if settle_event is not None and self.on_event is not None:
            await self.on_event(settle_event[0], settle_event[1])
        if trigger_event is not None and self.on_event is not None:
            await self.on_event(trigger_event[0], trigger_event[1])
        if (
            trigger_event is not None
            and self.mode == ProviderMode.LIVE
            and rt.page is not None
            and rt.spec.driver is not None
            and getattr(rt.spec.driver, "prestage_on_trigger", False)
        ):
            async with rt.lock:
                try:
                    target = await rt.spec.driver.open_game(rt.page)
                    await rt.spec.driver.prepare_and_verify_bet(
                        target,
                        self.effective_config.base_stake,
                        self.effective_config.auto_cashout_multiplier,
                    )
                    logger.info(
                        "PRESTAGED LIVE BET on %s/%s during inter-round gap: stake=%s auto_cashout=%sx",
                        self.provider_id,
                        game,
                        self.effective_config.base_stake,
                        self.effective_config.auto_cashout_multiplier,
                    )
                except Exception as exc:
                    logger.warning("Pre-stage skipped on %s/%s: %s", self.provider_id, game, exc)

    async def resolve_pending_triggers_for_round(self, round_id: str) -> Trigger | None:
        """Atomically arbitrate simultaneous triggers on the same provider & round."""
        candidates: list[Trigger] = []
        for game in self._game_priority:
            rt = self.tabs[game]
            if rt.pending_trigger is None:
                continue
            evaluated = rt.pending_trigger.evaluate_window(
                round_id,
                is_stale=rt.fsm.state == TabState.STALE_FEED,
            )
            if evaluated.status == TriggerStatus.TRIGGER_EXPIRED:
                rt.pending_trigger = None
                self.db.record_trigger(
                    provider=self.provider_id,
                    game=game,
                    target_round_id=evaluated.target_round_id,
                    expiry_round_id=evaluated.expiry_round_id,
                    streak_count=evaluated.streak_count,
                    status=evaluated.status.value,
                    tie_break_reason=evaluated.tie_break_reason,
                )
                if rt.fsm.state == TabState.TRIGGER_READY:
                    rt.fsm.transition(TabState.OBSERVING)
                continue
            candidates.append(evaluated)

        if not candidates:
            return None

        winners, losers = resolve_simultaneous_triggers(
            candidates,
            game_priority_by_provider={self.provider_id: self._game_priority},
        )
        for loser in losers:
            lrt = self.tabs[loser.game_id]
            lrt.pending_trigger = None
            self.db.record_trigger(
                provider=self.provider_id,
                game=loser.game_id,
                target_round_id=loser.target_round_id,
                expiry_round_id=loser.expiry_round_id,
                streak_count=loser.streak_count,
                status=TriggerStatus.TRIGGER_EXPIRED.value,
                tie_break_reason=loser.tie_break_reason,
            )
            if lrt.fsm.state == TabState.TRIGGER_READY:
                lrt.fsm.transition(TabState.OBSERVING)

        if not winners:
            return None

        winner = winners[0]
        self.db.record_trigger(
            provider=self.provider_id,
            game=winner.game_id,
            target_round_id=winner.target_round_id,
            expiry_round_id=winner.expiry_round_id,
            streak_count=winner.streak_count,
            status=TriggerStatus.TRIGGER_READY.value,
            tie_break_reason=winner.tie_break_reason,
        )
        return winner

    async def handle_betting_window(self, game: str, round_id: str) -> None:
        """Attempt entry strictly on matching target_round_id (zero late entry)."""
        if self.mode == ProviderMode.OBSERVE_ONLY or self.provider_halted_state is not None:
            return

        rt = self.tabs[game]
        async with rt.lock:
            # Defensive guard: only allow entry/continuation from TRIGGER_READY or IN_LADDER
            # (never from PAUSED, SLICE_LOCKED, FLEET_LOCKED, STALE_FEED, AUTH_REQUIRED,
            # CONFIG_STALE, EMERGENCY_STOP, RECONCILIATION_REQUIRED, BET_UNKNOWN, SETTLING, etc.)
            if rt.active_bet is not None or rt.fsm.state not in (TabState.TRIGGER_READY, TabState.IN_LADDER):
                return
            if rt.pending_trigger is None and rt.active_ladder_id is None:
                return

            target_step = rt.current_step + 1 if rt.active_ladder_id else 1
            if rt.active_ladder_id is None:
                winner = await self.resolve_pending_triggers_for_round(round_id)
                if winner is None or winner.game_id != game:
                    return
                ladder_id = f"{self.provider_id}-{game}-{uuid.uuid4().hex[:8]}"
                if not self.wallet_lock.acquire(self.provider_id, game, ladder_id):
                    rt.pending_trigger = None
                    return
                rt.active_ladder_id = ladder_id
                rt.current_step = 0
                rt.ladder_total_staked_ngn = Decimal("0.00")
                rt.ladder_realized_pnl_ngn = Decimal("0.00")
                rt.pending_trigger = None
            else:
                ladder_id = rt.active_ladder_id

            # Step-3 (or configured) Cold-Wave policy check
            cw_eval = evaluate_cold_wave(
                policy=self.cold_wave_policy,
                current_step=target_step,
                recent_multipliers=list(rt.recent_multipliers),
                now=datetime.now(timezone.utc),
            )
            if cw_eval.should_pause:
                rt.pending_trigger = None
                if rt.fsm.state in (TabState.TRIGGER_READY, TabState.IN_LADDER, TabState.OBSERVING):
                    rt.fsm.transition(TabState.PAUSED)
                self.outbox.enqueue_event(
                    "state_change",
                    {
                        "provider": self.provider_id,
                        "game": game,
                        "state": TabState.PAUSED.value,
                        "reason": cw_eval.reason,
                    },
                )
                return

            if rt.fsm.state in (TabState.TRIGGER_READY, TabState.IN_LADDER):
                rt.fsm.transition(TabState.RISK_VALIDATION)

            if self.risk_snapshot_builder is not None:
                snapshot = self.risk_snapshot_builder(self.provider_id)
                decision = self.risk_manager.authorize_entry(
                    provider_id=self.provider_id,
                    game_id=game,
                    target_step=target_step,
                    snapshot=snapshot,
                    existing_ladder_id=ladder_id if target_step > 1 else "",
                )
                if not decision.allowed:
                    if target_step == 1:
                        self.wallet_lock.release(self.provider_id, ladder_id)
                        rt.active_ladder_id = None
                    if decision.halt_state and rt.fsm.state != decision.halt_state:
                        rt.fsm.transition(decision.halt_state)
                    elif rt.fsm.state == TabState.RISK_VALIDATION:
                        rt.fsm.transition(TabState.OBSERVING)
                    return
                stake_ngn = decision.candidate_stake_ngn
            else:
                from terbet_risk_core import stake_for_step
                stake_ngn = stake_for_step(target_step, self.effective_config)

            await self._execute_wager(rt, ladder_id=ladder_id, round_id=round_id, step=target_step, stake_ngn=stake_ngn)

    async def _execute_wager(
        self,
        rt: ProviderRuntimeTab,
        *,
        ladder_id: str,
        round_id: str,
        step: int,
        stake_ngn: Decimal,
    ) -> None:
        idempotency_key = f"{self.provider_id}:{rt.spec.game}:{round_id}:s{step}"
        prev_state = rt.fsm.state
        prev_history_len = len(rt.fsm.history)
        # Validate FSM transition BEFORE persisting any PREPARED row so illegal states never orphan DB entries
        rt.fsm.transition(TabState.BET_PENDING)
        try:
            self.db.upsert_ladder(
                ladder_id=ladder_id,
                provider=self.provider_id,
                game=rt.spec.game,
                current_step=step,
                total_staked_ngn=rt.ladder_total_staked_ngn + stake_ngn,
                status="OPEN",
            )
            # Mandatory: durably commit PREPARED before any bet click/action
            self.journal.prepare(
                idempotency_key=idempotency_key,
                ladder_id=ladder_id,
                provider=self.provider_id,
                game=rt.spec.game,
                round_id=round_id,
                step=step,
                stake_ngn=stake_ngn,
                pre_balance_ngn=self.balance_ngn,
            )
        except UnknownWagerRetryError:
            self.provider_halted_state = TabState.RECONCILIATION_REQUIRED
            rt.fsm.transition(TabState.RECONCILIATION_REQUIRED)
            return
        except Exception:
            # Pre-SUBMITTING failure only: restore prev_state so the tab never gets stuck in BET_PENDING
            rt.fsm._state = prev_state
            del rt.fsm._history[prev_history_len:]
            raise

        self.journal.mark_submitting(idempotency_key)

        if self.mode == ProviderMode.PAPER:
            self.journal.mark_accepted(idempotency_key)
            rt.fsm.transition(TabState.BET_ACCEPTED)
            self.balance_ngn -= stake_ngn
            rt.ladder_total_staked_ngn += stake_ngn
            rt.current_step = step
            rt.active_bet = ActivePaperBet(
                idempotency_key=idempotency_key,
                ladder_id=ladder_id,
                game=rt.spec.game,
                round_id=round_id,
                step=step,
                stake_ngn=stake_ngn,
                target_odds=self.effective_config.auto_cashout_multiplier,
            )
            rt.fsm.transition(TabState.IN_LADDER)
            return

        # LIVE mode — gated strictly by ProviderMode.LIVE and journal commit
        page = self._pages.get(rt.spec.game)
        from worker.providers.drivers.base import DriverBetVerificationError, DriverCouponDetectedError

        try:
            await self._submit_live_bet_dom(page, rt.spec, stake_ngn)
        except DriverCouponDetectedError as exc:
            # FreeBet / Coupon guard: abort before clicking, emit COUPON_DETECTED, pause tab
            self.journal.mark_rejected(idempotency_key)
            if step == 1:
                self.wallet_lock.release(self.provider_id, ladder_id)
                rt.active_ladder_id = None
                rt.current_step = 0
                rt.ladder_total_staked_ngn = Decimal("0.00")
                rt.ladder_realized_pnl_ngn = Decimal("0.00")
                self.db.upsert_ladder(
                    ladder_id=ladder_id,
                    provider=self.provider_id,
                    game=rt.spec.game,
                    current_step=step,
                    total_staked_ngn=Decimal("0.00"),
                    status="CANCELLED",
                    closed_at=datetime.now(timezone.utc).isoformat(),
                    realized_pnl_ngn=Decimal("0.00"),
                )
            rt.fsm.transition(TabState.OBSERVING)
            rt.fsm.transition(TabState.PAUSED)
            if self.on_event is not None:
                await self.on_event(
                    "COUPON_DETECTED",
                    {"provider": self.provider_id, "game": rt.spec.game, "round_id": round_id, "reason": str(exc)},
                )
            self.outbox.enqueue_event(
                "state_change",
                {"provider": self.provider_id, "game": rt.spec.game, "state": TabState.PAUSED.value, "reason": str(exc)},
            )
            return
        except DriverBetVerificationError as exc:
            self.journal.mark_rejected(idempotency_key)
            if step == 1:
                self.wallet_lock.release(self.provider_id, ladder_id)
                rt.active_ladder_id = None
                rt.current_step = 0
                rt.ladder_total_staked_ngn = Decimal("0.00")
                rt.ladder_realized_pnl_ngn = Decimal("0.00")
                self.db.upsert_ladder(
                    ladder_id=ladder_id,
                    provider=self.provider_id,
                    game=rt.spec.game,
                    current_step=step,
                    total_staked_ngn=Decimal("0.00"),
                    status="CANCELLED",
                    closed_at=datetime.now(timezone.utc).isoformat(),
                    realized_pnl_ngn=Decimal("0.00"),
                )
                next_state = TabState.OBSERVING
                rt.fsm.transition(next_state)
            else:
                next_state = TabState.PAUSED
                rt.fsm.transition(TabState.OBSERVING)
                rt.fsm.transition(next_state)
            self.outbox.enqueue_event(
                "state_change",
                {"provider": self.provider_id, "game": rt.spec.game, "state": next_state.value, "reason": str(exc)},
            )
            return
        except Exception as exc:
            # Never blindly retry an UNKNOWN wager after submit failure/disconnect
            self.journal.mark_unknown(idempotency_key, reason=f"submit_error:{type(exc).__name__}:{exc}")
            self.provider_halted_state = TabState.RECONCILIATION_REQUIRED
            rt.fsm.transition(TabState.BET_UNKNOWN)
            rt.fsm.transition(TabState.RECONCILIATION_REQUIRED)
            if self.on_alert is not None:
                jpeg = await self.capture_jpeg(self.provider_id, rt.spec.game) if self.capture_jpeg else None
                await self.on_alert(
                    self.provider_id,
                    rt.spec.game,
                    TabState.RECONCILIATION_REQUIRED,
                    f"mid_submit_disconnect:{exc}",
                    jpeg,
                )
            return

        self.journal.mark_accepted(idempotency_key)
        rt.fsm.transition(TabState.BET_ACCEPTED)
        self.balance_ngn -= stake_ngn
        rt.ladder_total_staked_ngn += stake_ngn
        rt.current_step = step
        rt.active_bet = ActivePaperBet(
            idempotency_key=idempotency_key,
            ladder_id=ladder_id,
            game=rt.spec.game,
            round_id=round_id,
            step=step,
            stake_ngn=stake_ngn,
            target_odds=self.effective_config.auto_cashout_multiplier,
        )
        if step >= 2 and self.on_event is not None:
            await self.on_event(
                f"STEP_{step}",
                {"provider": self.provider_id, "game": rt.spec.game, "round_id": round_id, "stake_ngn": str(stake_ngn)},
            )
        if self.on_auto_snapshot is not None and self.risk_manager.should_capture_auto_snapshot(step):
            await self.on_auto_snapshot(self.provider_id, rt.spec.game, "STEP4_PLUS")

        rt.fsm.transition(TabState.IN_LADDER)

    async def _submit_live_bet_dom(self, page: Any, spec: ProviderTabSpec, stake_ngn: Decimal) -> None:
        """Humanized DOM stake entry and Bet click (delegates to GamePanelDriver when attached)."""
        if page is None:
            raise RuntimeError(f"No browser page attached for {spec.provider}/{spec.game}")
        if spec.driver is not None:
            t0 = asyncio.get_running_loop().time()
            frame_or_page = await spec.driver.open_game(page)
            snap = await spec.driver.prepare_and_verify_bet(
                frame_or_page,
                stake_ngn,
                self.effective_config.auto_cashout_multiplier,
            )
            prep_sec = asyncio.get_running_loop().time() - t0
            prep_ms = int(prep_sec * 1000)
            target_delay_sec = random.uniform(self.min_bet_click_delay_sec, self.max_bet_click_delay_sec)
            jitter_sec = max(0.0, target_delay_sec - prep_sec)
            jitter_ms = int(jitter_sec * 1000)
            logger.info(
                "LIVE BET VERIFIED on %s/%s in %dms (jitter=%dms): stake=%s auto_cashout=%sx btn=%r — clicking Bet",
                spec.provider,
                spec.game,
                prep_ms,
                jitter_ms,
                snap.stake_ngn,
                snap.auto_cashout,
                snap.button_label,
            )
            if jitter_sec > 0.0:
                await asyncio.sleep(jitter_sec)
            await spec.driver.click_bet(frame_or_page)
            total_ms = int((asyncio.get_running_loop().time() - t0) * 1000)
            logger.info(
                "LIVE BET CLICKED on %s/%s: stake=%s (prep=%dms, jitter=%dms, total=%dms)",
                spec.provider,
                spec.game,
                snap.stake_ngn,
                prep_ms,
                jitter_ms,
                total_ms,
            )
            try:
                await asyncio.sleep(0.5)
                post_bal = await spec.driver.read_balance(frame_or_page)
                logger.info("LIVE BET POST-CLICK BAL on %s/%s: bal=%s", spec.provider, spec.game, post_bal)
            except Exception:
                pass
            return
        stake_el = page.locator(spec.stake_input_selector)
        await stake_el.fill(str(stake_ngn))
        bet_btn = page.locator(spec.bet_button_selector)
        await bet_btn.click()

    def _settle_active_bet_sync(
        self,
        rt: ProviderRuntimeTab,
        crash_multiplier: Decimal,
    ) -> tuple[str, dict[str, Any]]:
        """Atomically commit settlement DB rows, memory state, wallet lock, and FSM with zero awaits."""
        bet = rt.active_bet
        assert bet is not None
        rt.fsm.transition(TabState.SETTLING)
        won = crash_multiplier >= bet.target_odds
        if won:
            payout = (bet.stake_ngn * bet.target_odds).quantize(Decimal("0.01"))
            pnl = payout - bet.stake_ngn
            self.balance_ngn += payout
        else:
            pnl = -bet.stake_ngn

        self.daily_pnl_ngn += pnl
        rt.ladder_realized_pnl_ngn += pnl
        self.journal.mark_settled(
            bet.idempotency_key,
            post_balance_ngn=self.balance_ngn,
            outbox_payload={
                "idempotency_key": bet.idempotency_key,
                "provider": self.provider_id,
                "game": bet.game,
                "execution_mode": self.mode.value,
                "stake_ngn": str(bet.stake_ngn),
                "target_odds": str(bet.target_odds),
                "crash_multiplier": str(crash_multiplier),
                "result": "WIN" if won else "LOSS",
                "pnl_ngn": str(pnl),
                "post_balance_ngn": str(self.balance_ngn),
                "step": bet.step,
            },
        )
        rt.active_bet = None
        if won or bet.step >= self.effective_config.max_steps:
            self.db.upsert_ladder(
                ladder_id=bet.ladder_id,
                provider=self.provider_id,
                game=bet.game,
                current_step=bet.step,
                total_staked_ngn=rt.ladder_total_staked_ngn,
                status="CLOSED",
                closed_at=datetime.now(timezone.utc).isoformat(),
                realized_pnl_ngn=rt.ladder_realized_pnl_ngn,
            )
            self.wallet_lock.release(self.provider_id, bet.ladder_id)
            rt.active_ladder_id = None
            rt.current_step = 0
            rt.ladder_total_staked_ngn = Decimal("0.00")
            rt.ladder_realized_pnl_ngn = Decimal("0.00")
            rt.fsm.transition(TabState.OBSERVING)
        else:
            rt.fsm.transition(TabState.IN_LADDER)

        return (
            "WIN" if won else "LOSS",
            {
                "provider": self.provider_id,
                "game": bet.game,
                "round_id": bet.round_id,
                "step": bet.step,
                "pnl_ngn": str(pnl),
                "balance_ngn": str(self.balance_ngn),
            },
        )

    async def _settle_active_bet(self, rt: ProviderRuntimeTab, crash_multiplier: Decimal) -> None:
        event_name, payload = self._settle_active_bet_sync(rt, crash_multiplier)
        if self.on_event is not None:
            await self.on_event(event_name, payload)
