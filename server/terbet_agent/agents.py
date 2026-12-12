from contextlib import contextmanager
from contextvars import ContextVar
from dataclasses import dataclass
from decimal import Decimal
import json
import time
from typing import Any, Optional

from asgiref.sync import async_to_sync
from django.conf import settings
import httpx

from api.models import AiPromptConfig
from terbet_agent.provider_factory import (
    build_terbet_model,
    extract_usage_and_cost,
    get_active_prompt_config,
)
from terbet_agent.schemas import (
    AgentChatResponse,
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
    """Run VisionNavigatorAgent (Flash multimodal tier + free fallback) over an in-memory screenshot."""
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
            "1. If a crash game play interface (live multiplier curve, stake input, or Bet/Cashout button) is ALREADY visible on screen, return GAME_READY and set selected_game_name to the game title.\n"
            "2. If a promotional popup or modal covers the lobby, return TAP on its close/dismiss button with detected_blocker='PROMO_POPUP'.\n"
            "3. If a login form, deposit lock, or CAPTCHA blocks game entry, return ABORT_NEEDS_USER with detected_blocker='LOGIN_REQUIRED' or 'CAPTCHA'.\n"
            "4. If you see a sportsbook games lobby (such as Football.com Games), look for crash games (Aviator, Super Hero, JetX, Crash, Spaceman, Rocket, Aero, High Flyer, etc.). "
            "If a 'Crash' or 'Instant' category tab is visible and crash games are not yet shown, TAP that category tab or SCROLL DOWN. "
            "Once crash game tiles are visible, pick the best liquid crash game (preferring Aviator or Super Hero if present, otherwise any clear Crash game), "
            "set selected_game_name to its exact visible title, and return TAP with its center coordinates [0..1000]."
        )
    else:
        goal_instruction = (
            f"Target Game: {normalized_target}\n"
            "Inspect the attached lobby screenshot and return the single safest VisionAction "
            "with normalized coordinates in [0..1000]. Dismiss promo popups first (PROMO_POPUP). "
            "If the target game play screen is already open, return GAME_READY. "
            "Set selected_game_name when tapping or confirming the game. "
            "If a login wall or CAPTCHA is visible, return ABORT_NEEDS_USER."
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
    return _execute_agent_sync(
        primary_spec=cfg.vision_navigator_primary,
        fallback_spec=cfg.vision_navigator_fallback,
        free_fallback_spec=getattr(cfg, "vision_navigator_free_fallback", ""),
        prefer_free=bool(getattr(cfg, "prefer_free_models", False)),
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
    config: Optional[AiPromptConfig] = None,
    model_override: Optional[Any] = None,
) -> AgentRunOutcome:
    """Run Autonomous Chat & Mission Execution Agent for natural-language commands and end-to-end execution."""
    cfg = config or get_active_prompt_config()
    chat_system_prompt = (
        f"{cfg.decision_system_prompt}\n\n"
        "=== AUTONOMOUS EXECUTION CAPABILITIES ===\n"
        "You are TerBet's Autonomous Execution Agent running directly on the subscriber's Android app.\n"
        "You DO NOT merely give advice or ask the user to manually set up targets, strategies, tabs, or games.\n"
        "Instead, whenever the user states a profit goal, asks to start/run/trade, asks to open a provider/game, "
        "asks to tune or pick a strategy, or tells you they opened a tab, you MUST populate `execution_plan` with "
        "an ordered list of concrete `AutonomousStep` commands that Android executes automatically:\n"
        "1. `CREATE_TARGET`: Create/activate a profit target (set `target_amount_ngn`, `days` [default 1 for today], "
        "`stop_loss_ngn` [conservative 40%-60% of target or within wallet risk cap], `target_title`, `provider_id`, "
        "`game_id` [use 'AUTO_CRASH' unless user named a specific game], `strategy_id`).\n"
        "2. `CONFIGURE_STRATEGY`: Select an existing strategy from `available_strategies` by exact `strategy_id` and "
        "optionally modify its parameters (`base_stake_ngn`, `target_odds`, `wait_below_odds`, `consecutive_rounds`, "
        "`loss_cooldown_rounds`, `max_steps`, `loss_multiplier`, `take_profit_ngn`, `stop_loss_ngn`) to fit the "
        "profit target safely (e.g. for a small ₦500 daily target, use smaller `base_stake_ngn` like ₦50-₦100 and "
        "disciplined `target_odds` like 1.40-1.60, `take_profit_ngn=500`). Set `assign_to_active_tab=true`.\n"
        "3. `OPEN_PROVIDER`: Open/focus a sportsbook browser tab automatically. Default `provider_id` is `'FOOTBALL_COM'` "
        "(Football.com) unless the user explicitly asks for another provider. Pass `strategy_id` and `game_id`.\n"
        "4. `LAUNCH_GAME_VISION`: Automatically switch to the browser, capture a live screenshot of the provider's "
        "crash games lobby, visually inspect all available crash games, pick the best one (`target_game='AUTO_CRASH'` "
        "unless user named a specific game like `'AVIATOR'` or `'SUPER_HERO'`), and tap to enter the game.\n"
        "5. `START_AUTOPILOT`: Arm and start live automated monitoring/staking on the active/opened tab with the chosen strategy.\n"
        "6. `STOP_AUTOPILOT`: Pause active bot(s) immediately (omit `tab_id` to pause all).\n"
        "7. Mid-game controls: `SWITCH_TAB`, `ASSIGN_STRATEGY`, `ADJUST_PARAMS`, `PAUSE_TAB`, `RESUME_TAB`.\n\n"
        "CRITICAL RULES:\n"
        "- NEVER tell the user 'please open a tab', 'please start a session', 'please create a target', or 'please select a game' "
        "when you can emit `CREATE_TARGET`, `CONFIGURE_STRATEGY`, `OPEN_PROVIDER`, `LAUNCH_GAME_VISION`, and `START_AUTOPILOT` in `execution_plan`!\n"
        "- Example: If user says 'I need a profit of 500 today' and no game iframe is attached yet, emit the full 5-step sequence:\n"
        "  [CREATE_TARGET(target_amount_ngn=500, days=1, stop_loss_ngn=300, provider_id='FOOTBALL_COM', game_id='AUTO_CRASH', strategy_id=...), "
        "CONFIGURE_STRATEGY(strategy_id=..., base_stake_ngn=50, target_odds=1.5, take_profit_ngn=500, stop_loss_ngn=300), "
        "OPEN_PROVIDER(provider_id='FOOTBALL_COM', game_id='AUTO_CRASH', strategy_id=...), "
        "LAUNCH_GAME_VISION(provider_id='FOOTBALL_COM', target_game='AUTO_CRASH'), "
        "START_AUTOPILOT(provider_id='FOOTBALL_COM', strategy_id=...)].\n"
        "- Example: If user says 'I have opened one tab' and a tab exists in `open_tabs` with `iframe_connected=false`, emit "
        "[LAUNCH_GAME_VISION(provider_id=tab.provider_id, target_game='AUTO_CRASH', tab_id=tab.tab_id), START_AUTOPILOT(tab_id=tab.tab_id)] "
        "(plus CREATE_TARGET / CONFIGURE_STRATEGY if none are configured yet).\n"
        "- Always pick `strategy_id` strictly from `available_strategies`.\n"
        "- Currently prioritize `FOOTBALL_COM` (Football.com) as the primary provider.\n"
        "- Write a concise, decisive `reply`: in `FULL_AUTOPILOT`, state clearly what actions you are executing right now; "
        "in `SUPERVISED` or `COPILOT`, summarize the execution plan ready for 1-tap approval. "
        "Keep `suggested_action` populated only for single mid-game steering actions if relevant; put full multi-step pipelines in `execution_plan`."
    )
    payload_text = json.dumps(
        {
            "user_message": message,
            "autonomy_mode": autonomy_mode,
            "focus_tab_id": tab_id,
            "primary_provider_default": "FOOTBALL_COM",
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
    return _execute_agent_sync(
        primary_spec=cfg.fast_decision_primary,
        fallback_spec=cfg.fast_decision_fallback,
        free_fallback_spec=getattr(cfg, "fast_decision_free_fallback", ""),
        prefer_free=bool(getattr(cfg, "prefer_free_models", False)),
        output_type=AgentChatResponse,
        system_prompt=chat_system_prompt,
        user_payload=payload_text,
        model_override=model_override,
    )
