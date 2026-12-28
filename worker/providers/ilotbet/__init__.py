"""iLotBet provider adapter (Best Aviator + Game 2)."""

from __future__ import annotations

from worker.providers.base import BaseProviderAdapter, ProviderTabSpec, make_json_crash_parser

ILOTBET_AVIATOR_PARSER = make_json_crash_parser(expected_provider="ilotbet")
ILOTBET_GAME2_PARSER = make_json_crash_parser(expected_provider="ilotbet")


def default_ilotbet_tabs(
    *,
    aviator_url: str = "https://www.ilotbet.com/games/best-aviator",
    game2_url: str = "https://www.ilotbet.com/games/crash-2",
) -> tuple[ProviderTabSpec, ProviderTabSpec]:
    return (
        ProviderTabSpec(
            provider="ilotbet",
            game="best_aviator",
            url=aviator_url,
            parser=ILOTBET_AVIATOR_PARSER,
        ),
        ProviderTabSpec(
            provider="ilotbet",
            game="game_2",
            url=game2_url,
            parser=ILOTBET_GAME2_PARSER,
        ),
    )


class IlotBetAdapter(BaseProviderAdapter):
    provider_id = "ilotbet"
    default_game_1 = "best_aviator"
    default_game_2 = "game_2"
