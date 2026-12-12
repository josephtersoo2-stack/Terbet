from dataclasses import dataclass
from decimal import Decimal, ROUND_HALF_UP
import inspect
import logging
from typing import Any, Iterable, Optional

from django.conf import settings
import httpx

from api.models import AiPromptConfig

logger = logging.getLogger(__name__)

SUPPORTED_PROVIDERS = ("google", "openrouter", "tokenrouter")
DEFAULT_TOKENROUTER_BASE_URL = "https://api.tokenrouter.com/v1"

# Curated catalog of recommended paid & zero-cost ($0.00) models across all 3 allowed providers
SUPPORTED_MODEL_CATALOG: list[dict[str, Any]] = [
    # Direct Gemini API (google:)
    {
        "spec": "google:gemini-2.5-flash",
        "provider": "google",
        "tier": "fast",
        "is_free": False,
        "supports_vision": True,
        "notes": "Direct Gemini API low-latency decision & vision model with implicit prompt caching.",
    },
    {
        "spec": "google:gemini-2.5-pro",
        "provider": "google",
        "tier": "planner",
        "is_free": False,
        "supports_vision": True,
        "notes": "Direct Gemini API high-reasoning portfolio planner model.",
    },
    # OpenRouter (openrouter:) — paid + official free router
    {
        "spec": "openrouter:google/gemini-2.5-flash",
        "provider": "openrouter",
        "tier": "fast",
        "is_free": False,
        "supports_vision": True,
        "notes": "OpenRouter Gemini 2.5 Flash fallback with exact usage tracking.",
    },
    {
        "spec": "openrouter:google/gemini-2.5-pro",
        "provider": "openrouter",
        "tier": "planner",
        "is_free": False,
        "supports_vision": True,
        "notes": "OpenRouter Gemini 2.5 Pro fallback with prompt-instruction caching.",
    },
    {
        "spec": "openrouter:openrouter/free",
        "provider": "openrouter",
        "tier": "free",
        "is_free": True,
        "supports_vision": True,
        "notes": "OpenRouter Auto Free Models Router ($0.00/token; filters for structured output & vision).",
    },
    # TokenRouter (tokenrouter:) — unified OpenAI-compatible gateway + $0.00 free models
    {
        "spec": "tokenrouter:z-ai/glm-5.3-free",
        "provider": "tokenrouter",
        "tier": "free",
        "is_free": True,
        "supports_vision": False,
        "notes": "TokenRouter free GLM-5.3 ($0.00 input/output) — ideal for low-cost decision & chat loops.",
    },
    {
        "spec": "tokenrouter:deepseek/deepseek-v4.1-flash-1017-free",
        "provider": "tokenrouter",
        "tier": "free",
        "is_free": True,
        "supports_vision": False,
        "notes": "TokenRouter free DeepSeek V4.1 Flash ($0.00 input/output) — fast structured reasoning.",
    },
    {
        "spec": "tokenrouter:deepseek/deepseek-v4-pro-0813-free",
        "provider": "tokenrouter",
        "tier": "free",
        "is_free": True,
        "supports_vision": False,
        "notes": "TokenRouter free DeepSeek V4 Pro ($0.00 input/output) — deeper planning & strategy.",
    },
    {
        "spec": "tokenrouter:qwen/qwen3.8-max-free",
        "provider": "tokenrouter",
        "tier": "free",
        "is_free": True,
        "supports_vision": False,
        "notes": "TokenRouter free Qwen 3.8 Max ($0.00 input/output) — high-capacity free reasoning.",
    },
    {
        "spec": "tokenrouter:nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free",
        "provider": "tokenrouter",
        "tier": "free",
        "is_free": True,
        "supports_vision": True,
        "notes": "TokenRouter free NVIDIA Nemotron 3 Nano Omni ($0.00 input/output; multimodal reasoning).",
    },
    {
        "spec": "tokenrouter:z-ai/glm-5.3-flash",
        "provider": "tokenrouter",
        "tier": "fast",
        "is_free": False,
        "supports_vision": False,
        "notes": "TokenRouter fast Zhipu GLM-5.3 Flash.",
    },
    {
        "spec": "tokenrouter:qwen/qwen3.8-max",
        "provider": "tokenrouter",
        "tier": "planner",
        "is_free": False,
        "supports_vision": False,
        "notes": "TokenRouter Qwen 3.8 Max for complex planning.",
    },
    {
        "spec": "tokenrouter:google/gemini-nano-banana-3",
        "provider": "tokenrouter",
        "tier": "vision",
        "is_free": False,
        "supports_vision": True,
        "notes": "TokenRouter multimodal text + image model.",
    },
]

# Conservative fallback pricing (USD per 1M tokens: input, output) when provider doesn't return exact cost
MODEL_PRICING_PER_MILLION_USD: dict[str, tuple[Decimal, Decimal]] = {
    "gemini-2.5-flash": (Decimal("0.15"), Decimal("0.60")),
    "gemini-2.5-flash-lite": (Decimal("0.075"), Decimal("0.30")),
    "gemini-2.5-pro": (Decimal("1.25"), Decimal("10.00")),
    "gemini-2.0-flash": (Decimal("0.10"), Decimal("0.40")),
    "google/gemini-2.5-flash": (Decimal("0.15"), Decimal("0.60")),
    "google/gemini-2.5-pro": (Decimal("1.25"), Decimal("10.00")),
    "google/gemini-2.0-flash-001": (Decimal("0.10"), Decimal("0.40")),
    "z-ai/glm-5.3-flash": (Decimal("0.10"), Decimal("0.30")),
    "qwen/qwen3.8-max": (Decimal("0.40"), Decimal("1.20")),
}
DEFAULT_PRICING_PER_MILLION_USD = (Decimal("0.30"), Decimal("1.20"))
ZERO_COST_PRICING = (Decimal("0.00"), Decimal("0.00"))
COST_QUANTIZE = Decimal("0.000001")


class ProviderConfigurationError(RuntimeError):
    """Raised when an unsupported provider prefix or missing API key prevents model setup."""


@dataclass(frozen=True)
class UsageMetrics:
    prompt_tokens: int
    completion_tokens: int
    estimated_cost_usd: Decimal
    model_used: str


def is_free_model(model_spec_or_name: str) -> bool:
    """Return True if a model spec/slug refers to a zero-cost ($0.00) free-tier model."""
    normalized = (model_spec_or_name or "").strip().lower()
    if ":" in normalized:
        prefix, rest = normalized.split(":", 1)
        if prefix in SUPPORTED_PROVIDERS:
            normalized = rest.strip()
    return (
        normalized == "openrouter/free"
        or normalized.endswith(":free")
        or normalized.endswith("-free")
        or normalized.endswith("/free")
    )


def get_active_prompt_config() -> AiPromptConfig:
    """Return the active AiPromptConfig singleton, creating a default row if none exists."""
    config = (
        AiPromptConfig.objects.filter(is_active=True)
        .order_by("-updated_at")
        .first()
    )
    if config is not None:
        return config
    config, _ = AiPromptConfig.objects.get_or_create(
        name="default",
        defaults={"is_active": True},
    )
    if not config.is_active:
        config.is_active = True
        config.save(update_fields=["is_active", "updated_at"])
    return config


def parse_model_spec(model_string: str) -> tuple[str, str]:
    """Validate and split '<provider>:<model_name>' strictly for google, openrouter, or tokenrouter."""
    cleaned = (model_string or "").strip()
    if ":" not in cleaned:
        raise ProviderConfigurationError(
            f"Invalid model spec '{model_string}'. "
            "Expected 'google:<model>', 'openrouter:<org/model>', or 'tokenrouter:<org/model>'."
        )
    provider, model_name = cleaned.split(":", 1)
    provider = provider.strip().lower()
    model_name = model_name.strip()
    if provider not in SUPPORTED_PROVIDERS:
        raise ProviderConfigurationError(
            f"Unsupported AI provider '{provider}'. "
            f"Allowed providers are strictly: {', '.join(SUPPORTED_PROVIDERS)}."
        )
    if not model_name:
        raise ProviderConfigurationError(f"Empty model name in spec '{model_string}'.")
    return provider, model_name


def _expand_specs(specs: Iterable[Optional[str]]) -> list[str]:
    """Flatten optional single or comma-separated model spec strings while preserving order."""
    expanded: list[str] = []
    seen: set[str] = set()
    for raw in specs:
        if not raw:
            continue
        for part in str(raw).split(","):
            cleaned = part.strip()
            if cleaned and cleaned not in seen:
                seen.add(cleaned)
                expanded.append(cleaned)
    return expanded


def _build_single_model(
    model_string: str,
    http_client: Optional[httpx.AsyncClient] = None,
) -> Optional[Any]:
    """Instantiate a Google, OpenRouter, or TokenRouter model, returning None if its key is unset."""
    provider_name, model_name = parse_model_spec(model_string)

    if provider_name == "google":
        api_key = (getattr(settings, "GOOGLE_API_KEY", "") or "").strip()
        if not api_key:
            return None

        from pydantic_ai.models.google import GoogleModel
        from pydantic_ai.providers.google import GoogleProvider

        provider_kwargs: dict[str, Any] = {"api_key": api_key}
        if http_client is not None:
            sig = inspect.signature(GoogleProvider.__init__)
            if "http_client" in sig.parameters:
                provider_kwargs["http_client"] = http_client

        provider = GoogleProvider(**provider_kwargs)
        return GoogleModel(model_name, provider=provider)

    if provider_name == "openrouter":
        api_key = (getattr(settings, "OPENROUTER_API_KEY", "") or "").strip()
        if not api_key:
            return None

        from pydantic_ai.models.openrouter import OpenRouterModel, OpenRouterModelSettings
        from pydantic_ai.providers.openrouter import OpenRouterProvider

        app_url = (
            getattr(settings, "OPENROUTER_APP_URL", "") or "https://api.tersoo.name.ng"
        ).strip()

        provider_kwargs = {"api_key": api_key}
        or_sig = inspect.signature(OpenRouterProvider.__init__)
        if "app_url" in or_sig.parameters and app_url:
            provider_kwargs["app_url"] = app_url
        if "app_title" in or_sig.parameters:
            provider_kwargs["app_title"] = "TerBet AI Agent"
        if http_client is not None and "http_client" in or_sig.parameters:
            provider_kwargs["http_client"] = http_client

        provider = OpenRouterProvider(**provider_kwargs)

        # Request exact token usage/cost accounting and prompt-instruction caching on OpenRouter
        or_settings = OpenRouterModelSettings(
            openrouter_usage={"include": True},
            openrouter_cache_instructions=True,
        )
        model_sig = inspect.signature(OpenRouterModel.__init__)
        if "settings" in model_sig.parameters:
            return OpenRouterModel(model_name, provider=provider, settings=or_settings)
        return OpenRouterModel(model_name, provider=provider)

    # provider_name == "tokenrouter" (OpenAI-compatible unified gateway: https://api.tokenrouter.com/v1)
    api_key = (getattr(settings, "TOKENROUTER_API_KEY", "") or "").strip()
    if not api_key:
        return None

    base_url = (
        getattr(settings, "TOKENROUTER_BASE_URL", "") or DEFAULT_TOKENROUTER_BASE_URL
    ).strip()

    try:
        from pydantic_ai.models.openai import OpenAIChatModel as OpenAIModelCls
    except ImportError:
        from pydantic_ai.models.openai import OpenAIModel as OpenAIModelCls
    from pydantic_ai.providers.openai import OpenAIProvider

    provider_kwargs = {
        "base_url": base_url,
        "api_key": api_key,
    }
    tr_sig = inspect.signature(OpenAIProvider.__init__)
    if http_client is not None and "http_client" in tr_sig.parameters:
        provider_kwargs["http_client"] = http_client

    provider = OpenAIProvider(**provider_kwargs)
    return OpenAIModelCls(model_name, provider=provider)


def build_terbet_model(
    model_string: str,
    fallback_string: Optional[str] = None,
    *,
    extra_fallbacks: Optional[Iterable[Optional[str]]] = None,
    prefer_free: bool = False,
    http_client: Optional[httpx.AsyncClient] = None,
) -> tuple[Any, str]:
    """
    Build a Direct Gemini / OpenRouter / TokenRouter model with multi-tier FallbackModel resilience.

    - Supports comma-separated fallback specs and `extra_fallbacks` (e.g. free-tier models).
    - When `prefer_free=True`, free models (`:free`, `-free`, `openrouter/free`) are tried FIRST
      before falling back to paid providers.
    - Gracefully skips providers whose API keys are not set in `.env`.
    """
    ordered_specs = _expand_specs([model_string, fallback_string, *(extra_fallbacks or [])])
    if not ordered_specs:
        raise ProviderConfigurationError("At least one model spec is required.")

    # Always validate all prefixes upfront so misconfigured providers fail fast
    for spec in ordered_specs:
        parse_model_spec(spec)

    if prefer_free:
        free_specs = [s for s in ordered_specs if is_free_model(s)]
        paid_specs = [s for s in ordered_specs if not is_free_model(s)]
        ordered_specs = free_specs + paid_specs

    built_models: list[tuple[Any, str]] = []
    for spec in ordered_specs:
        instance = _build_single_model(spec, http_client=http_client)
        if instance is not None:
            built_models.append((instance, spec))

    if not built_models:
        raise ProviderConfigurationError(
            "No AI provider API keys configured. Set GOOGLE_API_KEY, OPENROUTER_API_KEY, "
            "and/or TOKENROUTER_API_KEY in server/.env."
        )

    if len(built_models) == 1:
        model, label = built_models[0]
        if label != ordered_specs[0]:
            logger.warning(
                "Primary AI provider key missing for %s; routing directly to %s",
                ordered_specs[0],
                label,
            )
        return model, label

    from pydantic_ai.models.fallback import FallbackModel

    primary_model, primary_label = built_models[0]
    fallback_models = [m for m, _ in built_models[1:]]
    return FallbackModel(primary_model, *fallback_models), primary_label


def get_supported_model_catalog(
    config: Optional[AiPromptConfig] = None,
) -> dict[str, Any]:
    """Return configured provider status, active routing chains, and curated paid/free models."""
    cfg = config or get_active_prompt_config()
    providers = {
        "google": {
            "configured": bool((getattr(settings, "GOOGLE_API_KEY", "") or "").strip()),
            "env_var": "GOOGLE_API_KEY",
            "spec_prefix": "google:",
        },
        "openrouter": {
            "configured": bool((getattr(settings, "OPENROUTER_API_KEY", "") or "").strip()),
            "env_var": "OPENROUTER_API_KEY",
            "spec_prefix": "openrouter:",
            "app_url": getattr(settings, "OPENROUTER_APP_URL", "https://api.tersoo.name.ng"),
        },
        "tokenrouter": {
            "configured": bool((getattr(settings, "TOKENROUTER_API_KEY", "") or "").strip()),
            "env_var": "TOKENROUTER_API_KEY",
            "spec_prefix": "tokenrouter:",
            "base_url": getattr(settings, "TOKENROUTER_BASE_URL", DEFAULT_TOKENROUTER_BASE_URL),
        },
    }
    return {
        "prefer_free_models": bool(getattr(cfg, "prefer_free_models", False)),
        "providers": providers,
        "active_routing": {
            "fast_decision": _expand_specs(
                [
                    cfg.fast_decision_primary,
                    cfg.fast_decision_fallback,
                    getattr(cfg, "fast_decision_free_fallback", ""),
                ]
            ),
            "vision_navigator": _expand_specs(
                [
                    cfg.vision_navigator_primary,
                    cfg.vision_navigator_fallback,
                    getattr(cfg, "vision_navigator_free_fallback", ""),
                ]
            ),
            "planner": _expand_specs(
                [
                    cfg.planner_primary,
                    cfg.planner_fallback,
                    getattr(cfg, "planner_free_fallback", ""),
                ]
            ),
        },
        "free_models": [m for m in SUPPORTED_MODEL_CATALOG if m["is_free"]],
        "paid_models": [m for m in SUPPORTED_MODEL_CATALOG if not m["is_free"]],
    }


def _lookup_pricing(model_name: str) -> tuple[Decimal, Decimal]:
    if is_free_model(model_name):
        return ZERO_COST_PRICING
    normalized = (model_name or "").strip().lower()
    if ":" in normalized:
        prefix, rest = normalized.split(":", 1)
        if prefix in SUPPORTED_PROVIDERS:
            normalized = rest.strip()
    if normalized in MODEL_PRICING_PER_MILLION_USD:
        return MODEL_PRICING_PER_MILLION_USD[normalized]
    for key, rates in MODEL_PRICING_PER_MILLION_USD.items():
        if key in normalized:
            return rates
    return DEFAULT_PRICING_PER_MILLION_USD


def _extract_provider_reported_cost(result: Any) -> tuple[Optional[Decimal], Optional[str]]:
    """Inspect pydantic-ai response messages for OpenRouter/TokenRouter cost and actual model_name."""
    reported_cost: Optional[Decimal] = None
    actual_model_name: Optional[str] = None
    messages_getter = getattr(result, "new_messages", None) or getattr(
        result, "all_messages", None
    )
    if not callable(messages_getter):
        return None, None
    try:
        messages = messages_getter()
    except Exception:
        return None, None

    total_reported = Decimal("0")
    found_cost = False
    for msg in messages:
        msg_model = getattr(msg, "model_name", None)
        if isinstance(msg_model, str) and msg_model.strip():
            actual_model_name = msg_model.strip()

        details = getattr(msg, "provider_details", None)
        if isinstance(details, dict):
            raw_cost = details.get("cost")
            if raw_cost is None and isinstance(details.get("usage"), dict):
                raw_cost = details["usage"].get("cost")
            if raw_cost is not None:
                try:
                    total_reported += Decimal(str(raw_cost))
                    found_cost = True
                except Exception:
                    pass

    if found_cost:
        reported_cost = total_reported.quantize(COST_QUANTIZE, rounding=ROUND_HALF_UP)
    return reported_cost, actual_model_name


def extract_usage_and_cost(result: Any, default_model_name: str) -> UsageMetrics:
    """
    Extract prompt/completion token counts and exact/estimated USD cost from a pydantic-ai RunResult.

    Free-tier models (`:free`, `-free`, `openrouter/free`) automatically record $0.000000 cost.
    """
    prompt_tokens = 0
    completion_tokens = 0

    usage_attr = getattr(result, "usage", None)
    if usage_attr is not None:
        try:
            if (
                callable(usage_attr)
                and not hasattr(usage_attr, "input_tokens")
                and not hasattr(usage_attr, "request_tokens")
            ):
                usage = usage_attr()
            else:
                usage = usage_attr
            raw_in = getattr(usage, "input_tokens", None)
            if raw_in is None:
                raw_in = getattr(usage, "request_tokens", 0)
            raw_out = getattr(usage, "output_tokens", None)
            if raw_out is None:
                raw_out = getattr(usage, "response_tokens", 0)
            prompt_tokens = max(0, int(raw_in or 0))
            completion_tokens = max(0, int(raw_out or 0))
        except Exception:
            logger.debug("Unable to read RunResult.usage", exc_info=True)

    reported_cost, actual_model = _extract_provider_reported_cost(result)
    model_used = actual_model or default_model_name

    if reported_cost is not None:
        estimated_cost = max(Decimal("0.000000"), reported_cost)
    else:
        in_rate, out_rate = _lookup_pricing(model_used)
        million = Decimal("1000000")
        raw_usd = (
            (Decimal(prompt_tokens) * in_rate / million)
            + (Decimal(completion_tokens) * out_rate / million)
        )
        estimated_cost = raw_usd.quantize(COST_QUANTIZE, rounding=ROUND_HALF_UP)

    return UsageMetrics(
        prompt_tokens=prompt_tokens,
        completion_tokens=completion_tokens,
        estimated_cost_usd=estimated_cost,
        model_used=model_used[:128],
    )
