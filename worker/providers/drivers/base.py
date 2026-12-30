"""Reusable GamePanelDriver protocol, error types, and Decimal DOM helpers.

Live sportsbook DOM selectors and WebSocket frame patterns are tagged
``CALIBRATE_ON_CONTABO`` so nothing implies pre-verified production selectors.
"""

from __future__ import annotations

from dataclasses import dataclass
from decimal import Decimal, InvalidOperation, ROUND_HALF_UP
import re
from typing import Any, Protocol, runtime_checkable

from worker.browsers.ws_sniffer import DecodedRoundEvent

CALIBRATE_ON_CONTABO = "CALIBRATE_ON_CONTABO"

_DECIMAL_RE = re.compile(r"[-+]?\d+(?:,\d{3})*(?:\.\d+)?")


class DriverError(Exception):
    """Base error raised by game panel drivers."""


class DriverBetVerificationError(DriverError):
    """Raised when panel state, toggle state, or read-back values fail verification (fail closed)."""


class DriverCouponDetectedError(DriverError):
    """Raised when a FreeBet or Coupon button is detected on Panel 1 (abort wager to protect cash P&L)."""


@dataclass(frozen=True)
class PreparedBetSnapshot:
    """Verified live DOM read-back captured immediately prior to clicking Bet."""

    provider_id: str
    game_id: str
    stake_ngn: Decimal
    auto_cashout: Decimal
    auto_bet_off: bool
    auto_cashout_on: bool
    button_label: str
    panel_index: int = 0


@runtime_checkable
class GamePanelDriver(Protocol):
    """Protocol separating per-game betting panel mechanics from ProviderShell."""

    provider_id: str
    game_id: str
    frame_match_patterns: tuple[str, ...]

    async def open_game(self, page: Any) -> Any:
        """Navigate to the game and return the active Frame or Page hosting Panel 1."""
        ...

    async def ensure_panel_ready(self, frame_or_page: Any) -> None:
        """Run on load, after reloads, and before every bet (sub-tab, toggle-ON, Panel-1 checks)."""
        ...

    async def read_balance(self, frame_or_page: Any) -> Decimal:
        """Parse provider-specific NGN wallet balance strictly as Decimal."""
        ...

    async def prepare_and_verify_bet(
        self,
        frame_or_page: Any,
        stake: Decimal,
        auto_cashout: Decimal,
    ) -> PreparedBetSnapshot:
        """Set stake/cashout, read back live DOM values + toggle state + button phase, fail closed on mismatch."""
        ...

    async def click_bet(self, frame_or_page: Any) -> None:
        """Click the verified Panel-1 submit button."""
        ...

    def parse_ws_frame(self, payload: str | bytes) -> DecodedRoundEvent | None:
        """Decode round lifecycle frames into DecodedRoundEvent (Decimal multiplier)."""
        ...


def parse_decimal_token(raw: str | None, *, strip_suffix: str = "") -> Decimal | None:
    """Extract a Decimal strictly from displayed DOM text without float conversion."""
    if raw is None:
        return None
    text = raw.strip()
    if strip_suffix:
        text = text.replace(strip_suffix, "").replace(strip_suffix.upper(), "").strip()
    text = text.replace("₦", "").replace("NGN", "").replace("ngn", "").strip()
    m = _DECIMAL_RE.search(text)
    if not m:
        return None
    cleaned = m.group(0).replace(",", "")
    try:
        return Decimal(cleaned)
    except InvalidOperation:
        return None


def parse_ngn_balance(raw: str | None, pattern: re.Pattern[str] | None = None) -> Decimal:
    """Parse an NGN balance string into Decimal, failing closed if missing/invalid."""
    if not raw:
        raise DriverBetVerificationError("Balance text is empty")
    text = raw.strip()
    if pattern is not None:
        m = pattern.search(text)
        if not m:
            raise DriverBetVerificationError(f"Balance text did not match expected NGN pattern: {text!r}")
        token = m.group(1) if m.groups() else m.group(0)
        val = parse_decimal_token(token)
    else:
        val = parse_decimal_token(text)
    if val is None or val < Decimal("0"):
        raise DriverBetVerificationError(f"Unable to parse non-negative NGN balance from {text!r}")
    return val.quantize(Decimal("0.01"), rounding=ROUND_HALF_UP)


def parse_decimal_multiplier(raw: str | None) -> Decimal:
    """Parse a multiplier value (stripping trailing 'x'/'X') strictly into Decimal."""
    val = parse_decimal_token(raw, strip_suffix="x")
    if val is None or val <= Decimal("0"):
        raise DriverBetVerificationError(f"Invalid multiplier value read back: {raw!r}")
    return val


def format_stake(stake: Decimal, decimal_places: int = 2) -> str:
    """Format Decimal stake according to game precision (0=integer, 2=kobo)."""
    if decimal_places <= 0:
        quantized = stake.quantize(Decimal("1"), rounding=ROUND_HALF_UP)
        if quantized != stake:
            raise DriverBetVerificationError(
                f"Stake {stake} must be a whole integer for decimal_places={decimal_places}"
            )
        return str(int(quantized))
    fmt = Decimal("1").scaleb(-decimal_places)
    return str(stake.quantize(fmt, rounding=ROUND_HALF_UP))


async def is_toggle_active(locator: Any) -> bool:
    """Detect active/checked state across checkbox, aria-checked, data-state, and CSS classes."""
    tag = await locator.evaluate("el => el.tagName.toLowerCase()")
    if tag == "input":
        input_type = await locator.get_attribute("type")
        if (input_type or "").lower() == "checkbox":
            return bool(await locator.is_checked())

    aria_checked = (await locator.get_attribute("aria-checked") or "").strip().lower()
    if aria_checked == "true":
        return True
    if aria_checked == "false":
        return False

    aria_pressed = (await locator.get_attribute("aria-pressed") or "").strip().lower()
    if aria_pressed == "true":
        return True
    if aria_pressed == "false":
        return False

    aria_selected = (await locator.get_attribute("aria-selected") or "").strip().lower()
    if aria_selected == "true":
        return True
    if aria_selected == "false":
        return False

    data_state = (await locator.get_attribute("data-state") or "").strip().lower()
    if data_state in ("on", "checked", "active", "enabled", "true"):
        return True
    if data_state in ("off", "unchecked", "inactive", "disabled", "false"):
        return False

    data_active = (await locator.get_attribute("data-active") or "").strip().lower()
    if data_active == "true":
        return True
    if data_active == "false":
        return False

    cls = (await locator.get_attribute("class") or "").lower().split()
    if any(tok in ("active", "checked", "enabled", "is-on", "on", "toggled") for tok in cls):
        return True
    if "input-switch" in cls:
        return "off" not in cls
    return False


async def set_toggle_state(locator: Any, *, desired: bool, label: str) -> None:
    """Ensure a toggle matches desired state, clicking once if needed and verifying read-back."""
    current = await is_toggle_active(locator)
    if current != desired:
        await locator.click()
        after = await is_toggle_active(locator)
        if after != desired:
            raise DriverBetVerificationError(
                f"Toggle {label!r} failed verification: expected {desired}, got {after}"
            )


async def match_game_frame(
    page: Any,
    patterns: tuple[str, ...],
    *,
    timeout_ms: int = 5000,
) -> Any:
    """Find a nested game Frame matching URL fingerprint patterns (never hardcoded session tokens)."""
    import asyncio

    deadline = asyncio.get_running_loop().time() + (timeout_ms / 1000.0)
    lowered = tuple(p.lower() for p in patterns if p)
    while True:
        for frame in getattr(page, "frames", ()):
            if frame is page.main_frame:
                continue
            url = (getattr(frame, "url", "") or "").lower()
            if any(p in url for p in lowered):
                return frame
        if asyncio.get_running_loop().time() >= deadline:
            break
        await asyncio.sleep(0.1)
    raise DriverBetVerificationError(
        f"Could not find game iframe matching patterns {patterns!r}"
    )


async def wait_and_fill_verified_input(
    locator: Any,
    value: str,
    *,
    label: str,
    commit_with_typing: bool = False,
) -> str:
    """Verify input is enabled/editable before typing, commit reactive framework events, and return read-back value."""
    import asyncio

    if not await locator.is_visible():
        raise DriverBetVerificationError(f"Input {label!r} is not visible")
    if await locator.is_disabled():
        raise DriverBetVerificationError(f"Input {label!r} is disabled (cannot type)")
    readonly = await locator.get_attribute("readonly")
    if readonly is not None and readonly.lower() not in ("false", "0"):
        raise DriverBetVerificationError(f"Input {label!r} is readonly")

    if commit_with_typing:
        await locator.click()
        await locator.press("Control+A")
        await locator.type(value, delay=20)
        await locator.press("Enter")
        try:
            await locator.evaluate(
                "el => { el.dispatchEvent(new Event('input', {bubbles:true})); "
                "el.dispatchEvent(new Event('change', {bubbles:true})); el.blur(); }"
            )
        except Exception:
            pass
        await asyncio.sleep(0.2)
    else:
        await locator.fill(value)
    return (await locator.input_value()).strip()
