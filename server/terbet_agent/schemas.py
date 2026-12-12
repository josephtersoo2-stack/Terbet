from typing import Annotated, Literal, Optional, Union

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
    reason: str


# --- 4. NATURAL-LANGUAGE AGENT CHAT STEERING ---
class AgentChatRequest(BaseModel):
    message: str = Field(min_length=1, max_length=1500)
    tab_id: Optional[str] = Field(default=None, max_length=64)
    autonomy_mode: Literal["COPILOT", "SUPERVISED", "FULL_AUTOPILOT"] = "COPILOT"


class AgentChatResponse(BaseModel):
    reply: str
    steering_note: Optional[str] = None
    suggested_action: Optional[DiscriminatedMidGameAction] = None
