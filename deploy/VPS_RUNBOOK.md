# TerBet VPS Worker — Phone-Only Ops Runbook

## 1. cPanel Environment Variables & Health Cron
Set in cPanel **Setup Python App** (`~/terbet-api/.env`):
```env
TERBET_WORKER_API_TOKEN=<generate-64-char-random-secret>
TELEGRAM_BOT_TOKEN=<bot-token-from-BotFather>
TELEGRAM_CHAT_ID=<your-telegram-chat-id>
REALTIME_DRIVER=ably
ABLY_API_KEY=<app_id>.<key_id>:<key_secret>
```
Add a **2-minute cPanel Cron Job**:
```bash
*/2 * * * * /home/tersoona/virtualenv/terbet-api/3.12/bin/python /home/tersoona/terbet-api/manage.py check_worker_health >/dev/null 2>&1
```

## 2. Contabo Cloud VPS 6 Provisioning (Termius / Termux)
Recommended spec: **Ubuntu 24.04 LTS (`x86_64`)**, 6 vCPU, 12 GB RAM, 100 GB NVMe.
```bash
ssh root@<VPS_IP>
curl -fsSL https://raw.githubusercontent.com/josephtersoo2-stack/Terbet/main/deploy/setup_vps.sh -o /tmp/setup_vps.sh
sudo bash /tmp/setup_vps.sh https://github.com/josephtersoo2-stack/Terbet.git main
```
Edit secrets (`chmod 600` preserved):
```bash
sudo -u terbet nano /opt/terbet/.env
```
Populate `TERBET_WORKER_API_TOKEN`, `TERBET_ABLY_API_KEY`, and your 3 sticky Nigerian proxy URLs.

## 3. One-Time Provider Logins (Localhost-Only noVNC Tunnel)
Never open VNC ports publicly. Log in once per provider so cookies bind to the exact persistent Apostate fingerprint and sticky Nigerian proxy IP:
```bash
ssh terbet@<VPS_IP>
bash /opt/terbet/deploy/novnc_login_tunnel.sh bcgame
# In a second Termius/Termux port-forward session:
#   ssh -L 6080:127.0.0.1:6080 terbet@<VPS_IP>
# Open http://127.0.0.1:6080/vnc.html in your phone browser, log in, then Ctrl+C the script.
bash /opt/terbet/deploy/novnc_login_tunnel.sh football
bash /opt/terbet/deploy/novnc_login_tunnel.sh ilotbet
```
Start the worker once all 3 sessions are saved:
```bash
sudo systemctl start terbet-worker.service
sudo journalctl -u terbet-worker.service -f
```
Optional midnight `Africa/Lagos` safe restart cron (`crontab -e` as `terbet`, server UTC `23:00`):
```cron
0 23 * * * /bin/bash /opt/terbet/deploy/safe_daily_restart.sh >> /opt/terbet/data/daily_restart.log 2>&1
```

## 4. GitHub Actions Secrets (`deploy_worker.yml`)
Configure under **GitHub Repo → Settings → Secrets and variables → Actions**:
- `VPS_HOST` — Contabo VPS IP/hostname
- `VPS_USER` — `terbet`
- `VPS_SSH_PORT` — optional (defaults to `22`)
- `VPS_SSH_KEY` — private SSH key matching `/home/terbet/.ssh/authorized_keys`
- `TERBET_API_BASE_URL` — `https://api.tersoo.name.ng`
- `TERBET_WORKER_API_TOKEN` — exact same bearer token configured on cPanel and VPS `.env`
- `TERBET_WORKER_ID` — `terbet-vps-01`

## 5. Staged Rollout Checklist
1. **Stage A (`OBSERVE_ONLY`, 24h):** Confirm all 3 providers stay `ONLINE`, `< 20s` WS age, verified NG proxy IPs, zero unexpected `AUTH_REQUIRED`, and clean Telegram/dashboard hydration.
2. **Stage B (`PAPER`, 48–72h):** Promote via Django Unfold (`WorkerProviderPolicy`). Verify triggers, tie-breaks, Dynamic Exposure Reservation, and zero duplicate journal/outbox entries.
3. **Stage C (`LIVE`, 1 provider, 1 game):** Confirm 100% balance vs. `CloudBetLedger` reconciliation match before enabling all 3 providers in parallel.

## 6. Emergency Stop & Manual Rollback
- **Immediate Fleet Halt (Dashboard / Unfold):** Tap **Emergency Stop** in `admin.tersoo.name.ng/#/vps-fleet` (persists in local SQLite `worker_kv` even if Ably/Django drop).
- **Emergency Stop via SSH:**
  ```bash
  sudo systemctl stop terbet-worker.service
  ```
- **Manual Rollback to Previous Commit & DB Backup:**
  ```bash
  ls -lt /opt/terbet/backups/
  cd /opt/terbet && git log -n 5 --oneline
  git checkout <PREV_COMMIT>
  echo "TERBET_GIT_COMMIT=<PREV_COMMIT>" > /opt/terbet/data/release.env
  sudo systemctl restart terbet-worker.service
  sudo journalctl -u terbet-worker.service -n 50 --no-pager
  ```
