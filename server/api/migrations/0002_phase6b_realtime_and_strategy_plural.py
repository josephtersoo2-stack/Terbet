# Generated for Django 5.2 LTS (Phase 6B)

from decimal import Decimal
import uuid

from django.conf import settings
from django.db import migrations, models
import django.db.models.deletion


class Migration(migrations.Migration):

    dependencies = [
        ("api", "0001_initial"),
        migrations.swappable_dependency(settings.AUTH_USER_MODEL),
    ]

    operations = [
        migrations.AlterModelOptions(
            name="cloudstrategy",
            options={"verbose_name_plural": "Cloud strategies"},
        ),
        migrations.CreateModel(
            name="BotLiveSession",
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
                            ("ONLINE_IDLE", "Online (Idle)"),
                            ("RUNNING", "Running"),
                            ("PAUSED", "Paused"),
                            ("DESYNC_HOLD", "Desync Hold"),
                            ("ERROR", "Error"),
                            ("OFFLINE", "Offline"),
                        ],
                        db_index=True,
                        default="OFFLINE",
                        max_length=16,
                    ),
                ),
                ("provider_id", models.CharField(blank=True, default="", max_length=64)),
                ("game_id", models.CharField(blank=True, default="", max_length=64)),
                (
                    "strategy_name",
                    models.CharField(blank=True, default="", max_length=128),
                ),
                ("execution_mode", models.CharField(default="PAPER", max_length=8)),
                ("current_step", models.PositiveSmallIntegerField(default=1)),
                ("max_steps", models.PositiveSmallIntegerField(default=6)),
                (
                    "live_balance",
                    models.DecimalField(
                        decimal_places=2,
                        default=Decimal("0.00"),
                        max_digits=14,
                    ),
                ),
                (
                    "session_profit",
                    models.DecimalField(
                        decimal_places=2,
                        default=Decimal("0.00"),
                        max_digits=14,
                    ),
                ),
                ("open_tabs_count", models.PositiveSmallIntegerField(default=0)),
                (
                    "last_event_text",
                    models.CharField(blank=True, default="", max_length=255),
                ),
                ("last_heartbeat_at", models.DateTimeField(auto_now=True, db_index=True)),
                (
                    "device",
                    models.OneToOneField(
                        on_delete=django.db.models.deletion.CASCADE,
                        related_name="live_session",
                        to="api.userdevice",
                    ),
                ),
                (
                    "user",
                    models.ForeignKey(
                        on_delete=django.db.models.deletion.CASCADE,
                        related_name="live_sessions",
                        to=settings.AUTH_USER_MODEL,
                    ),
                ),
            ],
        ),
        migrations.CreateModel(
            name="RemoteCommandLog",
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
                    "command",
                    models.CharField(
                        choices=[
                            ("REMOTE_PAUSE", "Remote Pause"),
                            ("REMOTE_EMERGENCY_STOP", "Remote Emergency Stop"),
                            ("PUSH_OTA_SELECTOR", "Push OTA Selector"),
                            ("FORCE_LOGOUT", "Force Logout"),
                        ],
                        max_length=32,
                    ),
                ),
                ("payload_json", models.JSONField(blank=True, default=dict)),
                ("acknowledged", models.BooleanField(default=False)),
                ("created_at", models.DateTimeField(auto_now_add=True)),
                (
                    "issued_by",
                    models.ForeignKey(
                        blank=True,
                        null=True,
                        on_delete=django.db.models.deletion.SET_NULL,
                        related_name="issued_commands",
                        to=settings.AUTH_USER_MODEL,
                    ),
                ),
                (
                    "target_device",
                    models.ForeignKey(
                        on_delete=django.db.models.deletion.CASCADE,
                        related_name="remote_commands",
                        to="api.userdevice",
                    ),
                ),
            ],
        ),
    ]
