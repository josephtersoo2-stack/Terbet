"""Environment loader and fail-closed remote policy validation for the VPS worker."""

from __future__ import annotations

from dataclasses import dataclass, field
from decimal import Decimal
import os
from pathlib import Path
from typing import Any, Mapping

from terbet_risk_core import (
    BackendCeilings,
    ColdWavePolicy,
    ConfigurationError,
    EffectiveRiskConfig,
    ProviderMode,
    RiskConfig,
    TabState,
    WatchdogConfig,
    resolve_effective_config,
)


def _env_bool(name: str, default: bool = False) -> bool:
    raw = os.environ.get(name)
    if raw is None:
        return default
    return raw.strip().lower() in ("1", "true", "yes", "on")


def _env_optional_str(name: str) -> str | None:
    raw = os.environ.get(name)
    if raw is None:
        return None
    cleaned = raw.strip()
    return cleaned or None


def _env_int(name: str, default: int) -> int:
    raw = os.environ.get(name)
    if raw is None or not raw.strip():
        return default
    return int(raw.strip())


@dataclass(frozen=True)
class ProviderRuntimeConfig:
    """Resolved provider policy synced from Django WorkerProviderPolicy."""

    provider: str
    enabled: bool
    mode: ProviderMode
    game_1: str
    game_2: str
    overrides: dict[str, Any] = field(default_factory=dict)
    proxy: dict[str, Any] | None = None


@dataclass(frozen=True)
class RemoteConfigBundle:
    """Validated snapshot of the active WorkerFleetPolicy returned by Django."""

    config_version: int
    policy_name: str
    updated_at: str
    risk_config: RiskConfig
    backend_ceilings: BackendCeilings
    effective_config: EffectiveRiskConfig
    watchdog_config: WatchdogConfig
    cold_wave_policy: ColdWavePolicy
    providers: dict[str, ProviderRuntimeConfig]

    @classmethod
    def from_api_payload(cls, payload: Mapping[str, Any]) -> RemoteConfigBundle:
        """Strictly parse and verify Django /worker/config/ payload via terbet_risk_core."""
        if not isinstance(payload, Mapping):
            raise ConfigurationError("Remote config payload must be a JSON object")

        version = int(payload["config_version"])
        risk_cfg = RiskConfig.from_dict(payload["risk_config"])
        ceilings = BackendCeilings.from_dict(payload["backend_ceilings"])
        effective = resolve_effective_config(risk_cfg, ceilings, config_version=version)
        watchdog = WatchdogConfig.from_dict(payload["watchdog_config"])
        cold_wave = ColdWavePolicy.from_dict(payload["cold_wave_policy"])

        providers: dict[str, ProviderRuntimeConfig] = {}
        for item in payload.get("providers") or ():
            provider_id = str(item["provider"]).strip().lower()
            raw_mode = str(item.get("mode") or ProviderMode.OBSERVE_ONLY.value).upper()
            mode = ProviderMode(raw_mode)
            raw_proxy = item.get("proxy")
            proxy_dict = dict(raw_proxy) if isinstance(raw_proxy, Mapping) else None
            providers[provider_id] = ProviderRuntimeConfig(
                provider=provider_id,
                enabled=bool(item.get("enabled", True)),
                mode=mode,
                game_1=str(item.get("game_1") or ""),
                game_2=str(item.get("game_2") or ""),
                overrides=dict(item.get("overrides") or {}),
                proxy=proxy_dict,
            )

        return cls(
            config_version=version,
            policy_name=str(payload.get("policy_name") or ""),
            updated_at=str(payload.get("updated_at") or ""),
            risk_config=risk_cfg,
            backend_ceilings=ceilings,
            effective_config=effective,
            watchdog_config=watchdog,
            cold_wave_policy=cold_wave,
            providers=providers,
        )


@dataclass(frozen=True)
class WorkerEnvConfig:
    """Runtime environment settings (zero hardcoded secrets or financial limits)."""

    worker_id: str
    api_base_url: str
    worker_api_token: str
    ably_api_key: str | None
    profiles_dir: Path
    db_path: Path
    git_commit: str
    proxy_by_provider: dict[str, str | None]
    headless: bool
    mock_base_url: str | None
    apostate_cache_dir: Path | None
    command_poll_interval_sec: float = 1.0
    outbox_flush_interval_sec: float = 2.0
    outbox_batch_limit: int = 50
    outbox_backoff_sec: int = 5
    http_user_agent: str = "TerBet-Worker/1.0"
    vnc_token_file: Path = Path("/run/terbet/vnc_tokens")
    vnc_port_base: int = 5911

    @classmethod
    def from_env(cls, environ: Mapping[str, str] | None = None) -> WorkerEnvConfig:
        env = os.environ if environ is None else environ

        def _get(key: str, default: str = "") -> str:
            return (env.get(key) or default).strip()

        def _opt(key: str) -> str | None:
            val = _get(key)
            return val or None

        cache_raw = _opt("APOSTATE_CACHE_DIR")
        return cls(
            worker_id=_get("TERBET_WORKER_ID", "terbet-vps-01"),
            api_base_url=_get("TERBET_API_BASE_URL", "https://api.tersoo.name.ng").rstrip("/"),
            worker_api_token=_get("TERBET_WORKER_API_TOKEN"),
            ably_api_key=_opt("TERBET_ABLY_API_KEY"),
            profiles_dir=Path(_get("TERBET_PROFILES_DIR", "./profiles")),
            db_path=Path(_get("TERBET_DB_PATH", "./data/worker.db")),
            git_commit=_get("TERBET_GIT_COMMIT", "dev"),
            proxy_by_provider={
                "bcgame": _opt("TERBET_PROXY_BCGAME"),
                "football": _opt("TERBET_PROXY_FOOTBALL"),
                "ilotbet": _opt("TERBET_PROXY_ILOTBET"),
            },
            headless=(_get("TERBET_HEADLESS", "false").lower() in ("1", "true", "yes", "on")),
            mock_base_url=_opt("TERBET_MOCK_BASE_URL"),
            apostate_cache_dir=Path(cache_raw) if cache_raw else None,
            command_poll_interval_sec=float(_get("TERBET_COMMAND_POLL_INTERVAL_SEC", "1.0")),
            outbox_flush_interval_sec=float(_get("TERBET_OUTBOX_FLUSH_INTERVAL_SEC", "2.0")),
            outbox_batch_limit=int(_get("TERBET_OUTBOX_BATCH_LIMIT", "50")),
            outbox_backoff_sec=int(_get("TERBET_OUTBOX_BACKOFF_SEC", "5")),
            http_user_agent=_get("TERBET_HTTP_USER_AGENT", "TerBet-Worker/1.0"),
            vnc_token_file=Path(_get("TERBET_VNC_TOKEN_FILE", "/run/terbet/vnc_tokens")),
            vnc_port_base=int(_get("TERBET_VNC_PORT_BASE", "5911")),
        )


def is_tighter_ceiling(current: EffectiveRiskConfig, incoming: EffectiveRiskConfig) -> bool:
    """Return True when incoming policy lowers any risk limit or tightens concurrency."""
    return (
        incoming.base_stake < current.base_stake
        or incoming.max_steps < current.max_steps
        or incoming.max_single_bet_cap < current.max_single_bet_cap
        or incoming.per_provider_profit_lock < current.per_provider_profit_lock
        or incoming.fleet_daily_profit_target < current.fleet_daily_profit_target
        or incoming.account_daily_stop_loss < current.account_daily_stop_loss
        or incoming.fleet_daily_stop_loss < current.fleet_daily_stop_loss
        or incoming.max_concurrent_ladders < current.max_concurrent_ladders
        or incoming.max_deep_ladders_step4_plus < current.max_deep_ladders_step4_plus
    )


def apply_hot_reload(
    *,
    current_bundle: RemoteConfigBundle | None,
    incoming_bundle: RemoteConfigBundle,
    has_active_in_flight_bet: bool,
) -> tuple[RemoteConfigBundle, bool]:
    """Resolve safe hot-reload semantics.

    Returns (bundle_to_apply_immediately, deferred_for_next_ladder).
    - Tighter ceilings always apply immediately.
    - Stake/multiplier/step relaxations defer until no in-flight bet is active.
    """
    if current_bundle is None:
        return incoming_bundle, False

    cur = current_bundle.effective_config
    inc = incoming_bundle.effective_config

    if is_tighter_ceiling(cur, inc):
        return incoming_bundle, False

    progression_changed = (
        inc.base_stake != cur.base_stake
        or inc.multiplier != cur.multiplier
        or inc.max_steps != cur.max_steps
    )
    if has_active_in_flight_bet and progression_changed:
        return current_bundle, True

    return incoming_bundle, False


def fail_closed_state() -> TabState:
    """Return mandatory halt state when remote config cannot be fetched or verified."""
    return TabState.CONFIG_STALE


def parse_decimal_safe(raw: Any, default: Decimal = Decimal("0.00")) -> Decimal:
    """Parse API decimal string safely without float math."""
    try:
        return Decimal(str(raw))
    except Exception:
        return default
