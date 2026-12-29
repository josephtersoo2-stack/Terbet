"""BC.Game provider adapter (single-tab Crash by default; optional game_2 supported)."""

from __future__ import annotations

from worker.browsers.live_parsers import parse_bcgame_crash_frame
from worker.providers.base import BaseProviderAdapter, ProviderTabSpec, make_json_crash_parser
from worker.providers.drivers.bcgame_crash import BcGameCrashDriver

BCGAME_CRASH_PARSER = parse_bcgame_crash_frame
BCGAME_GAME2_PARSER = make_json_crash_parser(expected_provider="bcgame")


def default_bcgame_tabs(
    *,
    crash_url: str = "https://bc.game/game/crash",
    game2_url: str | None = None,
    game2_name: str = "game_2",
) -> tuple[ProviderTabSpec, ...]:
    """Build BC.Game tab specs (1 tab when game2_url/game2_name omitted; 2 tabs if explicitly provided)."""
    driver = BcGameCrashDriver(route_url=crash_url)
    tabs: list[ProviderTabSpec] = [
        ProviderTabSpec(
            provider="bcgame",
            game="crash",
            url=crash_url,
            parser=BCGAME_CRASH_PARSER,
            driver=driver,
        )
    ]
    if game2_url and game2_name:
        tabs.append(
            ProviderTabSpec(
                provider="bcgame",
                game=game2_name,
                url=game2_url,
                parser=BCGAME_GAME2_PARSER,
            )
        )
    return tuple(tabs)


class BcGameAdapter(BaseProviderAdapter):
    provider_id = "bcgame"
    default_game_1 = "crash"
    default_game_2 = ""
