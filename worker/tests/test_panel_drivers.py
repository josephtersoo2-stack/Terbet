"""Phase 1 tests: 4 reusable panel drivers (5 games), single-tab bcgame, and calibration probe redaction."""

from __future__ import annotations

import asyncio
from decimal import Decimal
import json
import os
from pathlib import Path

import pytest

from terbet_risk_core import (
    BackendCeilings,
    FleetRiskManager,
    ProviderMode,
    ProviderWalletLock,
    RiskConfig,
    TabState,
    WatchdogConfig,
    resolve_effective_config,
)
from worker.browsers import ApostateBrowserPool, ProviderBrowserConfig
from worker.config import ProviderRuntimeConfig, WorkerEnvConfig
from worker.providers.base import ProviderTabSpec, make_json_crash_parser
from worker.providers.bcgame import BcGameAdapter, default_bcgame_tabs
from worker.providers.drivers import (
    CALIBRATE_ON_CONTABO,
    BcGameCrashDriver,
    BestAviatorDriver,
    DriverBetVerificationError,
    DriverCouponDetectedError,
    SuperHeroDriver,
    make_football_aviator_driver,
    make_ilotbet_aviator_driver,
)
from worker.providers.shell import DEFAULT_PROVIDER_SHELLS, ProviderShell
from worker.persistence import BetJournalRepository, OutboxRepository, SqliteDatabase
from worker.supervisor import WorkerSupervisor, _build_provider_tabs
from worker.tools.calibrate_probe import probe_page_readonly, redact_url, summarize_ws_shape


def _cache_dir() -> Path | None:
    raw = os.environ.get("APOSTATE_CACHE_DIR")
    return Path(raw) if raw else None


def _super_hero_html(*, force_auto_bet_on: bool = False, start_ou: bool = True) -> str:
    return f"""<!doctype html><html><body>
      <div id="balance" data-field="balance">₦45,250.50</div>
      <div data-field="currency">NGN</div>
      <button data-tab="classic" class="{'active' if not start_ou else ''}" onclick="this.classList.add('active'); document.querySelector('[data-tab=ou]').classList.remove('active');">Classic</button>
      <button data-tab="ou" class="{'active' if start_ou else ''}">O/U</button>
      <div data-bet-panel="1">
        <input type="checkbox" name="auto_bet" data-toggle="auto-bet" {'checked onclick="return false;"' if force_auto_bet_on else ''} />
        <input type="checkbox" name="auto_cashout" data-toggle="auto-cashout" />
        <input data-field="stake" value="20" />
        <input data-field="auto-cashout" value="2.00x" />
        <button data-action="bet" onclick="window.__p1Clicks=(window.__p1Clicks||0)+1;">Bet</button>
      </div>
      <div data-bet-panel="2">
        <input type="checkbox" name="auto_bet" data-toggle="auto-bet" checked />
        <input type="checkbox" name="auto_cashout" data-toggle="auto-cashout" />
        <input data-field="stake" value="999" />
        <input data-field="auto-cashout" value="9.99x" />
        <button data-action="bet" onclick="window.__p2Clicks=(window.__p2Clicks||0)+1;">Bet</button>
      </div>
    </body></html>"""


def _aviator_panel_html(*, button_text: str = "Bet", coupon_mode: bool = False, stake_val: str = "50.00") -> str:
    btn_label = "Use FreeBet Coupon" if coupon_mode else button_text
    return f"""<!doctype html><html><body>
      <div id="balance" data-field="balance">NGN 120,000.00</div>
      <div data-bet-panel="1">
        <button data-subtab="bet" class="active" onclick="this.classList.add('active'); document.querySelector('[data-subtab=auto]').classList.remove('active');">Bet</button>
        <button data-subtab="auto" onclick="this.classList.add('active'); document.querySelector('[data-subtab=bet]').classList.remove('active'); document.getElementById('ac-wrap-1').style.display='block';">Auto</button>
        <div id="ac-wrap-1" style="display:none;">
          <input type="checkbox" name="auto_bet" data-toggle="auto-bet" />
          <input type="checkbox" name="auto_cashout" data-toggle="auto-cashout" onchange="document.getElementById('mult-1').disabled = !this.checked;" />
          <input id="mult-1" data-field="auto-cashout" value="1.50" disabled />
        </div>
        <input data-field="stake" value="{stake_val}" />
        <button data-action="bet" onclick="window.__p1Clicks=(window.__p1Clicks||0)+1;">{btn_label}</button>
      </div>
      <div data-bet-panel="2">
        <button data-subtab="auto" class="active">Auto</button>
        <input type="checkbox" name="auto_bet" data-toggle="auto-bet" checked />
        <input type="checkbox" name="auto_cashout" data-toggle="auto-cashout" checked />
        <input data-field="stake" value="777" />
        <input data-field="auto-cashout" value="5.00" />
        <button data-action="bet" onclick="window.__p2Clicks=(window.__p2Clicks||0)+1;">Bet</button>
      </div>
      <div data-bet-panel="3">
        <button data-action="bet" onclick="window.__p3Clicks=(window.__p3Clicks||0)+1;">Bet</button>
      </div>
    </body></html>"""


def _bcgame_crash_html(*, currency: str = "NGN", bottom_mode: str = "auto", btn_label: str = "Bet (Next Round)", with_toggle: bool = True) -> str:
    toggle_html = '<input type="checkbox" name="auto_cashout" data-toggle="auto-cashout" />' if with_toggle else ''
    return f"""<!doctype html><html><body>
      <div data-field="currency">{currency}</div>
      <div data-field="balance">₦88,500.75</div>
      <button data-top-mode="classic" class="active">Classic</button>
      <button data-bottom-mode="manual" class="{'active' if bottom_mode == 'manual' else ''}" onclick="this.classList.add('active'); document.querySelector('[data-bottom-mode=auto]').classList.remove('active');">Manual</button>
      <button data-bottom-mode="auto" class="{'active' if bottom_mode == 'auto' else ''}">Auto</button>
      <input data-field="amount" value="50" />
      {toggle_html}
      <input data-field="auto-cashout" value="1.50" />
      <button data-action="bet" onclick="window.__bcClicks=(window.__bcClicks||0)+1;">{btn_label}</button>
      <input type="password" name="secret_pwd" value="SuperSecret123" />
    </body></html>"""


async def _start_fixture_server():
    async def _handle(reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
        try:
            raw = await asyncio.wait_for(reader.readuntil(b"\r\n\r\n"), timeout=5)
        except Exception:
            writer.close()
            return
        path = raw.decode("utf-8", errors="replace").split("\r\n")[0].split(" ")[1].split("?")[0]
        routes = {
            "/super_hero": _super_hero_html(start_ou=True),
            "/super_hero_forced_autobet": _super_hero_html(force_auto_bet_on=True, start_ou=False),
            "/iframe/best_aviator": _aviator_panel_html(stake_val="50"),
            "/iframe/best_aviator_coupon": _aviator_panel_html(coupon_mode=True, stake_val="50"),
            "/iframe/sbe_aviator": _aviator_panel_html(stake_val="50.00"),
            "/host/best_aviator": '<!doctype html><html><body><div data-field="currency">NGN</div><iframe src="/iframe/best_aviator?casinoGameId=2382&gameCode=ilotbet_bestaviator&content=ENC_TOKEN_SECRET"></iframe></body></html>',
            "/host/best_aviator_coupon": '<!doctype html><html><body><div data-field="currency">NGN</div><iframe src="/iframe/best_aviator_coupon?casinoGameId=2382&gameCode=ilotbet_bestaviator&content=ENC_TOKEN_SECRET"></iframe></body></html>',
            "/host/ilotbet_aviator": '<!doctype html><html><body><div data-field="currency">NGN</div><iframe src="/iframe/sbe_aviator?casinoGameId=403&gameCode=sbe_aviator&token=XYZ_SECRET"></iframe></body></html>',
            "/host/football_aviator": '<!doctype html><html><body><div data-field="currency">NGN</div><iframe src="/iframe/sbe_aviator?provider=spribe&game=aviator"></iframe></body></html>',
            "/game/crash": _bcgame_crash_html(currency="NGN", bottom_mode="auto", btn_label="Bet (Next Round)"),
            "/game/crash_usd": _bcgame_crash_html(currency="USD", bottom_mode="manual", btn_label="Bet"),
            "/game/crash_cancel": _bcgame_crash_html(currency="NGN", bottom_mode="manual", btn_label="Cancel"),
            "/game/crash_no_toggle": _bcgame_crash_html(currency="NGN", bottom_mode="manual", btn_label="Bet", with_toggle=False),
        }
        body = routes.get(path, "<h1>404</h1>").encode("utf-8")
        status = "200 OK" if path in routes else "404 Not Found"
        writer.write(
            f"HTTP/1.1 {status}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {len(body)}\r\nConnection: close\r\n\r\n".encode("ascii")
            + body
        )
        await writer.drain()
        writer.close()

    server = await asyncio.start_server(_handle, "127.0.0.1", 0)
    port = int(server.sockets[0].getsockname()[1])
    return server, f"http://127.0.0.1:{port}"


def test_calibration_markers_and_redaction():
    assert SuperHeroDriver().calibration_status == CALIBRATE_ON_CONTABO
    assert BestAviatorDriver().calibration_status == CALIBRATE_ON_CONTABO
    assert BcGameCrashDriver().calibration_status == "VERIFIED_ON_CONTABO_2026_12_30"
    assert make_ilotbet_aviator_driver().calibration_status == "VERIFIED_ON_CONTABO_FOOTBALL_2026_12_30"
    assert make_football_aviator_driver().calibration_status == "VERIFIED_ON_CONTABO_FOOTBALL_2026_12_30"

    redacted = redact_url(
        "https://games.example/launch?casinoGameId=2382&gameCode=ilotbet_bestaviator&content=supersecretpayload&token=abc123"
    )
    assert "supersecretpayload" not in redacted
    assert "abc123" not in redacted
    assert "casinoGameId=2382" in redacted
    assert "REDACTED" in redacted

    ws_shape = summarize_ws_shape(json.dumps({"round_id": "R1", "crash_multiplier": "2.10", "auth_token": "SECRET"}))
    assert ws_shape["kind"] == "json"
    assert ws_shape["shape"]["auth_token"] == "<REDACTED>"
    assert "SECRET" not in json.dumps(ws_shape)


def test_single_tab_bcgame_tab_builder_and_heartbeat(tmp_path: Path):
    tabs_bc = _build_provider_tabs(
        "bcgame",
        "http://127.0.0.1:9999",
        ProviderRuntimeConfig("bcgame", True, ProviderMode.OBSERVE_ONLY, "crash", ""),
    )
    assert len(tabs_bc) == 1
    assert tabs_bc[0].game == "crash"

    tabs_fb = _build_provider_tabs(
        "football",
        "http://127.0.0.1:9999",
        ProviderRuntimeConfig("football", True, ProviderMode.PAPER, "super_hero", "aviator"),
    )
    assert [t.game for t in tabs_fb] == ["super_hero", "aviator"]

    env = WorkerEnvConfig(
        worker_id="w-1tab",
        api_base_url="http://127.0.0.1:9999",
        worker_api_token="tok",
        ably_api_key=None,
        profiles_dir=tmp_path / "profiles",
        db_path=tmp_path / "w.db",
        git_commit="sha",
        proxy_by_provider={"bcgame": None, "football": None, "ilotbet": None},
        headless=True,
        mock_base_url="http://127.0.0.1:9999",
        apostate_cache_dir=None,
    )
    sup = WorkerSupervisor(env)
    try:
        adapter = BcGameAdapter(
            tabs=tabs_bc,
            mode=ProviderMode.OBSERVE_ONLY,
            db=sup.db,
            risk_manager=sup.risk_manager,
            wallet_lock=sup.wallet_lock,
            watchdog=WatchdogConfig(),
        )
        sup.adapters["bcgame"] = adapter
        hb = sup.build_heartbeat_payload()
        assert len(hb["accounts"]) == 1
        assert hb["accounts"][0]["tab1_game"] == "crash"
        assert hb["accounts"][0]["tab2_game"] == ""
        assert hb["accounts"][0]["tab2_ws_age_sec"] is None
    finally:
        sup.db.close()


@pytest.mark.asyncio
async def test_all_five_game_drivers_and_single_tab_pool_with_apostate(tmp_path: Path):
    server, base = await _start_fixture_server()
    pool = ApostateBrowserPool(cache_dir=_cache_dir())
    try:
        # bcgame with game_2="" MUST spawn strictly 1 page!
        managed = await pool.launch_provider(
            ProviderBrowserConfig(
                provider="bcgame",
                user_data_dir=tmp_path / "profiles" / "bcgame",
                game_1="crash",
                game_2="",
                headless=False,
            )
        )
        assert managed.tab_2 is None
        assert list(managed.pages.keys()) == ["crash"]
        assert len(managed.context.pages) == 1

        page = managed.tab_1

        # 1. SuperHeroDriver: switches O/U -> Classic, toggles Auto Cashout ON, keeps Auto Bet OFF, Panel 1 only
        await page.goto(f"{base}/super_hero", wait_until="domcontentloaded")
        sh = SuperHeroDriver()
        assert await sh.read_balance(page) == Decimal("45250.50")
        snap_sh = await sh.prepare_and_verify_bet(page, Decimal("50"), Decimal("1.50"))
        assert snap_sh.auto_bet_off is True and snap_sh.auto_cashout_on is True
        assert snap_sh.stake_ngn == Decimal("50.00")
        assert snap_sh.auto_cashout == Decimal("1.50")
        await sh.click_bet(page)
        assert await page.evaluate("() => window.__p1Clicks || 0", isolated_context=False) == 1
        assert await page.evaluate("() => window.__p2Clicks || 0", isolated_context=False) == 0

        # SuperHero stake limits rejected fail-closed
        with pytest.raises(DriverBetVerificationError):
            await sh.prepare_and_verify_bet(page, Decimal("10"), Decimal("1.50"))

        # SuperHero fails closed if Auto Bet is forced ON
        await page.goto(f"{base}/super_hero_forced_autobet", wait_until="domcontentloaded")
        with pytest.raises(DriverBetVerificationError, match="Auto Bet"):
            await sh.ensure_panel_ready(page)

        # 2. SpribeAviatorDriver on iLotBet (iframe casinoGameId=403) + Football.com
        for url, driver in (
            (f"{base}/host/ilotbet_aviator", make_ilotbet_aviator_driver()),
            (f"{base}/host/football_aviator", make_football_aviator_driver()),
        ):
            await page.goto(url, wait_until="domcontentloaded")
            frame = await driver.open_game(page)
            assert frame is not page
            assert await driver.read_balance(frame) == Decimal("120000.00")
            snap_av = await driver.prepare_and_verify_bet(frame, Decimal("50.00"), Decimal("1.50"))
            assert snap_av.auto_cashout_on is True and snap_av.auto_bet_off is True
            await driver.click_bet(frame)
            assert await frame.evaluate("() => window.__p1Clicks || 0", isolated_context=False) == 1
            assert await frame.evaluate("() => window.__p2Clicks || 0", isolated_context=False) == 0
            assert await frame.evaluate("() => window.__p3Clicks || 0", isolated_context=False) == 0

        # 3. BestAviatorDriver: matches casinoGameId=2382 iframe, integer stake, ignores Panel 2/3
        await page.goto(f"{base}/host/best_aviator", wait_until="domcontentloaded")
        ba = BestAviatorDriver()
        ba_frame = await ba.open_game(page)
        assert ba_frame is not page
        with pytest.raises(DriverBetVerificationError, match="integer"):
            await ba.prepare_and_verify_bet(ba_frame, Decimal("50.50"), Decimal("1.50"))
        snap_ba = await ba.prepare_and_verify_bet(ba_frame, Decimal("50"), Decimal("1.50"))
        assert snap_ba.stake_ngn == Decimal("50")
        await ba.click_bet(ba_frame)
        assert await ba_frame.evaluate("() => window.__p1Clicks || 0", isolated_context=False) == 1
        assert await ba_frame.evaluate("() => window.__p2Clicks || 0", isolated_context=False) == 0

        # BestAviator FreeBet / Coupon Guard: blocks submit & pauses adapter via COUPON_DETECTED
        await page.goto(f"{base}/host/best_aviator_coupon", wait_until="domcontentloaded")
        ba_coupon_frame = await ba.open_game(page)
        with pytest.raises(DriverCouponDetectedError, match="COUPON_DETECTED"):
            await ba.prepare_and_verify_bet(ba_coupon_frame, Decimal("50"), Decimal("1.50"))
        assert await ba_coupon_frame.evaluate("() => window.__p1Clicks || 0", isolated_context=False) == 0

        # Verify BaseProviderAdapter emits COUPON_DETECTED and transitions to PAUSED
        db = SqliteDatabase(tmp_path / "coupon.db")
        try:
            events: list[str] = []

            async def _on_ev(name: str, _data: dict) -> None:
                events.append(name)

            eff = resolve_effective_config(RiskConfig(), BackendCeilings(), config_version=1)
            il_spec = ProviderTabSpec(
                provider="ilotbet",
                game="best_aviator",
                url=f"{base}/host/best_aviator_coupon",
                parser=make_json_crash_parser(expected_provider="ilotbet"),
                driver=ba,
            )
            adapter = BcGameAdapter(
                tabs=[il_spec],
                mode=ProviderMode.LIVE,
                db=db,
                risk_manager=FleetRiskManager(eff),
                wallet_lock=ProviderWalletLock(),
                watchdog=WatchdogConfig(),
                journal=BetJournalRepository(db, outbox=OutboxRepository(db)),
                on_event=_on_ev,
            )
            adapter.attach_pages(page)
            rt = adapter.tabs["best_aviator"]
            assert adapter.wallet_lock.acquire("ilotbet", "best_aviator", "L-COUPON") is True
            rt.active_ladder_id = "L-COUPON"
            rt.fsm.transition(TabState.TRIGGER_READY)
            rt.fsm.transition(TabState.RISK_VALIDATION)
            await adapter._execute_wager(rt, ladder_id="L-COUPON", round_id="RC1", step=1, stake_ngn=Decimal("50"))
            assert rt.fsm.state == TabState.PAUSED
            assert rt.active_ladder_id is None
            assert rt.current_step == 0
            assert "COUPON_DETECTED" in events
            assert await ba_coupon_frame.evaluate("() => window.__p1Clicks || 0", isolated_context=False) == 0
            row = db._conn.execute("SELECT status, total_staked_ngn FROM ladders WHERE ladder_id='L-COUPON'").fetchone()
            assert row["status"] == "CANCELLED"
            assert row["total_staked_ngn"] == "0.00"
            assert adapter.wallet_lock.owner("ilotbet") is None
        finally:
            db.close()

        # 4. BcGameCrashDriver: Classic + Manual, NGN currency, Bet (Next Round), Cancel block, no-toggle support
        bc = BcGameCrashDriver(route_url=f"{base}/game/crash")
        await page.goto(f"{base}/game/crash", wait_until="domcontentloaded")
        shell = ProviderShell(DEFAULT_PROVIDER_SHELLS["bcgame"], profile_dir=tmp_path / "profiles" / "bcgame")
        assert await shell.assert_currency_ngn(page) == "NGN"
        snap_bc = await bc.prepare_and_verify_bet(page, Decimal("50"), Decimal("1.50"))
        assert snap_bc.button_label == "Bet (Next Round)"
        assert snap_bc.auto_bet_off is True and snap_bc.auto_cashout_on is True
        await bc.click_bet(page)
        assert await page.evaluate("() => window.__bcClicks || 0", isolated_context=False) == 1

        # Exact live BC.Game Crash DOM shape (omitted type attr, inputmode='decimal', role='tab', .dialog-title .relative)
        await page.set_content(
            """
            <div class="dialog-title"><div class="relative">NGN 332.79</div></div>
            <button role="tab" aria-selected="true">Classic</button>
            <button role="tab" aria-selected="false">Trenball</button>
            <button role="tab" aria-selected="true">Manual</button>
            <button role="tab" aria-selected="false">Auto</button>
            <div><input inputmode="decimal" value="8" /><div>1/2 2×</div></div>
            <div><input inputmode="decimal" value="100" /><div>×</div></div>
            <button class="button button-brand flex-1" onclick="window.__bcLiveClicks=(window.__bcLiveClicks||0)+1">Bet (Next Round)</button>
            """
        )
        assert await bc.read_balance(page) == Decimal("332.79")
        snap_live = await bc.prepare_and_verify_bet(page, Decimal("10"), Decimal("1.50"))
        assert snap_live.stake_ngn == Decimal("10.00")
        assert snap_live.auto_cashout == Decimal("1.50")
        assert snap_live.auto_cashout_on is True
        assert snap_live.button_label == "Bet (Next Round)"
        await bc.click_bet(page)
        assert await page.evaluate("() => window.__bcLiveClicks || 0", isolated_context=False) == 1

        # Calibration probe redacts password input & frame URL secrets
        await page.goto(f"{base}/game/crash", wait_until="domcontentloaded")
        probe = await probe_page_readonly(page, duration_sec=0.0)
        dumped = json.dumps(probe)
        assert "SuperSecret123" not in dumped
        assert "<REDACTED>" in dumped

        # Wrong currency USD fails closed
        await page.goto(f"{base}/game/crash_usd", wait_until="domcontentloaded")
        with pytest.raises(DriverBetVerificationError, match="NGN"):
            await bc.prepare_and_verify_bet(page, Decimal("50"), Decimal("1.50"))

        # Cancel phase fails closed
        await page.goto(f"{base}/game/crash_cancel", wait_until="domcontentloaded")
        with pytest.raises(DriverBetVerificationError, match="CANCEL"):
            await bc.prepare_and_verify_bet(page, Decimal("50"), Decimal("1.50"))

        # No optional desktop toggle switch still works cleanly
        await page.goto(f"{base}/game/crash_no_toggle", wait_until="domcontentloaded")
        snap_nt = await bc.prepare_and_verify_bet(page, Decimal("50"), Decimal("1.50"))
        assert snap_nt.auto_cashout_on is True

        # Exact live Football.com Super Hero Vue 3 keypad DOM (One-Tap modal, vue-js-switch, m-keyboard-pad)
        await page.set_content(
            """<!doctype html><html><body>
            <div class="game-header"><div class="balance">2,524.00</div></div>
            <div class="modal show" role="dialog">
              Turn on One-Tap Bet for a better experience?
              <button class="btn btn-secondary" onclick="this.closest('.modal').classList.remove('show'); this.closest('.modal').style.display='none'; window.__dismissedNo=true;">No</button>
              <button class="btn btn-primary" onclick="window.__clickedYes=true;">Yes</button>
            </div>
            <ul class="nav nav-tabs">
              <li><button role="tab" class="nav-link active" aria-selected="true">Classic</button></li>
              <li><button role="tab" class="nav-link" aria-selected="false">O/U</button></li>
              <li><button role="tab" class="nav-link" aria-selected="false">Range</button></li>
            </ul>
            <div class="board is-revamped text-center">
              <label class="vue-js-switch is-revamped" role="checkbox" data-testid="sporty-hero-auto-bet-btn">
                <input type="checkbox" class="v-switch-input" />
              </label>
              <div class="row auto-cashout-column" data-testid="sporty-hero-auto-cashout-btn">
                <label class="vue-js-switch is-revamped" role="checkbox" onclick="this.classList.toggle('toggled'); const i=this.querySelector('input'); i.checked=this.classList.contains('toggled'); document.getElementById('sh-ac-amt').style.display=i.checked?'block':'none';">
                  <input type="checkbox" class="v-switch-input" />
                </label>
                <div id="sh-ac-amt" style="display:none;" data-testid="sporty-hero-auto-cashout-amount" onclick="window.__openKb('ac')">5 x</div>
              </div>
              <span class="bet-amount-field-input" onclick="window.__openKb('stake')">100.00</span>
              <button type="button" data-testid="sporty-hero-place-bet-btn" onclick="window.__shP1Clicks=(window.__shP1Clicks||0)+1;">
                <span class="bet-text">BET</span><span class="bet-currency">NGN</span><span id="sh-btn-amt" class="bet-amount">100.00</span>
              </button>
            </div>
            <div class="board is-revamped text-center">
              <button type="button" data-testid="sporty-hero-place-bet-btn" onclick="window.__shP2Clicks=(window.__shP2Clicks||0)+1;">BET NGN 500.00</button>
            </div>
            <div id="sh-kb" style="display:none;" data-testid="sporty-hero-keyboard-container">
              <span class="m-keyboard-key" data-key="0" onclick="window.__key('0')">0</span>
              <span class="m-keyboard-key" data-key="1" onclick="window.__key('1')">1</span>
              <span class="m-keyboard-key" data-key="2" onclick="window.__key('2')">2</span>
              <span class="m-keyboard-key" data-key="5" onclick="window.__key('5')">5</span>
              <span class="m-keyboard-key" data-key="." onclick="window.__key('.')">.</span>
              <span class="m-keyboard-key" data-key="clear" data-testid="sg-keyboard-clear-btn" onclick="window.__buf=''">Clear</span>
              <div class="right" data-key="done" data-testid="sg-keyboard-done-btn" onclick="window.__done()">Done</div>
            </div>
            <script>
              window.__target=''; window.__buf='';
              window.__openKb=(t)=>{ window.__target=t; window.__buf=''; document.getElementById('sh-kb').style.display='block'; };
              window.__key=(k)=>{ window.__buf+=k; };
              window.__done=()=>{
                document.getElementById('sh-kb').style.display='none';
                if(window.__target==='stake'){
                  const v=Number(window.__buf||'0').toFixed(2);
                  document.querySelector('.bet-amount-field-input').textContent=v;
                  if(!window.__freezeBtnAmt) document.getElementById('sh-btn-amt').textContent=v;
                } else {
                  document.getElementById('sh-ac-amt').textContent=(Number(window.__buf||'0'))+' x';
                }
              };
            </script>
            </body></html>"""
        )
        assert await sh.open_game(page) is page
        assert await sh.read_balance(page) == Decimal("2524.00")
        snap_sh_live = await sh.prepare_and_verify_bet(page, Decimal("20"), Decimal("1.50"))
        assert await page.evaluate("() => window.__dismissedNo === true && !window.__clickedYes", isolated_context=False)
        assert snap_sh_live.stake_ngn == Decimal("20.00")
        assert snap_sh_live.auto_cashout == Decimal("1.50")
        assert snap_sh_live.auto_bet_off is True and snap_sh_live.auto_cashout_on is True
        assert "20.00" in snap_sh_live.button_label
        await sh.click_bet(page)
        assert await page.evaluate("() => (window.__shP1Clicks || 0) === 1 && (window.__shP2Clicks || 0) === 0", isolated_context=False)

        # Second prepare with already-matching stake/cashout skips reopening the keypad completely
        await page.evaluate("() => { window.__kbReopened = false; const _orig = window.__openKb; window.__openKb = (t) => { window.__kbReopened = true; return _orig(t); }; }", isolated_context=False)
        snap_sh_fast = await sh.prepare_and_verify_bet(page, Decimal("20"), Decimal("1.50"))
        assert snap_sh_fast.stake_ngn == Decimal("20.00") and snap_sh_fast.auto_cashout == Decimal("1.50")
        assert await page.evaluate("() => window.__kbReopened === false", isolated_context=False)

        # Button amount mismatch fails closed before click
        await page.evaluate("() => { window.__freezeBtnAmt = true; document.getElementById('sh-btn-amt').textContent = '100.00'; }", isolated_context=False)
        with pytest.raises(DriverBetVerificationError, match="button amount mismatch"):
            await sh.prepare_and_verify_bet(page, Decimal("20"), Decimal("1.50"))
    finally:
        await pool.close_all()
        server.close()
        await server.wait_closed()
