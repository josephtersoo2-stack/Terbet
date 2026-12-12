from abc import ABC, abstractmethod
import os

from asgiref.sync import async_to_sync
from django.conf import settings


class RealtimePublisher(ABC):
    @abstractmethod
    def publish(self, channel: str, event_name: str, data: dict) -> None:
        pass

    @abstractmethod
    def create_token_request(self, client_id: str, capability: dict) -> dict:
        pass


class AblyRealtimePublisher(RealtimePublisher):
    """WSGI-safe Ably REST publisher (creates and closes an async client per request)."""

    def __init__(self, api_key: str):
        self._api_key = api_key

    def publish(self, channel: str, event_name: str, data: dict) -> None:
        from ably import AblyRest

        async def _send():
            client = AblyRest(self._api_key)
            try:
                ch = client.channels.get(channel)
                await ch.publish(event_name, data)
            finally:
                await client.close()

        async_to_sync(_send)()

    def create_token_request(self, client_id: str, capability: dict) -> dict:
        from ably import AblyRest

        async def _token():
            client = AblyRest(self._api_key)
            try:
                token_req = await client.auth.create_token_request(
                    {
                        "client_id": client_id,
                        "capability": capability,
                        "ttl": 3600 * 1000,
                    }
                )
                return token_req.to_dict()
            finally:
                await client.close()

        return async_to_sync(_token)()


class NoopRealtimePublisher(RealtimePublisher):
    """Used in local pytest runs when ABLY_API_KEY is not configured."""

    def publish(self, channel: str, event_name: str, data: dict) -> None:
        return None

    def create_token_request(self, client_id: str, capability: dict) -> dict:
        return {"clientId": client_id, "capability": capability, "mock": True}


def get_realtime_publisher() -> RealtimePublisher:
    driver = (
        getattr(settings, "REALTIME_DRIVER", None)
        or os.environ.get("REALTIME_DRIVER", "noop")
    ).lower()
    api_key = (
        getattr(settings, "ABLY_API_KEY", None)
        or os.environ.get("ABLY_API_KEY", "")
    )
    if driver == "ably" and api_key:
        return AblyRealtimePublisher(api_key)
    return NoopRealtimePublisher()
