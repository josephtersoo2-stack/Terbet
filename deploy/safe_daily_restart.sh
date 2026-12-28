#!/usr/bin/env bash
set -euo pipefail

# Safe daily restart script (e.g., midnight Africa/Lagos cron for Chromium memory hygiene).
# Only restarts terbet-worker.service when ZERO open ladders and ZERO unresolved bets exist.
# Usage: bash deploy/safe_daily_restart.sh [--db /opt/terbet/data/worker.db] [--dry-run]

DB_PATH="/opt/terbet/data/worker.db"
DRY_RUN=0

while [[ $# -gt 0 ]]; do
  case "$1" in
    --db)
      DB_PATH="${2:-}"
      shift 2
      ;;
    --dry-run)
      DRY_RUN=1
      shift
      ;;
    *)
      echo "Unknown argument: $1" >&2
      exit 1
      ;;
  esac
done

if [[ ! -f "$DB_PATH" ]]; then
  echo "[safe_daily_restart] ERROR: SQLite database not found at '$DB_PATH'" >&2
  exit 1
fi

COUNTS="$(sqlite3 "$DB_PATH" "
SELECT
  (SELECT COUNT(*) FROM ladders WHERE status IN ('OPEN','IN_LADDER','ACTIVE','RECONCILIATION_REQUIRED'))
  || ':' ||
  (SELECT COUNT(*) FROM in_flight_bet_journal WHERE status IN ('PREPARED','SUBMITTING','UNKNOWN','RECONCILIATION_REQUIRED'));
")"

OPEN_LADDERS="${COUNTS%%:*}"
UNRESOLVED_BETS="${COUNTS##*:}"

if [[ "$OPEN_LADDERS" -ne 0 ]] || [[ "$UNRESOLVED_BETS" -ne 0 ]]; then
  echo "[safe_daily_restart] SKIPPED: active state detected (open_ladders=${OPEN_LADDERS}, unresolved_bets=${UNRESOLVED_BETS})."
  exit 0
fi

if [[ "$DRY_RUN" -eq 1 ]]; then
  echo "[safe_daily_restart] DRY-RUN: worker is idle (open_ladders=0, unresolved_bets=0); restart permitted."
  exit 0
fi

echo "[safe_daily_restart] Worker is idle; restarting terbet-worker.service..."
sudo systemctl restart terbet-worker.service
echo "[safe_daily_restart] Restart completed."
