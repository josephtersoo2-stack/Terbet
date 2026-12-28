from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timezone
from decimal import Decimal
import pytest

from terbet_risk_core import (
    BackendCeilings,
    ColdWavePolicy,
    ConfigurationError,
    ProviderWalletLock,
    RiskConfig,
    Trigger,
    TriggerStatus,
    evaluate_cold_wave,
    evaluate_round_trigger,
    resolve_effective_config,
    resolve_simultaneous_triggers,
)


def test_round_bound_trigger_and_zero_late_entry():
    now = datetime(2026, 12, 28, 12, 0, 0, tzinfo=timezone.utc)
    eff = resolve_effective_config(RiskConfig(), BackendCeilings(), config_version=1)

    # 1.50 is NOT strictly < 1.50
    assert (
        evaluate_round_trigger(
            provider_id="bcgame",
            game_id="crash",
            recent_multipliers=[Decimal("1.20"), Decimal("1.50")],
            target_round_id="R100",
            effective=eff,
            created_at=now,
        )
        is None
    )

    trig = evaluate_round_trigger(
        provider_id="bcgame",
        game_id="crash",
        recent_multipliers=[Decimal("2.10"), Decimal("1.10"), Decimal("1.49")],
        target_round_id="R101",
        effective=eff,
        created_at=now,
    )
    assert trig is not None
    assert trig.streak_count == 2
    assert trig.status == TriggerStatus.TRIGGER_READY
    assert trig.matches_window("R101") is True
    assert trig.matches_window("R102") is False
    assert trig.matches_window("R101", is_stale=True) is False

    # Round advance flips trigger to TRIGGER_EXPIRED immediately
    expired = trig.evaluate_window("R102")
    assert expired.status == TriggerStatus.TRIGGER_EXPIRED
    assert "round_mismatch" in expired.tie_break_reason

    stale_expired = trig.evaluate_window("R101", is_stale=True)
    assert stale_expired.status == TriggerStatus.TRIGGER_EXPIRED
    assert stale_expired.tie_break_reason == "stale_feed"

    # Admin-modified trigger threshold & consecutive count
    custom_eff = resolve_effective_config(
        RiskConfig.from_dict({"trigger_threshold_multiplier": "2.00", "trigger_consecutive_rounds": 3}),
        BackendCeilings(),
        config_version=2,
    )
    assert (
        evaluate_round_trigger(
            provider_id="ilotbet",
            game_id="best_aviator",
            recent_multipliers=["1.80", "1.90"],
            target_round_id="R200",
            effective=custom_eff,
            created_at=now,
        )
        is None
    )
    trig_custom = evaluate_round_trigger(
        provider_id="ilotbet",
        game_id="best_aviator",
        recent_multipliers=["1.80", "1.90", "1.99"],
        target_round_id="R200",
        effective=custom_eff,
        created_at=now,
    )
    assert trig_custom is not None
    assert trig_custom.streak_count == 3


def test_simultaneous_trigger_tie_breaking_and_wallet_lock():
    now = datetime(2026, 12, 28, 12, 0, 0, tzinfo=timezone.utc)
    # Longer streak wins (Game 2 beats Game 1 when streak 4 > 2)
    t1 = Trigger("bcgame", "crash", "R50", "R50", 2, now)
    t2 = Trigger("bcgame", "game2", "R50", "R50", 4, now)
    winners, expired = resolve_simultaneous_triggers(
        [t1, t2],
        game_priority_by_provider={"bcgame": ("crash", "game2")},
    )
    assert len(winners) == 1
    assert winners[0].game_id == "game2"
    assert winners[0].tie_break_reason == "won:longer_streak"
    assert len(expired) == 1
    assert expired[0].game_id == "crash"
    assert expired[0].status == TriggerStatus.TRIGGER_EXPIRED

    # Equal streak -> Game 1 wins
    t3 = Trigger("bcgame", "game2", "R51", "R51", 3, now)
    t4 = Trigger("bcgame", "crash", "R51", "R51", 3, now)
    winners2, expired2 = resolve_simultaneous_triggers(
        [t3, t4],
        game_priority_by_provider={"bcgame": ("crash", "game2")},
    )
    assert winners2[0].game_id == "crash"
    assert winners2[0].tie_break_reason == "won:game_1_tie_break"
    assert expired2[0].game_id == "game2"
    assert expired2[0].status == TriggerStatus.TRIGGER_EXPIRED

    # Atomic wallet lock under concurrent contenders
    lock = ProviderWalletLock()

    def attempt(idx: int) -> bool:
        return lock.acquire("bcgame", f"game_{idx}", f"ladder_{idx}")

    with ThreadPoolExecutor(max_workers=8) as pool:
        results = list(pool.map(attempt, range(8)))
    assert results.count(True) == 1
    owner = lock.owner("bcgame")
    assert owner is not None
    assert lock.release("bcgame", "wrong_ladder") is False
    assert lock.release("bcgame", owner[1]) is True
    assert lock.is_locked("bcgame") is False


def test_cold_wave_policy_round_trip_and_evaluation():
    now = datetime(2026, 12, 28, 12, 0, 0, tzinfo=timezone.utc)
    policy = ColdWavePolicy(
        enabled=True,
        trigger_step=3,
        observation_window=6,
        cold_threshold=Decimal("1.50"),
        min_cold_count=4,
        pause_duration_sec=180,
        discard_triggers_on_resume=True,
        require_manual_resume=True,
    )
    assert ColdWavePolicy.from_dict(policy.to_dict()) == policy

    with pytest.raises(ConfigurationError):
        ColdWavePolicy(observation_window=3, min_cold_count=4)
    with pytest.raises(ConfigurationError):
        ColdWavePolicy(cold_threshold=1.5)  # type: ignore[arg-type]

    # Non-trigger step bypassed
    res_step2 = evaluate_cold_wave(
        policy=policy,
        current_step=2,
        recent_multipliers=["1.10", "1.20", "1.30", "1.40"],
        now=now,
    )
    assert res_step2.should_pause is False

    # Step 3 triggers pause when 4/6 rounds < 1.50
    res_pause = evaluate_cold_wave(
        policy=policy,
        current_step=3,
        recent_multipliers=["2.50", "1.10", "1.20", "3.00", "1.30", "1.49"],
        now=now,
    )
    assert res_pause.should_pause is True
    assert res_pause.cold_count == 4
    assert res_pause.window_size == 6
    assert res_pause.pause_until == datetime(2026, 12, 28, 12, 3, 0, tzinfo=timezone.utc)
    assert res_pause.discard_triggers_on_resume is True
    assert res_pause.require_manual_resume is True

    # Disabled policy never pauses
    disabled = ColdWavePolicy.from_dict({**policy.to_dict(), "enabled": False})
    res_disabled = evaluate_cold_wave(
        policy=disabled,
        current_step=3,
        recent_multipliers=["1.01", "1.02", "1.03", "1.04"],
        now=now,
    )
    assert res_disabled.should_pause is False
