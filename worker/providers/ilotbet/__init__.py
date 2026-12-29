"""iLotBet provider adapter (Best Aviator + Spribe Aviator)."""

from __future__ import annotations

from worker.browsers.live_parsers import make_spribe_aviator_parser
from worker.providers.base import BaseProviderAdapter, ProviderTabSpec, make_json_crash_parser
from worker.providers.drivers.best_aviator import BestAviatorDriver
from worker.providers.drivers.spribe_aviator import make_ilotbet_aviator_driver

ILOTBET_AVIATOR_PARSER = make_json_crash_parser(expected_provider="ilotbet")
ILOTBET_GAME2_PARSER = make_spribe_aviator_parser("ilotbet")


def default_ilotbet_tabs(
    *,
    aviator_url: str = "https://www.ilotbet.com/games/best-aviator",
    game2_url: str | None = "https://www.ilotbet.com/games/aviator",
    game2_name: str | None = None,
) -> tuple[ProviderTabSpec, ...]:
    resolved_g2 = game2_name if game2_name is not None else (
        "game_2" if (game2_url and game2_url.rstrip("/").endswith("/game_2")) else "aviator"
    )
    tabs: list[ProviderTabSpec] = [
        ProviderTabSpec(
            provider="ilotbet",
            game="best_aviator",
            url=aviator_url,
            parser=ILOTBET_AVIATOR_PARSER,
            driver=BestAviatorDriver(),
        )
    ]
    if game2_url and resolved_g2:
        tabs.append(
            ProviderTabSpec(
                provider="ilotbet",
                game=resolved_g2,
                url=game2_url,
                parser=ILOTBET_GAME2_PARSER,
                driver=make_ilotbet_aviator_driver() if resolved_g2 == "aviator" else None,
            )
        )
    return tuple(tabs)


class IlotBetAdapter(BaseProviderAdapter):
    provider_id = "ilotbet"
    default_game_1 = "best_aviator"
    default_game_2 = "aviator"
