"""DRF serializers for TerBet VPS worker REST endpoints."""

from __future__ import annotations

from decimal import Decimal
from rest_framework import serializers

from worker_fleet.models import (
    COMMAND_STATUS_CHOICES,
    PROVIDER_MODE_CHOICES,
    SNAPSHOT_REASON_CHOICES,
    WORKER_STATUS_CHOICES,
    validate_jpeg_snapshot,
)


class WorkerAccountHeartbeatSerializer(serializers.Serializer):
    provider = serializers.CharField(max_length=32)
    mode = serializers.ChoiceField(choices=PROVIDER_MODE_CHOICES, default="OBSERVE_ONLY")
    tab1_game = serializers.CharField(max_length=64, required=False, allow_blank=True, default="")
    tab2_game = serializers.CharField(max_length=64, required=False, allow_blank=True, default="")
    auth_ok = serializers.BooleanField(default=True)
    proxy_exit_ip = serializers.CharField(max_length=64, required=False, allow_blank=True, default="")
    balance_ngn = serializers.DecimalField(max_digits=14, decimal_places=2, default=Decimal("0.00"))
    daily_pnl_ngn = serializers.DecimalField(max_digits=14, decimal_places=2, default=Decimal("0.00"))
    active_step = serializers.IntegerField(min_value=0, default=0)
    state = serializers.CharField(max_length=32, default="STARTING")
    tab1_ws_age_sec = serializers.DecimalField(max_digits=10, decimal_places=2, required=False, allow_null=True)
    tab2_ws_age_sec = serializers.DecimalField(max_digits=10, decimal_places=2, required=False, allow_null=True)


class WorkerHeartbeatSerializer(serializers.Serializer):
    worker_id = serializers.CharField(max_length=128)
    hostname = serializers.CharField(max_length=191, required=False, allow_blank=True, default="")
    git_commit = serializers.CharField(max_length=64, required=False, allow_blank=True, default="")
    config_version = serializers.IntegerField(min_value=0, default=0)
    status = serializers.ChoiceField(choices=WORKER_STATUS_CHOICES, default="ONLINE")
    cpu_pct = serializers.DecimalField(max_digits=6, decimal_places=2, default=Decimal("0.00"))
    ram_used_mb = serializers.IntegerField(min_value=0, default=0)
    disk_used_pct = serializers.DecimalField(max_digits=6, decimal_places=2, default=Decimal("0.00"))
    uptime_sec = serializers.IntegerField(min_value=0, default=0)
    is_emergency_stopped = serializers.BooleanField(default=False)
    accounts = WorkerAccountHeartbeatSerializer(many=True, required=False, default=list)


class OutboxEventItemSerializer(serializers.Serializer):
    event_id = serializers.CharField(max_length=128)
    event_type = serializers.CharField(max_length=64)
    payload = serializers.DictField(default=dict)


class WorkerOutboxBatchSerializer(serializers.Serializer):
    worker_id = serializers.CharField(max_length=128)
    events = OutboxEventItemSerializer(many=True, max_length=200)


class WorkerCommandAckSerializer(serializers.Serializer):
    worker_id = serializers.CharField(max_length=128)
    command_id = serializers.UUIDField()
    status = serializers.ChoiceField(choices=COMMAND_STATUS_CHOICES)
    ack_payload = serializers.DictField(required=False, default=dict)
    round_trip_ms = serializers.IntegerField(min_value=0, required=False, allow_null=True)


class WorkerSnapshotUploadSerializer(serializers.Serializer):
    worker_id = serializers.CharField(max_length=128)
    provider = serializers.CharField(max_length=32, required=False, allow_blank=True, default="")
    game = serializers.CharField(max_length=64, required=False, allow_blank=True, default="")
    trigger_reason = serializers.ChoiceField(choices=SNAPSHOT_REASON_CHOICES, default="MANUAL")
    image = serializers.FileField(validators=[validate_jpeg_snapshot])
