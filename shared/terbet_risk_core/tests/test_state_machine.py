import pytest

from terbet_risk_core import (
    ResumeContext,
    StateTransitionError,
    TabState,
    TabStateMachine,
    validate_resume,
    validate_transition,
)


def test_normal_lifecycle_happy_path():
    fsm = TabStateMachine(TabState.STARTING)
    for target in (
        TabState.CONNECTING,
        TabState.OBSERVING,
        TabState.TRIGGER_READY,
        TabState.RISK_VALIDATION,
        TabState.BET_PENDING,
        TabState.BET_ACCEPTED,
        TabState.IN_LADDER,
        TabState.SETTLING,
        TabState.RECONCILING,
    ):
        fsm.transition(target)

    fsm.transition(TabState.OBSERVING, ResumeContext(reconciliation_succeeded=True))
    assert fsm.state == TabState.OBSERVING
    assert len(fsm.history) == 10


def test_illegal_jumps_and_bet_unknown_guards():
    with pytest.raises(StateTransitionError):
        validate_transition(TabState.STARTING, TabState.BET_PENDING)

    with pytest.raises(StateTransitionError):
        validate_transition(TabState.OBSERVING, TabState.IN_LADDER)

    # BET_UNKNOWN and RECONCILIATION_REQUIRED cannot return directly to active states
    for halt in (TabState.BET_UNKNOWN, TabState.RECONCILIATION_REQUIRED):
        for forbidden in (TabState.OBSERVING, TabState.BET_PENDING, TabState.TRIGGER_READY):
            with pytest.raises(StateTransitionError):
                validate_transition(halt, forbidden)
        with pytest.raises(StateTransitionError):
            validate_resume(halt, ResumeContext(reconciliation_succeeded=True))

    # Must pass through RECONCILING with reconciliation_succeeded=True
    fsm = TabStateMachine(TabState.BET_UNKNOWN)
    fsm.transition(TabState.RECONCILING)
    with pytest.raises(StateTransitionError):
        fsm.transition(TabState.OBSERVING, ResumeContext(reconciliation_succeeded=False))
    with pytest.raises(StateTransitionError):
        fsm.transition(
            TabState.OBSERVING,
            ResumeContext(reconciliation_succeeded=True, has_bet_unknown=True),
        )
    fsm.transition(TabState.OBSERVING, ResumeContext(reconciliation_succeeded=True))
    assert fsm.state == TabState.OBSERVING


@pytest.mark.parametrize(
    "ctx",
    [
        ResumeContext(emergency_stopped=True),
        ResumeContext(has_bet_unknown=True),
        ResumeContext(has_unresolved_reconciliation=True),
        ResumeContext(financial_lock_active=True),
        ResumeContext(auth_ok=False),
        ResumeContext(config_verified=False),
        ResumeContext(require_manual_resume=True, manual_resume_approved=False),
    ],
)
def test_resume_blocked_by_unresolved_safety_conditions(ctx: ResumeContext):
    with pytest.raises(StateTransitionError):
        validate_resume(TabState.PAUSED, ctx)


def test_emergency_stop_reachable_and_guarded_on_exit():
    for state in TabState:
        if state == TabState.EMERGENCY_STOP:
            continue
        assert validate_transition(state, TabState.EMERGENCY_STOP) == TabState.EMERGENCY_STOP

    with pytest.raises(StateTransitionError):
        validate_transition(TabState.EMERGENCY_STOP, TabState.OBSERVING, ResumeContext())

    assert (
        validate_transition(
            TabState.EMERGENCY_STOP,
            TabState.OBSERVING,
            ResumeContext(manual_resume_approved=True),
        )
        == TabState.OBSERVING
    )
