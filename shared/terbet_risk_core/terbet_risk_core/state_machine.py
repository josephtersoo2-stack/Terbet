"""Enforced finite state machine and resume guards for TerBet tabs."""

from __future__ import annotations

from dataclasses import dataclass

from terbet_risk_core.config import RiskCoreError
from terbet_risk_core.states import TabState


class StateTransitionError(RiskCoreError):
    """Raised on any illegal state jump or blocked RESUME attempt."""


@dataclass(frozen=True)
class ResumeContext:
    """Safety preconditions evaluated before leaving halt/reconciliation states."""

    has_unresolved_reconciliation: bool = False
    has_bet_unknown: bool = False
    financial_lock_active: bool = False
    auth_ok: bool = True
    config_verified: bool = True
    emergency_stopped: bool = False
    reconciliation_succeeded: bool = False
    manual_resume_approved: bool = False
    require_manual_resume: bool = False


ALLOWED_TRANSITIONS: dict[TabState, frozenset[TabState]] = {
    TabState.STARTING: frozenset(
        {
            TabState.CONNECTING,
            TabState.PAUSED,
            TabState.CONFIG_STALE,
            TabState.AUTH_REQUIRED,
            TabState.RECONCILIATION_REQUIRED,
            TabState.EMERGENCY_STOP,
        }
    ),
    TabState.CONNECTING: frozenset(
        {
            TabState.OBSERVING,
            TabState.STALE_FEED,
            TabState.AUTH_REQUIRED,
            TabState.CONFIG_STALE,
            TabState.PAUSED,
            TabState.RECONCILIATION_REQUIRED,
            TabState.EMERGENCY_STOP,
        }
    ),
    TabState.OBSERVING: frozenset(
        {
            TabState.TRIGGER_READY,
            TabState.PAUSED,
            TabState.SLICE_LOCKED,
            TabState.FLEET_LOCKED,
            TabState.STALE_FEED,
            TabState.AUTH_REQUIRED,
            TabState.CONFIG_STALE,
            TabState.RECONCILIATION_REQUIRED,
            TabState.EMERGENCY_STOP,
        }
    ),
    TabState.TRIGGER_READY: frozenset(
        {
            TabState.RISK_VALIDATION,
            TabState.OBSERVING,
            TabState.PAUSED,
            TabState.SLICE_LOCKED,
            TabState.FLEET_LOCKED,
            TabState.STALE_FEED,
            TabState.AUTH_REQUIRED,
            TabState.CONFIG_STALE,
            TabState.EMERGENCY_STOP,
        }
    ),
    TabState.RISK_VALIDATION: frozenset(
        {
            TabState.BET_PENDING,
            TabState.OBSERVING,
            TabState.PAUSED,
            TabState.SLICE_LOCKED,
            TabState.FLEET_LOCKED,
            TabState.STALE_FEED,
            TabState.AUTH_REQUIRED,
            TabState.CONFIG_STALE,
            TabState.RECONCILIATION_REQUIRED,
            TabState.EMERGENCY_STOP,
        }
    ),
    TabState.BET_PENDING: frozenset(
        {
            TabState.BET_ACCEPTED,
            TabState.OBSERVING,
            TabState.BET_UNKNOWN,
            TabState.RECONCILIATION_REQUIRED,
            TabState.STALE_FEED,
            TabState.AUTH_REQUIRED,
            TabState.EMERGENCY_STOP,
        }
    ),
    TabState.BET_ACCEPTED: frozenset(
        {
            TabState.IN_LADDER,
            TabState.SETTLING,
            TabState.BET_UNKNOWN,
            TabState.RECONCILIATION_REQUIRED,
            TabState.EMERGENCY_STOP,
        }
    ),
    TabState.IN_LADDER: frozenset(
        {
            TabState.SETTLING,
            TabState.RISK_VALIDATION,
            TabState.BET_UNKNOWN,
            TabState.RECONCILIATION_REQUIRED,
            TabState.STALE_FEED,
            TabState.PAUSED,
            TabState.EMERGENCY_STOP,
        }
    ),
    TabState.SETTLING: frozenset(
        {
            TabState.RECONCILING,
            TabState.IN_LADDER,
            TabState.OBSERVING,
            TabState.SLICE_LOCKED,
            TabState.FLEET_LOCKED,
            TabState.BET_UNKNOWN,
            TabState.RECONCILIATION_REQUIRED,
            TabState.EMERGENCY_STOP,
        }
    ),
    TabState.RECONCILING: frozenset(
        {
            TabState.OBSERVING,
            TabState.IN_LADDER,
            TabState.PAUSED,
            TabState.SLICE_LOCKED,
            TabState.FLEET_LOCKED,
            TabState.AUTH_REQUIRED,
            TabState.CONFIG_STALE,
            TabState.RECONCILIATION_REQUIRED,
            TabState.EMERGENCY_STOP,
        }
    ),
    TabState.PAUSED: frozenset(
        {
            TabState.OBSERVING,
            TabState.RECONCILING,
            TabState.SLICE_LOCKED,
            TabState.FLEET_LOCKED,
            TabState.AUTH_REQUIRED,
            TabState.CONFIG_STALE,
            TabState.RECONCILIATION_REQUIRED,
            TabState.EMERGENCY_STOP,
        }
    ),
    TabState.SLICE_LOCKED: frozenset(
        {
            TabState.OBSERVING,
            TabState.FLEET_LOCKED,
            TabState.PAUSED,
            TabState.EMERGENCY_STOP,
        }
    ),
    TabState.FLEET_LOCKED: frozenset(
        {
            TabState.OBSERVING,
            TabState.PAUSED,
            TabState.EMERGENCY_STOP,
        }
    ),
    TabState.STALE_FEED: frozenset(
        {
            TabState.CONNECTING,
            TabState.OBSERVING,
            TabState.PAUSED,
            TabState.AUTH_REQUIRED,
            TabState.RECONCILIATION_REQUIRED,
            TabState.EMERGENCY_STOP,
        }
    ),
    TabState.AUTH_REQUIRED: frozenset(
        {
            TabState.CONNECTING,
            TabState.OBSERVING,
            TabState.PAUSED,
            TabState.RECONCILIATION_REQUIRED,
            TabState.EMERGENCY_STOP,
        }
    ),
    TabState.CONFIG_STALE: frozenset(
        {
            TabState.CONNECTING,
            TabState.OBSERVING,
            TabState.PAUSED,
            TabState.RECONCILIATION_REQUIRED,
            TabState.EMERGENCY_STOP,
        }
    ),
    TabState.BET_UNKNOWN: frozenset(
        {
            TabState.RECONCILING,
            TabState.RECONCILIATION_REQUIRED,
            TabState.EMERGENCY_STOP,
        }
    ),
    TabState.RECONCILIATION_REQUIRED: frozenset(
        {
            TabState.RECONCILING,
            TabState.EMERGENCY_STOP,
        }
    ),
    TabState.EMERGENCY_STOP: frozenset(
        {
            TabState.RECONCILING,
            TabState.PAUSED,
            TabState.OBSERVING,
        }
    ),
}

_ACTIVE_ENTRY_TARGETS: frozenset[TabState] = frozenset(
    {
        TabState.OBSERVING,
        TabState.TRIGGER_READY,
        TabState.RISK_VALIDATION,
        TabState.BET_PENDING,
        TabState.BET_ACCEPTED,
        TabState.IN_LADDER,
    }
)


def _check_resume_blockers(context: ResumeContext, *, from_state: TabState) -> None:
    if context.emergency_stopped:
        raise StateTransitionError(f"Cannot resume from {from_state.value}: EMERGENCY_STOP is active")
    if context.has_bet_unknown:
        raise StateTransitionError(f"Cannot resume from {from_state.value}: unresolved BET_UNKNOWN wager")
    if context.has_unresolved_reconciliation:
        raise StateTransitionError(
            f"Cannot resume from {from_state.value}: unresolved reconciliation remains active"
        )
    if context.financial_lock_active:
        raise StateTransitionError(f"Cannot resume from {from_state.value}: financial lock is active")
    if not context.auth_ok:
        raise StateTransitionError(f"Cannot resume from {from_state.value}: AUTH_REQUIRED session invalid")
    if not context.config_verified:
        raise StateTransitionError(f"Cannot resume from {from_state.value}: CONFIG_STALE unverified config")
    if context.require_manual_resume and not context.manual_resume_approved:
        raise StateTransitionError(f"Cannot resume from {from_state.value}: manual resume approval required")


def validate_transition(
    current: TabState,
    target: TabState,
    context: ResumeContext | None = None,
) -> TabState:
    """Validate a transition from current to target, raising StateTransitionError if illegal."""
    allowed = ALLOWED_TRANSITIONS.get(current, frozenset())
    if target not in allowed:
        raise StateTransitionError(f"Illegal state transition: {current.value} -> {target.value}")

    ctx = context or ResumeContext()

    if current == TabState.RECONCILING and target in {TabState.OBSERVING, TabState.IN_LADDER}:
        if not ctx.reconciliation_succeeded:
            raise StateTransitionError(
                f"Cannot leave RECONCILING to {target.value} until reconciliation succeeds"
            )
        if ctx.has_bet_unknown or ctx.has_unresolved_reconciliation:
            raise StateTransitionError(
                f"Cannot leave RECONCILING to {target.value}: unresolved journal items remain"
            )

    if current in {
        TabState.PAUSED,
        TabState.SLICE_LOCKED,
        TabState.FLEET_LOCKED,
        TabState.STALE_FEED,
        TabState.AUTH_REQUIRED,
        TabState.CONFIG_STALE,
        TabState.EMERGENCY_STOP,
    } and target in _ACTIVE_ENTRY_TARGETS:
        _check_resume_blockers(ctx, from_state=current)
        if current == TabState.EMERGENCY_STOP and not ctx.manual_resume_approved:
            raise StateTransitionError(
                "Cannot leave EMERGENCY_STOP to active state without manual_resume_approved=True"
            )

    return target


def validate_resume(current: TabState, context: ResumeContext) -> TabState:
    """Validate an explicit RESUME command targeting OBSERVING."""
    if current in {TabState.BET_UNKNOWN, TabState.RECONCILIATION_REQUIRED}:
        raise StateTransitionError(
            f"Cannot RESUME directly from {current.value}: reconcile first"
        )
    _check_resume_blockers(context, from_state=current)
    return validate_transition(current, TabState.OBSERVING, context=context)


class TabStateMachine:
    """Stateful wrapper around validate_transition with transition history."""

    def __init__(self, initial_state: TabState = TabState.STARTING) -> None:
        self._state = initial_state
        self._history: list[tuple[TabState, TabState]] = []

    @property
    def state(self) -> TabState:
        return self._state

    @property
    def history(self) -> tuple[tuple[TabState, TabState], ...]:
        return tuple(self._history)

    def transition(self, target: TabState, context: ResumeContext | None = None) -> TabState:
        next_state = validate_transition(self._state, target, context=context)
        self._history.append((self._state, next_state))
        self._state = next_state
        return next_state

    def resume(self, context: ResumeContext) -> TabState:
        next_state = validate_resume(self._state, context=context)
        self._history.append((self._state, next_state))
        self._state = next_state
        return next_state
