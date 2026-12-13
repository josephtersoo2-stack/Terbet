# Generated for Django 5.2 LTS (Pin Vision Navigator defaults to Gemini 3.8 Flash)

from django.db import migrations, models


class Migration(migrations.Migration):

    dependencies = [
        ("api", "0005_app_client_config"),
    ]

    operations = [
        migrations.AlterField(
            model_name="aipromptconfig",
            name="vision_navigator_fallback",
            field=models.CharField(
                default="google:gemini-flash-latest",
                max_length=128,
            ),
        ),
        migrations.AlterField(
            model_name="aipromptconfig",
            name="vision_navigator_free_fallback",
            field=models.CharField(
                blank=True,
                default="google:gemini-3.8-flash",
                max_length=128,
            ),
        ),
        migrations.AlterField(
            model_name="aipromptconfig",
            name="vision_navigator_primary",
            field=models.CharField(
                default="google:gemini-3.8-flash",
                max_length=128,
            ),
        ),
    ]
