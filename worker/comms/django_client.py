"""Direct-VPS async httpx client for Django control-plane APIs (never proxied)."""

from __future__ import annotations

from typing import Any
import httpx


class DjangoClientError(Exception):
    """Raised when a Django control-plane request fails or returns non-2xx."""


class DjangoClient:
    """Async REST client speaking strictly over direct VPS egress (trust_env=False)."""

    def __init__(
        self,
        *,
        base_url: str,
        worker_token: str,
        timeout_sec: float = 10.0,
        user_agent: str = "TerBet-Worker/1.0",
        transport: httpx.AsyncBaseTransport | None = None,
    ) -> None:
        self.base_url = base_url.rstrip("/")
        self._worker_token = worker_token.strip()
        self._user_agent = (user_agent or "TerBet-Worker/1.0").strip() or "TerBet-Worker/1.0"
        self._client = httpx.AsyncClient(
            base_url=self.base_url,
            timeout=timeout_sec,
            trust_env=False,  # Never inherit HTTP_PROXY / HTTPS_PROXY betting proxy env vars
            transport=transport,
            headers={
                "Authorization": f"Bearer {self._worker_token}",
                "Accept": "application/json",
                "User-Agent": self._user_agent,
            },
        )

    def _url(self, path: str) -> str:
        if path.startswith("/terbet-api/"):
            return path
        if not path.startswith("/"):
            path = f"/{path}"
        return f"/terbet-api/v1/worker{path}"

    async def _request_json(self, method: str, path: str, **kwargs: Any) -> dict[str, Any]:
        try:
            resp = await self._client.request(method, self._url(path), **kwargs)
        except httpx.HTTPError as exc:
            raise DjangoClientError(f"{method} {path} network error: {exc}") from exc
        if resp.status_code < 200 or resp.status_code >= 300:
            raise DjangoClientError(
                f"{method} {path} failed with HTTP {resp.status_code}: {resp.text[:300]}"
            )
        return dict(resp.json())

    async def fetch_config(self) -> dict[str, Any]:
        return await self._request_json("GET", "/config/")

    async def send_heartbeat(self, payload: dict[str, Any]) -> dict[str, Any]:
        return await self._request_json("POST", "/heartbeat/", json=payload)

    async def flush_outbox_batch(self, worker_id: str, events: list[dict[str, Any]]) -> list[str]:
        data = await self._request_json(
            "POST",
            "/outbox/batch/",
            json={"worker_id": worker_id, "events": events},
        )
        return [str(eid) for eid in data.get("acked_event_ids", [])]

    async def fetch_pending_commands(self, worker_id: str) -> list[dict[str, Any]]:
        data = await self._request_json(
            "GET",
            "/commands/pending/",
            params={"worker_id": worker_id},
        )
        return list(data.get("commands", []))

    async def ack_command(
        self,
        *,
        worker_id: str,
        command_id: str,
        status: str,
        ack_payload: dict[str, Any] | None = None,
        round_trip_ms: int | None = None,
    ) -> dict[str, Any]:
        body: dict[str, Any] = {
            "worker_id": worker_id,
            "command_id": command_id,
            "status": status,
            "ack_payload": ack_payload or {},
        }
        if round_trip_ms is not None:
            body["round_trip_ms"] = int(round_trip_ms)
        return await self._request_json("POST", "/commands/ack/", json=body)

    async def upload_snapshot(
        self,
        *,
        worker_id: str,
        provider: str,
        game: str,
        trigger_reason: str,
        jpeg_bytes: bytes,
    ) -> dict[str, Any]:
        files = {
            "image": (f"{provider or 'fleet'}_{game or 'tab'}.jpg", jpeg_bytes, "image/jpeg"),
        }
        data = {
            "worker_id": worker_id,
            "provider": provider,
            "game": game,
            "trigger_reason": trigger_reason,
        }
        return await self._request_json("POST", "/snapshots/", data=data, files=files)

    async def claim_login_session(self, session_id: str) -> dict[str, Any]:
        """Atomically claim the one-time VNC WebSocket token for a login session."""
        return await self._request_json("POST", f"/login-sessions/{session_id}/claim/")

    async def update_login_session_status(
        self,
        session_id: str,
        status: str,
        *,
        auth_verified: bool | None = None,
        status_note: str | None = None,
    ) -> dict[str, Any]:
        body: dict[str, Any] = {"status": status}
        if auth_verified is not None:
            body["auth_verified"] = bool(auth_verified)
        if status_note is not None:
            body["status_note"] = str(status_note)[:255]
        return await self._request_json("POST", f"/login-sessions/{session_id}/status/", json=body)

    async def close(self) -> None:
        await self._client.aclose()

    async def __aenter__(self) -> DjangoClient:
        return self

    async def __aexit__(self, *args: object) -> None:
        await self.close()
