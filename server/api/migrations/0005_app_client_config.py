# Generated for Django 5.2 LTS (App Client Config — Remote Homepage Toggle)

from django.db import migrations, models


class Migration(migrations.Migration):

    dependencies = [
        ("api", "0004_phase6c_tokenrouter_free_models"),
    ]

    operations = [
        migrations.CreateModel(
            name="AppClientConfig",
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
                    "show_homepage_on_app",
                    models.BooleanField(
                        default=True,
                        help_text=(
                            "When enabled, displays the interactive TerBet Homepage in the Android app. "
                            "When disabled, the app opens straight into Sign In or the Trading Dashboard."
                        ),
                    ),
                ),
                (
                    "homepage_headline",
                    models.CharField(
                        default="Precision Autonomous Trading Desk",
                        help_text="Primary editorial headline shown on the Android app homepage.",
                        max_length=120,
                    ),
                ),
                (
                    "homepage_announcement",
                    models.CharField(
                        blank=True,
                        default="",
                        help_text="Optional short live ticker notice shown on the Android homepage.",
                        max_length=240,
                    ),
                ),
                ("updated_at", models.DateTimeField(auto_now=True)),
            ],
            options={
                "verbose_name": "App client config",
                "verbose_name_plural": "App client config",
            },
        ),
    ]
