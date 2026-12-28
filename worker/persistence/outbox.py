"""Transactional outbox with exponential backoff for durable Django sync."""

from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime, timedelta, timezone
import json
import sqlite3
from typing import Any, Sequence
import uuid

from worker.persistence.sqlite_db import SqliteDatabase


def _parse_iso(ts: str) -> datetime:
    dt = datetime.fromisoformat(ts)
    if dt.tzinfo is None:
        return dt.replace(tzinfo=timezone.utc)
    return dt.astimezone(timezone.utc)


@dataclass(frozen=True)
class OutboxEvent:
    """Durable outbox row queued for batched delivery to Django."""

    event_id: str
    event_type: str
    payload: dict[str, Any]
    attempts: int
    next_retry_at: str
    created_at: str
    synced_at: str | None


class OutboxRepository:
    """Manages atomic event enqueueing, batch claiming, ACKs, and exponential backoff."""

    def __init__(self, db: SqliteDatabase) -> None:
        self._db = db

    def enqueue_event(
        self,
        event_type: str,
        payload: dict[str, Any],
        *,
        event_id: str | None = None,
        now: datetime | None = None,
        conn: sqlite3.Connection | None = None,
    ) -> str:
        """Atomically enqueue an event; safe to pass an active transaction conn."""
        eid = event_id or str(uuid.uuid4())
        ts = (now or datetime.now(timezone.utc)).astimezone(timezone.utc).isoformat()
        target = conn or self._db.connection
        target.execute(
            """
            INSERT OR IGNORE INTO outbox_events
                (event_id, event_type, payload_json, attempts, next_retry_at, created_at, synced_at)
            VALUES (?, ?, ?, 0, ?, ?, NULL)
            """,
            (eid, event_type, json.dumps(payload), ts, ts),
        )
        return eid

    def claim_unsynced_batch(
        self,
        limit: int = 50,
        *,
        now: datetime | None = None,
    ) -> list[OutboxEvent]:
        """Return up to `limit` unsynced events whose retry timestamp has arrived."""
        cutoff = (now or datetime.now(timezone.utc)).astimezone(timezone.utc).isoformat()
        rows = self._db.connection.execute(
            """
            SELECT event_id, event_type, payload_json, attempts, next_retry_at, created_at, synced_at
            FROM outbox_events
            WHERE synced_at IS NULL AND next_retry_at <= ?
            ORDER BY created_at ASC, event_id ASC
            LIMIT ?
            """,
            (cutoff, int(limit)),
        ).fetchall()
        return [
            OutboxEvent(
                event_id=row["event_id"],
                event_type=row["event_type"],
                payload=json.loads(row["payload_json"]),
                attempts=int(row["attempts"]),
                next_retry_at=row["next_retry_at"],
                created_at=row["created_at"],
                synced_at=row["synced_at"],
            )
            for row in rows
        ]

    def mark_synced(
        self,
        acked_event_ids: Sequence[str],
        *,
        synced_at: datetime | None = None,
    ) -> int:
        """Mark acknowledged event IDs as synced (idempotent)."""
        ids = list(dict.fromkeys(acked_event_ids))
        if not ids:
            return 0
        ts = (synced_at or datetime.now(timezone.utc)).astimezone(timezone.utc).isoformat()
        placeholders = ",".join("?" for _ in ids)
        with self._db.transaction() as conn:
            cursor = conn.execute(
                f"UPDATE outbox_events SET synced_at = ? WHERE event_id IN ({placeholders}) AND synced_at IS NULL",
                (ts, *ids),
            )
        return int(cursor.rowcount)

    def record_failure(
        self,
        event_ids: Sequence[str],
        backoff_sec: int = 5,
        *,
        max_backoff_sec: int = 300,
        now: datetime | None = None,
    ) -> int:
        """Increment retry count and apply exponential backoff to failed event IDs."""
        ids = list(dict.fromkeys(event_ids))
        if not ids:
            return 0
        base_dt = (now or datetime.now(timezone.utc)).astimezone(timezone.utc)
        updated = 0
        with self._db.transaction() as conn:
            for eid in ids:
                row = conn.execute(
                    "SELECT attempts FROM outbox_events WHERE event_id = ? AND synced_at IS NULL",
                    (eid,),
                ).fetchone()
                if row is None:
                    continue
                attempts = int(row["attempts"]) + 1
                delay = min(int(max_backoff_sec), int(backoff_sec) * (2 ** (attempts - 1)))
                next_retry = (base_dt + timedelta(seconds=delay)).isoformat()
                conn.execute(
                    "UPDATE outbox_events SET attempts = ?, next_retry_at = ? WHERE event_id = ?",
                    (attempts, next_retry, eid),
                )
                updated += 1
        return updated

    def count_pending(self) -> int:
        row = self._db.connection.execute(
            "SELECT COUNT(*) AS cnt FROM outbox_events WHERE synced_at IS NULL"
        ).fetchone()
        return int(row["cnt"]) if row else 0
