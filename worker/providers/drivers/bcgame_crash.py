"""BC.Game Crash native page driver (no iframe, Classic + Manual, NGN, round-phase button check)."""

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
    parse_decimal_multiplier,
    parse_decimal_token,
    parse_ngn_balance,
    set_toggle_state,
    wait_and_fill_verified_input,
)


@dataclass
class BcGameCrashSelectors:
    """Live-verified BC.Game Crash native DOM selectors (/game/crash), keeping mock fallbacks."""

    marker: str = "VERIFIED_ON_CONTABO_2026_12_30"
    top_classic_tab: str = "[data-top-mode='classic'], button[role='tab']:has-text('Classic'), button:has-text('Classic')"
    bottom_manual_tab: str = "[data-bottom-mode='manual'], button[role='tab']:has-text('Manual'), button:has-text('Manual')"
    wallet_currency: str = "[data-field='currency'], .wallet-currency, .dialog-title .relative"
    amount_input: str = "input[data-field='amount'], input[name='amount'], #stake-input"
    auto_cashout_toggle: str = "[data-toggle='auto-cashout'], input[name='auto_cashout']"
    auto_cashout_input: str = "input[data-field='auto-cashout'], input[name='auto_cashout_mult']"
    bet_button: str = "button[data-action='bet'], button.bet-btn, #bet-button, button.button-brand.flex-1"
    balance: str = "[data-field='balance'], .wallet-balance, #balance, .dialog-title .relative"


@dataclass
class BcGameCrashDriver:
    """BC.Game native Crash driver (Classic + Manual, NGN header guard, phase-aware button)."""

    provider_id: str = "bcgame"
    game_id: str = "crash"
    route_url: str = "https://bc.game/game/crash"
    frame_match_patterns: tuple[str, ...] = ()
    stake_decimal_places: int = 2
    min_stake: Decimal = Decimal("8")
    max_stake: Decimal = Decimal("10000000")
    balance_regex: re.Pattern[str] | None = None
    selectors: BcGameCrashSelectors = field(default_factory=BcGameCrashSelectors)
    ws_parser: FrameParser = field(
        default_factory=lambda: make_json_crash_parser(expected_provider="bcgame")
    )
    calibration_status: str = "VERIFIED_ON_CONTABO_2026_12_30"

    async def _locate_amount_input(self, root: Any) -> Any:
        primary = root.locator(self.selectors.amount_input).first
        if await primary.count() > 0:
            return primary
        # Live BC.Game Crash fallback: first decimal input (adjacent to 1/2 and 2× buttons; type attr omitted)
        return root.locator("input[inputmode='decimal'], input[type='text']").nth(0)

    async def _locate_cashout_input(self, root: Any) -> Any:
        primary = root.locator(self.selectors.auto_cashout_input).first
        if await primary.count() > 0:
            return primary
        # Live BC.Game Crash fallback: second decimal input (adjacent to × suffix; type attr omitted)
        return root.locator("input[inputmode='decimal'], input[type='text']").nth(1)

    async def open_game(self, page: Any) -> Any:
        # Native route — no iframe on BC.Game Crash
        cur_url = getattr(page, "url", "") or ""
        if "/game/crash" not in cur_url and self.route_url:
            await page.goto(self.route_url, wait_until="domcontentloaded")
        return page

    async def ensure_panel_ready(self, frame_or_page: Any) -> None:
        # Assert wallet header currency is strictly NGN
        curr_el = frame_or_page.locator(self.selectors.wallet_currency).first
        if await curr_el.count() == 0:
            raise DriverBetVerificationError("BC.Game wallet currency header not found")
        curr_text = (await curr_el.text_content() or "").strip().upper()
        if "NGN" not in curr_text:
            raise DriverBetVerificationError(f"BC.Game wallet currency must be NGN, got {curr_text!r}")

        # Assert Classic (top)
        classic_tab = frame_or_page.locator(self.selectors.top_classic_tab).first
        if await classic_tab.count() == 0:
            raise DriverBetVerificationError("BC.Game Classic top tab not found")
        if not await is_toggle_active(classic_tab):
            await classic_tab.click()
            if not await is_toggle_active(classic_tab):
                raise DriverBetVerificationError("BC.Game Classic top tab could not be activated")

        # Assert Manual (bottom — never switch to Auto autoplay)
        manual_tab = frame_or_page.locator(self.selectors.bottom_manual_tab).first
        if await manual_tab.count() == 0:
            raise DriverBetVerificationError("BC.Game Manual bottom tab not found")
        if not await is_toggle_active(manual_tab):
            await manual_tab.click()
            if not await is_toggle_active(manual_tab):
                raise DriverBetVerificationError("BC.Game Manual bottom tab could not be activated")

        # Optional desktop auto cashout toggle switch
        ac_toggle = frame_or_page.locator(self.selectors.auto_cashout_toggle).first
        if await ac_toggle.count() > 0:
            await set_toggle_state(ac_toggle, desired=True, label="BC.Game Auto cash out")

        # Verify both stake & cashout inputs exist and are editable
        amt_el = await self._locate_amount_input(frame_or_page)
        ac_el = await self._locate_cashout_input(frame_or_page)
        if await amt_el.count() == 0 or await ac_el.count() == 0:
            raise DriverBetVerificationError("BC.Game Amount or Auto cash out input not found")

    async def read_balance(self, frame_or_page: Any) -> Decimal:
        loc = frame_or_page.locator(self.selectors.balance).first
        if await loc.count() == 0:
            raise DriverBetVerificationError("BC.Game balance selector not found")
        raw = await loc.text_content(timeout=2000)
        return parse_ngn_balance(raw, self.balance_regex)

    @staticmethod
    def _classify_button_phase(label: str) -> str:
        norm = " ".join(label.lower().split())
        if "cancel" in norm:
            return "CANCEL"
        if "next round" in norm and "bet" in norm:
            return "BET_NEXT_ROUND"
        if norm == "bet" or norm.startswith("bet "):
            return "BET_NOW"
        return "UNKNOWN"

    async def prepare_and_verify_bet(
        self,
        frame_or_page: Any,
        stake: Decimal,
        auto_cashout: Decimal,
    ) -> PreparedBetSnapshot:
        if stake < self.min_stake or stake > self.max_stake:
            raise DriverBetVerificationError(
                f"BC.Game stake {stake} outside limits [{self.min_stake}, {self.max_stake}]"
            )
        await self.ensure_panel_ready(frame_or_page)

        stake_str = format_stake(stake, self.stake_decimal_places)
        amt_el = await self._locate_amount_input(frame_or_page)
        read_stake_raw = await wait_and_fill_verified_input(
            amt_el,
            stake_str,
            label="BC.Game Amount",
        )
        read_stake = parse_decimal_token(read_stake_raw)
        expected_stake = stake.quantize(Decimal("1").scaleb(-self.stake_decimal_places))
        if read_stake is None or read_stake != expected_stake:
            raise DriverBetVerificationError(
                f"BC.Game Amount read-back mismatch: expected {expected_stake}, got {read_stake_raw!r}"
            )

        mult_str = str(auto_cashout.quantize(Decimal("0.01")))
        ac_el = await self._locate_cashout_input(frame_or_page)
        read_mult_raw = await wait_and_fill_verified_input(
            ac_el,
            mult_str,
            label="BC.Game Auto cash out",
        )
        read_mult = parse_decimal_multiplier(read_mult_raw)
        if read_mult != auto_cashout.quantize(Decimal("0.01")):
            raise DriverBetVerificationError(
                f"BC.Game Auto cash out mismatch: expected {auto_cashout}, got {read_mult_raw!r}"
            )

        btn_text = (await frame_or_page.locator(self.selectors.bet_button).first.text_content() or "").strip()
        phase = self._classify_button_phase(btn_text)
        if phase not in ("BET_NOW", "BET_NEXT_ROUND"):
            raise DriverBetVerificationError(
                f"BC.Game submit button not in bettable phase (phase={phase}, label={btn_text!r})"
            )

        ac_toggle = frame_or_page.locator(self.selectors.auto_cashout_toggle).first
        ac_on = True if await ac_toggle.count() == 0 else await is_toggle_active(ac_toggle)
        if not ac_on:
            raise DriverBetVerificationError("BC.Game Auto cash out toggle is OFF")

        return PreparedBetSnapshot(
            provider_id=self.provider_id,
            game_id=self.game_id,
            stake_ngn=read_stake,
            auto_cashout=read_mult,
            auto_bet_off=True,  # Guaranteed by Manual tab assertion
            auto_cashout_on=ac_on,
            button_label=btn_text,
            panel_index=0,
        )

    async def click_bet(self, frame_or_page: Any) -> None:
        btn = frame_or_page.locator(self.selectors.bet_button).first
        btn_text = (await btn.text_content() or "").strip()
        phase = self._classify_button_phase(btn_text)
        if phase not in ("BET_NOW", "BET_NEXT_ROUND"):
            raise DriverBetVerificationError(
                f"BC.Game refusing click on non-bettable phase={phase} ({btn_text!r})"
            )
        await btn.click()

    def parse_ws_frame(self, payload: str | bytes) -> DecodedRoundEvent | None:
        return self.ws_parser(payload)
