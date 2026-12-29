"""Football.com provider adapter (Super Hero + Spribe Aviator)."""

from __future__ import annotations

from worker.browsers.live_parsers import (
    make_spribe_aviator_parser,
    parse_football_super_hero_frame,
)
from worker.providers.base import BaseProviderAdapter, ProviderTabSpec
from worker.providers.drivers.spribe_aviator import make_football_aviator_driver
from worker.providers.drivers.super_hero import SuperHeroDriver

FOOTBALL_SUPER_HERO_PARSER = parse_football_super_hero_frame
FOOTBALL_GAME2_PARSER = make_spribe_aviator_parser("football")


def default_football_tabs(
    *,
    super_hero_url: str = "https://www.football.com/ng/games/super-hero",
    game2_url: str | None = "https://www.football.com/ng/games/turbo-games/aviator",
    game2_name: str | None = None,
) -> tuple[ProviderTabSpec, ...]:
    resolved_g2 = game2_name if game2_name is not None else (
        "game_2" if (game2_url and game2_url.rstrip("/").endswith("/game_2")) else "aviator"
    )
    tabs: list[ProviderTabSpec] = [
        ProviderTabSpec(
            provider="football",
            game="super_hero",
            url=super_hero_url,
            parser=FOOTBALL_SUPER_HERO_PARSER,
            driver=SuperHeroDriver(),
        )
    ]
    if game2_url and resolved_g2:
        tabs.append(
            ProviderTabSpec(
                provider="football",
                game=resolved_g2,
                url=game2_url,
                parser=FOOTBALL_GAME2_PARSER,
                driver=make_football_aviator_driver() if resolved_g2 == "aviator" else None,
            )
        )
    return tuple(tabs)


class FootballAdapter(BaseProviderAdapter):
    provider_id = "football"
    default_game_1 = "super_hero"
    default_game_2 = "aviator"
