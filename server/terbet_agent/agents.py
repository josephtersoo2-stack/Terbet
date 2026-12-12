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
            output_retries=1,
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
    instruction_prompt = (
        f"Provider: {provider_id}\n"
        f"Target Game: {target_game}\n"
        f"Navigation Step Index: {step_index}\n"
        "Inspect the attached lobby screenshot and return the single safest VisionAction "
        "with normalized coordinates in [0..1000]. If a login wall or CAPTCHA is visible, "
        "return ABORT_NEEDS_USER."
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
    config: Optional[AiPromptConfig] = None,
    model_override: Optional[Any] = None,
) -> AgentRunOutcome:
    """Run ChatAgent (Flash tier + TokenRouter free fallback) for natural-language steering."""
    cfg = config or get_active_prompt_config()
    chat_system_prompt = (
        f"{cfg.decision_system_prompt}\n"
        "You are answering the subscriber directly in concise, clear English. "
        "Explain recent decisions accurately from the provided logs, extract any "
        "user steering preference into `steering_note`, and optionally propose a "
        "safe `suggested_action` when the user explicitly requests a pause, resume, or adjustment."
    )
    payload_text = json.dumps(
        {
            "user_message": message,
            "autonomy_mode": autonomy_mode,
            "focus_tab_id": tab_id,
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
