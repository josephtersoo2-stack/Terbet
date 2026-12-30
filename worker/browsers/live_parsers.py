"""Production WebSocket frame parsers for BC.Game Crash and Football.com Super Hero.

All crash multipliers are parsed strictly with decimal.Decimal (never float).
Mock JSON payloads remain supported via fallback to make_json_crash_parser so
sandbox/E2E tests stay 100% backward-compatible.
"""

from __future__ import annotations

from decimal import Decimal, InvalidOperation
import gzip
import json
import re
import struct
from typing import Any
import zlib

from worker.browsers.ws_sniffer import DecodedRoundEvent, parse_crash_multiplier

_GCM_PREFIX = b"/g/cm"
_PIPE_MULT_RE = re.compile(r"^\d+(?:\.\d+)?$")


def _read_varint(data: bytes, offset: int) -> tuple[int, int] | None:
    """Decode an unsigned protobuf varint starting at offset."""
    result = 0
    shift = 0
    pos = offset
    length = len(data)
    while pos < length and shift <= 63:
        b = data[pos]
        pos += 1
        result |= (b & 0x7F) << shift
        if not (b & 0x80):
            return result, pos
        shift += 7
    return None


def _parse_proto_varints(data: bytes) -> dict[int, int]:
    """Extract top-level varint fields from a protobuf message (skipping other wire types)."""
    fields: dict[int, int] = {}
    pos = 0
    length = len(data)
    while pos < length:
        tag_res = _read_varint(data, pos)
        if tag_res is None:
            break
        tag, pos = tag_res
        field_num = tag >> 3
        wire_type = tag & 0x07
        if wire_type == 0:
            val_res = _read_varint(data, pos)
            if val_res is None:
                break
            val, pos = val_res
            fields[field_num] = val
        elif wire_type == 1:
            pos += 8
        elif wire_type == 2:
            len_res = _read_varint(data, pos)
            if len_res is None:
                break
            sub_len, pos = len_res
            pos += sub_len
        elif wire_type == 5:
            pos += 4
        else:
            break
        if pos > length:
            break
    return fields


def _parse_json_mock_frame(payload: str | bytes, expected_provider: str) -> DecodedRoundEvent | None:
    """Fallback parser matching the local mock_providers.py JSON frame schema."""
    try:
        text = payload.decode("utf-8", errors="strict") if isinstance(payload, bytes) else payload
    except UnicodeDecodeError:
        return None
    stripped = text.strip()
    if not stripped.startswith("{"):
        return None
    try:
        data = json.loads(stripped)
    except (ValueError, TypeError):
        return None
    if not isinstance(data, dict):
        return None
    if data.get("provider") and str(data["provider"]) != expected_provider:
        return None

    round_keys = ("round_id", "roundId", "id")
    mult_keys = ("crash_multiplier", "multiplier", "crash", "point")
    next_keys = ("next_round_id", "nextRoundId")
    ts_keys = ("source_ts", "ts", "timestamp")

    msg_type = str(data.get("type") or data.get("phase") or "round").upper()
    round_id = ""
    for k in round_keys:
        if data.get(k) is not None:
            round_id = str(data[k]).strip()
            break

    if msg_type in ("HEARTBEAT", "PING", "TICK", "FLYING"):
        return DecodedRoundEvent(
            round_id=round_id,
            phase="HEARTBEAT" if msg_type in ("HEARTBEAT", "PING") else "FLYING",
            raw=data,
        )
    if msg_type in ("BETTING_OPEN", "WINDOW_OPEN", "NEW_ROUND"):
        if not round_id:
            return None
        return DecodedRoundEvent(round_id=round_id, phase="BETTING_OPEN", raw=data)

    if not round_id:
        return None

    raw_mult: Any = None
    for k in mult_keys:
        if k in data and data[k] is not None:
            raw_mult = data[k]
            break
    mult = parse_crash_multiplier(raw_mult)
    if mult is None:
        return None

    next_round = None
    for k in next_keys:
        if data.get(k):
            next_round = str(data[k])
            break
    source_ts = None
    for k in ts_keys:
        if data.get(k) is not None:
            source_ts = str(data[k])
            break

    return DecodedRoundEvent(
        round_id=round_id,
        crash_multiplier=mult,
        source_ts=source_ts,
        phase="SETTLED",
        next_round_id=next_round,
        raw=data,
    )


def _decode_bcgame_gcm_event(payload: bytes) -> tuple[str, bytes] | None:
    """Decode Socket.IO-binary BC.Game Crash /g/cm event name and protobuf body."""
    if len(payload) < 8 or payload[0] != 0x04:
        return None
    # Typical live framing: \x04\x02\x05/g/cm<event_len><event_name><proto_body>
    idx = payload.find(_GCM_PREFIX, 0, 24)
    if idx < 0:
        return None
    pos = idx + len(_GCM_PREFIX)
    if pos >= len(payload):
        return None
    name_len = payload[pos]
    pos += 1
    if name_len == 0:
        # Initial snapshot or connect ack on /g/cm
        return ("_connect", payload[pos:])
    if name_len > 32 or pos + name_len > len(payload):
        return None
    try:
        event_name = payload[pos : pos + name_len].decode("ascii")
    except UnicodeDecodeError:
        return None
    return event_name, payload[pos + name_len :]


def parse_bcgame_crash_frame(payload: str | bytes) -> DecodedRoundEvent | None:
    """Parse live BC.Game Crash binary /g/cm protobuf frames or mock JSON frames."""
    if isinstance(payload, bytes):
        decoded = _decode_bcgame_gcm_event(payload)
        if decoded is not None:
            event_name, body = decoded
            if event_name == "ed":
                fields = _parse_proto_varints(body)
                game_id = fields.get(1)
                raw_rate = fields.get(6)
                if game_id is not None and raw_rate is not None and raw_rate > 0:
                    # BC.Game /g/cm `ed` field 6 encodes crash rate in hundredths (e.g. 183 -> 1.83x)
                    rate_dec = (Decimal(raw_rate) / Decimal("100")).quantize(Decimal("0.01"))
                    if rate_dec >= Decimal("1.00"):
                        return DecodedRoundEvent(
                            round_id=str(game_id),
                            crash_multiplier=rate_dec,
                            phase="SETTLED",
                            next_round_id=str(game_id + 1),
                            raw={"bc_event": "ed", "rate_x100": raw_rate},
                        )
                return DecodedRoundEvent(round_id=str(game_id or ""), phase="HEARTBEAT", raw={"bc_event": "ed"})
            if event_name == "pr":
                fields = _parse_proto_varints(body)
                game_id = fields.get(1)
                return DecodedRoundEvent(
                    round_id=str(game_id or ""),
                    phase="BETTING_OPEN" if game_id is not None else "HEARTBEAT",
                    raw={"bc_event": "pr"},
                )
            if event_name in ("pg", "bg", "st", "e_batch", "tb_batch", "_connect"):
                return DecodedRoundEvent(round_id="", phase="HEARTBEAT", raw={"bc_event": event_name})
            return DecodedRoundEvent(round_id="", phase="HEARTBEAT", raw={"bc_event": event_name})
    elif isinstance(payload, str) and payload.startswith("0{"):
        # Socket.IO Engine.IO open packet
        return DecodedRoundEvent(round_id="", phase="HEARTBEAT", raw={"socketio": "open"})

    return _parse_json_mock_frame(payload, expected_provider="bcgame")


def parse_football_super_hero_frame(payload: str | bytes) -> DecodedRoundEvent | None:
    """Parse live Football.com Super Hero WS frames (text & gzipped) or mock JSON frames.

    Verified live protocol on wss://www.football.com/ws/ng/games/sporty-hero/v1/game-v2:
      - 1|<round_id>|<remaining_ms>|<total_ms>   (BETTING_OPEN)
      - 2|<round_id>|<elapsed_ms>                (FLYING start)
      - 3|<round_id>|<current_multiplier>        (FLYING live tick)
      - 4|<round_id>|<crash_multiplier>|<delay>  (SETTLED crash)
      - 5|<next_round_id>                        (next round announced)
      - gzip(12|<round_id>|<crash_multiplier>)   (settled confirmation / history)
    """
    text: str | None = None
    if isinstance(payload, bytes):
        if payload[:2] == b"\x1f\x8b":
            try:
                text = gzip.decompress(payload).decode("utf-8", errors="replace").strip()
            except Exception:
                return None
        else:
            try:
                text = payload.decode("utf-8", errors="strict").strip()
            except UnicodeDecodeError:
                return None
    else:
        text = payload.strip()

    if not text:
        return None

    # Ignore STOMP campaign/account messages entirely (contains no game odds)
    if text.startswith(("CONNECTED", "MESSAGE", "RECEIPT", "ERROR")):
        return None

    if "|" in text and not text.startswith("{"):
        parts = text.split("|")
        code = parts[0].strip()
        if code == "4" and len(parts) >= 3:
            round_id = parts[1].strip()
            mult = parse_crash_multiplier(parts[2].strip())
            if round_id and mult is not None:
                nxt_id = str(int(round_id) + 1) if round_id.isdigit() else None
                return DecodedRoundEvent(
                    round_id=round_id,
                    crash_multiplier=mult,
                    phase="SETTLED",
                    next_round_id=nxt_id,
                    raw={"sh_code": "4"},
                )
        elif code == "12" and len(parts) >= 3:
            round_id = parts[1].strip()
            mult = parse_crash_multiplier(parts[2].strip())
            if round_id and mult is not None:
                nxt_id = str(int(round_id) + 1) if round_id.isdigit() else None
                return DecodedRoundEvent(
                    round_id=round_id,
                    crash_multiplier=mult,
                    phase="SETTLED",
                    next_round_id=nxt_id,
                    raw={"sh_code": "12"},
                )
        elif code == "1" and len(parts) >= 2:
            round_id = parts[1].strip()
            if round_id:
                return DecodedRoundEvent(
                    round_id=round_id,
                    phase="BETTING_OPEN",
                    raw={"sh_code": "1"},
                )
        elif code == "2" and len(parts) >= 2:
            round_id = parts[1].strip()
            return DecodedRoundEvent(
                round_id=round_id,
                phase="FLYING",
                raw={"sh_code": "2"},
            )
        elif code == "3" and len(parts) >= 3:
            round_id = parts[1].strip()
            live_str = parts[2].strip()
            live_mult = live_str if _PIPE_MULT_RE.match(live_str) else None
            return DecodedRoundEvent(
                round_id=round_id,
                phase="FLYING",
                raw={"sh_code": "3", "live_multiplier": live_mult},
            )
        elif code == "5" and len(parts) >= 2:
            next_id = parts[1].strip()
            return DecodedRoundEvent(
                round_id="",
                next_round_id=next_id or None,
                phase="HEARTBEAT",
                raw={"sh_code": "5"},
            )
        elif code in ("14", "13", "11", "10", "6", "7", "8", "9"):
            return DecodedRoundEvent(round_id="", phase="HEARTBEAT", raw={"sh_code": code})

    return _parse_json_mock_frame(text, expected_provider="football")


def _decode_sfs_value(buf: bytes, pos: int) -> tuple[Any, int]:
    """Decode one SmartFoxServer 2X (SFS2X) typed binary value strictly to Python primitives / Decimal strings."""
    if pos >= len(buf):
        raise ValueError("unexpected end of SFS2X buffer")
    t = buf[pos]
    pos += 1
    if t == 0:  # NULL
        return None, pos
    if t == 1:  # BOOL
        return bool(buf[pos]), pos + 1
    if t == 2:  # BYTE
        return struct.unpack_from(">b", buf, pos)[0], pos + 1
    if t == 3:  # SHORT
        return struct.unpack_from(">h", buf, pos)[0], pos + 2
    if t == 4:  # INT
        return struct.unpack_from(">i", buf, pos)[0], pos + 4
    if t == 5:  # LONG
        return struct.unpack_from(">q", buf, pos)[0], pos + 8
    if t == 6:  # FLOAT (convert immediately to Decimal-ready 2dp string)
        return f"{struct.unpack_from('>f', buf, pos)[0]:.2f}", pos + 4
    if t == 7:  # DOUBLE (convert immediately to Decimal-ready 2dp string)
        return f"{struct.unpack_from('>d', buf, pos)[0]:.2f}", pos + 8
    if t == 8:  # UTF_STRING
        n = struct.unpack_from(">H", buf, pos)[0]
        pos += 2
        return buf[pos : pos + n].decode("utf-8", errors="replace"), pos + n
    if t == 9:  # BOOL_ARRAY
        n = struct.unpack_from(">H", buf, pos)[0]
        pos += 2
        return [bool(b) for b in buf[pos : pos + n]], pos + n
    if t == 10:  # BYTE_ARRAY
        n = struct.unpack_from(">I", buf, pos)[0]
        pos += 4
        return buf[pos : pos + n], pos + n
    if t == 11:  # SHORT_ARRAY
        n = struct.unpack_from(">H", buf, pos)[0]
        pos += 2
        return list(struct.unpack_from(f">{n}h", buf, pos)), pos + n * 2
    if t == 12:  # INT_ARRAY
        n = struct.unpack_from(">H", buf, pos)[0]
        pos += 2
        return list(struct.unpack_from(f">{n}i", buf, pos)), pos + n * 4
    if t == 13:  # LONG_ARRAY
        n = struct.unpack_from(">H", buf, pos)[0]
        pos += 2
        return list(struct.unpack_from(f">{n}q", buf, pos)), pos + n * 8
    if t == 14:  # FLOAT_ARRAY
        n = struct.unpack_from(">H", buf, pos)[0]
        pos += 2
        vals = [f"{v:.2f}" for v in struct.unpack_from(f">{n}f", buf, pos)]
        return vals, pos + n * 4
    if t == 15:  # DOUBLE_ARRAY
        n = struct.unpack_from(">H", buf, pos)[0]
        pos += 2
        vals = [f"{v:.2f}" for v in struct.unpack_from(f">{n}d", buf, pos)]
        return vals, pos + n * 8
    if t == 16:  # UTF_STRING_ARRAY
        n = struct.unpack_from(">H", buf, pos)[0]
        pos += 2
        out = []
        for _ in range(n):
            sl = struct.unpack_from(">H", buf, pos)[0]
            pos += 2
            out.append(buf[pos : pos + sl].decode("utf-8", errors="replace"))
            pos += sl
        return out, pos
    if t == 17:  # SFS_ARRAY
        n = struct.unpack_from(">H", buf, pos)[0]
        pos += 2
        arr = []
        for _ in range(n):
            val, pos = _decode_sfs_value(buf, pos)
            arr.append(val)
        return arr, pos
    if t == 18:  # SFS_OBJECT
        n = struct.unpack_from(">H", buf, pos)[0]
        pos += 2
        obj: dict[str, Any] = {}
        for _ in range(n):
            kl = struct.unpack_from(">H", buf, pos)[0]
            pos += 2
            key = buf[pos : pos + kl].decode("utf-8", errors="replace")
            pos += kl
            val, pos = _decode_sfs_value(buf, pos)
            obj[key] = val
        return obj, pos
    if t == 20:  # TEXT (32-bit length UTF string)
        n = struct.unpack_from(">I", buf, pos)[0]
        pos += 4
        return buf[pos : pos + n].decode("utf-8", errors="replace"), pos + n
    raise ValueError(f"unsupported SFS2X type tag {t}")


def _decode_sfs_packet(payload: bytes) -> dict[str, Any] | None:
    """Decode an SFS2X BlueBox WebSocket binary frame (uncompressed 0x80 or zlib 0xa0)."""
    if len(payload) < 4:
        return None
    hdr = payload[0]
    if not (hdr & 0x80):
        return None
    big_size = bool(hdr & 0x08)
    compressed = bool(hdr & 0x20)
    offset = 5 if big_size else 3
    if len(payload) <= offset:
        return None
    raw_body = payload[offset:]
    if compressed:
        try:
            body = zlib.decompress(raw_body)
        except zlib.error:
            return None
    else:
        body = raw_body
    try:
        obj, _ = _decode_sfs_value(body, 0)
    except Exception:
        return None
    return obj if isinstance(obj, dict) else None


def parse_spribe_aviator_frame(
    payload: str | bytes,
    *,
    expected_provider: str = "football",
) -> DecodedRoundEvent | None:
    """Parse live Spribe Aviator SFS2X BlueBox frames (Football.com & iLotBet) or mock JSON.

    Verified live commands on wss://af-south-1-game9.spribegaming.com/BlueBox/websocket:
      - roundChartInfo: {code: 200, maxMultiplier: '6.36', roundId: 3902231} -> SETTLED
      - changeState:    {newStateId: 1, roundId: 3902232, timeLeft: 5000}    -> BETTING_OPEN
      - changeState:    {newStateId: 2, roundId: 3902232}                    -> FLYING
      - x:              {x: '1.07'}                                          -> FLYING tick
      - init / onlinePlayers / updateCurrentBets / currentBetsInfo / PING_RESPONSE -> HEARTBEAT
    """
    if isinstance(payload, bytes):
        pkt = _decode_sfs_packet(payload)
        if pkt is not None:
            outer = pkt.get("p")
            if not isinstance(outer, dict):
                return DecodedRoundEvent(round_id="", phase="HEARTBEAT", raw={"sfs": "ctrl"})
            cmd = str(outer.get("c") or "")
            body = outer.get("p")
            if not isinstance(body, dict):
                body = {}

            if cmd == "roundChartInfo":
                rid = body.get("roundId")
                mult = parse_crash_multiplier(body.get("maxMultiplier") or body.get("crashX"))
                if rid is not None and mult is not None:
                    rid_str = str(rid)
                    nxt_id = str(int(rid_str) + 1) if rid_str.isdigit() else None
                    return DecodedRoundEvent(
                        round_id=rid_str,
                        crash_multiplier=mult,
                        phase="SETTLED",
                        next_round_id=nxt_id,
                        raw={"sfs_cmd": "roundChartInfo"},
                    )
                return DecodedRoundEvent(round_id="", phase="HEARTBEAT", raw={"sfs_cmd": cmd})

            if cmd == "changeState":
                rid = str(body.get("roundId") or "")
                state_id = body.get("newStateId")
                if state_id == 1 and rid:
                    return DecodedRoundEvent(
                        round_id=rid,
                        phase="BETTING_OPEN",
                        raw={"sfs_cmd": "changeState", "state_id": 1},
                    )
                if state_id == 2:
                    return DecodedRoundEvent(
                        round_id=rid,
                        phase="FLYING",
                        raw={"sfs_cmd": "changeState", "state_id": 2},
                    )
                # Some Spribe deployments include crashX on state_id == 3
                if state_id == 3 and rid and body.get("crashX") is not None:
                    mult = parse_crash_multiplier(body.get("crashX"))
                    if mult is not None:
                        return DecodedRoundEvent(
                            round_id=rid,
                            crash_multiplier=mult,
                            phase="SETTLED",
                            raw={"sfs_cmd": "changeState", "state_id": 3},
                        )
                return DecodedRoundEvent(round_id=rid, phase="HEARTBEAT", raw={"sfs_cmd": cmd})

            if cmd == "x":
                live_x = body.get("x")
                live_str = str(live_x) if live_x is not None else None
                if live_str and _PIPE_MULT_RE.match(live_str):
                    return DecodedRoundEvent(
                        round_id="",
                        phase="FLYING",
                        raw={"sfs_cmd": "x", "live_multiplier": live_str},
                    )
                return DecodedRoundEvent(round_id="", phase="HEARTBEAT", raw={"sfs_cmd": "x"})

            # Keep WS liveness fresh for init / bets / players / ping responses
            return DecodedRoundEvent(round_id="", phase="HEARTBEAT", raw={"sfs_cmd": cmd})

    return _parse_json_mock_frame(payload, expected_provider=expected_provider)


def make_spribe_aviator_parser(expected_provider: str):
    """Build a Spribe Aviator SFS2X parser bound to a specific provider ID."""

    def _parse(payload: str | bytes) -> DecodedRoundEvent | None:
        return parse_spribe_aviator_frame(payload, expected_provider=expected_provider)

    return _parse


__all__ = [
    "make_spribe_aviator_parser",
    "parse_bcgame_crash_frame",
    "parse_football_super_hero_frame",
    "parse_spribe_aviator_frame",
]
