# Generated for Django 5.2 LTS (Phase 6C — TokenRouter & Free Models Support)

from django.db import migrations, models


class Migration(migrations.Migration):

    dependencies = [
        ("api", "0003_phase6c_ai_agent_models"),
    ]

    operations = [
        migrations.AddField(
            model_name="aipromptconfig",
            name="prefer_free_models",
            field=models.BooleanField(
                default=False,
                help_text="When enabled, route to the free fallback model first ($0.00) before paid providers.",
            ),
        ),
        migrations.AddField(
            model_name="aipromptconfig",
            name="fast_decision_free_fallback",
            field=models.CharField(
                blank=True,
                default="tokenrouter:z-ai/glm-5.3-free",
                max_length=128,
            ),
        ),
        migrations.AddField(
            model_name="aipromptconfig",
            name="vision_navigator_free_fallback",
            field=models.CharField(
                blank=True,
                default="openrouter:openrouter/free",
                max_length=128,
            ),
        ),
        migrations.AddField(
            model_name="aipromptconfig",
            name="planner_free_fallback",
            field=models.CharField(
                blank=True,
                default="tokenrouter:deepseek/deepseek-v4.1-flash-1017-free",
                max_length=128,
            ),
        ),
    ]
