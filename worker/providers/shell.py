"""ProviderShell separating profile/proxy/session/lobby/currency from GamePanelDriver."""

from __future__ import annotations

from dataclasses import dataclass
from pathlib import Path
from typing import Any

from worker.providers.drivers.base import (
    CALIBRATE_ON_CONTABO,
    DriverBetVerificationError,
    GamePanelDriver,
)


@dataclass(frozen=True)
class ProviderShellConfig:
    """Site-level shell configuration (all live selectors marked CALIBRATE_ON_CONTABO)."""

    provider_id: str
    login_url: str
    lobby_url: str
    auth_wall_selector: str = "[data-auth-wall='true'], .captcha-overlay, input[type='password']"
    currency_selector: str = "[data-field='currency'], .wallet-currency, #currency"
    expected_currency: str = "NGN"
    calibration_status: str = CALIBRATE_ON_CONTABO


DEFAULT_PROVIDER_SHELLS: dict[str, ProviderShellConfig] = {
    "bcgame": ProviderShellConfig(
        provider_id="bcgame",
        login_url="https://bc.game/login",
        lobby_url="https://bc.game/game/crash",
    ),
    "football": ProviderShellConfig(
        provider_id="football",
        login_url="https://www.football.com/ng/",
        lobby_url="https://www.football.com/ng/games",
    ),
    "ilotbet": ProviderShellConfig(
        provider_id="ilotbet",
        login_url="https://www.ilotbet.com/",
        lobby_url="https://www.ilotbet.com/games",
    ),
}


class ProviderShell:
    """Manages isolated profile, proxy wiring metadata, session check, lobby nav, and NGN check."""

    def __init__(
        self,
        config: ProviderShellConfig,
        *,
        profile_dir: Path,
        proxy_config: Any = None,
    ) -> None:
        self.config = config
        self.profile_dir = Path(profile_dir)
        self.proxy_config = proxy_config

    @property
    def provider_id(self) -> str:
        return self.config.provider_id

    async def check_session_logged_in(self, page: Any) -> bool:
        """Return False if an auth wall, CAPTCHA, or login password field is visible."""
        el = page.locator(self.config.auth_wall_selector).first
        if await el.count() > 0 and await el.is_visible():
            return False
        return True

    async def assert_currency_ngn(self, page_or_frame: Any) -> str:
        """Verify wallet header currency matches NGN (fails closed if missing or wrong currency)."""
        el = page_or_frame.locator(self.config.currency_selector).first
        if await el.count() == 0:
            raise DriverBetVerificationError(
                f"{self.provider_id}: currency indicator not found ({self.config.currency_selector})"
            )
        text = (await el.text_content() or "").strip().upper()
        if self.config.expected_currency.upper() not in text:
            raise DriverBetVerificationError(
                f"{self.provider_id}: expected currency {self.config.expected_currency}, got {text!r}"
            )
        return text

    async def navigate_to_game(self, page: Any, driver: GamePanelDriver) -> Any:
        """Open the game using its driver (lobby tile click for iframes or direct route for native)."""
        return await driver.open_game(page)
