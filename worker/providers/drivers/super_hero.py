"""Football.com Super Hero panel driver (calibrated against live Vue 3 keypad DOM)."""

from __future__ import annotations

import asyncio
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

_BUTTON_AMOUNT_RE = re.compile(r"ngn\s*([0-9][0-9,]*(?:\.\d+)?)", re.IGNORECASE)


@dataclass
class SuperHeroSelectors:
    """DOM selectors for Football.com Super Hero (Panel 1 scoped, Vue 3 + mock compatible)."""

    marker: str = CALIBRATE_ON_CONTABO
    lobby_tile: str = "[data-game='super-hero'], a[href*='super-hero'], button:has-text('Super Hero')"
    one_tap_modal: str = ".modal.show"
    one_tap_dismiss_btn: str = ".modal.show button:has-text('No')"
    mode_classic_tab: str = "[data-tab='classic'], button[role='tab']:has-text('Classic'), button:has-text('Classic')"
    mode_rejected_tabs: tuple[str, ...] = (
        "[data-tab='ou'].active, button[role='tab'][aria-selected='true']:has-text('O/U'), button.active:has-text('O/U'), [data-active='true']:has-text('O/U')",
        "[data-tab='range'].active, button[role='tab'][aria-selected='true']:has-text('Range'), button.active:has-text('Range'), [data-active='true']:has-text('Range')",
    )
    panel_1: str = "div.board.is-revamped, [data-bet-panel], .bet-panel, .bet-control"
    auto_bet_toggle: str = (
        "[data-testid='sporty-hero-auto-bet-btn'], [data-toggle='auto-bet'], "
        "input[name='auto_bet'], .auto-bet-toggle"
    )
    auto_cashout_toggle: str = (
        "[data-testid='sporty-hero-auto-cashout-btn'] .vue-js-switch, "
        "[data-toggle='auto-cashout'], input[name='auto_cashout'], .auto-cashout-toggle"
    )
    stake_display: str = ".bet-amount-field-input"
    auto_cashout_display: str = "[data-testid='sporty-hero-auto-cashout-amount']"
    keyboard_container: str = "[data-testid='sporty-hero-keyboard-container']"
    keyboard_clear_btn: str = "[data-testid='sg-keyboard-clear-btn']"
    keyboard_done_btn: str = "[data-testid='sg-keyboard-done-btn']"
    stake_input: str = "input[data-field='stake'], input[name='stake'], .stake-input, #stake-input"
    auto_cashout_input: str = "input[data-field='auto-cashout'], input[name='auto_cashout_mult'], .cashout-input"
    bet_button: str = "button[data-testid='sporty-hero-place-bet-btn'], button[data-action='bet'], button.bet-btn, #bet-button"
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
    prestage_on_trigger: bool = True

    def _panel_1(self, root: Any) -> Any:
        return root.locator(self.selectors.panel_1).first

    async def _dismiss_one_tap_modal(self, root: Any) -> None:
        """Dismiss Football.com's 'Turn on One-Tap Bet?' modal with 'No' if visible."""
        modal = root.locator(self.selectors.one_tap_modal).first
        if await modal.count() == 0:
            return
        try:
            if not await modal.is_visible():
                return
            txt = (await modal.text_content(timeout=1000) or "").lower()
            if "one-tap" in txt or "one tap" in txt:
                no_btn = root.locator(self.selectors.one_tap_dismiss_btn).first
                if await no_btn.count() > 0 and await no_btn.is_visible():
                    await no_btn.click(timeout=3000)
                    await asyncio.sleep(0.1)
        except Exception:
            pass

    async def _enter_via_keypad(
        self,
        root: Any,
        display_loc: Any,
        value_str: str,
        *,
        label: str,
        expected_value: Decimal | None = None,
        is_multiplier: bool = False,
    ) -> str:
        """Enter stake or multiplier via Super Hero's custom Vue on-screen keypad (skipping if already matching)."""
        if await display_loc.count() == 0 or not await display_loc.is_visible():
            raise DriverBetVerificationError(f"Super Hero keypad display {label!r} not visible")
        if expected_value is not None:
            current_raw = (await display_loc.text_content(timeout=1000) or "").strip()
            try:
                cur_val = (
                    parse_decimal_multiplier(current_raw)
                    if is_multiplier
                    else parse_decimal_token(current_raw)
                )
            except DriverBetVerificationError:
                cur_val = None
            if cur_val is not None and cur_val.quantize(Decimal("0.01")) == expected_value.quantize(Decimal("0.01")):
                return current_raw

        await display_loc.click(timeout=3000)
        kb = root.locator(self.selectors.keyboard_container).first
        await kb.wait_for(state="visible", timeout=3000)
        clear_btn = kb.locator(self.selectors.keyboard_clear_btn).first
        await clear_btn.click(timeout=2000)
        for ch in value_str:
            key = kb.locator(f".m-keyboard-key[data-key='{ch}']").first
            if await key.count() == 0:
                raise DriverBetVerificationError(f"Super Hero keypad key {ch!r} not found for {label!r}")
            await key.click(timeout=2000)
        done_btn = kb.locator(self.selectors.keyboard_done_btn).first
        await done_btn.click(timeout=2000)
        await asyncio.sleep(0.06)
        return (await display_loc.text_content(timeout=2000) or "").strip()

    async def open_game(self, page: Any) -> Any:
        # Already inside Super Hero when Panel 1 or live bet button is present — never click nav links.
        panel = self._panel_1(page)
        if await panel.count() > 0:
            return page
        tile = page.locator(self.selectors.lobby_tile).first
        if await tile.count() > 0 and await tile.is_visible():
            await tile.click()
        try:
            return await match_game_frame(page, self.frame_match_patterns, timeout_ms=5000)
        except DriverBetVerificationError:
            return page

    async def ensure_panel_ready(self, frame_or_page: Any) -> None:
        await self._dismiss_one_tap_modal(frame_or_page)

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

        expected_stake = stake.quantize(Decimal("0.01"))
        expected_mult = auto_cashout.quantize(Decimal("0.01"))
        stake_input = panel.locator(self.selectors.stake_input).first
        stake_display = panel.locator(self.selectors.stake_display).first

        if await stake_display.count() > 0:
            # Live Vue 3 keypad accepts integer string cleanly for whole-Naira amounts (e.g. "20" -> "20.00")
            stake_keys = (
                str(int(expected_stake))
                if expected_stake == expected_stake.to_integral_value()
                else format_stake(expected_stake, self.stake_decimal_places)
            )
            read_stake_raw = await self._enter_via_keypad(
                frame_or_page,
                stake_display,
                stake_keys,
                label="SuperHero stake",
                expected_value=expected_stake,
                is_multiplier=False,
            )
        elif await stake_input.count() > 0:
            stake_str = format_stake(stake, self.stake_decimal_places)
            read_stake_raw = await wait_and_fill_verified_input(
                stake_input,
                stake_str,
                label="SuperHero stake",
            )
        else:
            raise DriverBetVerificationError("Super Hero Panel-1 stake control not found")

        read_stake = parse_decimal_token(read_stake_raw)
        if read_stake is None or read_stake.quantize(Decimal("0.01")) != expected_stake:
            raise DriverBetVerificationError(
                f"Super Hero stake read-back mismatch: expected {stake}, got {read_stake_raw!r}"
            )

        ac_display = panel.locator(self.selectors.auto_cashout_display).first
        cashout_input = panel.locator(self.selectors.auto_cashout_input).first
        target_str = str(expected_mult)

        if await ac_display.count() > 0:
            read_mult_raw = await self._enter_via_keypad(
                frame_or_page,
                ac_display,
                target_str,
                label="SuperHero auto_cashout",
                expected_value=expected_mult,
                is_multiplier=True,
            )
        elif await cashout_input.count() > 0:
            read_mult_raw = await wait_and_fill_verified_input(
                cashout_input,
                target_str,
                label="SuperHero auto_cashout",
            )
        else:
            raise DriverBetVerificationError("Super Hero Panel-1 auto cashout control not found")

        read_mult = parse_decimal_multiplier(read_mult_raw)
        if read_mult.quantize(Decimal("0.01")) != expected_mult:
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
        btn_lower = btn_text.lower()
        if "freebet" in btn_lower or "coupon" in btn_lower:
            raise DriverCouponDetectedError(
                f"Super Hero Panel-1 submit button indicates FreeBet/Coupon ({btn_text!r}) — aborting"
            )
        if not btn_text or "cancel" in btn_lower:
            raise DriverBetVerificationError(f"Super Hero submit button not in bettable phase: {btn_text!r}")

        # Fail-closed guard: verify button label stake matches intended stake when NGN amount is rendered
        amt_match = _BUTTON_AMOUNT_RE.search(btn_text)
        if amt_match:
            btn_amount = parse_decimal_token(amt_match.group(1))
            if btn_amount is None or btn_amount.quantize(Decimal("0.01")) != expected_stake:
                raise DriverBetVerificationError(
                    f"Super Hero submit button amount mismatch: expected {expected_stake}, got button {btn_text!r}"
                )

        return PreparedBetSnapshot(
            provider_id=self.provider_id,
            game_id=self.game_id,
            stake_ngn=read_stake.quantize(Decimal("0.01")),
            auto_cashout=read_mult.quantize(Decimal("0.01")),
            auto_bet_off=auto_bet_off,
            auto_cashout_on=auto_cashout_on,
            button_label=btn_text,
            panel_index=0,
        )

    async def click_bet(self, frame_or_page: Any) -> None:
        await self._panel_1(frame_or_page).locator(self.selectors.bet_button).first.click()

    def parse_ws_frame(self, payload: str | bytes) -> DecodedRoundEvent | None:
        return self.ws_parser(payload)
