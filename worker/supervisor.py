"""Async VPS worker supervisor coordinating Apostate browsers, reconciliation, heartbeats, outbox, and commands."""

from __future__ import annotations

import asyncio
from datetime import datetime, timezone
from decimal import Decimal
import logging
import os
import socket
import time
from typing import Any

import psutil

from terbet_risk_core import (
    ActiveLadderSnapshot,
    BackendCeilings,
    ColdWavePolicy,
    FleetRiskManager,
    FleetRiskSnapshot,
    ProviderMode,
    ProviderRiskSnapshot,
    ProviderWalletLock,
    ResumeContext,
    RiskConfig,
    StateTransitionError,
    TabState,
    WatchdogConfig,
    resolve_effective_config,
    validate_resume,
)
from worker.browsers import ApostateBrowserPool, ProviderBrowserConfig
from worker.comms import AblyFleetClient, DjangoClient, DjangoClientError, SnapshotService
from worker.config import (
    ProviderRuntimeConfig,
    RemoteConfigBundle,
    WorkerEnvConfig,
    apply_hot_reload,
    fail_closed_state,
)
from worker.core import BootGateState, ReconciliationGate
from worker.persistence import BetJournalRepository, OutboxRepository, SqliteDatabase
from worker.providers.base import BaseProviderAdapter
from worker.providers.bcgame import BcGameAdapter, default_bcgame_tabs
from worker.providers.football import FootballAdapter, default_football_tabs
from worker.providers.ilotbet import IlotBetAdapter, default_ilotbet_tabs
from worker.login_session import LoginSessionManager
from worker.providers.shell import DEFAULT_PROVIDER_SHELLS, ProviderShell
from worker.proxy import (
    ResolvedProxy,
    mask_exit_ip,
    redact_proxy_secrets,
    resolve_provider_proxy,
)

logger = logging.getLogger(__name__)


def _build_provider_tabs(
    provider: str,
    mock_base_url: str | None,
    provider_cfg: ProviderRuntimeConfig | None = None,
):
    default_g2 = "" if provider == "bcgame" else "aviator"
    g2 = (provider_cfg.game_2 if provider_cfg is not None else default_g2).strip()
    if mock_base_url:
        base = mock_base_url.rstrip("/")
        if provider == "bcgame":
            return default_bcgame_tabs(
                crash_url=f"{base}/games/bcgame/crash",
                game2_url=f"{base}/games/bcgame/{g2}" if g2 else None,
                game2_name=g2,
            )
        if provider == "football":
            return default_football_tabs(
                super_hero_url=f"{base}/games/football/super_hero",
                game2_url=f"{base}/games/football/{g2}" if g2 else None,
                game2_name=g2,
            )
        return default_ilotbet_tabs(
            aviator_url=f"{base}/games/ilotbet/best_aviator",
            game2_url=f"{base}/games/ilotbet/{g2}" if g2 else None,
            game2_name=g2,
        )
    if provider == "bcgame":
        return default_bcgame_tabs(
            game2_url=f"https://bc.game/game/{g2}" if g2 else None,
            game2_name=g2,
        )
    if provider == "football":
        fb_g2_url = (
            "https://www.football.com/ng/games/turbo-games/aviator"
            if g2 == "aviator"
            else (f"https://www.football.com/ng/games/{g2}" if g2 else None)
        )
        return default_football_tabs(
            game2_url=fb_g2_url,
            game2_name=g2,
        )
    return default_ilotbet_tabs(
        game2_url=f"https://www.ilotbet.com/games/{g2}" if g2 else None,
        game2_name=g2,
    )


class WorkerSupervisor:
    """Runs the 24/7 TerBet VPS worker loop with fail-closed safety and SIGTERM cleanup."""

    def __init__(
        self,
        env_config: WorkerEnvConfig,
        *,
        ably_transport: Any = None,
    ) -> None:
        self.env = env_config
        self._started_monotonic = time.monotonic()
        self._stop_event = asyncio.Event()
        self._hostname = socket.gethostname()

        self.db = SqliteDatabase(env_config.db_path)
        self.outbox = OutboxRepository(self.db)
        self.journal = BetJournalRepository(self.db, outbox=self.outbox)
        self.reconciler = ReconciliationGate(db=self.db, journal=self.journal, outbox=self.outbox)
        self.wallet_lock = ProviderWalletLock()

        self.django = DjangoClient(
            base_url=env_config.api_base_url,
            worker_token=env_config.worker_api_token,
            user_agent=env_config.http_user_agent,
        )
        self.pool = ApostateBrowserPool(
            cache_dir=env_config.apostate_cache_dir,
        )
        self.snapshots = SnapshotService(
            worker_id=env_config.worker_id,
            django_client=self.django,
            capture_fn=self.pool.capture_jpeg,
        )
        self.ably = AblyFleetClient(
            worker_id=env_config.worker_id,
            db=self.db,
            api_key=env_config.ably_api_key,
            transport=ably_transport,
            ack_callback=self._ack_command_to_django,
        )

        # Placeholder until remote policy is verified; config_verified stays False until fetch succeeds!
        placeholder_effective = resolve_effective_config(
            RiskConfig(), BackendCeilings(), config_version=1
        )
        self.risk_manager = FleetRiskManager(placeholder_effective)
        self.config_bundle: RemoteConfigBundle | None = None
        self.pending_bundle: RemoteConfigBundle | None = None
        self.config_verified = False
        self.boot_state: BootGateState | None = None
        self.adapters: dict[str, BaseProviderAdapter] = {}
        self._bg_tasks: list[asyncio.Task[Any]] = []
        self._provider_watchdog_tasks: dict[str, list[asyncio.Task[Any]]] = {}
        self._config_lock = asyncio.Lock()

        self._proxies: dict[str, ResolvedProxy] = {}
        self._proxy_fingerprints: dict[str, str] = {}
        self._proxy_status: dict[str, str] = {}
        self._proxy_exit_info: dict[str, str] = {}
        self._proxy_restart_pending: set[str] = set()
        self._proxy_paused_providers: set[str] = set()
        self._proxy_restart_lock = asyncio.Lock()
        self._exit_ip_check_url: str | None = (
            os.environ.get("TERBET_EXIT_IP_CHECK_URL", "").strip()
            or ("https://api.ipify.org?format=json" if not env_config.mock_base_url else None)
        )
        self.login_sessions = LoginSessionManager(
            profiles_dir=env_config.profiles_dir,
            token_file=env_config.vnc_token_file,
            django_client=self.django,
            resolve_proxy=self._get_active_or_resolved_proxy,
            close_worker_context=self._close_provider_for_login,
            relaunch_worker_context=self.relaunch_provider_context,
            verify_provider_session=self._verify_provider_after_login,
            port_base=env_config.vnc_port_base,
            cache_dir=env_config.apostate_cache_dir,
        )

    @property
    def watchdog(self) -> WatchdogConfig:
        if self.config_bundle is not None:
            return self.config_bundle.watchdog_config
        return WatchdogConfig()

    def request_stop(self) -> None:
        self._stop_event.set()

    async def _ack_command_to_django(
        self,
        command_id: str,
        status: str,
        ack_payload: dict[str, Any],
        round_trip_ms: int,
    ) -> None:
        try:
            await self.django.ack_command(
                worker_id=self.env.worker_id,
                command_id=command_id,
                status=status,
                ack_payload=ack_payload,
                round_trip_ms=round_trip_ms,
            )
        except DjangoClientError as exc:
            logger.warning("Failed to ACK command %s to Django: %s", command_id, exc)

    async def sync_remote_config(self, *, is_boot: bool = False) -> bool:
        """Fetch and verify remote policy from Django; fail closed to CONFIG_STALE on error."""
        async with self._config_lock:
            try:
                raw = await self.django.fetch_config()
                bundle = RemoteConfigBundle.from_api_payload(raw)
            except Exception as exc:
                logger.error("Config sync failed (fail-closed CONFIG_STALE): %s", exc)
                self.config_verified = False
                for adapter in self.adapters.values():
                    if adapter.provider_halted_state is None:
                        adapter.provider_halted_state = fail_closed_state()
                    for rt in adapter.tabs.values():
                        if rt.fsm.state not in (
                            TabState.EMERGENCY_STOP,
                            TabState.RECONCILIATION_REQUIRED,
                            TabState.BET_UNKNOWN,
                            TabState.CONFIG_STALE,
                        ):
                            try:
                                rt.fsm.transition(TabState.CONFIG_STALE)
                            except StateTransitionError:
                                pass
                return False

            has_in_flight = any(a.has_active_in_flight_bet() for a in self.adapters.values())
            applied, deferred = apply_hot_reload(
                current_bundle=self.config_bundle,
                incoming_bundle=bundle,
                has_active_in_flight_bet=has_in_flight,
            )
            if deferred:
                self.pending_bundle = bundle
                logger.info("Deferred progression policy v%d until in-flight bet settles", bundle.config_version)
                return True

            self.config_bundle = applied
            self.pending_bundle = None
            self.config_verified = True
            self.risk_manager.update_config(applied.effective_config)
            self.reconciler.save_config_version(applied.config_version)

            for provider_id, adapter in self.adapters.items():
                adapter.update_runtime_policies(
                    watchdog=applied.watchdog_config,
                    cold_wave_policy=applied.cold_wave_policy,
                )
                pcfg = applied.providers.get(provider_id)
                if pcfg is not None:
                    adapter.mode = pcfg.mode
                if not is_boot and adapter.provider_halted_state == TabState.CONFIG_STALE:
                    adapter.provider_halted_state = None
                if not is_boot:
                    incoming_proxy = self._resolve_provider_proxy_safe(provider_id, pcfg)
                    prev_fp = self._proxy_fingerprints.get(provider_id)
                    if prev_fp is not None and incoming_proxy.fingerprint() != prev_fp:
                        logger.info(
                            "Proxy config changed for %s (%s -> %s); queuing safe restart",
                            provider_id,
                            self._proxies.get(provider_id, ResolvedProxy("direct")).redacted_label(),
                            incoming_proxy.redacted_label(),
                        )
                        self._proxy_restart_pending.add(provider_id)
                        self._proxy_status[provider_id] = "restarting"
                        self._proxy_exit_info[provider_id] = "restarting"
                        if adapter.provider_halted_state is None:
                            adapter.provider_halted_state = TabState.PAUSED
                            self._proxy_paused_providers.add(provider_id)
                        for rt in adapter.tabs.values():
                            if rt.fsm.state in (TabState.OBSERVING, TabState.TRIGGER_READY):
                                try:
                                    rt.fsm.transition(TabState.PAUSED)
                                except StateTransitionError:
                                    pass
                        await self.maybe_apply_pending_proxy_restart(provider_id)
            return True

    def _resolve_provider_proxy_safe(
        self,
        provider_id: str,
        pcfg: ProviderRuntimeConfig | None = None,
    ) -> ResolvedProxy:
        env_proxy = self.env.proxy_by_provider.get(provider_id)
        try:
            resolved = resolve_provider_proxy(
                provider_id,
                pcfg.proxy if pcfg is not None else None,
                env_proxy,
            )
            return resolved
        except ValueError as exc:
            logger.error(
                "Invalid proxy config for %s (falling back to direct): %s",
                provider_id,
                redact_proxy_secrets(str(exc), (env_proxy or "",)),
            )
            self._proxy_status[provider_id] = "error"
            self._proxy_exit_info[provider_id] = "error"
            return ResolvedProxy(source="direct")

    def _provider_can_safely_restart(self, provider_id: str) -> bool:
        adapter = self.adapters.get(provider_id)
        if adapter is None:
            return True
        if adapter.has_active_in_flight_bet():
            return False
        for rt in adapter.tabs.values():
            if rt.active_ladder_id is not None or rt.active_bet is not None:
                return False
            if rt.fsm.state in (
                TabState.RISK_VALIDATION,
                TabState.BET_PENDING,
                TabState.BET_ACCEPTED,
                TabState.SETTLING,
                TabState.IN_LADDER,
                TabState.RECONCILING,
                TabState.BET_UNKNOWN,
            ):
                return False
        return True

    async def _check_proxy_exit_ip(
        self,
        provider_id: str,
        managed: Any,
        resolved: ResolvedProxy,
    ) -> tuple[str, str]:
        if not resolved.is_configured:
            return "direct", "direct"
        if not self._exit_ip_check_url:
            return "configured", f"configured:{resolved.source}"
        try:
            resp = await managed.context.request.get(self._exit_ip_check_url, timeout=8000)
            body = await resp.text()
            raw_ip = body.strip()
            if raw_ip.startswith("{"):
                import json

                parsed = json.loads(raw_ip)
                raw_ip = str(parsed.get("ip") or "")
            masked = mask_exit_ip(raw_ip)
            logger.info(
                "Proxy exit-IP check passed for %s via %s (masked=%s)",
                provider_id,
                resolved.redacted_label(),
                masked or "ok",
            )
            return "configured", f"configured:{masked}" if masked else "configured"
        except Exception as exc:
            logger.warning(
                "Proxy exit-IP check failed for %s via %s: %s",
                provider_id,
                resolved.redacted_label(),
                redact_proxy_secrets(str(exc), (resolved.password, resolved.username)),
            )
            return "error", "error"

    def _cancel_provider_watchdogs(self, provider_id: str) -> None:
        tasks = self._provider_watchdog_tasks.pop(provider_id, [])
        for task in tasks:
            task.cancel()

    def _start_provider_watchdogs(self, provider_id: str) -> None:
        adapter = self.adapters.get(provider_id)
        if adapter is None:
            return
        self._cancel_provider_watchdogs(provider_id)
        tasks: list[asyncio.Task[Any]] = []
        for rt in adapter.tabs.values():
            if rt.sniffer is not None:
                tasks.append(
                    asyncio.create_task(
                        rt.sniffer.run_watchdog(),
                        name=f"watchdog:{provider_id}:{rt.spec.game}",
                    )
                )
        self._provider_watchdog_tasks[provider_id] = tasks

    async def relaunch_provider_context(
        self,
        provider_id: str,
        *,
        resume_if_paused_by_proxy: bool = False,
    ) -> bool:
        """Close and relaunch ONLY one provider's isolated browser context using current resolved proxy."""
        adapter = self.adapters.get(provider_id)
        if adapter is None:
            return False
        pcfg = self.config_bundle.providers.get(provider_id) if self.config_bundle else None
        resolved = self._resolve_provider_proxy_safe(provider_id, pcfg)
        tabs = _build_provider_tabs(provider_id, self.env.mock_base_url, pcfg)
        game_2_name = tabs[1].game if len(tabs) > 1 else ""

        self._cancel_provider_watchdogs(provider_id)
        await self.pool.close_provider(provider_id)
        managed = await self.pool.launch_provider(
            ProviderBrowserConfig(
                provider=provider_id,
                user_data_dir=self.env.profiles_dir / provider_id,
                game_1=tabs[0].game,
                game_2=game_2_name,
                proxy=resolved.to_playwright_proxy(),
                headless=self.env.headless,
            )
        )
        adapter.attach_pages(managed.tab_1, managed.tab_2)

        nav_coros = [managed.tab_1.goto(tabs[0].url, wait_until="domcontentloaded")]
        if len(tabs) > 1 and managed.tab_2 is not None:
            nav_coros.append(managed.tab_2.goto(tabs[1].url, wait_until="domcontentloaded"))
        await asyncio.gather(*nav_coros)

        status_label, exit_info = await self._check_proxy_exit_ip(provider_id, managed, resolved)
        self._proxies[provider_id] = resolved
        self._proxy_fingerprints[provider_id] = resolved.fingerprint()
        self._proxy_status[provider_id] = status_label
        self._proxy_exit_info[provider_id] = exit_info

        if resume_if_paused_by_proxy and provider_id in self._proxy_paused_providers:
            self._proxy_paused_providers.discard(provider_id)
            if adapter.provider_halted_state == TabState.PAUSED:
                adapter.provider_halted_state = None
                for rt in adapter.tabs.values():
                    if rt.fsm.state == TabState.PAUSED and adapter.auth_ok and self.config_verified:
                        try:
                            rt.fsm.resume(
                                ResumeContext(
                                    auth_ok=adapter.auth_ok,
                                    config_verified=self.config_verified,
                                    manual_resume_approved=True,
                                )
                            )
                        except StateTransitionError:
                            pass

        self._start_provider_watchdogs(provider_id)
        return True

    async def maybe_apply_pending_proxy_restart(self, provider_id: str) -> bool:
        """Apply deferred proxy restart ONLY once no open ladder or in-flight bet exists on the provider."""
        async with self._proxy_restart_lock:
            if provider_id not in self._proxy_restart_pending:
                return False
            if not self._provider_can_safely_restart(provider_id):
                logger.info(
                    "Deferring proxy restart for %s while ladder/bet is still open",
                    provider_id,
                )
                return False
            try:
                ok = await self.relaunch_provider_context(
                    provider_id,
                    resume_if_paused_by_proxy=True,
                )
            except Exception as exc:
                self._proxy_status[provider_id] = "error"
                self._proxy_exit_info[provider_id] = "error"
                pcfg = self.config_bundle.providers.get(provider_id) if self.config_bundle else None
                secrets_tuple = (
                    (str((pcfg.proxy or {}).get("password") or "") if pcfg else ""),
                    (str((pcfg.proxy or {}).get("username") or "") if pcfg else ""),
                )
                logger.error(
                    "Proxy restart failed for %s: %s",
                    provider_id,
                    redact_proxy_secrets(str(exc), secrets_tuple),
                )
                return False
            if ok:
                self._proxy_restart_pending.discard(provider_id)
            return ok

    async def maybe_apply_all_pending_proxy_restarts(self) -> None:
        for pid in list(self._proxy_restart_pending):
            if self.login_sessions.has_active_session(pid):
                continue
            await self.maybe_apply_pending_proxy_restart(pid)

    def _get_active_or_resolved_proxy(self, provider_id: str) -> ResolvedProxy:
        if provider_id in self._proxies:
            return self._proxies[provider_id]
        pcfg = self.config_bundle.providers.get(provider_id) if self.config_bundle else None
        return self._resolve_provider_proxy_safe(provider_id, pcfg)

    async def _close_provider_for_login(self, provider_id: str) -> None:
        adapter = self.adapters.get(provider_id)
        if adapter is not None:
            if adapter.provider_halted_state is None:
                adapter.provider_halted_state = TabState.PAUSED
            for rt in adapter.tabs.values():
                if rt.fsm.state in (TabState.OBSERVING, TabState.TRIGGER_READY, TabState.AUTH_REQUIRED):
                    try:
                        rt.fsm.transition(TabState.PAUSED)
                    except StateTransitionError:
                        pass
        self._cancel_provider_watchdogs(provider_id)
        await self.pool.close_provider(provider_id)

    async def _verify_provider_after_login(self, provider_id: str) -> tuple[bool, str]:
        adapter = self.adapters.get(provider_id)
        if adapter is None:
            return False, "provider_not_initialized"
        g1 = adapter._game_priority[0]
        try:
            page = self.pool.get_page(provider_id, g1)
        except KeyError:
            return False, "tab_missing"
        shell_cfg = DEFAULT_PROVIDER_SHELLS[provider_id]
        shell = ProviderShell(
            shell_cfg,
            profile_dir=self.env.profiles_dir / provider_id,
            proxy_config=self._get_active_or_resolved_proxy(provider_id).to_playwright_proxy(),
        )
        logged_in = await shell.check_session_logged_in(page)
        if not logged_in:
            adapter.auth_ok = False
            adapter.provider_halted_state = TabState.AUTH_REQUIRED
            return False, "auth_wall_still_visible"
        adapter.auth_ok = True
        currency_note = "logged_in"
        try:
            cur = await shell.assert_currency_ngn(page)
            currency_note = f"logged_in currency={cur}"
        except Exception:
            currency_note = "logged_in (currency_unverified)"
        if adapter.provider_halted_state in (TabState.AUTH_REQUIRED, TabState.PAUSED):
            adapter.provider_halted_state = None
            for rt in adapter.tabs.values():
                if rt.fsm.state in (TabState.PAUSED, TabState.AUTH_REQUIRED) and self.config_verified:
                    try:
                        rt.fsm.resume(
                            ResumeContext(
                                auth_ok=True,
                                config_verified=self.config_verified,
                                manual_resume_approved=True,
                            )
                        )
                    except StateTransitionError:
                        pass
        return True, currency_note

    def _build_risk_snapshot(self, _provider_id: str) -> FleetRiskSnapshot:
        boot_locked_set = set(self.reconciler.boot_locked_providers())
        providers_snap: list[ProviderRiskSnapshot] = []
        active_ladders: list[ActiveLadderSnapshot] = []
        for pid, adapter in self.adapters.items():
            rt_unresolved = self.reconciler.runtime_unresolved_count(pid)
            boot_locked = pid in boot_locked_set
            tab_reconcile = any(
                rt.fsm.state in (TabState.BET_UNKNOWN, TabState.RECONCILIATION_REQUIRED)
                for rt in adapter.tabs.values()
            )
            has_reconciliation = (
                boot_locked
                or rt_unresolved > 0
                or tab_reconcile
                or adapter.provider_halted_state == TabState.RECONCILIATION_REQUIRED
            )
            unresolved_count = rt_unresolved + (1 if (boot_locked and rt_unresolved == 0) else 0)
            has_bet_unknown = self.journal.has_unknown_journal_entry(pid) or any(
                rt.fsm.state == TabState.BET_UNKNOWN for rt in adapter.tabs.values()
            )
            providers_snap.append(
                ProviderRiskSnapshot(
                    provider_id=pid,
                    settled_daily_pnl_ngn=adapter.daily_pnl_ngn,
                    unresolved_journal_count=unresolved_count,
                    has_reconciliation_required=has_reconciliation,
                    has_bet_unknown=has_bet_unknown,
                    auth_ok=adapter.auth_ok,
                    mode=adapter.mode,
                )
            )
            for game, rt in adapter.tabs.items():
                if rt.active_ladder_id is not None and rt.current_step >= 1:
                    active_ladders.append(
                        ActiveLadderSnapshot(
                            provider_id=pid,
                            game_id=game,
                            current_step=rt.current_step,
                            already_staked_ngn=rt.ladder_total_staked_ngn,
                            active_unsettled_stake_ngn=(
                                rt.active_bet.stake_ngn if rt.active_bet is not None else Decimal("0.00")
                            ),
                            ladder_id=rt.active_ladder_id,
                        )
                    )
        return FleetRiskSnapshot(
            trading_day=self.risk_manager.effective.trading_day(),
            providers=tuple(providers_snap),
            active_ladders=tuple(active_ladders),
            config_verified=self.config_verified,
            emergency_stopped=self.reconciler.is_emergency_stopped(),
        )

    async def _on_provider_alert(
        self,
        provider: str,
        game: str,
        state: TabState,
        reason: str,
        jpeg: bytes | None,
    ) -> None:
        trigger_reason = (
            "CAPTCHA"
            if state == TabState.AUTH_REQUIRED
            else "STOP_LOSS"
            if state in (TabState.SLICE_LOCKED, TabState.FLEET_LOCKED)
            else "ERROR"
        )
        if jpeg is not None:
            await self.snapshots.capture_and_upload(
                provider=provider,
                game=game,
                trigger_reason=trigger_reason,
                jpeg_bytes=jpeg,
            )
        await self.ably.publish_event(
            state.value,
            {"provider": provider, "game": game, "state": state.value, "reason": reason},
        )

    async def _on_provider_event(self, event_name: str, data: dict[str, Any]) -> None:
        await self.ably.publish_event(event_name, data)

    async def _on_multiplier_tick(
        self,
        provider: str,
        game: str,
        round_id: str,
        multiplier: Decimal,
        state: TabState,
        ws_age_sec: Decimal,
    ) -> None:
        await self.ably.publish_multiplier_tick(
            provider=provider,
            game=game,
            round_id=round_id,
            multiplier=str(multiplier),
            state=state.value,
            ws_age_sec=str(ws_age_sec),
        )

    async def _on_auto_snapshot(self, provider: str, game: str, reason: str) -> None:
        await self.snapshots.capture_and_upload(provider=provider, game=game, trigger_reason=reason)

    async def _init_browsers_and_adapters(self) -> None:
        assert self.boot_state is not None
        adapter_cls_map = {
            "bcgame": BcGameAdapter,
            "football": FootballAdapter,
            "ilotbet": IlotBetAdapter,
        }
        default_provider_cfgs: dict[str, ProviderRuntimeConfig] = {
            "bcgame": ProviderRuntimeConfig("bcgame", True, ProviderMode.OBSERVE_ONLY, "crash", ""),
            "football": ProviderRuntimeConfig("football", True, ProviderMode.OBSERVE_ONLY, "super_hero", "aviator"),
            "ilotbet": ProviderRuntimeConfig("ilotbet", True, ProviderMode.OBSERVE_ONLY, "best_aviator", "aviator"),
        }
        provider_cfgs = self.config_bundle.providers if self.config_bundle else default_provider_cfgs

        for pid in ("bcgame", "football", "ilotbet"):
            pcfg = provider_cfgs.get(pid, default_provider_cfgs[pid])
            if not pcfg.enabled:
                continue
            try:
                tabs = _build_provider_tabs(pid, self.env.mock_base_url, pcfg)
                game_2_name = tabs[1].game if len(tabs) > 1 else ""
                resolved_proxy = self._resolve_provider_proxy_safe(pid, pcfg)
                managed = await self.pool.launch_provider(
                    ProviderBrowserConfig(
                        provider=pid,
                        user_data_dir=self.env.profiles_dir / pid,
                        game_1=tabs[0].game,
                        game_2=game_2_name,
                        proxy=resolved_proxy.to_playwright_proxy(),
                        headless=self.env.headless,
                    )
                )
                adapter_cls = adapter_cls_map[pid]
                adapter = adapter_cls(
                    tabs=tabs,
                    mode=pcfg.mode,
                    db=self.db,
                    risk_manager=self.risk_manager,
                    wallet_lock=self.wallet_lock,
                    watchdog=self.watchdog,
                    cold_wave_policy=(
                        self.config_bundle.cold_wave_policy if self.config_bundle else ColdWavePolicy()
                    ),
                    journal=self.journal,
                    outbox=self.outbox,
                    risk_snapshot_builder=self._build_risk_snapshot,
                    capture_jpeg=self.pool.capture_jpeg,
                    on_alert=self._on_provider_alert,
                    on_event=self._on_provider_event,
                    on_multiplier_tick=self._on_multiplier_tick,
                    on_auto_snapshot=self._on_auto_snapshot,
                )
                adapter.attach_pages(managed.tab_1, managed.tab_2)
                self.adapters[pid] = adapter

                # Apply boot safety gates BEFORE navigating/opening live rounds
                if self.boot_state.emergency_stopped:
                    adapter.provider_halted_state = TabState.EMERGENCY_STOP
                    for rt in adapter.tabs.values():
                        if rt.fsm.state != TabState.EMERGENCY_STOP:
                            rt.fsm.transition(TabState.EMERGENCY_STOP)
                elif pid in self.boot_state.locked_providers:
                    adapter.provider_halted_state = TabState.RECONCILIATION_REQUIRED
                    for rt in adapter.tabs.values():
                        if rt.fsm.state != TabState.RECONCILIATION_REQUIRED:
                            rt.fsm.transition(TabState.RECONCILIATION_REQUIRED)
                elif not self.config_verified:
                    adapter.provider_halted_state = TabState.CONFIG_STALE
                    for rt in adapter.tabs.values():
                        if rt.fsm.state != TabState.CONFIG_STALE:
                            rt.fsm.transition(TabState.CONFIG_STALE)

                # Navigate strictly the configured tabs
                nav_coros = [managed.tab_1.goto(tabs[0].url, wait_until="domcontentloaded")]
                if len(tabs) > 1 and managed.tab_2 is not None:
                    nav_coros.append(managed.tab_2.goto(tabs[1].url, wait_until="domcontentloaded"))
                await asyncio.gather(*nav_coros, return_exceptions=True)

                status_label, exit_info = await self._check_proxy_exit_ip(pid, managed, resolved_proxy)
                self._proxies[pid] = resolved_proxy
                self._proxy_fingerprints[pid] = resolved_proxy.fingerprint()
                if self._proxy_status.get(pid) != "error":
                    self._proxy_status[pid] = status_label
                    self._proxy_exit_info[pid] = exit_info
            except Exception as exc:
                logger.error("Boot launch failed for %s (continuing other providers): %s", pid, exc)

    async def _launch_single_provider(
        self,
        pid: str,
        *,
        game_1: str | None = None,
        game_2: str | None = None,
    ) -> dict[str, Any]:
        """Launch or reload one isolated provider browser with the selected games and start streaming odds."""
        adapter_cls_map = {
            "bcgame": BcGameAdapter,
            "football": FootballAdapter,
            "ilotbet": IlotBetAdapter,
        }
        if pid not in adapter_cls_map:
            raise ValueError(f"unsupported_provider:{pid}")

        default_g1 = {"bcgame": "crash", "football": "super_hero", "ilotbet": "best_aviator"}[pid]
        default_g2 = "" if pid == "bcgame" else "aviator"
        existing_pcfg = self.config_bundle.providers.get(pid) if self.config_bundle else None
        resolved_g1 = (game_1 if game_1 is not None else (existing_pcfg.game_1 if existing_pcfg else default_g1)).strip() or default_g1
        resolved_g2 = (game_2 if game_2 is not None else (existing_pcfg.game_2 if existing_pcfg else default_g2)).strip()
        mode = existing_pcfg.mode if existing_pcfg else ProviderMode.OBSERVE_ONLY
        pcfg = ProviderRuntimeConfig(
            provider=pid,
            enabled=True,
            mode=mode,
            game_1=resolved_g1,
            game_2=resolved_g2,
            proxy=existing_pcfg.proxy if existing_pcfg else None,
        )

        # Cancel any existing watchdogs & close old context cleanly before relaunching
        self._cancel_provider_watchdogs(pid)
        await self.pool.close_provider(pid)

        tabs = _build_provider_tabs(pid, self.env.mock_base_url, pcfg)
        game_2_name = tabs[1].game if len(tabs) > 1 else ""
        resolved_proxy = self._resolve_provider_proxy_safe(pid, pcfg)
        managed = await self.pool.launch_provider(
            ProviderBrowserConfig(
                provider=pid,
                user_data_dir=self.env.profiles_dir / pid,
                game_1=tabs[0].game,
                game_2=game_2_name,
                proxy=resolved_proxy.to_playwright_proxy(),
                headless=self.env.headless,
            )
        )
        adapter_cls = adapter_cls_map[pid]
        adapter = adapter_cls(
            tabs=tabs,
            mode=pcfg.mode,
            db=self.db,
            risk_manager=self.risk_manager,
            wallet_lock=self.wallet_lock,
            watchdog=self.watchdog,
            cold_wave_policy=(
                self.config_bundle.cold_wave_policy if self.config_bundle else ColdWavePolicy()
            ),
            journal=self.journal,
            outbox=self.outbox,
            risk_snapshot_builder=self._build_risk_snapshot,
            capture_jpeg=self.pool.capture_jpeg,
            on_alert=self._on_provider_alert,
            on_event=self._on_provider_event,
            on_multiplier_tick=self._on_multiplier_tick,
            on_auto_snapshot=self._on_auto_snapshot,
        )
        adapter.attach_pages(managed.tab_1, managed.tab_2)
        self.adapters[pid] = adapter

        if self.boot_state and self.boot_state.emergency_stopped:
            adapter.provider_halted_state = TabState.EMERGENCY_STOP
            for rt in adapter.tabs.values():
                if rt.fsm.state != TabState.EMERGENCY_STOP:
                    rt.fsm.transition(TabState.EMERGENCY_STOP)
        elif self.boot_state and pid in self.boot_state.locked_providers:
            adapter.provider_halted_state = TabState.RECONCILIATION_REQUIRED
            for rt in adapter.tabs.values():
                if rt.fsm.state != TabState.RECONCILIATION_REQUIRED:
                    rt.fsm.transition(TabState.RECONCILIATION_REQUIRED)
        elif not self.config_verified:
            adapter.provider_halted_state = TabState.CONFIG_STALE
            for rt in adapter.tabs.values():
                if rt.fsm.state != TabState.CONFIG_STALE:
                    rt.fsm.transition(TabState.CONFIG_STALE)

        nav_coros = [managed.tab_1.goto(tabs[0].url, wait_until="domcontentloaded")]
        if len(tabs) > 1 and managed.tab_2 is not None:
            nav_coros.append(managed.tab_2.goto(tabs[1].url, wait_until="domcontentloaded"))
        await asyncio.gather(*nav_coros, return_exceptions=True)

        status_label, exit_info = await self._check_proxy_exit_ip(pid, managed, resolved_proxy)
        self._proxies[pid] = resolved_proxy
        self._proxy_fingerprints[pid] = resolved_proxy.fingerprint()
        if self._proxy_status.get(pid) != "error":
            self._proxy_status[pid] = status_label
            self._proxy_exit_info[pid] = exit_info

        # Start WS watchdogs immediately so odds start streaming & saving to DB right away
        self._start_provider_watchdogs(pid)

        # Auto-inspect the real browser right after launch so balance, login status & panel readiness update live
        if not self.env.mock_base_url:
            await asyncio.sleep(2.0)
        for gname in adapter._game_priority:
            try:
                await adapter.setup_tab_panel(gname)
            except Exception as exc:
                logger.debug("Initial panel auto-check skipped for %s/%s: %s", pid, gname, exc)

        return {
            "provider": pid,
            "launched": True,
            "games": [t.game for t in tabs],
            "tabs": {g: adapter.get_tab_telemetry(g) for g in adapter.tabs},
        }

    async def _stop_single_provider(self, pid: str, *, force: bool = False) -> dict[str, Any]:
        """Gracefully close one provider browser and free RAM."""
        adapter = self.adapters.get(pid)
        if adapter is not None and not force and not self._provider_can_safely_restart(pid):
            raise RuntimeError("open_ladder_requires_force")
        self._cancel_provider_watchdogs(pid)
        await self.pool.close_provider(pid)
        if adapter is not None:
            adapter.provider_halted_state = TabState.PAUSED
            for rt in adapter.tabs.values():
                rt.browser_running = False
                rt.game_open = False
                rt.panel_ready = False
                rt.panel_config_version = None
                rt.auth_verified = False
                rt.balance_verified = False
                rt.panel_status = "STOPPED"
                rt.panel_detail = "Browser stopped by operator."
                if rt.fsm.state not in (
                    TabState.EMERGENCY_STOP,
                    TabState.RECONCILIATION_REQUIRED,
                    TabState.BET_UNKNOWN,
                    TabState.PAUSED,
                ):
                    try:
                        rt.fsm.transition(TabState.PAUSED)
                    except StateTransitionError:
                        pass
        return {"provider": pid, "stopped": True}

    def build_heartbeat_payload(self, status: str = "ONLINE") -> dict[str, Any]:
        vm = psutil.virtual_memory()
        disk = psutil.disk_usage("/")
        accounts: list[dict[str, Any]] = []
        for pid, adapter in self.adapters.items():
            g1 = adapter._game_priority[0]
            g2 = adapter._game_priority[1] if len(adapter._game_priority) > 1 else ""
            rt1 = adapter.tabs[g1]
            rt2 = adapter.tabs.get(g2) if g2 else None
            ws1 = str(rt1.sniffer.status.ws_frame_age_sec()) if rt1.sniffer else None
            ws2 = str(rt2.sniffer.status.ws_frame_age_sec()) if (rt2 and rt2.sniffer) else None
            # Prefer highest-severity halt state if provider is halted
            tab_state = (
                adapter.provider_halted_state.value
                if adapter.provider_halted_state is not None
                else rt1.fsm.state.value
            )
            exit_info = self._proxy_exit_info.get(pid) or self._proxy_status.get(pid) or (
                "direct" if not self.env.proxy_by_provider.get(pid) else "configured"
            )
            tab_telemetry = {g: adapter.get_tab_telemetry(g) for g in adapter._game_priority}
            accounts.append(
                {
                    "provider": pid,
                    "mode": adapter.mode.value,
                    "tab1_game": g1,
                    "tab2_game": g2,
                    "auth_ok": adapter.auth_ok,
                    "proxy_exit_ip": exit_info[:64],
                    "balance_ngn": str(adapter.balance_ngn),
                    "daily_pnl_ngn": str(adapter.daily_pnl_ngn),
                    "active_step": max((rt.current_step for rt in adapter.tabs.values()), default=0),
                    "state": tab_state,
                    "tab1_ws_age_sec": ws1,
                    "tab2_ws_age_sec": ws2,
                    "tab_telemetry_json": tab_telemetry,
                }
            )
        return {
            "worker_id": self.env.worker_id,
            "hostname": self._hostname,
            "git_commit": self.env.git_commit,
            "config_version": self.config_bundle.config_version if self.config_bundle else 0,
            "status": status,
            "cpu_pct": f"{psutil.cpu_percent(interval=None):.2f}",
            "ram_used_mb": int(vm.used / (1024 * 1024)),
            "disk_used_pct": f"{disk.percent:.2f}",
            "uptime_sec": int(max(0.0, time.monotonic() - self._started_monotonic)),
            "is_emergency_stopped": self.reconciler.is_emergency_stopped(),
            "accounts": accounts,
        }

    async def send_heartbeat_once(self) -> None:
        try:
            resp = await self.django.send_heartbeat(self.build_heartbeat_payload())
            active_ver = resp.get("active_config_version")
            if (
                active_ver is not None
                and self.config_bundle is not None
                and int(active_ver) != self.config_bundle.config_version
            ):
                await self.sync_remote_config()
        except DjangoClientError as exc:
            logger.warning("Heartbeat failed: %s", exc)

    async def flush_outbox_once(self) -> int:
        events = self.outbox.claim_unsynced_batch(limit=self.env.outbox_batch_limit)
        if not events:
            return 0
        payload_items = [
            {
                "event_id": ev.event_id,
                "event_type": ev.event_type,
                "payload": ev.payload,
            }
            for ev in events
        ]
        try:
            acked = await self.django.flush_outbox_batch(self.env.worker_id, payload_items)
            return self.outbox.mark_synced(acked)
        except DjangoClientError as exc:
            logger.warning("Outbox flush failed (%d events queued): %s", len(events), exc)
            self.outbox.record_failure(
                [ev.event_id for ev in events],
                backoff_sec=self.env.outbox_backoff_sec,
            )
            return 0

    async def handle_command(self, cmd: dict[str, Any]) -> tuple[str, dict[str, Any]]:
        ctype = str(cmd.get("command_type") or "").upper()
        payload = cmd.get("payload") or cmd.get("payload_json") or {}

        if ctype == "PING_WORKER":
            return "ACKED", {
                "pong": True,
                "worker_id": self.env.worker_id,
                "config_version": self.config_bundle.config_version if self.config_bundle else 0,
                "emergency_stopped": self.reconciler.is_emergency_stopped(),
            }

        if ctype == "CAPTURE_SNAPSHOT":
            uploaded_ids: list[int] = []
            target_provider = str(payload.get("provider") or "").strip()
            target_game = str(payload.get("game") or "").strip()
            all_tabs = bool(payload.get("all_tabs", not target_provider))
            for pid, adapter in self.adapters.items():
                if not all_tabs and pid != target_provider:
                    continue
                for gname in adapter.tabs:
                    if target_game and gname != target_game:
                        continue
                    res = await self.snapshots.capture_and_upload(
                        provider=pid,
                        game=gname,
                        trigger_reason="MANUAL",
                    )
                    if res and res.get("id") is not None:
                        uploaded_ids.append(int(res["id"]))
            return "ACKED", {"snapshot_ids": uploaded_ids, "count": len(uploaded_ids)}

        if ctype == "FORCE_FLEET_PAUSE":
            for adapter in self.adapters.values():
                for rt in adapter.tabs.values():
                    if rt.fsm.state not in (TabState.EMERGENCY_STOP, TabState.RECONCILIATION_REQUIRED, TabState.BET_UNKNOWN, TabState.PAUSED):
                        try:
                            rt.fsm.transition(TabState.PAUSED)
                        except StateTransitionError:
                            pass
            await self.send_heartbeat_once()
            return "ACKED", {"paused": True}

        if ctype == "PAUSE_ACCOUNT":
            pid = str(payload.get("provider") or "")
            adapter = self.adapters.get(pid)
            if adapter is None:
                return "REJECTED", {"reason": f"unknown_provider:{pid}"}
            for rt in adapter.tabs.values():
                if rt.fsm.state != TabState.PAUSED:
                    try:
                        rt.fsm.transition(TabState.PAUSED)
                    except StateTransitionError:
                        pass
            await self.send_heartbeat_once()
            return "ACKED", {"provider": pid, "paused": True}

        if ctype == "PAUSE_SINGLE_TAB":
            pid = str(payload.get("provider") or "")
            game = str(payload.get("game") or "")
            adapter = self.adapters.get(pid)
            if adapter is None or game not in adapter.tabs:
                return "REJECTED", {"reason": f"unknown_tab:{pid}/{game}"}
            rt = adapter.tabs[game]
            try:
                if rt.fsm.state != TabState.PAUSED:
                    rt.fsm.transition(TabState.PAUSED)
            except StateTransitionError as exc:
                return "REJECTED", {"reason": str(exc)}
            await self.send_heartbeat_once()
            return "ACKED", {"provider": pid, "game": game, "paused": True}

        if ctype == "RESET_TAB_STEP":
            pid = str(payload.get("provider") or "")
            game = str(payload.get("game") or "")
            adapter = self.adapters.get(pid)
            if adapter is None or game not in adapter.tabs:
                return "REJECTED", {"reason": f"unknown_tab:{pid}/{game}"}
            rt = adapter.tabs[game]
            if rt.active_bet is not None or rt.fsm.state in (TabState.BET_UNKNOWN, TabState.RECONCILIATION_REQUIRED):
                return "REJECTED", {"reason": "cannot_reset_with_active_or_unresolved_bet"}
            rt.current_step = 0
            rt.pending_trigger = None
            rt.ladder_total_staked_ngn = Decimal("0.00")
            await self.send_heartbeat_once()
            return "ACKED", {"provider": pid, "game": game, "step": 0}

        if ctype == "EMERGENCY_STOP":
            reason = str(payload.get("reason") or "remote_command")
            self.reconciler.set_emergency_stop(True, reason=reason)
            for adapter in self.adapters.values():
                adapter.provider_halted_state = TabState.EMERGENCY_STOP
                for rt in adapter.tabs.values():
                    if rt.fsm.state != TabState.EMERGENCY_STOP:
                        try:
                            rt.fsm.transition(TabState.EMERGENCY_STOP)
                        except StateTransitionError:
                            pass
            await self.ably.publish_event("EMERGENCY_STOP", {"reason": reason})
            await self.send_heartbeat_once()
            return "ACKED", {"emergency_stop": True}

        if ctype == "SET_MODE":
            pid = str(payload.get("provider") or "")
            raw_mode = str(payload.get("mode") or "").upper()
            adapter = self.adapters.get(pid)
            if adapter is None:
                return "REJECTED", {"reason": f"unknown_provider:{pid}"}
            try:
                adapter.mode = ProviderMode(raw_mode)
            except ValueError:
                return "REJECTED", {"reason": f"invalid_mode:{raw_mode}"}
            await self.send_heartbeat_once()
            return "ACKED", {"provider": pid, "mode": adapter.mode.value}

        if ctype == "RESUME":
            pid = str(payload.get("provider") or "").strip()
            game = str(payload.get("game") or "").strip()
            manual_ok = bool(payload.get("manual_resume_approved", False))
            clear_estop = bool(payload.get("clear_emergency_stop", False))
            targets = [self.adapters[pid]] if pid in self.adapters else list(self.adapters.values())
            if pid and pid not in self.adapters:
                return "REJECTED", {"reason": f"unknown_provider:{pid}"}
            if game and pid and game not in self.adapters[pid].tabs:
                return "REJECTED", {"reason": f"unknown_tab:{pid}/{game}"}

            # Optionally clear Emergency Stop only if explicitly approved AND no reconciliation/UNKNOWN blockers
            estop_cleared = False
            if clear_estop and manual_ok and self.reconciler.is_emergency_stopped():
                rec_blockers = [
                    f"{a.provider_id}"
                    for a in targets
                    if (
                        self.reconciler.build_resume_blockers(a.provider_id)["has_unresolved_reconciliation"]
                        or self.reconciler.build_resume_blockers(a.provider_id)["has_bet_unknown"]
                    )
                ]
                if rec_blockers:
                    return "REJECTED", {"reason": f"unresolved_reconciliation:{','.join(rec_blockers)}"}
                self.reconciler.set_emergency_stop(False, reason="cleared_by_dashboard_resume")
                estop_cleared = True

            blocked_reasons: list[str] = []
            for adapter in targets:
                blockers = self.reconciler.build_resume_blockers(adapter.provider_id)
                ctx = ResumeContext(
                    emergency_stopped=blockers["emergency_stopped"],
                    has_unresolved_reconciliation=blockers["has_unresolved_reconciliation"],
                    has_bet_unknown=blockers["has_bet_unknown"],
                    auth_ok=adapter.auth_ok,
                    config_verified=self.config_verified,
                    manual_resume_approved=manual_ok,
                )
                tabs_to_check = [adapter.tabs[game]] if (game and game in adapter.tabs) else list(adapter.tabs.values())
                for rt in tabs_to_check:
                    try:
                        validate_resume(rt.fsm.state, ctx)
                    except StateTransitionError as exc:
                        blocked_reasons.append(f"{adapter.provider_id}/{rt.spec.game}: {exc}")

            if blocked_reasons:
                return "REJECTED", {"reason": "; ".join(blocked_reasons)}

            for adapter in targets:
                tabs_to_resume = [adapter.tabs[game]] if (game and game in adapter.tabs) else list(adapter.tabs.values())
                for rt in tabs_to_resume:
                    if rt.fsm.state != TabState.OBSERVING:
                        rt.fsm.resume(
                            ResumeContext(
                                auth_ok=adapter.auth_ok,
                                config_verified=self.config_verified,
                                manual_resume_approved=manual_ok,
                            )
                        )
                if not any(rt.fsm.state in (TabState.PAUSED, TabState.EMERGENCY_STOP) for rt in adapter.tabs.values()):
                    adapter.provider_halted_state = None
            await self.send_heartbeat_once()
            return "ACKED", {"resumed": True, "emergency_stop_cleared": estop_cleared, "provider": pid or "all", "game": game or "all"}

        if ctype == "CONFIG_UPDATED":
            ok = await self.sync_remote_config()
            return ("ACKED", {"config_version": self.config_bundle.config_version if self.config_bundle else 0}) if ok else ("REJECTED", {"reason": "config_sync_failed"})

        if ctype == "START_LOGIN_SESSION":
            pid = str(payload.get("provider") or "").strip().lower()
            session_id = str(payload.get("session_id") or "").strip()
            force_pause = bool(payload.get("force_pause", False))
            if not pid or not session_id:
                return "REJECTED", {"reason": "missing_provider_or_session_id"}
            if not force_pause and not self._provider_can_safely_restart(pid):
                return "REJECTED", {"reason": "open_ladder_requires_force_pause"}
            try:
                res = await self.login_sessions.start_session(session_id=session_id, provider=pid)
                return "ACKED", res
            except Exception as exc:
                return "REJECTED", {"reason": str(exc)[:200]}

        if ctype == "STOP_LOGIN_SESSION":
            pid = str(payload.get("provider") or "").strip().lower()
            session_id = str(payload.get("session_id") or "").strip() or None
            if not pid:
                return "REJECTED", {"reason": "missing_provider"}
            stopped = await self.login_sessions.stop_session(
                provider=pid,
                session_id=session_id,
                final_status="CLOSED",
                note="closed by operator",
            )
            return "ACKED", {"provider": pid, "stopped": stopped}

        if ctype == "LAUNCH_BROWSERS":
            raw_targets = payload.get("providers") or []
            stop_unselected = bool(payload.get("stop_unselected", False))
            if not isinstance(raw_targets, list) or not raw_targets:
                return "REJECTED", {"reason": "select_at_least_one_provider"}

            parsed_targets: list[tuple[str, str | None, str | None]] = []
            selected_ids: set[str] = set()
            for item in raw_targets:
                if isinstance(item, str):
                    pid = item.strip().lower()
                    g1 = g2 = None
                elif isinstance(item, dict):
                    pid = str(item.get("provider") or "").strip().lower()
                    g1 = str(item["game_1"]).strip() if "game_1" in item and item["game_1"] is not None else None
                    g2 = str(item["game_2"]).strip() if "game_2" in item and item["game_2"] is not None else None
                else:
                    continue
                if pid in ("bcgame", "football", "ilotbet") and pid not in selected_ids:
                    selected_ids.add(pid)
                    parsed_targets.append((pid, g1, g2))

            if not parsed_targets:
                return "REJECTED", {"reason": "no_valid_providers_selected"}

            results: dict[str, Any] = {}
            stopped_ids: list[str] = []
            if stop_unselected:
                for existing_pid in list(self.adapters.keys()):
                    if existing_pid not in selected_ids:
                        try:
                            await self._stop_single_provider(existing_pid)
                            stopped_ids.append(existing_pid)
                        except Exception as exc:
                            results[existing_pid] = {"stopped": False, "error": str(exc)[:160]}

            for pid, g1, g2 in parsed_targets:
                try:
                    results[pid] = await self._launch_single_provider(pid, game_1=g1, game_2=g2)
                except Exception as exc:
                    logger.error("LAUNCH_BROWSERS failed for %s: %s", pid, exc)
                    results[pid] = {"provider": pid, "launched": False, "error": str(exc)[:200]}

            await self.send_heartbeat_once()
            ok_any = any(bool(v.get("launched")) for v in results.values())
            return (
                ("ACKED" if ok_any else "REJECTED"),
                {"results": results, "stopped_unselected": stopped_ids},
            )

        if ctype == "STOP_PROVIDER":
            pid = str(payload.get("provider") or "").strip().lower()
            force = bool(payload.get("force", False))
            if pid not in ("bcgame", "football", "ilotbet"):
                return "REJECTED", {"reason": f"unknown_provider:{pid}"}
            try:
                res = await self._stop_single_provider(pid, force=force)
            except Exception as exc:
                return "REJECTED", {"reason": str(exc)[:200]}
            await self.send_heartbeat_once()
            return "ACKED", res

        if ctype == "SETUP_PANELS":
            if bool(payload.get("sync_config", True)):
                await self.sync_remote_config()
            target_pid = str(payload.get("provider") or "").strip().lower()
            target_ids = [target_pid] if target_pid else list(self.adapters.keys())
            if target_pid and target_pid not in self.adapters:
                return "REJECTED", {"reason": f"provider_not_running:{target_pid}"}
            report: dict[str, Any] = {}
            for pid in target_ids:
                adapter = self.adapters[pid]
                tab_reports: dict[str, Any] = {}
                for gname in adapter._game_priority:
                    tab_reports[gname] = await adapter.setup_tab_panel(gname)
                report[pid] = {
                    "auth_ok": adapter.auth_ok,
                    "balance_ngn": str(adapter.balance_ngn),
                    "tabs": tab_reports,
                }
            await self.send_heartbeat_once()
            return "ACKED", {
                "config_version": self.config_bundle.config_version if self.config_bundle else 0,
                "report": report,
            }

        if ctype == "START_WORKING":
            raw_pids = payload.get("providers") or []
            if isinstance(raw_pids, list) and raw_pids:
                target_ids = [str(p).strip().lower() for p in raw_pids if str(p).strip().lower() in self.adapters]
            else:
                target_ids = list(self.adapters.keys())
            if not target_ids:
                return "REJECTED", {"reason": "no_running_browsers"}

            if not self.config_verified:
                return "REJECTED", {"reason": "config_not_verified"}
            if self.reconciler.is_emergency_stopped():
                return "REJECTED", {"reason": "emergency_stop_active"}

            started: list[str] = []
            blocked: list[str] = []
            for pid in target_ids:
                adapter = self.adapters[pid]
                blockers = self.reconciler.build_resume_blockers(pid)
                if blockers["has_unresolved_reconciliation"] or blockers["has_bet_unknown"]:
                    blocked.append(f"{pid}:reconciliation_required")
                    continue
                if not any(rt.browser_running for rt in adapter.tabs.values()):
                    blocked.append(f"{pid}:browser_stopped")
                    continue
                if not adapter.auth_ok:
                    blocked.append(f"{pid}:auth_required")
                    continue

                pcfg = self.config_bundle.providers.get(pid) if self.config_bundle else None
                if pcfg is not None:
                    adapter.mode = pcfg.mode
                adapter.provider_halted_state = None
                for rt in adapter.tabs.values():
                    if not rt.browser_running:
                        continue
                    if rt.fsm.state != TabState.OBSERVING:
                        try:
                            rt.fsm.resume(
                                ResumeContext(
                                    auth_ok=adapter.auth_ok,
                                    config_verified=self.config_verified,
                                    manual_resume_approved=bool(payload.get("manual_resume_approved", True)),
                                )
                            )
                        except StateTransitionError as exc:
                            blocked.append(f"{pid}/{rt.spec.game}:{exc}")
                started.append(pid)

            await self.send_heartbeat_once()
            if not started:
                return "REJECTED", {"started": started, "blocked": blocked, "reason": "; ".join(blocked) or "none_started"}
            return "ACKED", {"started": started, "blocked": blocked}

        return "REJECTED", {"reason": f"unsupported_command:{ctype}"}

    async def _heartbeat_loop(self) -> None:
        while not self._stop_event.is_set():
            await self.maybe_apply_all_pending_proxy_restarts()
            await self.send_heartbeat_once()
            try:
                await asyncio.wait_for(self._stop_event.wait(), timeout=self.watchdog.heartbeat_interval_sec)
            except asyncio.TimeoutError:
                continue

    async def _outbox_loop(self) -> None:
        while not self._stop_event.is_set():
            await self.flush_outbox_once()
            try:
                await asyncio.wait_for(self._stop_event.wait(), timeout=self.env.outbox_flush_interval_sec)
            except asyncio.TimeoutError:
                continue

    async def _command_poll_loop(self) -> None:
        """Reliable REST fallback polling for pending commands (supplements Ably push)."""
        while not self._stop_event.is_set():
            try:
                commands = await self.django.fetch_pending_commands(self.env.worker_id)
                for cmd in commands:
                    await self.ably.process_command(cmd)
            except DjangoClientError as exc:
                logger.debug("Command poll failed: %s", exc)
            try:
                await asyncio.wait_for(self._stop_event.wait(), timeout=self.env.command_poll_interval_sec)
            except asyncio.TimeoutError:
                continue

    async def start(self) -> None:
        # 1. Boot reconciliation gate BEFORE opening any betting loop
        self.boot_state = self.reconciler.run_boot_gate()
        # 2. Fetch remote policy (fail-closed CONFIG_STALE if unreachable)
        await self.sync_remote_config(is_boot=True)
        # 3. Launch 3 isolated persistent Apostate browsers + adapters
        await self._init_browsers_and_adapters()
        # 4. Connect Ably Realtime + Presence
        await self.ably.start(
            on_command=self.handle_command,
            on_config_updated=lambda _data: self.sync_remote_config(),
            presence_data={
                "git_commit": self.env.git_commit,
                "config_version": self.config_bundle.config_version if self.config_bundle else 0,
                "emergency_stopped": self.boot_state.emergency_stopped,
            },
        )
        # 5. Send immediate boot heartbeat & outbox flush (e.g., reconciliation alerts)
        await self.flush_outbox_once()
        await self.send_heartbeat_once()

        # 6. Start background tasks
        self._bg_tasks = [
            asyncio.create_task(self._heartbeat_loop(), name="heartbeat"),
            asyncio.create_task(self._outbox_loop(), name="outbox"),
            asyncio.create_task(self._command_poll_loop(), name="command_poll"),
        ]
        for pid in list(self.adapters.keys()):
            self._start_provider_watchdogs(pid)

    async def run_forever(self) -> None:
        await self.start()
        try:
            await self._stop_event.wait()
        finally:
            await self.shutdown()

    async def shutdown(self) -> None:
        self._stop_event.set()
        try:
            await self.login_sessions.close_all()
        except Exception:
            pass
        for pid in list(self._provider_watchdog_tasks.keys()):
            self._cancel_provider_watchdogs(pid)
        for task in self._bg_tasks:
            task.cancel()
        if self._bg_tasks:
            await asyncio.gather(*self._bg_tasks, return_exceptions=True)
        self._bg_tasks.clear()
        try:
            await self.flush_outbox_once()
        except Exception:
            pass
        try:
            await self.ably.close()
        except Exception:
            pass
        try:
            await self.pool.close_all()
        except Exception:
            pass
        try:
            await self.django.close()
        except Exception:
            pass
        self.db.close()
