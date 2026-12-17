import time

from django.db import transaction
from drf_spectacular.utils import OpenApiParameter, extend_schema
from rest_framework import status
from rest_framework.exceptions import PermissionDenied, ValidationError
from rest_framework.response import Response
from rest_framework.views import APIView

from api.models import (
    CloudBetLedger,
    CloudSportsbook,
    CloudStrategy,
    CloudTarget,
    CloudTargetSplit,
    UserOrchestratorConfig,
)
from api.permissions import IsActiveSubscriber
from api.serializers import (
    CloudBetLedgerSyncSerializer,
    CloudSportsbookSyncSerializer,
    CloudStrategySyncSerializer,
    CloudTargetSplitSyncSerializer,
    CloudTargetSyncSerializer,
    SyncBatchRequestSerializer,
    SyncBatchResponseSerializer,
    SyncRestoreResponseSerializer,
    UserOrchestratorConfigSerializer,
)

DEFAULT_RESTORE_LEDGER_LIMIT = 500
MAX_RESTORE_LEDGER_LIMIT = 2000


def _assert_not_owned_by_other(model_cls, record_id: str, user) -> None:
    if model_cls.objects.filter(pk=record_id).exclude(user=user).exists():
        raise PermissionDenied(
            f"Record '{record_id}' belongs to another account and cannot be modified."
        )


def _upsert_orchestrator_config(user, item: dict) -> UserOrchestratorConfig:
    cfg = UserOrchestratorConfig.get_for_user(user)
    incoming_ts = int(item.get("updated_at_ms", 0) or 0)
    if cfg.updated_at_ms == 0 or incoming_ts >= cfg.updated_at_ms:
        updatable_fields = [
            "arbitration_mode",
            "max_concurrent_active_tabs",
            "deep_ladder_safety_enabled",
            "max_concurrent_deep_ladders",
            "deep_ladder_step_threshold",
            "dispatch_jitter_min_ms",
            "dispatch_jitter_max_ms",
            "signal_expiry_rounds",
            "fleet_daily_profit_target",
            "fleet_daily_stop_loss",
            "slice_lock_enabled",
            "rebalance_on_account_stop",
            "session_pacing_enabled",
            "session_pacing_splits_json",
            "inter_session_cooldown_minutes",
            "max_steps_ceiling",
            "max_base_stake",
            "max_account_daily_stop_loss",
            "max_fleet_daily_stop_loss",
            "max_single_bet_cap",
        ]
        for field in updatable_fields:
            if field in item:
                setattr(cfg, field, item[field])
        cfg.updated_at_ms = incoming_ts or int(time.time() * 1000)
        cfg.save()
    return cfg


class SyncBatchView(APIView):
    permission_classes = [IsActiveSubscriber]

    @extend_schema(
        summary="Atomic idempotent batch sync (up to 100 bet_ledger rows per request)",
        request=SyncBatchRequestSerializer,
        responses={200: SyncBatchResponseSerializer},
    )
    def post(self, request):
        serializer = SyncBatchRequestSerializer(data=request.data)
        serializer.is_valid(raise_exception=True)
        payload = serializer.validated_data
        user = request.user

        synced_ids: dict[str, list[str]] = {
            "sportsbooks": [],
            "strategies": [],
            "targets": [],
            "target_splits": [],
            "bet_ledger": [],
        }

        with transaction.atomic():
            for item in payload.get("sportsbooks", []):
                row_id = item["id"]
                _assert_not_owned_by_other(CloudSportsbook, row_id, user)
                existing = CloudSportsbook.objects.filter(pk=row_id, user=user).first()
                if existing is None or item["updated_at"] >= existing.updated_at:
                    CloudSportsbook.objects.update_or_create(
                        id=row_id,
                        defaults={
                            "user": user,
                            "provider_id": item["provider_id"],
                            "name": item["name"],
                            "base_url": item["base_url"],
                            "is_custom": item["is_custom"],
                            "updated_at": item["updated_at"],
                        },
                    )
                synced_ids["sportsbooks"].append(row_id)

            for item in payload.get("strategies", []):
                row_id = item["id"]
                _assert_not_owned_by_other(CloudStrategy, row_id, user)
                existing = CloudStrategy.objects.filter(pk=row_id, user=user).first()
                if existing is None or item["updated_at"] >= existing.updated_at:
                    CloudStrategy.objects.update_or_create(
                        id=row_id,
                        defaults={
                            "user": user,
                            "name": item["name"],
                            "strategy_type": item["strategy_type"],
                            "progression_mode": item.get("progression_mode", "UNIFORM_MULTIPLIER"),
                            "bet_panel_index": item.get("bet_panel_index", 1),
                            "cold_pause_enabled": item.get("cold_pause_enabled", True),
                            "cold_pause_after_step": item.get("cold_pause_after_step", 3),
                            "config_json": item["config_json"],
                            "is_deleted": item["is_deleted"],
                            "updated_at": item["updated_at"],
                        },
                    )
                synced_ids["strategies"].append(row_id)

            for item in payload.get("targets", []):
                row_id = item["id"]
                _assert_not_owned_by_other(CloudTarget, row_id, user)
                existing = CloudTarget.objects.filter(pk=row_id, user=user).first()
                if existing is None or item["updated_at"] >= existing.updated_at:
                    CloudTarget.objects.update_or_create(
                        id=row_id,
                        defaults={
                            "user": user,
                            "title": item.get("title", ""),
                            "timeframe": item["timeframe"],
                            "target_amount": item["target_amount"],
                            "current_amount": item["current_amount"],
                            "global_stop_loss": item["global_stop_loss"],
                            "slice_lock_enabled": item.get("slice_lock_enabled", True),
                            "rebalance_on_account_stop": item.get(
                                "rebalance_on_account_stop", False
                            ),
                            "session_pacing_enabled": item.get(
                                "session_pacing_enabled", False
                            ),
                            "inter_session_cooldown_minutes": item.get(
                                "inter_session_cooldown_minutes", 45
                            ),
                            "start_time": item["start_time"],
                            "end_time": item["end_time"],
                            "status": item["status"],
                            "updated_at": item["updated_at"],
                        },
                    )
                synced_ids["targets"].append(row_id)

            for item in payload.get("target_splits", []):
                row_id = item["id"]
                _assert_not_owned_by_other(CloudTargetSplit, row_id, user)
                target = CloudTarget.objects.filter(
                    pk=item["target_id"], user=user
                ).first()
                if target is None:
                    raise ValidationError(
                        {
                            "target_splits": (
                                f"Target '{item['target_id']}' does not exist for this user."
                            )
                        }
                    )
                existing = CloudTargetSplit.objects.filter(pk=row_id, user=user).first()
                if existing is None or item["updated_at"] >= existing.updated_at:
                    CloudTargetSplit.objects.update_or_create(
                        id=row_id,
                        defaults={
                            "user": user,
                            "target": target,
                            "provider_id": item["provider_id"],
                            "game_id": item["game_id"],
                            "allocated_amount": item["allocated_amount"],
                            "current_amount": item["current_amount"],
                            "reference_wallet": item.get("reference_wallet", "50000.00"),
                            "account_daily_stop_loss": item.get(
                                "account_daily_stop_loss", "18500.00"
                            ),
                            "strategy_id": item["strategy_id"],
                            "status": item["status"],
                            "auto_lock_on_hit": item["auto_lock_on_hit"],
                            "is_slice_locked": item.get("is_slice_locked", False),
                            "updated_at": item["updated_at"],
                        },
                    )
                synced_ids["target_splits"].append(row_id)

            for item in payload.get("bet_ledger", []):
                row_id = item["id"]
                _assert_not_owned_by_other(CloudBetLedger, row_id, user)
                CloudBetLedger.objects.update_or_create(
                    id=row_id,
                    defaults={
                        "user": user,
                        "tab_id": item["tab_id"],
                        "provider_id": item["provider_id"],
                        "game_id": item["game_id"],
                        "strategy_id": item["strategy_id"],
                        "strategy_name": item["strategy_name"],
                        "target_split_id": item.get("target_split_id"),
                        "execution_mode": item["execution_mode"],
                        "timestamp": item["timestamp"],
                        "stake": item["stake"],
                        "target_odds": item["target_odds"],
                        "crash_multiplier": item["crash_multiplier"],
                        "result": item["result"],
                        "pnl": item["pnl"],
                        "balance_after": item["balance_after"],
                        "martingale_step": item["martingale_step"],
                    },
                )
                synced_ids["bet_ledger"].append(row_id)

            orch_payload = payload.get("orchestrator_config")
            if orch_payload is not None:
                _upsert_orchestrator_config(user, orch_payload)
                synced_ids["orchestrator_config"] = [str(user.pk)]

        counts = {key: len(values) for key, values in synced_ids.items()}
        return Response(
            {"synced_ids": synced_ids, "counts": counts},
            status=status.HTTP_200_OK,
        )


class SyncRestoreView(APIView):
    permission_classes = [IsActiveSubscriber]

    @extend_schema(
        summary="Incremental or full restore of user sportsbooks, strategies, targets, splits, and recent ledger",
        parameters=[
            OpenApiParameter(
                name="since",
                type=int,
                required=False,
                description="Epoch milliseconds cutoff for incremental sync (default 0 for full restore).",
            ),
            OpenApiParameter(
                name="ledger_limit",
                type=int,
                required=False,
                description="Max number of recent bet_ledger rows to return (default 500, max 2000).",
            ),
        ],
        responses={200: SyncRestoreResponseSerializer},
    )
    def get(self, request):
        raw_since = request.query_params.get("since", "0")
        raw_limit = request.query_params.get(
            "ledger_limit", str(DEFAULT_RESTORE_LEDGER_LIMIT)
        )
        try:
            since = max(0, int(raw_since))
        except ValueError:
            raise ValidationError({"since": "Query parameter 'since' must be an integer."})
        try:
            ledger_limit = max(1, min(MAX_RESTORE_LEDGER_LIMIT, int(raw_limit)))
        except ValueError:
            raise ValidationError(
                {"ledger_limit": "Query parameter 'ledger_limit' must be an integer."}
            )

        user = request.user
        sportsbooks = CloudSportsbook.objects.filter(
            user=user, updated_at__gte=since
        ).order_by("updated_at")
        strategies = CloudStrategy.objects.filter(
            user=user, updated_at__gte=since
        ).order_by("updated_at")
        targets = CloudTarget.objects.filter(
            user=user, updated_at__gte=since
        ).order_by("updated_at")
        target_splits = CloudTargetSplit.objects.filter(
            user=user, updated_at__gte=since
        ).order_by("updated_at")
        bet_ledger = CloudBetLedger.objects.filter(
            user=user, timestamp__gte=since
        ).order_by("-timestamp")[:ledger_limit]
        orchestrator_cfg = UserOrchestratorConfig.get_for_user(user)

        return Response(
            {
                "since": since,
                "server_time_ms": int(time.time() * 1000),
                "sportsbooks": CloudSportsbookSyncSerializer(sportsbooks, many=True).data,
                "strategies": CloudStrategySyncSerializer(strategies, many=True).data,
                "targets": CloudTargetSyncSerializer(targets, many=True).data,
                "target_splits": CloudTargetSplitSyncSerializer(target_splits, many=True).data,
                "bet_ledger": CloudBetLedgerSyncSerializer(bet_ledger, many=True).data,
                "orchestrator_config": UserOrchestratorConfigSerializer(orchestrator_cfg).data,
            },
            status=status.HTTP_200_OK,
        )


class UserOrchestratorConfigView(APIView):
    """Read or update subscriber-level multi-tab orchestrator, pacing, and hard AI risk ceilings."""

    permission_classes = [IsActiveSubscriber]

    @extend_schema(
        summary="Get subscriber multi-tab orchestrator config and hard AI risk ceilings",
        responses={200: UserOrchestratorConfigSerializer},
    )
    def get(self, request):
        cfg = UserOrchestratorConfig.get_for_user(request.user)
        return Response(UserOrchestratorConfigSerializer(cfg).data, status=status.HTTP_200_OK)

    @extend_schema(
        summary="Replace subscriber multi-tab orchestrator config and hard AI risk ceilings",
        request=UserOrchestratorConfigSerializer,
        responses={200: UserOrchestratorConfigSerializer},
    )
    def put(self, request):
        return self._save(request, partial=False)

    @extend_schema(
        summary="Partially update subscriber multi-tab orchestrator config and hard AI risk ceilings",
        request=UserOrchestratorConfigSerializer,
        responses={200: UserOrchestratorConfigSerializer},
    )
    def patch(self, request):
        return self._save(request, partial=True)

    def _save(self, request, *, partial: bool):
        cfg = UserOrchestratorConfig.get_for_user(request.user)
        serializer = UserOrchestratorConfigSerializer(cfg, data=request.data, partial=partial)
        serializer.is_valid(raise_exception=True)
        updated = serializer.save()
        if not serializer.validated_data.get("updated_at_ms"):
            updated.updated_at_ms = int(time.time() * 1000)
            updated.save(update_fields=["updated_at_ms", "updated_at"])
        return Response(UserOrchestratorConfigSerializer(updated).data, status=status.HTTP_200_OK)

