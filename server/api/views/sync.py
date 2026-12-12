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
)

DEFAULT_RESTORE_LEDGER_LIMIT = 500
MAX_RESTORE_LEDGER_LIMIT = 2000


def _assert_not_owned_by_other(model_cls, record_id: str, user) -> None:
    if model_cls.objects.filter(pk=record_id).exclude(user=user).exists():
        raise PermissionDenied(
            f"Record '{record_id}' belongs to another account and cannot be modified."
        )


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
                            "timeframe": item["timeframe"],
                            "target_amount": item["target_amount"],
                            "current_amount": item["current_amount"],
                            "global_stop_loss": item["global_stop_loss"],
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
                            "strategy_id": item["strategy_id"],
                            "status": item["status"],
                            "auto_lock_on_hit": item["auto_lock_on_hit"],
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

        return Response(
            {
                "since": since,
                "server_time_ms": int(time.time() * 1000),
                "sportsbooks": CloudSportsbookSyncSerializer(sportsbooks, many=True).data,
                "strategies": CloudStrategySyncSerializer(strategies, many=True).data,
                "targets": CloudTargetSyncSerializer(targets, many=True).data,
                "target_splits": CloudTargetSplitSyncSerializer(target_splits, many=True).data,
                "bet_ledger": CloudBetLedgerSyncSerializer(bet_ledger, many=True).data,
            },
            status=status.HTTP_200_OK,
        )
