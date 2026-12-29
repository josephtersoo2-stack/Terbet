#!/usr/bin/env bash
set -euo pipefail

# Idempotent Contabo Ubuntu 24.04 LTS (x86_64) provisioning script for TerBet VPS Worker.
# Run as root (or via sudo): sudo bash deploy/setup_vps.sh [REPO_URL] [BRANCH]

REPO_URL="${1:-https://github.com/josephtersoo2-stack/Terbet.git}"
REPO_BRANCH="${2:-main}"
APP_DIR="/opt/terbet"
WORKER_USER="terbet"

if [[ "$(id -u)" -ne 0 ]]; then
  echo "ERROR: Run setup_vps.sh as root (or with sudo)." >&2
  exit 1
fi

ARCH="$(uname -m)"
if [[ "$ARCH" != "x86_64" ]]; then
  echo "ERROR: Unsupported architecture '$ARCH' (x86_64 required)." >&2
  exit 1
fi

if [[ -f /etc/os-release ]]; then
  # shellcheck disable=SC1091
  source /etc/os-release
  if [[ "${ID:-}" != "ubuntu" ]] || [[ "${VERSION_ID%%.*}" -lt 24 ]]; then
    echo "ERROR: Ubuntu 24.04 LTS or newer required (detected: ${PRETTY_NAME:-unknown})." >&2
    exit 1
  fi
fi

echo "==> 1. Creating non-root user '$WORKER_USER'"
if ! id "$WORKER_USER" &>/dev/null; then
  adduser --disabled-password --gecos "TerBet Worker" "$WORKER_USER"
fi

mkdir -p "/home/${WORKER_USER}/.ssh" "/home/${WORKER_USER}/.cache/apostate"
chmod 700 "/home/${WORKER_USER}/.ssh"
if [[ -f /root/.ssh/authorized_keys ]] && [[ ! -s "/home/${WORKER_USER}/.ssh/authorized_keys" ]]; then
  cp /root/.ssh/authorized_keys "/home/${WORKER_USER}/.ssh/authorized_keys"
fi
if [[ -n "${SUDO_USER:-}" ]] && [[ -f "/home/${SUDO_USER}/.ssh/authorized_keys" ]] && [[ ! -s "/home/${WORKER_USER}/.ssh/authorized_keys" ]]; then
  cp "/home/${SUDO_USER}/.ssh/authorized_keys" "/home/${WORKER_USER}/.ssh/authorized_keys"
fi
if [[ -f "/home/${WORKER_USER}/.ssh/authorized_keys" ]]; then
  chmod 600 "/home/${WORKER_USER}/.ssh/authorized_keys"
fi
chown -R "${WORKER_USER}:${WORKER_USER}" "/home/${WORKER_USER}/.ssh" "/home/${WORKER_USER}/.cache"

echo "==> 2. Hardening SSH (only disables password auth if authorized_keys is non-empty)"
if [[ -s "/home/${WORKER_USER}/.ssh/authorized_keys" ]]; then
  cat >/etc/ssh/sshd_config.d/99-terbet-hardening.conf <<'EOF'
PasswordAuthentication no
PubkeyAuthentication yes
PermitRootLogin prohibit-password
EOF
  systemctl reload ssh || systemctl reload sshd || true
  echo "    SSH key-only auth enabled."
else
  echo "    WARNING: /home/${WORKER_USER}/.ssh/authorized_keys is empty; leaving PasswordAuthentication unchanged to avoid lockout."
fi

echo "==> 3. Installing OS packages & Chromium/Patchright runtime dependencies"
export DEBIAN_FRONTEND=noninteractive
apt-get update -qq
apt-get install -y --no-install-recommends \
  python3.12 \
  python3.12-venv \
  python3-pip \
  git \
  ufw \
  xvfb \
  zstd \
  sqlite3 \
  curl \
  jq \
  x11vnc \
  openbox \
  novnc \
  websockify \
  ca-certificates \
  fonts-liberation \
  libasound2t64 \
  libatk-bridge2.0-0t64 \
  libatk1.0-0t64 \
  libcups2t64 \
  libdbus-1-3 \
  libdrm2 \
  libgbm1 \
  libgtk-3-0t64 \
  libnspr4 \
  libnss3 \
  libx11-xcb1 \
  libxcomposite1 \
  libxdamage1 \
  libxfixes3 \
  libxkbcommon0 \
  libxrandr2 \
  libxss1 \
  xdg-utils

echo "==> 4. Configuring ufw firewall (zero public VNC ports)"
ufw default deny incoming
ufw default allow outgoing
ufw allow OpenSSH
ufw --force enable

echo "==> 5. Ensuring 4G swapfile and swappiness=10"
if [[ ! -f /swapfile ]]; then
  fallocate -l 4G /swapfile || dd if=/dev/zero of=/swapfile bs=1M count=4096 status=none
  chmod 600 /swapfile
  mkswap /swapfile
  swapon /swapfile
fi
if ! grep -q '^/swapfile ' /etc/fstab; then
  echo '/swapfile none swap sw 0 0' >> /etc/fstab
fi
cat >/etc/sysctl.d/99-terbet.conf <<'EOF'
vm.swappiness=10
EOF
sysctl -p /etc/sysctl.d/99-terbet.conf >/dev/null || true

echo "==> 6. Cloning/updating TerBet repository into $APP_DIR"
mkdir -p "$APP_DIR"
if [[ ! -d "${APP_DIR}/.git" ]]; then
  git clone --branch "$REPO_BRANCH" "$REPO_URL" "$APP_DIR"
else
  git -C "$APP_DIR" fetch --all --prune
  git -C "$APP_DIR" checkout "$REPO_BRANCH"
  git -C "$APP_DIR" pull --ff-only origin "$REPO_BRANCH"
fi

mkdir -p \
  "${APP_DIR}/data" \
  "${APP_DIR}/backups" \
  "${APP_DIR}/profiles/bcgame" \
  "${APP_DIR}/profiles/football" \
  "${APP_DIR}/profiles/ilotbet"

if [[ ! -f "${APP_DIR}/.env" ]]; then
  cp "${APP_DIR}/deploy/.env.worker.example" "${APP_DIR}/.env"
  chmod 600 "${APP_DIR}/.env"
fi

if [[ ! -f "${APP_DIR}/data/release.env" ]]; then
  INIT_SHA="$(git -C "$APP_DIR" rev-parse HEAD)"
  echo "TERBET_GIT_COMMIT=${INIT_SHA}" > "${APP_DIR}/data/release.env"
fi

chown -R "${WORKER_USER}:${WORKER_USER}" "$APP_DIR"

echo "==> 7. Creating venv and installing worker dependencies + Apostate Chromium + Windows fonts"
sudo -u "$WORKER_USER" -H bash -lc "
  set -euo pipefail
  cd '${APP_DIR}/worker'
  if [[ ! -d '${APP_DIR}/.venv' ]]; then
    python3.12 -m venv '${APP_DIR}/.venv'
  fi
  '${APP_DIR}/.venv/bin/pip' install --upgrade pip --quiet
  '${APP_DIR}/.venv/bin/pip' install -r requirements.txt --quiet
  APOSTATE_CACHE_DIR='/home/${WORKER_USER}/.cache/apostate' '${APP_DIR}/.venv/bin/apostate' install
  APOSTATE_CACHE_DIR='/home/${WORKER_USER}/.cache/apostate' '${APP_DIR}/.venv/bin/apostate' fonts install windows || true
"

echo "==> 8. Installing systemd units and narrowly scoped sudoers rule"
install -m 644 "${APP_DIR}/deploy/terbet-xvfb.service" /etc/systemd/system/terbet-xvfb.service
install -m 644 "${APP_DIR}/deploy/terbet-worker.service" /etc/systemd/system/terbet-worker.service
install -m 644 "${APP_DIR}/deploy/terbet-websockify.service" /etc/systemd/system/terbet-websockify.service

cat >/etc/sudoers.d/terbet-worker <<'EOF'
terbet ALL=(root) NOPASSWD: /usr/bin/systemctl start terbet-worker.service, /usr/bin/systemctl stop terbet-worker.service, /usr/bin/systemctl restart terbet-worker.service, /usr/bin/systemctl status terbet-worker.service, /usr/bin/systemctl is-active terbet-worker.service, /usr/bin/systemctl start terbet-xvfb.service, /usr/bin/systemctl stop terbet-xvfb.service, /usr/bin/systemctl restart terbet-xvfb.service, /usr/bin/systemctl status terbet-xvfb.service, /usr/bin/systemctl is-active terbet-xvfb.service, /usr/bin/systemctl start terbet-websockify.service, /usr/bin/systemctl stop terbet-websockify.service, /usr/bin/systemctl restart terbet-websockify.service, /usr/bin/systemctl status terbet-websockify.service, /usr/bin/systemctl is-active terbet-websockify.service, /usr/bin/journalctl -u terbet-worker*, /usr/bin/journalctl -u terbet-xvfb*, /usr/bin/journalctl -u terbet-websockify*
EOF
chmod 440 /etc/sudoers.d/terbet-worker
visudo -cf /etc/sudoers.d/terbet-worker

systemctl daemon-reload
systemctl enable terbet-xvfb.service terbet-websockify.service terbet-worker.service
systemctl start terbet-xvfb.service terbet-websockify.service

echo ""
echo "=================================================================="
echo "TerBet VPS provisioning complete! Service NOT started yet."
echo "Next steps:"
echo "  1. Edit ${APP_DIR}/.env with real secrets & sticky NG proxy URLs"
echo "     (keep chmod 600 ${APP_DIR}/.env)."
echo "  2. Log in once to each provider via localhost-only tunnel:"
echo "     sudo -u terbet bash ${APP_DIR}/deploy/novnc_login_tunnel.sh bcgame"
echo "     sudo -u terbet bash ${APP_DIR}/deploy/novnc_login_tunnel.sh football"
echo "     sudo -u terbet bash ${APP_DIR}/deploy/novnc_login_tunnel.sh ilotbet"
echo "  3. Start worker: sudo systemctl start terbet-worker.service"
echo "  4. Tail logs:    sudo journalctl -u terbet-worker.service -f"
echo "=================================================================="
