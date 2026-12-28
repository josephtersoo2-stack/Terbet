"""BC.Game provider adapter (Crash + Game 2)."""

from __future__ import annotations

from worker.providers.base import BaseProviderAdapter, ProviderTabSpec, make_json_crash_parser

BCGAME_CRASH_PARSER = make_json_crash_parser(expected_provider="bcgame")
BCGAME_GAME2_PARSER = make_json_crash_parser(expected_provider="bcgame")


def default_bcgame_tabs(
    *,
    crash_url: str = "https://bc.game/game/crash",
    game2_url: str = "https://bc.game/game/limbo",
) -> tuple[ProviderTabSpec, ProviderTabSpec]:
    return (
        ProviderTabSpec(
            provider="bcgame",
            game="crash",
            url=crash_url,
            parser=BCGAME_CRASH_PARSER,
        ),
        ProviderTabSpec(
            provider="bcgame",
            game="game_2",
            url=game2_url,
            parser=BCGAME_GAME2_PARSER,
        ),
    )


class BcGameAdapter(BaseProviderAdapter):
    provider_id = "bcgame"
    default_game_1 = "crash"
    default_game_2 = "game_2"
