"""SQLite WAL database manager with versioned schema migrations and KV helpers."""

from __future__ import annotations

from collections.abc import Iterator
from contextlib import contextmanager
from datetime import datetime, timezone
from decimal import Decimal
import json
from pathlib import Path
import sqlite3
from typing import Any

from terbet_risk_core.config import parse_decimal, quantize_money


def utc_now_iso() -> str:
    """Return current UTC timestamp in ISO-8601 format with microseconds."""
    return datetime.now(timezone.utc).isoformat()


def format_decimal_str(value: Decimal | int | str | None, *, allow_zero: bool = True, allow_negative: bool = True) -> str | None:
    """Format a Decimal strictly as a 2-decimal-place text string (never float)."""
    if value is None:
        return None
    dec = parse_decimal(value, "amount", allow_zero=allow_zero, allow_negative=allow_negative)
    return str(quantize_money(dec))


_MIGRATION_V1 = """
CREATE TABLE IF NOT EXISTS local_rounds (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    provider TEXT NOT NULL,
    game TEXT NOT NULL,
    round_id TEXT NOT NULL,
    crash_multiplier TEXT NOT NULL,
    source_ts TEXT,
    receive_ts TEXT NOT NULL,
    data_source TEXT NOT NULL DEFAULT 'ws',
    validity_status TEXT NOT NULL DEFAULT 'VALID',
    synced INTEGER NOT NULL DEFAULT 0,
    UNIQUE(provider, game, round_id)
);

CREATE INDEX IF NOT EXISTS idx_local_rounds_synced ON local_rounds(synced, id);

CREATE TABLE IF NOT EXISTS triggers (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    provider TEXT NOT NULL,
    game TEXT NOT NULL,
    target_round_id TEXT NOT NULL,
    expiry_round_id TEXT NOT NULL,
    streak_count INTEGER NOT NULL,
    status TEXT NOT NULL,
    tie_break_reason TEXT NOT NULL DEFAULT '',
    created_at TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_triggers_provider_round ON triggers(provider, target_round_id);

CREATE TABLE IF NOT EXISTS ladders (
    ladder_id TEXT PRIMARY KEY,
    provider TEXT NOT NULL,
    game TEXT NOT NULL,
    current_step INTEGER NOT NULL,
    total_staked_ngn TEXT NOT NULL,
    status TEXT NOT NULL,
    opened_at TEXT NOT NULL,
    closed_at TEXT,
    realized_pnl_ngn TEXT NOT NULL DEFAULT '0.00'
);

CREATE INDEX IF NOT EXISTS idx_ladders_provider_status ON ladders(provider, status);

CREATE TABLE IF NOT EXISTS in_flight_bet_journal (
    idempotency_key TEXT PRIMARY KEY,
    ladder_id TEXT NOT NULL,
    provider TEXT NOT NULL,
    game TEXT NOT NULL,
    round_id TEXT NOT NULL,
    step INTEGER NOT NULL,
    stake_ngn TEXT NOT NULL,
    pre_balance_ngn TEXT,
    post_balance_ngn TEXT,
    status TEXT NOT NULL,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL,
    FOREIGN KEY(ladder_id) REFERENCES ladders(ladder_id)
);

CREATE INDEX IF NOT EXISTS idx_journal_provider_status ON in_flight_bet_journal(provider, status);
CREATE INDEX IF NOT EXISTS idx_journal_round_lookup ON in_flight_bet_journal(provider, game, round_id, step);

CREATE TABLE IF NOT EXISTS outbox_events (
    event_id TEXT PRIMARY KEY,
    event_type TEXT NOT NULL,
    payload_json TEXT NOT NULL,
    attempts INTEGER NOT NULL DEFAULT 0,
    next_retry_at TEXT NOT NULL,
    created_at TEXT NOT NULL,
    synced_at TEXT
);

CREATE INDEX IF NOT EXISTS idx_outbox_pending ON outbox_events(synced_at, next_retry_at, created_at);

CREATE TABLE IF NOT EXISTS reconciliation_log (
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    provider TEXT NOT NULL,
    game TEXT NOT NULL DEFAULT '',
    reason TEXT NOT NULL,
    expected_balance_ngn TEXT,
    actual_balance_ngn TEXT,
    delta_ngn TEXT,
    resolved INTEGER NOT NULL DEFAULT 0,
    created_at TEXT NOT NULL,
    resolved_at TEXT
);

CREATE INDEX IF NOT EXISTS idx_reconcile_provider_resolved ON reconciliation_log(provider, resolved);

CREATE TABLE IF NOT EXISTS worker_kv (
    key TEXT PRIMARY KEY,
    value_json TEXT NOT NULL,
    updated_at TEXT NOT NULL
);
"""

MIGRATIONS: tuple[tuple[int, str], ...] = (
    (1, _MIGRATION_V1),
)


class SqliteDatabase:
    """Thread-safe local SQLite WAL connection manager for TerBet worker state."""

    def __init__(self, db_path: str | Path) -> None:
        self.db_path = Path(db_path)
        self.db_path.parent.mkdir(parents=True, exist_ok=True)
        self._conn = sqlite3.connect(
            str(self.db_path),
            isolation_level=None,  # Explicit transaction control (BEGIN IMMEDIATE)
            check_same_thread=False,
        )
        self._conn.row_factory = sqlite3.Row
        self._apply_pragmas()
        self.migrate()

    @property
    def connection(self) -> sqlite3.Connection:
        return self._conn

    def _apply_pragmas(self) -> None:
        self._conn.execute("PRAGMA journal_mode=WAL;")
        self._conn.execute("PRAGMA foreign_keys=ON;")
        self._conn.execute("PRAGMA synchronous=NORMAL;")
        self._conn.execute("PRAGMA busy_timeout=5000;")

    def migrate(self) -> int:
        """Apply any pending schema migrations inside immediate transactions."""
        self._conn.execute(
            """
            CREATE TABLE IF NOT EXISTS schema_migrations (
                version INTEGER PRIMARY KEY,
                applied_at TEXT NOT NULL
            );
            """
        )
        applied = {
            row["version"]
            for row in self._conn.execute("SELECT version FROM schema_migrations").fetchall()
        }
        latest = max(applied, default=0)
        for version, ddl in MIGRATIONS:
            if version in applied:
                continue
            with self.transaction() as conn:
                for statement in ddl.split(";"):
                    stmt = statement.strip()
                    if stmt:
                        conn.execute(stmt)
                conn.execute(
                    "INSERT INTO schema_migrations (version, applied_at) VALUES (?, ?)",
                    (version, utc_now_iso()),
                )
            latest = max(latest, version)
        return latest

    @contextmanager
    def transaction(self) -> Iterator[sqlite3.Connection]:
        """Run a block inside an explicit BEGIN IMMEDIATE transaction."""
        self._conn.execute("BEGIN IMMEDIATE")
        try:
            yield self._conn
        except BaseException:
            self._conn.execute("ROLLBACK")
            raise
        else:
            self._conn.execute("COMMIT")

    def integrity_check(self) -> str:
        """Run SQLite PRAGMA integrity_check and return result string ('ok' when healthy)."""
        row = self._conn.execute("PRAGMA integrity_check;").fetchone()
        return str(row[0]) if row else "error"

    def journal_mode(self) -> str:
        row = self._conn.execute("PRAGMA journal_mode;").fetchone()
        return str(row[0]).lower() if row else ""

    def foreign_keys_enabled(self) -> bool:
        row = self._conn.execute("PRAGMA foreign_keys;").fetchone()
        return bool(row and int(row[0]) == 1)

    # --- Key-Value helpers (config_version, emergency_stop, command_id replay set) ---

    def set_kv(self, key: str, value: Any, *, conn: sqlite3.Connection | None = None) -> None:
        target = conn or self._conn
        target.execute(
            """
            INSERT INTO worker_kv (key, value_json, updated_at)
            VALUES (?, ?, ?)
            ON CONFLICT(key) DO UPDATE SET
                value_json = excluded.value_json,
                updated_at = excluded.updated_at
            """,
            (key, json.dumps(value), utc_now_iso()),
        )

    def get_kv(self, key: str, default: Any = None) -> Any:
        row = self._conn.execute(
            "SELECT value_json FROM worker_kv WHERE key = ?",
            (key,),
        ).fetchone()
        if row is None:
            return default
        return json.loads(row["value_json"])

    def delete_kv(self, key: str, *, conn: sqlite3.Connection | None = None) -> None:
        target = conn or self._conn
        target.execute("DELETE FROM worker_kv WHERE key = ?", (key,))

    def has_processed_command(self, command_id: str) -> bool:
        return self.get_kv(f"cmd:{command_id}") is not None

    def record_processed_command(self, command_id: str, result: dict[str, Any]) -> None:
        self.set_kv(f"cmd:{command_id}", result)

    # --- Domain write helpers ---

    def record_round(
        self,
        *,
        provider: str,
        game: str,
        round_id: str,
        crash_multiplier: Decimal | int | str,
        source_ts: str | None = None,
        receive_ts: str | None = None,
        data_source: str = "ws",
        validity_status: str = "VALID",
        conn: sqlite3.Connection | None = None,
    ) -> bool:
        """Insert a round idempotently; returns True if newly inserted, False if duplicate."""
        target = conn or self._conn
        mult = format_decimal_str(crash_multiplier, allow_zero=True, allow_negative=False)
        cursor = target.execute(
            """
            INSERT OR IGNORE INTO local_rounds
                (provider, game, round_id, crash_multiplier, source_ts, receive_ts, data_source, validity_status, synced)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, 0)
            """,
            (
                provider,
                game,
                round_id,
                mult,
                source_ts,
                receive_ts or utc_now_iso(),
                data_source,
                validity_status,
            ),
        )
        return cursor.rowcount == 1

    def record_trigger(
        self,
        *,
        provider: str,
        game: str,
        target_round_id: str,
        expiry_round_id: str,
        streak_count: int,
        status: str,
        tie_break_reason: str = "",
        created_at: str | None = None,
        conn: sqlite3.Connection | None = None,
    ) -> int:
        target = conn or self._conn
        cursor = target.execute(
            """
            INSERT INTO triggers
                (provider, game, target_round_id, expiry_round_id, streak_count, status, tie_break_reason, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """,
            (
                provider,
                game,
                target_round_id,
                expiry_round_id,
                int(streak_count),
                status,
                tie_break_reason,
                created_at or utc_now_iso(),
            ),
        )
        return int(cursor.lastrowid)

    def upsert_ladder(
        self,
        *,
        ladder_id: str,
        provider: str,
        game: str,
        current_step: int,
        total_staked_ngn: Decimal | int | str,
        status: str,
        opened_at: str | None = None,
        closed_at: str | None = None,
        realized_pnl_ngn: Decimal | int | str = Decimal("0.00"),
        conn: sqlite3.Connection | None = None,
    ) -> None:
        target = conn or self._conn
        target.execute(
            """
            INSERT INTO ladders
                (ladder_id, provider, game, current_step, total_staked_ngn, status, opened_at, closed_at, realized_pnl_ngn)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT(ladder_id) DO UPDATE SET
                current_step = excluded.current_step,
                total_staked_ngn = excluded.total_staked_ngn,
                status = excluded.status,
                closed_at = excluded.closed_at,
                realized_pnl_ngn = excluded.realized_pnl_ngn
            """,
            (
                ladder_id,
                provider,
                game,
                int(current_step),
                format_decimal_str(total_staked_ngn, allow_zero=True, allow_negative=False),
                status,
                opened_at or utc_now_iso(),
                closed_at,
                format_decimal_str(realized_pnl_ngn, allow_zero=True, allow_negative=True),
            ),
        )

    def log_reconciliation(
        self,
        *,
        provider: str,
        reason: str,
        game: str = "",
        expected_balance_ngn: Decimal | int | str | None = None,
        actual_balance_ngn: Decimal | int | str | None = None,
        resolved: bool = False,
        conn: sqlite3.Connection | None = None,
    ) -> int:
        target = conn or self._conn
        exp_dec = (
            quantize_money(parse_decimal(expected_balance_ngn, "expected_balance_ngn", allow_zero=True, allow_negative=True))
            if expected_balance_ngn is not None
            else None
        )
        act_dec = (
            quantize_money(parse_decimal(actual_balance_ngn, "actual_balance_ngn", allow_zero=True, allow_negative=True))
            if actual_balance_ngn is not None
            else None
        )
        delta = str(quantize_money(act_dec - exp_dec)) if (exp_dec is not None and act_dec is not None) else None
        now = utc_now_iso()
        cursor = target.execute(
            """
            INSERT INTO reconciliation_log
                (provider, game, reason, expected_balance_ngn, actual_balance_ngn, delta_ngn, resolved, created_at, resolved_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
            (
                provider,
                game,
                reason,
                str(exp_dec) if exp_dec is not None else None,
                str(act_dec) if act_dec is not None else None,
                delta,
                1 if resolved else 0,
                now,
                now if resolved else None,
            ),
        )
        return int(cursor.lastrowid)

    def close(self) -> None:
        self._conn.close()

    def __enter__(self) -> SqliteDatabase:
        return self

    def __exit__(self, *args: object) -> None:
        self.close()
