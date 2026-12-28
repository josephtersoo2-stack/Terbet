"""Diagnostic JPEG snapshot coordinator for manual and automatic risk triggers."""

from __future__ import annotations

from collections.abc import Awaitable, Callable
import logging
from typing import Any

from worker.comms.django_client import DjangoClient, DjangoClientError

logger = logging.getLogger(__name__)

CaptureFn = Callable[[str, str], Awaitable[bytes | None]]


class SnapshotService:
    """Captures compressed JPEGs via ApostateBrowserPool and uploads to Django."""

    def __init__(
        self,
        *,
        worker_id: str,
        django_client: DjangoClient,
        capture_fn: CaptureFn,
    ) -> None:
        self.worker_id = worker_id
        self.django_client = django_client
        self.capture_fn = capture_fn

    async def capture_and_upload(
        self,
        *,
        provider: str,
        game: str,
        trigger_reason: str,
        jpeg_bytes: bytes | None = None,
    ) -> dict[str, Any] | None:
        data = jpeg_bytes
        if data is None:
            try:
                data = await self.capture_fn(provider, game)
            except Exception as exc:
                logger.warning("Snapshot capture failed for %s/%s: %s", provider, game, exc)
                return None

        if not data:
            return None

        try:
            return await self.django_client.upload_snapshot(
                worker_id=self.worker_id,
                provider=provider,
                game=game,
                trigger_reason=trigger_reason,
                jpeg_bytes=data,
            )
        except DjangoClientError as exc:
            logger.warning("Snapshot upload failed for %s/%s (%s): %s", provider, game, trigger_reason, exc)
            return None
