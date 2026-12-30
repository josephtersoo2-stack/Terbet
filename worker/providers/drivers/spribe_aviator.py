"""Reusable Spribe Aviator driver shared by Football.com and iLotBet (CALIBRATE_ON_CONTABO)."""

from __future__ import annotations

from dataclasses import dataclass, field
from decimal import Decimal
import re
from typing import Any

from worker.browsers.ws_sniffer import DecodedRoundEvent, FrameParser
from worker.providers.base import make_json_crash_parser
from worker.providers.drivers.base import (
    CALIBRATE_ON_CONTABO,
    DriverBetVerificationError,
    PreparedBetSnapshot,
    format_stake,
    is_toggle_active,
    match_game_frame,
    parse_decimal_multiplier,
    parse_decimal_token,
    parse_ngn_balance,
    set_toggle_state,
    wait_and_fill_verified_input,
)


@dataclass
class SpribeAviatorSelectors:
    """Live-calibrated Spribe Aviator selectors (verified on Football.com aviator-next.spribegaming.com)."""

    marker: str = "VERIFIED_ON_CONTABO_FOOTBALL_2026_12_30"
    lobby_tile: str = "[data-game='aviator'], a[href*='aviator'], button:has-text('Aviator')"
    panel_1: str = "app-bet-control, .bet-control, [data-bet-panel]"
    auto_subtab: str = "button.tab:has-text('Auto'), button:has-text('Auto'), [data-subtab='auto']"
    auto_bet_toggle: str = ".auto-bet app-ui-switcher .input-switch, [data-toggle='auto-bet'], input[name='auto_bet'], .auto-bet-toggle"
    auto_cashout_toggle: str = ".cash-out-switcher app-ui-switcher .input-switch, [data-toggle='auto-cashout'], input[name='auto_cashout'], .auto-cashout-toggle"
    stake_input: str = ".bet-block app-spinner input, input[data-field='stake'], input[name='stake'], .spinner input, #stake-input"
    auto_cashout_input: str = ".cashout-block input, input[data-field='auto-cashout'], input[name='auto_cashout_mult'], .cashout-spinner input"
    bet_button: str = "button.btn-success.bet, button[data-action='bet'], button.btn-success, #bet-button"
    balance: str = ".header__balance, [data-field='balance'], .balance-amount, #balance"


@dataclass
class SpribeAviatorDriver:
    """Parameterized Spribe Aviator driver for football/aviator and ilotbet/aviator."""

    provider_id: str
    game_id: str = "aviator"
    frame_match_patterns: tuple[str, ...] = ("aviator-next", "aviator", "spribe")
    lobby_tile_selector: str = ""
    stake_decimal_places: int = 2
    balance_regex: re.Pattern[str] | None = None
    selectors: SpribeAviatorSelectors = field(default_factory=SpribeAviatorSelectors)
    ws_parser: FrameParser | None = None
    calibration_status: str = "VERIFIED_ON_CONTABO_FOOTBALL_2026_12_30"

    def __post_init__(self) -> None:
        if self.ws_parser is None:
            self.ws_parser = make_json_crash_parser(expected_provider=self.provider_id)

    def _panel_1(self, root: Any) -> Any:
        return root.locator(self.selectors.panel_1).first

    async def open_game(self, page: Any) -> Any:
        import asyncio

        # Prefer the actual frame that hosts app-bet-control (Football.com wraps aviator-next inside aviaport)
        for frame in getattr(page, "frames", ()) or ():
            try:
                if await frame.locator(self.selectors.panel_1).count() > 0:
                    return frame
            except Exception:
                continue

        tile_sel = self.lobby_tile_selector or self.selectors.lobby_tile
        try:
            tile = page.locator(tile_sel).first
            if await tile.count() > 0 and await tile.is_visible():
                await tile.click()
        except Exception:
            pass

        # Poll briefly for nested game iframe containing Panel 1 before URL fallback
        deadline = asyncio.get_running_loop().time() + 4.0
        while asyncio.get_running_loop().time() < deadline:
            for frame in getattr(page, "frames", ()) or ():
                try:
                    if await frame.locator(self.selectors.panel_1).count() > 0:
                        return frame
                except Exception:
                    continue
            await asyncio.sleep(0.2)

        try:
            return await match_game_frame(page, self.frame_match_patterns, timeout_ms=2000)
        except DriverBetVerificationError:
            return page

    async def ensure_panel_ready(self, frame_or_page: Any) -> None:
        import asyncio

        panel = self._panel_1(frame_or_page)

        # On Spribe Aviator, Auto toggles live under the 'Auto' sub-tab, not 'Bet'
        auto_tab = panel.locator(self.selectors.auto_subtab).first
        if await auto_tab.count() == 0:
            raise DriverBetVerificationError(f"{self.provider_id}/aviator Panel-1 'Auto' sub-tab not found")
        if not await is_toggle_active(auto_tab):
            await auto_tab.click()
            await asyncio.sleep(0.15)
            if not await is_toggle_active(auto_tab):
                raise DriverBetVerificationError(f"{self.provider_id}/aviator failed to switch to 'Auto' sub-tab")

        auto_bet = panel.locator(self.selectors.auto_bet_toggle).first
        if await auto_bet.count() > 0:
            await set_toggle_state(auto_bet, desired=False, label=f"{self.provider_id}/aviator Auto bet")

        auto_cashout = panel.locator(self.selectors.auto_cashout_toggle).first
        if await auto_cashout.count() == 0:
            raise DriverBetVerificationError(
                f"{self.provider_id}/aviator Panel-1 Auto Cash Out toggle not found"
            )
        if not await is_toggle_active(auto_cashout):
            await set_toggle_state(auto_cashout, desired=True, label=f"{self.provider_id}/aviator Auto Cash Out")
            await asyncio.sleep(0.15)

        cashout_input = panel.locator(self.selectors.auto_cashout_input).first
        if await cashout_input.count() == 0 or await cashout_input.is_disabled():
            raise DriverBetVerificationError(
                f"{self.provider_id}/aviator multiplier input is not enabled/editable"
            )

    async def read_balance(self, frame_or_page: Any) -> Decimal:
        loc = frame_or_page.locator(self.selectors.balance).first
        if await loc.count() == 0:
            raise DriverBetVerificationError(f"{self.provider_id}/aviator balance selector not found")
        raw = await loc.text_content(timeout=2000)
        return parse_ngn_balance(raw, self.balance_regex)

    async def prepare_and_verify_bet(
        self,
        frame_or_page: Any,
        stake: Decimal,
        auto_cashout: Decimal,
    ) -> PreparedBetSnapshot:
        await self.ensure_panel_ready(frame_or_page)
        panel = self._panel_1(frame_or_page)

        stake_str = format_stake(stake, self.stake_decimal_places)
        read_stake_raw = await wait_and_fill_verified_input(
            panel.locator(self.selectors.stake_input).first,
            stake_str,
            label=f"{self.provider_id}/aviator stake",
            commit_with_typing=True,
        )
        read_stake = parse_decimal_token(read_stake_raw)
        expected_stake = stake.quantize(Decimal("1").scaleb(-self.stake_decimal_places))
        if read_stake is None or read_stake != expected_stake:
            raise DriverBetVerificationError(
                f"{self.provider_id}/aviator stake mismatch: expected {expected_stake}, got {read_stake_raw!r}"
            )

        mult_str = str(auto_cashout.quantize(Decimal("0.01")))
        read_mult_raw = await wait_and_fill_verified_input(
            panel.locator(self.selectors.auto_cashout_input).first,
            mult_str,
            label=f"{self.provider_id}/aviator auto_cashout",
            commit_with_typing=True,
        )
        read_mult = parse_decimal_multiplier(read_mult_raw)
        if read_mult != auto_cashout.quantize(Decimal("0.01")):
            raise DriverBetVerificationError(
                f"{self.provider_id}/aviator auto cashout mismatch: expected {auto_cashout}, got {read_mult_raw!r}"
            )

        auto_bet = panel.locator(self.selectors.auto_bet_toggle).first
        auto_bet_off = True if await auto_bet.count() == 0 else not await is_toggle_active(auto_bet)
        auto_cashout_on = await is_toggle_active(panel.locator(self.selectors.auto_cashout_toggle).first)
        if not auto_bet_off:
            raise DriverBetVerificationError(f"{self.provider_id}/aviator Auto bet is ON")
        if not auto_cashout_on:
            raise DriverBetVerificationError(f"{self.provider_id}/aviator Auto Cash Out is OFF")

        btn_raw = (await panel.locator(self.selectors.bet_button).first.text_content() or "").strip()
        btn_text = " ".join(btn_raw.split())
        if not btn_text or "cancel" in btn_text.lower() or "wait" in btn_text.lower():
            raise DriverBetVerificationError(
                f"{self.provider_id}/aviator submit button not bettable: {btn_text!r}"
            )
        # Hard fail-closed guard: whenever button shows an amount or NGN, it MUST match the exact expected stake
        btn_stake = parse_decimal_token(btn_text)
        if btn_stake is not None:
            if btn_stake.quantize(Decimal("0.01")) != expected_stake:
                raise DriverBetVerificationError(
                    f"{self.provider_id}/aviator button amount mismatch: expected {expected_stake}, got button {btn_text!r}"
                )
        elif "ngn" in btn_text.lower():
            raise DriverBetVerificationError(
                f"{self.provider_id}/aviator button missing parseable NGN amount: {btn_text!r}"
            )

        return PreparedBetSnapshot(
            provider_id=self.provider_id,
            game_id=self.game_id,
            stake_ngn=read_stake,
            auto_cashout=read_mult,
            auto_bet_off=auto_bet_off,
            auto_cashout_on=auto_cashout_on,
            button_label=btn_text,
            panel_index=0,
        )

    async def click_bet(self, frame_or_page: Any) -> None:
        await self._panel_1(frame_or_page).locator(self.selectors.bet_button).first.click()

    def parse_ws_frame(self, payload: str | bytes) -> DecodedRoundEvent | None:
        assert self.ws_parser is not None
        return self.ws_parser(payload)


def make_ilotbet_aviator_driver() -> SpribeAviatorDriver:
    return SpribeAviatorDriver(
        provider_id="ilotbet",
        game_id="aviator",
        frame_match_patterns=("aviator-next", "casinoGameId=403", "gameCode=sbe_aviator"),
        lobby_tile_selector="[data-game='sbe_aviator'], a[href*='casinoGameId=403'], button:has-text('Aviator')",
        stake_decimal_places=2,
    )


def make_football_aviator_driver() -> SpribeAviatorDriver:
    return SpribeAviatorDriver(
        provider_id="football",
        game_id="aviator",
        frame_match_patterns=("aviator-next", "spribe", "aviator"),
        lobby_tile_selector="[data-game='aviator'], a[href*='aviator'], button:has-text('Aviator')",
        stake_decimal_places=2,
    )
