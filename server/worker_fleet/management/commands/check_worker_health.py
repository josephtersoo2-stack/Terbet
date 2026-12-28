"""cPanel cron health check command sending deduplicated Telegram alerts."""

from __future__ import annotations

from datetime import timedelta
import json
import os
import urllib.request

from django.conf import settings
from django.core.management.base import BaseCommand
from django.utils import timezone

from worker_fleet.models import WorkerFleetPolicy, WorkerInstance

ALERT_STATES = frozenset(
    {
        "STALE_FEED",
        "AUTH_REQUIRED",
        "CONFIG_STALE",
        "RECONCILIATION_REQUIRED",
    }
)
DEFAULT_COOLDOWN_SEC = 600


def send_telegram_message(token: str, chat_id: str, text: str) -> None:
    """Send a Telegram Bot API message via stdlib urllib (strictly synchronous)."""
    url = f"https://api.telegram.org/bot{token}/sendMessage"
    data = json.dumps({"chat_id": chat_id, "text": text}).encode("utf-8")
    req = urllib.request.Request(
        url,
        data=data,
        method="POST",
        headers={"Content-Type": "application/json"},
    )
    with urllib.request.urlopen(req, timeout=10) as resp:
        resp.read()


class Command(BaseCommand):
    help = "Check VPS worker heartbeat age and tab halt states, sending deduplicated Telegram alerts."

    def add_arguments(self, parser):
        parser.add_argument(
            "--dry-run",
            action="store_true",
            help="Evaluate alerts and print them without calling Telegram Bot API.",
        )
        parser.add_argument(
            "--cooldown-sec",
            type=int,
            default=DEFAULT_COOLDOWN_SEC,
            help="Minimum seconds before resending an identical alert key.",
        )

    def handle(self, *args, **options):
        dry_run = bool(options["dry_run"])
        cooldown_sec = max(0, int(options["cooldown_sec"]))
        now = timezone.now()

        policy = WorkerFleetPolicy.get_active()
        offline_threshold_sec = policy.worker_offline_threshold_sec if policy else 45

        token = (getattr(settings, "TELEGRAM_BOT_TOKEN", "") or os.environ.get("TELEGRAM_BOT_TOKEN", "")).strip()
        chat_id = (getattr(settings, "TELEGRAM_CHAT_ID", "") or os.environ.get("TELEGRAM_CHAT_ID", "")).strip()

        workers = WorkerInstance.objects.prefetch_related("accounts").all()
        alerts_triggered = 0
        alerts_suppressed = 0

        for worker in workers:
            issues: list[str] = []
            keys: list[str] = []

            if worker.last_heartbeat_at is None:
                issues.append("never sent a heartbeat")
                keys.append("no_heartbeat")
                if worker.status != "OFFLINE":
                    worker.status = "OFFLINE"
                    worker.save(update_fields=["status", "updated_at"])
            else:
                age_sec = (now - worker.last_heartbeat_at).total_seconds()
                if age_sec > offline_threshold_sec:
                    issues.append(
                        f"heartbeat stale ({int(age_sec)}s > {offline_threshold_sec}s)"
                    )
                    keys.append("heartbeat_stale")
                    if worker.status != "OFFLINE":
                        worker.status = "OFFLINE"
                        worker.save(update_fields=["status", "updated_at"])

            for acc in worker.accounts.all():
                if acc.state in ALERT_STATES:
                    issues.append(f"{acc.provider} in {acc.state}")
                    keys.append(f"{acc.provider}:{acc.state}")

            if not issues:
                continue

            alert_key = "|".join(sorted(keys))[:191]
            in_cooldown = (
                worker.last_alert_key == alert_key
                and worker.last_alert_sent_at is not None
                and (now - worker.last_alert_sent_at) < timedelta(seconds=cooldown_sec)
            )
            if in_cooldown:
                alerts_suppressed += 1
                self.stdout.write(
                    f"[SUPPRESSED] {worker.worker_id}: {alert_key} (cooldown {cooldown_sec}s)"
                )
                continue

            message = f"TerBet Worker Alert [{worker.worker_id}]: " + "; ".join(issues)
            if dry_run:
                self.stdout.write(f"[DRY-RUN ALERT] {message}")
            elif token and chat_id:
                send_telegram_message(token, chat_id, message)
                self.stdout.write(f"[SENT] {message}")
            else:
                self.stdout.write(f"[SKIPPED: Telegram env unset] {message}")

            worker.last_alert_key = alert_key
            worker.last_alert_sent_at = now
            worker.save(update_fields=["last_alert_key", "last_alert_sent_at", "updated_at"])
            alerts_triggered += 1

        self.stdout.write(
            f"Health check complete: triggered={alerts_triggered}, suppressed={alerts_suppressed}"
        )
