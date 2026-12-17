from datetime import timedelta
from decimal import Decimal
import logging
import time
import uuid

from django.db import transaction
from django.db.models import Count, Q, Sum
from django.utils import timezone
from drf_spectacular.utils import extend_schema
from pydantic import ValidationError as PydanticValidationError
from rest_framework import status
from rest_framework.parsers import FormParser, MultiPartParser
from rest_framework.response import Response
from rest_framework.views import APIView

from api.models import (
    AiDecisionLog,
    AiEpisodicMemory,
    BotLiveSession,
    CloudBetLedger,
    CloudStrategy,
    CloudTarget,
    CloudTargetSplit,
    UserOrchestratorConfig,
)
from api.permissions import IsActiveSubscriber
from api.views.realtime import _safe_publish
from terbet_agent.agents import (
    run_agent_chat,
    run_goal_planner,
    run_mid_game_decision,
    run_vision_navigator,
)
from terbet_agent.provider_factory import (
    ProviderConfigurationError,
    get_active_prompt_config,
    get_supported_model_catalog,
)
from terbet_agent.quota_service import (
    QuotaExceededError,
    enforce_quota,
    get_quota_status,
    record_quota_usage,
)
from terbet_agent.risk_policy import HardRiskValidator, validate_mid_game_action
from terbet_agent.schemas import (
    AgentChatRequest,
    GoalPlanRequest,
    SwitchTabAction,
    TargetPlanProposal,
    WorldStateSnapshot,
)

logger = logging.getLogger(__name__)

MAX_VISION_IMAGE_BYTES = 400 * 1024  # 400 KB strict ceiling


def _quota_exceeded_response(exc: QuotaExceededError) -> Response:
    return Response(
        {
            "code": exc.code,
            "detail": exc.detail,
            "quota": exc.quota_status.to_dict(),
        },
        status=status.HTTP_429_TOO_MANY_REQUESTS,
    )


def _validation_error_response(exc: PydanticValidationError) -> Response:
    return Response(
        {
            "code": "INVALID_AGENT_PAYLOAD",
            "detail": "Request payload failed schema validation.",
            "errors": exc.errors(),
        },
        status=status.HTTP_400_BAD_REQUEST,
    )


def _provider_error_response(exc: Exception) -> Response:
    if isinstance(exc, ProviderConfigurationError):
        return Response(
            {
                "code": "AI_PROVIDER_NOT_CONFIGURED",
                "detail": str(exc),
            },
            status=status.HTTP_503_SERVICE_UNAVAILABLE,
        )
    logger.exception("AI provider invocation failed")
    return Response(
        {
            "code": "AI_PROVIDER_UNAVAILABLE",
            "detail": "AI provider request failed or timed out. Please retry shortly.",
        },
        status=status.HTTP_503_SERVICE_UNAVAILABLE,
    )


def _detect_image_media_type(raw_bytes: bytes) -> str:
    """Verify image format strictly by magic bytes rather than trusting client Content-Type."""
    if len(raw_bytes) >= 3 and raw_bytes[:3] == b"\xff\xd8\xff":
        return "image/jpeg"
    if len(raw_bytes) >= 8 and raw_bytes[:8] == b"\x89PNG\r\n\x1a\n":
        return "image/png"
    if len(raw_bytes) >= 12 and raw_bytes[:4] == b"RIFF" and raw_bytes[8:12] == b"WEBP":
        return "image/webp"
    raise ValueError(
        "Unsupported image signature. Upload a valid compressed JPEG, PNG, or WebP screenshot."
    )


def _apply_plan_as_cloud_target(user, proposal: TargetPlanProposal) -> str:
    """Persist a FULL_AUTOPILOT TargetPlanProposal into CloudTarget + CloudTargetSplit."""
    now_ms = int(time.time() * 1000)
    end_ms = int((timezone.now() + timedelta(days=proposal.days)).timestamp() * 1000)
    timeframe = "DAILY" if proposal.days == 1 else ("WEEKLY" if proposal.days <= 7 else "MONTHLY")
    target_id = f"ai_target_{uuid.uuid4().hex[:16]}"

    with transaction.atomic():
        target = CloudTarget.objects.create(
            id=target_id,
            user=user,
            timeframe=timeframe,
            target_amount=Decimal(f"{proposal.total_target_ngn:.2f}"),
            current_amount=Decimal("0.00"),
            global_stop_loss=Decimal(f"{proposal.recommended_daily_stop_loss_ngn:.2f}"),
            start_time=now_ms,
            end_time=end_ms,
            status="ACTIVE",
            updated_at=now_ms,
        )
        for idx, split in enumerate(proposal.splits):
            CloudTargetSplit.objects.create(
                id=f"ai_split_{uuid.uuid4().hex[:12]}_{idx}",
                target=target,
                user=user,
                provider_id=split.provider_id[:64],
                game_id=split.game_id[:64],
                allocated_amount=Decimal(f"{split.allocated_amount_ngn:.2f}"),
                current_amount=Decimal("0.00"),
                strategy_id=split.strategy_id[:64],
                status="WAITING",
                auto_lock_on_hit=True,
                updated_at=now_ms,
            )
    return target_id


class AgentPlanView(APIView):
    """POST /terbet-api/v1/agent/plan/ — GoalPlannerAgent portfolio & split generator."""

    permission_classes = [IsActiveSubscriber]

    @extend_schema(
        summary="Generate a bankroll-safe TargetPlanProposal via GoalPlannerAgent",
        request=dict,
        responses={200: dict, 400: dict, 429: dict, 503: dict},
    )
    def post(self, request):
        try:
            payload = GoalPlanRequest.model_validate(request.data or {})
        except PydanticValidationError as exc:
            return _validation_error_response(exc)

        try:
            enforce_quota(request.user)
        except QuotaExceededError as exc:
            return _quota_exceeded_response(exc)

        cfg = get_active_prompt_config()
        strategies = list(
            CloudStrategy.objects.filter(user=request.user, is_deleted=False)
            .order_by("-updated_at")[:25]
        )
        strategies_summary = [
            {
                "id": s.id,
                "name": s.name,
                "strategy_type": s.strategy_type,
                "config": s.config_json,
            }
            for s in strategies
        ]
        available_strategy_ids = [s.id for s in strategies]

        ledger_agg = CloudBetLedger.objects.filter(user=request.user).aggregate(
            total_bets=Count("id"),
            wins=Count("id", filter=Q(result="WIN")),
            total_staked=Sum("stake"),
            net_pnl=Sum("pnl"),
        )
        total_bets = int(ledger_agg["total_bets"] or 0)
        wins = int(ledger_agg["wins"] or 0)
        ledger_stats = {
            "total_bets": total_bets,
            "wins": wins,
            "win_rate_pct": round((wins / total_bets) * 100.0, 2) if total_bets else 0.0,
            "total_staked_ngn": str(ledger_agg["total_staked"] or Decimal("0.00")),
            "net_pnl_ngn": str(ledger_agg["net_pnl"] or Decimal("0.00")),
        }

        try:
            outcome = run_goal_planner(
                prompt=payload.prompt,
                wallet_balances=payload.wallet_balances,
                strategies_summary=strategies_summary,
                ledger_stats=ledger_stats,
                config=cfg,
            )
        except Exception as exc:
            return _provider_error_response(exc)

        raw_proposal: TargetPlanProposal = outcome.output
        validated_proposal, was_adjusted, adjust_reason = (
            HardRiskValidator.validate_target_plan_proposal(
                proposal=raw_proposal,
                wallet_balances=payload.wallet_balances,
                available_strategy_ids=available_strategy_ids,
                config=cfg,
            )
        )

        applied_target_id = None
        if payload.auto_apply and payload.autonomy_mode == "FULL_AUTOPILOT":
            applied_target_id = _apply_plan_as_cloud_target(request.user, validated_proposal)

        log_entry = AiDecisionLog.objects.create(
            user=request.user,
            task_type="PLAN",
            model_used=outcome.model_used,
            input_summary_json={
                "prompt": payload.prompt[:300],
                "wallet_balances": payload.wallet_balances,
                "autonomy_mode": payload.autonomy_mode,
                "auto_apply": payload.auto_apply,
                "strategy_count": len(available_strategy_ids),
            },
            raw_action_json=raw_proposal.model_dump(mode="json"),
            final_action_json=validated_proposal.model_dump(mode="json"),
            was_blocked_by_risk_policy=was_adjusted,
            risk_block_reason=adjust_reason[:255],
            prompt_tokens=outcome.prompt_tokens,
            completion_tokens=outcome.completion_tokens,
            estimated_cost_usd=outcome.estimated_cost_usd,
            latency_ms=outcome.latency_ms,
        )
        quota_after = record_quota_usage(request.user, outcome.estimated_cost_usd)

        return Response(
            {
                "proposal": validated_proposal.model_dump(mode="json"),
                "was_adjusted_by_risk_policy": was_adjusted,
                "risk_adjustment_reason": adjust_reason,
                "applied_target_id": applied_target_id,
                "decision_log_id": str(log_entry.id),
                "model_used": outcome.model_used,
                "latency_ms": outcome.latency_ms,
                "usage": {
                    "prompt_tokens": outcome.prompt_tokens,
                    "completion_tokens": outcome.completion_tokens,
                    "estimated_cost_usd": f"{outcome.estimated_cost_usd:.6f}",
                },
                "quota": quota_after.to_dict(),
            },
            status=status.HTTP_200_OK,
        )


class AgentDecideView(APIView):
    """POST /terbet-api/v1/agent/decide/ — MidGameDecisionAgent + HardRiskValidator."""

    permission_classes = [IsActiveSubscriber]

    @extend_schema(
        summary="Evaluate WorldStateSnapshot and return a risk-validated MidGameAction",
        request=dict,
        responses={200: dict, 400: dict, 429: dict, 503: dict},
    )
    def post(self, request):
        try:
            snapshot = WorldStateSnapshot.model_validate(request.data or {})
        except PydanticValidationError as exc:
            return _validation_error_response(exc)

        try:
            enforce_quota(request.user)
        except QuotaExceededError as exc:
            return _quota_exceeded_response(exc)

        cfg = get_active_prompt_config()
        recent_memories = list(
            AiEpisodicMemory.objects.filter(user=request.user)
            .order_by("-created_at")[:10]
        )
        memories_payload = [
            {
                "tab_id": mem.tab_id,
                "action_command": mem.action_command,
                "reason": mem.reason,
                "outcome_pnl_ngn": (
                    str(mem.outcome_pnl_ngn) if mem.outcome_pnl_ngn is not None else None
                ),
                "rounds_elapsed_after": mem.rounds_elapsed_after,
                "created_at": mem.created_at.isoformat(),
            }
            for mem in recent_memories
        ]

        try:
            outcome = run_mid_game_decision(
                snapshot=snapshot,
                episodic_memories=memories_payload,
                config=cfg,
            )
        except Exception as exc:
            return _provider_error_response(exc)

        raw_action = outcome.output
        validation = validate_mid_game_action(snapshot, raw_action, config=cfg)
        final_action = validation.final_action

        log_entry = AiDecisionLog.objects.create(
            user=request.user,
            task_type="DECIDE",
            model_used=outcome.model_used,
            input_summary_json={
                "autonomy_mode": snapshot.autonomy_mode,
                "daily_target_ngn": snapshot.daily_target_ngn,
                "daily_current_pnl_ngn": snapshot.daily_current_pnl_ngn,
                "global_daily_stop_loss_ngn": snapshot.global_daily_stop_loss_ngn,
                "open_tabs_count": len(snapshot.open_tabs),
                "martingale_switch_policy": snapshot.martingale_switch_policy,
            },
            raw_action_json=raw_action.model_dump(mode="json"),
            final_action_json=final_action.model_dump(mode="json"),
            was_blocked_by_risk_policy=validation.was_blocked,
            risk_block_reason=validation.block_reason[:255],
            prompt_tokens=outcome.prompt_tokens,
            completion_tokens=outcome.completion_tokens,
            estimated_cost_usd=outcome.estimated_cost_usd,
            latency_ms=outcome.latency_ms,
        )

        # Record episodic memory for anti-flip-flop reasoning on subsequent rounds
        memory_tab_id = ""
        if isinstance(final_action, SwitchTabAction):
            memory_tab_id = final_action.to_tab_id
        elif hasattr(final_action, "tab_id"):
            memory_tab_id = str(getattr(final_action, "tab_id", "") or "")

        AiEpisodicMemory.objects.create(
            user=request.user,
            tab_id=memory_tab_id[:64],
            action_command=final_action.command,
            reason=final_action.reason[:255],
        )

        quota_after = record_quota_usage(request.user, outcome.estimated_cost_usd)

        # Publish concise AI decision summary to subscriber's real-time channel (WSGI-safe)
        _safe_publish(
            f"user:{request.user.pk}:events",
            "AI_DECISION",
            {
                "decision_log_id": str(log_entry.id),
                "command": final_action.command,
                "tab_id": memory_tab_id,
                "was_blocked_by_risk_policy": validation.was_blocked,
                "reason": final_action.reason[:200],
                "model_used": outcome.model_used,
                "timestamp": timezone.now().isoformat(),
            },
        )

        return Response(
            {
                "action": final_action.model_dump(mode="json"),
                "raw_action": raw_action.model_dump(mode="json"),
                "was_blocked_by_risk_policy": validation.was_blocked,
                "risk_block_reason": validation.block_reason,
                "decision_log_id": str(log_entry.id),
                "model_used": outcome.model_used,
                "latency_ms": outcome.latency_ms,
                "usage": {
                    "prompt_tokens": outcome.prompt_tokens,
                    "completion_tokens": outcome.completion_tokens,
                    "estimated_cost_usd": f"{outcome.estimated_cost_usd:.6f}",
                },
                "quota": quota_after.to_dict(),
            },
            status=status.HTTP_200_OK,
        )


class AgentVisionView(APIView):
    """POST /terbet-api/v1/agent/vision/ — Multimodal VisionNavigatorAgent for URL-less lobbies."""

    permission_classes = [IsActiveSubscriber]
    parser_classes = [MultiPartParser, FormParser]

    @extend_schema(
        summary="Analyze a compressed lobby screenshot (<= 400KB) and return a normalized VisionAction",
        request=dict,
        responses={200: dict, 400: dict, 429: dict, 503: dict},
    )
    def post(self, request):
        try:
            enforce_quota(request.user)
        except QuotaExceededError as exc:
            return _quota_exceeded_response(exc)

        uploaded = request.FILES.get("screenshot") or request.FILES.get("image")
        if uploaded is None:
            return Response(
                {
                    "code": "SCREENSHOT_REQUIRED",
                    "detail": "Multipart field 'screenshot' (compressed JPEG/PNG/WebP <= 400KB) is required.",
                },
                status=status.HTTP_400_BAD_REQUEST,
            )

        if uploaded.size is not None and uploaded.size > MAX_VISION_IMAGE_BYTES:
            return Response(
                {
                    "code": "SCREENSHOT_TOO_LARGE",
                    "detail": f"Screenshot exceeds the {MAX_VISION_IMAGE_BYTES // 1024}KB limit.",
                },
                status=status.HTTP_400_BAD_REQUEST,
            )

        raw_bytes = uploaded.read(MAX_VISION_IMAGE_BYTES + 1)
        if not raw_bytes:
            return Response(
                {
                    "code": "SCREENSHOT_EMPTY",
                    "detail": "Uploaded screenshot file is empty.",
                },
                status=status.HTTP_400_BAD_REQUEST,
            )
        if len(raw_bytes) > MAX_VISION_IMAGE_BYTES:
            return Response(
                {
                    "code": "SCREENSHOT_TOO_LARGE",
                    "detail": f"Screenshot exceeds the {MAX_VISION_IMAGE_BYTES // 1024}KB limit.",
                },
                status=status.HTTP_400_BAD_REQUEST,
            )

        try:
            media_type = _detect_image_media_type(raw_bytes)
        except ValueError as exc:
            return Response(
                {
                    "code": "INVALID_IMAGE_FORMAT",
                    "detail": str(exc),
                },
                status=status.HTTP_400_BAD_REQUEST,
            )

        target_game = (request.data.get("target_game") or "").strip()[:128]
        provider_id = (request.data.get("provider_id") or "").strip()[:64]
        if not target_game or not provider_id:
            return Response(
                {
                    "code": "MISSING_NAVIGATION_FIELDS",
                    "detail": "Fields 'target_game' and 'provider_id' are required.",
                },
                status=status.HTTP_400_BAD_REQUEST,
            )

        try:
            step_index = int(request.data.get("step_index", 0))
            if step_index < 0 or step_index > 100:
                raise ValueError("out of bounds")
        except (TypeError, ValueError):
            return Response(
                {
                    "code": "INVALID_STEP_INDEX",
                    "detail": "Field 'step_index' must be an integer between 0 and 100.",
                },
                status=status.HTTP_400_BAD_REQUEST,
            )

        cfg = get_active_prompt_config()
        try:
            outcome = run_vision_navigator(
                image_bytes=raw_bytes,
                media_type=media_type,
                target_game=target_game,
                provider_id=provider_id,
                step_index=step_index,
                config=cfg,
            )
        except Exception as exc:
            return _provider_error_response(exc)

        vision_action = outcome.output
        action_dict = vision_action.model_dump(mode="json")

        log_entry = AiDecisionLog.objects.create(
            user=request.user,
            task_type="VISION",
            model_used=outcome.model_used,
            input_summary_json={
                "provider_id": provider_id,
                "target_game": target_game,
                "step_index": step_index,
                "image_bytes": len(raw_bytes),
                "media_type": media_type,
            },
            raw_action_json=action_dict,
            final_action_json=action_dict,
            was_blocked_by_risk_policy=False,
            risk_block_reason="",
            prompt_tokens=outcome.prompt_tokens,
            completion_tokens=outcome.completion_tokens,
            estimated_cost_usd=outcome.estimated_cost_usd,
            latency_ms=outcome.latency_ms,
        )
        quota_after = record_quota_usage(request.user, outcome.estimated_cost_usd)

        return Response(
            {
                "vision_action": action_dict,
                "decision_log_id": str(log_entry.id),
                "model_used": outcome.model_used,
                "latency_ms": outcome.latency_ms,
                "usage": {
                    "prompt_tokens": outcome.prompt_tokens,
                    "completion_tokens": outcome.completion_tokens,
                    "estimated_cost_usd": f"{outcome.estimated_cost_usd:.6f}",
                },
                "quota": quota_after.to_dict(),
            },
            status=status.HTTP_200_OK,
        )


class AgentChatView(APIView):
    """POST /terbet-api/v1/agent/chat/ — Natural-language mid-session steering & Q&A."""

    permission_classes = [IsActiveSubscriber]

    @extend_schema(
        summary="Chat with the TerBet AI orchestrator for natural-language steering and explanations",
        request=dict,
        responses={200: dict, 400: dict, 429: dict, 503: dict},
    )
    def post(self, request):
        try:
            payload = AgentChatRequest.model_validate(request.data or {})
        except PydanticValidationError as exc:
            return _validation_error_response(exc)

        try:
            enforce_quota(request.user)
        except QuotaExceededError as exc:
            return _quota_exceeded_response(exc)

        cfg = get_active_prompt_config()
        recent_decisions = [
            {
                "task_type": d.task_type,
                "final_action": d.final_action_json,
                "was_blocked": d.was_blocked_by_risk_policy,
                "risk_block_reason": d.risk_block_reason,
                "created_at": d.created_at.isoformat(),
            }
            for d in AiDecisionLog.objects.filter(user=request.user).order_by("-created_at")[:10]
        ]
        recent_memories = [
            {
                "tab_id": m.tab_id,
                "action_command": m.action_command,
                "reason": m.reason,
                "outcome_pnl_ngn": (
                    str(m.outcome_pnl_ngn) if m.outcome_pnl_ngn is not None else None
                ),
            }
            for m in AiEpisodicMemory.objects.filter(user=request.user).order_by("-created_at")[:10]
        ]
        live_sessions = [
            {
                "status": s.status,
                "provider_id": s.provider_id,
                "game_id": s.game_id,
                "strategy_name": s.strategy_name,
                "execution_mode": s.execution_mode,
                "current_step": s.current_step,
                "max_steps": s.max_steps,
                "live_balance": str(s.live_balance),
                "session_profit": str(s.session_profit),
            }
            for s in BotLiveSession.objects.filter(user=request.user).order_by("-last_heartbeat_at")[:5]
        ]

        # Merge client-sent local Room strategies with cloud DB strategies (client takes precedence for live params)
        strategies_by_id: dict[str, dict] = {}
        for cs in CloudStrategy.objects.filter(user=request.user, is_deleted=False).order_by("-updated_at")[:25]:
            strategies_by_id[cs.id] = {
                "id": cs.id,
                "name": cs.name,
                "strategy_type": cs.strategy_type,
                "config": cs.config_json,
            }
        for local_s in payload.client_strategies[:25]:
            sid = str(local_s.get("id") or "").strip()
            if sid:
                strategies_by_id[sid] = local_s
        merged_strategies = list(strategies_by_id.values())
        available_strategy_ids = list(strategies_by_id.keys())

        active_targets = list(payload.client_targets[:10])
        if not active_targets:
            active_targets = [
                {
                    "id": t.id,
                    "timeframe": t.timeframe,
                    "target_amount_ngn": float(t.target_amount),
                    "current_amount_ngn": float(t.current_amount),
                    "global_stop_loss_ngn": float(t.global_stop_loss),
                    "status": t.status,
                }
                for t in CloudTarget.objects.filter(user=request.user, status="ACTIVE").order_by("-updated_at")[:5]
            ]

        available_providers = list(payload.available_providers[:10]) or [
            {
                "provider_id": "FOOTBALL_COM",
                "display_name": "Football.com",
                "base_url": "https://www.football.com/ng/games",
            }
        ]

        orchestrator_cfg = UserOrchestratorConfig.get_for_user(request.user)

        try:
            outcome = run_agent_chat(
                message=payload.message,
                autonomy_mode=payload.autonomy_mode,
                tab_id=payload.tab_id,
                recent_decisions=recent_decisions,
                episodic_memories=recent_memories,
                live_sessions=live_sessions,
                strategies=merged_strategies,
                open_tabs=payload.client_tabs[:10],
                active_targets=active_targets,
                available_providers=available_providers,
                wallet_balances=payload.wallet_balances,
                orchestrator_config=orchestrator_cfg,
                config=cfg,
            )
        except Exception as exc:
            return _provider_error_response(exc)

        raw_chat_response = outcome.output
        sanitized_steps, was_adjusted, adjust_reason = HardRiskValidator.sanitize_execution_plan(
            raw_chat_response.execution_plan,
            available_strategy_ids=available_strategy_ids,
            wallet_balances=payload.wallet_balances,
            default_provider_id="FOOTBALL_COM",
            config=cfg,
            orchestrator_config=orchestrator_cfg,
            user_message=payload.message,
        )
        requires_copilot_confirmation, ceiling_violations = (
            HardRiskValidator.collect_plan_ceiling_summary(sanitized_steps)
        )
        final_chat_response = raw_chat_response.model_copy(
            update={
                "execution_plan": sanitized_steps,
                "requires_copilot_confirmation": requires_copilot_confirmation,
                "ceiling_violations": ceiling_violations,
            }
        )
        raw_chat_dict = raw_chat_response.model_dump(mode="json")
        chat_dict = final_chat_response.model_dump(mode="json")

        log_entry = AiDecisionLog.objects.create(
            user=request.user,
            task_type="CHAT",
            model_used=outcome.model_used,
            input_summary_json={
                "message": payload.message[:300],
                "tab_id": payload.tab_id,
                "autonomy_mode": payload.autonomy_mode,
                "open_tabs_count": len(payload.client_tabs),
                "strategy_count": len(available_strategy_ids),
                "plan_steps_count": len(sanitized_steps),
                "requires_copilot_confirmation": requires_copilot_confirmation,
            },
            raw_action_json=raw_chat_dict,
            final_action_json=chat_dict,
            was_blocked_by_risk_policy=was_adjusted or requires_copilot_confirmation,
            risk_block_reason=(adjust_reason or "; ".join(ceiling_violations))[:255],
            prompt_tokens=outcome.prompt_tokens,
            completion_tokens=outcome.completion_tokens,
            estimated_cost_usd=outcome.estimated_cost_usd,
            latency_ms=outcome.latency_ms,
        )
        quota_after = record_quota_usage(request.user, outcome.estimated_cost_usd)

        return Response(
            {
                **chat_dict,
                "was_adjusted_by_risk_policy": was_adjusted,
                "risk_adjustment_reason": adjust_reason,
                "decision_log_id": str(log_entry.id),
                "model_used": outcome.model_used,
                "latency_ms": outcome.latency_ms,
                "usage": {
                    "prompt_tokens": outcome.prompt_tokens,
                    "completion_tokens": outcome.completion_tokens,
                    "estimated_cost_usd": f"{outcome.estimated_cost_usd:.6f}",
                },
                "quota": quota_after.to_dict(),
            },
            status=status.HTTP_200_OK,
        )


class AgentQuotaView(APIView):
    """GET /terbet-api/v1/agent/quota/ — Current daily AI call and USD spend quota."""

    permission_classes = [IsActiveSubscriber]

    @extend_schema(
        summary="Return today's AI call count and USD spend against subscription plan caps",
        responses={200: dict},
    )
    def get(self, request):
        quota = get_quota_status(request.user)
        return Response(quota.to_dict(), status=status.HTTP_200_OK)


class AgentModelsView(APIView):
    """GET /terbet-api/v1/agent/models/ — Supported AI providers, active routing, and $0.00 free models."""

    permission_classes = [IsActiveSubscriber]

    @extend_schema(
        summary="Return configured AI providers (Gemini, OpenRouter, TokenRouter), active routing, and free models",
        responses={200: dict},
    )
    def get(self, request):
        return Response(get_supported_model_catalog(), status=status.HTTP_200_OK)
