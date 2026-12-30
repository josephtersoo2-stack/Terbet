"""Pure-Decimal sequential streak & break-even analytics for ProviderRoundHistory."""

from __future__ import annotations

from collections import defaultdict
from datetime import date, datetime, time, timedelta
from decimal import Decimal, InvalidOperation, ROUND_HALF_UP
from typing import Any, Iterable
from zoneinfo import ZoneInfo

LAGOS_TZ = ZoneInfo("Africa/Lagos")
PCT_QUANT = Decimal("0.01")
MULT_QUANT = Decimal("0.01")


def _parse_iso_dt(raw: str | None) -> datetime | None:
    if not raw:
        return None
    text = raw.strip()
    if not text:
        return None
    try:
        if text.endswith("Z"):
            text = text[:-1] + "+00:00"
        dt = datetime.fromisoformat(text)
        if dt.tzinfo is None:
            dt = dt.replace(tzinfo=ZoneInfo("UTC"))
        return dt
    except ValueError:
        return None


def _round_timestamp_utc(row: Any) -> datetime:
    parsed = _parse_iso_dt(getattr(row, "receive_ts", "") or "")
    if parsed is not None:
        return parsed
    created = getattr(row, "created_at", None)
    if created is not None:
        if created.tzinfo is None:
            return created.replace(tzinfo=ZoneInfo("UTC"))
        return created
    return datetime.now(tz=ZoneInfo("UTC"))


def _format_wat(dt: datetime | None) -> str | None:
    if dt is None:
        return None
    return dt.astimezone(LAGOS_TZ).isoformat()


def _wat_date(dt: datetime) -> str:
    return dt.astimezone(LAGOS_TZ).date().isoformat()


def _pct(num: int, den: int) -> str:
    if den <= 0:
        return "0.00"
    val = (Decimal(num) * Decimal("100")) / Decimal(den)
    return str(val.quantize(PCT_QUANT, rounding=ROUND_HALF_UP))


def _is_mock_round_id(round_id: str) -> bool:
    rid = (round_id or "").strip().lower()
    return rid.startswith("dr-") or rid.startswith("dr2-")


def _try_int_round_id(round_id: str) -> int | None:
    text = (round_id or "").strip()
    return int(text) if text.isdigit() else None


def parse_threshold(raw: str | None, default: Decimal = Decimal("1.50")) -> Decimal:
    """Parse streak threshold strictly as Decimal > 1.00 (no float)."""
    if raw is None or not str(raw).strip():
        return default
    try:
        val = Decimal(str(raw).strip())
    except (InvalidOperation, ValueError) as exc:
        raise ValueError(f"Invalid threshold multiplier: {raw!r}") from exc
    if not val.is_finite() or val <= Decimal("1.00"):
        raise ValueError(f"Threshold multiplier must be > 1.00 (got {raw!r})")
    return val.quantize(MULT_QUANT, rounding=ROUND_HALF_UP)


def parse_date_bounds_utc(
    date_from_str: str | None,
    date_to_str: str | None,
    tz: ZoneInfo = LAGOS_TZ,
) -> tuple[datetime | None, datetime | None]:
    """Convert YYYY-MM-DD local (Africa/Lagos) bounds into UTC datetimes."""
    start_utc: datetime | None = None
    end_utc: datetime | None = None
    if date_from_str and date_from_str.strip():
        d_from = date.fromisoformat(date_from_str.strip())
        start_utc = datetime.combine(d_from, time.min, tzinfo=tz).astimezone(ZoneInfo("UTC"))
    if date_to_str and date_to_str.strip():
        d_to = date.fromisoformat(date_to_str.strip())
        end_utc = datetime.combine(d_to + timedelta(days=1), time.min, tzinfo=tz).astimezone(ZoneInfo("UTC"))
    return start_utc, end_utc


def _build_streak_record(
    *,
    provider: str,
    game: str,
    cold_rows: list[tuple[Any, datetime, int | None]],
    status: str,
    break_even_row: tuple[Any, datetime, int | None] | None = None,
) -> dict[str, Any]:
    first_row, first_dt, _ = cold_rows[0]
    last_row, last_dt, _ = cold_rows[-1]
    mults = [Decimal(str(r.crash_multiplier)) for r, _, _ in cold_rows]
    min_mult = min(mults).quantize(MULT_QUANT, rounding=ROUND_HALF_UP)
    avg_mult = (sum(mults) / Decimal(len(mults))).quantize(MULT_QUANT, rounding=ROUND_HALF_UP)
    duration_sec = max(0, int((last_dt - first_dt).total_seconds()))

    be_round_id = None
    be_mult = None
    be_at = None
    if break_even_row is not None:
        b_row, b_dt, _ = break_even_row
        be_round_id = b_row.round_id
        be_mult = str(Decimal(str(b_row.crash_multiplier)).quantize(MULT_QUANT, rounding=ROUND_HALF_UP))
        be_at = _format_wat(b_dt)
        duration_sec = max(0, int((b_dt - first_dt).total_seconds()))

    return {
        "provider": provider,
        "game": game,
        "length": len(cold_rows),
        "status": status,
        "start_round_id": first_row.round_id,
        "end_round_id": last_row.round_id,
        "start_at": _format_wat(first_dt),
        "end_at": _format_wat(last_dt),
        "date_wat": _wat_date(first_dt),
        "duration_sec": duration_sec,
        "multipliers": [str(m.quantize(MULT_QUANT, rounding=ROUND_HALF_UP)) for m in mults],
        "round_entries": [
            {
                "round_id": r.round_id,
                "multiplier": str(Decimal(str(r.crash_multiplier)).quantize(MULT_QUANT, rounding=ROUND_HALF_UP)),
                "at": _format_wat(dt),
            }
            for r, dt, _ in cold_rows
        ],
        "min_multiplier": str(min_mult),
        "avg_multiplier": str(avg_mult),
        "break_even_round_id": be_round_id,
        "break_even_multiplier": be_mult,
        "break_even_at": be_at,
    }


def compute_streaks_analytics(
    rows: Iterable[Any],
    *,
    threshold: Decimal = Decimal("1.50"),
    include_mock: bool = False,
    min_streak: int = 1,
    limit: int = 200,
    date_from: str | None = None,
    date_to: str | None = None,
    max_steps: int = 6,
    schedule_ngn: list[str] | None = None,
) -> dict[str, Any]:
    """Compute per-(provider, game) cold-streak runs before break-even, distribution, survival, and daily rollups."""
    start_utc, end_utc = parse_date_bounds_utc(date_from, date_to, tz=LAGOS_TZ)
    grouped: dict[tuple[str, str], list[tuple[Any, datetime, int | None]]] = defaultdict(list)

    for row in rows:
        if not include_mock and _is_mock_round_id(row.round_id):
            continue
        dt_utc = _round_timestamp_utc(row)
        if start_utc is not None and dt_utc < start_utc:
            continue
        if end_utc is not None and dt_utc >= end_utc:
            continue
        grouped[(row.provider, row.game)].append((row, dt_utc, _try_int_round_id(row.round_id)))

    all_streaks: list[dict[str, Any]] = []
    game_summaries: list[dict[str, Any]] = []
    daily_buckets: dict[str, dict[str, Any]] = {}
    dist_overall: dict[str, int] = {str(i): 0 for i in range(1, 8)}
    dist_overall["8+"] = 0

    total_rounds_all = 0
    total_cold_all = 0
    total_recovery_all = 0
    total_gaps_all = 0
    over_max_steps_all = 0
    max_streak_overall: dict[str, Any] | None = None

    for (provider, game), items in sorted(grouped.items()):
        # Sort chronologically: prefer numeric round_id order when available
        all_numeric = all(num is not None for _, _, num in items)
        if all_numeric:
            items.sort(key=lambda x: (x[2] or 0, x[1]))
        else:
            items.sort(key=lambda x: (x[1], x[0].id))

        cold_count = 0
        recovery_count = 0
        gap_count = 0
        game_streaks: list[dict[str, Any]] = []
        current_cold: list[tuple[Any, datetime, int | None]] = []
        prev_num: int | None = None
        dist_game: dict[str, int] = {str(i): 0 for i in range(1, 8)}
        dist_game["8+"] = 0

        for item in items:
            row, dt_utc, rid_num = item
            mult = Decimal(str(row.crash_multiplier))
            day_key = _wat_date(dt_utc)
            dbucket = daily_buckets.setdefault(
                day_key,
                {
                    "date": day_key,
                    "total_rounds": 0,
                    "cold_rounds": 0,
                    "streak_count": 0,
                    "max_streak": 0,
                    "streak_lengths_sum": 0,
                    "over_max_steps_count": 0,
                },
            )
            dbucket["total_rounds"] += 1

            # Split streak cleanly across numeric round-ID gaps so we never invent continuous streaks
            if prev_num is not None and rid_num is not None and (rid_num - prev_num) > 1:
                gap_count += 1
                if current_cold:
                    st = _build_streak_record(
                        provider=provider,
                        game=game,
                        cold_rows=current_cold,
                        status="GAP_BROKEN",
                    )
                    game_streaks.append(st)
                    current_cold = []

            if mult < threshold:
                cold_count += 1
                dbucket["cold_rounds"] += 1
                current_cold.append(item)
            else:
                recovery_count += 1
                if current_cold:
                    st = _build_streak_record(
                        provider=provider,
                        game=game,
                        cold_rows=current_cold,
                        status="BROKEN_EVEN",
                        break_even_row=item,
                    )
                    game_streaks.append(st)
                    current_cold = []

            prev_num = rid_num

        # Ongoing active streak at tail
        if current_cold:
            st = _build_streak_record(
                provider=provider,
                game=game,
                cold_rows=current_cold,
                status="ONGOING",
            )
            game_streaks.append(st)

        # Aggregate per-game & global statistics
        game_max_rec: dict[str, Any] | None = None
        completed_lengths: list[int] = []
        game_over_max = 0
        for st in game_streaks:
            length = int(st["length"])
            bucket_key = str(length) if length <= 7 else "8+"
            dist_game[bucket_key] += 1
            dist_overall[bucket_key] += 1
            if st["status"] == "BROKEN_EVEN":
                completed_lengths.append(length)
            if length > max_steps:
                game_over_max += 1
                over_max_steps_all += 1

            if game_max_rec is None or length > game_max_rec["length"]:
                game_max_rec = st
            if max_streak_overall is None or length > max_streak_overall["length"]:
                max_streak_overall = st

            db = daily_buckets.get(st["date_wat"])
            if db is not None:
                db["streak_count"] += 1
                db["streak_lengths_sum"] += length
                if length > db["max_streak"]:
                    db["max_streak"] = length
                if length > max_steps:
                    db["over_max_steps_count"] += 1

        avg_streak = (
            str((Decimal(sum(completed_lengths)) / Decimal(len(completed_lengths))).quantize(PCT_QUANT, rounding=ROUND_HALF_UP))
            if completed_lengths
            else "0.00"
        )
        cur_streak_rec = game_streaks[-1] if (game_streaks and game_streaks[-1]["status"] == "ONGOING") else None
        last_streak_rec = game_streaks[-1] if game_streaks else None
        last_row, last_dt, _ = items[-1]

        game_summaries.append(
            {
                "provider": provider,
                "game": game,
                "total_rounds": len(items),
                "cold_rounds": cold_count,
                "recovery_rounds": recovery_count,
                "cold_rate_pct": _pct(cold_count, len(items)),
                "hit_rate_pct": _pct(recovery_count, len(items)),
                "total_streaks": len(game_streaks),
                "break_even_count": len(completed_lengths),
                "gap_count": gap_count,
                "max_streak": game_max_rec["length"] if game_max_rec else 0,
                "max_streak_detail": game_max_rec,
                "avg_streak": avg_streak,
                "current_streak": cur_streak_rec["length"] if cur_streak_rec else 0,
                "current_streak_multipliers": cur_streak_rec["multipliers"] if cur_streak_rec else [],
                "last_streak": last_streak_rec,
                "over_max_steps_count": game_over_max,
                "last_round_id": last_row.round_id,
                "last_multiplier": str(Decimal(str(last_row.crash_multiplier)).quantize(MULT_QUANT, rounding=ROUND_HALF_UP)),
                "last_seen_at": _format_wat(last_dt),
                "distribution": dist_game,
            }
        )

        all_streaks.extend(game_streaks)
        total_rounds_all += len(items)
        total_cold_all += cold_count
        total_recovery_all += recovery_count
        total_gaps_all += gap_count

    # Martingale step survival (across completed BROKEN_EVEN streaks)
    # Note: Step 1 enters after 2 consecutive cold rounds or shows raw streak clearance at exact length N
    completed_all = [s for s in all_streaks if s["status"] == "BROKEN_EVEN"]
    total_completed = len(completed_all)
    step_survival: list[dict[str, Any]] = []
    for step_num in range(1, max(1, max_steps) + 1):
        cleared_exact = sum(1 for s in completed_all if s["length"] == step_num)
        reached_or_beyond = sum(1 for s in completed_all if s["length"] >= step_num)
        exceeded = sum(1 for s in completed_all if s["length"] > step_num)
        stake = schedule_ngn[step_num - 1] if (schedule_ngn and step_num - 1 < len(schedule_ngn)) else None
        step_survival.append(
            {
                "step": step_num,
                "stake_ngn": stake,
                "exact_count": cleared_exact,
                "reached_count": reached_or_beyond,
                "exceeded_count": exceeded,
                "clear_pct": _pct(cleared_exact, total_completed),
                "exceed_pct": _pct(exceeded, total_completed),
            }
        )

    # Overall distribution with exact percentages & cumulative survival
    total_streaks_all = len(all_streaks)
    distribution_rows: list[dict[str, Any]] = []
    running_at_or_below = 0
    for key in ("1", "2", "3", "4", "5", "6", "7", "8+"):
        cnt = dist_overall[key]
        running_at_or_below += cnt
        distribution_rows.append(
            {
                "bucket": key,
                "count": cnt,
                "pct": _pct(cnt, total_streaks_all),
                "cumulative_pct": _pct(running_at_or_below, total_streaks_all),
            }
        )

    # Average streak overall
    all_completed_lengths = [int(s["length"]) for s in completed_all]
    avg_streak_all = (
        str((Decimal(sum(all_completed_lengths)) / Decimal(len(all_completed_lengths))).quantize(PCT_QUANT, rounding=ROUND_HALF_UP))
        if all_completed_lengths
        else "0.00"
    )

    # Sort streaks newest-first by end_at ISO string, then apply min_streak + limit
    filtered_streaks = [s for s in all_streaks if int(s["length"]) >= max(1, min_streak)]
    filtered_streaks.sort(key=lambda s: (s["end_at"] or "", s["start_round_id"]), reverse=True)
    capped_streaks = filtered_streaks[: max(1, min(limit, 500))]

    # Chronological stream of individual < threshold odds ("how they came")
    cold_events: list[dict[str, Any]] = []
    for st in filtered_streaks:
        run_len = int(st["length"])
        entries = st.get("round_entries") or []
        for idx_pos, entry in enumerate(entries, start=1):
            at_iso = entry.get("at") or st["start_at"]
            cold_events.append(
                {
                    "provider": st["provider"],
                    "game": st["game"],
                    "round_id": entry["round_id"],
                    "multiplier": entry["multiplier"],
                    "at": at_iso,
                    "date_wat": at_iso[:10] if at_iso else st["date_wat"],
                    "run_index": idx_pos,
                    "run_length": run_len,
                    "run_status": st["status"],
                    "break_even_round_id": st["break_even_round_id"],
                    "break_even_multiplier": st["break_even_multiplier"],
                    "break_even_at": st["break_even_at"],
                }
            )
    cold_events.sort(key=lambda e: (e["at"] or "", e["round_id"]), reverse=True)
    matching_cold_events = len(cold_events)
    capped_cold_events = cold_events[: max(1, min(limit, 500))]

    daily_rows: list[dict[str, Any]] = []
    for day_key in sorted(daily_buckets.keys(), reverse=True):
        db = daily_buckets[day_key]
        sc = db["streak_count"]
        avg_d = (
            str((Decimal(db["streak_lengths_sum"]) / Decimal(sc)).quantize(PCT_QUANT, rounding=ROUND_HALF_UP))
            if sc > 0
            else "0.00"
        )
        daily_rows.append(
            {
                "date": day_key,
                "total_rounds": db["total_rounds"],
                "cold_rounds": db["cold_rounds"],
                "cold_rate_pct": _pct(db["cold_rounds"], db["total_rounds"]),
                "streak_count": sc,
                "max_streak": db["max_streak"],
                "avg_streak": avg_d,
                "over_max_steps_count": db["over_max_steps_count"],
            }
        )

    return {
        "timezone": "Africa/Lagos",
        "threshold": str(threshold),
        "include_mock": include_mock,
        "min_streak": min_streak,
        "max_steps_policy": max_steps,
        "overview": {
            "total_rounds": total_rounds_all,
            "cold_rounds": total_cold_all,
            "recovery_rounds": total_recovery_all,
            "cold_rate_pct": _pct(total_cold_all, total_rounds_all),
            "hit_rate_pct": _pct(total_recovery_all, total_rounds_all),
            "total_streaks": total_streaks_all,
            "break_even_count": total_completed,
            "gap_count": total_gaps_all,
            "max_streak": max_streak_overall["length"] if max_streak_overall else 0,
            "max_streak_detail": max_streak_overall,
            "avg_streak": avg_streak_all,
            "over_max_steps_count": over_max_steps_all,
            "matching_streak_rows": len(filtered_streaks),
            "matching_cold_events": matching_cold_events,
        },
        "game_summaries": game_summaries,
        "distribution": distribution_rows,
        "step_survival": step_survival,
        "daily_breakdown": daily_rows,
        "streaks": capped_streaks,
        "cold_events": capped_cold_events,
    }
