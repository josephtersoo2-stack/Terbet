"""Provider adapters for BC.Game, Football.com, and iLotBet."""

from worker.providers.base import BaseProviderAdapter, ProviderTabSpec, make_json_crash_parser

__all__ = ["BaseProviderAdapter", "ProviderTabSpec", "make_json_crash_parser"]
