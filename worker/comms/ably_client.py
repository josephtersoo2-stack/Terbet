"""Async Ably Realtime client (ably-pubsub-server>=4.0.0) with Presence, throttling, and replay protection."""

from __future__ import annotations

from collections.abc import Awaitable, Callable
from datetime import datetime, timezone
import logging
import time
from typing import Any, Protocol

from worker.persistence.sqlite_db import SqliteDatabase

logger = logging.getLogger(__name__)

# Shared channel name matching server/worker_fleet/models.py and web/src/hooks/useAblyWorkerFleet.ts
WORKER_FLEET_CHANNEL = "terbet:worker-fleet"

CRITICAL_EVENTS: frozenset[str] = frozenset(
    {
        "WORKER_ONLINE",
        "WORKER_OFFLINE",
        "SCOUT_2_OF_2",
        "TRIGGER_READY",
        "TRIGGER_EXPIRED",
        "STEP_2",
        "STEP_3",
        "STEP_4",
        "STEP_5",
        "STEP_6",
        "WIN",
        "LOSS",
        "SLICE_LOCKED",
        "FLEET_LOCKED",
        "STALE_FEED",
        "AUTH_REQUIRED",
        "BET_UNKNOWN",
        "RECONCILIATION_REQUIRED",
        "EMERGENCY_STOP",
        "COMMAND_ACK",
    }
)

CommandHandler = Callable[[dict[str, Any]], Awaitable[tuple[str, dict[str, Any]]]]
ConfigUpdateHandler = Callable[[dict[str, Any]], Awaitable[None]]
MessageCallback = Callable[[str, dict[str, Any]], Awaitable[None]]


class AblyTransport(Protocol):
    async def connect(self, client_id: str, channel_name: str, presence_data: dict[str, Any]) -> None: ...
    async def publish(self, channel_name: str, event_name: str, data: dict[str, Any]) -> None: ...
    async def subscribe(self, channel_name: str, event_name: str, callback: MessageCallback) -> None: ...
    async def leave_and_close(self, channel_name: str) -> None: ...


class RealAblyTransport:
    """Production transport backed by ably-pubsub-server>=4.0.0 (asyncio)."""

    def __init__(self, api_key: str) -> None:
        self._api_key = api_key
        self._client: Any = None
        self._channel: Any = None

    async def connect(self, client_id: str, channel_name: str, presence_data: dict[str, Any]) -> None:
        from ably.pubsub.server import create_realtime_client

        self._client = create_realtime_client(key=self._api_key, client_id=client_id)
        # In ably-pubsub-server>=4.0.0, connect() is synchronous and returns None.
        self._client.connect()
        self._channel = self._client.channels.get(channel_name)
        await self._channel.attach()
        await self._channel.presence.enter(presence_data)

    async def publish(self, channel_name: str, event_name: str, data: dict[str, Any]) -> None:
        if self._channel is None:
            return
        await self._channel.publish(event_name, data)

    async def subscribe(self, channel_name: str, event_name: str, callback: MessageCallback) -> None:
        if self._channel is None:
            return

        async def _listener(message: Any) -> None:
            raw = getattr(message, "data", None)
            if isinstance(raw, dict):
                await callback(event_name, raw)

        await self._channel.subscribe(event_name, _listener)

    async def leave_and_close(self, channel_name: str) -> None:
        try:
            if self._channel is not None:
                await self._channel.presence.leave({"status": "OFFLINE"})
        except Exception as exc:
            logger.debug("Ably presence leave failed cleanly: %s", exc)
        try:
            if self._client is not None:
                await self._client.close()
        except Exception as exc:
            logger.debug("Ably close failed cleanly: %s", exc)


class NoopAblyTransport:
    """Fallback transport when TERBET_ABLY_API_KEY is unset (e.g., offline sandbox tests)."""

    def __init__(self) -> None:
        self.published: list[tuple[str, str, dict[str, Any]]] = []
        self.presence_entered: dict[str, Any] | None = None
        self.closed = False
        self._handlers: dict[str, list[MessageCallback]] = {}

    async def connect(self, client_id: str, channel_name: str, presence_data: dict[str, Any]) -> None:
        self.presence_entered = {"client_id": client_id, "channel": channel_name, **presence_data}

    async def publish(self, channel_name: str, event_name: str, data: dict[str, Any]) -> None:
        self.published.append((channel_name, event_name, data))

    async def subscribe(self, channel_name: str, event_name: str, callback: MessageCallback) -> None:
        self._handlers.setdefault(event_name, []).append(callback)

    async def inject_event(self, event_name: str, data: dict[str, Any]) -> None:
        for cb in self._handlers.get(event_name, ()):
            await cb(event_name, data)

    async def leave_and_close(self, channel_name: str) -> None:
        self.closed = True


def _parse_iso_utc(raw: str | None) -> datetime | None:
    if not raw:
        return None
    try:
        dt = datetime.fromisoformat(str(raw).replace("Z", "+00:00"))
    except ValueError:
        return None
    if dt.tzinfo is None:
        return dt.replace(tzinfo=timezone.utc)
    return dt.astimezone(timezone.utc)


class AblyFleetClient:
    """Coordinates Presence, throttled multiplier ticks, critical events, and secured commands."""

    def __init__(
        self,
        *,
        worker_id: str,
        db: SqliteDatabase,
        api_key: str | None = None,
        channel_name: str = WORKER_FLEET_CHANNEL,
        transport: AblyTransport | None = None,
        tick_throttle_sec: float = 1.0,
        ack_callback: Callable[[str, str, dict[str, Any], int], Awaitable[None]] | None = None,
    ) -> None:
        self.worker_id = worker_id
        self.db = db
        self.channel_name = channel_name
        self.tick_throttle_sec = tick_throttle_sec
        self.ack_callback = ack_callback
        if transport is not None:
            self.transport = transport
        elif api_key and ":" in api_key:
            self.transport = RealAblyTransport(api_key)
        else:
            self.transport = NoopAblyTransport()
        self._last_tick_by_tab: dict[str, float] = {}
        self._command_handler: CommandHandler | None = None
        self._config_handler: ConfigUpdateHandler | None = None
        self.connected = False

    async def start(
        self,
        *,
        on_command: CommandHandler,
        on_config_updated: ConfigUpdateHandler,
        presence_data: dict[str, Any] | None = None,
    ) -> None:
        self._command_handler = on_command
        self._config_handler = on_config_updated
        pdata = {"worker_id": self.worker_id, "status": "ONLINE", **(presence_data or {})}
        await self.transport.connect(self.worker_id, self.channel_name, pdata)
        await self.transport.subscribe(self.channel_name, "WORKER_COMMAND", self._on_raw_message)
        await self.transport.subscribe(self.channel_name, "CONFIG_UPDATED", self._on_raw_message)
        self.connected = True
        await self.publish_event("WORKER_ONLINE", {"worker_id": self.worker_id, "status": "ONLINE"})

    async def _on_raw_message(self, event_name: str, data: dict[str, Any]) -> None:
        if event_name == "CONFIG_UPDATED":
            if self._config_handler is not None:
                await self._config_handler(data)
            return
        if event_name == "WORKER_COMMAND":
            await self.process_command(data)

    async def publish_event(self, event_name: str, data: dict[str, Any]) -> None:
        payload = {"worker_id": self.worker_id, "timestamp": datetime.now(timezone.utc).isoformat(), **data}
        await self.transport.publish(self.channel_name, event_name, payload)

    async def publish_multiplier_tick(
        self,
        *,
        provider: str,
        game: str,
        round_id: str,
        multiplier: str,
        state: str,
        ws_age_sec: str,
        now_monotonic: float | None = None,
    ) -> bool:
        """Throttle repetitive multiplier ticks to at most 1 per tick_throttle_sec per tab."""
        key = f"{provider}:{game}"
        now = time.monotonic() if now_monotonic is None else now_monotonic
        last = self._last_tick_by_tab.get(key)
        if last is not None and (now - last) < self.tick_throttle_sec:
            return False
        self._last_tick_by_tab[key] = now
        await self.publish_event(
            "MULTIPLIER_TICK",
            {
                "provider": provider,
                "game": game,
                "round_id": round_id,
                "crash_multiplier": multiplier,
                "state": state,
                "ws_age_sec": ws_age_sec,
            },
        )
        return True

    async def process_command(self, cmd: dict[str, Any]) -> tuple[str, dict[str, Any]] | None:
        """Validate target worker, expiry, and replay protection before executing a command."""
        target_worker = str(cmd.get("worker_id") or "")
        if target_worker and target_worker != self.worker_id:
            return None

        command_id = str(cmd.get("command_id") or "").strip()
        command_type = str(cmd.get("command_type") or "").strip().upper()
        if not command_id or not command_type:
            return None

        # Replay protection persisted in local SQLite worker_kv
        if self.db.has_processed_command(command_id):
            logger.debug("Ignoring replayed command_id=%s", command_id)
            return None

        issued_at = _parse_iso_utc(cmd.get("issued_at"))
        expires_at = _parse_iso_utc(cmd.get("expires_at"))
        now_utc = datetime.now(timezone.utc)

        if expires_at is not None and now_utc > expires_at:
            status_val = "EXPIRED"
            ack_payload = {"reason": "command_expired"}
            rtt = max(0, int((now_utc - issued_at).total_seconds() * 1000)) if issued_at else 0
            self.db.record_processed_command(command_id, {"status": status_val, "ack_payload": ack_payload})
            if self.ack_callback is not None:
                await self.ack_callback(command_id, status_val, ack_payload, rtt)
            await self.publish_event(
                "COMMAND_ACK",
                {"command_id": command_id, "command_type": command_type, "status": status_val, "round_trip_ms": rtt, "ack_payload": ack_payload},
            )
            return status_val, ack_payload

        start_mono = time.monotonic()
        if self._command_handler is None:
            status_val, ack_payload = "REJECTED", {"reason": "no_command_handler"}
        else:
            status_val, ack_payload = await self._command_handler(cmd)

        end_utc = datetime.now(timezone.utc)
        if issued_at is not None:
            rtt = max(0, int((end_utc - issued_at).total_seconds() * 1000))
        else:
            rtt = max(0, int((time.monotonic() - start_mono) * 1000))

        self.db.record_processed_command(
            command_id,
            {"status": status_val, "ack_payload": ack_payload, "round_trip_ms": rtt},
        )
        if self.ack_callback is not None:
            await self.ack_callback(command_id, status_val, ack_payload, rtt)
        await self.publish_event(
            "COMMAND_ACK",
            {
                "command_id": command_id,
                "command_type": command_type,
                "status": status_val,
                "round_trip_ms": rtt,
                "ack_payload": ack_payload,
            },
        )
        return status_val, ack_payload

    async def close(self) -> None:
        if self.connected:
            try:
                await self.publish_event("WORKER_OFFLINE", {"worker_id": self.worker_id, "status": "OFFLINE"})
            except Exception:
                pass
            await self.transport.leave_and_close(self.channel_name)
            self.connected = False
