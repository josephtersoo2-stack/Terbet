"""Regression tests for multi-step ladder progression, live exposure reservation, and settlement races."""

from __future__ import annotations

import asyncio
from decimal import Decimal
from pathlib import Path

import pytest

from terbet_risk_core import (
    BackendCeilings,
    ColdWavePolicy,
    FleetRiskManager,
    ProviderMode,
    RiskConfig,
    TabState,
    WatchdogConfig,
    resolve_effective_config,
)
from worker.browsers.ws_sniffer import DecodedRoundEvent
from worker.config import WorkerEnvConfig
from worker.providers.bcgame import BcGameAdapter, default_bcgame_tabs
from worker.providers.football import FootballAdapter, default_football_tabs
from worker.providers.ilotbet import IlotBetAdapter, default_ilotbet_tabs
from worker.supervisor import WorkerSupervisor


def _make_supervisor(tmp_path: Path) -> WorkerSupervisor:
    env = WorkerEnvConfig(
        worker_id="test-worker-01",
        api_base_url="http://127.0.0.1:9999",
        worker_api_token="test-token",
        ably_api_key=None,
        profiles_dir=tmp_path / "profiles",
        db_path=tmp_path / "worker.db",
        git_commit="testsha",
        proxy_by_provider={"bcgame": None, "football": None, "ilotbet": None},
        headless=True,
        mock_base_url="http://127.0.0.1:9998",
        apostate_cache_dir=None,
    )
    sup = WorkerSupervisor(env)
    sup.boot_state = sup.reconciler.run_boot_gate()
    sup.config_verified = True
    eff = resolve_effective_config(RiskConfig(), BackendCeilings(), config_version=1)
    sup.risk_manager = FleetRiskManager(eff)
    return sup


def _attach_adapters(
    sup: WorkerSupervisor,
    *,
    mode: ProviderMode = ProviderMode.PAPER,
    on_event=None,
    cold_wave: ColdWavePolicy | None = None,
) -> tuple[BcGameAdapter, FootballAdapter, IlotBetAdapter]:
    cw = cold_wave or ColdWavePolicy(enabled=False)
    wd = WatchdogConfig()
    bc = BcGameAdapter(
        tabs=default_bcgame_tabs(
            crash_url="http://127.0.0.1:9998/games/bcgame/crash",
            game2_url="http://127.0.0.1:9998/games/bcgame/game_2",
        ),
        mode=mode,
        db=sup.db,
        risk_manager=sup.risk_manager,
        wallet_lock=sup.wallet_lock,
        watchdog=wd,
        cold_wave_policy=cw,
        journal=sup.journal,
        outbox=sup.outbox,
        risk_snapshot_builder=sup._build_risk_snapshot,
        on_event=on_event,
    )
    fb = FootballAdapter(
        tabs=default_football_tabs(
            super_hero_url="http://127.0.0.1:9998/games/football/super_hero",
            game2_url="http://127.0.0.1:9998/games/football/game_2",
        ),
        mode=mode,
        db=sup.db,
        risk_manager=sup.risk_manager,
        wallet_lock=sup.wallet_lock,
        watchdog=wd,
        cold_wave_policy=cw,
        journal=sup.journal,
        outbox=sup.outbox,
        risk_snapshot_builder=sup._build_risk_snapshot,
        on_event=on_event,
    )
    il = IlotBetAdapter(
        tabs=default_ilotbet_tabs(
            aviator_url="http://127.0.0.1:9998/games/ilotbet/best_aviator",
            game2_url="http://127.0.0.1:9998/games/ilotbet/game_2",
        ),
        mode=mode,
        db=sup.db,
        risk_manager=sup.risk_manager,
        wallet_lock=sup.wallet_lock,
        watchdog=wd,
        cold_wave_policy=cw,
        journal=sup.journal,
        outbox=sup.outbox,
        risk_snapshot_builder=sup._build_risk_snapshot,
        on_event=on_event,
    )
    for adapter in (bc, fb, il):
        for rt in adapter.tabs.values():
            rt.fsm.transition(TabState.CONNECTING)
            rt.fsm.transition(TabState.OBSERVING)
        sup.adapters[adapter.provider_id] = adapter
    return bc, fb, il


@pytest.mark.asyncio
async def test_multistep_progression_step1_loss_step2_loss_step3_win(tmp_path: Path) -> None:
    sup = _make_supervisor(tmp_path)
    try:
        events: list[tuple[str, dict]] = []

        async def _on_event(name: str, data: dict) -> None:
            events.append((name, dict(data)))

        bc, _, _ = _attach_adapters(sup, on_event=_on_event)
        rt = bc.tabs["crash"]

        # Trigger: 2 consecutive < 1.50x rounds targeting r3
        await bc.handle_round_event("crash", DecodedRoundEvent(round_id="r1", crash_multiplier=Decimal("1.20"), phase="SETTLED"))
        await bc.handle_round_event(
            "crash",
            DecodedRoundEvent(round_id="r2", crash_multiplier=Decimal("1.30"), phase="SETTLED", next_round_id="r3"),
        )
        assert rt.fsm.state == TabState.TRIGGER_READY

        # Step 1 (50.00) -> LOSS
        await bc.handle_betting_window("crash", "r3")
        assert rt.active_bet is not None
        ladder_id = rt.active_ladder_id
        assert ladder_id is not None
        assert rt.active_bet.stake_ngn == Decimal("50.00")
        assert rt.current_step == 1

        # While Step 1 is active, normal OPEN ladder must NOT set has_reconciliation_required
        snap_step1 = sup._build_risk_snapshot("bcgame")
        bc_snap = next(p for p in snap_step1.providers if p.provider_id == "bcgame")
        assert bc_snap.has_reconciliation_required is False
        assert bc_snap.unresolved_journal_count == 0
        assert len(snap_step1.active_ladders) == 1
        assert snap_step1.active_ladders[0].ladder_id == ladder_id
        assert snap_step1.active_ladders[0].active_unsettled_stake_ngn == Decimal("50.00")

        await bc.handle_round_event("crash", DecodedRoundEvent(round_id="r3", crash_multiplier=Decimal("1.10"), phase="SETTLED"))
        assert rt.active_bet is None
        assert rt.active_ladder_id == ladder_id
        assert rt.fsm.state == TabState.IN_LADDER
        assert bc.daily_pnl_ngn == Decimal("-50.00")

        # After Step 1 Loss, has_reconciliation_required must STILL be False and resume blockers clear
        snap_after_s1 = sup._build_risk_snapshot("bcgame")
        bc_snap_after = next(p for p in snap_after_s1.providers if p.provider_id == "bcgame")
        assert bc_snap_after.has_reconciliation_required is False
        assert sup.reconciler.build_resume_blockers("bcgame")["has_unresolved_reconciliation"] is False

        # Step 2 (150.00) -> LOSS
        await bc.handle_betting_window("crash", "r4")
        assert rt.active_bet is not None
        assert rt.active_ladder_id == ladder_id
        assert rt.active_bet.step == 2
        assert rt.active_bet.stake_ngn == Decimal("150.00")
        assert rt.ladder_total_staked_ngn == Decimal("200.00")

        await bc.handle_round_event("crash", DecodedRoundEvent(round_id="r4", crash_multiplier=Decimal("1.25"), phase="SETTLED"))
        assert rt.active_bet is None
        assert rt.active_ladder_id == ladder_id
        assert rt.fsm.state == TabState.IN_LADDER
        assert bc.daily_pnl_ngn == Decimal("-200.00")

        # Step 3 (450.00) -> WIN at 1.50x => payout 675.00, step PnL +225.00, cumulative net +25.00
        await bc.handle_betting_window("crash", "r5")
        assert rt.active_bet is not None
        assert rt.active_ladder_id == ladder_id
        assert rt.active_bet.step == 3
        assert rt.active_bet.stake_ngn == Decimal("450.00")
        assert rt.ladder_total_staked_ngn == Decimal("650.00")

        await bc.handle_round_event("crash", DecodedRoundEvent(round_id="r5", crash_multiplier=Decimal("2.40"), phase="SETTLED"))
        assert rt.active_bet is None
        assert rt.active_ladder_id is None
        assert rt.current_step == 0
        assert rt.ladder_total_staked_ngn == Decimal("0.00")
        assert rt.fsm.state == TabState.OBSERVING
        assert bc.daily_pnl_ngn == Decimal("25.00")
        assert bc.balance_ngn == Decimal("50025.00")
        assert sup.wallet_lock.owner("bcgame") is None

        # Verify SQLite persistence matches exact 3 settled bets and 1 closed ladder
        ladder_row = sup.db.connection.execute(
            "SELECT status, current_step, total_staked_ngn, realized_pnl_ngn FROM ladders WHERE ladder_id = ?",
            (ladder_id,),
        ).fetchone()
        assert tuple(ladder_row) == ("CLOSED", 3, "650.00", "25.00")
        bet_stakes = [
            r[0]
            for r in sup.db.connection.execute(
                "SELECT stake_ngn FROM in_flight_bet_journal WHERE ladder_id = ? ORDER BY step ASC",
                (ladder_id,),
            ).fetchall()
        ]
        assert bet_stakes == ["50.00", "150.00", "450.00"]
        assert [name for name, _ in events if name in ("WIN", "LOSS")] == ["LOSS", "LOSS", "WIN"]
    finally:
        sup.db.close()


@pytest.mark.asyncio
async def test_live_dynamic_exposure_reservation_blocks_third_ladder(tmp_path: Path) -> None:
    sup = _make_supervisor(tmp_path)
    try:
        bc, fb, il = _attach_adapters(sup)

        # Open Ladder 1 on bcgame (reserves 18,200)
        await bc.handle_round_event("crash", DecodedRoundEvent(round_id="b1", crash_multiplier=Decimal("1.10"), phase="SETTLED"))
        await bc.handle_round_event("crash", DecodedRoundEvent(round_id="b2", crash_multiplier=Decimal("1.20"), phase="SETTLED", next_round_id="b3"))
        await bc.handle_betting_window("crash", "b3")
        assert bc.tabs["crash"].active_ladder_id is not None

        # Open Ladder 2 on football (reserves 18,200 => total 36,400 / 37,000)
        await fb.handle_round_event("super_hero", DecodedRoundEvent(round_id="f1", crash_multiplier=Decimal("1.15"), phase="SETTLED"))
        await fb.handle_round_event("super_hero", DecodedRoundEvent(round_id="f2", crash_multiplier=Decimal("1.22"), phase="SETTLED", next_round_id="f3"))
        await fb.handle_betting_window("super_hero", "f3")
        assert fb.tabs["super_hero"].active_ladder_id is not None

        # Verify _build_risk_snapshot exposes both active ladders accurately
        snap = sup._build_risk_snapshot("ilotbet")
        assert len(snap.active_ladders) == 2
        assert {l.provider_id for l in snap.active_ladders} == {"bcgame", "football"}
        budget = sup.risk_manager.compute_budget(snap)
        assert budget.active_unsettled_stakes_ngn == Decimal("100.00")
        assert budget.reserved_remaining_exposure_ngn == Decimal("36300.00")
        assert budget.available_budget_ngn == Decimal("600.00")

        # 3rd provider (ilotbet) tries to open Ladder 3 -> MUST be blocked (needs 18,200 > 600)
        await il.handle_round_event("best_aviator", DecodedRoundEvent(round_id="i1", crash_multiplier=Decimal("1.05"), phase="SETTLED"))
        await il.handle_round_event("best_aviator", DecodedRoundEvent(round_id="i2", crash_multiplier=Decimal("1.30"), phase="SETTLED", next_round_id="i3"))
        await il.handle_betting_window("best_aviator", "i3")
        assert il.tabs["best_aviator"].active_bet is None
        assert il.tabs["best_aviator"].active_ladder_id is None
        assert il.tabs["best_aviator"].fsm.state != TabState.RECONCILIATION_REQUIRED
    finally:
        sup.db.close()


@pytest.mark.asyncio
async def test_settlement_vs_betting_open_race_zero_errors(tmp_path: Path) -> None:
    sup = _make_supervisor(tmp_path)
    try:
        loss_callback_entered = asyncio.Event()
        release_loss_callback = asyncio.Event()

        async def _slow_on_event(name: str, _data: dict) -> None:
            if name == "LOSS":
                loss_callback_entered.set()
                await release_loss_callback.wait()

        bc, _, _ = _attach_adapters(sup, on_event=_slow_on_event)
        rt = bc.tabs["crash"]

        # Qualify and enter Step 1
        await bc.handle_round_event("crash", DecodedRoundEvent(round_id="r1", crash_multiplier=Decimal("1.10"), phase="SETTLED"))
        await bc.handle_round_event("crash", DecodedRoundEvent(round_id="r2", crash_multiplier=Decimal("1.20"), phase="SETTLED", next_round_id="r3"))
        await bc.handle_betting_window("crash", "r3")
        assert rt.active_bet is not None
        ladder_id = rt.active_ladder_id

        # Start settling r3 as LOSS while suspending inside on_event("LOSS")
        settle_task = asyncio.create_task(
            bc.handle_round_event("crash", DecodedRoundEvent(round_id="r3", crash_multiplier=Decimal("1.05"), phase="SETTLED"))
        )
        await asyncio.wait_for(loss_callback_entered.wait(), timeout=2.0)

        # Even while on_event("LOSS") is suspended, Step 1 state MUST already be finalized
        assert rt.active_bet is None
        assert rt.active_ladder_id == ladder_id
        assert rt.fsm.state == TabState.IN_LADDER

        # Fire next round BETTING_OPEN immediately while on_event("LOSS") is still suspended
        await bc.handle_betting_window("crash", "r4")
        release_loss_callback.set()
        await asyncio.wait_for(settle_task, timeout=2.0)

        # Zero StateTransitionError, zero RECONCILIATION_REQUIRED, clean Step 2 continuation
        assert rt.active_bet is not None
        assert rt.active_ladder_id == ladder_id
        assert rt.active_bet.step == 2
        assert rt.active_bet.stake_ngn == Decimal("150.00")
        assert rt.fsm.state == TabState.IN_LADDER
        assert bc.provider_halted_state is None
    finally:
        sup.db.close()


@pytest.mark.asyncio
async def test_boot_lock_remains_enforced_until_explicitly_reconciled(tmp_path: Path) -> None:
    sup = _make_supervisor(tmp_path)
    try:
        # Seed a stale OPEN ladder before re-running the boot gate (simulating crash recovery)
        sup.db.upsert_ladder(
            ladder_id="bcgame-crash-crashed",
            provider="bcgame",
            game="crash",
            current_step=2,
            total_staked_ngn=Decimal("200.00"),
            status="OPEN",
        )
        gate = sup.reconciler.run_boot_gate()
        assert "bcgame" in gate.locked_providers

        bc, _, _ = _attach_adapters(sup)
        snap = sup._build_risk_snapshot("bcgame")
        bc_snap = next(p for p in snap.providers if p.provider_id == "bcgame")
        assert bc_snap.has_reconciliation_required is True
        assert bc_snap.unresolved_journal_count >= 1
        assert bc.tabs["crash"].fsm.state != TabState.RECONCILIATION_REQUIRED  # adapter not halted by helper alone

        # Clearing boot lock alone isn't enough if reconciliation_log row is still unresolved
        sup.reconciler.clear_boot_lock("bcgame")
        assert sup._build_risk_snapshot("bcgame").providers[0].has_reconciliation_required is True

        # Marking reconciliation_log resolved clears the runtime lock completely
        sup.db.connection.execute("UPDATE reconciliation_log SET resolved = 1 WHERE provider = 'bcgame'")
        sup.db.connection.commit()
        assert sup._build_risk_snapshot("bcgame").providers[0].has_reconciliation_required is False
    finally:
        sup.db.close()


@pytest.mark.asyncio
async def test_step3_cold_wave_pause_blocks_subsequent_windows_and_resumes_cleanly(tmp_path: Path) -> None:
    from terbet_risk_core import ResumeContext, StateTransitionError

    sup = _make_supervisor(tmp_path)
    try:
        cw = ColdWavePolicy(
            enabled=True,
            trigger_step=3,
            observation_window=4,
            cold_threshold=Decimal("1.50"),
            min_cold_count=3,
            pause_duration_sec=120,
            discard_triggers_on_resume=True,
            require_manual_resume=False,
        )
        bc, _, _ = _attach_adapters(sup, cold_wave=cw)
        rt = bc.tabs["crash"]

        # Trigger -> Step 1 LOSS (50.00) -> Step 2 LOSS (150.00) -> 4 consecutive <1.50x rounds in history
        await bc.handle_round_event("crash", DecodedRoundEvent(round_id="c1", crash_multiplier=Decimal("1.10"), phase="SETTLED"))
        await bc.handle_round_event("crash", DecodedRoundEvent(round_id="c2", crash_multiplier=Decimal("1.20"), phase="SETTLED", next_round_id="c3"))
        await bc.handle_betting_window("crash", "c3")
        ladder_id = rt.active_ladder_id
        assert ladder_id is not None
        await bc.handle_round_event("crash", DecodedRoundEvent(round_id="c3", crash_multiplier=Decimal("1.08"), phase="SETTLED"))

        await bc.handle_betting_window("crash", "c4")
        assert rt.active_bet is not None and rt.active_bet.step == 2
        await bc.handle_round_event("crash", DecodedRoundEvent(round_id="c4", crash_multiplier=Decimal("1.15"), phase="SETTLED"))
        assert rt.fsm.state == TabState.IN_LADDER
        assert rt.current_step == 2

        # Step 3 window hits Cold-Wave -> transitions cleanly to PAUSED
        await bc.handle_betting_window("crash", "c5")
        assert rt.fsm.state == TabState.PAUSED
        assert rt.active_bet is None

        # Fire multiple subsequent betting windows while PAUSED (must NOT raise or insert PREPARED rows)
        for rid in ("c6", "c7", "c8", "c9"):
            await bc.handle_betting_window("crash", rid)
            assert rt.fsm.state == TabState.PAUSED
            assert rt.active_bet is None

        prepared_rows = sup.db.connection.execute(
            "SELECT COUNT(*) FROM in_flight_bet_journal WHERE status = 'PREPARED'"
        ).fetchone()[0]
        assert prepared_rows == 0
        total_bets_while_paused = sup.db.connection.execute(
            "SELECT COUNT(*) FROM in_flight_bet_journal WHERE ladder_id = ?",
            (ladder_id,),
        ).fetchone()[0]
        assert total_bets_while_paused == 2

        # Halted states other than PAUSED also return cleanly without calling _execute_wager
        rt.fsm.transition(TabState.SLICE_LOCKED)
        await bc.handle_betting_window("crash", "c10")
        assert rt.fsm.state == TabState.SLICE_LOCKED
        assert rt.active_bet is None

        # Verify calling _execute_wager directly from an illegal state fails BEFORE creating PREPARED rows
        rt.fsm.transition(TabState.PAUSED)
        with pytest.raises(StateTransitionError):
            await bc._execute_wager(rt, ladder_id=ladder_id, round_id="c11", step=3, stake_ngn=Decimal("450.00"))
        assert (
            sup.db.connection.execute(
                "SELECT COUNT(*) FROM in_flight_bet_journal WHERE status = 'PREPARED'"
            ).fetchone()[0]
            == 0
        )

        # Resume cleanly after cold-wave clears (PAUSED -> RECONCILING -> IN_LADDER) and finish Step 3 WIN
        bc.cold_wave_policy = ColdWavePolicy(enabled=False)
        rt.fsm.transition(TabState.RECONCILING)
        rt.fsm.transition(TabState.IN_LADDER, context=ResumeContext(reconciliation_succeeded=True))
        await bc.handle_betting_window("crash", "c12")
        assert rt.active_bet is not None
        assert rt.active_bet.step == 3
        assert rt.active_bet.stake_ngn == Decimal("450.00")

        await bc.handle_round_event("crash", DecodedRoundEvent(round_id="c12", crash_multiplier=Decimal("2.50"), phase="SETTLED"))
        assert rt.active_bet is None
        assert rt.active_ladder_id is None
        assert rt.fsm.state == TabState.OBSERVING
        assert bc.daily_pnl_ngn == Decimal("25.00")
    finally:
        sup.db.close()


@pytest.mark.asyncio
async def test_execute_wager_restores_prev_state_on_pre_submit_error(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    sup = _make_supervisor(tmp_path)
    try:
        bc, _, _ = _attach_adapters(sup)
        rt = bc.tabs["crash"]
        rt.fsm.transition(TabState.TRIGGER_READY)
        rt.fsm.transition(TabState.RISK_VALIDATION)

        def _boom(**_kwargs):
            raise RuntimeError("sqlite busy before SUBMITTING")

        monkeypatch.setattr(sup.journal, "prepare", _boom)
        with pytest.raises(RuntimeError, match="sqlite busy before SUBMITTING"):
            await bc._execute_wager(rt, ladder_id="bcgame-crash-err", round_id="e1", step=1, stake_ngn=Decimal("50.00"))

        assert rt.fsm.state == TabState.RISK_VALIDATION
        assert (
            sup.db.connection.execute("SELECT COUNT(*) FROM in_flight_bet_journal").fetchone()[0] == 0
        )
    finally:
        sup.db.close()


@pytest.mark.asyncio
async def test_separate_entry_trigger_and_auto_cashout_odds(tmp_path: Path) -> None:
    sup = _make_supervisor(tmp_path)
    try:
        custom_eff = resolve_effective_config(
            RiskConfig(
                base_stake=Decimal("50.00"),
                trigger_threshold_multiplier=Decimal("2.00"),
                auto_cashout_multiplier=Decimal("1.50"),
                trigger_consecutive_rounds=2,
            ),
            BackendCeilings(),
            config_version=2,
        )
        sup.risk_manager.update_config(custom_eff)
        bc, _, _ = _attach_adapters(sup)
        rt = bc.tabs["crash"]

        # 1.80 and 1.70 are BOTH < 2.00 (entry trigger), even though > 1.50 (auto cashout)
        await bc.handle_round_event("crash", DecodedRoundEvent(round_id="s1", crash_multiplier=Decimal("1.80"), phase="SETTLED"))
        await bc.handle_round_event("crash", DecodedRoundEvent(round_id="s2", crash_multiplier=Decimal("1.70"), phase="SETTLED", next_round_id="s3"))
        assert rt.fsm.state == TabState.TRIGGER_READY

        await bc.handle_betting_window("crash", "s3")
        assert rt.active_bet is not None
        assert rt.active_bet.target_odds == Decimal("1.50")

        # Round crashes at 1.65 (>= 1.50 auto cashout, < 2.00 entry trigger) => MUST WIN at 1.50x (+25.00)!
        await bc.handle_round_event("crash", DecodedRoundEvent(round_id="s3", crash_multiplier=Decimal("1.65"), phase="SETTLED", next_round_id="s4"))
        assert rt.active_bet is None
        assert bc.daily_pnl_ngn == Decimal("25.00")
        assert bc.balance_ngn == Decimal("50025.00")

        # s2 (1.70) + s3 (1.65) are both < 2.00, so a second ladder fires on s4 and wins +25.00
        await bc.handle_betting_window("crash", "s4")
        await bc.handle_round_event("crash", DecodedRoundEvent(round_id="s4", crash_multiplier=Decimal("3.00"), phase="SETTLED"))
        assert bc.daily_pnl_ngn == Decimal("50.00")
        assert bc.balance_ngn == Decimal("50050.00")
        pnls = [
            r[0]
            for r in sup.db.connection.execute(
                "SELECT realized_pnl_ngn FROM ladders WHERE status='CLOSED' ORDER BY opened_at ASC"
            ).fetchall()
        ]
        assert pnls == ["25.00", "25.00"]
    finally:
        sup.db.close()


@pytest.mark.asyncio
async def test_live_bet_click_uses_randomized_1_to_2s_delay(tmp_path: Path, monkeypatch: pytest.MonkeyPatch) -> None:
    from types import SimpleNamespace
    import worker.providers.base as base_mod

    sup = _make_supervisor(tmp_path)
    try:
        bc, _, _ = _attach_adapters(sup)
        assert bc.min_bet_click_delay_sec == 1.0
        assert bc.max_bet_click_delay_sec == 2.0

        seen_ranges: list[tuple[float, float]] = []
        seen_sleeps: list[float] = []
        clicked = 0

        async def _fake_sleep(sec: float) -> None:
            seen_sleeps.append(sec)

        def _fake_uniform(a: float, b: float) -> float:
            seen_ranges.append((a, b))
            return 1.63

        class _FakeDriver:
            async def open_game(self, page):
                return page

            async def prepare_and_verify_bet(self, frame_or_page, stake, auto_cashout):
                return SimpleNamespace(
                    stake_ngn=stake,
                    auto_cashout=auto_cashout,
                    button_label=f"BETNGN{stake}",
                )

            async def click_bet(self, frame_or_page):
                nonlocal clicked
                clicked += 1

            async def read_balance(self, frame_or_page):
                return Decimal("2504.00")

        monkeypatch.setattr(base_mod.random, "uniform", _fake_uniform)
        monkeypatch.setattr(base_mod.asyncio, "sleep", _fake_sleep)

        spec = base_mod.ProviderTabSpec(
            provider="bcgame",
            game="crash",
            url="http://127.0.0.1:1/crash",
            parser=bc.tabs["crash"].spec.parser,
            driver=_FakeDriver(),
        )
        await bc._submit_live_bet_dom(object(), spec, Decimal("20.00"))
        assert clicked == 1
        assert seen_ranges == [(1.0, 2.0)]
        assert len(seen_sleeps) >= 1
        assert 1.0 <= seen_sleeps[0] <= 1.63
    finally:
        sup.db.close()
