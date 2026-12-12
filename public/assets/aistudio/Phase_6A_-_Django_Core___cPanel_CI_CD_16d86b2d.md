# Phase 6A Implementation Plan: Django 5.2 LTS Core, Multi-User SaaS Auth, Private Files & cPanel CI/CD (TerBet)

> **AGENT EXECUTION HEADER (READ FIRST — MANDATORY):**
> * **Strict Scope Boundary:** In this sub-phase, you are **ONLY** permitted to create and edit files inside `server/`, `docs/openapi.json`, and `.github/workflows/deploy-cpanel.yml`. **DO NOT** modify any files in `app/` (Android) or `web/` (React).
> * **Target Environment:** cPanel Shared Hosting running **Python `3.12.15`** via **Phusion Passenger (WSGI)**, **MySQL/MariaDB** (via `PyMySQL`), and **LiteSpeed Redis Cache**.
> * **Replaces:** This specification permanently supersedes the original Phase 1 PHP backend (`/server/*.php`).
> * **Hard STOP Gate:** Complete all tasks in Section 9, run every verification command in Section 10, export `docs/openapi.json`, and **STOP** to report verification results so the user can commit and push to GitHub before starting Phase 6B.

---

## 1. Repository & Server Directory Structure

```text
<repo-root>/
├── .github/
│   └── workflows/
│       └── deploy-cpanel.yml           # Automated SSH rsync + migrate + collectstatic + Passenger restart
├── docs/
│   └── openapi.json                    # Auto-generated DRF OpenAPI 3.0 contract (consumed by Phases 6B & 6D)
└── server/                             # Synced to ~/terbet-api/ on cPanel (OUTSIDE public_html)
    ├── passenger_wsgi.py               # cPanel Phusion Passenger WSGI entry point
    ├── manage.py
    ├── requirements.txt                # Pinned Python 3.12.15 dependencies
    ├── .env.example                    # Safe template (live .env stays ONLY on cPanel, never committed)
    ├── terbet_backend/
    │   ├── __init__.py                 # PyMySQL shim for Django MySQL backend
    │   ├── settings.py                 # Django 5.2 LTS, Unfold, Redis, SimpleJWT, DRF, Spectacular
    │   ├── urls.py                     # /admin/, /terbet-api/v1/, /terbet-api/schema/
    │   └── wsgi.py
    └── api/
        ├── __init__.py
        ├── models.py                   # UserProfile, UserDevice, SubscriptionPlan, UserSubscription,
        │                               # CloudSportsbook, CloudStrategy, CloudTarget, CloudTargetSplit,
        │                               # CloudBetLedger, UserPrivateFile, OtaSelector, AppRelease, SystemException
        ├── admin.py                    # django-unfold Obsidian/Emerald ops console + 1-click actions
        ├── permissions.py              # IsActiveSubscriber, IsOwnerOrStaff, EnforceSeatCap
        ├── serializers.py              # Strict DRF serializers (DecimalField, JSON schema checks)
        ├── services/
        │   ├── __init__.py
        │   ├── entitlement.py          # 100-seat cap check, 24h signed offline grace token generator
        │   └── file_storage.py         # Private per-user file validation & streaming outside public_html
        ├── views/
        │   ├── __init__.py
        │   ├── health.py               # GET /health/ (DB + Redis ping)
        │   ├── auth.py                 # Login, Refresh, Device Binding, Entitlement Check
        │   ├── sync.py                 # Idempotent /sync/batch/ (100-row chunks) & /sync/restore/
        │   ├── ota.py                  # /selectors/latest/ & /app/version/
        │   ├── files.py                # Private per-user upload/list/stream download
        │   └── telemetry.py            # /logs/exception/ (DOM_BREAK, DESYNC, CRASH)
        ├── management/
        │   └── commands/
        │       ├── prune_logs.py       # cPanel Cron: prunes >30-day exception logs
        │       └── sweep_subscriptions.py # cPanel Cron: transitions expired subs to GRACE_PERIOD/EXPIRED
        ├── urls.py
        └── tests/
            ├── test_auth_and_seats.py
            ├── test_sync_idempotency.py
            └── test_private_files.py
```

---

## 2. Dependencies (`server/requirements.txt`)

Pin versions compatible with **Python 3.12.15** and **Django 5.2 LTS** (supported until April 2028):

```text
Django>=5.2,<5.3
djangorestframework>=3.15.2,<4.0
djangorestframework-simplejwt>=5.4.0,<6.0
django-unfold>=0.50.0
django-cors-headers>=4.6.0
django-redis>=5.4.0
redis>=5.2.0
drf-spectacular>=0.28.0
PyMySQL>=1.1.1
cryptography>=44.0.0
whitenoise>=6.8.2
python-dotenv>=1.0.1
pytest>=8.3.0
pytest-django>=4.9.0
```

---

## 3. cPanel Passenger & Django Core Configuration

### 3.1 `server/passenger_wsgi.py`
```python
import os
import sys

BASE_DIR = os.path.dirname(os.path.abspath(__file__))
if BASE_DIR not in sys.path:
    sys.path.insert(0, BASE_DIR)

os.environ.setdefault("DJANGO_SETTINGS_MODULE", "terbet_backend.settings")

from django.core.wsgi import get_wsgi_application
application = get_wsgi_application()
```

### 3.2 `server/terbet_backend/__init__.py` (PyMySQL Shim)
```python
import pymysql

pymysql.version_info = (2, 2, 1, "final", 0)
pymysql.install_as_MySQLdb()
```

### 3.3 `server/.env.example`
```env
DJANGO_SECRET_KEY=replace-with-64-char-random-secret
DJANGO_DEBUG=False
DJANGO_ALLOWED_HOSTS=api.yourdomain.com,localhost,127.0.0.1
CORS_ALLOWED_ORIGINS=https://admin.yourdomain.com,http://localhost:5173

# Database (MySQL via PyMySQL on cPanel)
DB_ENGINE=django.db.backends.mysql
DB_NAME=cpaneluser_terbet
DB_USER=cpaneluser_terbet_usr
DB_PASSWORD=strong-db-password
DB_HOST=127.0.0.1
DB_PORT=3306

# LiteSpeed Redis Cache (check exact socket or port in cPanel LiteSpeed Redis Manager)
REDIS_URL=redis://127.0.0.1:6379/1

# Security & SaaS Limits
PROVISIONING_KEY=terbet-client-provisioning-key
ENTITLEMENT_SIGNING_SECRET=replace-with-hmac-secret-for-24h-offline-token
MAX_SUBSCRIBER_SEATS=100

# Private Per-User File Storage (MUST be outside public_html)
PRIVATE_MEDIA_ROOT=/home/cpaneluser/terbet-private-media
```

### 3.4 `server/terbet_backend/settings.py` (Key Sections)
```python
import os
from datetime import timedelta
from pathlib import Path
from dotenv import load_dotenv

BASE_DIR = Path(__file__).resolve().parent.parent
load_dotenv(BASE_DIR / ".env")

SECRET_KEY = os.environ.get("DJANGO_SECRET_KEY", "dev-insecure-key")
DEBUG = os.environ.get("DJANGO_DEBUG", "False").lower() == "true"
ALLOWED_HOSTS = [h.strip() for h in os.environ.get("DJANGO_ALLOWED_HOSTS", "127.0.0.1,localhost").split(",") if h.strip()]

INSTALLED_APPS = [
    # django-unfold MUST come before django.contrib.admin
    "unfold",
    "unfold.contrib.filters",
    "unfold.contrib.forms",
    "django.contrib.admin",
    "django.contrib.auth",
    "django.contrib.contenttypes",
    "django.contrib.sessions",
    "django.contrib.messages",
    "django.contrib.staticfiles",
    # Third-party
    "corsheaders",
    "rest_framework",
    "rest_framework_simplejwt",
    "rest_framework_simplejwt.token_blacklist",
    "drf_spectacular",
    # Local
    "api",
]

MIDDLEWARE = [
    "django.middleware.security.SecurityMiddleware",
    "whitenoise.middleware.WhiteNoiseMiddleware",
    "corsheaders.middleware.CorsMiddleware",
    "django.contrib.sessions.middleware.SessionMiddleware",
    "django.middleware.common.CommonMiddleware",
    "django.middleware.csrf.CsrfViewMiddleware",
    "django.contrib.auth.middleware.AuthenticationMiddleware",
    "django.contrib.messages.middleware.MessageMiddleware",
    "django.middleware.clickjacking.XFrameOptionsMiddleware",
]

ROOT_URLCONF = "terbet_backend.urls"
WSGI_APPLICATION = "terbet_backend.wsgi.application"

# Database: MySQL on cPanel, SQLite fallback for local pytest
if os.environ.get("DB_NAME"):
    DATABASES = {
        "default": {
            "ENGINE": os.environ.get("DB_ENGINE", "django.db.backends.mysql"),
            "NAME": os.environ["DB_NAME"],
            "USER": os.environ["DB_USER"],
            "PASSWORD": os.environ["DB_PASSWORD"],
            "HOST": os.environ.get("DB_HOST", "127.0.0.1"),
            "PORT": os.environ.get("DB_PORT", "3306"),
            "CONN_MAX_AGE": 60,  # Short persistence prevents cPanel MySQL 'gone away' errors
            "OPTIONS": {
                "charset": "utf8mb4",
                "init_command": "SET sql_mode='STRICT_TRANS_TABLES'",
            },
        }
    }
else:
    DATABASES = {
        "default": {
            "ENGINE": "django.db.backends.sqlite3",
            "NAME": BASE_DIR / "db.sqlite3",
        }
    }

# Cache: LiteSpeed Redis on cPanel, LocMem fallback for local tests
REDIS_URL = os.environ.get("REDIS_URL", "")
if REDIS_URL:
    CACHES = {
        "default": {
            "BACKEND": "django_redis.cache.RedisCache",
            "LOCATION": REDIS_URL,
            "OPTIONS": {
                "CLIENT_CLASS": "django_redis.client.DefaultClient",
                "IGNORE_EXCEPTIONS": True,  # Graceful degradation if Redis restarts
            },
        }
    }
else:
    CACHES = {
        "default": {
            "BACKEND": "django.core.cache.backends.locmem.LocMemCache",
        }
    }

# Static files (served by WhiteNoise directly from ~/terbet-api/staticfiles/)
STATIC_URL = "/static/"
STATIC_ROOT = BASE_DIR / "staticfiles"
STORAGES = {
    "default": {"BACKEND": "django.core.files.storage.FileSystemStorage"},
    "staticfiles": {"BACKEND": "whitenoise.storage.CompressedManifestStaticFilesStorage"},
}

# Private Per-User File Storage (strictly outside public_html)
PRIVATE_MEDIA_ROOT = Path(os.environ.get("PRIVATE_MEDIA_ROOT", str(BASE_DIR / "private_media")))
MAX_UPLOAD_SIZE_BYTES = 10 * 1024 * 1024  # 10 MB per file

# Timezone aligned with TerBetWAT target windows
TIME_ZONE = "Africa/Lagos"
USE_I18N = True
USE_TZ = True

# CORS
CORS_ALLOWED_ORIGINS = [o.strip() for o in os.environ.get("CORS_ALLOWED_ORIGINS", "").split(",") if o.strip()]

# Django REST Framework
REST_FRAMEWORK = {
    "DEFAULT_AUTHENTICATION_CLASSES": (
        "rest_framework_simplejwt.authentication.JWTAuthentication",
    ),
    "DEFAULT_PERMISSION_CLASSES": (
        "rest_framework.permissions.IsAuthenticated",
    ),
    "DEFAULT_THROTTLE_CLASSES": (
        "rest_framework.throttling.UserRateThrottle",
        "rest_framework.throttling.AnonRateThrottle",
    ),
    "DEFAULT_THROTTLE_RATES": {
        "user": "120/minute",
        "anon": "20/minute",
    },
    "DEFAULT_SCHEMA_CLASS": "drf_spectacular.openapi.AutoSchema",
}

# SimpleJWT: 15-min Access, 30-day rotating Refresh
SIMPLE_JWT = {
    "ACCESS_TOKEN_LIFETIME": timedelta(minutes=15),
    "REFRESH_TOKEN_LIFETIME": timedelta(days=30),
    "ROTATE_REFRESH_TOKENS": True,
    "BLACKLIST_AFTER_ROTATION": True,
    "UPDATE_LAST_LOGIN": True,
    "AUTH_HEADER_TYPES": ("Bearer",),
}

# OpenAPI Contract (drf-spectacular)
SPECTACULAR_SETTINGS = {
    "TITLE": "TerBet SaaS API",
    "DESCRIPTION": "Authoritative API contract for TerBet Android App & React Admin Console.",
    "VERSION": "1.0.0",
    "SERVE_INCLUDE_SCHEMA": False,
}

# django-unfold Branding (Obsidian & Emerald)
UNFOLD = {
    "SITE_TITLE": "TerBet Ops Console",
    "SITE_HEADER": "TerBet Control Plane",
    "SITE_SUBHEADER": "Multi-User Automation & OTA Ops",
    "THEME": "dark",
    "COLORS": {
        "primary": {
            "50": "236 253 245",
            "100": "209 250 229",
            "200": "167 243 208",
            "300": "110 231 183",
            "400": "52 211 153",
            "500": "16 185 129",  # TerBet Emerald #10B981
            "600": "5 150 105",
            "700": "4 120 87",
            "800": "6 95 70",
            "900": "6 78 59",
            "950": "2 44 34",
        },
    },
}

MAX_SUBSCRIBER_SEATS = int(os.environ.get("MAX_SUBSCRIBER_SEATS", "100"))
PROVISIONING_KEY = os.environ.get("PROVISIONING_KEY", "")
ENTITLEMENT_SIGNING_SECRET = os.environ.get("ENTITLEMENT_SIGNING_SECRET", SECRET_KEY)
```

---

## 4. Complete Database Models (`server/api/models.py`)

All financial values use `DecimalField(max_digits=14, decimal_places=2)`. All user-owned tables include `user = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.CASCADE)` for strict per-user isolation.

```python
import hashlib
import json
import uuid
from django.conf import settings
from django.db import models
from django.utils import timezone


class SubscriptionPlan(models.Model):
    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    name = models.CharField(max_length=64, unique=True)  # e.g., "Pro Monthly"
    monthly_price_ngn = models.DecimalField(max_digits=12, decimal_places=2, default=0)
    max_devices = models.PositiveSmallIntegerField(default=1)
    ai_daily_call_limit = models.PositiveIntegerField(default=100)
    daily_usd_cap_per_user = models.DecimalField(max_digits=6, decimal_places=4, default="0.5000")
    is_active = models.BooleanField(default=True)

    def __str__(self):
        return f"{self.name} (₦{self.monthly_price_ngn}/mo)"


class UserSubscription(models.Model):
    STATUS_CHOICES = [
        ("ACTIVE", "Active"),
        ("GRACE_PERIOD", "Grace Period"),
        ("EXPIRED", "Expired"),
        ("SUSPENDED", "Suspended"),
    ]
    user = models.OneToOneField(settings.AUTH_USER_MODEL, on_delete=models.CASCADE, related_name="subscription")
    plan = models.ForeignKey(SubscriptionPlan, on_delete=models.PROTECT)
    status = models.CharField(max_length=16, choices=STATUS_CHOICES, default="ACTIVE", db_index=True)
    current_period_start = models.DateTimeField(default=timezone.now)
    current_period_end = models.DateTimeField(db_index=True)
    paystack_customer_code = models.CharField(max_length=64, blank=True, default="")
    paystack_subscription_code = models.CharField(max_length=64, blank=True, default="")
    updated_at = models.DateTimeField(auto_now=True)

    @property
    def is_entitled(self) -> bool:
        return self.status in ("ACTIVE", "GRACE_PERIOD") and self.current_period_end >= timezone.now()

    def __str__(self):
        return f"{self.user.username} — {self.status}"


class UserDevice(models.Model):
    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    user = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.CASCADE, related_name="devices")
    device_uuid = models.CharField(max_length=64, db_index=True)
    device_model = models.CharField(max_length=128, blank=True, default="")
    android_version = models.CharField(max_length=32, blank=True, default="")
    app_version_code = models.PositiveIntegerField(default=1)
    is_active = models.BooleanField(default=True)
    last_active_at = models.DateTimeField(auto_now=True)
    created_at = models.DateTimeField(auto_now_add=True)

    class Meta:
        unique_together = ("user", "device_uuid")


class CloudSportsbook(models.Model):
    id = models.CharField(max_length=64, primary_key=True)  # e.g., "<user_id>:FOOTBALL_COM"
    user = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.CASCADE, related_name="sportsbooks")
    provider_id = models.CharField(max_length=64)
    name = models.CharField(max_length=128)
    base_url = models.URLField(max_length=512)
    is_custom = models.BooleanField(default=False)
    updated_at = models.BigIntegerField()  # Client epoch ms for LWW sync


class CloudStrategy(models.Model):
    id = models.CharField(max_length=64, primary_key=True)  # Client UUID
    user = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.CASCADE, related_name="strategies")
    name = models.CharField(max_length=128)
    strategy_type = models.CharField(max_length=32)  # MARTINGALE, RECOVERY_LADDER, PAROLI, etc.
    config_json = models.JSONField()
    is_deleted = models.BooleanField(default=False)
    updated_at = models.BigIntegerField(db_index=True)


class CloudTarget(models.Model):
    id = models.CharField(max_length=64, primary_key=True)
    user = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.CASCADE, related_name="targets")
    timeframe = models.CharField(max_length=16, db_index=True)  # DAILY, WEEKLY, MONTHLY, MULTI_DAY
    target_amount = models.DecimalField(max_digits=14, decimal_places=2)
    current_amount = models.DecimalField(max_digits=14, decimal_places=2, default=0)
    global_stop_loss = models.DecimalField(max_digits=14, decimal_places=2)
    start_time = models.BigIntegerField()
    end_time = models.BigIntegerField()
    status = models.CharField(max_length=16, default="ACTIVE")  # ACTIVE, COMPLETED, FAILED
    updated_at = models.BigIntegerField(db_index=True)


class CloudTargetSplit(models.Model):
    id = models.CharField(max_length=64, primary_key=True)
    target = models.ForeignKey(CloudTarget, on_delete=models.CASCADE, related_name="splits")
    user = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.CASCADE, related_name="target_splits")
    provider_id = models.CharField(max_length=64)
    game_id = models.CharField(max_length=64)
    allocated_amount = models.DecimalField(max_digits=14, decimal_places=2)
    current_amount = models.DecimalField(max_digits=14, decimal_places=2, default=0)
    strategy_id = models.CharField(max_length=64)
    status = models.CharField(max_length=16, default="WAITING")
    auto_lock_on_hit = models.BooleanField(default=True)
    updated_at = models.BigIntegerField()


class CloudBetLedger(models.Model):
    id = models.CharField(max_length=64, primary_key=True)  # Client UUID (idempotent upsert key)
    user = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.CASCADE, related_name="bet_ledger")
    tab_id = models.CharField(max_length=64)
    provider_id = models.CharField(max_length=64, db_index=True)
    game_id = models.CharField(max_length=64, db_index=True)
    strategy_id = models.CharField(max_length=64)
    strategy_name = models.CharField(max_length=128)
    target_split_id = models.CharField(max_length=64, null=True, blank=True)
    execution_mode = models.CharField(max_length=8, db_index=True)  # REAL or PAPER
    timestamp = models.BigIntegerField(db_index=True)
    stake = models.DecimalField(max_digits=14, decimal_places=2)
    target_odds = models.DecimalField(max_digits=10, decimal_places=2)
    crash_multiplier = models.DecimalField(max_digits=10, decimal_places=2)
    result = models.CharField(max_length=8)  # WIN or LOSS
    pnl = models.DecimalField(max_digits=14, decimal_places=2)
    balance_after = models.DecimalField(max_digits=14, decimal_places=2)
    martingale_step = models.PositiveSmallIntegerField(default=1)

    class Meta:
        indexes = [
            models.Index(fields=["user", "execution_mode", "timestamp"]),
        ]


class UserPrivateFile(models.Model):
    CATEGORY_CHOICES = [
        ("CSV_EXPORT", "CSV Ledger Export"),
        ("STRATEGY_BACKUP", "Encrypted Strategy Backup"),
        ("DOM_DUMP", "DOM / Crash Diagnostic Dump"),
    ]
    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    user = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.CASCADE, related_name="private_files")
    category = models.CharField(max_length=32, choices=CATEGORY_CHOICES, db_index=True)
    original_filename = models.CharField(max_length=255)
    relative_path = models.CharField(max_length=512, unique=True)  # users/<user_id>/<category>/<uuid>.<ext>
    mime_type = models.CharField(max_length=128)
    size_bytes = models.PositiveBigIntegerField()
    sha256 = models.CharField(max_length=64)
    created_at = models.DateTimeField(auto_now_add=True)


class OtaSelector(models.Model):
    config_version = models.CharField(max_length=32, unique=True)  # e.g., "v2.4"
    min_app_version_code = models.PositiveIntegerField(default=1)
    payload_json = models.JSONField()
    sha256 = models.CharField(max_length=64, editable=False)
    is_active = models.BooleanField(default=False, db_index=True)
    notes = models.TextField(blank=True, default="")
    updated_at = models.DateTimeField(auto_now=True)

    def save(self, *args, **kwargs):
        canonical = json.dumps(self.payload_json, sort_keys=True, separators=(",", ":")).encode("utf-8")
        self.sha256 = hashlib.sha256(canonical).hexdigest()
        if self.is_active:
            OtaSelector.objects.exclude(pk=self.pk).filter(is_active=True).update(is_active=False)
        super().save(*args, **kwargs)


class AppRelease(models.Model):
    version_code = models.PositiveIntegerField(unique=True)
    version_name = models.CharField(max_length=32)
    apk_download_url = models.URLField(max_length=512)
    apk_sha256 = models.CharField(max_length=64)
    is_mandatory = models.BooleanField(default=False)
    changelog = models.TextField(blank=True, default="")
    is_active = models.BooleanField(default=True)
    created_at = models.DateTimeField(auto_now_add=True)


class SystemException(models.Model):
    id = models.UUIDField(primary_key=True, default=uuid.uuid4, editable=False)
    user = models.ForeignKey(settings.AUTH_USER_MODEL, on_delete=models.SET_NULL, null=True, blank=True)
    device_uuid = models.CharField(max_length=64, db_index=True)
    error_type = models.CharField(max_length=32, db_index=True)  # DOM_BREAK, DESYNC, TIMEOUT, CRASH
    provider_id = models.CharField(max_length=64, blank=True, default="")
    game_id = models.CharField(max_length=64, blank=True, default="")
    app_version = models.CharField(max_length=32, blank=True, default="")
    message = models.TextField()
    diagnostic_json = models.JSONField(null=True, blank=True)
    created_at = models.DateTimeField(auto_now_add=True, db_index=True)
```

---

## 5. Entitlement, 100-Seat Cap & Private File Services

### 5.1 `server/api/services/entitlement.py`
* **`enforce_seat_cap()`:** Counts `UserSubscription.objects.filter(status__in=["ACTIVE", "GRACE_PERIOD"]).count()`. Blocks activating new subscriptions if count $\ge$ `settings.MAX_SUBSCRIBER_SEATS` (100).
* **`issue_offline_grace_token(user, subscription)`:** Generates a compact HMAC-SHA256 signed JSON payload (`user_id`, `status`, `expires_at = now + 24h`, `ai_daily_call_limit`) using `ENTITLEMENT_SIGNING_SECRET`. Android caches this so brief mobile data drops never halt an active betting session.
* **`bind_or_verify_device(user, device_uuid, meta)`:** Enforces `subscription.plan.max_devices` (default `1`). If a user attempts to log in from a second device while Device 1 is active, returns HTTP `403` with `{"code": "DEVICE_LIMIT_REACHED", "detail": "Contact admin to reset your bound device."}`.

### 5.2 `server/api/services/file_storage.py`
* **Allowed Extensions & MIME Types:** `.csv` (`text/csv`), `.json` (`application/json`), `.enc` (`application/octet-stream`), `.txt` (`text/plain`). Rejects executables, `.php`, `.py`, `.html`, and files $> 10\text{ MB}$.
* **Path Traversal Protection:** Generates storage path strictly as `PRIVATE_MEDIA_ROOT / "users" / str(user.id) / category / f"{file_id}{ext}"` and verifies `.resolve().is_relative_to(PRIVATE_MEDIA_ROOT.resolve())`.
* **Authenticated Streaming Download:** `GET /terbet-api/v1/files/<file_id>/download/` checks `file.user == request.user or request.user.is_staff` and streams the file via Django's `FileResponse` with `Content-Disposition: attachment`.

---

## 6. REST API Endpoints (`/terbet-api/v1/`)

| Method & Path | Permission | Behavior |
| :--- | :--- | :--- |
| `GET /terbet-api/v1/health/` | `AllowAny` | Pings MySQL (`SELECT 1`) and Redis (`cache.set/get`); returns `200 OK` with version & timestamp. |
| `POST /terbet-api/v1/auth/login/` | `AllowAny` + `X-Provisioning-Key` | Authenticates email/username + password, enforces active subscription + `max_devices=1` binding, returns `access`, `refresh`, and `offline_entitlement_token`. |
| `POST /terbet-api/v1/auth/refresh/` | `AllowAny` | Rotates JWT refresh token (`simplejwt`) and re-issues fresh 24h `offline_entitlement_token`. |
| `GET /terbet-api/v1/auth/me/` | `IsAuthenticated` | Returns user profile, subscription status, expiry date, bound device, and remaining daily AI quota. |
| `POST /terbet-api/v1/sync/batch/` | `IsActiveSubscriber` | Atomic idempotent upsert of `sportsbooks`, `strategies`, `targets`, `target_splits`, and up to **100** `bet_ledger` rows per request. Returns list of synced IDs. |
| `GET /terbet-api/v1/sync/restore/` | `IsActiveSubscriber` | Supports `?since=<epoch_ms>` for incremental or full restore of strategies, sportsbooks, targets, splits, and recent ledger rows. |
| `GET /terbet-api/v1/selectors/latest/` | `IsActiveSubscriber` | Caches active `OtaSelector` in Redis (5 min TTL). Returns `304` or `{"has_update": false}` if `?current_version=` matches; otherwise returns `payload_json` + `sha256`. |
| `GET /terbet-api/v1/app/version/` | `IsAuthenticated` | Returns latest active `AppRelease` metadata if `version_code > current_code`. |
| `POST /terbet-api/v1/logs/exception/` | `IsAuthenticated` | Ingests batched `DOM_BREAK`, `DESYNC`, `TIMEOUT`, and `CRASH` diagnostics. |
| `GET/POST /terbet-api/v1/files/` | `IsActiveSubscriber` | Lists or uploads private per-user files. |
| `GET/DELETE /terbet-api/v1/files/<uuid>/download/` | `IsOwnerOrStaff` | Streams or deletes a private user file. |
| `GET /terbet-api/schema/` | `IsAdminUser` | Serves live OpenAPI 3.0 schema. |

---

## 7. `django-unfold` Admin Operations Console (`server/api/admin.py`)

Configure every model using `unfold.admin.ModelAdmin` with these operational actions:
* **`UserSubscriptionAdmin`:** List filter by `status` and `plan`; 1-click admin actions for **Extend +30 Days (Activate)** (enforces 100-seat cap), **Suspend Account**, and **Mark Grace Period**.
* **`UserDeviceAdmin`:** 1-click **Reset / Unbind Device** action so an admin can let a subscriber switch to a new phone instantly.
* **`OtaSelectorAdmin`:** Displays read-only `sha256`, `config_version`, `is_active` badge, and a 1-click **Activate Selected Selector** action (automatically deactivates others and clears the Redis `ota_selector_latest` cache key).
* **`SystemExceptionAdmin`:** Filterable by `error_type` (`DOM_BREAK`), `provider_id`, and `game_id` for rapid sportsbook UI-change triage.
* **`CloudBetLedgerAdmin`:** Read-only financial audit view with search by `user__username`, `provider_id`, `game_id`, and `execution_mode`.

---

## 8. GitHub Actions cPanel SSH Auto-Deploy (`.github/workflows/deploy-cpanel.yml`)

```yaml
name: Deploy TerBet Django Backend to cPanel

on:
  push:
    branches: [ "main" ]
    paths:
      - "server/**"
      - ".github/workflows/deploy-cpanel.yml"
  workflow_dispatch:

jobs:
  test-and-deploy:
    runs-on: ubuntu-latest

    steps:
      - name: Checkout Repository
        uses: actions/checkout@v4

      - name: Setup Python 3.12 (Run Automated Tests Before Deploy)
        uses: actions/setup-python@v5
        with:
          python-version: "3.12"

      - name: Install Dependencies & Run Pytest
        working-directory: ./server
        run: |
          pip install -r requirements.txt --quiet
          python manage.py check
          pytest -q

      - name: Setup SSH Key for cPanel
        run: |
          mkdir -p ~/.ssh
          echo "${{ secrets.CPANEL_SSH_KEY }}" > ~/.ssh/deploy_key
          chmod 600 ~/.ssh/deploy_key
          ssh-keyscan -p ${{ secrets.CPANEL_SSH_PORT }} ${{ secrets.CPANEL_HOST }} >> ~/.ssh/known_hosts

      - name: Sync server/ to cPanel ~/terbet-api/ (Preserve .env & staticfiles)
        run: |
          rsync -avz --delete \
            -e "ssh -i ~/.ssh/deploy_key -p ${{ secrets.CPANEL_SSH_PORT }}" \
            --exclude='.env' \
            --exclude='__pycache__/' \
            --exclude='*.pyc' \
            --exclude='db.sqlite3' \
            --exclude='staticfiles/' \
            --exclude='private_media/' \
            --exclude='tmp/' \
            ./server/ ${{ secrets.CPANEL_USER }}@${{ secrets.CPANEL_HOST }}:${{ secrets.CPANEL_APP_DIR }}/

      - name: Install Packages, Migrate DB, Collect Static & Restart Passenger
        run: |
          ssh -i ~/.ssh/deploy_key -p ${{ secrets.CPANEL_SSH_PORT }} ${{ secrets.CPANEL_USER }}@${{ secrets.CPANEL_HOST }} "
            cd ${{ secrets.CPANEL_APP_DIR }} &&
            source ${{ secrets.CPANEL_VENV_ACTIVATE }} &&
            pip install -r requirements.txt --quiet &&
            python manage.py migrate --noinput &&
            python manage.py collectstatic --noinput &&
            mkdir -p tmp &&
            touch tmp/restart.txt
          "
```

### Recommended cPanel Cron Jobs (Configure Once in cPanel → Cron Jobs)
* **Daily at 00:05 WAT:** `source /home/<user>/virtualenv/terbet-api/3.12/bin/activate && cd /home/<user>/terbet-api && python manage.py sweep_subscriptions`
* **Weekly (Sunday 03:00 WAT):** `source /home/<user>/virtualenv/terbet-api/3.12/bin/activate && cd /home/<user>/terbet-api && python manage.py prune_logs --days 30`

---

## 9. Phase 6A Task-by-Task Execution Order

- [ ] **Task 6A.1:** Scaffold `server/` with `requirements.txt`, `passenger_wsgi.py`, `terbet_backend/__init__.py` (PyMySQL shim), `.env.example`, and `settings.py` (Django 5.2 LTS, Unfold, Redis, SimpleJWT, DRF, Spectacular).
- [ ] **Task 6A.2:** Implement all models in `server/api/models.py` and generate initial migrations (`python manage.py makemigrations`).
- [ ] **Task 6A.3:** Implement `services/entitlement.py` (100-seat cap, device binding, 24h signed offline token) and `services/file_storage.py` (private per-user file storage outside `public_html`).
- [ ] **Task 6A.4:** Implement serializers, permissions (`IsActiveSubscriber`, `IsOwnerOrStaff`), and all views (`health`, `auth`, `sync`, `ota`, `files`, `telemetry`) wired under `/terbet-api/v1/`.
- [ ] **Task 6A.5:** Configure `server/api/admin.py` with `django-unfold` and 1-click ops actions (Activate +30d, Reset Device, Activate OTA Selector).
- [ ] **Task 6A.6:** Implement management commands (`prune_logs`, `sweep_subscriptions`).
- [ ] **Task 6A.7:** Create `.github/workflows/deploy-cpanel.yml`.
- [ ] **Task 6A.8:** Write pytest test suite (`test_auth_and_seats.py`, `test_sync_idempotency.py`, `test_private_files.py`) and export `docs/openapi.json`.

---

## 10. Hard STOP & Verification Gate (Mandatory Before Phase 6B)

Run these commands inside `server/` and confirm all pass before stopping:

```bash
python manage.py check
python manage.py makemigrations --check --dry-run
pytest -v
python manage.py spectacular --color --file ../docs/openapi.json
```

### Phase 6A Definition of Done
- [ ] `python manage.py check` and `pytest -v` pass with 0 errors.
- [ ] `test_auth_and_seats.py` proves 101st active seat is blocked, 2nd device login is rejected with `403 DEVICE_LIMIT_REACHED`, and 24h offline grace token validates cleanly.
- [ ] `test_sync_idempotency.py` proves submitting the same 100-row `CloudBetLedger` batch twice creates zero duplicates.
- [ ] `test_private_files.py` proves User B receives `403 Forbidden` when requesting User A's private file download URL.
- [ ] `docs/openapi.json` is generated and committed for Phases 6B and 6D.
- [ ] Pushing to GitHub `main` triggers `.github/workflows/deploy-cpanel.yml`, returns `200 OK` on `https://api.yourdomain.com/terbet-api/v1/health/`, and loads `django-unfold` at `https://api.yourdomain.com/admin/`.