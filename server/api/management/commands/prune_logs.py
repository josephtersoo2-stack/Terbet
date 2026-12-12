from datetime import timedelta

from django.core.management.base import BaseCommand
from django.utils import timezone

from api.models import SystemException


class Command(BaseCommand):
    help = "Prune SystemException telemetry records older than N days (default: 30)."

    def add_arguments(self, parser):
        parser.add_argument(
            "--days",
            type=int,
            default=30,
            help="Retention window in days (records older than this are deleted).",
        )

    def handle(self, *args, **options):
        days = max(1, int(options["days"]))
        cutoff = timezone.now() - timedelta(days=days)
        deleted_count, _ = SystemException.objects.filter(
            created_at__lt=cutoff
        ).delete()
        self.stdout.write(
            self.style.SUCCESS(
                f"Pruned {deleted_count} SystemException log(s) older than {days} day(s)."
            )
        )
