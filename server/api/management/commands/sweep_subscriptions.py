from datetime import timedelta

from django.core.management.base import BaseCommand
from django.utils import timezone

from api.models import UserSubscription


class Command(BaseCommand):
    help = (
        "Sweep subscriptions: move elapsed ACTIVE subscriptions into GRACE_PERIOD "
        "and elapsed GRACE_PERIOD subscriptions into EXPIRED."
    )

    def add_arguments(self, parser):
        parser.add_argument(
            "--grace-days",
            type=int,
            default=3,
            help="Number of days granted when transitioning ACTIVE -> GRACE_PERIOD.",
        )

    def handle(self, *args, **options):
        grace_days = max(1, int(options["grace_days"]))
        now = timezone.now()

        expired_count = UserSubscription.objects.filter(
            status="GRACE_PERIOD",
            current_period_end__lt=now,
        ).update(status="EXPIRED", updated_at=now)

        grace_end = now + timedelta(days=grace_days)
        grace_count = UserSubscription.objects.filter(
            status="ACTIVE",
            current_period_end__lt=now,
        ).update(
            status="GRACE_PERIOD",
            current_period_end=grace_end,
            updated_at=now,
        )

        self.stdout.write(
            self.style.SUCCESS(
                f"Sweep complete: {grace_count} moved to GRACE_PERIOD (+{grace_days}d), "
                f"{expired_count} moved to EXPIRED."
            )
        )
