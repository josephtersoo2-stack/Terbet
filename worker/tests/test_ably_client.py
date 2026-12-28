"""Regression tests for RealAblyTransport (ably-pubsub-server 4.x) and DjangoClient headers."""

from __future__ import annotations

import sys
import types
from typing import Any

import httpx
import pytest

from worker.comms.ably_client import RealAblyTransport, WORKER_FLEET_CHANNEL
from worker.comms.django_client import DjangoClient
from worker.config import WorkerEnvConfig


class _FakePresence:
    def __init__(self) -> None:
        self.entered: list[dict[str, Any]] = []
        self.left: list[dict[str, Any]] = []

    async def enter(self, data: dict[str, Any] | None = None) -> None:
        self.entered.append(dict(data or {}))

    async def leave(self, data: dict[str, Any] | None = None) -> None:
        self.left.append(dict(data or {}))


class _FakeChannel:
    def __init__(self, name: str) -> None:
        self.name = name
        self.attached = False
        self.published: list[tuple[str, dict[str, Any]]] = []
        self.subscriptions: dict[str, list[Any]] = {}
        self.presence = _FakePresence()

    async def attach(self) -> None:
        self.attached = True

    async def publish(self, event_name: str, data: dict[str, Any]) -> None:
        self.published.append((event_name, dict(data)))

    async def subscribe(self, event_name: str, callback: Any) -> None:
        self.subscriptions.setdefault(event_name, []).append(callback)


class _FakeChannels:
    def __init__(self) -> None:
        self.by_name: dict[str, _FakeChannel] = {}

    def get(self, name: str) -> _FakeChannel:
        ch = self.by_name.get(name)
        if ch is None:
            ch = _FakeChannel(name)
            self.by_name[name] = ch
        return ch


class _FakeAbly4RealtimeClient:
    """Matches ably-pubsub-server>=4.0.0 where connect() is synchronous and returns None."""

    def __init__(self, *, key: str, client_id: str) -> None:
        self.key = key
        self.client_id = client_id
        self.connect_calls = 0
        self.closed = False
        self.channels = _FakeChannels()

    def connect(self) -> None:
        # Explicitly non-coroutine returning None, matching DefaultPubSubRealtimeClient.connect().
        self.connect_calls += 1
        return None

    async def close(self) -> None:
        self.closed = True


@pytest.mark.asyncio
async def test_real_ably_transport_uses_sync_connect_and_async_channel_ops(monkeypatch: pytest.MonkeyPatch) -> None:
    created: list[_FakeAbly4RealtimeClient] = []

    def _fake_create_realtime_client(*, key: str, client_id: str) -> _FakeAbly4RealtimeClient:
        client = _FakeAbly4RealtimeClient(key=key, client_id=client_id)
        created.append(client)
        return client

    fake_ably_pkg = types.ModuleType("ably")
    fake_pubsub_pkg = types.ModuleType("ably.pubsub")
    fake_server_mod = types.ModuleType("ably.pubsub.server")
    fake_server_mod.create_realtime_client = _fake_create_realtime_client  # type: ignore[attr-defined]
    fake_pubsub_pkg.server = fake_server_mod  # type: ignore[attr-defined]
    fake_ably_pkg.pubsub = fake_pubsub_pkg  # type: ignore[attr-defined]

    monkeypatch.setitem(sys.modules, "ably", fake_ably_pkg)
    monkeypatch.setitem(sys.modules, "ably.pubsub", fake_pubsub_pkg)
    monkeypatch.setitem(sys.modules, "ably.pubsub.server", fake_server_mod)

    transport = RealAblyTransport("app.key:secret")
    await transport.connect("worker-01", WORKER_FLEET_CHANNEL, {"status": "ONLINE"})

    assert len(created) == 1
    fake_client = created[0]
    assert fake_client.connect_calls == 1
    assert fake_client.client_id == "worker-01"

    ch = fake_client.channels.by_name[WORKER_FLEET_CHANNEL]
    assert ch.attached is True
    assert ch.presence.entered == [{"status": "ONLINE"}]

    received: list[tuple[str, dict[str, Any]]] = []

    async def _on_msg(event_name: str, data: dict[str, Any]) -> None:
        received.append((event_name, data))

    await transport.subscribe(WORKER_FLEET_CHANNEL, "WORKER_COMMAND", _on_msg)
    await transport.publish(WORKER_FLEET_CHANNEL, "WORKER_ONLINE", {"worker_id": "worker-01"})
    assert ch.published == [("WORKER_ONLINE", {"worker_id": "worker-01"})]

    fake_msg = types.SimpleNamespace(data={"command_id": "cmd-1"})
    for cb in ch.subscriptions["WORKER_COMMAND"]:
        await cb(fake_msg)
    assert received == [("WORKER_COMMAND", {"command_id": "cmd-1"})]

    await transport.leave_and_close(WORKER_FLEET_CHANNEL)
    assert ch.presence.left == [{"status": "OFFLINE"}]
    assert fake_client.closed is True


@pytest.mark.asyncio
async def test_django_client_sends_default_and_custom_user_agent() -> None:
    seen_headers: list[str] = []

    def _handler(request: httpx.Request) -> httpx.Response:
        seen_headers.append(request.headers.get("user-agent", ""))
        return httpx.Response(200, json={"ok": True})

    mock_transport = httpx.MockTransport(_handler)

    default_env = WorkerEnvConfig.from_env({"TERBET_WORKER_API_TOKEN": "tok-1"})
    assert default_env.http_user_agent == "TerBet-Worker/1.0"

    async with DjangoClient(
        base_url="https://api.tersoo.name.ng",
        worker_token="tok-1",
        transport=mock_transport,
    ) as default_client:
        await default_client.fetch_config()

    custom_env = WorkerEnvConfig.from_env(
        {"TERBET_WORKER_API_TOKEN": "tok-1", "TERBET_HTTP_USER_AGENT": "TerBet-Worker/2.5 (Contabo)"}
    )
    assert custom_env.http_user_agent == "TerBet-Worker/2.5 (Contabo)"

    async with DjangoClient(
        base_url="https://api.tersoo.name.ng",
        worker_token="tok-1",
        user_agent=custom_env.http_user_agent,
        transport=mock_transport,
    ) as custom_client:
        await custom_client.fetch_config()

    assert seen_headers == ["TerBet-Worker/1.0", "TerBet-Worker/2.5 (Contabo)"]
    assert all("python-httpx" not in ua.lower() for ua in seen_headers)
