"""Per-provider proxy resolution, Playwright dict conversion, fingerprinting, and secret redaction."""

from __future__ import annotations

from collections.abc import Sequence
from dataclasses import dataclass
import hashlib
import ipaddress
import json
import re
from typing import Any, Mapping
from urllib.parse import urlparse, urlunparse

_CRED_URL_RE = re.compile(r"([a-zA-Z][a-zA-Z0-9+.-]*://)([^/\s:@]+):([^/\s@]+)@")


@dataclass(frozen=True)
class ResolvedProxy:
    """Normalized proxy configuration ready for Apostate/Playwright persistent contexts."""

    source: str  # "db" | "env" | "direct"
    server: str = ""
    username: str = ""
    password: str = ""
    bypass: str = ""

    @property
    def is_configured(self) -> bool:
        return bool(self.server.strip())

    def to_playwright_proxy(self) -> dict[str, str] | None:
        """Return separate Playwright proxy dict fields (never embedded credentials)."""
        server = self.server.strip()
        if not server:
            return None
        cfg: dict[str, str] = {"server": server}
        if self.username:
            cfg["username"] = self.username
        if self.password:
            cfg["password"] = self.password
        if self.bypass:
            cfg["bypass"] = self.bypass
        return cfg

    def fingerprint(self) -> str:
        """Return deterministic SHA-256 hash representing the effective proxy settings."""
        canonical = json.dumps(
            {
                "server": self.server.strip(),
                "username": self.username,
                "password": self.password,
                "bypass": self.bypass.strip(),
            },
            sort_keys=True,
            separators=(",", ":"),
        )
        return hashlib.sha256(canonical.encode("utf-8")).hexdigest()

    def redacted_label(self) -> str:
        """Return safe scheme://host:port (or 'direct') with zero credentials."""
        cleaned = self.server.strip()
        if not cleaned:
            return "direct"
        if "://" not in cleaned:
            cleaned = f"http://{cleaned}"
        try:
            parsed = urlparse(cleaned)
            if parsed.hostname and parsed.port:
                return f"{parsed.scheme.lower()}://{parsed.hostname}:{parsed.port}"
            if parsed.hostname:
                return f"{parsed.scheme.lower()}://{parsed.hostname}"
        except Exception:
            pass
        return "<proxy>"


def parse_proxy_url(raw: str | None) -> tuple[str, str, str]:
    """Parse env proxy string ('http://user:pass@host:port' or 'host:port:user:pass') into (server, user, pass)."""
    text = (raw or "").strip()
    if not text:
        return "", "", ""

    if "://" in text:
        parsed = urlparse(text)
        scheme = (parsed.scheme or "").lower()
        if not parsed.hostname or not parsed.port:
            raise ValueError("Proxy URL must include host and port")
        server = urlunparse((scheme, f"{parsed.hostname}:{parsed.port}", "", "", "", ""))
        username = parsed.username or ""
        password = parsed.password or ""
        if scheme in ("socks5", "socks5h") and (username or password):
            raise ValueError(
                "Authenticated SOCKS5 proxies are not supported by Chromium; use HTTP proxy or IP-whitelisted SOCKS5."
            )
        return server, username, password

    parts = text.split(":")
    if len(parts) == 2:
        host, port_str = parts[0].strip(), parts[1].strip()
        if not host or not port_str.isdigit():
            raise ValueError("Invalid proxy format")
        return f"http://{host}:{port_str}", "", ""
    if len(parts) >= 4:
        host, port_str, username = parts[0].strip(), parts[1].strip(), parts[2].strip()
        password = ":".join(parts[3:]).strip()
        if not host or not port_str.isdigit():
            raise ValueError("Invalid proxy format")
        return f"http://{host}:{port_str}", username, password
    raise ValueError("Invalid proxy format")


def resolve_provider_proxy(
    provider: str,
    provider_proxy_payload: Mapping[str, Any] | None,
    env_proxy_url: str | None,
) -> ResolvedProxy:
    """Resolve effective proxy for a provider: DB-delivered enabled proxy overrides .env fallback."""
    _ = provider
    if isinstance(provider_proxy_payload, Mapping) and provider_proxy_payload.get("enabled"):
        raw_server = str(provider_proxy_payload.get("server") or "").strip()
        if raw_server:
            server, parsed_user, parsed_pass = parse_proxy_url(raw_server)
            username = str(provider_proxy_payload.get("username") or parsed_user or "")
            password = str(provider_proxy_payload.get("password") or parsed_pass or "")
            bypass = str(provider_proxy_payload.get("bypass") or "").strip()
            return ResolvedProxy(
                source="db",
                server=server,
                username=username,
                password=password,
                bypass=bypass,
            )

    if env_proxy_url and env_proxy_url.strip():
        server, username, password = parse_proxy_url(env_proxy_url)
        return ResolvedProxy(
            source="env",
            server=server,
            username=username,
            password=password,
            bypass="",
        )

    return ResolvedProxy(source="direct")


def redact_proxy_secrets(text: str, extra_secrets: Sequence[str] = ()) -> str:
    """Strip embedded proxy credentials and any known secret strings from log messages."""
    redacted = _CRED_URL_RE.sub(r"\1***:***@", str(text))
    for secret in extra_secrets:
        if secret:
            redacted = redacted.replace(secret, "***")
    return redacted


def mask_exit_ip(raw_ip: str | None) -> str:
    """Return a privacy-masked IP prefix (never logs full raw proxy exit address)."""
    cleaned = (raw_ip or "").strip()
    if not cleaned:
        return ""
    try:
        ip = ipaddress.ip_address(cleaned)
    except ValueError:
        return "masked"
    if isinstance(ip, ipaddress.IPv4Address):
        octets = cleaned.split(".")
        return f"{octets[0]}.{octets[1]}.x.x"
    exploded = ip.exploded.split(":")
    return f"{exploded[0]}:{exploded[1]}::xxxx"
