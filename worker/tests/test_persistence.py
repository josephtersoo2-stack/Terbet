"""Tests for worker SQLite WAL persistence, idempotent bet journal, and transactional outbox."""

from datetime import datetime, timedelta, timezone
from decimal import Decimal
import pytest

from terbet_risk_core.states import JournalStatus

from worker.persistence import (
    BetJournalRepository,
    DuplicateIdempotencyKeyError,
    InvalidJournalTransitionError,
    OutboxRepository,
    SqliteDatabase,
    UnknownWagerRetryError,
)


EXPECTED_TABLES = {
    "local_rounds",
    "triggers",
    "ladders",
    "in_flight_bet_journal",
    "outbox_events",
    "reconciliation_log",
    "worker_kv",
    "schema_migrations",
}


def test_sqlite_wal_schema_and_kv_helpers(tmp_path):
    db_path = tmp_path / "worker.db"
    with SqliteDatabase(db_path) as db:
        assert db.journal_mode() == "wal"
        assert db.foreign_keys_enabled() is True
        assert db.integrity_check() == "ok"

        tables = {
            row["name"]
            for row in db.connection.execute(
                "SELECT name FROM sqlite_master WHERE type='table'"
            ).fetchall()
        }
        assert EXPECTED_TABLES.issubset(tables)

        # Idempotent round insert
        assert (
            db.record_round(
                provider="bcgame",
                game="crash",
                round_id="R100",
                crash_multiplier=Decimal("1.42"),
            )
            is True
        )
        assert (
            db.record_round(
                provider="bcgame",
                game="crash",
                round_id="R100",
                crash_multiplier=Decimal("1.42"),
            )
            is False
        )

        # KV replay protection & persisted flags
        db.set_kv("config_version", 4)
        db.set_kv("emergency_stop", True)
        assert db.get_kv("config_version") == 4
        assert db.get_kv("emergency_stop") is True
        assert db.has_processed_command("cmd-123") is False
        db.record_processed_command("cmd-123", {"ok": True})
        assert db.has_processed_command("cmd-123") is True


def test_bet_journal_anti_double_bet_and_lifecycle(tmp_path):
    with SqliteDatabase(tmp_path / "journal.db") as db:
        outbox = OutboxRepository(db)
        journal = BetJournalRepository(db, outbox=outbox)

        db.upsert_ladder(
            ladder_id="L-1",
            provider="bcgame",
            game="crash",
            current_step=1,
            total_staked_ngn=Decimal("50.00"),
            status="OPEN",
        )

        entry = journal.prepare(
            idempotency_key="ik-bc-r1-s1",
            ladder_id="L-1",
            provider="bcgame",
            game="crash",
            round_id="R1",
            step=1,
            stake_ngn=Decimal("50.00"),
            pre_balance_ngn=Decimal("10000.00"),
        )
        assert entry.status == JournalStatus.PREPARED

        # Duplicate key rejected before submit
        with pytest.raises(DuplicateIdempotencyKeyError):
            journal.prepare(
                idempotency_key="ik-bc-r1-s1",
                ladder_id="L-1",
                provider="bcgame",
                game="crash",
                round_id="R1",
                step=1,
                stake_ngn=Decimal("50.00"),
            )

        # Illegal jump PREPARED -> SETTLED rejected
        with pytest.raises(InvalidJournalTransitionError):
            journal.mark_settled("ik-bc-r1-s1", post_balance_ngn=Decimal("10050.00"))

        submitting = journal.mark_submitting("ik-bc-r1-s1")
        assert submitting.status == JournalStatus.SUBMITTING

        # Crash/timeout during submit -> UNKNOWN (also logs reconciliation + enqueues outbox alert)
        unknown = journal.mark_unknown("ik-bc-r1-s1", reason="socket_drop")
        assert unknown.status == JournalStatus.UNKNOWN
        assert outbox.count_pending() == 1

        rec_rows = db.connection.execute("SELECT * FROM reconciliation_log").fetchall()
        assert len(rec_rows) == 1
        assert rec_rows[0]["resolved"] == 0

        # Retry with same key AND with new key on same round/step are both blocked
        with pytest.raises(UnknownWagerRetryError):
            journal.prepare(
                idempotency_key="ik-bc-r1-s1",
                ladder_id="L-1",
                provider="bcgame",
                game="crash",
                round_id="R1",
                step=1,
                stake_ngn=Decimal("50.00"),
            )
        with pytest.raises(UnknownWagerRetryError):
            journal.prepare(
                idempotency_key="ik-bc-r1-s1-retry",
                ladder_id="L-1",
                provider="bcgame",
                game="crash",
                round_id="R1",
                step=1,
                stake_ngn=Decimal("50.00"),
            )

        # Reconciliation resolves UNKNOWN -> SETTLED and enqueues bet_settled
        settled = journal.mark_settled("ik-bc-r1-s1", post_balance_ngn=Decimal("9950.00"))
        assert settled.status == JournalStatus.SETTLED
        assert settled.post_balance_ngn == Decimal("9950.00")
        assert outbox.count_pending() == 2

        # Terminal status rejects further transitions
        with pytest.raises(InvalidJournalTransitionError):
            journal.mark_unknown("ik-bc-r1-s1")


def test_boot_reconciliation_scanner_detects_open_ladders_and_unresolved_rows(tmp_path):
    with SqliteDatabase(tmp_path / "boot.db") as db:
        journal = BetJournalRepository(db)

        # Closed ladder with settled bet -> clean
        db.upsert_ladder(
            ladder_id="L-CLOSED",
            provider="ilotbet",
            game="best_aviator",
            current_step=1,
            total_staked_ngn=Decimal("50.00"),
            status="CLOSED",
        )
        journal.prepare(
            idempotency_key="ik-closed",
            ladder_id="L-CLOSED",
            provider="ilotbet",
            game="best_aviator",
            round_id="R9",
            step=1,
            stake_ngn=Decimal("50.00"),
        )
        journal.mark_submitting("ik-closed")
        journal.mark_accepted("ik-closed")
        journal.mark_settled("ik-closed", post_balance_ngn=Decimal("10050.00"))

        # Open ladder on football + SUBMITTING entry on bcgame -> both locked
        db.upsert_ladder(
            ladder_id="L-FOOT",
            provider="football",
            game="super_hero",
            current_step=2,
            total_staked_ngn=Decimal("200.00"),
            status="OPEN",
        )
        db.upsert_ladder(
            ladder_id="L-BC",
            provider="bcgame",
            game="crash",
            current_step=1,
            total_staked_ngn=Decimal("50.00"),
            status="CLOSED",
        )
        journal.prepare(
            idempotency_key="ik-bc-sub",
            ladder_id="L-BC",
            provider="bcgame",
            game="crash",
            round_id="R2",
            step=1,
            stake_ngn=Decimal("50.00"),
        )
        journal.mark_submitting("ik-bc-sub")

        report = journal.find_unresolved_for_boot_reconciliation()
        assert report.has_unresolved is True
        assert report.providers_to_lock == ("bcgame", "football")
        assert len(report.open_ladders) == 1
        assert report.open_ladders[0]["ladder_id"] == "L-FOOT"
        assert len(report.unresolved_entries) == 1
        assert report.unresolved_entries[0].idempotency_key == "ik-bc-sub"


def test_outbox_queueing_exponential_backoff_and_idempotency(tmp_path):
    t0 = datetime(2026, 12, 28, 12, 0, 0, tzinfo=timezone.utc)
    with SqliteDatabase(tmp_path / "outbox.db") as db:
        outbox = OutboxRepository(db)

        e1 = outbox.enqueue_event("round", {"round_id": "R1"}, event_id="evt-1", now=t0)
        e1_dup = outbox.enqueue_event("round", {"round_id": "R1"}, event_id="evt-1", now=t0)
        e2 = outbox.enqueue_event("round", {"round_id": "R2"}, event_id="evt-2", now=t0)
        e3 = outbox.enqueue_event("round", {"round_id": "R3"}, event_id="evt-3", now=t0)
        assert e1 == e1_dup == "evt-1"
        assert outbox.count_pending() == 3

        # Batch limit respected
        batch = outbox.claim_unsynced_batch(limit=2, now=t0)
        assert [e.event_id for e in batch] == [e1, e2]

        # Simulated cPanel outage: first failure backs off 5s, second failure backs off 10s
        assert outbox.record_failure([e1, e2], backoff_sec=5, now=t0) == 2
        assert [e.event_id for e in outbox.claim_unsynced_batch(limit=10, now=t0 + timedelta(seconds=4))] == [e3]
        assert [e.event_id for e in outbox.claim_unsynced_batch(limit=10, now=t0 + timedelta(seconds=5))] == [e1, e2, e3]

        assert outbox.record_failure([e1], backoff_sec=5, now=t0 + timedelta(seconds=5)) == 1
        retry_row = db.connection.execute(
            "SELECT attempts, next_retry_at FROM outbox_events WHERE event_id = ?",
            (e1,),
        ).fetchone()
        assert retry_row["attempts"] == 2
        assert datetime.fromisoformat(retry_row["next_retry_at"]) == t0 + timedelta(seconds=15)

        # Duplicate ACK marking is safe & idempotent
        assert outbox.mark_synced([e1, e2, e3]) == 3
        assert outbox.mark_synced([e1, e2]) == 0
        assert outbox.count_pending() == 0
