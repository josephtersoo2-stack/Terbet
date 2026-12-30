# Generated for WorkerFleetPolicy.auto_cashout_multiplier

from decimal import Decimal
from django.db import migrations, models


class Migration(migrations.Migration):

    dependencies = [
        ("worker_fleet", "0005_add_tab_telemetry_json"),
    ]

    operations = [
        migrations.AddField(
            model_name="workerfleetpolicy",
            name="auto_cashout_multiplier",
            field=models.DecimalField(decimal_places=2, default=Decimal("1.50"), max_digits=10),
        ),
    ]
