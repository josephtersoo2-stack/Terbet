"""Unit tests for live BC.Game & Football.com Super Hero parsers and operator launcher commands."""

from __future__ import annotations

from decimal import Decimal
import gzip
from pathlib import Path
from unittest.mock import AsyncMock, MagicMock

import pytest

from terbet_risk_core import (
    BackendCeilings,
    ColdWavePolicy,
    FleetRiskManager,
    ProviderMode,
    ProviderWalletLock,
    RiskConfig,
    TabState,
    WatchdogConfig,
    resolve_effective_config,
)
from worker.browsers.live_parsers import (
    parse_bcgame_crash_frame,
    parse_football_super_hero_frame,
)
from worker.config import ProviderRuntimeConfig, RemoteConfigBundle, WorkerEnvConfig
from worker.persistence import SqliteDatabase
from worker.providers.base import ProviderTabSpec
from worker.providers.bcgame import BcGameAdapter
from worker.supervisor import WorkerSupervisor


def test_parse_bcgame_real_binary_ed_frame():
    # Exact frame captured live from wss://socketv4.bc.game/socket.io/
    frame = b"\x04\x02\x05/g/cm\x02ed\x08\xcf\xdc\xde\x040\xb7\x01"
    ev = parse_bcgame_crash_frame(frame)
    assert ev is not None
    assert ev.phase == "SETTLED"
    assert ev.crash_multiplier == Decimal("1.83")
    assert ev.round_id.isdigit()


def test_parse_bcgame_pr_pg_and_mock_json_fallback():
    pr = parse_bcgame_crash_frame(b"\x04\x02\x05/g/cm\x02pr\x08\xd0\xdc\xde\x04\x18\xfb\xc0\xf4\x9f\xac4")
    assert pr is not None
    assert pr.phase == "BETTING_OPEN"
    assert pr.round_id.isdigit()

    pg = parse_bcgame_crash_frame(b"\x04\x02\x05/g/cm\x02pg\x08\xdb\x0e\x10\xcc\xdc\xde\x04")
    assert pg is not None
    assert pg.phase == "HEARTBEAT"

    mock = parse_bcgame_crash_frame('{"provider":"bcgame","round_id":"r-1","crash_multiplier":"2.45"}')
    assert mock is not None
    assert mock.phase == "SETTLED"
    assert mock.crash_multiplier == Decimal("2.45")


def test_parse_football_super_hero_real_text_and_gzip_frames():
    settled = parse_football_super_hero_frame("4|5776744|1.00|3000")
    assert settled is not None
    assert settled.phase == "SETTLED"
    assert settled.round_id == "5776744"
    assert settled.next_round_id == "5776745"
    assert settled.crash_multiplier == Decimal("1.00")

    gz_settled = gzip.compress(b"12|5776748|1.35")
    ev_gz = parse_football_super_hero_frame(gz_settled)
    assert ev_gz is not None
    assert ev_gz.phase == "SETTLED"
    assert ev_gz.round_id == "5776748"
    assert ev_gz.next_round_id == "5776749"
    assert ev_gz.crash_multiplier == Decimal("1.35")

    opening = parse_football_super_hero_frame("1|5776749|5000|5000")
    assert opening is not None
    assert opening.phase == "BETTING_OPEN"
    assert opening.round_id == "5776749"

    flying = parse_football_super_hero_frame("3|5776749|1.07")
    assert flying is not None
    assert flying.phase == "FLYING"
    assert flying.raw is not None
    assert flying.raw["live_multiplier"] == "1.07"

    nxt = parse_football_super_hero_frame("5|5776750")
    assert nxt is not None
    assert nxt.phase == "HEARTBEAT"
    assert nxt.next_round_id == "5776750"

    # STOMP campaign frames must be ignored completely
    assert parse_football_super_hero_frame("CONNECTED\nversion:1.2\nuser-name:secret") is None
    assert parse_football_super_hero_frame("MESSAGE\ndestination:/topic/foo\n\n{}") is None

    # Mock JSON fallback preserved
    mock = parse_football_super_hero_frame('{"provider":"football","round_id":"sh-1","crash_multiplier":"3.21"}')
    assert mock is not None
    assert mock.phase == "SETTLED"
    assert mock.crash_multiplier == Decimal("3.21")


def _encode_sfs_val(val):
    import struct
    if val is None:
        return b"\x00"
    if isinstance(val, int):
        return b"\x04" + struct.pack(">i", val)
    if isinstance(val, float):
        return b"\x07" + struct.pack(">d", val)
    if isinstance(val, str):
        raw = val.encode("utf-8")
        return b"\x08" + struct.pack(">H", len(raw)) + raw
    if isinstance(val, dict):
        out = bytearray(b"\x12" + struct.pack(">H", len(val)))
        for k, v in val.items():
            kb = k.encode("utf-8")
            out += struct.pack(">H", len(kb)) + kb + _encode_sfs_val(v)
        return bytes(out)
    raise TypeError(type(val))


def _pack_sfs_packet(cmd: str, inner: dict, *, compress: bool = False) -> bytes:
    import struct, zlib
    body = _encode_sfs_val({"p": {"c": cmd, "p": inner}})
    if compress:
        comp = zlib.compress(body)
        return b"\xa0" + struct.pack(">H", len(comp)) + comp
    return b"\x80" + struct.pack(">H", len(body)) + body


def test_parse_spribe_aviator_sfs_frames():
    from worker.browsers.live_parsers import make_spribe_aviator_parser

    parser = make_spribe_aviator_parser("football")

    # Settled crash round (roundChartInfo) — uncompressed
    settled_pkt = _pack_sfs_packet("roundChartInfo", {"code": 200, "maxMultiplier": 6.36, "roundId": 3902231})
    ev = parser(settled_pkt)
    assert ev is not None
    assert ev.phase == "SETTLED"
    assert ev.round_id == "3902231"
    assert ev.crash_multiplier == Decimal("6.36")

    # Zlib-compressed roundChartInfo
    settled_zlib = _pack_sfs_packet("roundChartInfo", {"code": 200, "maxMultiplier": 1.05, "roundId": 3902232}, compress=True)
    ev_z = parser(settled_zlib)
    assert ev_z is not None
    assert ev_z.phase == "SETTLED"
    assert ev_z.round_id == "3902232"
    assert ev_z.crash_multiplier == Decimal("1.05")

    # BETTING_OPEN (changeState newStateId=1)
    open_pkt = _pack_sfs_packet("changeState", {"newStateId": 1, "roundId": 3902233, "timeLeft": 5000})
    ev_open = parser(open_pkt)
    assert ev_open is not None
    assert ev_open.phase == "BETTING_OPEN"
    assert ev_open.round_id == "3902233"

    # FLYING live tick (x)
    x_pkt = _pack_sfs_packet("x", {"code": 200, "x": 1.42})
    ev_x = parser(x_pkt)
    assert ev_x is not None
    assert ev_x.phase == "FLYING"
    assert ev_x.raw is not None
    assert ev_x.raw["live_multiplier"] == "1.42"

    # HEARTBEAT (onlinePlayers)
    hb_pkt = _pack_sfs_packet("onlinePlayers", {"code": 200, "onlinePlayers": 417})
    ev_hb = parser(hb_pkt)
    assert ev_hb is not None
    assert ev_hb.phase == "HEARTBEAT"

    # Mock JSON fallback preserved
    mock = parser('{"provider":"football","round_id":"av-1","crash_multiplier":"2.88"}')
    assert mock is not None
    assert mock.phase == "SETTLED"
    assert mock.crash_multiplier == Decimal("2.88")


@pytest.mark.asyncio
async def test_supervisor_launch_setup_start_and_stop_commands(tmp_path: Path):
    env_cfg = WorkerEnvConfig(
        worker_id="test-worker-ops",
        api_base_url="http://127.0.0.1:9",
        worker_api_token="tok",
        ably_api_key="",
        profiles_dir=tmp_path / "profiles",
        db_path=tmp_path / "worker.db",
        git_commit="abc123",
        proxy_by_provider={},
        apostate_cache_dir=None,
        headless=True,
        mock_base_url="http://127.0.0.1:19999",
        vnc_token_file=tmp_path / "vnc_tokens",
    )
    sup = WorkerSupervisor(env_cfg)
    try:
        eff = resolve_effective_config(RiskConfig(), BackendCeilings(), config_version=3)
        sup.config_bundle = RemoteConfigBundle(
            config_version=3,
            policy_name="Test",
            updated_at="2026-12-29T00:00:00Z",
            risk_config=RiskConfig(),
            backend_ceilings=BackendCeilings(),
            effective_config=eff,
            watchdog_config=WatchdogConfig(),
            cold_wave_policy=ColdWavePolicy(),
            providers={
                "bcgame": ProviderRuntimeConfig("bcgame", True, ProviderMode.OBSERVE_ONLY, "crash", ""),
                "football": ProviderRuntimeConfig("football", True, ProviderMode.OBSERVE_ONLY, "super_hero", "aviator"),
            },
        )
        sup.config_verified = True
        sup.send_heartbeat_once = AsyncMock()  # type: ignore[method-assign]
        sup.sync_remote_config = AsyncMock(return_value=True)  # type: ignore[method-assign]

        fake_page = MagicMock()
        fake_page.url = "http://127.0.0.1:19999/games/bcgame/crash"
        fake_page.goto = AsyncMock()
        fake_page.on = MagicMock()
        fake_page.frames = [fake_page]
        async def _fake_eval(script, *args):
            if "NGN" in str(script):
                return "332.79"
            if "markers" in str(script):
                return None
            return False

        fake_page.evaluate = AsyncMock(side_effect=_fake_eval)
        fake_locator = MagicMock()
        fake_locator.first = fake_locator
        fake_locator.count = AsyncMock(return_value=0)
        fake_locator.is_visible = AsyncMock(return_value=False)
        fake_page.locator = MagicMock(return_value=fake_locator)

        fake_managed = MagicMock()
        fake_managed.tab_1 = fake_page
        fake_managed.tab_2 = None

        sup.pool.launch_provider = AsyncMock(return_value=fake_managed)  # type: ignore[method-assign]
        sup.pool.close_provider = AsyncMock()  # type: ignore[method-assign]

        # 1. LAUNCH_BROWSERS for selected provider/games
        status, payload = await sup.handle_command(
            {
                "command_type": "LAUNCH_BROWSERS",
                "payload": {"providers": [{"provider": "bcgame", "game_1": "crash", "game_2": ""}]},
            }
        )
        assert status == "ACKED"
        assert payload["results"]["bcgame"]["launched"] is True
        assert payload["results"]["bcgame"]["games"] == ["crash"]
        assert "bcgame" in sup.adapters

        # Simulate a live settled round -> verifies rounds_captured telemetry increments
        ev = parse_bcgame_crash_frame(b"\x04\x02\x05/g/cm\x02ed\x08\xcf\xdc\xde\x040\xb7\x01")
        assert ev is not None
        await sup.adapters["bcgame"].handle_round_event("crash", ev)
        tel = sup.adapters["bcgame"].get_tab_telemetry("crash")
        assert tel["rounds_captured"] == 1
        assert tel["last_multiplier"] == "1.83"

        # 2. SETUP_PANELS verifies game open and updates NGN balance without crashing
        status, setup_payload = await sup.handle_command(
            {"command_type": "SETUP_PANELS", "payload": {"provider": "bcgame", "sync_config": True}}
        )
        assert status == "ACKED"
        assert setup_payload["report"]["bcgame"]["balance_ngn"] == "332.79"

        # 3. START_WORKING refuses when emergency stop active
        sup.reconciler.set_emergency_stop(True, reason="test")
        status, blk_payload = await sup.handle_command(
            {"command_type": "START_WORKING", "payload": {"providers": ["bcgame"]}}
        )
        assert status == "REJECTED"
        assert blk_payload["reason"] == "emergency_stop_active"

        # Clear emergency stop -> START_WORKING succeeds cleanly
        sup.reconciler.set_emergency_stop(False, reason="cleared")
        status, start_payload = await sup.handle_command(
            {"command_type": "START_WORKING", "payload": {"providers": ["bcgame"], "manual_resume_approved": True}}
        )
        assert status == "ACKED", start_payload
        assert start_payload["started"] == ["bcgame"]

        # 4. STOP_PROVIDER closes browser and marks tab STOPPED
        status, stop_payload = await sup.handle_command(
            {"command_type": "STOP_PROVIDER", "payload": {"provider": "bcgame"}}
        )
        assert status == "ACKED"
        assert stop_payload["stopped"] is True
        assert sup.adapters["bcgame"].tabs["crash"].browser_running is False
        assert sup.adapters["bcgame"].tabs["crash"].panel_status == "STOPPED"
    finally:
        for pid in list(sup._provider_watchdog_tasks.keys()):
            sup._cancel_provider_watchdogs(pid)
        sup.db.close()


@pytest.mark.asyncio
async def test_setup_reads_balance_even_if_panel_uncalibrated_and_marks_unverified_when_missing(tmp_path):
    from terbet_risk_core import WatchdogConfig
    from worker.persistence.bet_journal import BetJournalRepository
    from worker.persistence.outbox import OutboxRepository
    from worker.providers.football import FootballAdapter

    class _UncalibratedDriver:
        async def open_game(self, page):
            return page

        async def read_balance(self, page):
            raise RuntimeError("balance selector missing")

        async def ensure_panel_ready(self, page):
            raise RuntimeError("Auto Cashout toggle not found")

    db = SqliteDatabase(tmp_path / "bal.db")
    try:
        db.initialize()
        eff = resolve_effective_config(RiskConfig(), BackendCeilings(), config_version=18)
        adapter = FootballAdapter(
            tabs=(
                ProviderTabSpec(
                    provider="football",
                    game="super_hero",
                    url="https://www.football.com/ng/games/super-hero",
                    parser=lambda _: None,
                    driver=_UncalibratedDriver(),
                ),
            ),
            mode=ProviderMode.OBSERVE_ONLY,
            db=db,
            risk_manager=FleetRiskManager(eff),
            wallet_lock=ProviderWalletLock(),
            watchdog=WatchdogConfig(),
            cold_wave_policy=ColdWavePolicy(),
            journal=BetJournalRepository(db),
            outbox=OutboxRepository(db),
        )
        fake_page = MagicMock()
        fake_page.url = "https://www.football.com/ng/games/super-hero"
        fake_page.frames = [fake_page]
        fake_page.on = MagicMock()
        fake_locator = MagicMock()
        fake_locator.first = fake_locator
        fake_locator.count = AsyncMock(return_value=0)
        fake_locator.is_visible = AsyncMock(return_value=False)
        fake_page.locator = MagicMock(return_value=fake_locator)
        fake_page.evaluate = AsyncMock(return_value="40.00")
        adapter.attach_pages(fake_page)

        tel = await adapter.setup_and_verify_tab("super_hero")
        assert adapter.balance_ngn == Decimal("40.00")
        assert tel["balance_verified"] is True
        assert tel["panel_status"] == "NEEDS_CALIBRATION"

        # If header reader finds nothing (e.g. only BET button/promo exists), do NOT fake balance_verified=True
        fake_page.evaluate = AsyncMock(return_value=None)
        tel2 = await adapter.setup_and_verify_tab("super_hero")
        assert tel2["balance_verified"] is False
        assert adapter.balance_ngn == Decimal("40.00")
    finally:
        db.close()
