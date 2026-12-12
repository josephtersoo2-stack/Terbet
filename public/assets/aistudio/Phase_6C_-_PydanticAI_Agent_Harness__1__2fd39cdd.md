# Phase 6C Implementation Plan: Autonomous Backend AI Agent Harness (`pydantic-ai`, Gemini & OpenRouter) (TerBet)

> **AGENT EXECUTION HEADER (READ FIRST — MANDATORY):**
> * **Strict Scope Boundary:** In this sub-phase, you are **ONLY** permitted to create and edit files inside `server/terbet_agent/`, `server/api/`, `server/terbet_backend/`, `server/requirements.txt`, `server/.env.example`, and `docs/openapi.json`. **DO NOT** modify `app/` (Android — reserved for Phase 6D) or `web/` (React).
> * **Prerequisite:** Phase 6A (`api.tersoo.name.ng`) and Phase 6B (`admin.tersoo.name.ng` + Ably real-time relay) are deployed and verified.
> * **Locked AI Providers:** Strictly **Direct Gemini API** (`google:...`) and **OpenRouter** (`openrouter:...`) via `pydantic-ai-slim[google,openrouter]`. Do **not** add OpenAI, Anthropic, or LangChain SDKs.
> * **cPanel WSGI Constraint:** Django runs synchronously on Phusion Passenger (Python `3.12.15`). Every async `pydantic-ai` agent call MUST be invoked cleanly via `asgiref.sync.async_to_sync` with `max_retries=1` and strict HTTP timeouts so WSGI workers never stall.
> * **Hard STOP Gate:** Complete all tasks in Section 8, pass every verification command in Section 9 (including `pytest -v` and `run_agent_eval`), re-export `docs/openapi.json`, and **STOP** to report results before starting Phase 6D.

---

## 1. Phase 6C Architecture & Two-Tier Cost Router

```text
+----------------------------------------------------------------------------------------------------------+
|                              ANDROID CLIENT (Event-Driven Triggers Only)                                 |
|   1. Goal Prompt ("Make ₦10,000 in 3 days")         --> POST /terbet-api/v1/agent/plan/                  |
|   2. Mid-Game World-State JSON (every N rounds)     --> POST /terbet-api/v1/agent/decide/                |
|   3. Compressed JPEG Screenshot (URL-less lobby)    --> POST /terbet-api/v1/agent/vision/                |
|   4. Live Chat Steering ("Be conservative today")   --> POST /terbet-api/v1/agent/chat/                  |
+----------------------------------------------------|-----------------------------------------------------+
                                                     v
+----------------------------------------------------------------------------------------------------------+
|                         TERBET AI AGENT HARNESS (server/terbet_agent/)                                   |
|                                                                                                          |
|  +---------------------------------+     +------------------------------------------------------------+  |
|  | QuotaGuard (Redis + MySQL)      |     | ProviderFactory (pydantic-ai-slim[google,openrouter])      |  |
|  | - Checks subscription entitlement| --> | - Primary: Direct Gemini API (implicit prompt caching)     |  |
|  | - Enforces daily_call_limit &   |     | - Fallback: OpenRouter (openrouter_cache_instructions=True) |  |
|  |   daily_usd_cap_per_user        |     | - ModelFallback + RetryOnModelErrors(max_retries=1)        |  |
|  +---------------------------------+     +----------------------------|-------------------------------+  |
|                                                                       v                                  |
|  +---------------------------------+     +------------------------------------------------------------+  |
|  | EpisodicMemory & Hysteresis     | <-> | Typed Agents (Strict Pydantic v2 Output Schemas)           |  |
|  | - Last 10 decisions + ₦ outcomes|     | 1. GoalPlannerAgent      -> TargetPlanProposal             |  |
|  | - Prevents tab flip-flopping    |     | 2. MidGameDecisionAgent  -> Switch/Swap/Tune/Pause/Hold    |  |
|  +---------------------------------+     | 3. VisionNavigatorAgent  -> TAP(x,y)/SCROLL/TYPE/ABORT     |  |
|                                          +----------------------------|-------------------------------+  |
|                                                                       v                                  |
|  +----------------------------------------------------------------------------------------------------+  |
|  | Deterministic HardRiskValidator (risk_policy.py) — NON-BYPASSABLE                                  |  |
|  | - Blocks tab switch if has_in_flight_bet == True or current_step > 1 (unless policy allows)        |  |
|  | - Enforces min dwell rounds (anti-flip-flop), stake ceilings, max_steps, & global daily stop-loss  |  |
|  | - Logs exact tokens + USD cost to AiDecisionLog & publishes decision to Ably user:<id>:events      |  |
|  +----------------------------------------------------------------------------------------------------+  |
+----------------------------------------------------------------------------------------------------------+
```

---

## 2. Dependencies & Environment Variables

### 2.1 Add to `server/requirements.txt`
```text
pydantic-ai-slim[google,openrouter]>=0.1.0
pydantic-evals>=0.1.0
```

### 2.2 Add to `server/.env.example` (and Live `~/terbet-api/.env` on cPanel)
```env
# Locked AI Providers (Never committed to Git)
GOOGLE_API_KEY=your_direct_gemini_api_key
OPENROUTER_API_KEY=your_openrouter_api_key
OPENROUTER_APP_URL=https://api.tersoo.name.ng
```

---

## 3. Directory Structure (`server/terbet_agent/`)

```text
server/
└── terbet_agent/
    ├── __init__.py
    ├── schemas.py              # Pydantic v2 input/output contracts (WorldState, Actions, Vision, Planner)
    ├── provider_factory.py     # Direct Gemini + OpenRouter builder with ModelFallback & cost extraction
    ├── risk_policy.py          # Deterministic HardRiskValidator (non-bypassable safety guardrails)
    ├── quota_service.py        # Redis + MySQL per-user daily call & USD spend cap enforcement
    ├── agents.py               # GoalPlannerAgent, MidGameDecisionAgent, VisionNavigatorAgent, ChatAgent
    ├── eval_replay.py          # pydantic-evals offline replay runner over historical CloudBetLedger
    └── tests/
        ├── test_risk_policy.py
        ├── test_quota_guard.py
        └── test_agent_endpoints.py
```

---

## 4. Database Models (`server/api/models.py` & `admin.py`)

Add four models to `server/api/models.py`, create migrations, and register all four in `server/api/admin.py` using `unfold.admin.ModelAdmin`:

```python
class AiPromptConfig(models.Model):
    """Singleton-style live configuration editable in Django Unfold without redeploying."""
    name = models.CharField(max_length=64, unique=True, default="default")
    is_active = models.BooleanField(default=True, db_index=True)

    # Two-Tier Model Routing (format: 'google:<model>' or 'openrouter:<org/model>')
    fast_decision_primary = models.CharField(max_length=128, default="google:gemini-2.5-flash")
    fast_decision_fallback = models.CharField(max_length=128, default="openrouter:google/gemini-2.5-flash")
    vision_navigator_primary = models.CharField(max_length=128, default="google:gemini-2.5-flash")
    vision_navigator_fallback = models.CharField(max_length=128, default="openrouter:google/gemini-2.5-flash")
    planner_primary = models.CharField(max_length=128, default="google:gemini-2.5-pro")
    planner_fallback = models.CharField(max_length=128, default="openrouter:google/gemini-2.5-pro")

    # Editable System Prompts
    planner_system_prompt = models.TextField(default="You are TerBet's risk-first portfolio planner...")
    decision_system_prompt = models.TextField(default="You are TerBet's mid-game strategy orchestrator...")
    vision_system_prompt = models.TextField(default="You are TerBet's visual lobby navigator. Return normalized 0..1000 coordinates...")

    # Global Safety Defaults
    min_dwell_rounds_before_switch = models.PositiveSmallIntegerField(default=10)
    max_wallet_risk_percent = models.PositiveSmallIntegerField(default=30)
    updated_at = models.DateTimeField(auto_now=True)

    def save(self, *args, **kwargs):
        if self.is_active:
            AiPromptConfig.objects.exclude(pk=self.pk).filter(is_active=True).update(is_active=False)
        super().save(*args, **kwargs)


class AiDecisionLog(models.Model):
    """Full audit trail of every AI call, token usage, exact USD cost, and risk-validator outcome."""
    TASK_CHOICES = [
        ("PLAN", "Goal Planner"),
        ("DECIDE", "Mid-Game Decision"),
        ("VISION", "Vision Navigator"),
        ("CHAT", "Agent Chat"),
    ]
    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    user = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.CASCADE, related_name="ai_logs")
    task_type = models.CharField(max_length=16, choices=TASK_CHOICES, db_index=True)
    model_used = models.CharField(max_length=128)
    input_summary_json = models.JSONField(default=dict)
    raw_action_json = models.JSONField(default=dict)
    final_action_json = models.JSONField(default=dict)
    was_blocked_by_risk_policy = models.BooleanField(default=False, db_index=True)
    risk_block_reason = models.CharField(max_length=255, blank=True, default="")
    prompt_tokens = models.PositiveIntegerField(default=0)
    completion_tokens = models.PositiveIntegerField(default=0)
    estimated_cost_usd = models.DecimalField(max_digits=10, decimal_places=6, default=0)
    latency_ms = models.PositiveIntegerField(default=0)
    created_at = models.DateTimeField(auto_now_add=True, db_index=True)


class AiEpisodicMemory(models.Model):
    """Stores the last N agent decisions & their actual Naira outcome to prevent flip-flopping."""
    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    user = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.CASCADE, related_name="ai_memories")
    tab_id = models.CharField(max_length=64, blank=True, default="")
    action_command = models.CharField(max_length=32)
    reason = models.CharField(max_length=255)
    outcome_pnl_ngn = models.DecimalField(max_digits=14, decimal_places=2, null=True, blank=True)
    rounds_elapsed_after = models.PositiveIntegerField(default=0)
    created_at = models.DateTimeField(auto_now_add=True, db_index=True)
```

---

## 5. Typed Schemas, Provider Factory & Hard Risk Validator

### 5.1 `server/terbet_agent/schemas.py`
```python
from typing import Literal, Optional, Union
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
    cold_1x_count_last_10: int
    trigger_proximity_score: float = Field(ge=0.0, le=1.0)


class WorldStateSnapshot(BaseModel):
    autonomy_mode: Literal["COPILOT", "SUPERVISED", "FULL_AUTOPILOT"]
    daily_target_ngn: float
    daily_current_pnl_ngn: float
    global_daily_stop_loss_ngn: float
    martingale_switch_policy: Literal["FINISH_RECOVERY", "PARK_STEP", "CUT_LOSS"] = "FINISH_RECOVERY"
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


# --- 3. VISION NAVIGATOR (URL-less lobbies like Football.com & Popup Rescue) ---
class VisionAction(BaseModel):
    action: Literal["TAP", "SCROLL", "TYPE", "WAIT", "GAME_READY", "ABORT_NEEDS_USER"]
    x_norm: Optional[int] = Field(default=None, ge=0, le=1000, description="Normalized X coordinate (0..1000)")
    y_norm: Optional[int] = Field(default=None, ge=0, le=1000, description="Normalized Y coordinate (0..1000)")
    scroll_direction: Optional[Literal["UP", "DOWN"]] = None
    text_to_type: Optional[str] = None
    detected_blocker: Optional[Literal["NONE", "PROMO_POPUP", "LOGIN_REQUIRED", "CAPTCHA"]] = "NONE"
    reason: str
```

### 5.2 `server/terbet_agent/provider_factory.py`
Implements `build_terbet_model(model_string)` supporting strictly `google:` (Direct Gemini API) and `openrouter:` (with `openrouter_usage={"include": True}` and `openrouter_cache_instructions=True`), wrapped with `RetryOnModelErrors(max_retries=1)` and `ModelFallback(fallback_model)`. Extracts exact `prompt_tokens`, `completion_tokens`, and `estimated_cost_usd` from `RunResult.usage()` and `provider_details`.

### 5.3 `server/terbet_agent/risk_policy.py` (Non-Bypassable Safety Gate)
Every `MidGameAction` returned by `MidGameDecisionAgent` MUST pass through `validate_mid_game_action(snapshot, action, config)`:
1. **No Mid-Bet Switching:** If `action.command == "SWITCH_TAB"` and the source tab has `has_in_flight_bet == True`, reject and downgrade to `HoldAction(reason="RiskPolicy: In-flight bet active.")`.
2. **Martingale Recovery Protection:** If `action.command == "SWITCH_TAB"` and `source_tab.current_step > 1` while `martingale_switch_policy == "FINISH_RECOVERY"`, reject and downgrade to `HoldAction`.
3. **Anti-Flip-Flop Hysteresis:** If `action.command == "SWITCH_TAB"` and `source_tab.rounds_since_last_switch < config.min_dwell_rounds_before_switch` (default `10`), reject unless `source_tab.cold_1x_count_last_10 >= 4`.
4. **Strategy Whitelist:** If `action.command == "ASSIGN_STRATEGY"` and `action.strategy_id` is not in `snapshot.available_strategy_ids`, reject and downgrade to `HoldAction`.
5. **Global Stop-Loss Lock:** If `snapshot.daily_current_pnl_ngn <= -abs(snapshot.global_daily_stop_loss_ngn)`, override any `RESUME_TAB` or `SWITCH_TAB` with `PauseTabAction`.

---

## 6. Agent REST Endpoints (`/terbet-api/v1/agent/`)

| Method & Path | Permission | Behavior |
| :--- | :--- | :--- |
| `POST /terbet-api/v1/agent/plan/` | `IsActiveSubscriber` | Accepts `{"prompt": "Make 10,000 naira in 3 days", "wallet_balances": {...}}`. Loads user's `CloudStrategy` + `CloudBetLedger` stats, calls `GoalPlannerAgent`, validates bankroll safety, and returns `TargetPlanProposal` (auto-creates `CloudTarget` + `CloudTargetSplit` if `auto_apply=true` and mode is `FULL_AUTOPILOT`). |
| `POST /terbet-api/v1/agent/decide/` | `IsActiveSubscriber` | Accepts `WorldStateSnapshot`, attaches user's last 10 `AiEpisodicMemory` entries, calls `MidGameDecisionAgent`, runs `HardRiskValidator`, logs `AiDecisionLog`, publishes summary to Ably `user:<id>:events`, and returns validated `MidGameAction`. |
| `POST /terbet-api/v1/agent/vision/` | `IsActiveSubscriber` | Accepts `multipart/form-data` (compressed JPEG screenshot ≤ 400KB + `target_game` + `provider_id` + `step_index`). Sends image via `BinaryContent` to `VisionNavigatorAgent` and returns normalized `VisionAction`. |
| `POST /terbet-api/v1/agent/chat/` | `IsActiveSubscriber` | Natural-language mid-session steering (e.g., *"Pause Super Hero for 20 minutes"* or *"Why did you switch to Aviator?"*). |
| `GET /terbet-api/v1/agent/quota/` | `IsActiveSubscriber` | Returns today's AI calls used vs. `plan.ai_daily_call_limit` and USD spent vs. `plan.daily_usd_cap_per_user`. |

---

## 7. Offline Replay & Evaluation Harness (`server/terbet_agent/eval_replay.py`)

Implement a Django management command `python manage.py run_agent_eval --limit 50` powered by **`pydantic-evals`**:
* Loads historical crash-multiplier windows from `CloudBetLedger` (or a bundled synthetic fixture dataset when DB is empty).
* Replays `WorldStateSnapshot` cases through `MidGameDecisionAgent` + `HardRiskValidator`.
* Scores and prints: **Schema Validity Rate**, **Risk Policy Violation Attempts**, **Tab Switch Frequency**, and **Average Latency & Token Cost**.

---

## 8. Task-by-Task Execution Order

- [ ] **Task 6C.1:** Add `pydantic-ai-slim[google,openrouter]` and `pydantic-evals` to `server/requirements.txt` and update `server/.env.example`.
- [ ] **Task 6C.2:** Add `AiPromptConfig`, `AiDecisionLog`, and `AiEpisodicMemory` to `server/api/models.py`, register in `admin.py` (with `unfold.admin.ModelAdmin`), and generate migrations.
- [ ] **Task 6C.3:** Implement `server/terbet_agent/schemas.py`, `provider_factory.py`, `quota_service.py`, and `risk_policy.py`.
- [ ] **Task 6C.4:** Implement `server/terbet_agent/agents.py` (wrapped cleanly with `async_to_sync` for cPanel WSGI).
- [ ] **Task 6C.5:** Implement `/terbet-api/v1/agent/` views (`plan`, `decide`, `vision`, `chat`, `quota`) and wire into `server/api/urls.py`.
- [ ] **Task 6C.6:** Implement `eval_replay.py` and `management/commands/run_agent_eval.py`.
- [ ] **Task 6C.7:** Write pytest unit tests (`test_risk_policy.py`, `test_quota_guard.py`, `test_agent_endpoints.py` using `pydantic_ai.models.test.TestModel` so CI tests run offline at `$0` API cost).

---

## 9. Hard STOP & Verification Gate (Mandatory Before Phase 6D)

Run these commands inside `server/` and confirm all pass before stopping:

```bash
python manage.py check
python manage.py makemigrations --check --dry-run
pytest -v
python manage.py run_agent_eval --dry-run
python manage.py spectacular --color --file ../docs/openapi.json
```

### Phase 6C Definition of Done
- [ ] `pytest -v` passes with 0 errors using `TestModel` (no live API keys required for CI).
- [ ] `test_risk_policy.py` proves mid-bet switches, Martingale step > 1 switches (under `FINISH_RECOVERY`), and flip-flop switches below `min_dwell_rounds` are deterministically blocked and downgraded to `HOLD`.
- [ ] `test_quota_guard.py` proves users exceeding `daily_usd_cap_per_user` or `ai_daily_call_limit` receive HTTP `429 Too Many Requests`.
- [ ] `docs/openapi.json` is updated with all `/terbet-api/v1/agent/` endpoints for Phase 6D (Android).
- [ ] Pushing to GitHub and clicking `Deploy HEAD Commit` in cPanel deploys cleanly, and `AiPromptConfig` is editable in `django-unfold` at `https://api.tersoo.name.ng/admin/`.