"""Canonical state, status, and provider-mode enums shared by server and worker."""

from enum import Enum


class TabState(str, Enum):
    """Finite states for a single provider scouting/execution tab."""

    # Normal operational states
    STARTING = "STARTING"
    CONNECTING = "CONNECTING"
    OBSERVING = "OBSERVING"
    TRIGGER_READY = "TRIGGER_READY"
    RISK_VALIDATION = "RISK_VALIDATION"
    BET_PENDING = "BET_PENDING"
    BET_ACCEPTED = "BET_ACCEPTED"
    IN_LADDER = "IN_LADDER"
    SETTLING = "SETTLING"
    RECONCILING = "RECONCILING"

    # Safety halt states
    PAUSED = "PAUSED"
    SLICE_LOCKED = "SLICE_LOCKED"
    FLEET_LOCKED = "FLEET_LOCKED"
    STALE_FEED = "STALE_FEED"
    AUTH_REQUIRED = "AUTH_REQUIRED"
    CONFIG_STALE = "CONFIG_STALE"
    BET_UNKNOWN = "BET_UNKNOWN"
    RECONCILIATION_REQUIRED = "RECONCILIATION_REQUIRED"
    EMERGENCY_STOP = "EMERGENCY_STOP"


NORMAL_TAB_STATES: frozenset[TabState] = frozenset(
    {
        TabState.STARTING,
        TabState.CONNECTING,
        TabState.OBSERVING,
        TabState.TRIGGER_READY,
        TabState.RISK_VALIDATION,
        TabState.BET_PENDING,
        TabState.BET_ACCEPTED,
        TabState.IN_LADDER,
        TabState.SETTLING,
        TabState.RECONCILING,
    }
)

HALT_TAB_STATES: frozenset[TabState] = frozenset(
    {
        TabState.PAUSED,
        TabState.SLICE_LOCKED,
        TabState.FLEET_LOCKED,
        TabState.STALE_FEED,
        TabState.AUTH_REQUIRED,
        TabState.CONFIG_STALE,
        TabState.BET_UNKNOWN,
        TabState.RECONCILIATION_REQUIRED,
        TabState.EMERGENCY_STOP,
    }
)


class TriggerStatus(str, Enum):
    """Lifecycle status of a round-bound entry trigger."""

    TRIGGER_READY = "TRIGGER_READY"
    TRIGGER_CONSUMED = "TRIGGER_CONSUMED"
    TRIGGER_EXPIRED = "TRIGGER_EXPIRED"
    TRIGGER_CANCELLED = "TRIGGER_CANCELLED"


class JournalStatus(str, Enum):
    """Lifecycle status of an idempotent in_flight_bet_journal row."""

    PREPARED = "PREPARED"
    SUBMITTING = "SUBMITTING"
    ACCEPTED = "ACCEPTED"
    REJECTED = "REJECTED"
    UNKNOWN = "UNKNOWN"
    SETTLED = "SETTLED"
    RECONCILIATION_REQUIRED = "RECONCILIATION_REQUIRED"


UNRESOLVED_JOURNAL_STATUSES: frozenset[JournalStatus] = frozenset(
    {
        JournalStatus.SUBMITTING,
        JournalStatus.UNKNOWN,
        JournalStatus.RECONCILIATION_REQUIRED,
    }
)


class ProviderMode(str, Enum):
    """Execution mode per provider account (default: OBSERVE_ONLY)."""

    OBSERVE_ONLY = "OBSERVE_ONLY"
    PAPER = "PAPER"
    LIVE = "LIVE"
