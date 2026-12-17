import pytest

from api.models import CloudBetLedger, CloudStrategy, OtaSelector, SystemException


def _build_ledger_rows(count: int, prefix: str = "ledger") -> list[dict]:
    base_ts = 1765000000000
    return [
        {
            "id": f"{prefix}-{i:03d}",
            "tab_id": "tab-1",
            "provider_id": "FOOTBALL_COM",
            "game_id": "AVIATOR",
            "strategy_id": "strat-martingale-1",
            "strategy_name": "Triggered Martingale",
            "target_split_id": "split-1",
            "execution_mode": "REAL" if i % 2 == 0 else "PAPER",
            "timestamp": base_ts + i * 1000,
            "stake": "100.00",
            "target_odds": "1.50",
            "crash_multiplier": "2.10",
            "result": "WIN",
            "pnl": "50.00",
            "balance_after": f"{10000 + (i + 1) * 50}.00",
            "martingale_step": 1,
        }
        for i in range(count)
    ]


@pytest.mark.django_db
def test_same_100_row_bet_ledger_batch_twice_creates_zero_duplicates(
    api_client,
    make_subscriber,
):
    user, _ = make_subscriber("sync_user")
    api_client.force_authenticate(user=user)

    batch_payload = {"bet_ledger": _build_ledger_rows(100, prefix="u1-row")}

    first = api_client.post("/terbet-api/v1/sync/batch/", batch_payload, format="json")
    assert first.status_code == 200
    assert first.json()["counts"]["bet_ledger"] == 100
    assert CloudBetLedger.objects.filter(user=user).count() == 100

    # Submit the exact same 100-row batch a second time
    second = api_client.post("/terbet-api/v1/sync/batch/", batch_payload, format="json")
    assert second.status_code == 200
    assert second.json()["counts"]["bet_ledger"] == 100
    assert CloudBetLedger.objects.filter(user=user).count() == 100


@pytest.mark.django_db
def test_bet_ledger_batch_over_100_rows_rejected(api_client, make_subscriber):
    user, _ = make_subscriber("batch_limit_user")
    api_client.force_authenticate(user=user)

    resp = api_client.post(
        "/terbet-api/v1/sync/batch/",
        {"bet_ledger": _build_ledger_rows(101, prefix="overflow")},
        format="json",
    )
    assert resp.status_code == 400
    assert CloudBetLedger.objects.filter(user=user).count() == 0


@pytest.mark.django_db
def test_sync_restore_and_cross_user_isolation(api_client, make_subscriber):
    user_a, _ = make_subscriber("sync_user_a")
    user_b, _ = make_subscriber("sync_user_b")

    api_client.force_authenticate(user=user_a)
    payload = {
        "sportsbooks": [
            {
                "id": f"{user_a.pk}:FOOTBALL_COM",
                "provider_id": "FOOTBALL_COM",
                "name": "Football.com",
                "base_url": "https://www.football.com",
                "is_custom": False,
                "updated_at": 1765000001000,
            }
        ],
        "strategies": [
            {
                "id": "strat-a-1",
                "name": "Conservative 1.5x",
                "strategy_type": "MARTINGALE",
                "config_json": {"baseStake": 100, "targetOdds": 1.5},
                "is_deleted": False,
                "updated_at": 1765000002000,
            }
        ],
        "targets": [
            {
                "id": "target-a-1",
                "timeframe": "DAILY",
                "target_amount": "10000.00",
                "current_amount": "2500.00",
                "global_stop_loss": "5000.00",
                "start_time": 1765000000000,
                "end_time": 1765086400000,
                "status": "ACTIVE",
                "updated_at": 1765000003000,
            }
        ],
        "target_splits": [
            {
                "id": "split-a-1",
                "target_id": "target-a-1",
                "provider_id": "FOOTBALL_COM",
                "game_id": "AVIATOR",
                "allocated_amount": "5000.00",
                "current_amount": "1500.00",
                "strategy_id": "strat-a-1",
                "status": "ACTIVE",
                "auto_lock_on_hit": True,
                "updated_at": 1765000004000,
            }
        ],
        "bet_ledger": _build_ledger_rows(3, prefix="user-a-ledger"),
    }
    sync_resp = api_client.post("/terbet-api/v1/sync/batch/", payload, format="json")
    assert sync_resp.status_code == 200

    restore_full = api_client.get("/terbet-api/v1/sync/restore/?since=0")
    assert restore_full.status_code == 200
    body = restore_full.json()
    assert len(body["sportsbooks"]) == 1
    assert len(body["strategies"]) == 1
    assert len(body["targets"]) == 1
    assert len(body["target_splits"]) == 1
    assert len(body["bet_ledger"]) == 3

    restore_inc = api_client.get("/terbet-api/v1/sync/restore/?since=1765000003500")
    assert restore_inc.status_code == 200
    inc_body = restore_inc.json()
    assert len(inc_body["strategies"]) == 0
    assert len(inc_body["target_splits"]) == 1

    # User B must not overwrite User A's strategy ID
    api_client.force_authenticate(user=user_b)
    attack = api_client.post(
        "/terbet-api/v1/sync/batch/",
        {
            "strategies": [
                {
                    "id": "strat-a-1",
                    "name": "Hijacked Strategy",
                    "strategy_type": "PAROLI",
                    "config_json": {"baseStake": 99999},
                    "is_deleted": False,
                    "updated_at": 1765009999000,
                }
            ]
        },
        format="json",
    )
    assert attack.status_code == 403
    strat = CloudStrategy.objects.get(pk="strat-a-1")
    assert strat.user_id == user_a.pk
    assert strat.name == "Conservative 1.5x"


@pytest.mark.django_db
def test_ota_selector_and_exception_telemetry(api_client, make_subscriber):
    user, _ = make_subscriber("ota_user")
    api_client.force_authenticate(user=user)

    OtaSelector.objects.create(
        config_version="v2.4",
        min_app_version_code=1,
        payload_json={"FOOTBALL_COM": {"betButton": ".btn-bet"}},
        is_active=True,
    )

    resp = api_client.get("/terbet-api/v1/selectors/latest/")
    assert resp.status_code == 200
    data = resp.json()
    assert data["has_update"] is True
    assert data["config_version"] == "v2.4"
    assert len(data["sha256"]) == 64

    up_to_date = api_client.get("/terbet-api/v1/selectors/latest/?current_version=v2.4")
    assert up_to_date.status_code == 200
    assert up_to_date.json()["has_update"] is False

    exc_resp = api_client.post(
        "/terbet-api/v1/logs/exception/",
        {
            "exceptions": [
                {
                    "device_uuid": "dev-1",
                    "error_type": "DOM_BREAK",
                    "provider_id": "FOOTBALL_COM",
                    "game_id": "AVIATOR",
                    "app_version": "1.0.0",
                    "message": "Stake input selector missing",
                    "diagnostic_json": {"selector": ".stake-input"},
                }
            ]
        },
        format="json",
    )
    assert exc_resp.status_code == 201
    assert exc_resp.json()["ingested"] == 1
    assert SystemException.objects.filter(user=user, error_type="DOM_BREAK").count() == 1


@pytest.mark.django_db
def test_orchestrator_config_get_patch_and_jitter_validation(api_client, make_subscriber):
    user, _ = make_subscriber("orch_cfg_user")
    api_client.force_authenticate(user=user)

    get_resp = api_client.get("/terbet-api/v1/orchestrator/config/")
    assert get_resp.status_code == 200
    body = get_resp.json()
    assert body["arbitration_mode"] == "PARALLEL_PER_WALLET"
    assert body["deep_ladder_safety_enabled"] is True
    assert body["max_base_stake"] == "200.00"
    assert body["max_steps_ceiling"] == 6

    patch_resp = api_client.patch(
        "/terbet-api/v1/orchestrator/config/",
        {
            "arbitration_mode": "HYBRID_STEP_HANDOVER",
            "max_base_stake": "350.00",
            "max_concurrent_deep_ladders": 3,
            "session_pacing_enabled": True,
            "session_pacing_splits_json": [{"label": "Morning", "target": "1500.00"}],
        },
        format="json",
    )
    assert patch_resp.status_code == 200
    updated = patch_resp.json()
    assert updated["arbitration_mode"] == "HYBRID_STEP_HANDOVER"
    assert updated["max_base_stake"] == "350.00"
    assert updated["max_concurrent_deep_ladders"] == 3
    assert updated["session_pacing_enabled"] is True

    bad_resp = api_client.patch(
        "/terbet-api/v1/orchestrator/config/",
        {"dispatch_jitter_min_ms": 400, "dispatch_jitter_max_ms": 100},
        format="json",
    )
    assert bad_resp.status_code == 400
    assert "dispatch_jitter_max_ms" in bad_resp.json()


@pytest.mark.django_db
def test_sync_batch_and_restore_persist_orchestrator_and_split_risk_fields(
    api_client,
    make_subscriber,
):
    user, _ = make_subscriber("orch_sync_user")
    api_client.force_authenticate(user=user)

    payload = {
        "strategies": [
            {
                "id": "strat-custom-1",
                "name": "Per-Step Ladder",
                "strategy_type": "MARTINGALE",
                "progression_mode": "PER_STEP_EXPLICIT",
                "bet_panel_index": 2,
                "cold_pause_enabled": True,
                "cold_pause_after_step": 4,
                "config_json": {"baseStake": "100.00"},
                "is_deleted": False,
                "updated_at": 1765000010000,
            }
        ],
        "targets": [
            {
                "id": "target-fleet-1",
                "title": "3-Wallet Fleet Daily",
                "timeframe": "DAILY",
                "target_amount": "5000.00",
                "current_amount": "1700.00",
                "global_stop_loss": "37000.00",
                "slice_lock_enabled": True,
                "rebalance_on_account_stop": False,
                "session_pacing_enabled": True,
                "inter_session_cooldown_minutes": 45,
                "start_time": 1765000000000,
                "end_time": 1765086400000,
                "status": "ACTIVE",
                "updated_at": 1765000011000,
            }
        ],
        "target_splits": [
            {
                "id": "split-bc-1",
                "target_id": "target-fleet-1",
                "provider_id": "BC_GAME",
                "game_id": "AVIATOR",
                "allocated_amount": "1700.00",
                "current_amount": "1700.00",
                "reference_wallet": "50000.00",
                "account_daily_stop_loss": "18500.00",
                "strategy_id": "strat-custom-1",
                "status": "LOCKED",
                "auto_lock_on_hit": True,
                "is_slice_locked": True,
                "updated_at": 1765000012000,
            }
        ],
        "orchestrator_config": {
            "arbitration_mode": "STRICT_SINGLE_MUTEX",
            "max_base_stake": "250.00",
            "fleet_daily_profit_target": "6000.00",
            "updated_at_ms": 1765000013000,
        },
    }

    batch_resp = api_client.post("/terbet-api/v1/sync/batch/", payload, format="json")
    assert batch_resp.status_code == 200
    assert batch_resp.json()["counts"]["orchestrator_config"] == 1

    restore_resp = api_client.get("/terbet-api/v1/sync/restore/?since=0")
    assert restore_resp.status_code == 200
    restored = restore_resp.json()
    assert restored["strategies"][0]["progression_mode"] == "PER_STEP_EXPLICIT"
    assert restored["strategies"][0]["bet_panel_index"] == 2
    assert restored["strategies"][0]["cold_pause_after_step"] == 4
    assert restored["targets"][0]["title"] == "3-Wallet Fleet Daily"
    assert restored["targets"][0]["slice_lock_enabled"] is True
    assert restored["target_splits"][0]["reference_wallet"] == "50000.00"
    assert restored["target_splits"][0]["account_daily_stop_loss"] == "18500.00"
    assert restored["target_splits"][0]["is_slice_locked"] is True
    assert restored["orchestrator_config"]["arbitration_mode"] == "STRICT_SINGLE_MUTEX"
    assert restored["orchestrator_config"]["max_base_stake"] == "250.00"

