"""Browser engine modules for TerBet VPS Worker (Apostate + Patchright)."""

from worker.browsers.apostate_pool import (
    ApostateBrowserPool,
    ManagedProviderBrowser,
    ProviderBrowserConfig,
)
from worker.browsers.keepalive import KEEPALIVE_INIT_SCRIPT, install_keepalive
from worker.browsers.network_filter import (
    DEFAULT_BLOCKED_PATTERNS,
    attach_bloat_filter,
    should_block_url,
)
from worker.browsers.ws_sniffer import (
    DecodedRoundEvent,
    TabWatchdogStatus,
    WebSocketSniffer,
    parse_crash_multiplier,
)

__all__ = [
    "ApostateBrowserPool",
    "DEFAULT_BLOCKED_PATTERNS",
    "DecodedRoundEvent",
    "KEEPALIVE_INIT_SCRIPT",
    "ManagedProviderBrowser",
    "ProviderBrowserConfig",
    "TabWatchdogStatus",
    "WebSocketSniffer",
    "attach_bloat_filter",
    "install_keepalive",
    "parse_crash_multiplier",
    "should_block_url",
]
