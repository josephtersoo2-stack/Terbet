from typing import Annotated, Any, Literal, Optional, Union

from pydantic import BaseModel, Field


# --- 1. GOAL PLANNER ("Make ₦10,000 in 3 days") ---
class PlannedGameSplit(BaseModel):
    provider_id: str
    game_id: str
    strategy_id: str
    allocated_amount_ngn: float = Field(gt=0)
    rationale: str


class TargetPlanProposal(BaseModel):
    total_target_ngn: float = Field(gt=0)
    days: int = Field(ge=1, le=31)
    daily_target_ngn: float = Field(gt=0)
    recommended_daily_stop_loss_ngn: float = Field(gt=0)
    splits: list[PlannedGameSplit]
    summary_message: str


class GoalPlanRequest(BaseModel):
    prompt: str = Field(min_length=3, max_length=1500)
    wallet_balances: dict[str, float] = Field(default_factory=dict)
    auto_apply: bool = False
    autonomy_mode: Literal["COPILOT", "SUPERVISED", "FULL_AUTOPILOT"] = "COPILOT"


# --- 2. MID-GAME DECISION AGENT ---
class TabScoutState(BaseModel):
    tab_id: str
    provider_id: str
    game_id: str
    is_active_staking: bool
    is_running: bool
    has_in_flight_bet: bool
    current_step: int = Field(ge=1)
    max_steps: int = Field(ge=1)
    rounds_since_last_switch: int = Field(ge=0)
    live_balance_ngn: float
    split_remaining_ngn: float
    assigned_strategy_id: str
    recent_multipliers: list[float]  # Last 20-50 rounds
    cold_1x_count_last_10: int = Field(ge=0)
    trigger_proximity_score: float = Field(ge=0.0, le=1.0)


class WorldStateSnapshot(BaseModel):
    autonomy_mode: Literal["COPILOT", "SUPERVISED", "FULL_AUTOPILOT"]
    daily_target_ngn: float
    daily_current_pnl_ngn: float
    global_daily_stop_loss_ngn: float
    martingale_switch_policy: Literal["FINISH_RECOVERY", "PARK_STEP", "CUT_LOSS"] = (
        "FINISH_RECOVERY"
    )
    open_tabs: list[TabScoutState]
    available_strategy_ids: list[str]
    user_steering_note: Optional[str] = None


class SwitchTabAction(BaseModel):
    command: Literal["SWITCH_TAB"] = "SWITCH_TAB"
    from_tab_id: str
    to_tab_id: str
    reason: str


class AssignStrategyAction(BaseModel):
    command: Literal["ASSIGN_STRATEGY"] = "ASSIGN_STRATEGY"
    tab_id: str
    strategy_id: str
    reason: str


class AdjustParamsAction(BaseModel):
    command: Literal["ADJUST_PARAMS"] = "ADJUST_PARAMS"
    tab_id: str
    target_odds: Optional[float] = Field(default=None, ge=1.05, le=10.0)
    wait_below_rounds: Optional[int] = Field(default=None, ge=0, le=10)
    loss_cooldown_rounds: Optional[int] = Field(default=None, ge=0, le=5)
    reason: str


class PauseTabAction(BaseModel):
    command: Literal["PAUSE_TAB"] = "PAUSE_TAB"
    tab_id: str
    cooldown_rounds: int = Field(ge=1, le=20)
    reason: str


class ResumeTabAction(BaseModel):
    command: Literal["RESUME_TAB"] = "RESUME_TAB"
    tab_id: str
    reason: str


class HoldAction(BaseModel):
    command: Literal["HOLD"] = "HOLD"
    reason: str


MidGameAction = Union[
    SwitchTabAction,
    AssignStrategyAction,
    AdjustParamsAction,
    PauseTabAction,
    ResumeTabAction,
    HoldAction,
]

DiscriminatedMidGameAction = Annotated[MidGameAction, Field(discriminator="command")]


class MidGameDecisionEnvelope(BaseModel):
    """Single-root envelope so Gemini, OpenRouter, and TestModel validate discriminated unions cleanly."""

    action: DiscriminatedMidGameAction


# --- 3. VISION NAVIGATOR (URL-less lobbies like Football.com & Popup Rescue) ---
class VisionAction(BaseModel):
    action: Literal["TAP", "SCROLL", "TYPE", "WAIT", "GAME_READY", "ABORT_NEEDS_USER"]
    x_norm: Optional[int] = Field(
        default=None,
        ge=0,
        le=1000,
        description="Normalized X coordinate (0..1000)",
    )
    y_norm: Optional[int] = Field(
        default=None,
        ge=0,
        le=1000,
        description="Normalized Y coordinate (0..1000)",
    )
    scroll_direction: Optional[Literal["UP", "DOWN"]] = None
    text_to_type: Optional[str] = None
    detected_blocker: Optional[
        Literal["NONE", "PROMO_POPUP", "LOGIN_REQUIRED", "CAPTCHA"]
    ] = "NONE"
    selected_game_name: Optional[str] = Field(
        default=None,
        description="Name of the crash game identified and selected from the lobby (e.g. Aviator, Super Hero, JetX, Crash).",
    )
    reason: str


# --- 4. AUTONOMOUS AGENT CHAT & END-TO-END EXECUTION PLAN ---
AutonomousCommandLiteral = Literal[
    "CREATE_TARGET",
    "CONFIGURE_STRATEGY",
    "OPEN_PROVIDER",
    "LAUNCH_GAME_VISION",
    "START_AUTOPILOT",
    "STOP_AUTOPILOT",
    "SWITCH_TAB",
    "ASSIGN_STRATEGY",
    "ADJUST_PARAMS",
    "PAUSE_TAB",
    "RESUME_TAB",
    "UPDATE_ORCHESTRATOR_CONFIG",
    "UPDATE_TAB_STRATEGY_OVERRIDE",
    "UPDATE_ACCOUNT_SLICE",
    "CONTROL_TAB_LIFECYCLE",
    "HOLD",
]


class AutonomousStep(BaseModel):
    """
    Flat, provider-portable executable command emitted by the TerBet Autonomous Agent.
    Avoids nested union schemas so Gemini Flash/Lite, OpenRouter, and TokenRouter models
    consistently return valid executable pipelines.
    """

    command: AutonomousCommandLiteral
    reason: str = ""
    requires_copilot_confirmation: bool = False
    ceiling_violations: list[str] = Field(default_factory=list)

    # Target creation fields (CREATE_TARGET)
    target_amount_ngn: Optional[float] = Field(default=None, gt=0)
    days: Optional[int] = Field(default=None, ge=1, le=31)
    stop_loss_ngn: Optional[float] = Field(default=None, gt=0)
    target_title: Optional[str] = None

    # Provider / game / tab targeting fields (OPEN_PROVIDER, LAUNCH_GAME_VISION, START_AUTOPILOT, SWITCH_TAB, etc.)
    provider_id: Optional[str] = None
    game_id: Optional[str] = None
    target_game: Optional[str] = None
    url: Optional[str] = None
    tab_id: Optional[str] = None
    from_tab_id: Optional[str] = None
    to_tab_id: Optional[str] = None
    execution_mode: Optional[Literal["PAPER", "REAL"]] = None

    # Strategy selection & parameter tuning fields (CONFIGURE_STRATEGY, ASSIGN_STRATEGY, ADJUST_PARAMS, UPDATE_TAB_STRATEGY_OVERRIDE)
    strategy_id: Optional[str] = None
    base_stake_ngn: Optional[float] = Field(default=None, ge=10.0, le=50000.0)
    target_odds: Optional[float] = Field(default=None, ge=1.05, le=10.0)
    auto_cashout_odds: Optional[float] = Field(default=None, ge=1.05, le=10.0)
    wait_below_odds: Optional[float] = Field(default=None, ge=1.05, le=5.0)
    trigger_threshold_odds: Optional[float] = Field(default=None, ge=1.05, le=5.0)
    consecutive_rounds: Optional[int] = Field(default=None, ge=0, le=10)
    trigger_consecutive_rounds: Optional[int] = Field(default=None, ge=0, le=10)
    wait_below_rounds: Optional[int] = Field(default=None, ge=0, le=10)
    loss_cooldown_rounds: Optional[int] = Field(default=None, ge=0, le=5)
    cooldown_rounds: Optional[int] = Field(default=None, ge=0, le=20)
    max_steps: Optional[int] = Field(default=None, ge=1, le=10)
    loss_multiplier: Optional[float] = Field(default=None, ge=1.0, le=3.5)
    take_profit_ngn: Optional[float] = Field(default=None, gt=0)
    cold_pause_enabled: Optional[bool] = None
    cold_pause_after_step: Optional[int] = Field(default=None, ge=1, le=10)
    assign_to_active_tab: Optional[bool] = True

    # Orchestrator, slice & lifecycle fields (UPDATE_ORCHESTRATOR_CONFIG, UPDATE_ACCOUNT_SLICE, CONTROL_TAB_LIFECYCLE)
    arbitration_mode: Optional[
        Literal["PARALLEL_PER_WALLET", "HYBRID_STEP_HANDOVER", "STRICT_SINGLE_MUTEX"]
    ] = None
    fleet_daily_target_ngn: Optional[float] = Field(default=None, gt=0)
    fleet_daily_stop_loss_ngn: Optional[float] = Field(default=None, gt=0)
    max_concurrent_active_tabs: Optional[int] = Field(default=None, ge=1, le=6)
    max_concurrent_deep_ladders: Optional[int] = Field(default=None, ge=1, le=6)
    daily_profit_slice_target_ngn: Optional[float] = Field(default=None, gt=0)
    account_daily_stop_loss_ngn: Optional[float] = Field(default=None, gt=0)
    unlock_slice: Optional[bool] = None
    lifecycle_action: Optional[
        Literal["PAUSE", "RESUME", "RESET_STEP", "PARK_COOLOFF", "FORCE_LOCK"]
    ] = None


class AgentChatRequest(BaseModel):
    message: str = Field(min_length=1, max_length=1500)
    tab_id: Optional[str] = Field(default=None, max_length=64)
    autonomy_mode: Literal["COPILOT", "SUPERVISED", "FULL_AUTOPILOT"] = "COPILOT"
    client_strategies: list[dict[str, Any]] = Field(default_factory=list)
    client_tabs: list[dict[str, Any]] = Field(default_factory=list)
    client_targets: list[dict[str, Any]] = Field(default_factory=list)
    available_providers: list[dict[str, Any]] = Field(default_factory=list)
    wallet_balances: dict[str, float] = Field(default_factory=dict)
    client_orchestrator_config: dict[str, Any] = Field(default_factory=dict)


class AgentChatResponse(BaseModel):
    reply: str
    steering_note: Optional[str] = None
    suggested_action: Optional[DiscriminatedMidGameAction] = None
    execution_plan: list[AutonomousStep] = Field(default_factory=list)
    requires_copilot_confirmation: bool = False
    ceiling_violations: list[str] = Field(default_factory=list)
