"""Football.com provider adapter (Super Hero + Game 2)."""

from __future__ import annotations

from worker.providers.base import BaseProviderAdapter, ProviderTabSpec, make_json_crash_parser

FOOTBALL_SUPER_HERO_PARSER = make_json_crash_parser(expected_provider="football")
FOOTBALL_GAME2_PARSER = make_json_crash_parser(expected_provider="football")


def default_football_tabs(
    *,
    super_hero_url: str = "https://www.football.com/ng/games/super-hero",
    game2_url: str = "https://www.football.com/ng/games/crash-2",
) -> tuple[ProviderTabSpec, ProviderTabSpec]:
    return (
        ProviderTabSpec(
            provider="football",
            game="super_hero",
            url=super_hero_url,
            parser=FOOTBALL_SUPER_HERO_PARSER,
        ),
        ProviderTabSpec(
            provider="football",
            game="game_2",
            url=game2_url,
            parser=FOOTBALL_GAME2_PARSER,
        ),
    )


class FootballAdapter(BaseProviderAdapter):
    provider_id = "football"
    default_game_1 = "super_hero"
    default_game_2 = "game_2"
