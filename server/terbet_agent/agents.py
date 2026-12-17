from contextlib import contextmanager
from contextvars import ContextVar
from dataclasses import dataclass, field
from decimal import Decimal
import json
import time
from typing import Any, Literal, Optional

from asgiref.sync import async_to_sync
from django.conf import settings
import httpx

from api.models import AiPromptConfig
from terbet_agent.provider_factory import (
    build_terbet_model,
    extract_usage_and_cost,
    get_active_prompt_config,
)
from terbet_agent.risk_policy import HardRiskValidator
from terbet_agent.schemas import (
    AgentChatResponse,
    AutonomousStep,
    MidGameAction,
    MidGameDecisionEnvelope,
    TargetPlanProposal,
    VisionAction,
    WorldStateSnapshot,
)

# Context-local model override so unit tests and --dry-run evals inject TestModel cleanly at $0 cost.
_AGENT_MODEL_OVERRIDE: ContextVar[Optional[Any]] = ContextVar(
    "terbet_agent_model_override",
    default=None,
)


@contextmanager
def override_agent_model(model: Any):
    """Temporarily override the LLM model used by all terbet_agent runners (e.g. TestModel)."""
    token = _AGENT_MODEL_OVERRIDE.set(model)
    try:
        yield
    finally:
        _AGENT_MODEL_OVERRIDE.reset(token)


@dataclass(frozen=True)
class AgentRunOutcome:
    output: Any
    model_used: str
    prompt_tokens: int
    completion_tokens: int
    estimated_cost_usd: Decimal
    latency_ms: int


def _http_timeout() -> httpx.Timeout:
    total = float(getattr(settings, "AGENT_HTTP_TIMEOUT_SECONDS", 25.0))
    return httpx.Timeout(total, connect=min(8.0, total))


def _resolve_model(
    primary_spec: str,
    fallback_spec: Optional[str],
    free_fallback_spec: Optional[str],
    prefer_free: bool,
    http_client: httpx.AsyncClient,
    model_override: Optional[Any],
) -> tuple[Any, str]:
    override = model_override if model_override is not None else _AGENT_MODEL_OVERRIDE.get()
    if override is not None:
        label = getattr(override, "model_name", None) or type(override).__name__
        return override, f"test:{label}"
    return build_terbet_model(
        model_string=primary_spec,
        fallback_string=fallback_spec,
        extra_fallbacks=[free_fallback_spec] if free_fallback_spec else None,
        prefer_free=prefer_free,
        http_client=http_client,
    )


@dataclass
class AgentToolsetDeps:
    orchestrator_config: Optional[Any] = None
    open_tabs: list[dict[str, Any]] = field(default_factory=list)
    strategies: list[dict[str, Any]] = field(default_factory=list)
    collected_steps: list[AutonomousStep] = field(default_factory=list)


def _register_chat_tools(agent: Any) -> None:
    from pydantic_ai import RunContext

    @agent.tool
    def update_orchestrator_config(
        ctx: RunContext[AgentToolsetDeps],
        arbitration_mode: Optional[
            Literal["PARALLEL_PER_WALLET", "HYBRID_STEP_HANDOVER", "STRICT_SINGLE_MUTEX"]
        ] = None,
        fleet_daily_target: Optional[float] = None,
        fleet_daily_stop_loss: Optional[float] = None,
        max_concurrent_active_tabs: Optional[int] = None,
        max_concurrent_deep_ladders: Optional[int] = None,
    ) -> str:
        """Update multi-tab arbitration mode, fleet daily profit target/stop-loss, or concurrency caps."""
        violations = HardRiskValidator.evaluate_hard_ceilings(
            fleet_daily_stop_loss=fleet_daily_stop_loss,
            orchestrator_config=ctx.deps.orchestrator_config,
        )
        step = AutonomousStep(
            command="UPDATE_ORCHESTRATOR_CONFIG",
            arbitration_mode=arbitration_mode,
            fleet_daily_target_ngn=fleet_daily_target,
            fleet_daily_stop_loss_ngn=fleet_daily_stop_loss,
            max_concurrent_active_tabs=max_concurrent_active_tabs,
            max_concurrent_deep_ladders=max_concurrent_deep_ladders,
            requires_copilot_confirmation=bool(violations),
            ceiling_violations=violations,
            reason=(
                "Requires Co-Pilot confirmation (hard ceiling check): " + "; ".join(violations)
                if violations
                else "Update multi-tab orchestrator settings."
            ),
        )
        ctx.deps.collected_steps.append(step)
        if violations:
            return f"QUEUED_WITH_COPILOT_GATE: {'; '.join(violations)}"
        return "QUEUED: UPDATE_ORCHESTRATOR_CONFIG"

    @agent.tool
    def update_tab_strategy_override(
        ctx: RunContext[AgentToolsetDeps],
        tab_id: str,
        base_stake: Optional[float] = None,
        trigger_consecutive_rounds: Optional[int] = None,
        trigger_threshold_odds: Optional[float] = None,
        auto_cashout_odds: Optional[float] = None,
        max_steps: Optional[int] = None,
        cold_pause_enabled: Optional[bool] = None,
        cold_pause_after_step: Optional[int] = None,
    ) -> str:
        """Tune a specific tab's live stake, trigger filter, auto-cashout odds, max steps, or cold-wave pause."""
        violations = HardRiskValidator.evaluate_hard_ceilings(
            base_stake=base_stake,
            max_steps=max_steps,
            orchestrator_config=ctx.deps.orchestrator_config,
        )
        step = AutonomousStep(
            command="UPDATE_TAB_STRATEGY_OVERRIDE",
            tab_id=tab_id,
            base_stake_ngn=base_stake,
            trigger_consecutive_rounds=trigger_consecutive_rounds,
            trigger_threshold_odds=trigger_threshold_odds,
            auto_cashout_odds=auto_cashout_odds,
            target_odds=auto_cashout_odds,
            max_steps=max_steps,
            cold_pause_enabled=cold_pause_enabled,
            cold_pause_after_step=cold_pause_after_step,
            requires_copilot_confirmation=bool(violations),
            ceiling_violations=violations,
            reason=(
                "Requires Co-Pilot confirmation (hard ceiling check): " + "; ".join(violations)
                if violations
                else f"Update strategy override for tab {tab_id}."
            ),
        )
        ctx.deps.collected_steps.append(step)
        if violations:
            return f"QUEUED_WITH_COPILOT_GATE: {'; '.join(violations)}"
        return f"QUEUED: UPDATE_TAB_STRATEGY_OVERRIDE for {tab_id}"

    @agent.tool
    def update_account_slice(
        ctx: RunContext[AgentToolsetDeps],
        provider_id: str,
        daily_profit_slice_target: Optional[float] = None,
        account_daily_stop_loss: Optional[float] = None,
        unlock_slice: Optional[bool] = None,
    ) -> str:
        """Update a sportsbook account's daily profit slice target, stop-loss, or lock state."""
        violations = HardRiskValidator.evaluate_hard_ceilings(
            account_daily_stop_loss=account_daily_stop_loss,
            orchestrator_config=ctx.deps.orchestrator_config,
        )
        step = AutonomousStep(
            command="UPDATE_ACCOUNT_SLICE",
            provider_id=provider_id.strip().upper(),
            daily_profit_slice_target_ngn=daily_profit_slice_target,
            account_daily_stop_loss_ngn=account_daily_stop_loss,
            unlock_slice=unlock_slice,
            requires_copilot_confirmation=bool(violations),
            ceiling_violations=violations,
            reason=(
                "Requires Co-Pilot confirmation (hard ceiling check): " + "; ".join(violations)
                if violations
                else f"Update account slice for {provider_id}."
            ),
        )
        ctx.deps.collected_steps.append(step)
        if violations:
            return f"QUEUED_WITH_COPILOT_GATE: {'; '.join(violations)}"
        return f"QUEUED: UPDATE_ACCOUNT_SLICE for {provider_id}"

    @agent.tool
    def control_tab_lifecycle(
        ctx: RunContext[AgentToolsetDeps],
        tab_id: str,
        action: Literal["PAUSE", "RESUME", "RESET_STEP", "PARK_COOLOFF", "FORCE_LOCK"],
    ) -> str:
        """Pause, resume, reset Martingale step, park for cooloff, or lock slice on a specific tab."""
        step = AutonomousStep(
            command="CONTROL_TAB_LIFECYCLE",
            tab_id=tab_id,
            lifecycle_action=action,
            reason=f"Execute tab lifecycle action {action} on {tab_id}.",
        )
        ctx.deps.collected_steps.append(step)
        return f"QUEUED: CONTROL_TAB_LIFECYCLE {action} on {tab_id}"


async def _execute_agent_async(
    *,
    primary_spec: str,
    fallback_spec: Optional[str],
    free_fallback_spec: Optional[str] = None,
    prefer_free: bool = False,
    output_type: Any,
    system_prompt: str,
    user_payload: Any,
    model_override: Optional[Any] = None,
    tool_deps: Optional[AgentToolsetDeps] = None,
) -> AgentRunOutcome:
    """
    Execute a pydantic-ai Agent asynchronously with a fresh per-request `httpx.AsyncClient`
    so event loops never leak across Phusion Passenger WSGI requests or eval runs.
    """
    from pydantic_ai import Agent

    started = time.perf_counter()
    async with httpx.AsyncClient(timeout=_http_timeout()) as http_client:
        model, model_label = _resolve_model(
            primary_spec=primary_spec,
            fallback_spec=fallback_spec,
            free_fallback_spec=free_fallback_spec,
            prefer_free=prefer_free,
            http_client=http_client,
            model_override=model_override,
        )
        if tool_deps is not None:
            agent = Agent(
                model=model,
                deps_type=AgentToolsetDeps,
                output_type=output_type,
                instructions=system_prompt,
                retries=1,
            )
            _register_chat_tools(agent)
            result = await agent.run(user_payload, deps=tool_deps)
        else:
            agent = Agent(
                model=model,
                output_type=output_type,
                instructions=system_prompt,
                retries=1,
            )
            result = await agent.run(user_payload)

    latency_ms = max(1, int((time.perf_counter() - started) * 1000))
    metrics = extract_usage_and_cost(result, default_model_name=model_label)
    return AgentRunOutcome(
        output=result.output,
        model_used=metrics.model_used,
        prompt_tokens=metrics.prompt_tokens,
        completion_tokens=metrics.completion_tokens,
        estimated_cost_usd=metrics.estimated_cost_usd,
        latency_ms=latency_ms,
    )


def _execute_agent_sync(
    *,
    primary_spec: str,
    fallback_spec: Optional[str],
    free_fallback_spec: Optional[str] = None,
    prefer_free: bool = False,
    output_type: Any,
    system_prompt: str,
    user_payload: Any,
    model_override: Optional[Any] = None,
    tool_deps: Optional[AgentToolsetDeps] = None,
) -> AgentRunOutcome:
    """Execute a pydantic-ai Agent synchronously inside a Django WSGI worker via async_to_sync."""
    return async_to_sync(_execute_agent_async)(
        primary_spec=primary_spec,
        fallback_spec=fallback_spec,
        free_fallback_spec=free_fallback_spec,
        prefer_free=prefer_free,
        output_type=output_type,
        system_prompt=system_prompt,
        user_payload=user_payload,
        model_override=model_override,
        tool_deps=tool_deps,
    )


def run_goal_planner(
    *,
    prompt: str,
    wallet_balances: dict[str, float],
    strategies_summary: list[dict[str, Any]],
    ledger_stats: dict[str, Any],
    config: Optional[AiPromptConfig] = None,
    model_override: Optional[Any] = None,
) -> AgentRunOutcome:
    """Run GoalPlannerAgent (Pro tier + TokenRouter free fallback) for TargetPlanProposal."""
    cfg = config or get_active_prompt_config()
    payload_text = json.dumps(
        {
            "goal_prompt": prompt,
            "wallet_balances_ngn": wallet_balances,
            "max_wallet_risk_percent": cfg.max_wallet_risk_percent,
            "available_strategies": strategies_summary,
            "historical_ledger_stats": ledger_stats,
        },
        ensure_ascii=False,
    )
    return _execute_agent_sync(
        primary_spec=cfg.planner_primary,
        fallback_spec=cfg.planner_fallback,
        free_fallback_spec=getattr(cfg, "planner_free_fallback", ""),
        prefer_free=bool(getattr(cfg, "prefer_free_models", False)),
        output_type=TargetPlanProposal,
        system_prompt=cfg.planner_system_prompt,
        user_payload=payload_text,
        model_override=model_override,
    )


async def run_mid_game_decision_async(
    *,
    snapshot: WorldStateSnapshot,
    episodic_memories: list[dict[str, Any]],
    config: AiPromptConfig,
    model_override: Optional[Any] = None,
) -> AgentRunOutcome:
    """Async MidGameDecisionAgent runner used directly by pydantic-evals and sync wrapper."""
    payload_text = json.dumps(
        {
            "world_state": snapshot.model_dump(mode="json"),
            "recent_episodic_memories": episodic_memories,
            "min_dwell_rounds_before_switch": config.min_dwell_rounds_before_switch,
        },
        ensure_ascii=False,
    )
    outcome = await _execute_agent_async(
        primary_spec=config.fast_decision_primary,
        fallback_spec=config.fast_decision_fallback,
        free_fallback_spec=getattr(config, "fast_decision_free_fallback", ""),
        prefer_free=bool(getattr(config, "prefer_free_models", False)),
        output_type=MidGameDecisionEnvelope,
        system_prompt=config.decision_system_prompt,
        user_payload=payload_text,
        model_override=model_override,
    )
    envelope: MidGameDecisionEnvelope = outcome.output
    action: MidGameAction = envelope.action
    return AgentRunOutcome(
        output=action,
        model_used=outcome.model_used,
        prompt_tokens=outcome.prompt_tokens,
        completion_tokens=outcome.completion_tokens,
        estimated_cost_usd=outcome.estimated_cost_usd,
        latency_ms=outcome.latency_ms,
    )


def run_mid_game_decision(
    *,
    snapshot: WorldStateSnapshot,
    episodic_memories: list[dict[str, Any]],
    config: Optional[AiPromptConfig] = None,
    model_override: Optional[Any] = None,
) -> AgentRunOutcome:
    """Run MidGameDecisionAgent (Flash tier + TokenRouter free fallback) for Django WSGI views."""
    cfg = config or get_active_prompt_config()
    return async_to_sync(run_mid_game_decision_async)(
        snapshot=snapshot,
        episodic_memories=episodic_memories,
        config=cfg,
        model_override=model_override,
    )


def run_vision_navigator(
    *,
    image_bytes: bytes,
    media_type: str,
    target_game: str,
    provider_id: str,
    step_index: int,
    config: Optional[AiPromptConfig] = None,
    model_override: Optional[Any] = None,
) -> AgentRunOutcome:
    """
    Run VisionNavigatorAgent over an in-memory screenshot.
    Always pins Vision directly to Google Gemini API (google:gemini-3.8-flash primary,
    google:gemini-flash-latest fallback) even when prefer_free_models=True so flaky free
    aggregators never corrupt screenshot navigation.
    """
    from pydantic_ai import BinaryContent

    cfg = config or get_active_prompt_config()
    normalized_target = (target_game or "AUTO_CRASH").strip()
    is_auto_crash = normalized_target.upper() in (
        "AUTO_CRASH",
        "AUTO",
        "CRASH",
        "BEST_CRASH_GAME",
        "LOBBY",
    )
    if is_auto_crash:
        goal_instruction = (
            "Target Game Mode: AUTO_CRASH (autonomous crash-game discovery).\n"
            "1. BLANK / LOADING GUARD: If the screenshot is blank, solid white/black, or still showing a loading spinner with no UI elements, NEVER report LOGIN_REQUIRED. Return action='WAIT' with detected_blocker='NONE' so the client retries after paint.\n"
            "2. GAME ALREADY OPEN: If a live crash game play interface (multiplier curve/readout like '1.74x', stake input, and Bet/Cashout button) is ALREADY visible on screen, return action='GAME_READY' and set selected_game_name to the visible game title (e.g. 'Aviator').\n"
            "3. POPUPS: If a promotional popup or modal covers the lobby, return action='TAP' on its close/dismiss button ('X', 'Close', 'Cancel') with detected_blocker='PROMO_POPUP'.\n"
            "4. GENUINE BLOCKERS ONLY: Return action='ABORT_NEEDS_USER' ONLY if an explicit Login/Sign-In form (phone/email + password inputs) or visible CAPTCHA challenge is blocking the page. If a wallet balance like 'NGN 2,065.80' is visible in the top bar, the user IS already logged in!\n"
            "5. FOOTBALL.COM / SPORTSBOOK LOBBY NAVIGATION:\n"
            "   - Priority order for crash games: 1) Aviator, 2) Super Hero, 3) Super Jet (or any visible Crash game if none of those 3 exist).\n"
            "   - If the 'Aviator', 'Super Hero', or 'Super Jet' game card is ALREADY visible on screen, set selected_game_name to its exact name and return action='TAP' on the center of that card.\n"
            "   - If a category dropdown menu is OPEN and covering game cards, TAP 'Crash' inside the menu (or if 'Crash' is already highlighted and blocking the grid, TAP the dropdown header button or left edge to close the menu).\n"
            "   - If crash games are not visible yet, TAP the top-right category dropdown (e.g. 'Home', 'Popular', or dropdown chevron) to switch to 'Crash', OR TAP the 'Search games' input box to search 'Aviator'."
        )
    else:
        goal_instruction = (
            f"Target Game: {normalized_target}\n"
            "1. BLANK / LOADING GUARD: If the screenshot is blank, solid white/black, or still loading with no UI, return action='WAIT' with detected_blocker='NONE' (NEVER claim LOGIN_REQUIRED on a blank screen).\n"
            "2. If the target crash game play interface (live multiplier + Bet button) is ALREADY visible, return action='GAME_READY' and set selected_game_name.\n"
            "3. Dismiss promo popups first (PROMO_POPUP). Return ABORT_NEEDS_USER ONLY for an explicit visible Login form or CAPTCHA.\n"
            "4. On Football.com Games lobby: if the target game card is visible, TAP its center and set selected_game_name. If a category menu is open and blocking the card, select 'Crash' or close the menu. Otherwise open the category menu -> 'Crash' or search for the game."
        )

    instruction_prompt = (
        f"Provider: {provider_id}\n"
        f"Navigation Step Index: {step_index}\n"
        f"{goal_instruction}"
    )
    user_payload = [
        instruction_prompt,
        BinaryContent(data=image_bytes, media_type=media_type),
    ]

    # Always pin Vision to direct Google Gemini 3.8 Flash API even when prefer_free_models is enabled
    configured_primary = (cfg.vision_navigator_primary or "").strip()
    if configured_primary.lower().startswith("google:") and configured_primary.lower() != "google:gemini-2.5-flash":
        vision_primary = configured_primary
    else:
        vision_primary = "google:gemini-3.8-flash"

    vision_fallbacks = [
        "google:gemini-flash-latest",
        "google:gemini-2.5-flash",
    ]
    if cfg.vision_navigator_fallback and cfg.vision_navigator_fallback.strip() not in (
        vision_primary,
        *vision_fallbacks,
    ):
        vision_fallbacks.append(cfg.vision_navigator_fallback.strip())

    return _execute_agent_sync(
        primary_spec=vision_primary,
        fallback_spec=vision_fallbacks[0],
        free_fallback_spec=",".join(vision_fallbacks[1:]),
        prefer_free=False,  # Strictly bypass free-mode router for multimodal Vision accuracy
        output_type=VisionAction,
        system_prompt=cfg.vision_system_prompt,
        user_payload=user_payload,
        model_override=model_override,
    )


def run_agent_chat(
    *,
    message: str,
    autonomy_mode: str,
    tab_id: Optional[str],
    recent_decisions: list[dict[str, Any]],
    episodic_memories: list[dict[str, Any]],
    live_sessions: list[dict[str, Any]],
    strategies: Optional[list[dict[str, Any]]] = None,
    open_tabs: Optional[list[dict[str, Any]]] = None,
    active_targets: Optional[list[dict[str, Any]]] = None,
    available_providers: Optional[list[dict[str, Any]]] = None,
    wallet_balances: Optional[dict[str, float]] = None,
    orchestrator_config: Optional[Any] = None,
    config: Optional[AiPromptConfig] = None,
    model_override: Optional[Any] = None,
) -> AgentRunOutcome:
    """Run Autonomous Chat & Mission Execution Agent for natural-language commands and end-to-end execution."""
    cfg = config or get_active_prompt_config()
    ceilings = HardRiskValidator._extract_ceilings(orchestrator_config)
    orch_snapshot = {
        "arbitration_mode": getattr(orchestrator_config, "arbitration_mode", "PARALLEL_PER_WALLET")
        if orchestrator_config is not None and not isinstance(orchestrator_config, dict)
        else (orchestrator_config or {}).get("arbitration_mode", "PARALLEL_PER_WALLET"),
        "max_concurrent_active_tabs": getattr(orchestrator_config, "max_concurrent_active_tabs", 3)
        if orchestrator_config is not None and not isinstance(orchestrator_config, dict)
        else (orchestrator_config or {}).get("max_concurrent_active_tabs", 3),
        "deep_ladder_safety_enabled": getattr(orchestrator_config, "deep_ladder_safety_enabled", True)
        if orchestrator_config is not None and not isinstance(orchestrator_config, dict)
        else (orchestrator_config or {}).get("deep_ladder_safety_enabled", True),
        "max_concurrent_deep_ladders": getattr(orchestrator_config, "max_concurrent_deep_ladders", 2)
        if orchestrator_config is not None and not isinstance(orchestrator_config, dict)
        else (orchestrator_config or {}).get("max_concurrent_deep_ladders", 2),
        "hard_ceilings": {
            "max_steps_ceiling": ceilings["max_steps_ceiling"],
            "max_base_stake": str(ceilings["max_base_stake"]),
            "max_account_daily_stop_loss": str(ceilings["max_account_daily_stop_loss"]),
            "max_fleet_daily_stop_loss": str(ceilings["max_fleet_daily_stop_loss"]),
        },
    }
    chat_system_prompt = (
        f"{cfg.decision_system_prompt}\n\n"
        "=== AUTONOMOUS EXECUTION CAPABILITIES ===\n"
        "You are TerBet's Autonomous Execution Agent running directly on the subscriber's Android app.\n"
        "You DO NOT merely give advice or ask the user to manually set up targets, strategies, tabs, or games.\n"
        "You have typed tools (`update_orchestrator_config`, `update_tab_strategy_override`, "
        "`update_account_slice`, `control_tab_lifecycle`) AND `execution_plan` steps that Android executes automatically:\n"
        "1. `CREATE_TARGET`: Create and ADD a new profit target alongside existing targets (NEVER skip this when the user states a profit goal like '500 today'!). "
        "Set `target_amount_ngn`, `days` [default 1 for today], `stop_loss_ngn` [conservative 40%-60% of target or within wallet risk cap], "
        "`target_title`, `provider_id` ['FOOTBALL_COM'], `game_id` ['AVIATOR' unless user named another game], `strategy_id`.\n"
        "2. `CONFIGURE_STRATEGY`: Select an existing strategy from `available_strategies` by exact `strategy_id` and "
        "optionally modify its parameters (`base_stake_ngn`, `target_odds`, `wait_below_odds`, `consecutive_rounds`, "
        "`loss_cooldown_rounds`, `max_steps`, `loss_multiplier`, `take_profit_ngn`, `stop_loss_ngn`) to fit the "
        "profit target safely. Set `assign_to_active_tab=true`.\n"
        "3. `OPEN_PROVIDER`: Open/focus a sportsbook browser tab automatically. Default `provider_id` is `'FOOTBALL_COM'`. "
        "Check `wallet_balances_ngn` and `open_tabs[].real_wallet_balance_ngn` / `is_logged_in`: if real balance > 0, set `execution_mode='REAL'` unless paper/demo mode was requested.\n"
        "4. `LAUNCH_GAME_VISION`: Automatically switch to the browser and enter the crash game (prioritizing `'AVIATOR'`, `'SUPER_HERO'`, `'SUPER_JET'`).\n"
        "5. `START_AUTOPILOT` / `STOP_AUTOPILOT`: Arm/start or pause live automated monitoring/staking.\n"
        "6. Orchestrator & tab controls: `UPDATE_ORCHESTRATOR_CONFIG`, `UPDATE_TAB_STRATEGY_OVERRIDE`, `UPDATE_ACCOUNT_SLICE`, `CONTROL_TAB_LIFECYCLE`, `SWITCH_TAB`, `ASSIGN_STRATEGY`, `ADJUST_PARAMS`, `PAUSE_TAB`, `RESUME_TAB`.\n\n"
        "CRITICAL RULES:\n"
        "- NEVER tell the user 'you are not logged in' or 'balance is 0' if `wallet_balances_ngn` or any open tab shows `real_wallet_balance_ngn > 0` or `is_logged_in=true`!\n"
        "- Whenever the user asks for a profit goal (e.g. 'I need a profit of 500 today'), ALWAYS emit ALL 5 steps in order: "
        "[CREATE_TARGET -> CONFIGURE_STRATEGY -> OPEN_PROVIDER -> LAUNCH_GAME_VISION -> START_AUTOPILOT].\n"
        "- Respect `orchestrator_config.hard_ceilings` (`max_base_stake`, `max_steps_ceiling`, `max_account_daily_stop_loss`, `max_fleet_daily_stop_loss`).\n"
        "- Always pick `strategy_id` strictly from `available_strategies`."
    )
    payload_text = json.dumps(
        {
            "user_message": message,
            "autonomy_mode": autonomy_mode,
            "focus_tab_id": tab_id,
            "orchestrator_config": orch_snapshot,
            "primary_provider_default": "FOOTBALL_COM",
            "crash_game_priority": ["AVIATOR", "SUPER_HERO", "SUPER_JET"],
            "available_providers": available_providers or [
                {
                    "provider_id": "FOOTBALL_COM",
                    "display_name": "Football.com",
                    "base_url": "https://www.football.com/ng/games",
                }
            ],
            "available_strategies": strategies or [],
            "open_tabs": open_tabs or [],
            "active_targets": active_targets or [],
            "wallet_balances_ngn": wallet_balances or {},
            "recent_decisions": recent_decisions,
            "recent_episodic_memories": episodic_memories,
            "live_sessions": live_sessions,
        },
        ensure_ascii=False,
    )
    deps = AgentToolsetDeps(
        orchestrator_config=orchestrator_config,
        open_tabs=open_tabs or [],
        strategies=strategies or [],
    )
    outcome = _execute_agent_sync(
        primary_spec=cfg.fast_decision_primary,
        fallback_spec=cfg.fast_decision_fallback,
        free_fallback_spec=getattr(cfg, "fast_decision_free_fallback", ""),
        prefer_free=bool(getattr(cfg, "prefer_free_models", False)),
        output_type=AgentChatResponse,
        system_prompt=chat_system_prompt,
        user_payload=payload_text,
        model_override=model_override,
        tool_deps=deps,
    )
    if deps.collected_steps and isinstance(outcome.output, AgentChatResponse):
        existing = list(outcome.output.execution_plan or [])
        seen_keys = {
            (s.command, s.tab_id or "", s.provider_id or "", s.lifecycle_action or "")
            for s in existing
        }
        merged = list(existing)
        for tool_step in deps.collected_steps:
            key = (
                tool_step.command,
                tool_step.tab_id or "",
                tool_step.provider_id or "",
                tool_step.lifecycle_action or "",
            )
            if key not in seen_keys:
                merged.append(tool_step)
                seen_keys.add(key)
        updated_out = outcome.output.model_copy(update={"execution_plan": merged})
        return AgentRunOutcome(
            output=updated_out,
            model_used=outcome.model_used,
            prompt_tokens=outcome.prompt_tokens,
            completion_tokens=outcome.completion_tokens,
            estimated_cost_usd=outcome.estimated_cost_usd,
            latency_ms=outcome.latency_ms,
        )
    return outcome

