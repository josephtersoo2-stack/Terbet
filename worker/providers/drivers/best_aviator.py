"""iLotBet Best Aviator driver with Panel-1 scoping, integer stake, and FreeBet/Coupon guard."""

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
    DriverCouponDetectedError,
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

COUPON_KEYWORDS = ("freebet", "coupon")


@dataclass
class BestAviatorSelectors:
    """CALIBRATE_ON_CONTABO: iLotBet Best Aviator selectors (scoped strictly to Panel 1)."""

    marker: str = CALIBRATE_ON_CONTABO
    lobby_tile: str = "[data-game='ilotbet_bestaviator'], a[href*='casinoGameId=2382'], button:has-text('Best Aviator')"
    panel_1: str = "[data-bet-panel], .bet-panel, .bet-control"
    auto_subtab: str = "button:has-text('Auto'), [data-subtab='auto']"
    auto_bet_toggle: str = "[data-toggle='auto-bet'], input[name='auto_bet'], .auto-bet-toggle"
    auto_cashout_toggle: str = "[data-toggle='auto-cashout'], input[name='auto_cashout'], .auto-cashout-toggle"
    stake_input: str = "input[data-field='stake'], input[name='stake'], .stake-input, #stake-input"
    auto_cashout_input: str = "input[data-field='auto-cashout'], input[name='auto_cashout_mult'], .cashout-input"
    bet_button: str = "button[data-action='bet'], button.bet-btn, #bet-button"
    balance: str = "[data-field='balance'], .balance-amount, #balance"


@dataclass
class BestAviatorDriver:
    """iLotBet Best Aviator driver (never hardcodes encrypted launcher content= URLs)."""

    provider_id: str = "ilotbet"
    game_id: str = "best_aviator"
    frame_match_patterns: tuple[str, ...] = ("casinoGameId=2382", "gameCode=ilotbet_bestaviator")
    stake_decimal_places: int = 0
    balance_regex: re.Pattern[str] | None = None
    selectors: BestAviatorSelectors = field(default_factory=BestAviatorSelectors)
    ws_parser: FrameParser = field(
        default_factory=lambda: make_json_crash_parser(expected_provider="ilotbet")
    )
    calibration_status: str = CALIBRATE_ON_CONTABO

    def _panel_1(self, root: Any) -> Any:
        return root.locator(self.selectors.panel_1).first

    async def open_game(self, page: Any) -> Any:
        tile = page.locator(self.selectors.lobby_tile).first
        if await tile.count() > 0 and await tile.is_visible():
            await tile.click()
        try:
            return await match_game_frame(page, self.frame_match_patterns, timeout_ms=5000)
        except DriverBetVerificationError:
            return page

    async def ensure_panel_ready(self, frame_or_page: Any) -> None:
        panel = self._panel_1(frame_or_page)

        auto_tab = panel.locator(self.selectors.auto_subtab).first
        if await auto_tab.count() == 0:
            raise DriverBetVerificationError("Best Aviator Panel-1 'Auto' sub-tab not found")
        if not await is_toggle_active(auto_tab):
            await auto_tab.click()
            if not await is_toggle_active(auto_tab):
                raise DriverBetVerificationError("Best Aviator failed to activate 'Auto' sub-tab")

        auto_bet = panel.locator(self.selectors.auto_bet_toggle).first
        if await auto_bet.count() > 0:
            await set_toggle_state(auto_bet, desired=False, label="BestAviator Auto Bet")

        auto_cashout = panel.locator(self.selectors.auto_cashout_toggle).first
        if await auto_cashout.count() == 0:
            raise DriverBetVerificationError("Best Aviator Panel-1 Auto Cash Out toggle not found")
        await set_toggle_state(auto_cashout, desired=True, label="BestAviator Auto Cash Out")

        cashout_input = panel.locator(self.selectors.auto_cashout_input).first
        if await cashout_input.count() == 0 or await cashout_input.is_disabled():
            raise DriverBetVerificationError("Best Aviator multiplier input is disabled/not editable")

    async def read_balance(self, frame_or_page: Any) -> Decimal:
        loc = frame_or_page.locator(self.selectors.balance).first
        if await loc.count() == 0:
            raise DriverBetVerificationError("Best Aviator balance selector not found")
        raw = await loc.text_content(timeout=2000)
        return parse_ngn_balance(raw, self.balance_regex)

    async def _assert_no_coupon_button(self, panel: Any) -> str:
        btn_text = (await panel.locator(self.selectors.bet_button).first.text_content() or "").strip()
        lowered = btn_text.lower()
        if any(kw in lowered for kw in COUPON_KEYWORDS):
            raise DriverCouponDetectedError(
                f"COUPON_DETECTED on Best Aviator Panel-1 button: {btn_text!r}"
            )
        return btn_text

    async def prepare_and_verify_bet(
        self,
        frame_or_page: Any,
        stake: Decimal,
        auto_cashout: Decimal,
    ) -> PreparedBetSnapshot:
        await self.ensure_panel_ready(frame_or_page)
        panel = self._panel_1(frame_or_page)

        # FreeBet / Coupon guard before modifying or submitting Panel 1
        btn_text = await self._assert_no_coupon_button(panel)

        stake_str = format_stake(stake, self.stake_decimal_places)
        read_stake_raw = await wait_and_fill_verified_input(
            panel.locator(self.selectors.stake_input).first,
            stake_str,
            label="BestAviator integer stake",
        )
        read_stake = parse_decimal_token(read_stake_raw)
        if read_stake is None or read_stake != Decimal(stake_str):
            raise DriverBetVerificationError(
                f"Best Aviator stake mismatch: expected {stake_str}, got {read_stake_raw!r}"
            )

        mult_str = str(auto_cashout.quantize(Decimal("0.01")))
        read_mult_raw = await wait_and_fill_verified_input(
            panel.locator(self.selectors.auto_cashout_input).first,
            mult_str,
            label="BestAviator auto_cashout",
        )
        read_mult = parse_decimal_multiplier(read_mult_raw)
        if read_mult != auto_cashout.quantize(Decimal("0.01")):
            raise DriverBetVerificationError(
                f"Best Aviator auto cashout mismatch: expected {auto_cashout}, got {read_mult_raw!r}"
            )

        auto_bet = panel.locator(self.selectors.auto_bet_toggle).first
        auto_bet_off = True if await auto_bet.count() == 0 else not await is_toggle_active(auto_bet)
        auto_cashout_on = await is_toggle_active(panel.locator(self.selectors.auto_cashout_toggle).first)
        if not auto_bet_off:
            raise DriverBetVerificationError("Best Aviator Auto Bet is ON")
        if not auto_cashout_on:
            raise DriverBetVerificationError("Best Aviator Auto Cash Out is OFF")

        if not btn_text or "cancel" in btn_text.lower():
            raise DriverBetVerificationError(f"Best Aviator submit button not bettable: {btn_text!r}")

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
        panel = self._panel_1(frame_or_page)
        await self._assert_no_coupon_button(panel)
        await panel.locator(self.selectors.bet_button).first.click()

    def parse_ws_frame(self, payload: str | bytes) -> DecodedRoundEvent | None:
        return self.ws_parser(payload)
