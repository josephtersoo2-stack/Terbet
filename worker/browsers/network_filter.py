"""Playwright/Patchright route filter blocking non-essential proxy bandwidth bloat."""

from __future__ import annotations

from collections.abc import Callable, Sequence
import re
from urllib.parse import urlparse

DEFAULT_BLOCKED_PATTERNS: tuple[str, ...] = (
    # Third-party analytics & trackers
    r"google-analytics\.com",
    r"googletagmanager\.com",
    r"doubleclick\.net",
    r"connect\.facebook\.net",
    r"hotjar\.com",
    r"mixpanel\.com",
    r"amplitude\.com",
    r"segment\.io",
    r"sentry\.io",
    r"/analytics(/|\?|$)",
    r"/tracker(/|\?|$)",
    # Live chat & marketing widgets
    r"intercom\.io",
    r"zendesk\.com",
    r"tawk\.to",
    r"livechatinc\.com",
    r"onesignal\.com",
    # Heavy promotional videos & streams
    r"\.(mp4|webm|m3u8|ogv)(\?|$)",
)

LOOPBACK_HOSTS: frozenset[str] = frozenset({"127.0.0.1", "localhost", "::1"})


def _compile_patterns(patterns: Sequence[str]) -> tuple[re.Pattern[str], ...]:
    return tuple(re.compile(p, re.IGNORECASE) for p in patterns)


def should_block_url(
    url: str,
    resource_type: str,
    compiled_patterns: Sequence[re.Pattern[str]],
    *,
    allow_loopback_non_matching: bool = True,
) -> bool:
    """Return True if request should be aborted to conserve proxy bandwidth."""
    if resource_type == "websocket":
        return False
    parsed = urlparse(url)
    if parsed.scheme in ("ws", "wss", "data", "blob"):
        return False
    if resource_type == "media":
        if allow_loopback_non_matching and parsed.hostname in LOOPBACK_HOSTS:
            return any(p.search(url) for p in compiled_patterns)
        return True
    return any(p.search(url) for p in compiled_patterns)


async def attach_bloat_filter(
    context_or_page,
    blocked_patterns: Sequence[str] | None = None,
    *,
    on_blocked: Callable[[str], None] | None = None,
) -> None:
    """Attach a route handler aborting analytics, chat widgets, and heavy promo media."""
    compiled = _compile_patterns(
        blocked_patterns if blocked_patterns is not None else DEFAULT_BLOCKED_PATTERNS
    )

    async def _handle_route(route) -> None:
        req = route.request
        url = req.url
        rtype = req.resource_type
        if should_block_url(url, rtype, compiled):
            if on_blocked is not None:
                on_blocked(url)
            await route.abort()
            return
        await route.continue_()

    await context_or_page.route("**/*", _handle_route)
