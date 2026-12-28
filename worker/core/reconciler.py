"""Startup and post-disconnect reconciliation gate backed by SQLite WAL."""

from __future__ import annotations

from dataclasses import dataclass
from typing import Any

from terbet_risk_core import TabState
from worker.persistence.bet_journal import BetJournalRepository, BootReconciliationReport
from worker.persistence.outbox import OutboxRepository
from worker.persistence.sqlite_db import SqliteDatabase

EMERGENCY_STOP_KV_KEY = "emergency_stop"
CONFIG_VERSION_KV_KEY = "config_version"


@dataclass(frozen=True)
class BootGateState:
    """Result of running the startup reconciliation gate."""

    emergency_stopped: bool
    locked_providers: tuple[str, ...]
    report: BootReconciliationReport
    last_config_version: int | None

    @property
    def has_blockers(self) -> bool:
        return self.emergency_stopped or bool(self.locked_providers)


class ReconciliationGate:
    """Locks providers with unresolved wagers/ladders and enforces persisted emergency stop."""

    def __init__(
        self,
        *,
        db: SqliteDatabase,
        journal: BetJournalRepository | None = None,
        outbox: OutboxRepository | None = None,
    ) -> None:
        self.db = db
        self.outbox = outbox or OutboxRepository(db)
        self.journal = journal or BetJournalRepository(db, outbox=self.outbox)

    def is_emergency_stopped(self) -> bool:
        return bool(self.db.get_kv(EMERGENCY_STOP_KV_KEY, False))

    def set_emergency_stop(self, active: bool, *, reason: str = "") -> None:
        with self.db.transaction() as conn:
            self.db.set_kv(EMERGENCY_STOP_KV_KEY, bool(active), conn=conn)
            self.outbox.enqueue_event(
                "state_change",
                {
                    "state": TabState.EMERGENCY_STOP.value if active else TabState.PAUSED.value,
                    "emergency_stop": bool(active),
                    "reason": reason or ("emergency_stop_set" if active else "emergency_stop_cleared"),
                },
                conn=conn,
            )

    def run_boot_gate(self) -> BootGateState:
        """Scan SQLite WAL before opening any betting loop.

        Any open ladder or PREPARED/SUBMITTING/UNKNOWN entry locks its provider
        in RECONCILIATION_REQUIRED and queues a durable reconciliation_alert.
        """
        report = self.journal.find_unresolved_for_boot_reconciliation()
        estop = self.is_emergency_stopped()
        last_cfg_ver = self.db.get_kv(CONFIG_VERSION_KV_KEY, None)

        if report.has_unresolved:
            with self.db.transaction() as conn:
                for provider in report.providers_to_lock:
                    matching_entries = [e for e in report.unresolved_entries if e.provider == provider]
                    matching_ladders = [l for l in report.open_ladders if str(l["provider"]) == provider]
                    entry_keys = [e.idempotency_key for e in matching_entries]
                    ladder_ids = [str(l["ladder_id"]) for l in matching_ladders]
                    reason = (
                        f"boot_reconciliation_required:entries={entry_keys},ladders={ladder_ids}"
                    )
                    self.db.log_reconciliation(
                        provider=provider,
                        reason=reason,
                        resolved=False,
                        conn=conn,
                    )
                    self.outbox.enqueue_event(
                        "reconciliation_alert",
                        {
                            "provider": provider,
                            "state": TabState.RECONCILIATION_REQUIRED.value,
                            "reason": reason,
                            "unresolved_entry_keys": entry_keys,
                            "open_ladder_ids": ladder_ids,
                        },
                        conn=conn,
                    )

        return BootGateState(
            emergency_stopped=estop,
            locked_providers=report.providers_to_lock,
            report=report,
            last_config_version=int(last_cfg_ver) if last_cfg_ver is not None else None,
        )

    def save_config_version(self, version: int) -> None:
        self.db.set_kv(CONFIG_VERSION_KV_KEY, int(version))

    def has_unresolved_for_provider(self, provider: str) -> bool:
        report = self.journal.find_unresolved_for_boot_reconciliation()
        return provider in report.providers_to_lock

    def unresolved_providers(self) -> tuple[str, ...]:
        return self.journal.find_unresolved_for_boot_reconciliation().providers_to_lock

    def build_resume_blockers(self, provider: str) -> dict[str, Any]:
        return {
            "emergency_stopped": self.is_emergency_stopped(),
            "has_unresolved_reconciliation": self.has_unresolved_for_provider(provider),
            "has_bet_unknown": any(
                e.provider == provider and e.status.value == "UNKNOWN"
                for e in self.journal.find_unresolved_for_boot_reconciliation().unresolved_entries
            ),
        }
