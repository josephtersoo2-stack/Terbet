# Generated for Django 5.2 LTS (Phase 6C)

from decimal import Decimal
import uuid

from django.conf import settings
from django.db import migrations, models
import django.db.models.deletion


class Migration(migrations.Migration):

    dependencies = [
        ("api", "0002_phase6b_realtime_and_strategy_plural"),
        migrations.swappable_dependency(settings.AUTH_USER_MODEL),
    ]

    operations = [
        migrations.CreateModel(
            name="AiPromptConfig",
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
                ("name", models.CharField(default="default", max_length=64, unique=True)),
                ("is_active", models.BooleanField(db_index=True, default=True)),
                (
                    "fast_decision_primary",
                    models.CharField(default="google:gemini-2.5-flash", max_length=128),
                ),
                (
                    "fast_decision_fallback",
                    models.CharField(
                        default="openrouter:google/gemini-2.5-flash",
                        max_length=128,
                    ),
                ),
                (
                    "vision_navigator_primary",
                    models.CharField(default="google:gemini-2.5-flash", max_length=128),
                ),
                (
                    "vision_navigator_fallback",
                    models.CharField(
                        default="openrouter:google/gemini-2.5-flash",
                        max_length=128,
                    ),
                ),
                (
                    "planner_primary",
                    models.CharField(default="google:gemini-2.5-pro", max_length=128),
                ),
                (
                    "planner_fallback",
                    models.CharField(
                        default="openrouter:google/gemini-2.5-pro",
                        max_length=128,
                    ),
                ),
                (
                    "planner_system_prompt",
                    models.TextField(
                        default=(
                            "You are TerBet's risk-first portfolio planner. Propose realistic, bankroll-safe "
                            "daily targets and game splits using only the subscriber's available strategies "
                            "and wallets. Never exceed the configured maximum wallet risk percentage."
                        ),
                    ),
                ),
                (
                    "decision_system_prompt",
                    models.TextField(
                        default=(
                            "You are TerBet's mid-game strategy orchestrator. Analyze open tabs, recent "
                            "crash multipliers, episodic memory, and user steering notes to choose the safest "
                            "next MidGameAction. Prefer HOLD over unnecessary tab switching."
                        ),
                    ),
                ),
                (
                    "vision_system_prompt",
                    models.TextField(
                        default=(
                            "You are TerBet's visual lobby navigator. Inspect the screenshot to reach the "
                            "requested crash game or dismiss promo popups. Return normalized 0..1000 "
                            "coordinates and abort immediately if login or captcha is required."
                        ),
                    ),
                ),
                (
                    "min_dwell_rounds_before_switch",
                    models.PositiveSmallIntegerField(default=10),
                ),
                (
                    "max_wallet_risk_percent",
                    models.PositiveSmallIntegerField(default=30),
                ),
                ("updated_at", models.DateTimeField(auto_now=True)),
            ],
            options={
                "verbose_name": "AI prompt config",
                "verbose_name_plural": "AI prompt configs",
            },
        ),
        migrations.CreateModel(
            name="AiDecisionLog",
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
                    "task_type",
                    models.CharField(
                        choices=[
                            ("PLAN", "Goal Planner"),
                            ("DECIDE", "Mid-Game Decision"),
                            ("VISION", "Vision Navigator"),
                            ("CHAT", "Agent Chat"),
                        ],
                        db_index=True,
                        max_length=16,
                    ),
                ),
                ("model_used", models.CharField(max_length=128)),
                ("input_summary_json", models.JSONField(default=dict)),
                ("raw_action_json", models.JSONField(default=dict)),
                ("final_action_json", models.JSONField(default=dict)),
                (
                    "was_blocked_by_risk_policy",
                    models.BooleanField(db_index=True, default=False),
                ),
                (
                    "risk_block_reason",
                    models.CharField(blank=True, default="", max_length=255),
                ),
                ("prompt_tokens", models.PositiveIntegerField(default=0)),
                ("completion_tokens", models.PositiveIntegerField(default=0)),
                (
                    "estimated_cost_usd",
                    models.DecimalField(
                        decimal_places=6,
                        default=Decimal("0.000000"),
                        max_digits=10,
                    ),
                ),
                ("latency_ms", models.PositiveIntegerField(default=0)),
                ("created_at", models.DateTimeField(auto_now_add=True, db_index=True)),
                (
                    "user",
                    models.ForeignKey(
                        on_delete=django.db.models.deletion.CASCADE,
                        related_name="ai_logs",
                        to=settings.AUTH_USER_MODEL,
                    ),
                ),
            ],
            options={
                "verbose_name": "AI decision log",
                "verbose_name_plural": "AI decision logs",
            },
        ),
        migrations.CreateModel(
            name="AiEpisodicMemory",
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
                ("tab_id", models.CharField(blank=True, default="", max_length=64)),
                ("action_command", models.CharField(max_length=32)),
                ("reason", models.CharField(max_length=255)),
                (
                    "outcome_pnl_ngn",
                    models.DecimalField(
                        blank=True,
                        decimal_places=2,
                        max_digits=14,
                        null=True,
                    ),
                ),
                ("rounds_elapsed_after", models.PositiveIntegerField(default=0)),
                ("created_at", models.DateTimeField(auto_now_add=True, db_index=True)),
                (
                    "user",
                    models.ForeignKey(
                        on_delete=django.db.models.deletion.CASCADE,
                        related_name="ai_memories",
                        to=settings.AUTH_USER_MODEL,
                    ),
                ),
            ],
            options={
                "verbose_name": "AI episodic memory",
                "verbose_name_plural": "AI episodic memories",
            },
        ),
    ]
