import re

from django.contrib.auth.password_validation import validate_password
from django.core.exceptions import ValidationError as DjangoValidationError
from rest_framework import serializers

from api.models import (
    BotLiveSession,
    CloudBetLedger,
    CloudSportsbook,
    CloudStrategy,
    CloudTarget,
    CloudTargetSplit,
    RemoteCommandLog,
    SystemException,
    UserDevice,
    UserPrivateFile,
    UserSubscription,
)

MAX_LEDGER_BATCH_SIZE = 100
MAX_EXCEPTION_BATCH_SIZE = 50


class HealthResponseSerializer(serializers.Serializer):
    status = serializers.CharField()
    db = serializers.CharField()
    cache = serializers.CharField()
    version = serializers.CharField()
    timestamp = serializers.DateTimeField()


class LoginRequestSerializer(serializers.Serializer):
    username = serializers.CharField(max_length=150, required=False, allow_blank=True)
    email = serializers.EmailField(required=False, allow_blank=True)
    password = serializers.CharField(write_only=True, trim_whitespace=False)
    device_uuid = serializers.CharField(max_length=64)
    device_model = serializers.CharField(max_length=128, required=False, allow_blank=True, default="")
    android_version = serializers.CharField(max_length=32, required=False, allow_blank=True, default="")
    app_version_code = serializers.IntegerField(min_value=1, required=False, default=1)

    def validate(self, attrs):
        username = (attrs.get("username") or "").strip()
        email = (attrs.get("email") or "").strip()
        if not username and not email:
            raise serializers.ValidationError(
                {"username": "Either username or email is required."}
            )
        attrs["username"] = username
        attrs["email"] = email
        return attrs


class RegisterRequestSerializer(serializers.Serializer):
    username = serializers.CharField(min_length=3, max_length=150)
    email = serializers.EmailField()
    password = serializers.CharField(min_length=8, write_only=True, trim_whitespace=False)
    phone_number = serializers.CharField(max_length=32, required=False, allow_blank=True, default="")
    device_uuid = serializers.CharField(max_length=64)
    device_model = serializers.CharField(max_length=128, required=False, allow_blank=True, default="")
    android_version = serializers.CharField(max_length=32, required=False, allow_blank=True, default="")
    app_version_code = serializers.IntegerField(min_value=1, required=False, default=1)

    def validate_username(self, value: str) -> str:
        cleaned = value.strip()
        if not re.fullmatch(r"[A-Za-z0-9_.-]{3,150}", cleaned):
            raise serializers.ValidationError(
                "Username may only contain letters, numbers, underscores, dots, and hyphens."
            )
        return cleaned

    def validate_email(self, value: str) -> str:
        return value.strip().lower()

    def validate_password(self, value: str) -> str:
        try:
            validate_password(value)
        except DjangoValidationError as exc:
            raise serializers.ValidationError(" ".join(exc.messages))
        return value


class UserDeviceSerializer(serializers.ModelSerializer):
    class Meta:
        model = UserDevice
        fields = [
            "id",
            "device_uuid",
            "device_model",
            "android_version",
            "app_version_code",
            "is_active",
            "last_active_at",
            "created_at",
        ]
        read_only_fields = fields


class SubscriptionSummarySerializer(serializers.ModelSerializer):
    plan_name = serializers.CharField(source="plan.name", read_only=True)
    max_devices = serializers.IntegerField(source="plan.max_devices", read_only=True)
    ai_daily_call_limit = serializers.IntegerField(
        source="plan.ai_daily_call_limit",
        read_only=True,
    )
    is_entitled = serializers.BooleanField(read_only=True)

    class Meta:
        model = UserSubscription
        fields = [
            "plan_name",
            "status",
            "is_entitled",
            "current_period_start",
            "current_period_end",
            "max_devices",
            "ai_daily_call_limit",
        ]
        read_only_fields = fields


class UserMeResponseSerializer(serializers.Serializer):
    id = serializers.IntegerField()
    username = serializers.CharField()
    email = serializers.EmailField(allow_blank=True)
    phone_number = serializers.CharField(allow_blank=True)
    is_staff = serializers.BooleanField(default=False)
    is_superuser = serializers.BooleanField(default=False)
    subscription = SubscriptionSummarySerializer(allow_null=True)
    devices = UserDeviceSerializer(many=True)
    ai_daily_call_limit = serializers.IntegerField()
    remaining_daily_ai_quota = serializers.IntegerField()


class LoginResponseSerializer(serializers.Serializer):
    access = serializers.CharField()
    refresh = serializers.CharField()
    offline_entitlement_token = serializers.CharField()
    user = UserMeResponseSerializer()


class RefreshRequestSerializer(serializers.Serializer):
    refresh = serializers.CharField()


class RefreshResponseSerializer(serializers.Serializer):
    access = serializers.CharField()
    refresh = serializers.CharField(required=False)
    offline_entitlement_token = serializers.CharField()


class CloudSportsbookSyncSerializer(serializers.ModelSerializer):
    id = serializers.CharField(max_length=64)

    class Meta:
        model = CloudSportsbook
        fields = [
            "id",
            "provider_id",
            "name",
            "base_url",
            "is_custom",
            "updated_at",
        ]


class CloudStrategySyncSerializer(serializers.ModelSerializer):
    id = serializers.CharField(max_length=64)

    class Meta:
        model = CloudStrategy
        fields = [
            "id",
            "name",
            "strategy_type",
            "config_json",
            "is_deleted",
            "updated_at",
        ]

    def validate_config_json(self, value):
        if not isinstance(value, dict):
            raise serializers.ValidationError("config_json must be a JSON object.")
        return value


class CloudTargetSyncSerializer(serializers.ModelSerializer):
    id = serializers.CharField(max_length=64)

    class Meta:
        model = CloudTarget
        fields = [
            "id",
            "timeframe",
            "target_amount",
            "current_amount",
            "global_stop_loss",
            "start_time",
            "end_time",
            "status",
            "updated_at",
        ]


class CloudTargetSplitSyncSerializer(serializers.ModelSerializer):
    id = serializers.CharField(max_length=64)
    target_id = serializers.CharField(max_length=64)

    class Meta:
        model = CloudTargetSplit
        fields = [
            "id",
            "target_id",
            "provider_id",
            "game_id",
            "allocated_amount",
            "current_amount",
            "strategy_id",
            "status",
            "auto_lock_on_hit",
            "updated_at",
        ]


class CloudBetLedgerSyncSerializer(serializers.ModelSerializer):
    id = serializers.CharField(max_length=64)
    execution_mode = serializers.ChoiceField(choices=["REAL", "PAPER"])
    result = serializers.ChoiceField(choices=["WIN", "LOSS"])

    class Meta:
        model = CloudBetLedger
        fields = [
            "id",
            "tab_id",
            "provider_id",
            "game_id",
            "strategy_id",
            "strategy_name",
            "target_split_id",
            "execution_mode",
            "timestamp",
            "stake",
            "target_odds",
            "crash_multiplier",
            "result",
            "pnl",
            "balance_after",
            "martingale_step",
        ]


class SyncBatchRequestSerializer(serializers.Serializer):
    sportsbooks = CloudSportsbookSyncSerializer(many=True, required=False, default=list)
    strategies = CloudStrategySyncSerializer(many=True, required=False, default=list)
    targets = CloudTargetSyncSerializer(many=True, required=False, default=list)
    target_splits = CloudTargetSplitSyncSerializer(many=True, required=False, default=list)
    bet_ledger = CloudBetLedgerSyncSerializer(
        many=True,
        required=False,
        default=list,
        max_length=MAX_LEDGER_BATCH_SIZE,
    )


class SyncBatchResponseSerializer(serializers.Serializer):
    synced_ids = serializers.DictField(
        child=serializers.ListField(child=serializers.CharField())
    )
    counts = serializers.DictField(child=serializers.IntegerField())


class SyncRestoreResponseSerializer(serializers.Serializer):
    since = serializers.IntegerField()
    server_time_ms = serializers.IntegerField()
    sportsbooks = CloudSportsbookSyncSerializer(many=True)
    strategies = CloudStrategySyncSerializer(many=True)
    targets = CloudTargetSyncSerializer(many=True)
    target_splits = CloudTargetSplitSyncSerializer(many=True)
    bet_ledger = CloudBetLedgerSyncSerializer(many=True)


class OtaSelectorResponseSerializer(serializers.Serializer):
    has_update = serializers.BooleanField()
    config_version = serializers.CharField(allow_null=True, required=False)
    min_app_version_code = serializers.IntegerField(required=False)
    payload_json = serializers.JSONField(required=False)
    sha256 = serializers.CharField(required=False)


class AppReleaseResponseSerializer(serializers.Serializer):
    has_update = serializers.BooleanField()
    version_code = serializers.IntegerField(required=False)
    version_name = serializers.CharField(required=False)
    apk_download_url = serializers.URLField(required=False)
    apk_sha256 = serializers.CharField(required=False)
    is_mandatory = serializers.BooleanField(required=False)
    changelog = serializers.CharField(required=False)


class SystemExceptionInputSerializer(serializers.ModelSerializer):
    error_type = serializers.ChoiceField(
        choices=["DOM_BREAK", "DESYNC", "TIMEOUT", "CRASH"]
    )

    class Meta:
        model = SystemException
        fields = [
            "device_uuid",
            "error_type",
            "provider_id",
            "game_id",
            "app_version",
            "message",
            "diagnostic_json",
        ]

    def validate_diagnostic_json(self, value):
        if value is not None and not isinstance(value, (dict, list)):
            raise serializers.ValidationError("diagnostic_json must be a JSON object or array.")
        return value


class SystemExceptionBatchRequestSerializer(serializers.Serializer):
    exceptions = SystemExceptionInputSerializer(
        many=True,
        min_length=1,
        max_length=MAX_EXCEPTION_BATCH_SIZE,
    )


class SystemExceptionResponseSerializer(serializers.Serializer):
    ingested = serializers.IntegerField()
    ids = serializers.ListField(child=serializers.UUIDField())


class UserPrivateFileSerializer(serializers.ModelSerializer):
    download_url = serializers.SerializerMethodField()

    class Meta:
        model = UserPrivateFile
        fields = [
            "id",
            "category",
            "original_filename",
            "mime_type",
            "size_bytes",
            "sha256",
            "created_at",
            "download_url",
        ]
        read_only_fields = fields

    def get_download_url(self, obj: UserPrivateFile) -> str:
        return f"/terbet-api/v1/files/{obj.id}/download/"


class UserPrivateFileUploadSerializer(serializers.Serializer):
    file = serializers.FileField()
    category = serializers.ChoiceField(choices=UserPrivateFile.CATEGORY_CHOICES)


# --- Phase 6B: Real-Time Relay & Admin Dashboard Serializers ---

REALTIME_EVENT_TYPES = [
    "SESSION_STARTED",
    "TRIGGER_MET",
    "BET_PLACED",
    "BET_SETTLED",
    "TARGET_HIT",
    "STOP_LOSS_HIT",
    "DESYNC_PAUSED",
    "DOM_BREAK",
    "EMERGENCY_STOP",
]


class AdminLoginRequestSerializer(serializers.Serializer):
    username = serializers.CharField(max_length=150, required=False, allow_blank=True)
    email = serializers.EmailField(required=False, allow_blank=True)
    password = serializers.CharField(write_only=True, trim_whitespace=False)

    def validate(self, attrs):
        username = (attrs.get("username") or "").strip()
        email = (attrs.get("email") or "").strip()
        if not username and not email:
            raise serializers.ValidationError(
                {"username": "Either username or email is required."}
            )
        attrs["username"] = username
        attrs["email"] = email
        return attrs


class AdminLoginResponseSerializer(serializers.Serializer):
    access = serializers.CharField()
    refresh = serializers.CharField()
    user = UserMeResponseSerializer()


class RealtimeTokenRequestSerializer(serializers.Serializer):
    device_uuid = serializers.CharField(max_length=64, required=False, allow_blank=True)
    exchange = serializers.BooleanField(required=False, default=False)


class RealtimeHeartbeatRequestSerializer(serializers.Serializer):
    device_uuid = serializers.CharField(max_length=64)
    status = serializers.ChoiceField(
        choices=[c[0] for c in BotLiveSession.STATUS_CHOICES],
        required=False,
        default="RUNNING",
    )
    provider_id = serializers.CharField(max_length=64, required=False, allow_blank=True, default="")
    game_id = serializers.CharField(max_length=64, required=False, allow_blank=True, default="")
    strategy_name = serializers.CharField(max_length=128, required=False, allow_blank=True, default="")
    execution_mode = serializers.ChoiceField(
        choices=["REAL", "PAPER"],
        required=False,
        default="PAPER",
    )
    current_step = serializers.IntegerField(min_value=0, max_value=100, required=False, default=1)
    max_steps = serializers.IntegerField(min_value=1, max_value=100, required=False, default=6)
    live_balance = serializers.DecimalField(max_digits=14, decimal_places=2, required=False, default=0)
    session_profit = serializers.DecimalField(max_digits=14, decimal_places=2, required=False, default=0)
    open_tabs_count = serializers.IntegerField(min_value=0, max_value=50, required=False, default=0)
    active_tab_title = serializers.CharField(max_length=128, required=False, allow_blank=True, default="")
    is_running = serializers.BooleanField(required=False)
    last_event_text = serializers.CharField(max_length=255, required=False, allow_blank=True, default="")


class RealtimeEventRequestSerializer(serializers.Serializer):
    device_uuid = serializers.CharField(max_length=64)
    event_type = serializers.ChoiceField(choices=REALTIME_EVENT_TYPES)
    status = serializers.ChoiceField(
        choices=[c[0] for c in BotLiveSession.STATUS_CHOICES],
        required=False,
    )
    provider_id = serializers.CharField(max_length=64, required=False, allow_blank=True, default="")
    game_id = serializers.CharField(max_length=64, required=False, allow_blank=True, default="")
    strategy_name = serializers.CharField(max_length=128, required=False, allow_blank=True, default="")
    execution_mode = serializers.ChoiceField(
        choices=["REAL", "PAPER"],
        required=False,
    )
    live_balance = serializers.DecimalField(max_digits=14, decimal_places=2, required=False)
    session_profit = serializers.DecimalField(max_digits=14, decimal_places=2, required=False)
    message = serializers.CharField(max_length=255, required=False, allow_blank=True, default="")
    metadata = serializers.DictField(required=False, default=dict)


class BotLiveSessionSerializer(serializers.ModelSerializer):
    user_id = serializers.IntegerField(source="user.id", read_only=True)
    username = serializers.CharField(source="user.username", read_only=True)
    email = serializers.EmailField(source="user.email", read_only=True)
    device_uuid = serializers.CharField(source="device.device_uuid", read_only=True)
    device_model = serializers.CharField(source="device.device_model", read_only=True)
    android_version = serializers.CharField(source="device.android_version", read_only=True)
    app_version_code = serializers.IntegerField(source="device.app_version_code", read_only=True)
    subscription_status = serializers.SerializerMethodField()
    plan_name = serializers.SerializerMethodField()

    class Meta:
        model = BotLiveSession
        fields = [
            "id",
            "user_id",
            "username",
            "email",
            "device_uuid",
            "device_model",
            "android_version",
            "app_version_code",
            "subscription_status",
            "plan_name",
            "status",
            "provider_id",
            "game_id",
            "strategy_name",
            "execution_mode",
            "current_step",
            "max_steps",
            "live_balance",
            "session_profit",
            "open_tabs_count",
            "last_event_text",
            "last_heartbeat_at",
        ]
        read_only_fields = fields

    def get_subscription_status(self, obj: BotLiveSession) -> str:
        sub = getattr(obj.user, "subscription", None)
        return sub.status if sub else "NONE"

    def get_plan_name(self, obj: BotLiveSession) -> str:
        sub = getattr(obj.user, "subscription", None)
        return sub.plan.name if sub and sub.plan else "No Plan"


class RemoteCommandRequestSerializer(serializers.Serializer):
    command = serializers.ChoiceField(
        choices=[c[0] for c in RemoteCommandLog.COMMAND_CHOICES]
    )
    payload_json = serializers.DictField(required=False, default=dict)


class RemoteCommandLogSerializer(serializers.ModelSerializer):
    issued_by_username = serializers.SerializerMethodField()
    device_uuid = serializers.CharField(source="target_device.device_uuid", read_only=True)

    class Meta:
        model = RemoteCommandLog
        fields = [
            "id",
            "issued_by_username",
            "device_uuid",
            "command",
            "payload_json",
            "acknowledged",
            "created_at",
        ]
        read_only_fields = fields

    def get_issued_by_username(self, obj: RemoteCommandLog) -> str:
        return obj.issued_by.username if obj.issued_by else "system"
