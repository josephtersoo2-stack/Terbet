"""Phase 2 tests: proxy resolution (.env fallback vs DB), dict mapping, redaction, and safe deferred reload."""

from __future__ import annotations

from pathlib import Path
from types import SimpleNamespace
from unittest.mock import AsyncMock

import pytest

from terbet_risk_core import BackendCeilings, ColdWavePolicy, ProviderMode, RiskConfig, TabState, WatchdogConfig
from worker.config import WorkerEnvConfig
from worker.proxy import (
    mask_exit_ip,
    parse_proxy_url,
    redact_proxy_secrets,
    resolve_provider_proxy,
)
from worker.supervisor import WorkerSupervisor


def test_proxy_resolution_env_fallback_db_override_and_redaction():
    # .env fallback used when DB proxy is absent or disabled
    env_resolved = resolve_provider_proxy("bcgame", None, "http://envuser:envpass@10.0.0.1:8080")
    assert env_resolved.source == "env"
    assert env_resolved.to_playwright_proxy() == {
        "server": "http://10.0.0.1:8080",
        "username": "envuser",
        "password": "envpass",
    }
    assert env_resolved.redacted_label() == "http://10.0.0.1:8080"

    # Disabled DB proxy still falls back to .env
    disabled_db = {"enabled": False, "server": "http://db.example.com:9000", "username": "u", "password": "p"}
    assert resolve_provider_proxy("bcgame", disabled_db, "http://envuser:envpass@10.0.0.1:8080").source == "env"

    # Enabled DB proxy overrides .env cleanly with separate Playwright fields
    db_payload = {
        "enabled": True,
        "server": "http://ng.example.com:3128",
        "username": "dbuser",
        "password": "dbsecretpassword",
        "bypass": "127.0.0.1,localhost",
    }
    db_resolved = resolve_provider_proxy("bcgame", db_payload, "http://envuser:envpass@10.0.0.1:8080")
    assert db_resolved.source == "db"
    assert db_resolved.to_playwright_proxy() == {
        "server": "http://ng.example.com:3128",
        "username": "dbuser",
        "password": "dbsecretpassword",
        "bypass": "127.0.0.1,localhost",
    }
    assert db_resolved.fingerprint() != env_resolved.fingerprint()

    # Direct when neither DB nor .env configured
    direct = resolve_provider_proxy("bcgame", None, None)
    assert direct.source == "direct"
    assert direct.to_playwright_proxy() is None
    assert direct.redacted_label() == "direct"

    # Authenticated SOCKS5 rejected
    with pytest.raises(ValueError, match="SOCKS5"):
        parse_proxy_url("socks5://user:pass@10.0.0.2:1080")

    # Secret redaction & IP masking
    msg = "connect failed via http://alice:supersecret@10.0.0.1:8080 token=supersecret"
    redacted = redact_proxy_secrets(msg, ("supersecret",))
    assert "supersecret" not in redacted
    assert "alice" not in redacted
    assert mask_exit_ip("102.89.32.14") == "102.89.x.x"


def _make_config_payload(version: int, proxy_payload: dict | None) -> dict:
    return {
        "config_version": version,
        "policy_name": "ProxyTest",
        "updated_at": "2026-12-29T00:00:00Z",
        "risk_config": RiskConfig().to_dict(),
        "backend_ceilings": BackendCeilings().to_dict(),
        "watchdog_config": WatchdogConfig().to_dict(),
        "cold_wave_policy": ColdWavePolicy().to_dict(),
        "providers": [
            {
                "provider": "bcgame",
                "enabled": True,
                "mode": ProviderMode.PAPER.value,
                "game_1": "crash",
                "game_2": "",
                "overrides": {},
                "proxy": proxy_payload,
            },
            {
                "provider": "football",
                "enabled": False,
                "mode": ProviderMode.OBSERVE_ONLY.value,
                "game_1": "super_hero",
                "game_2": "aviator",
                "overrides": {},
                "proxy": None,
            },
            {
                "provider": "ilotbet",
                "enabled": False,
                "mode": ProviderMode.OBSERVE_ONLY.value,
                "game_1": "best_aviator",
                "game_2": "aviator",
                "overrides": {},
                "proxy": None,
            },
        ],
    }


@pytest.mark.asyncio
async def test_supervisor_defers_proxy_restart_until_open_ladder_closes(tmp_path: Path):
    env = WorkerEnvConfig(
        worker_id="proxy-test-01",
        api_base_url="http://127.0.0.1:9999",
        worker_api_token="tok",
        ably_api_key=None,
        profiles_dir=tmp_path / "profiles",
        db_path=tmp_path / "worker.db",
        git_commit="abc123",
        proxy_by_provider={"bcgame": "http://envu:envp@10.1.1.1:8080", "football": None, "ilotbet": None},
        headless=True,
        mock_base_url="http://127.0.0.1:9876",
        apostate_cache_dir=None,
    )
    sup = WorkerSupervisor(env)
    sup._exit_ip_check_url = "http://ip-check.local/json"

    fake_page = SimpleNamespace(
        goto=AsyncMock(return_value=None),
        on=lambda *_a, **_kw: None,
    )
    fake_resp = SimpleNamespace(text=AsyncMock(return_value='{"ip": "102.89.45.77"}'))
    fake_context = SimpleNamespace(request=SimpleNamespace(get=AsyncMock(return_value=fake_resp)))
    fake_managed = SimpleNamespace(context=fake_context, tab_1=fake_page, tab_2=None)

    sup.pool.launch_provider = AsyncMock(return_value=fake_managed)
    sup.pool.close_provider = AsyncMock(return_value=None)
    sup.django.fetch_config = AsyncMock(return_value=_make_config_payload(1, None))

    try:
        sup.boot_state = sup.reconciler.run_boot_gate()
        assert await sup.sync_remote_config(is_boot=True) is True
        await sup._init_browsers_and_adapters()

        # Boot launched with .env proxy dict & masked exit IP
        first_cfg = sup.pool.launch_provider.call_args_list[0].args[0]
        assert first_cfg.proxy == {
            "server": "http://10.1.1.1:8080",
            "username": "envu",
            "password": "envp",
        }
        hb1 = sup.build_heartbeat_payload()
        assert hb1["accounts"][0]["proxy_exit_ip"] == "configured:102.89.x.x"

        # Simulate an OPEN ladder on bcgame crash tab
        rt = sup.adapters["bcgame"].tabs["crash"]
        rt.active_ladder_id = "lad-open-1"
        rt.current_step = 2

        new_proxy = {
            "enabled": True,
            "server": "http://10.2.2.2:3128",
            "username": "newuser",
            "password": "newsecretpassword",
            "bypass": "127.0.0.1",
        }
        sup.django.fetch_config = AsyncMock(return_value=_make_config_payload(2, new_proxy))
        assert await sup.sync_remote_config() is True

        # Restart MUST be deferred while ladder is OPEN, and provider must be paused against new entries
        assert "bcgame" in sup._proxy_restart_pending
        assert sup.pool.close_provider.await_count == 0
        assert sup.pool.launch_provider.await_count == 1
        assert sup.adapters["bcgame"].provider_halted_state == TabState.PAUSED
        assert sup.build_heartbeat_payload()["accounts"][0]["proxy_exit_ip"] == "restarting"

        # Once the open ladder closes, pending restart executes cleanly with the new separate dict proxy
        rt.active_ladder_id = None
        rt.current_step = 0
        restarted = await sup.maybe_apply_pending_proxy_restart("bcgame")
        assert restarted is True
        assert "bcgame" not in sup._proxy_restart_pending
        assert sup.pool.close_provider.await_count == 1
        assert sup.pool.launch_provider.await_count == 2
        second_cfg = sup.pool.launch_provider.call_args_list[1].args[0]
        assert second_cfg.proxy == {
            "server": "http://10.2.2.2:3128",
            "username": "newuser",
            "password": "newsecretpassword",
            "bypass": "127.0.0.1",
        }
        # Provider resumes automatically after proxy restart
        assert sup.adapters["bcgame"].provider_halted_state is None
    finally:
        await sup.shutdown()
