# Generated for Django 5.2 LTS

from decimal import Decimal
import uuid

from django.conf import settings
from django.db import migrations, models
import django.db.models.deletion
import django.utils.timezone


class Migration(migrations.Migration):

    initial = True

    dependencies = [
        migrations.swappable_dependency(settings.AUTH_USER_MODEL),
    ]

    operations = [
        migrations.CreateModel(
            name="AppRelease",
            fields=[
                (
                    "id",
                    models.BigAutoField(
                        auto_created=True,
                        primary_key=True,
                        serialize=False,
                        verbose_name="ID",
                    ),
                ),
                ("version_code", models.PositiveIntegerField(unique=True)),
                ("version_name", models.CharField(max_length=32)),
                ("apk_download_url", models.URLField(max_length=512)),
                ("apk_sha256", models.CharField(max_length=64)),
                ("is_mandatory", models.BooleanField(default=False)),
                ("changelog", models.TextField(blank=True, default="")),
                ("is_active", models.BooleanField(default=True)),
                ("created_at", models.DateTimeField(auto_now_add=True)),
            ],
        ),
        migrations.CreateModel(
            name="OtaSelector",
            fields=[
                (
                    "id",
                    models.BigAutoField(
                        auto_created=True,
                        primary_key=True,
                        serialize=False,
                        verbose_name="ID",
                    ),
                ),
                ("config_version", models.CharField(max_length=32, unique=True)),
                ("min_app_version_code", models.PositiveIntegerField(default=1)),
                ("payload_json", models.JSONField()),
                ("sha256", models.CharField(editable=False, max_length=64)),
                ("is_active", models.BooleanField(db_index=True, default=False)),
                ("notes", models.TextField(blank=True, default="")),
                ("updated_at", models.DateTimeField(auto_now=True)),
            ],
        ),
        migrations.CreateModel(
            name="SubscriptionPlan",
            fields=[
                (
                    "id",
                    models.UUIDField(
                        default=uuid.uuid4,
                        editable=False,
                        primary_key=True,
                        serialize=False,
                    ),
                ),
                ("name", models.CharField(max_length=64, unique=True)),
                (
                    "monthly_price_ngn",
                    models.DecimalField(
                        decimal_places=2,
                        default=Decimal("0.00"),
                        max_digits=12,
                    ),
                ),
                ("max_devices", models.PositiveSmallIntegerField(default=1)),
                ("ai_daily_call_limit", models.PositiveIntegerField(default=100)),
                (
                    "daily_usd_cap_per_user",
                    models.DecimalField(
                        decimal_places=4,
                        default=Decimal("0.5000"),
                        max_digits=6,
                    ),
                ),
                ("is_active", models.BooleanField(default=True)),
            ],
        ),
        migrations.CreateModel(
            name="CloudSportsbook",
            fields=[
                (
                    "id",
                    models.CharField(max_length=64, primary_key=True, serialize=False),
                ),
                ("provider_id", models.CharField(max_length=64)),
                ("name", models.CharField(max_length=128)),
                ("base_url", models.URLField(max_length=512)),
                ("is_custom", models.BooleanField(default=False)),
                ("updated_at", models.BigIntegerField()),
                (
                    "user",
                    models.ForeignKey(
                        on_delete=django.db.models.deletion.CASCADE,
                        related_name="sportsbooks",
                        to=settings.AUTH_USER_MODEL,
                    ),
                ),
            ],
        ),
        migrations.CreateModel(
            name="CloudStrategy",
            fields=[
                (
                    "id",
                    models.CharField(max_length=64, primary_key=True, serialize=False),
                ),
                ("name", models.CharField(max_length=128)),
                ("strategy_type", models.CharField(max_length=32)),
                ("config_json", models.JSONField()),
                ("is_deleted", models.BooleanField(default=False)),
                ("updated_at", models.BigIntegerField(db_index=True)),
                (
                    "user",
                    models.ForeignKey(
                        on_delete=django.db.models.deletion.CASCADE,
                        related_name="strategies",
                        to=settings.AUTH_USER_MODEL,
                    ),
                ),
            ],
        ),
        migrations.CreateModel(
            name="CloudTarget",
            fields=[
                (
                    "id",
                    models.CharField(max_length=64, primary_key=True, serialize=False),
                ),
                ("timeframe", models.CharField(db_index=True, max_length=16)),
                (
                    "target_amount",
                    models.DecimalField(decimal_places=2, max_digits=14),
                ),
                (
                    "current_amount",
                    models.DecimalField(
                        decimal_places=2,
                        default=Decimal("0.00"),
                        max_digits=14,
                    ),
                ),
                (
                    "global_stop_loss",
                    models.DecimalField(decimal_places=2, max_digits=14),
                ),
                ("start_time", models.BigIntegerField()),
                ("end_time", models.BigIntegerField()),
                ("status", models.CharField(default="ACTIVE", max_length=16)),
                ("updated_at", models.BigIntegerField(db_index=True)),
                (
                    "user",
                    models.ForeignKey(
                        on_delete=django.db.models.deletion.CASCADE,
                        related_name="targets",
                        to=settings.AUTH_USER_MODEL,
                    ),
                ),
            ],
        ),
        migrations.CreateModel(
            name="CloudTargetSplit",
            fields=[
                (
                    "id",
                    models.CharField(max_length=64, primary_key=True, serialize=False),
                ),
                ("provider_id", models.CharField(max_length=64)),
                ("game_id", models.CharField(max_length=64)),
                (
                    "allocated_amount",
                    models.DecimalField(decimal_places=2, max_digits=14),
                ),
                (
                    "current_amount",
                    models.DecimalField(
                        decimal_places=2,
                        default=Decimal("0.00"),
                        max_digits=14,
                    ),
                ),
                ("strategy_id", models.CharField(max_length=64)),
                ("status", models.CharField(default="WAITING", max_length=16)),
                ("auto_lock_on_hit", models.BooleanField(default=True)),
                ("updated_at", models.BigIntegerField()),
                (
                    "target",
                    models.ForeignKey(
                        on_delete=django.db.models.deletion.CASCADE,
                        related_name="splits",
                        to="api.cloudtarget",
                    ),
                ),
                (
                    "user",
                    models.ForeignKey(
                        on_delete=django.db.models.deletion.CASCADE,
                        related_name="target_splits",
                        to=settings.AUTH_USER_MODEL,
                    ),
                ),
            ],
        ),
        migrations.CreateModel(
            name="SystemException",
            fields=[
                (
                    "id",
                    models.UUIDField(
                        default=uuid.uuid4,
                        editable=False,
                        primary_key=True,
                        serialize=False,
                    ),
                ),
                ("device_uuid", models.CharField(db_index=True, max_length=64)),
                ("error_type", models.CharField(db_index=True, max_length=32)),
                ("provider_id", models.CharField(blank=True, default="", max_length=64)),
                ("game_id", models.CharField(blank=True, default="", max_length=64)),
                ("app_version", models.CharField(blank=True, default="", max_length=32)),
                ("message", models.TextField()),
                ("diagnostic_json", models.JSONField(blank=True, null=True)),
                ("created_at", models.DateTimeField(auto_now_add=True, db_index=True)),
                (
                    "user",
                    models.ForeignKey(
                        blank=True,
                        null=True,
                        on_delete=django.db.models.deletion.SET_NULL,
                        to=settings.AUTH_USER_MODEL,
                    ),
                ),
            ],
        ),
        migrations.CreateModel(
            name="UserPrivateFile",
            fields=[
                (
                    "id",
                    models.UUIDField(
                        default=uuid.uuid4,
                        editable=False,
                        primary_key=True,
                        serialize=False,
                    ),
                ),
                (
                    "category",
                    models.CharField(
                        choices=[
                            ("CSV_EXPORT", "CSV Ledger Export"),
                            ("STRATEGY_BACKUP", "Encrypted Strategy Backup"),
                            ("DOM_DUMP", "DOM / Crash Diagnostic Dump"),
                        ],
                        db_index=True,
                        max_length=32,
                    ),
                ),
                ("original_filename", models.CharField(max_length=255)),
                ("relative_path", models.CharField(max_length=512, unique=True)),
                ("mime_type", models.CharField(max_length=128)),
                ("size_bytes", models.PositiveBigIntegerField()),
                ("sha256", models.CharField(max_length=64)),
                ("created_at", models.DateTimeField(auto_now_add=True)),
                (
                    "user",
                    models.ForeignKey(
                        on_delete=django.db.models.deletion.CASCADE,
                        related_name="private_files",
                        to=settings.AUTH_USER_MODEL,
                    ),
                ),
            ],
        ),
        migrations.CreateModel(
            name="UserProfile",
            fields=[
                (
                    "id",
                    models.BigAutoField(
                        auto_created=True,
                        primary_key=True,
                        serialize=False,
                        verbose_name="ID",
                    ),
                ),
                ("phone_number", models.CharField(blank=True, default="", max_length=32)),
                ("ai_calls_used_today", models.PositiveIntegerField(default=0)),
                (
                    "ai_calls_reset_date",
                    models.DateField(default=django.utils.timezone.localdate),
                ),
                ("notes", models.TextField(blank=True, default="")),
                ("created_at", models.DateTimeField(auto_now_add=True)),
                ("updated_at", models.DateTimeField(auto_now=True)),
                (
                    "user",
                    models.OneToOneField(
                        on_delete=django.db.models.deletion.CASCADE,
                        related_name="profile",
                        to=settings.AUTH_USER_MODEL,
                    ),
                ),
            ],
        ),
        migrations.CreateModel(
            name="UserSubscription",
            fields=[
                (
                    "id",
                    models.BigAutoField(
                        auto_created=True,
                        primary_key=True,
                        serialize=False,
                        verbose_name="ID",
                    ),
                ),
                (
                    "status",
                    models.CharField(
                        choices=[
                            ("ACTIVE", "Active"),
                            ("GRACE_PERIOD", "Grace Period"),
                            ("EXPIRED", "Expired"),
                            ("SUSPENDED", "Suspended"),
                        ],
                        db_index=True,
                        default="ACTIVE",
                        max_length=16,
                    ),
                ),
                (
                    "current_period_start",
                    models.DateTimeField(default=django.utils.timezone.now),
                ),
                ("current_period_end", models.DateTimeField(db_index=True)),
                (
                    "paystack_customer_code",
                    models.CharField(blank=True, default="", max_length=64),
                ),
                (
                    "paystack_subscription_code",
                    models.CharField(blank=True, default="", max_length=64),
                ),
                ("updated_at", models.DateTimeField(auto_now=True)),
                (
                    "plan",
                    models.ForeignKey(
                        on_delete=django.db.models.deletion.PROTECT,
                        to="api.subscriptionplan",
                    ),
                ),
                (
                    "user",
                    models.OneToOneField(
                        on_delete=django.db.models.deletion.CASCADE,
                        related_name="subscription",
                        to=settings.AUTH_USER_MODEL,
                    ),
                ),
            ],
        ),
        migrations.CreateModel(
            name="CloudBetLedger",
            fields=[
                (
                    "id",
                    models.CharField(max_length=64, primary_key=True, serialize=False),
                ),
                ("tab_id", models.CharField(max_length=64)),
                ("provider_id", models.CharField(db_index=True, max_length=64)),
                ("game_id", models.CharField(db_index=True, max_length=64)),
                ("strategy_id", models.CharField(max_length=64)),
                ("strategy_name", models.CharField(max_length=128)),
                (
                    "target_split_id",
                    models.CharField(blank=True, max_length=64, null=True),
                ),
                ("execution_mode", models.CharField(db_index=True, max_length=8)),
                ("timestamp", models.BigIntegerField(db_index=True)),
                ("stake", models.DecimalField(decimal_places=2, max_digits=14)),
                ("target_odds", models.DecimalField(decimal_places=2, max_digits=10)),
                (
                    "crash_multiplier",
                    models.DecimalField(decimal_places=2, max_digits=10),
                ),
                ("result", models.CharField(max_length=8)),
                ("pnl", models.DecimalField(decimal_places=2, max_digits=14)),
                (
                    "balance_after",
                    models.DecimalField(decimal_places=2, max_digits=14),
                ),
                ("martingale_step", models.PositiveSmallIntegerField(default=1)),
                (
                    "user",
                    models.ForeignKey(
                        on_delete=django.db.models.deletion.CASCADE,
                        related_name="bet_ledger",
                        to=settings.AUTH_USER_MODEL,
                    ),
                ),
            ],
            options={
                "indexes": [
                    models.Index(
                        fields=["user", "execution_mode", "timestamp"],
                        name="idx_ledger_user_mode_ts",
                    ),
                ],
            },
        ),
        migrations.CreateModel(
            name="UserDevice",
            fields=[
                (
                    "id",
                    models.UUIDField(
                        default=uuid.uuid4,
                        editable=False,
                        primary_key=True,
                        serialize=False,
                    ),
                ),
                ("device_uuid", models.CharField(db_index=True, max_length=64)),
                ("device_model", models.CharField(blank=True, default="", max_length=128)),
                (
                    "android_version",
                    models.CharField(blank=True, default="", max_length=32),
                ),
                ("app_version_code", models.PositiveIntegerField(default=1)),
                ("is_active", models.BooleanField(default=True)),
                ("last_active_at", models.DateTimeField(auto_now=True)),
                ("created_at", models.DateTimeField(auto_now_add=True)),
                (
                    "user",
                    models.ForeignKey(
                        on_delete=django.db.models.deletion.CASCADE,
                        related_name="devices",
                        to=settings.AUTH_USER_MODEL,
                    ),
                ),
            ],
            options={
                "unique_together": {("user", "device_uuid")},
            },
        ),
    ]
