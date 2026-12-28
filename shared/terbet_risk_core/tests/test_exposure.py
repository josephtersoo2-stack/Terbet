from datetime import date
from decimal import Decimal

from terbet_risk_core import (
    ActiveLadderSnapshot,
    BackendCeilings,
    FleetRiskManager,
    FleetRiskSnapshot,
    ProviderMode,
    ProviderRiskSnapshot,
    RiskConfig,
    TabState,
    resolve_effective_config,
)


def _base_providers(**pnl_overrides: str) -> tuple[ProviderRiskSnapshot, ...]:
    names = ("bcgame", "football", "ilotbet")
    return tuple(
        ProviderRiskSnapshot(
            provider_id=name,
            settled_daily_pnl_ngn=Decimal(pnl_overrides.get(name, "0.00")),
            mode=ProviderMode.PAPER,
        )
        for name in names
    )


def test_dynamic_exposure_reservation_blocks_third_ladder_under_37000():
    eff = resolve_effective_config(RiskConfig(), BackendCeilings(), config_version=1)
    mgr = FleetRiskManager(eff)

    # Two active ladders at Step 1 (50 staked & unsettled each -> 18150 reserved each => 36400 total)
    snapshot = FleetRiskSnapshot(
        trading_day=date(2026, 12, 28),
        providers=_base_providers(),
        active_ladders=(
            ActiveLadderSnapshot("bcgame", "crash", 1, Decimal("50.00"), Decimal("50.00"), "L1"),
            ActiveLadderSnapshot("football", "super_hero", 1, Decimal("50.00"), Decimal("50.00"), "L2"),
        ),
    )
    budget = mgr.compute_budget(snapshot)
    assert budget.active_unsettled_stakes_ngn == Decimal("100.00")
    assert budget.reserved_remaining_exposure_ngn == Decimal("36300.00")
    assert budget.available_budget_ngn == Decimal("600.00")

    decision = mgr.authorize_entry(
        provider_id="ilotbet",
        game_id="best_aviator",
        target_step=1,
        snapshot=snapshot,
    )
    assert decision.allowed is False
    assert "Dynamic exposure reservation denied" in decision.reason
    assert decision.candidate_remaining_reserve_ngn == Decimal("18200.00")
    assert decision.available_budget_ngn == Decimal("600.00")

    # Dynamically raise fleet_daily_stop_loss to 55000 -> 3rd ladder is now allowed
    raised = resolve_effective_config(
        RiskConfig.from_dict({"fleet_daily_stop_loss": "55000.00"}),
        BackendCeilings.from_dict({"max_fleet_daily_stop_loss": "55000.00"}),
        config_version=2,
    )
    mgr.update_config(raised)
    decision_allowed = mgr.authorize_entry(
        provider_id="ilotbet",
        game_id="best_aviator",
        target_step=1,
        snapshot=snapshot,
    )
    assert decision_allowed.allowed is True
    assert decision_allowed.candidate_stake_ngn == Decimal("50.00")


def test_dynamic_exposure_reservation_blocks_second_ladder_when_stop_loss_lowered():
    eff = resolve_effective_config(
        RiskConfig.from_dict({"fleet_daily_stop_loss": "20000.00"}),
        BackendCeilings.from_dict({"max_fleet_daily_stop_loss": "20000.00"}),
        config_version=3,
    )
    mgr = FleetRiskManager(eff)
    snapshot = FleetRiskSnapshot(
        trading_day=date(2026, 12, 28),
        providers=_base_providers(),
        active_ladders=(
            ActiveLadderSnapshot("bcgame", "crash", 1, Decimal("0.00"), Decimal("0.00"), "L1"),
        ),
    )
    decision = mgr.authorize_entry(
        provider_id="football",
        game_id="super_hero",
        target_step=1,
        snapshot=snapshot,
    )
    assert decision.allowed is False
    assert decision.available_budget_ngn == Decimal("1800.00")


def test_fleet_profit_lock_overrides_provider_slice_locks():
    eff = resolve_effective_config(RiskConfig(), BackendCeilings(), config_version=1)
    mgr = FleetRiskManager(eff)

    # 1700 + 1700 + 1600 = 5000 -> fleet locked even though ilotbet < 1700!
    snapshot = FleetRiskSnapshot(
        trading_day=date(2026, 12, 28),
        providers=_base_providers(bcgame="1700.00", football="1700.00", ilotbet="1600.00"),
    )
    locks = mgr.evaluate_locks(snapshot)
    assert locks == {
        "bcgame": TabState.FLEET_LOCKED,
        "football": TabState.FLEET_LOCKED,
        "ilotbet": TabState.FLEET_LOCKED,
    }
    decision = mgr.authorize_entry(
        provider_id="ilotbet",
        game_id="best_aviator",
        target_step=1,
        snapshot=snapshot,
    )
    assert decision.allowed is False
    assert decision.halt_state == TabState.FLEET_LOCKED

    # Raising fleet target dynamically allows ilotbet to continue while bcgame/football stay slice-locked
    mgr.update_config(
        resolve_effective_config(
            RiskConfig.from_dict({"fleet_daily_profit_target": "6000.00", "per_provider_profit_lock": "1700.00"}),
            BackendCeilings(),
            config_version=2,
        )
    )
    locks_after = mgr.evaluate_locks(snapshot)
    assert locks_after == {
        "bcgame": TabState.SLICE_LOCKED,
        "football": TabState.SLICE_LOCKED,
        "ilotbet": None,
    }
    assert (
        mgr.authorize_entry(
            provider_id="ilotbet",
            game_id="best_aviator",
            target_step=1,
            snapshot=snapshot,
        ).allowed
        is True
    )


def test_deep_ladder_concurrency_cap_blocks_third_ladder_at_step4():
    eff = resolve_effective_config(
        RiskConfig.from_dict({"fleet_daily_stop_loss": "60000.00"}),
        BackendCeilings.from_dict({"max_fleet_daily_stop_loss": "60000.00"}),
        config_version=1,
    )
    mgr = FleetRiskManager(eff)
    snapshot = FleetRiskSnapshot(
        trading_day=date(2026, 12, 28),
        providers=_base_providers(),
        active_ladders=(
            ActiveLadderSnapshot("bcgame", "crash", 4, Decimal("2000.00"), Decimal("1350.00"), "L1"),
            ActiveLadderSnapshot("football", "super_hero", 5, Decimal("6050.00"), Decimal("4050.00"), "L2"),
            ActiveLadderSnapshot("ilotbet", "best_aviator", 3, Decimal("650.00"), Decimal("450.00"), "L3"),
        ),
    )
    blocked = mgr.authorize_entry(
        provider_id="ilotbet",
        game_id="best_aviator",
        target_step=4,
        snapshot=snapshot,
        existing_ladder_id="L3",
    )
    assert blocked.allowed is False
    assert "Deep-ladder concurrency cap" in blocked.reason

    # Step 3 continuation on a custom start step=5 would be allowed
    mgr.update_config(
        resolve_effective_config(
            RiskConfig.from_dict({"fleet_daily_stop_loss": "60000.00", "deep_ladder_start_step": 5}),
            BackendCeilings.from_dict({"max_fleet_daily_stop_loss": "60000.00"}),
            config_version=2,
        )
    )
    allowed = mgr.authorize_entry(
        provider_id="ilotbet",
        game_id="best_aviator",
        target_step=4,
        snapshot=snapshot,
        existing_ladder_id="L3",
    )
    assert allowed.allowed is True


def test_account_stop_loss_and_safety_halts():
    eff = resolve_effective_config(RiskConfig(), BackendCeilings(), config_version=1)
    mgr = FleetRiskManager(eff)

    # Account daily stop-loss reached
    snap_loss = FleetRiskSnapshot(
        trading_day=date(2026, 12, 28),
        providers=_base_providers(bcgame="-18500.00"),
    )
    res = mgr.authorize_entry(provider_id="bcgame", game_id="crash", target_step=1, snapshot=snap_loss)
    assert res.allowed is False
    assert res.halt_state == TabState.SLICE_LOCKED

    # CONFIG_STALE
    snap_stale = FleetRiskSnapshot(
        trading_day=date(2026, 12, 28),
        providers=_base_providers(),
        config_verified=False,
    )
    assert mgr.authorize_entry(provider_id="bcgame", game_id="crash", target_step=1, snapshot=snap_stale).halt_state == TabState.CONFIG_STALE

    # EMERGENCY_STOP
    snap_estop = FleetRiskSnapshot(
        trading_day=date(2026, 12, 28),
        providers=_base_providers(),
        emergency_stopped=True,
    )
    assert mgr.authorize_entry(provider_id="bcgame", game_id="crash", target_step=1, snapshot=snap_estop).halt_state == TabState.EMERGENCY_STOP

    # BET_UNKNOWN & RECONCILIATION_REQUIRED
    snap_unknown = FleetRiskSnapshot(
        trading_day=date(2026, 12, 28),
        providers=(ProviderRiskSnapshot("bcgame", has_bet_unknown=True),),
    )
    assert mgr.authorize_entry(provider_id="bcgame", game_id="crash", target_step=1, snapshot=snap_unknown).halt_state == TabState.BET_UNKNOWN

    snap_reconcile = FleetRiskSnapshot(
        trading_day=date(2026, 12, 28),
        providers=(ProviderRiskSnapshot("bcgame", unresolved_journal_count=1),),
    )
    assert mgr.authorize_entry(provider_id="bcgame", game_id="crash", target_step=1, snapshot=snap_reconcile).halt_state == TabState.RECONCILIATION_REQUIRED

    # AUTH_REQUIRED
    snap_auth = FleetRiskSnapshot(
        trading_day=date(2026, 12, 28),
        providers=(ProviderRiskSnapshot("bcgame", auth_ok=False),),
    )
    assert mgr.authorize_entry(provider_id="bcgame", game_id="crash", target_step=1, snapshot=snap_auth).halt_state == TabState.AUTH_REQUIRED


def test_dynamic_single_bet_cap_and_snapshot_step_threshold():
    eff = resolve_effective_config(
        RiskConfig.from_dict({"snapshot_auto_step_threshold": 5}),
        BackendCeilings.from_dict({"max_single_bet_cap": "4000.00"}),
        config_version=9,
    )
    mgr = FleetRiskManager(eff)
    assert mgr.should_capture_auto_snapshot(4) is False
    assert mgr.should_capture_auto_snapshot(5) is True

    snap = FleetRiskSnapshot(trading_day=date(2026, 12, 28), providers=_base_providers())
    decision = mgr.authorize_entry(provider_id="bcgame", game_id="crash", target_step=1, snapshot=snap)
    assert decision.allowed is False
    assert decision.halt_state == TabState.CONFIG_STALE
    assert "max_single_bet_cap" in decision.reason


def test_conservative_gross_daily_loss_accounting():
    eff = resolve_effective_config(RiskConfig(), BackendCeilings(), config_version=1)
    mgr = FleetRiskManager(eff)
    snapshot = FleetRiskSnapshot(
        trading_day=date(2026, 12, 28),
        providers=_base_providers(bcgame="-10000.00", football="1700.00", ilotbet="0.00"),
    )
    budget = mgr.compute_budget(snapshot)
    assert budget.fleet_daily_pnl_ngn == Decimal("-8300.00")
    assert budget.settled_daily_loss_ngn == Decimal("10000.00")
    assert budget.available_budget_ngn == Decimal("27000.00")
