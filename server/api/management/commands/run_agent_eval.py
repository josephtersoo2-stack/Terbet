from django.core.management.base import BaseCommand

from terbet_agent.eval_replay import run_offline_eval_replay


class Command(BaseCommand):
    help = (
        "Replay historical CloudBetLedger windows (or synthetic crash fixtures) through "
        "MidGameDecisionAgent + HardRiskValidator using pydantic-evals."
    )

    def add_arguments(self, parser):
        parser.add_argument(
            "--limit",
            type=int,
            default=50,
            help="Maximum number of WorldStateSnapshot replay cases to evaluate (default: 50).",
        )
        parser.add_argument(
            "--dry-run",
            action="store_true",
            help="Use pydantic_ai TestModel offline at $0.00 API cost.",
        )

    def handle(self, *args, **options):
        limit = max(1, int(options["limit"]))
        dry_run = bool(options["dry_run"])
        summary = run_offline_eval_replay(limit=limit, dry_run=dry_run)
        self.stdout.write(summary.format_report())
