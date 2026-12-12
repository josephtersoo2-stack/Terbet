from abc import ABC, abstractmethod
import base64
import hashlib
import hmac
import json
import os
import secrets
import time
import urllib.error
import urllib.parse
import urllib.request

from django.conf import settings


class RealtimePublisher(ABC):
    @abstractmethod
    def publish(self, channel: str, event_name: str, data: dict) -> None:
        pass

    @abstractmethod
    def create_token_request(self, client_id: str, capability: dict) -> dict:
        pass

    @abstractmethod
    def verify_connection(self, client_id: str, capability: dict) -> dict:
        pass

    @abstractmethod
    def request_token_details(self, client_id: str, capability: dict) -> dict:
        pass


class AblyRealtimePublisher(RealtimePublisher):
    """
    Pure-Python synchronous Ably REST publisher & HMAC-SHA256 TokenRequest signer.

    Avoids asyncio / async_to_sync event-loop conflicts under cPanel LiteSpeed/Passenger WSGI
    while adhering strictly to Ably's official TokenRequest & REST publish specifications.
    """

    REST_BASE_URL = "https://rest.ably.io"

    def __init__(self, api_key: str):
        cleaned = (api_key or "").strip()
        if ":" not in cleaned:
            raise ValueError("ABLY_API_KEY must be in '<app_id>.<key_id>:<key_secret>' format.")
        self._api_key = cleaned
        self._key_name, self._key_secret = cleaned.split(":", 1)

    @property
    def key_name(self) -> str:
        return self._key_name

    def publish(self, channel: str, event_name: str, data: dict) -> None:
        encoded_channel = urllib.parse.quote(channel, safe="")
        url = f"{self.REST_BASE_URL}/channels/{encoded_channel}/messages"
        auth_b64 = base64.b64encode(self._api_key.encode("utf-8")).decode("ascii")
        payload = json.dumps({"name": event_name, "data": data}).encode("utf-8")

        req = urllib.request.Request(
            url,
            data=payload,
            method="POST",
            headers={
                "Authorization": f"Basic {auth_b64}",
                "Content-Type": "application/json",
                "Accept": "application/json",
                "Ably-Agent": "ably-pubsub-server/3.0.0",
            },
        )
        with urllib.request.urlopen(req, timeout=5) as resp:
            resp.read()

    def create_token_request(self, client_id: str, capability: dict) -> dict:
        ttl = 3600 * 1000  # 1 hour in milliseconds
        normalized_cap = {
            ch: sorted(ops) for ch, ops in sorted(capability.items())
        }
        capability_json = json.dumps(normalized_cap, separators=(",", ":"))
        timestamp = int(time.time() * 1000)
        nonce = secrets.token_hex(16)

        sign_text = (
            f"{self._key_name}\n"
            f"{ttl}\n"
            f"{capability_json}\n"
            f"{client_id}\n"
            f"{timestamp}\n"
            f"{nonce}\n"
        )
        mac = base64.b64encode(
            hmac.new(
                self._key_secret.encode("utf-8"),
                sign_text.encode("utf-8"),
                hashlib.sha256,
            ).digest()
        ).decode("ascii")

        return {
            "keyName": self._key_name,
            "clientId": client_id,
            "capability": capability_json,
            "ttl": ttl,
            "timestamp": timestamp,
            "nonce": nonce,
            "mac": mac,
        }

    def request_token_details(self, client_id: str, capability: dict) -> dict:
        """Exchanges a signed TokenRequest server-side with Ably and returns TokenDetails."""
        token_req = self.create_token_request(client_id=client_id, capability=capability)
        encoded_key = urllib.parse.quote(self._key_name, safe="")
        url = f"{self.REST_BASE_URL}/keys/{encoded_key}/requestToken"
        body = json.dumps(token_req).encode("utf-8")
        req = urllib.request.Request(
            url,
            data=body,
            method="POST",
            headers={
                "Content-Type": "application/json",
                "Accept": "application/json",
            },
        )
        with urllib.request.urlopen(req, timeout=8) as resp:
            raw = resp.read().decode("utf-8", errors="replace")
            return json.loads(raw)

    def verify_connection(self, client_id: str, capability: dict) -> dict:
        """Exchanges a signed TokenRequest with Ably REST to verify key, signature, clock, and network."""
        token_req = self.create_token_request(client_id=client_id, capability=capability)
        encoded_key = urllib.parse.quote(self._key_name, safe="")
        url = f"{self.REST_BASE_URL}/keys/{encoded_key}/requestToken"
        body = json.dumps(token_req).encode("utf-8")
        req = urllib.request.Request(
            url,
            data=body,
            method="POST",
            headers={
                "Content-Type": "application/json",
                "Accept": "application/json",
            },
        )
        try:
            with urllib.request.urlopen(req, timeout=8) as resp:
                raw = resp.read().decode("utf-8", errors="replace")
                parsed = json.loads(raw) if raw else {}
                return {
                    "ok": True,
                    "status_code": resp.status,
                    "key_name": self._key_name,
                    "granted_capability": parsed.get("capability", ""),
                    "expires_ms": parsed.get("expires"),
                    "error": None,
                }
        except urllib.error.HTTPError as exc:
            raw_err = exc.read().decode("utf-8", errors="replace")
            err_msg = raw_err
            try:
                err_json = json.loads(raw_err)
                err_obj = err_json.get("error") or {}
                code = err_obj.get("code")
                msg = err_obj.get("message") or raw_err
                err_msg = f"[{code}] {msg}" if code else msg
            except Exception:
                pass
            return {
                "ok": False,
                "status_code": exc.code,
                "key_name": self._key_name,
                "granted_capability": "",
                "expires_ms": None,
                "error": err_msg[:400],
            }
        except Exception as exc:
            return {
                "ok": False,
                "status_code": None,
                "key_name": self._key_name,
                "granted_capability": "",
                "expires_ms": None,
                "error": str(exc)[:400],
            }


class NoopRealtimePublisher(RealtimePublisher):
    """Used in local pytest runs when ABLY_API_KEY is not configured."""

    def publish(self, channel: str, event_name: str, data: dict) -> None:
        return None

    def create_token_request(self, client_id: str, capability: dict) -> dict:
        return {"clientId": client_id, "capability": capability, "mock": True}

    def request_token_details(self, client_id: str, capability: dict) -> dict:
        return {"clientId": client_id, "capability": capability, "mock": True}

    def verify_connection(self, client_id: str, capability: dict) -> dict:
        return {
            "ok": False,
            "status_code": None,
            "key_name": "",
            "granted_capability": "",
            "expires_ms": None,
            "error": "Realtime driver is in noop/standby mode (ABLY_API_KEY not active).",
        }


def get_realtime_publisher() -> RealtimePublisher:
    driver = (
        getattr(settings, "REALTIME_DRIVER", None)
        or os.environ.get("REALTIME_DRIVER", "noop")
    ).strip().lower()
    api_key = (
        getattr(settings, "ABLY_API_KEY", None)
        or os.environ.get("ABLY_API_KEY", "")
    ).strip()
    if driver == "ably" and ":" in api_key:
        return AblyRealtimePublisher(api_key)
    return NoopRealtimePublisher()
