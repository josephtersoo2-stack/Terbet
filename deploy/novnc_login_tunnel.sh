#!/usr/bin/env bash
set -euo pipefail

# Phone-friendly localhost-only noVNC tunnel for one-time sportsbook logins, 2FA, or CAPTCHAs.
# Usage: bash deploy/novnc_login_tunnel.sh <bcgame|football|ilotbet> [URL]

PROVIDER="${1:-}"
CUSTOM_URL="${2:-}"
APP_DIR="/opt/terbet"
ENV_FILE="${APP_DIR}/.env"
DISPLAY_NUM=":98"
VNC_PORT="5998"
NOVNC_PORT="6080"

case "$PROVIDER" in
  bcgame)
    DEFAULT_URL="https://bc.game/game/crash"
    PROXY_VAR="TERBET_PROXY_BCGAME"
    ;;
  football)
    DEFAULT_URL="https://www.football.com/ng/games/super-hero"
    PROXY_VAR="TERBET_PROXY_FOOTBALL"
    ;;
  ilotbet)
    DEFAULT_URL="https://www.ilotbet.com/games/best-aviator"
    PROXY_VAR="TERBET_PROXY_ILOTBET"
    ;;
  *)
    echo "Usage: $0 <bcgame|football|ilotbet> [URL]" >&2
    exit 1
    ;;
esac

TARGET_URL="${CUSTOM_URL:-$DEFAULT_URL}"
PROFILE_DIR="${APP_DIR}/profiles/${PROVIDER}"

# Load proxy & cache settings from .env without printing secrets
PROXY_URL=""
if [[ -f "$ENV_FILE" ]]; then
  set -a
  # shellcheck disable=SC1090
  source "$ENV_FILE"
  set +a
  PROXY_URL="${!PROXY_VAR:-}"
fi

APOSTATE_CACHE="${APOSTATE_CACHE_DIR:-/home/terbet/.cache/apostate}"
PIDS=()

cleanup() {
  echo ""
  echo "==> Shutting down temporary VNC/noVNC/Xvfb tunnel processes..."
  for pid in "${PIDS[@]}"; do
    if kill -0 "$pid" 2>/dev/null; then
      kill "$pid" 2>/dev/null || true
      wait "$pid" 2>/dev/null || true
    fi
  done
  echo "==> All tunnel processes killed."
  echo "==> Remember to restart the worker: sudo systemctl start terbet-worker.service"
}
trap cleanup EXIT INT TERM

echo "==> Stopping terbet-worker.service to avoid persistent profile lock collision..."
sudo systemctl stop terbet-worker.service || true
mkdir -p "$PROFILE_DIR"

echo "==> Starting temporary private display ${DISPLAY_NUM} (localhost-only, never public)"
Xvfb "$DISPLAY_NUM" -screen 0 1280x800x24 -nolisten tcp >/tmp/terbet-novnc-xvfb.log 2>&1 &
PIDS+=($!)
sleep 1

DISPLAY="$DISPLAY_NUM" openbox >/tmp/terbet-novnc-openbox.log 2>&1 &
PIDS+=($!)

x11vnc -display "$DISPLAY_NUM" -localhost -rfbport "$VNC_PORT" -nopw -forever -shared >/tmp/terbet-novnc-x11vnc.log 2>&1 &
PIDS+=($!)

websockify --web=/usr/share/novnc "127.0.0.1:${NOVNC_PORT}" "127.0.0.1:${VNC_PORT}" >/tmp/terbet-novnc-ws.log 2>&1 &
PIDS+=($!)

VPS_IP="$(hostname -I 2>/dev/null | awk '{print $1}' || echo '<VPS_IP>')"
echo ""
echo "=================================================================="
echo "Provider: ${PROVIDER}"
echo "Profile:  ${PROFILE_DIR}"
echo "Proxy:    $(if [[ -n "$PROXY_URL" ]]; then echo "configured (${PROXY_VAR})"; else echo "none (direct)"; fi)"
echo ""
echo "In Termius / Termux on your phone, open a NEW port-forward session:"
echo "  ssh -L ${NOVNC_PORT}:127.0.0.1:${NOVNC_PORT} terbet@${VPS_IP}"
echo ""
echo "Then open in your phone browser:"
echo "  http://127.0.0.1:${NOVNC_PORT}/vnc.html"
echo ""
echo "Complete login/2FA/CAPTCHA, then press Ctrl+C here to kill VNC."
echo "=================================================================="
echo ""

DISPLAY="$DISPLAY_NUM" APOSTATE_CACHE_DIR="$APOSTATE_CACHE" PROVIDER_PROFILE="$PROFILE_DIR" PROVIDER_URL="$TARGET_URL" PROVIDER_PROXY="$PROXY_URL" \
  "${APP_DIR}/.venv/bin/python" - <<'PYEOF'
import asyncio, os
import apostate

async def main():
    profile_dir = os.environ["PROVIDER_PROFILE"]
    url = os.environ["PROVIDER_URL"]
    proxy = os.environ.get("PROVIDER_PROXY") or None
    cache_dir = os.environ.get("APOSTATE_CACHE_DIR") or None

    kwargs = {
        "fingerprint_platform": "windows",
        "timezone": "Africa/Lagos",
        "locale": "en-NG",
        "geoip": proxy is not None,
        "headless": False,
        "context_options": {"timezone_id": "Africa/Lagos", "locale": "en-NG"},
    }
    if proxy:
        kwargs["proxy"] = proxy
    if cache_dir:
        kwargs["cache_dir"] = cache_dir

    ctx = await apostate.launch_persistent_context_async(profile_dir, **kwargs)
    page = ctx.pages[0] if ctx.pages else await ctx.new_page()
    await page.goto(url, wait_until="domcontentloaded")
    try:
        while True:
            await asyncio.sleep(1)
    except asyncio.CancelledError:
        pass
    finally:
        await ctx.close()

try:
    asyncio.run(main())
except KeyboardInterrupt:
    pass
PYEOF
