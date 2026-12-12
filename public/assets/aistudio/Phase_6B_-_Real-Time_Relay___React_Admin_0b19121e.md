# Phase 6B Implementation Plan: Real-Time Relay (Ably) & React + Vite Admin Dashboard (TerBet)

> **AGENT EXECUTION HEADER (READ FIRST — MANDATORY):**
> * **Strict Scope Boundary:** In this sub-phase, you are **ONLY** permitted to create and edit files inside `server/api/`, `server/terbet_backend/settings.py`, `server/requirements.txt`, `web/`, `docs/openapi.json`, and `.cpanel.yml`. **DO NOT** modify `app/` (Android) or create `server/terbet_agent/` (reserved for Phase 6C).
> * **Prerequisite:** Phase 6A (`api.tersoo.name.ng` running Django 5.2 LTS, `django-unfold`, SimpleJWT, and `docs/openapi.json`) is live on cPanel.
> * **cPanel Deployment Constraint (NO SSH):** Shell/SSH is disabled on account `tersoona`. Both the Django API (`server/`) and the compiled React Admin static bundle (`web/dist/`) MUST deploy via **cPanel Git™ Version Control** using `.cpanel.yml` (`Update from Remote → Deploy HEAD Commit`). Therefore, `web/dist/` MUST be built (`npm run build`) and committed to Git (do not ignore `web/dist/` in `.gitignore`).
> * **Real-Time Constraint (WSGI):** Django runs on Phusion Passenger (WSGI) and cannot hold WebSockets. All real-time pub/sub MUST route through the abstracted `RealtimePublisher` using **Ably REST** now (allowing a zero-rewrite swap to Django Channels + Redis on a VPS later).
> * **Hard STOP Gate:** Complete all tasks in Section 5, pass every verification command in Section 6, re-export `docs/openapi.json`, commit the built `web/dist/`, and **STOP** to report results so the user can push to GitHub and run `Deploy HEAD Commit` in cPanel before starting Phase 6C.

---

## 1. Real-Time Architecture & Channel Design

```text
+----------------------------------------------------------------------------------------------------------+
|                                   ABLY REAL-TIME RELAY (WebSockets)                                      |
|                                                                                                          |
|   Channel: admin:fleet                  Channel: user:<id>:events         Channel: device:<uuid>:commands|
|   - Online/Offline Presence             - Per-user live state log         - REMOTE_PAUSE                 |
|   - State transitions & 10s heartbeats  - Bet settled / Target hit        - REMOTE_EMERGENCY_STOP        |
|                                                                           - PUSH_OTA_SELECTOR            |
|                                                                           - FORCE_LOGOUT                 |
+--------------------^----------------------------------^----------------------------------|---------------+
                     | (Ably TokenRequest Auth)         | (REST HTTP Publish)              | (WS Push)
                     |                                  |                                  v
+--------------------+------------------+     +---------+----------------------------------+---------------+
| REACT + VITE ADMIN SPA (web/dist/)    |     | DJANGO 5.2 BACKEND (api.tersoo.name.ng)                    |
| Hosted statically by LiteSpeed at     |<--->| - POST /terbet-api/v1/realtime/token/ (Scoped Ably Auth)   |
| admin.tersoo.name.ng                  |     | - POST /terbet-api/v1/realtime/heartbeat/ (10s state sync) |
| - Live Subscriber Fleet Grid          |     | - POST /terbet-api/v1/admin-api/devices/<uuid>/command/    |
| - User Drill-Down & Tab Inspector     |     | - GET  /terbet-api/v1/admin-api/fleet/                     |
| - 2-Way Remote Kill / Pause Controls  |     | - GET  /terbet-api/v1/admin-api/analytics/overview/        |
| - P&L Charts, Heatmaps & CSV Export   |     | - RealtimePublisher (Ably now -> Channels on VPS later)    |
+---------------------------------------+     +------------------------------------------------------------+
```

**Critical Bandwidth Rule:** Android clients MUST **never** stream 80ms multiplier ticks to Django or Ably. Only stream:
1. **Discrete State Transitions:** `SESSION_STARTED`, `TRIGGER_MET`, `BET_PLACED`, `BET_SETTLED`, `TARGET_HIT`, `STOP_LOSS_HIT`, `DESYNC_PAUSED`, `DOM_BREAK`, `EMERGENCY_STOP`.
2. **Lightweight Heartbeats (every 10 seconds while active):** `active_tab_title`, `provider_id`, `game_id`, `execution_mode`, `current_step`, `max_steps`, `live_balance`, `session_profit`, `is_running`.

---

## 2. Backend Additions & Live Domain Fixes (`server/`)

### 2.1 Pin Ably Python SDK (`server/requirements.txt`)
Pin the v2/v3 `ably` package (`<4.0`) so `from ably import AblyRest` stays deterministic and avoids v4 package split issues:
```text
ably>=2.0.7,<4.0
```

### 2.2 Live Domain CORS & CSRF (`server/terbet_backend/settings.py` & `.env.example`)
Ensure `settings.py` reads both `CORS_ALLOWED_ORIGINS` and `CSRF_TRUSTED_ORIGINS` from `.env`:
```env
# Live cPanel .env values for tersoo.name.ng
CORS_ALLOWED_ORIGINS=https://admin.tersoo.name.ng,http://localhost:5173
CSRF_TRUSTED_ORIGINS=https://api.tersoo.name.ng,https://admin.tersoo.name.ng

# Real-Time Relay
REALTIME_DRIVER=ably          # 'ably' on cPanel WSGI | 'channels' on VPS | 'noop' in tests
ABLY_API_KEY=your_app_id.key_id:key_secret
```

### 2.3 Phase 6A Admin Polish Fix (`server/api/models.py`)
Inside `CloudStrategy`, add `Meta` to fix the sidebar label (`Cloud strategys` → `Cloud strategies`):
```python
class CloudStrategy(models.Model):
    # ... existing fields ...
    class Meta:
        verbose_name_plural = "Cloud strategies"
```

### 2.4 New Models (`server/api/models.py`)
Add two models to track live fleet state and audit every remote admin command (register both in `server/api/admin.py` using `unfold.admin.ModelAdmin`):

```python
class BotLiveSession(models.Model):
    """Stores the latest real-time snapshot per user device for instant dashboard hydration."""
    STATUS_CHOICES = [
        ("ONLINE_IDLE", "Online (Idle)"),
        ("RUNNING", "Running"),
        ("PAUSED", "Paused"),
        ("DESYNC_HOLD", "Desync Hold"),
        ("ERROR", "Error"),
        ("OFFLINE", "Offline"),
    ]
    user = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.CASCADE, related_name="live_sessions")
    device = models.OneToOneField(UserDevice, on_delete=models.CASCADE, related_name="live_session")
    status = models.CharField(max_length=16, choices=STATUS_CHOICES, default="OFFLINE", db_index=True)
    provider_id = models.CharField(max_length=64, blank=True, default="")
    game_id = models.CharField(max_length=64, blank=True, default="")
    strategy_name = models.CharField(max_length=128, blank=True, default="")
    execution_mode = models.CharField(max_length=8, default="PAPER")  # REAL or PAPER
    current_step = models.PositiveSmallIntegerField(default=1)
    max_steps = models.PositiveSmallIntegerField(default=6)
    live_balance = models.DecimalField(max_digits=14, decimal_places=2, default=0)
    session_profit = models.DecimalField(max_digits=14, decimal_places=2, default=0)
    open_tabs_count = models.PositiveSmallIntegerField(default=0)
    last_event_text = models.CharField(max_length=255, blank=True, default="")
    last_heartbeat_at = models.DateTimeField(auto_now=True, db_index=True)


class RemoteCommandLog(models.Model):
    """Audit trail of every 2-way remote command sent from Admin Dashboard to a subscriber device."""
    COMMAND_CHOICES = [
        ("REMOTE_PAUSE", "Remote Pause"),
        ("REMOTE_EMERGENCY_STOP", "Remote Emergency Stop"),
        ("PUSH_OTA_SELECTOR", "Push OTA Selector"),
        ("FORCE_LOGOUT", "Force Logout"),
    ]
    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    issued_by = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.SET_NULL, null=True, related_name="issued_commands")
    target_device = models.ForeignKey(UserDevice, on_delete=models.CASCADE, related_name="remote_commands")
    command = models.CharField(max_length=32, choices=COMMAND_CHOICES)
    payload_json = models.JSONField(default=dict, blank=True)
    acknowledged = models.BooleanField(default=False)
    created_at = models.DateTimeField(auto_now_add=True)
```

### 2.5 Abstracted Real-Time Publisher (`server/api/realtime/publisher.py`)
```python
import os
from abc import ABC, abstractmethod
from asgiref.sync import async_to_sync
from ably import AblyRest


class RealtimePublisher(ABC):
    @abstractmethod
    def publish(self, channel: str, event_name: str, data: dict) -> None:
        pass

    @abstractmethod
    def create_token_request(self, client_id: str, capability: dict) -> dict:
        pass


class AblyRealtimePublisher(RealtimePublisher):
    def __init__(self, api_key: str):
        self._client = AblyRest(api_key)

    def publish(self, channel: str, event_name: str, data: dict) -> None:
        async def _send():
            ch = self._client.channels.get(channel)
            await ch.publish(event_name, data)
        async_to_sync(_send)()

    def create_token_request(self, client_id: str, capability: dict) -> dict:
        async def _token():
            token_req = await self._client.auth.create_token_request(
                {"client_id": client_id, "capability": capability, "ttl": 3600 * 1000}
            )
            return token_req.to_dict()
        return async_to_sync(_token)()


class NoopRealtimePublisher(RealtimePublisher):
    """Used in local pytest runs when ABLY_API_KEY is not configured."""
    def publish(self, channel: str, event_name: str, data: dict) -> None:
        return None

    def create_token_request(self, client_id: str, capability: dict) -> dict:
        return {"clientId": client_id, "capability": capability, "mock": True}


def get_realtime_publisher() -> RealtimePublisher:
    driver = os.environ.get("REALTIME_DRIVER", "noop").lower()
    api_key = os.environ.get("ABLY_API_KEY", "")
    if driver == "ably" and api_key:
        return AblyRealtimePublisher(api_key)
    return NoopRealtimePublisher()
```

### 2.6 Real-Time & Admin API Endpoints

| Method & Path | Permission | Behavior |
| :--- | :--- | :--- |
| `POST /terbet-api/v1/realtime/token/` | `IsAuthenticated` | Returns a scoped Ably `TokenRequest` JSON. Staff admins receive `{"admin:fleet": ["subscribe", "presence"], "device:*:commands": ["publish"]}`; subscribers receive `{"user:<id>:events": ["publish", "subscribe"], "device:<uuid>:commands": ["subscribe"], "admin:fleet": ["presence"]}`. |
| `POST /terbet-api/v1/realtime/heartbeat/` | `IsActiveSubscriber` | Upserts `BotLiveSession` in MySQL and publishes a compact `HEARTBEAT` payload to `admin:fleet`. |
| `POST /terbet-api/v1/realtime/event/` | `IsActiveSubscriber` | Publishes discrete state transitions (`BET_SETTLED`, `TARGET_HIT`, `DOM_BREAK`, etc.) to `admin:fleet` and `user:<id>:events`. |
| `GET /terbet-api/v1/admin-api/fleet/` | `IsAdminUser` | Returns all `BotLiveSession` rows joined with `User`, `UserSubscription`, and `UserDevice` for initial React dashboard load. |
| `GET /terbet-api/v1/admin-api/users/<id>/detail/` | `IsAdminUser` | Returns a user's active targets/splits, strategies, last 50 ledger rows, and private file list. |
| `POST /terbet-api/v1/admin-api/devices/<uuid>/command/` | `IsAdminUser` | Logs `RemoteCommandLog` and publishes `REMOTE_PAUSE`, `REMOTE_EMERGENCY_STOP`, `PUSH_OTA_SELECTOR`, or `FORCE_LOGOUT` to `device:<uuid>:commands`. If `FORCE_LOGOUT`, also blacklists the user's active refresh tokens. |
| `GET /terbet-api/v1/admin-api/analytics/overview/` | `IsAdminUser` | Returns aggregated platform-wide & per-provider P&L, active seat count (`X / 100`), daily win rate, max drawdown, and monthly heatmap array. |
| `GET /terbet-api/v1/admin-api/analytics/export.csv` | `IsAdminUser` | Streams filtered `CloudBetLedger` rows as `text/csv`. |

---

## 3. React + Vite Static Admin Dashboard (`web/`)

### 3.1 Tech Stack & Directory Structure
* **Stack:** React 18+ (`TypeScript`), Vite, Tailwind CSS (Obsidian `#0B0F14` / Surface `#131A22` / Emerald `#10B981` / Crimson `#DC2626` / Amber `#F59E0B`), `react-router-dom`, `@tanstack/react-query`, `ably`, `recharts`, `lucide-react`.

```text
web/
├── package.json
├── vite.config.ts
├── tailwind.config.js
├── .env.production                     # VITE_API_BASE_URL=https://api.tersoo.name.ng/terbet-api/v1
├── public/
│   └── .htaccess                       # LiteSpeed/Apache SPA fallback to index.html
├── dist/                               # Compiled static bundle (committed to Git for .cpanel.yml deploy)
└── src/
    ├── main.tsx
    ├── App.tsx                         # Protected routes + Obsidian sidebar layout
    ├── api/
    │   ├── client.ts                   # Axios/Fetch wrapper with JWT auto-refresh
    │   └── endpoints.ts                # Typed API calls matching docs/openapi.json
    ├── hooks/
    │   └── useAblyFleet.ts             # Connects to Ably via /realtime/token/, merges live events into React Query cache
    ├── components/
    │   ├── StatusBadge.tsx             # RUNNING / PAUSED / DESYNC_HOLD / ERROR / OFFLINE pills
    │   ├── RemoteCommandModal.tsx      # Confirmation dialog for Emergency Stop / Force Logout
    │   └── HeatmapCalendar.tsx         # 7-column monthly Hit/Miss heatmap
    └── pages/
        ├── LoginPage.tsx               # Staff-only JWT login
        ├── FleetMonitorPage.tsx        # Real-time grid of all subscribers + 1-click remote controls
        ├── UserDetailPage.tsx          # Drill-down: live tabs, targets/splits, recent ledger, private files
        └── AnalyticsPage.tsx           # Fleet P&L charts, provider ROI breakdown, CSV export
```

### 3.2 Real-Time Ably Hook (`web/src/hooks/useAblyFleet.ts`)
* Initializes `new Ably.Realtime({ authUrl: `${API_BASE}/realtime/token/`, authMethod: 'POST', authHeaders: { Authorization: `Bearer ${accessToken}` } })`.
* Subscribes to `admin:fleet`:
  * On `HEARTBEAT` or `STATE_EVENT`, updates the matching device card in the React Query `['fleet']` cache in-place (`<200ms` UI update with zero full-page reloads).
  * Shows a live green **`● LIVE RELAY CONNECTED`** indicator in the top navigation bar.

### 3.3 LiteSpeed SPA Routing (`web/public/.htaccess`)
Ensures direct browser refreshes on `https://admin.tersoo.name.ng/users/42` load React cleanly on cPanel LiteSpeed (Vite automatically copies `web/public/.htaccess` into `web/dist/.htaccess` on build):
```apache
<IfModule mod_rewrite.c>
  RewriteEngine On
  RewriteBase /
  RewriteRule ^index\.html$ - [L]
  RewriteCond %{REQUEST_FILENAME} !-f
  RewriteCond %{REQUEST_FILENAME} !-d
  RewriteRule . /index.html [L]
</IfModule>
```

---

## 4. Unified cPanel Git Deployment (`.cpanel.yml`)

Update the root `.cpanel.yml` so **one single click** of `Update from Remote → Deploy HEAD Commit` in cPanel Git deploys **both** the Django API (`server/`) and the static React Admin (`web/dist/`) into their separate directories without touching each other:

```yaml
---
deployment:
  tasks:
    - export REPO_DIR=/home/tersoona/repositories/Terbet
    - export APP_DIR=/home/tersoona/terbet-api
    - export ADMIN_WEB_DIR=/home/tersoona/admin.tersoo.name.ng
    - export VENV_BIN=/home/tersoona/virtualenv/terbet-api/3.12/bin
    # 1. Deploy Django API (preserving live .env & private_media)
    - /bin/mkdir -p $APP_DIR/tmp
    - /usr/bin/rsync -av --delete --exclude='.env' --exclude='staticfiles/' --exclude='private_media/' --exclude='tmp/' --exclude='db.sqlite3' --exclude='__pycache__/' $REPO_DIR/server/ $APP_DIR/
    - $VENV_BIN/pip install -r $APP_DIR/requirements.txt --quiet
    - $VENV_BIN/python $APP_DIR/manage.py migrate --noinput
    - $VENV_BIN/python $APP_DIR/manage.py collectstatic --noinput
    - /bin/touch $APP_DIR/tmp/restart.txt
    # 2. Deploy Static React Admin SPA to admin.tersoo.name.ng
    - /bin/mkdir -p $ADMIN_WEB_DIR
    - /usr/bin/rsync -av --delete $REPO_DIR/web/dist/ $ADMIN_WEB_DIR/
```

---

## 5. Task-by-Task Execution Order

- [ ] **Task 6B.1:** Add `ably>=2.0.7,<4.0` to `server/requirements.txt`, update `CORS_ALLOWED_ORIGINS` & `CSRF_TRUSTED_ORIGINS` handling in `settings.py`, fix `CloudStrategy.Meta` (`verbose_name_plural = "Cloud strategies"`), add `BotLiveSession` and `RemoteCommandLog` to `server/api/models.py`, register both in `admin.py`, and generate migrations.
- [ ] **Task 6B.2:** Implement `server/api/realtime/publisher.py` (`RealtimePublisher`, `AblyRealtimePublisher`, `NoopRealtimePublisher`).
- [ ] **Task 6B.3:** Implement `/realtime/token/`, `/realtime/heartbeat/`, `/realtime/event/`, and all `/admin-api/` views (`fleet`, `users/<id>/detail`, `devices/<uuid>/command`, `analytics/overview`, `analytics/export.csv`).
- [ ] **Task 6B.4:** Write Django pytest coverage (`test_realtime_and_admin_api.py`) verifying non-staff users receive `403` on `/admin-api/`, scoped Ably capabilities are generated accurately, and `FORCE_LOGOUT` blacklists tokens.
- [ ] **Task 6B.5:** Scaffold `web/` (React + Vite + TypeScript + Tailwind Obsidian/Emerald theme) with `VITE_API_BASE_URL=https://api.tersoo.name.ng/terbet-api/v1`, `web/public/.htaccess`, and build `LoginPage`, `FleetMonitorPage` (with `useAblyFleet`), `UserDetailPage`, `AnalyticsPage`, and `RemoteCommandModal`.
- [ ] **Task 6B.6:** Build `web/dist/` (`npm run build`), ensure `web/dist/` is tracked in Git (not ignored), and update root `.cpanel.yml` to sync both `server/` and `web/dist/`.

---

## 6. Hard STOP & Verification Gate (Mandatory Before Phase 6C)

Run these commands and confirm all pass before stopping:

```bash
# 1. Verify Django backend & update OpenAPI contract
cd server
python manage.py check
pytest -v
python manage.py spectacular --color --file ../docs/openapi.json

# 2. Verify React + Vite production static build
cd ../web
npm ci
npm run build
ls -la dist/.htaccess
```

### Phase 6B Definition of Done
- [ ] `pytest -v` passes with 0 errors (including `403` staff-only enforcement and remote command audit logging).
- [ ] `CloudStrategy` renders as **"Cloud strategies"** in `django-unfold`.
- [ ] `docs/openapi.json` is updated with all `/realtime/` and `/admin-api/` endpoints.
- [ ] `npm run build` in `web/` compiles cleanly with 0 TypeScript/Vite errors and `web/dist/.htaccess` is present.
- [ ] Pushing to GitHub and clicking `Update from Remote → Deploy HEAD Commit` in cPanel Git deploys both `api.tersoo.name.ng` and `admin.tersoo.name.ng` cleanly, and the React dashboard connects to Ably live relay in under 1 second.