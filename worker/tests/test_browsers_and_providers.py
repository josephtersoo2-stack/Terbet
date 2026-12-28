"""Real Apostate Chromium + Xvfb E2E tests for Phase 3 browser & provider layers."""

from __future__ import annotations

import asyncio
from decimal import Decimal
import os
from pathlib import Path
from unittest.mock import AsyncMock

import psutil
import pytest

from terbet_risk_core import (
    BackendCeilings,
    ColdWavePolicy,
    FleetRiskManager,
    FleetRiskSnapshot,
    JournalStatus,
    ProviderMode,
    ProviderRiskSnapshot,
    ProviderWalletLock,
    RiskConfig,
    TabState,
    TriggerStatus,
    WatchdogConfig,
    resolve_effective_config,
)
from worker.browsers import ApostateBrowserPool, ProviderBrowserConfig
from worker.persistence import BetJournalRepository, OutboxRepository, SqliteDatabase
from worker.providers.bcgame import BcGameAdapter, default_bcgame_tabs
from worker.providers.football import FootballAdapter, default_football_tabs
from worker.providers.ilotbet import IlotBetAdapter, default_ilotbet_tabs
from worker.tests.mock_providers import ALL_GAMES, MockProviderServer

pytestmark = pytest.mark.asyncio

JPEG_MAGIC = b"\xff\xd8\xff"
MAX_JPEG_BYTES = 512 * 1024


def _apostate_cache_dir() -> Path | None:
    env = os.environ.get("APOSTATE_CACHE_DIR")
    return Path(env) if env else None


async def _wait_for(predicate, *, timeout: float = 5.0, interval: float = 0.05) -> None:
    deadline = asyncio.get_running_loop().time() + timeout
    while asyncio.get_running_loop().time() < deadline:
        if predicate():
            return
        await asyncio.sleep(interval)
    raise AssertionError("Condition not reached before timeout")


async def test_full_three_profile_apostate_xvfb_e2e(tmp_path: Path):
    """Launches 3 isolated Apostate persistent contexts (6 tabs) on Xvfb and tests all Phase 3 invariants."""
    effective = resolve_effective_config(RiskConfig(), BackendCeilings(), config_version=1)
    fast_watchdog = WatchdogConfig(
        heartbeat_interval_sec=1,
        worker_offline_threshold_sec=2,
        ws_stale_threshold_sec=1,
        connection_overlay_threshold_sec=1,
        max_tab_reload_attempts=2,
        reload_cooldown_sec=0,
    )
    risk_mgr = FleetRiskManager(effective)
    wallet_lock = ProviderWalletLock()
    db = SqliteDatabase(tmp_path / "worker.db")
    outbox = OutboxRepository(db)
    journal = BetJournalRepository(db, outbox=outbox)
    blocked_urls: list[str] = []
    alerts: list[tuple[str, str, TabState, str, bytes | None]] = []

    async def on_alert(provider: str, game: str, state: TabState, reason: str, jpeg: bytes | None) -> None:
        alerts.append((provider, game, state, reason, jpeg))

    pool = ApostateBrowserPool(cache_dir=_apostate_cache_dir())

    async with MockProviderServer() as mock:
        try:
            # 1. Launch 3 completely isolated persistent Apostate processes (2 tabs each)
            bc_browser = await pool.launch_provider(
                ProviderBrowserConfig(
                    provider="bcgame",
                    user_data_dir=tmp_path / "profiles" / "bcgame",
                    game_1="crash",
                    game_2="game_2",
                    headless=False,
                    on_blocked_request=blocked_urls.append,
                )
            )
            fb_browser = await pool.launch_provider(
                ProviderBrowserConfig(
                    provider="football",
                    user_data_dir=tmp_path / "profiles" / "football",
                    game_1="super_hero",
                    game_2="game_2",
                    headless=False,
                    on_blocked_request=blocked_urls.append,
                )
            )
            il_browser = await pool.launch_provider(
                ProviderBrowserConfig(
                    provider="ilotbet",
                    user_data_dir=tmp_path / "profiles" / "ilotbet",
                    game_1="best_aviator",
                    game_2="game_2",
                    headless=False,
                    on_blocked_request=blocked_urls.append,
                )
            )

            assert bc_browser.context is not fb_browser.context
            assert fb_browser.context is not il_browser.context
            assert len(pool.providers) == 3

            # Measure Chromium memory footprint across the 3 isolated profiles
            total_rss_mb = 0.0
            total_pss_mb = 0.0
            proc_count = 0
            for proc in psutil.process_iter(["name", "cmdline"]):
                try:
                    cmd = " ".join(proc.info["cmdline"] or [])
                    if "chrome" in (proc.info["name"] or "").lower() or str(tmp_path / "profiles") in cmd:
                        mi = proc.memory_full_info()
                        total_rss_mb += mi.rss / (1024 * 1024)
                        total_pss_mb += getattr(mi, "pss", mi.uss) / (1024 * 1024)
                        proc_count += 1
                except (psutil.NoSuchProcess, psutil.AccessDenied):
                    continue
            print(
                f"\n[Metrics] 3 Apostate profiles ({proc_count} procs): "
                f"PSS={total_pss_mb:.1f} MB (summed RSS={total_rss_mb:.1f} MB)"
            )

            def _snapshot_builder(provider_id: str) -> FleetRiskSnapshot:
                return FleetRiskSnapshot(
                    trading_day=effective.trading_day(),
                    providers=(
                        ProviderRiskSnapshot("bcgame", mode=ProviderMode.OBSERVE_ONLY),
                        ProviderRiskSnapshot("football", mode=ProviderMode.PAPER),
                        ProviderRiskSnapshot("ilotbet", mode=ProviderMode.PAPER),
                    ),
                    active_ladders=(),
                    config_verified=True,
                )

            bc_adapter = BcGameAdapter(
                tabs=default_bcgame_tabs(
                    crash_url=mock.url_for("bcgame", "crash"),
                    game2_url=mock.url_for("bcgame", "game_2"),
                ),
                mode=ProviderMode.OBSERVE_ONLY,
                db=db,
                risk_manager=risk_mgr,
                wallet_lock=wallet_lock,
                watchdog=fast_watchdog,
                journal=journal,
                outbox=outbox,
                capture_jpeg=pool.capture_jpeg,
                on_alert=on_alert,
            )
            fb_adapter = FootballAdapter(
                tabs=default_football_tabs(
                    super_hero_url=mock.url_for("football", "super_hero"),
                    game2_url=mock.url_for("football", "game_2"),
                ),
                mode=ProviderMode.PAPER,
                db=db,
                risk_manager=risk_mgr,
                wallet_lock=wallet_lock,
                watchdog=fast_watchdog,
                journal=journal,
                outbox=outbox,
                risk_snapshot_builder=_snapshot_builder,
                capture_jpeg=pool.capture_jpeg,
                on_alert=on_alert,
            )
            il_adapter = IlotBetAdapter(
                tabs=default_ilotbet_tabs(
                    aviator_url=mock.url_for("ilotbet", "best_aviator"),
                    game2_url=mock.url_for("ilotbet", "game_2"),
                ),
                mode=ProviderMode.PAPER,
                db=db,
                risk_manager=risk_mgr,
                wallet_lock=wallet_lock,
                watchdog=fast_watchdog,
                cold_wave_policy=ColdWavePolicy(enabled=False),
                journal=journal,
                outbox=outbox,
                risk_snapshot_builder=_snapshot_builder,
                capture_jpeg=pool.capture_jpeg,
                on_alert=on_alert,
            )

            bc_adapter.attach_pages(bc_browser.tab_1, bc_browser.tab_2)
            fb_adapter.attach_pages(fb_browser.tab_1, fb_browser.tab_2)
            il_adapter.attach_pages(il_browser.tab_1, il_browser.tab_2)

            # Navigate all 6 tabs
            await asyncio.gather(
                bc_browser.tab_1.goto(mock.url_for("bcgame", "crash"), wait_until="domcontentloaded"),
                bc_browser.tab_2.goto(mock.url_for("bcgame", "game_2"), wait_until="domcontentloaded"),
                fb_browser.tab_1.goto(mock.url_for("football", "super_hero"), wait_until="domcontentloaded"),
                fb_browser.tab_2.goto(mock.url_for("football", "game_2"), wait_until="domcontentloaded"),
                il_browser.tab_1.goto(mock.url_for("ilotbet", "best_aviator"), wait_until="domcontentloaded"),
                il_browser.tab_2.goto(mock.url_for("ilotbet", "game_2"), wait_until="domcontentloaded"),
            )
            await mock.wait_for_all_ws(ALL_GAMES, timeout=15.0)

            # Verify Africa/Lagos timezone & en-NG locale
            tz_locale = await bc_browser.tab_1.evaluate(
                "() => ({ tz: Intl.DateTimeFormat().resolvedOptions().timeZone, lang: navigator.language })"
            )
            assert tz_locale["tz"] == "Africa/Lagos"
            assert tz_locale["lang"].lower().startswith("en-ng")

            # 2. Verify keepalive.py inside best_aviator's nested iframe
            game_frame = il_browser.tab_1.frame_locator("#game-frame")
            assert game_frame is not None
            nested_frame = next(f for f in il_browser.tab_1.frames if "/frames/ilotbet/best_aviator" in f.url)
            keepalive_check = await nested_frame.evaluate(
                """() => {
                    let visFired = false;
                    let blurFired = false;
                    window.addEventListener('visibilitychange', () => { visFired = true; }, false);
                    document.addEventListener('visibilitychange', () => { visFired = true; }, false);
                    window.addEventListener('blur', () => { blurFired = true; }, false);
                    document.dispatchEvent(new Event('visibilitychange', { bubbles: true }));
                    window.dispatchEvent(new Event('blur'));
                    return {
                        installed: Boolean(window.__terbetKeepaliveInstalled),
                        visibilityState: document.visibilityState,
                        hidden: document.hidden,
                        hasFocus: document.hasFocus(),
                        visFired,
                        blurFired,
                    };
                }""",
                isolated_context=False,
            )
            assert keepalive_check == {
                "installed": True,
                "visibilityState": "visible",
                "hidden": False,
                "hasFocus": True,
                "visFired": False,
                "blurFired": False,
            }

            # 3. Verify network_filter.py aborted mock analytics tracker while allowing all 6 WS
            assert mock.analytics_requests == []
            assert any("/analytics/tracker.js" in u for u in blocked_urls)

            # 4. OBSERVE_ONLY & PAPER sniff all 6 live WS with duplicate round rejection
            for provider, game in ALL_GAMES:
                await mock.push_round(provider, game, "R-BASE-1", "2.15")
                await mock.push_round(provider, game, "R-BASE-1", "2.15")  # duplicate

            def _round_count() -> int:
                return int(db.connection.execute("SELECT COUNT(*) FROM local_rounds").fetchone()[0])

            await _wait_for(lambda: _round_count() == 6)
            assert bc_adapter.tabs["crash"].sniffer.status.duplicate_rounds_seen == 1
            assert bc_adapter.tabs["crash"].active_bet is None  # OBSERVE_ONLY never bets

            # Simultaneous dual-tab iLotBet trigger:
            # best_aviator streak = 2 (<1.50x), game_2 streak = 3 (<1.50x) -> game_2 MUST win!
            await mock.push_round("ilotbet", "best_aviator", "R-IL-1", "1.10")
            await mock.push_round("ilotbet", "best_aviator", "R-IL-2", "1.20", next_round_id="R-IL-TARGET")
            await mock.push_round("ilotbet", "game_2", "R-IL-1", "1.05")
            await mock.push_round("ilotbet", "game_2", "R-IL-2", "1.15")
            await mock.push_round("ilotbet", "game_2", "R-IL-3", "1.40", next_round_id="R-IL-TARGET")
            await _wait_for(
                lambda: (
                    il_adapter.tabs["best_aviator"].pending_trigger is not None
                    and il_adapter.tabs["game_2"].pending_trigger is not None
                )
            )
            winner = await il_adapter.resolve_pending_triggers_for_round("R-IL-TARGET")
            assert winner is not None
            assert winner.game_id == "game_2"
            assert winner.streak_count == 3
            assert winner.tie_break_reason == "won:longer_streak"

            expired_rows = db.connection.execute(
                "SELECT game, status, tie_break_reason FROM triggers WHERE provider='ilotbet' AND status=?",
                (TriggerStatus.TRIGGER_EXPIRED.value,),
            ).fetchall()
            assert any(r["game"] == "best_aviator" and "longer_streak" in r["tie_break_reason"] for r in expired_rows)

            # 5. Stale WS + Connection... overlay on best_aviator -> 2 reloads -> STALE_FEED + valid JPEG
            aviator_sniffer = il_adapter.tabs["best_aviator"].sniffer
            reloads_before = mock.page_requests_count[("ilotbet", "best_aviator")]
            mock.freeze_feed("ilotbet", "best_aviator", frozen=True)
            await mock.push_overlay("ilotbet", "best_aviator", visible=True)
            await asyncio.sleep(0.1)

            # Trigger watchdog ticks past ws_stale_threshold_sec=1s
            base_now = aviator_sniffer.status.last_ws_frame_at + 2.0
            assert await aviator_sniffer.check_once(now=base_now) is None  # reload #1
            assert aviator_sniffer.status.reload_attempts == 1
            assert await aviator_sniffer.check_once(now=base_now + 0.5) is None  # reload #2
            assert aviator_sniffer.status.reload_attempts == 2
            halted = await aviator_sniffer.check_once(now=base_now + 1.0)
            assert halted == TabState.STALE_FEED
            assert mock.page_requests_count[("ilotbet", "best_aviator")] >= reloads_before + 2

            stale_alert = next(a for a in alerts if a[0] == "ilotbet" and a[1] == "best_aviator" and a[2] == TabState.STALE_FEED)
            assert stale_alert[4] is not None and stale_alert[4].startswith(JPEG_MAGIC)
            assert len(stale_alert[4]) <= MAX_JPEG_BYTES

            # 6. Login/CAPTCHA overlay -> AUTH_REQUIRED + valid JPEG, zero reload bypass attempts
            fb_sniffer = fb_adapter.tabs["super_hero"].sniffer
            fb_reloads_before = fb_sniffer.status.reload_attempts
            await mock.push_auth_wall("football", "super_hero", visible=True)
            await _wait_for(lambda: fb_sniffer.detect_auth_wall is not None)
            await asyncio.sleep(0.15)
            auth_halt = await fb_sniffer.check_once()
            assert auth_halt == TabState.AUTH_REQUIRED
            assert fb_sniffer.status.reload_attempts == fb_reloads_before
            assert fb_adapter.auth_ok is False
            auth_alert = next(a for a in alerts if a[0] == "football" and a[2] == TabState.AUTH_REQUIRED)
            assert auth_alert[4] is not None and auth_alert[4].startswith(JPEG_MAGIC)
            assert len(auth_alert[4]) <= MAX_JPEG_BYTES

            # 7. Mid-SUBMITTING disconnect in LIVE mode -> UNKNOWN -> RECONCILIATION_REQUIRED, zero duplicate bet
            bc_adapter.mode = ProviderMode.LIVE
            bc_adapter._submit_live_bet_dom = AsyncMock(side_effect=ConnectionError("socket reset mid-click"))
            bc_rt = bc_adapter.tabs["crash"]
            bc_rt.pending_trigger = None
            await mock.push_round("bcgame", "crash", "R-LIVE-1", "1.12")
            await mock.push_round("bcgame", "crash", "R-LIVE-2", "1.25", next_round_id="R-LIVE-ENTRY")
            await _wait_for(lambda: bc_rt.pending_trigger is not None)
            await bc_adapter.handle_betting_window("crash", "R-LIVE-ENTRY")

            assert bc_adapter.provider_halted_state == TabState.RECONCILIATION_REQUIRED
            assert bc_rt.fsm.state == TabState.RECONCILIATION_REQUIRED
            entry = journal.get("bcgame:crash:R-LIVE-ENTRY:s1")
            assert entry is not None
            assert entry.status == JournalStatus.UNKNOWN
            assert bc_adapter._submit_live_bet_dom.await_count == 1

            # Attempting another window on the halted provider MUST NOT submit a duplicate bet
            await bc_adapter.handle_betting_window("crash", "R-LIVE-ENTRY")
            assert bc_adapter._submit_live_bet_dom.await_count == 1

        finally:
            await pool.close_all()
            db.close()
