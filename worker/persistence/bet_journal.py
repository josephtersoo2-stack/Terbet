"""Idempotent in_flight_bet_journal enforcing anti-double-bet lifecycle and boot reconciliation."""

from __future__ import annotations

from dataclasses import dataclass
from decimal import Decimal
import sqlite3
from typing import Any

from terbet_risk_core.states import JournalStatus

from worker.persistence.outbox import OutboxRepository
from worker.persistence.sqlite_db import SqliteDatabase, format_decimal_str, utc_now_iso


class BetJournalError(Exception):
    """Base error for in_flight_bet_journal integrity violations."""


class DuplicateIdempotencyKeyError(BetJournalError):
    """Raised when attempting to create a duplicate journal row for an existing key."""


class UnknownWagerRetryError(BetJournalError):
    """Raised when attempting to retry a round/step with an unresolved SUBMITTING/UNKNOWN wager."""


class InvalidJournalTransitionError(BetJournalError):
    """Raised on any illegal JournalStatus transition."""


ALLOWED_JOURNAL_TRANSITIONS: dict[JournalStatus, frozenset[JournalStatus]] = {
    JournalStatus.PREPARED: frozenset({JournalStatus.SUBMITTING, JournalStatus.REJECTED}),
    JournalStatus.SUBMITTING: frozenset(
        {
            JournalStatus.ACCEPTED,
            JournalStatus.REJECTED,
            JournalStatus.UNKNOWN,
            JournalStatus.RECONCILIATION_REQUIRED,
        }
    ),
    JournalStatus.ACCEPTED: frozenset(
        {JournalStatus.SETTLED, JournalStatus.RECONCILIATION_REQUIRED}
    ),
    JournalStatus.UNKNOWN: frozenset(
        {JournalStatus.RECONCILIATION_REQUIRED, JournalStatus.SETTLED}
    ),
    JournalStatus.RECONCILIATION_REQUIRED: frozenset({JournalStatus.SETTLED}),
    JournalStatus.REJECTED: frozenset(),
    JournalStatus.SETTLED: frozenset(),
}

BOOT_UNRESOLVED_JOURNAL_STATUSES: tuple[str, ...] = (
    JournalStatus.PREPARED.value,
    JournalStatus.SUBMITTING.value,
    JournalStatus.UNKNOWN.value,
    JournalStatus.RECONCILIATION_REQUIRED.value,
)

OPEN_LADDER_STATUSES: tuple[str, ...] = ("OPEN", "IN_LADDER", "ACTIVE", "RECONCILIATION_REQUIRED")


@dataclass(frozen=True)
class BetJournalEntry:
    idempotency_key: str
    ladder_id: str
    provider: str
    game: str
    round_id: str
    step: int
    stake_ngn: Decimal
    pre_balance_ngn: Decimal | None
    post_balance_ngn: Decimal | None
    status: JournalStatus
    created_at: str
    updated_at: str


@dataclass(frozen=True)
class BootReconciliationReport:
    """Items detected on startup that force affected providers into RECONCILIATION_REQUIRED."""

    providers_to_lock: tuple[str, ...]
    open_ladders: tuple[dict[str, Any], ...]
    unresolved_entries: tuple[BetJournalEntry, ...]

    @property
    def has_unresolved(self) -> bool:
        return bool(self.providers_to_lock)


def _row_to_entry(row: sqlite3.Row) -> BetJournalEntry:
    return BetJournalEntry(
        idempotency_key=row["idempotency_key"],
        ladder_id=row["ladder_id"],
        provider=row["provider"],
        game=row["game"],
        round_id=row["round_id"],
        step=int(row["step"]),
        stake_ngn=Decimal(row["stake_ngn"]),
        pre_balance_ngn=Decimal(row["pre_balance_ngn"]) if row["pre_balance_ngn"] is not None else None,
        post_balance_ngn=Decimal(row["post_balance_ngn"]) if row["post_balance_ngn"] is not None else None,
        status=JournalStatus(row["status"]),
        created_at=row["created_at"],
        updated_at=row["updated_at"],
    )


class BetJournalRepository:
    """Enforces PREPARED -> SUBMITTING -> ACCEPTED|REJECTED|UNKNOWN -> SETTLED|RECONCILIATION_REQUIRED."""

    def __init__(self, db: SqliteDatabase, outbox: OutboxRepository | None = None) -> None:
        self._db = db
        self._outbox = outbox or OutboxRepository(db)

    def get(self, idempotency_key: str) -> BetJournalEntry | None:
        row = self._db.connection.execute(
            "SELECT * FROM in_flight_bet_journal WHERE idempotency_key = ?",
            (idempotency_key,),
        ).fetchone()
        return _row_to_entry(row) if row else None

    def prepare(
        self,
        *,
        idempotency_key: str,
        ladder_id: str,
        provider: str,
        game: str,
        round_id: str,
        step: int,
        stake_ngn: Decimal | int | str,
        pre_balance_ngn: Decimal | int | str | None = None,
        enqueue_outbox: bool = False,
    ) -> BetJournalEntry:
        """Durably commit PREPARED before clicking Bet; blocks duplicate keys and UNKNOWN retries."""
        now = utc_now_iso()
        stake_str = format_decimal_str(stake_ngn, allow_zero=False, allow_negative=False)
        pre_bal_str = format_decimal_str(pre_balance_ngn, allow_zero=True, allow_negative=False)

        with self._db.transaction() as conn:
            existing_key = conn.execute(
                "SELECT * FROM in_flight_bet_journal WHERE idempotency_key = ?",
                (idempotency_key,),
            ).fetchone()
            if existing_key is not None:
                existing_status = JournalStatus(existing_key["status"])
                if existing_status in {
                    JournalStatus.SUBMITTING,
                    JournalStatus.UNKNOWN,
                    JournalStatus.RECONCILIATION_REQUIRED,
                }:
                    raise UnknownWagerRetryError(
                        f"Refusing retry of unresolved {existing_status.value} wager "
                        f"(idempotency_key={idempotency_key!r})"
                    )
                raise DuplicateIdempotencyKeyError(
                    f"Duplicate idempotency_key={idempotency_key!r} (existing status={existing_status.value})"
                )

            # Guard against retrying the same (provider, game, round_id, step) with a new key
            unresolved_same_round = conn.execute(
                """
                SELECT idempotency_key, status FROM in_flight_bet_journal
                WHERE provider = ? AND game = ? AND round_id = ? AND step = ?
                  AND status IN ('PREPARED', 'SUBMITTING', 'UNKNOWN', 'RECONCILIATION_REQUIRED')
                LIMIT 1
                """,
                (provider, game, round_id, int(step)),
            ).fetchone()
            if unresolved_same_round is not None:
                raise UnknownWagerRetryError(
                    f"Refusing retry for {provider}/{game} round={round_id} step={step}: "
                    f"existing {unresolved_same_round['status']} entry "
                    f"({unresolved_same_round['idempotency_key']})"
                )

            conn.execute(
                """
                INSERT INTO in_flight_bet_journal
                    (idempotency_key, ladder_id, provider, game, round_id, step, stake_ngn, pre_balance_ngn, post_balance_ngn, status, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, ?, ?)
                """,
                (
                    idempotency_key,
                    ladder_id,
                    provider,
                    game,
                    round_id,
                    int(step),
                    stake_str,
                    pre_bal_str,
                    JournalStatus.PREPARED.value,
                    now,
                    now,
                ),
            )
            if enqueue_outbox:
                self._outbox.enqueue_event(
                    "state_change",
                    {
                        "idempotency_key": idempotency_key,
                        "ladder_id": ladder_id,
                        "provider": provider,
                        "game": game,
                        "round_id": round_id,
                        "step": int(step),
                        "stake_ngn": stake_str,
                        "status": JournalStatus.PREPARED.value,
                    },
                    conn=conn,
                )
            row = conn.execute(
                "SELECT * FROM in_flight_bet_journal WHERE idempotency_key = ?",
                (idempotency_key,),
            ).fetchone()
            return _row_to_entry(row)

    def transition(
        self,
        idempotency_key: str,
        target_status: JournalStatus,
        *,
        post_balance_ngn: Decimal | int | str | None = None,
        reconciliation_reason: str = "",
        outbox_event_type: str | None = None,
        outbox_payload: dict[str, Any] | None = None,
    ) -> BetJournalEntry:
        """Transition an existing journal entry according to ALLOWED_JOURNAL_TRANSITIONS."""
        now = utc_now_iso()
        post_bal_str = format_decimal_str(post_balance_ngn, allow_zero=True, allow_negative=False)

        with self._db.transaction() as conn:
            row = conn.execute(
                "SELECT * FROM in_flight_bet_journal WHERE idempotency_key = ?",
                (idempotency_key,),
            ).fetchone()
            if row is None:
                raise BetJournalError(f"Journal entry not found: {idempotency_key!r}")

            current = JournalStatus(row["status"])
            allowed = ALLOWED_JOURNAL_TRANSITIONS.get(current, frozenset())
            if target_status not in allowed:
                raise InvalidJournalTransitionError(
                    f"Illegal journal transition {current.value} -> {target_status.value} "
                    f"for {idempotency_key!r}"
                )

            conn.execute(
                """
                UPDATE in_flight_bet_journal
                SET status = ?,
                    post_balance_ngn = COALESCE(?, post_balance_ngn),
                    updated_at = ?
                WHERE idempotency_key = ?
                """,
                (target_status.value, post_bal_str, now, idempotency_key),
            )

            if target_status in {JournalStatus.UNKNOWN, JournalStatus.RECONCILIATION_REQUIRED}:
                self._db.log_reconciliation(
                    provider=row["provider"],
                    game=row["game"],
                    reason=reconciliation_reason or f"journal_{target_status.value.lower()}:{idempotency_key}",
                    expected_balance_ngn=row["pre_balance_ngn"],
                    actual_balance_ngn=post_bal_str,
                    resolved=False,
                    conn=conn,
                )

            if outbox_event_type is not None:
                self._outbox.enqueue_event(
                    outbox_event_type,
                    outbox_payload
                    or {
                        "idempotency_key": idempotency_key,
                        "ladder_id": row["ladder_id"],
                        "provider": row["provider"],
                        "game": row["game"],
                        "round_id": row["round_id"],
                        "step": int(row["step"]),
                        "stake_ngn": row["stake_ngn"],
                        "pre_balance_ngn": row["pre_balance_ngn"],
                        "post_balance_ngn": post_bal_str or row["post_balance_ngn"],
                        "status": target_status.value,
                    },
                    conn=conn,
                )

            updated_row = conn.execute(
                "SELECT * FROM in_flight_bet_journal WHERE idempotency_key = ?",
                (idempotency_key,),
            ).fetchone()
            return _row_to_entry(updated_row)

    def mark_submitting(self, idempotency_key: str) -> BetJournalEntry:
        return self.transition(idempotency_key, JournalStatus.SUBMITTING)

    def mark_accepted(self, idempotency_key: str) -> BetJournalEntry:
        return self.transition(idempotency_key, JournalStatus.ACCEPTED)

    def mark_rejected(self, idempotency_key: str) -> BetJournalEntry:
        return self.transition(idempotency_key, JournalStatus.REJECTED)

    def mark_unknown(self, idempotency_key: str, *, reason: str = "") -> BetJournalEntry:
        return self.transition(
            idempotency_key,
            JournalStatus.UNKNOWN,
            reconciliation_reason=reason or "timeout_or_crash_during_submit",
            outbox_event_type="reconciliation_alert",
        )

    def mark_reconciliation_required(self, idempotency_key: str, *, reason: str = "") -> BetJournalEntry:
        return self.transition(
            idempotency_key,
            JournalStatus.RECONCILIATION_REQUIRED,
            reconciliation_reason=reason or "manual_reconciliation_required",
            outbox_event_type="reconciliation_alert",
        )

    def mark_settled(
        self,
        idempotency_key: str,
        *,
        post_balance_ngn: Decimal | int | str,
        outbox_payload: dict[str, Any] | None = None,
    ) -> BetJournalEntry:
        return self.transition(
            idempotency_key,
            JournalStatus.SETTLED,
            post_balance_ngn=post_balance_ngn,
            outbox_event_type="bet_settled",
            outbox_payload=outbox_payload,
        )

    def find_unresolved_for_boot_reconciliation(self) -> BootReconciliationReport:
        """Scan open ladders and unresolved journal rows so startup locks affected providers."""
        j_placeholders = ",".join("?" for _ in BOOT_UNRESOLVED_JOURNAL_STATUSES)
        entry_rows = self._db.connection.execute(
            f"""
            SELECT * FROM in_flight_bet_journal
            WHERE status IN ({j_placeholders})
            ORDER BY created_at ASC
            """,
            BOOT_UNRESOLVED_JOURNAL_STATUSES,
        ).fetchall()
        entries = tuple(_row_to_entry(r) for r in entry_rows)

        l_placeholders = ",".join("?" for _ in OPEN_LADDER_STATUSES)
        ladder_rows = self._db.connection.execute(
            f"""
            SELECT ladder_id, provider, game, current_step, total_staked_ngn, status, opened_at
            FROM ladders
            WHERE status IN ({l_placeholders})
            ORDER BY opened_at ASC
            """,
            OPEN_LADDER_STATUSES,
        ).fetchall()
        open_ladders = tuple(dict(r) for r in ladder_rows)

        providers = sorted(
            {e.provider for e in entries} | {str(l["provider"]) for l in open_ladders}
        )
        return BootReconciliationReport(
            providers_to_lock=tuple(providers),
            open_ladders=open_ladders,
            unresolved_entries=entries,
        )

    def count_runtime_reconciliation_issues(self, provider: str) -> int:
        """Count true runtime reconciliation blockers (excludes normal live OPEN ladders)."""
        journal_count = int(
            self._db.connection.execute(
                """
                SELECT COUNT(*) FROM in_flight_bet_journal
                WHERE provider = ? AND status IN ('UNKNOWN', 'RECONCILIATION_REQUIRED')
                """,
                (provider,),
            ).fetchone()[0]
        )
        log_count = int(
            self._db.connection.execute(
                """
                SELECT COUNT(*) FROM reconciliation_log
                WHERE provider = ? AND resolved = 0
                """,
                (provider,),
            ).fetchone()[0]
        )
        return journal_count + log_count

    def has_unknown_journal_entry(self, provider: str) -> bool:
        """Return True if any bet journal row for provider is in UNKNOWN state."""
        row = self._db.connection.execute(
            """
            SELECT 1 FROM in_flight_bet_journal
            WHERE provider = ? AND status = 'UNKNOWN'
            LIMIT 1
            """,
            (provider,),
        ).fetchone()
        return row is not None
