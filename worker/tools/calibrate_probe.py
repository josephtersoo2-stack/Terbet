"""Read-only calibration probe for Contabo VPS (OBSERVE_ONLY — zero clicks, redacted output).

Usage:
    python -m worker.tools.calibrate_probe --provider ilotbet --url https://www.ilotbet.com/games --duration 15
"""

from __future__ import annotations

import argparse
import asyncio
import json
from pathlib import Path
import re
from typing import Any
from urllib.parse import parse_qsl, urlencode, urlparse, urlunparse

from worker.browsers import ApostateBrowserPool, ProviderBrowserConfig

_SENSITIVE_QUERY_KEYS = re.compile(
    r"(token|content|auth|session|sig|signature|key|secret|pass|pwd|ticket|jwt|sid|code)",
    re.IGNORECASE,
)


def redact_url(raw_url: str) -> str:
    """Redact tokens, encrypted launcher payloads, and secrets from URL query parameters."""
    if not raw_url:
        return ""
    parsed = urlparse(raw_url)
    if not parsed.query:
        return raw_url
    redacted_pairs: list[tuple[str, str]] = []
    for k, v in parse_qsl(parsed.query, keep_blank_values=True):
        if _SENSITIVE_QUERY_KEYS.search(k) or len(v) > 48:
            redacted_pairs.append((k, "<REDACTED>"))
        else:
            redacted_pairs.append((k, v))
    return urlunparse(parsed._replace(query=urlencode(redacted_pairs)))


def summarize_ws_shape(payload: str | bytes) -> dict[str, Any]:
    """Extract only key names and value types from a WS frame (never raw tokens or credentials)."""
    text = payload.decode("utf-8", errors="replace") if isinstance(payload, bytes) else str(payload)
    stripped = text.strip()
    if not stripped:
        return {"kind": "empty", "length": 0}
    try:
        obj = json.loads(stripped)
    except Exception:
        return {"kind": "non_json", "length": len(stripped)}

    def _shape(val: Any, depth: int = 0) -> Any:
        if depth >= 3:
            return type(val).__name__
        if isinstance(val, dict):
            return {
                str(k): ("<REDACTED>" if _SENSITIVE_QUERY_KEYS.search(str(k)) else _shape(v, depth + 1))
                for k, v in list(val.items())[:25]
            }
        if isinstance(val, list):
            return [_shape(val[0], depth + 1)] if val else []
        return type(val).__name__

    return {"kind": "json", "shape": _shape(obj)}


_REDACT_DOM_JS = """
() => {
  const els = Array.from(document.querySelectorAll('input, button, [role="tab"], [role="switch"], [data-toggle]'));
  return els.slice(0, 80).map((el) => {
    const tag = el.tagName.toLowerCase();
    const type = (el.getAttribute('type') || '').toLowerCase();
    const isSecret = type === 'password' || /pass|token|secret/i.test(el.getAttribute('name') || '');
    return {
      tag,
      type: type || null,
      id: el.id || null,
      name: el.getAttribute('name') || null,
      role: el.getAttribute('role') || null,
      data_field: el.getAttribute('data-field') || null,
      data_toggle: el.getAttribute('data-toggle') || null,
      aria_checked: el.getAttribute('aria-checked') || null,
      disabled: Boolean(el.disabled),
      value_hint: isSecret ? '<REDACTED>' : (tag === 'input' ? (el.value ? `<len:${el.value.length}>` : '') : null),
      text: (tag === 'button' || el.getAttribute('role') === 'tab') ? (el.textContent || '').trim().slice(0, 48) : null,
      classes: (el.className && typeof el.className === 'string') ? el.className.slice(0, 64) : '',
    };
  });
}
"""


async def probe_page_readonly(page: Any, *, duration_sec: float = 10.0) -> dict[str, Any]:
    """Inspect frames, redacted control snapshot, and WS shapes with zero clicks."""
    ws_samples: list[dict[str, Any]] = []

    def _on_ws(ws: Any) -> None:
        ws_url = redact_url(getattr(ws, "url", ""))

        def _on_frame(frame_payload: str | bytes) -> None:
            if len(ws_samples) < 20:
                ws_samples.append({"ws_url": ws_url, "frame": summarize_ws_shape(frame_payload)})

        ws.on("framereceived", _on_frame)

    page.on("websocket", _on_ws)
    if duration_sec > 0:
        await asyncio.sleep(duration_sec)

    frames_out: list[dict[str, Any]] = []
    for idx, frame in enumerate(getattr(page, "frames", ())):
        raw_url = getattr(frame, "url", "") or ""
        entry: dict[str, Any] = {
            "index": idx,
            "is_main": frame is page.main_frame,
            "url": redact_url(raw_url),
        }
        try:
            entry["controls"] = await frame.evaluate(_REDACT_DOM_JS)
        except Exception as exc:
            entry["controls_error"] = type(exc).__name__
        frames_out.append(entry)

    return {
        "frames": frames_out,
        "ws_samples": ws_samples,
    }


async def _run_cli(args: argparse.Namespace) -> int:
    pool = ApostateBrowserPool(cache_dir=Path(args.cache_dir) if args.cache_dir else None)
    try:
        managed = await pool.launch_provider(
            ProviderBrowserConfig(
                provider=args.provider,
                user_data_dir=Path(args.profile_dir),
                game_1=args.game,
                game_2="",
                headless=args.headless,
            )
        )
        if args.url:
            await managed.tab_1.goto(args.url, wait_until="domcontentloaded")
        report = await probe_page_readonly(managed.tab_1, duration_sec=args.duration)
        print(json.dumps(report, indent=2))
        return 0
    finally:
        await pool.close_all()


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="Read-only TerBet DOM/frame/WS calibration probe (OBSERVE_ONLY).")
    parser.add_argument("--provider", required=True, choices=["bcgame", "football", "ilotbet"])
    parser.add_argument("--profile-dir", required=True)
    parser.add_argument("--game", default="probe")
    parser.add_argument("--url", default="")
    parser.add_argument("--duration", type=float, default=15.0)
    parser.add_argument("--cache-dir", default="")
    parser.add_argument("--headless", action="store_true")
    args = parser.parse_args(argv)
    return asyncio.run(_run_cli(args))


if __name__ == "__main__":
    raise SystemExit(main())
