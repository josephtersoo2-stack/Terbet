"""Isolated persistent Apostate browser pool (3 processes, 2 tabs per provider)."""

from __future__ import annotations

from collections.abc import Callable, Sequence
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import apostate

from worker.browsers.keepalive import install_keepalive
from worker.browsers.network_filter import attach_bloat_filter

JPEG_MAGIC_BYTES = b"\xff\xd8\xff"
MAX_JPEG_BYTES = 512 * 1024


@dataclass(frozen=True)
class ProviderBrowserConfig:
    """Isolated persistent browser settings for a single sportsbook provider."""

    provider: str
    user_data_dir: Path
    game_1: str
    game_2: str = ""
    proxy: Any | None = None
    fingerprint_platform: str = "windows"
    timezone: str = "Africa/Lagos"
    locale: str = "en-NG"
    headless: bool = False
    extra_blocked_patterns: Sequence[str] | None = None
    on_blocked_request: Callable[[str], None] | None = None
    geoip: bool | None = None


@dataclass
class ManagedProviderBrowser:
    config: ProviderBrowserConfig
    context: Any
    tab_1: Any
    tab_2: Any | None
    pages: dict[str, Any]


class ApostateBrowserPool:
    """Manages completely isolated persistent Apostate browser processes.

    Never calls browser.new_context() across providers — each provider launches
    its own launch_persistent_context_async(user_data_dir, ...) process and opens
    only its configured non-empty game tabs (1 tab when game_2 is empty).
    """

    def __init__(
        self,
        *,
        cache_dir: str | Path | None = None,
        binary_path: str | Path | None = None,
    ) -> None:
        self.cache_dir = Path(cache_dir) if cache_dir is not None else None
        self.binary_path = Path(binary_path) if binary_path is not None else None
        self._providers: dict[str, ManagedProviderBrowser] = {}

    @property
    def providers(self) -> dict[str, ManagedProviderBrowser]:
        return dict(self._providers)

    async def launch_provider(self, cfg: ProviderBrowserConfig) -> ManagedProviderBrowser:
        """Launch one isolated persistent Apostate context with keep-alive + bloat filter."""
        if cfg.provider in self._providers:
            raise ValueError(f"Provider browser already launched: {cfg.provider!r}")

        cfg.user_data_dir.mkdir(parents=True, exist_ok=True)
        # Enable GeoIP lookup only when explicitly requested or when using a real proxy
        use_geoip = (cfg.proxy is not None) if cfg.geoip is None else cfg.geoip

        launch_kwargs: dict[str, Any] = {
            "fingerprint_platform": cfg.fingerprint_platform,
            "timezone": cfg.timezone,
            "locale": cfg.locale,
            "geoip": use_geoip,
            "headless": cfg.headless,
            "context_options": {
                "timezone_id": cfg.timezone,
                "locale": cfg.locale,
            },
        }
        if cfg.proxy is not None:
            launch_kwargs["proxy"] = cfg.proxy
        if self.cache_dir is not None:
            launch_kwargs["cache_dir"] = str(self.cache_dir)
        if self.binary_path is not None:
            launch_kwargs["binary_path"] = str(self.binary_path)

        context = await apostate.launch_persistent_context_async(
            cfg.user_data_dir,
            **launch_kwargs,
        )

        game_2 = (cfg.game_2 or "").strip()
        try:
            await install_keepalive(context)
            await attach_bloat_filter(
                context,
                blocked_patterns=cfg.extra_blocked_patterns,
                on_blocked=cfg.on_blocked_request,
            )

            existing_pages = list(context.pages)
            tab_1 = existing_pages[0] if existing_pages else await context.new_page()
            tab_2 = await context.new_page() if game_2 else None
        except Exception:
            await context.close()
            raise

        pages: dict[str, Any] = {cfg.game_1: tab_1}
        if game_2 and tab_2 is not None:
            pages[game_2] = tab_2

        managed = ManagedProviderBrowser(
            config=cfg,
            context=context,
            tab_1=tab_1,
            tab_2=tab_2,
            pages=pages,
        )
        self._providers[cfg.provider] = managed
        return managed

    def get_context(self, provider: str) -> Any:
        return self._providers[provider].context

    def get_page(self, provider: str, game: str) -> Any:
        return self._providers[provider].pages[game]

    async def capture_jpeg(self, provider: str, game: str, *, quality: int = 55) -> bytes:
        """Capture a compressed JPEG screenshot verified as FFD8FF and <= 512 KB."""
        page = self.get_page(provider, game)
        data: bytes = await page.screenshot(type="jpeg", quality=quality)
        if len(data) > MAX_JPEG_BYTES and quality > 30:
            data = await page.screenshot(type="jpeg", quality=30)
        if not data.startswith(JPEG_MAGIC_BYTES):
            raise ValueError(f"Captured screenshot for {provider}/{game} is not a valid JPEG")
        if len(data) > MAX_JPEG_BYTES:
            raise ValueError(
                f"Captured JPEG for {provider}/{game} exceeds {MAX_JPEG_BYTES} bytes ({len(data)})"
            )
        return data

    async def close_provider(self, provider: str) -> None:
        managed = self._providers.pop(provider, None)
        if managed is not None:
            await managed.context.close()

    async def close_all(self) -> None:
        for provider in list(self._providers.keys()):
            await self.close_provider(provider)
