# Generated for Django 5.2 LTS (Multi-Tab Orchestrator, Portfolio Pacing, Hard AI Ceilings & Live Per-Tab Telemetry)

from decimal import Decimal

from django.conf import settings
from django.db import migrations, models
import django.db.models.deletion


class Migration(migrations.Migration):

    dependencies = [
        ("api", "0006_alter_aipromptconfig_vision_navigator_fallback_and_more"),
        migrations.swappable_dependency(settings.AUTH_USER_MODEL),
    ]

    operations = [
        migrations.CreateModel(
            name="UserOrchestratorConfig",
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
                    "arbitration_mode",
                    models.CharField(
                        choices=[
                            ("PARALLEL_PER_WALLET", "Parallel Per Wallet"),
                            ("HYBRID_STEP_HANDOVER", "Hybrid Step Handover"),
                            ("STRICT_SINGLE_MUTEX", "Strict Single Mutex"),
                        ],
                        default="PARALLEL_PER_WALLET",
                        max_length=32,
                    ),
                ),
                ("max_concurrent_active_tabs", models.PositiveSmallIntegerField(default=3)),
                ("deep_ladder_safety_enabled", models.BooleanField(default=True)),
                ("max_concurrent_deep_ladders", models.PositiveSmallIntegerField(default=2)),
                ("deep_ladder_step_threshold", models.PositiveSmallIntegerField(default=4)),
                ("dispatch_jitter_min_ms", models.PositiveIntegerField(default=50)),
                ("dispatch_jitter_max_ms", models.PositiveIntegerField(default=150)),
                ("signal_expiry_rounds", models.PositiveSmallIntegerField(default=1)),
                (
                    "fleet_daily_profit_target",
                    models.DecimalField(
                        decimal_places=2,
                        default=Decimal("5000.00"),
                        max_digits=14,
                    ),
                ),
                (
                    "fleet_daily_stop_loss",
                    models.DecimalField(
                        decimal_places=2,
                        default=Decimal("37000.00"),
                        max_digits=14,
                    ),
                ),
                ("slice_lock_enabled", models.BooleanField(default=True)),
                ("rebalance_on_account_stop", models.BooleanField(default=False)),
                ("session_pacing_enabled", models.BooleanField(default=False)),
                ("session_pacing_splits_json", models.JSONField(blank=True, default=list)),
                ("inter_session_cooldown_minutes", models.PositiveSmallIntegerField(default=45)),
                ("max_steps_ceiling", models.PositiveSmallIntegerField(default=6)),
                (
                    "max_base_stake",
                    models.DecimalField(
                        decimal_places=2,
                        default=Decimal("200.00"),
                        max_digits=12,
                    ),
                ),
                (
                    "max_account_daily_stop_loss",
                    models.DecimalField(
                        decimal_places=2,
                        default=Decimal("18500.00"),
                        max_digits=14,
                    ),
                ),
                (
                    "max_fleet_daily_stop_loss",
                    models.DecimalField(
                        decimal_places=2,
                        default=Decimal("37000.00"),
                        max_digits=14,
                    ),
                ),
                (
                    "max_single_bet_cap",
                    models.DecimalField(
                        blank=True,
                        decimal_places=2,
                        default=Decimal("15000.00"),
                        max_digits=14,
                        null=True,
                    ),
                ),
                ("updated_at_ms", models.BigIntegerField(default=0)),
                ("updated_at", models.DateTimeField(auto_now=True)),
                (
                    "user",
                    models.OneToOneField(
                        on_delete=django.db.models.deletion.CASCADE,
                        related_name="orchestrator_config",
                        to=settings.AUTH_USER_MODEL,
                    ),
                ),
            ],
            options={
                "verbose_name": "User orchestrator config",
                "verbose_name_plural": "User orchestrator configs",
            },
        ),
        migrations.AddField(
            model_name="cloudstrategy",
            name="progression_mode",
            field=models.CharField(
                choices=[
                    ("UNIFORM_MULTIPLIER", "Uniform Multiplier"),
                    ("BREAK_EVEN_EXACT", "Break-Even Exact"),
                    ("ASYMMETRIC_SPLIT", "Asymmetric Split"),
                    ("CUSTOM_STEP_TABLE", "Custom Step Table"),
                ],
                default="UNIFORM_MULTIPLIER",
                max_length=32,
            ),
        ),
        migrations.AddField(
            model_name="cloudstrategy",
            name="bet_panel_index",
            field=models.PositiveSmallIntegerField(default=1),
        ),
        migrations.AddField(
            model_name="cloudstrategy",
            name="cold_pause_enabled",
            field=models.BooleanField(default=True),
        ),
        migrations.AddField(
            model_name="cloudstrategy",
            name="cold_pause_after_step",
            field=models.PositiveSmallIntegerField(default=3),
        ),
        migrations.AddField(
            model_name="cloudtarget",
            name="title",
            field=models.CharField(blank=True, default="", max_length=128),
        ),
        migrations.AddField(
            model_name="cloudtarget",
            name="slice_lock_enabled",
            field=models.BooleanField(default=True),
        ),
        migrations.AddField(
            model_name="cloudtarget",
            name="rebalance_on_account_stop",
            field=models.BooleanField(default=False),
        ),
        migrations.AddField(
            model_name="cloudtarget",
            name="session_pacing_enabled",
            field=models.BooleanField(default=False),
        ),
        migrations.AddField(
            model_name="cloudtarget",
            name="inter_session_cooldown_minutes",
            field=models.PositiveSmallIntegerField(default=45),
        ),
        migrations.AddField(
            model_name="cloudtargetsplit",
            name="reference_wallet",
            field=models.DecimalField(
                decimal_places=2,
                default=Decimal("50000.00"),
                max_digits=14,
            ),
        ),
        migrations.AddField(
            model_name="cloudtargetsplit",
            name="account_daily_stop_loss",
            field=models.DecimalField(
                decimal_places=2,
                default=Decimal("18500.00"),
                max_digits=14,
            ),
        ),
        migrations.AddField(
            model_name="cloudtargetsplit",
            name="is_slice_locked",
            field=models.BooleanField(default=False),
        ),
        migrations.AddField(
            model_name="botlivesession",
            name="arbitration_mode",
            field=models.CharField(
                blank=True,
                default="PARALLEL_PER_WALLET",
                max_length=32,
            ),
        ),
        migrations.AddField(
            model_name="botlivesession",
            name="fleet_pnl",
            field=models.DecimalField(
                decimal_places=2,
                default=Decimal("0.00"),
                max_digits=14,
            ),
        ),
        migrations.AddField(
            model_name="botlivesession",
            name="fleet_stop_loss_remaining",
            field=models.DecimalField(
                decimal_places=2,
                default=Decimal("37000.00"),
                max_digits=14,
            ),
        ),
        migrations.AddField(
            model_name="botlivesession",
            name="tab_summaries_json",
            field=models.JSONField(blank=True, default=list),
        ),
        migrations.AlterField(
            model_name="remotecommandlog",
            name="command",
            field=models.CharField(
                choices=[
                    ("REMOTE_PAUSE", "Remote Pause"),
                    ("REMOTE_EMERGENCY_STOP", "Remote Emergency Stop"),
                    ("PAUSE_SINGLE_TAB", "Pause Single Tab"),
                    ("RESET_TAB_STEP", "Reset Tab Step"),
                    ("FORCE_FLEET_PAUSE", "Force Fleet Pause"),
                    ("PUSH_OTA_SELECTOR", "Push OTA Selector"),
                    ("FORCE_LOGOUT", "Force Logout"),
                ],
                max_length=32,
            ),
        ),
    ]
