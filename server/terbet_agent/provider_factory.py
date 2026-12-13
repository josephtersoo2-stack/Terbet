from concurrent.futures import ThreadPoolExecutor
from dataclasses import dataclass
from decimal import Decimal, ROUND_HALF_UP
import inspect
import ipaddress
import logging
from typing import Any, Iterable, Optional
from urllib.parse import urlparse

from django.conf import settings
from django.core.cache import cache
from django.utils import timezone
import httpx

from api.models import AiPromptConfig

logger = logging.getLogger(__name__)

SUPPORTED_PROVIDERS = ("google", "openrouter", "tokenrouter")
DEFAULT_TOKENROUTER_BASE_URL = "https://api.tokenrouter.com/v1"

# Curated catalog of recommended paid & zero-cost ($0.00) models across all 3 allowed providers
SUPPORTED_MODEL_CATALOG: list[dict[str, Any]] = [
    # Direct Gemini API (google:)
    {
        "spec": "google:gemini-3.8-flash",
        "provider": "google",
        "tier": "vision",
        "is_free": False,
        "supports_vision": True,
        "notes": "Direct Gemini 3.8 Flash API — pinned primary multimodal Vision & fast agent model.",
    },
    {
        "spec": "google:gemini-flash-latest",
        "provider": "google",
        "tier": "fast",
        "is_free": False,
        "supports_vision": True,
        "notes": "Direct Gemini API latest Flash alias — resilient Vision & fast fallback.",
    },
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
    "gemini-3.8-flash": (Decimal("0.15"), Decimal("0.60")),
    "gemini-flash-latest": (Decimal("0.15"), Decimal("0.60")),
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


LIVE_MODELS_CACHE_TTL_SECONDS = 60
GOOGLE_MODELS_ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/models"
OPENROUTER_MODELS_ENDPOINT = "https://openrouter.ai/api/v1/models"


def _validate_https_public_url(raw_url: str) -> str:
    """Validate that an outbound provider base URL is strict HTTPS and non-private/non-loopback."""
    cleaned = (raw_url or "").strip().rstrip("/")
    parsed = urlparse(cleaned)
    if parsed.scheme != "https" or not parsed.hostname:
        raise ProviderConfigurationError(
            "Provider base URL must use https:// with a valid hostname."
        )
    host = parsed.hostname.strip().lower()
    if host in ("localhost", "localhost.localdomain") or host.endswith(".local"):
        raise ProviderConfigurationError(
            "Provider base URL cannot target local or internal hosts."
        )
    try:
        ip = ipaddress.ip_address(host)
        if (
            ip.is_private
            or ip.is_loopback
            or ip.is_link_local
            or ip.is_multicast
            or ip.is_reserved
            or ip.is_unspecified
        ):
            raise ProviderConfigurationError(
                "Provider base URL cannot target private or link-local IP addresses."
            )
    except ValueError:
        # Valid DNS hostname
        pass
    return cleaned


def _parse_optional_float(raw_value: Any) -> Optional[float]:
    if raw_value is None or raw_value == "":
        return None
    try:
        val = float(raw_value)
        return val if val >= 0 else None
    except (TypeError, ValueError):
        return None


def _format_price_per_million(price_per_token: Optional[float]) -> Optional[str]:
    if price_per_token is None:
        return None
    if price_per_token == 0.0:
        return "0.00"
    # OpenRouter reports USD per token (e.g. 0.00000015), whereas some gateways report per 1M.
    # If value is tiny (< 0.01), convert per-token to per-1M tokens for consistent display.
    per_million = price_per_token * 1_000_000 if price_per_token < 0.01 else price_per_token
    return f"{per_million:.4f}".rstrip("0").rstrip(".") or "0"


def _fetch_google_live_models(api_key: str) -> tuple[dict[str, Any], list[dict[str, Any]]]:
    if not api_key:
        return (
            {
                "configured": False,
                "ok": False,
                "count": 0,
                "error": "GOOGLE_API_KEY is not set in server/.env.",
                "source": "live",
            },
            [],
        )
    try:
        with httpx.Client(
            timeout=httpx.Timeout(12.0, connect=5.0),
            follow_redirects=False,
        ) as client:
            resp = client.get(
                GOOGLE_MODELS_ENDPOINT,
                params={"pageSize": 200},
                headers={"x-goog-api-key": api_key},
            )
        if resp.status_code >= 400:
            return (
                {
                    "configured": True,
                    "ok": False,
                    "count": 0,
                    "error": f"Google Gemini API returned HTTP {resp.status_code}.",
                    "source": "live",
                },
                [],
            )
        payload = resp.json()
        raw_models = payload.get("models") if isinstance(payload, dict) else []
        results: list[dict[str, Any]] = []
        for item in raw_models or []:
            if not isinstance(item, dict):
                continue
            methods = item.get("supportedGenerationMethods") or []
            if "generateContent" not in methods:
                continue
            raw_name = str(item.get("name") or "").strip()
            if not raw_name:
                continue
            model_id = raw_name[7:] if raw_name.startswith("models/") else raw_name
            lower_id = model_id.lower()
            if "embedding" in lower_id or lower_id.startswith("aqa"):
                continue
            spec = f"google:{model_id}"
            display_name = str(item.get("displayName") or model_id).strip()
            supports_vision = any(
                token in lower_id
                for token in ("gemini-1.5", "gemini-2", "gemini-3", "vision", "flash", "pro")
            )
            results.append(
                {
                    "spec": spec,
                    "provider": "google",
                    "id": model_id,
                    "name": display_name,
                    "is_free": is_free_model(spec),
                    "supports_vision": supports_vision,
                    "context_length": item.get("inputTokenLimit"),
                    "prompt_price_per_m": None,
                    "completion_price_per_m": None,
                    "description": str(item.get("description") or "")[:180],
                }
            )
        return (
            {
                "configured": True,
                "ok": True,
                "count": len(results),
                "error": None,
                "source": "live",
            },
            results,
        )
    except Exception as exc:
        logger.warning("Failed fetching live Google Gemini models: %s", exc)
        return (
            {
                "configured": True,
                "ok": False,
                "count": 0,
                "error": f"Google Gemini fetch error: {type(exc).__name__}",
                "source": "live",
            },
            [],
        )


def _fetch_openrouter_live_models(
    api_key: str,
    app_url: str,
) -> tuple[dict[str, Any], list[dict[str, Any]]]:
    configured = bool(api_key)
    headers: dict[str, str] = {
        "X-Title": "TerBet AI Agent",
    }
    if app_url:
        headers["HTTP-Referer"] = app_url
    if api_key:
        headers["Authorization"] = f"Bearer {api_key}"

    try:
        with httpx.Client(
            timeout=httpx.Timeout(12.0, connect=5.0),
            follow_redirects=False,
        ) as client:
            resp = client.get(OPENROUTER_MODELS_ENDPOINT, headers=headers)
        if resp.status_code >= 400:
            return (
                {
                    "configured": configured,
                    "ok": False,
                    "count": 0,
                    "error": f"OpenRouter API returned HTTP {resp.status_code}.",
                    "source": "live",
                },
                [],
            )
        payload = resp.json()
        raw_models = payload.get("data") if isinstance(payload, dict) else []
        results: list[dict[str, Any]] = []
        for item in raw_models or []:
            if not isinstance(item, dict):
                continue
            model_id = str(item.get("id") or "").strip()
            if not model_id:
                continue
            spec = f"openrouter:{model_id}"
            pricing = item.get("pricing") if isinstance(item.get("pricing"), dict) else {}
            prompt_price = _parse_optional_float(pricing.get("prompt"))
            completion_price = _parse_optional_float(pricing.get("completion"))
            price_is_zero = (
                prompt_price is not None
                and completion_price is not None
                and prompt_price == 0.0
                and completion_price == 0.0
            )
            free_flag = is_free_model(spec) or price_is_zero
            arch = (
                item.get("architecture")
                if isinstance(item.get("architecture"), dict)
                else {}
            )
            input_mods = [str(m).lower() for m in (arch.get("input_modalities") or [])]
            modality_str = str(arch.get("modality") or "").lower()
            supports_vision = ("image" in input_mods) or ("image" in modality_str)
            results.append(
                {
                    "spec": spec,
                    "provider": "openrouter",
                    "id": model_id,
                    "name": str(item.get("name") or model_id).strip(),
                    "is_free": free_flag,
                    "supports_vision": supports_vision,
                    "context_length": item.get("context_length"),
                    "prompt_price_per_m": _format_price_per_million(prompt_price),
                    "completion_price_per_m": _format_price_per_million(completion_price),
                    "description": str(item.get("description") or "")[:180],
                }
            )
        return (
            {
                "configured": configured,
                "ok": True,
                "count": len(results),
                "error": (
                    None
                    if configured
                    else "Catalog loaded live; set OPENROUTER_API_KEY in server/.env to route calls."
                ),
                "source": "live",
            },
            results,
        )
    except Exception as exc:
        logger.warning("Failed fetching live OpenRouter models: %s", exc)
        return (
            {
                "configured": configured,
                "ok": False,
                "count": 0,
                "error": f"OpenRouter fetch error: {type(exc).__name__}",
                "source": "live",
            },
            [],
        )


def _fetch_tokenrouter_live_models(
    api_key: str,
    base_url: str,
) -> tuple[dict[str, Any], list[dict[str, Any]]]:
    if not api_key:
        return (
            {
                "configured": False,
                "ok": False,
                "count": 0,
                "error": "TOKENROUTER_API_KEY is not set in server/.env.",
                "source": "live",
            },
            [],
        )
    try:
        safe_base = _validate_https_public_url(base_url or DEFAULT_TOKENROUTER_BASE_URL)
        with httpx.Client(
            timeout=httpx.Timeout(12.0, connect=5.0),
            follow_redirects=False,
        ) as client:
            resp = client.get(
                f"{safe_base}/models",
                headers={"Authorization": f"Bearer {api_key}"},
            )
        if resp.status_code >= 400:
            return (
                {
                    "configured": True,
                    "ok": False,
                    "count": 0,
                    "error": f"TokenRouter API returned HTTP {resp.status_code}.",
                    "source": "live",
                },
                [],
            )
        payload = resp.json()
        raw_models = []
        if isinstance(payload, dict):
            raw_models = payload.get("data") or payload.get("models") or []
        elif isinstance(payload, list):
            raw_models = payload

        results: list[dict[str, Any]] = []
        for item in raw_models or []:
            if not isinstance(item, dict):
                continue
            model_id = str(item.get("id") or "").strip()
            if not model_id:
                continue
            spec = f"tokenrouter:{model_id}"
            pricing = item.get("pricing") if isinstance(item.get("pricing"), dict) else {}
            raw_prompt = pricing.get("prompt") if "prompt" in pricing else pricing.get("input")
            raw_comp = (
                pricing.get("completion")
                if "completion" in pricing
                else pricing.get("output")
            )
            prompt_price = _parse_optional_float(raw_prompt)
            completion_price = _parse_optional_float(raw_comp)
            price_is_zero = (
                prompt_price is not None
                and completion_price is not None
                and prompt_price == 0.0
                and completion_price == 0.0
            )
            free_flag = is_free_model(spec) or price_is_zero
            caps = (
                item.get("capabilities")
                if isinstance(item.get("capabilities"), dict)
                else {}
            )
            arch = (
                item.get("architecture")
                if isinstance(item.get("architecture"), dict)
                else {}
            )
            input_mods = [
                str(m).lower()
                for m in (arch.get("input_modalities") or item.get("modalities") or [])
            ]
            lower_id = model_id.lower()
            supports_vision = bool(
                caps.get("vision")
                or caps.get("image")
                or caps.get("multimodal")
                or ("image" in input_mods)
                or ("vision" in lower_id)
                or ("omni" in lower_id)
                or ("gemini" in lower_id)
            )
            results.append(
                {
                    "spec": spec,
                    "provider": "tokenrouter",
                    "id": model_id,
                    "name": str(item.get("name") or model_id).strip(),
                    "is_free": free_flag,
                    "supports_vision": supports_vision,
                    "context_length": item.get("context_length")
                    or item.get("context_window"),
                    "prompt_price_per_m": _format_price_per_million(prompt_price),
                    "completion_price_per_m": _format_price_per_million(completion_price),
                    "description": str(item.get("description") or "")[:180],
                }
            )
        return (
            {
                "configured": True,
                "ok": True,
                "count": len(results),
                "error": None,
                "source": "live",
            },
            results,
        )
    except ProviderConfigurationError as exc:
        return (
            {
                "configured": True,
                "ok": False,
                "count": 0,
                "error": str(exc),
                "source": "live",
            },
            [],
        )
    except Exception as exc:
        logger.warning("Failed fetching live TokenRouter models: %s", exc)
        return (
            {
                "configured": True,
                "ok": False,
                "count": 0,
                "error": f"TokenRouter fetch error: {type(exc).__name__}",
                "source": "live",
            },
            [],
        )


def fetch_live_provider_models(
    provider_filter: str = "all",
    force_refresh: bool = False,
) -> dict[str, Any]:
    """
    Dynamically fetch real-time model catalogs directly from Google Gemini, OpenRouter,
    and TokenRouter `/models` endpoints (no hardcoded model lists).
    """
    normalized_filter = (provider_filter or "all").strip().lower()
    if normalized_filter != "all" and normalized_filter not in SUPPORTED_PROVIDERS:
        normalized_filter = "all"

    cache_key = f"terbet:admin_live_models:{normalized_filter}"
    if not force_refresh:
        try:
            cached_payload = cache.get(cache_key)
            if isinstance(cached_payload, dict):
                return {**cached_payload, "cached": True}
        except Exception:
            logger.debug("Cache unavailable when reading live AI models", exc_info=True)

    google_key = (getattr(settings, "GOOGLE_API_KEY", "") or "").strip()
    openrouter_key = (getattr(settings, "OPENROUTER_API_KEY", "") or "").strip()
    openrouter_url = (
        getattr(settings, "OPENROUTER_APP_URL", "") or "https://api.tersoo.name.ng"
    ).strip()
    tokenrouter_key = (getattr(settings, "TOKENROUTER_API_KEY", "") or "").strip()
    tokenrouter_url = (
        getattr(settings, "TOKENROUTER_BASE_URL", "") or DEFAULT_TOKENROUTER_BASE_URL
    ).strip()

    target_providers = (
        list(SUPPORTED_PROVIDERS)
        if normalized_filter == "all"
        else [normalized_filter]
    )

    provider_statuses: dict[str, dict[str, Any]] = {}
    all_models: list[dict[str, Any]] = []
    seen_specs: set[str] = set()

    def _run_provider(name: str) -> tuple[str, dict[str, Any], list[dict[str, Any]]]:
        if name == "google":
            st, items = _fetch_google_live_models(google_key)
            return name, st, items
        if name == "openrouter":
            st, items = _fetch_openrouter_live_models(openrouter_key, openrouter_url)
            return name, st, items
        st, items = _fetch_tokenrouter_live_models(tokenrouter_key, tokenrouter_url)
        return name, st, items

    with ThreadPoolExecutor(max_workers=len(target_providers)) as pool:
        futures = [pool.submit(_run_provider, p) for p in target_providers]
        for fut in futures:
            p_name, p_status, p_items = fut.result()
            provider_statuses[p_name] = p_status
            for model_row in p_items:
                spec = model_row["spec"]
                if spec not in seen_specs:
                    seen_specs.add(spec)
                    all_models.append(model_row)

    all_models.sort(
        key=lambda m: (
            0 if m.get("is_free") else 1,
            m.get("provider", ""),
            str(m.get("name", "")).lower(),
        )
    )

    payload = {
        "fetched_at": timezone.now().isoformat(),
        "cached": False,
        "provider_filter": normalized_filter,
        "providers": provider_statuses,
        "total_models": len(all_models),
        "free_models_count": sum(1 for m in all_models if m.get("is_free")),
        "models": all_models,
    }

    try:
        cache.set(cache_key, payload, timeout=LIVE_MODELS_CACHE_TTL_SECONDS)
    except Exception:
        logger.debug("Cache unavailable when storing live AI models", exc_info=True)

    return payload
