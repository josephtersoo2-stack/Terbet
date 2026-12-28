from django.apps import AppConfig


class WorkerFleetConfig(AppConfig):
    default_auto_field = "django.db.models.BigAutoField"
    name = "worker_fleet"
    verbose_name = "VPS Worker Fleet"
