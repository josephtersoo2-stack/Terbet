"""Local 127.0.0.1 HTTP + RFC 6455 WebSocket mock server simulating all 6 TerBet games."""

from __future__ import annotations

import asyncio
import base64
from collections import defaultdict
import hashlib
import json
import struct
from typing import Any

WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

ALL_GAMES: tuple[tuple[str, str], ...] = (
    ("bcgame", "crash"),
    ("bcgame", "game_2"),
    ("football", "super_hero"),
    ("football", "game_2"),
    ("ilotbet", "best_aviator"),
    ("ilotbet", "game_2"),
)


def _encode_ws_text_frame(text: str) -> bytes:
    payload = text.encode("utf-8")
    length = len(payload)
    if length < 126:
        return bytes([0x81, length]) + payload
    if length < 65536:
        return bytes([0x81, 126]) + struct.pack("!H", length) + payload
    return bytes([0x81, 127]) + struct.pack("!Q", length) + payload


def _game_inner_html(provider: str, game: str, ws_path: str) -> str:
    return f"""<!doctype html>
<html>
<head>
  <meta charset="utf-8" />
  <title>{provider}/{game}</title>
  <script src="/analytics/tracker.js"></script>
  <style>
    body {{ font-family: sans-serif; background: #0b1320; color: #f8fafc; margin: 16px; }}
    .overlay {{ display: none; position: fixed; inset: 0; background: rgba(0,0,0,0.8); color: #fbbf24; align-items: center; justify-content: center; font-size: 24px; }}
    .overlay.visible {{ display: flex; }}
  </style>
</head>
<body>
  <h1 id="game-title">{provider} / {game}</h1>
  <div>Balance: <span id="balance">50000.00</span></div>
  <div>Last Round: <span id="last-round">—</span></div>
  <div>Multiplier: <span id="last-mult">—</span></div>
  <div>
    <input id="stake-input" type="text" value="50.00" />
    <button id="bet-button" type="button">Bet</button>
  </div>
  <div id="connection-overlay" class="overlay" data-overlay="connection">Connection...</div>
  <div id="auth-wall" class="overlay" data-auth-wall="true" data-auth-reason="captcha_or_login">Please verify you are human / Log in to continue</div>
  <script>
    window.__betClicks = 0;
    document.getElementById('bet-button').addEventListener('click', () => {{
      window.__betClicks += 1;
      window.__lastStake = document.getElementById('stake-input').value;
    }});
    window.__wsMessages = [];
    const ws = new WebSocket(`ws://${{location.host}}{ws_path}`);
    ws.onmessage = (ev) => {{
      window.__wsMessages.push(ev.data);
      try {{
        const msg = JSON.parse(ev.data);
        if (msg.type === 'CONTROL') {{
          if (msg.action === 'show_overlay') {{
            document.getElementById('connection-overlay').classList.add('visible');
          }} else if (msg.action === 'hide_overlay') {{
            document.getElementById('connection-overlay').classList.remove('visible');
          }} else if (msg.action === 'show_auth_wall') {{
            document.getElementById('auth-wall').classList.add('visible');
          }} else if (msg.action === 'hide_auth_wall') {{
            document.getElementById('auth-wall').classList.remove('visible');
          }}
        }} else if (msg.round_id) {{
          document.getElementById('last-round').textContent = msg.round_id;
          if (msg.crash_multiplier) {{
            document.getElementById('last-mult').textContent = msg.crash_multiplier + 'x';
          }}
        }}
      }} catch (_) {{}}
    }};
    ws.onopen = () => {{ window.__wsConnected = true; }};
  </script>
</body>
</html>"""


def _nested_iframe_host_html(provider: str, game: str, frame_src: str) -> str:
    return f"""<!doctype html>
<html>
<head>
  <meta charset="utf-8" />
  <title>{provider}/{game} (Host)</title>
  <script src="/analytics/tracker.js"></script>
  <style>
    body {{ font-family: sans-serif; background: #0f172a; color: #e2e8f0; margin: 0; padding: 12px; }}
    iframe {{ width: 100%; height: 420px; border: 1px solid #334155; }}
  </style>
</head>
<body>
  <h2 id="host-title">{provider} Host Shell</h2>
  <iframe id="game-frame" src="{frame_src}"></iframe>
</body>
</html>"""


class MockProviderServer:
    """Async 127.0.0.1 HTTP + WebSocket server simulating all 6 crash games."""

    def __init__(self) -> None:
        self._server: asyncio.AbstractServer | None = None
        self.port: int = 0
        self._clients: dict[tuple[str, str], set[asyncio.StreamWriter]] = defaultdict(set)
        self._frozen: set[tuple[str, str]] = set()
        self.analytics_requests: list[str] = []
        self.ws_connections_count: dict[tuple[str, str], int] = defaultdict(int)
        self.page_requests_count: dict[tuple[str, str], int] = defaultdict(int)

    def url_for(self, provider: str, game: str) -> str:
        return f"http://127.0.0.1:{self.port}/games/{provider}/{game}"

    def analytics_url(self) -> str:
        return f"http://127.0.0.1:{self.port}/analytics/tracker.js"

    def is_connected(self, provider: str, game: str) -> bool:
        return bool(self._clients.get((provider, game)))

    async def wait_for_all_ws(self, games: tuple[tuple[str, str], ...] = ALL_GAMES, timeout: float = 10.0) -> None:
        deadline = asyncio.get_running_loop().time() + timeout
        while asyncio.get_running_loop().time() < deadline:
            if all(self.is_connected(p, g) for p, g in games):
                return
            await asyncio.sleep(0.05)
        missing = [(p, g) for p, g in games if not self.is_connected(p, g)]
        raise TimeoutError(f"Mock WS clients not connected before timeout: {missing}")

    async def start(self) -> MockProviderServer:
        self._server = await asyncio.start_server(self._handle_client, "127.0.0.1", 0)
        self.port = int(self._server.sockets[0].getsockname()[1])
        return self

    async def stop(self) -> None:
        for writers in list(self._clients.values()):
            for w in list(writers):
                w.close()
        self._clients.clear()
        if self._server is not None:
            self._server.close()
            await self._server.wait_closed()
            self._server = None

    async def _send_json(self, provider: str, game: str, payload: dict[str, Any], *, force: bool = False) -> int:
        key = (provider, game)
        if not force and key in self._frozen:
            return 0
        frame = _encode_ws_text_frame(json.dumps(payload))
        dead: list[asyncio.StreamWriter] = []
        sent = 0
        for writer in list(self._clients.get(key, ())):
            try:
                writer.write(frame)
                await writer.drain()
                sent += 1
            except Exception:
                dead.append(writer)
        for writer in dead:
            self._clients[key].discard(writer)
        return sent

    async def push_round(
        self,
        provider: str,
        game: str,
        round_id: str,
        crash_multiplier: str,
        *,
        next_round_id: str | None = None,
    ) -> int:
        payload: dict[str, Any] = {
            "provider": provider,
            "game": game,
            "type": "ROUND",
            "round_id": round_id,
            "crash_multiplier": crash_multiplier,
        }
        if next_round_id is not None:
            payload["next_round_id"] = next_round_id
        return await self._send_json(provider, game, payload)

    async def push_window_open(self, provider: str, game: str, round_id: str) -> int:
        return await self._send_json(
            provider,
            game,
            {
                "provider": provider,
                "game": game,
                "type": "BETTING_OPEN",
                "round_id": round_id,
            },
        )

    async def push_overlay(self, provider: str, game: str, *, visible: bool) -> int:
        return await self._send_json(
            provider,
            game,
            {"type": "CONTROL", "action": "show_overlay" if visible else "hide_overlay"},
            force=True,
        )

    async def push_auth_wall(self, provider: str, game: str, *, visible: bool) -> int:
        return await self._send_json(
            provider,
            game,
            {"type": "CONTROL", "action": "show_auth_wall" if visible else "hide_auth_wall"},
            force=True,
        )

    def freeze_feed(self, provider: str, game: str, *, frozen: bool = True) -> None:
        key = (provider, game)
        if frozen:
            self._frozen.add(key)
        else:
            self._frozen.discard(key)

    async def _send_http(self, writer: asyncio.StreamWriter, status: str, content_type: str, body: bytes) -> None:
        headers = (
            f"HTTP/1.1 {status}\r\n"
            f"Content-Type: {content_type}\r\n"
            f"Content-Length: {len(body)}\r\n"
            "Connection: close\r\n\r\n"
        ).encode("ascii")
        writer.write(headers + body)
        await writer.drain()
        writer.close()

    async def _handle_client(self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
        try:
            raw_headers = await asyncio.wait_for(reader.readuntil(b"\r\n\r\n"), timeout=5)
        except Exception:
            writer.close()
            return

        lines = raw_headers.decode("utf-8", errors="replace").split("\r\n")
        if not lines:
            writer.close()
            return
        req_parts = lines[0].split(" ")
        if len(req_parts) < 2:
            writer.close()
            return
        path = req_parts[1].split("?", 1)[0]

        headers: dict[str, str] = {}
        for line in lines[1:]:
            if ":" in line:
                k, v = line.split(":", 1)
                headers[k.strip().lower()] = v.strip()

        if path.startswith("/ws/"):
            parts = path.strip("/").split("/")
            if len(parts) == 3 and headers.get("upgrade", "").lower() == "websocket":
                provider, game = parts[1], parts[2]
                await self._handle_ws(reader, writer, provider, game, headers.get("sec-websocket-key", ""))
                return
            await self._send_http(writer, "400 Bad Request", "text/plain", b"Bad WS path")
            return

        if path.startswith("/analytics/"):
            self.analytics_requests.append(path)
            await self._send_http(writer, "200 OK", "application/javascript", b"window.__trackerLoaded = true;")
            return

        if path.startswith("/frames/"):
            parts = path.strip("/").split("/")
            if len(parts) == 3:
                provider, game = parts[1], parts[2]
                html = _game_inner_html(provider, game, f"/ws/{provider}/{game}").encode("utf-8")
                await self._send_http(writer, "200 OK", "text/html; charset=utf-8", html)
                return

        if path.startswith("/games/"):
            parts = path.strip("/").split("/")
            if len(parts) == 3:
                provider, game = parts[1], parts[2]
                self.page_requests_count[(provider, game)] += 1
                if provider == "ilotbet" and game == "best_aviator":
                    html = _nested_iframe_host_html(
                        provider, game, f"/frames/{provider}/{game}"
                    ).encode("utf-8")
                else:
                    html = _game_inner_html(provider, game, f"/ws/{provider}/{game}").encode("utf-8")
                await self._send_http(writer, "200 OK", "text/html; charset=utf-8", html)
                return

        await self._send_http(writer, "404 Not Found", "text/plain", b"Not Found")

    async def _handle_ws(
        self,
        reader: asyncio.StreamReader,
        writer: asyncio.StreamWriter,
        provider: str,
        game: str,
        sec_key: str,
    ) -> None:
        accept = base64.b64encode(hashlib.sha1((sec_key + WS_GUID).encode("ascii")).digest()).decode("ascii")
        resp = (
            "HTTP/1.1 101 Switching Protocols\r\n"
            "Upgrade: websocket\r\n"
            "Connection: Upgrade\r\n"
            f"Sec-WebSocket-Accept: {accept}\r\n\r\n"
        ).encode("ascii")
        writer.write(resp)
        await writer.drain()

        key = (provider, game)
        self._clients[key].add(writer)
        self.ws_connections_count[key] += 1
        try:
            while True:
                hdr = await reader.readexactly(2)
                opcode = hdr[0] & 0x0F
                masked = (hdr[1] & 0x80) != 0
                length = hdr[1] & 0x7F
                if length == 126:
                    length = struct.unpack("!H", await reader.readexactly(2))[0]
                elif length == 127:
                    length = struct.unpack("!Q", await reader.readexactly(8))[0]
                if masked:
                    await reader.readexactly(4)
                if length:
                    await reader.readexactly(length)
                if opcode == 0x8:  # Close
                    break
        except (asyncio.IncompleteReadError, ConnectionResetError, BrokenPipeError):
            pass
        finally:
            self._clients[key].discard(writer)
            writer.close()

    async def __aenter__(self) -> MockProviderServer:
        return await self.start()

    async def __aexit__(self, *args: object) -> None:
        await self.stop()
