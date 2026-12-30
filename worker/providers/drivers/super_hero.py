"""Football.com Super Hero panel driver (all live selectors marked CALIBRATE_ON_CONTABO)."""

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
class SuperHeroSelectors:
    """CALIBRATE_ON_CONTABO: DOM selectors for Football.com Super Hero (Panel 1 scoped)."""

    marker: str = CALIBRATE_ON_CONTABO
    lobby_tile: str = "[data-game='super-hero'], a[href*='super-hero'], button:has-text('Super Hero')"
    mode_classic_tab: str = "[data-tab='classic'], button:has-text('Classic')"
    mode_rejected_tabs: tuple[str, ...] = (
        "[data-tab='ou'].active, button.active:has-text('O/U'), [data-active='true']:has-text('O/U')",
        "[data-tab='range'].active, button.active:has-text('Range'), [data-active='true']:has-text('Range')",
    )
    panel_1: str = "[data-bet-panel], .bet-panel, .bet-control"
    auto_bet_toggle: str = "[data-toggle='auto-bet'], input[name='auto_bet'], .auto-bet-toggle"
    auto_cashout_toggle: str = "[data-toggle='auto-cashout'], input[name='auto_cashout'], .auto-cashout-toggle"
    stake_input: str = "input[data-field='stake'], input[name='stake'], .stake-input, #stake-input"
    auto_cashout_input: str = "input[data-field='auto-cashout'], input[name='auto_cashout_mult'], .cashout-input"
    bet_button: str = "button[data-action='bet'], button.bet-btn, #bet-button"
    balance: str = "div.game-header .balance, div.game-header [class*='balance'], [data-field='balance'], .balance-amount, #balance"


@dataclass
class SuperHeroDriver:
    """Football.com Super Hero driver (Classic only, Panel 1, Auto Bet OFF, Auto Cashout ON)."""

    provider_id: str = "football"
    game_id: str = "super_hero"
    frame_match_patterns: tuple[str, ...] = ("super-hero", "super_hero", "superhero")
    stake_decimal_places: int = 2
    min_stake: Decimal = Decimal("20")
    max_stake: Decimal = Decimal("150000")
    balance_regex: re.Pattern[str] | None = None
    selectors: SuperHeroSelectors = field(default_factory=SuperHeroSelectors)
    ws_parser: FrameParser = field(
        default_factory=lambda: make_json_crash_parser(expected_provider="football")
    )
    calibration_status: str = CALIBRATE_ON_CONTABO

    def _panel_1(self, root: Any) -> Any:
        return root.locator(self.selectors.panel_1).first

    async def open_game(self, page: Any) -> Any:
        # Click lobby tile if not already inside the game frame (CALIBRATE_ON_CONTABO)
        tile = page.locator(self.selectors.lobby_tile).first
        if await tile.count() > 0 and await tile.is_visible():
            await tile.click()
        try:
            return await match_game_frame(page, self.frame_match_patterns, timeout_ms=5000)
        except DriverBetVerificationError:
            return page

    async def ensure_panel_ready(self, frame_or_page: Any) -> None:
        # Reject O/U or Range modes; confirm Classic tab is active
        for bad_sel in self.selectors.mode_rejected_tabs:
            bad = frame_or_page.locator(bad_sel).first
            if await bad.count() > 0 and await bad.is_visible():
                classic = frame_or_page.locator(self.selectors.mode_classic_tab).first
                if await classic.count() > 0:
                    await classic.click()
                break

        classic = frame_or_page.locator(self.selectors.mode_classic_tab).first
        if await classic.count() > 0:
            if not await is_toggle_active(classic):
                await classic.click()
                if not await is_toggle_active(classic):
                    raise DriverBetVerificationError("Super Hero Classic tab could not be activated")

        # Re-check rejected modes are no longer active
        for bad_sel in self.selectors.mode_rejected_tabs:
            bad = frame_or_page.locator(bad_sel).first
            if await bad.count() > 0 and await bad.is_visible():
                raise DriverBetVerificationError("Super Hero rejected non-Classic mode (O/U or Range) is active")

        panel = self._panel_1(frame_or_page)
        auto_bet = panel.locator(self.selectors.auto_bet_toggle).first
        if await auto_bet.count() > 0:
            # Keep Auto Bet strictly OFF; fail closed if forced ON
            await set_toggle_state(auto_bet, desired=False, label="SuperHero Auto Bet")

        auto_cashout = panel.locator(self.selectors.auto_cashout_toggle).first
        if await auto_cashout.count() == 0:
            raise DriverBetVerificationError("Super Hero Panel-1 Auto Cashout toggle not found")
        # Default is OFF on Super Hero — explicitly toggle ON and verify
        await set_toggle_state(auto_cashout, desired=True, label="SuperHero Auto Cashout")

    async def read_balance(self, frame_or_page: Any) -> Decimal:
        loc = frame_or_page.locator(self.selectors.balance).first
        if await loc.count() == 0:
            raise DriverBetVerificationError("Super Hero balance selector not found")
        raw = await loc.text_content(timeout=2000)
        return parse_ngn_balance(raw, self.balance_regex)

    async def prepare_and_verify_bet(
        self,
        frame_or_page: Any,
        stake: Decimal,
        auto_cashout: Decimal,
    ) -> PreparedBetSnapshot:
        if stake < self.min_stake or stake > self.max_stake:
            raise DriverBetVerificationError(
                f"Super Hero stake {stake} outside limits [{self.min_stake}, {self.max_stake}]"
            )
        await self.ensure_panel_ready(frame_or_page)
        panel = self._panel_1(frame_or_page)

        stake_str = format_stake(stake, self.stake_decimal_places)
        read_stake_raw = await wait_and_fill_verified_input(
            panel.locator(self.selectors.stake_input).first,
            stake_str,
            label="SuperHero stake",
        )
        read_stake = parse_decimal_token(read_stake_raw)
        if read_stake is None or read_stake != stake.quantize(Decimal("0.01")):
            raise DriverBetVerificationError(
                f"Super Hero stake read-back mismatch: expected {stake}, got {read_stake_raw!r}"
            )

        # Preserve or strip trailing 'x' suffix formatting safely
        cashout_input = panel.locator(self.selectors.auto_cashout_input).first
        target_str = str(auto_cashout.quantize(Decimal("0.01")))
        read_mult_raw = await wait_and_fill_verified_input(
            cashout_input,
            target_str,
            label="SuperHero auto_cashout",
        )
        read_mult = parse_decimal_multiplier(read_mult_raw)
        if read_mult != auto_cashout.quantize(Decimal("0.01")):
            raise DriverBetVerificationError(
                f"Super Hero auto cashout read-back mismatch: expected {auto_cashout}, got {read_mult_raw!r}"
            )

        auto_bet = panel.locator(self.selectors.auto_bet_toggle).first
        auto_bet_off = True if await auto_bet.count() == 0 else not await is_toggle_active(auto_bet)
        auto_cashout_on = await is_toggle_active(panel.locator(self.selectors.auto_cashout_toggle).first)
        if not auto_bet_off:
            raise DriverBetVerificationError("Super Hero Auto Bet is unexpectedly ON")
        if not auto_cashout_on:
            raise DriverBetVerificationError("Super Hero Auto Cashout is not ON after verification")

        btn_text = (await panel.locator(self.selectors.bet_button).first.text_content() or "").strip()
        if not btn_text or "cancel" in btn_text.lower():
            raise DriverBetVerificationError(f"Super Hero submit button not in bettable phase: {btn_text!r}")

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
        return self.ws_parser(payload)
