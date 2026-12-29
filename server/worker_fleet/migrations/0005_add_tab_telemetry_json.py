# Generated for WorkerAccountState.tab_telemetry_json

from django.db import migrations, models


class Migration(migrations.Migration):

    dependencies = [
        ("worker_fleet", "0004_add_worker_login_session"),
    ]

    operations = [
        migrations.AddField(
            model_name="workeraccountstate",
            name="tab_telemetry_json",
            field=models.JSONField(blank=True, default=dict),
        ),
    ]
