#!/usr/bin/env python3
"""Standalone stdlib health verifier polled by GitHub Actions after VPS deploy."""

from __future__ import annotations

import argparse
import json
import os
import sys
import time
import urllib.error
import urllib.request


def check_once(url: str, token: str, expected_commit: str) -> tuple[bool, str]:
    req = urllib.request.Request(
        url,
        method="GET",
        headers={
            "Authorization": f"Bearer {token}",
            "Accept": "application/json",
        },
    )
    try:
        with urllib.request.urlopen(req, timeout=10) as resp:
            status_code = resp.status
            body = json.loads(resp.read().decode("utf-8"))
    except urllib.error.HTTPError as exc:
        return False, f"HTTP {exc.code}"
    except Exception as exc:
        return False, f"network_error:{type(exc).__name__}"

    if status_code != 200:
        return False, f"HTTP {status_code}"

    worker_status = str(body.get("status") or "")
    actual_commit = str(body.get("git_commit") or "")
    hb_age = body.get("heartbeat_age_sec")

    if worker_status != "ONLINE":
        return False, f"status={worker_status} (expected ONLINE)"
    if hb_age is None or float(hb_age) > 45.0:
        return False, f"heartbeat_age_sec={hb_age} (> 45)"
    if actual_commit != expected_commit:
        return False, f"git_commit={actual_commit!r} (expected {expected_commit!r})"
    return True, f"ONLINE commit={actual_commit[:12]} hb_age={hb_age}s"


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Verify TerBet VPS worker deploy health.")
    parser.add_argument("--api-base-url", required=True, help="e.g. https://api.tersoo.name.ng")
    parser.add_argument("--worker-id", required=True, help="Worker ID to inspect")
    parser.add_argument("--expected-commit", required=True, help="Expected git commit SHA")
    parser.add_argument("--timeout", type=int, default=60, help="Seconds to poll before failing")
    parser.add_argument("--interval", type=float, default=3.0, help="Polling interval in seconds")
    args = parser.parse_args(argv)

    token = (os.environ.get("TERBET_WORKER_API_TOKEN") or "").strip()
    if not token:
        print("ERROR: TERBET_WORKER_API_TOKEN env var is required.", file=sys.stderr)
        return 1

    base = args.api_base_url.rstrip("/")
    url = f"{base}/terbet-api/v1/worker/health/{args.worker_id}/"
    deadline = time.monotonic() + max(1, args.timeout)
    last_reason = "no_attempts"

    while True:
        ok, detail = check_once(url, token, args.expected_commit)
        if ok:
            print(f"OK: {detail}")
            return 0
        last_reason = detail
        print(f"WAITING: {detail}", flush=True)
        if time.monotonic() >= deadline:
            print(f"FAIL: deploy health check timed out after {args.timeout}s ({last_reason})", file=sys.stderr)
            return 1
        time.sleep(args.interval)


if __name__ == "__main__":
    raise SystemExit(main())
