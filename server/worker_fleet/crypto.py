"""Fernet / MultiFernet secret encryption and proxy URL normalization helpers."""

from __future__ import annotations

from urllib.parse import urlparse, urlunparse

from cryptography.fernet import Fernet, InvalidToken, MultiFernet
from django.conf import settings


class EncryptionKeyMissingError(RuntimeError):
    """Raised only when encrypting or decrypting a secret while TERBET_PROXY_ENCRYPTION_KEY is unset."""


class SecretDecryptionError(RuntimeError):
    """Raised when ciphertext cannot be decrypted with configured Fernet keys."""


def _load_multi_fernet() -> MultiFernet:
    raw = str(getattr(settings, "TERBET_PROXY_ENCRYPTION_KEY", "") or "").strip()
    if not raw:
        raise EncryptionKeyMissingError(
            "TERBET_PROXY_ENCRYPTION_KEY is not configured; cannot encrypt or decrypt secrets."
        )
    keys = [k.strip() for k in raw.split(",") if k.strip()]
    if not keys:
        raise EncryptionKeyMissingError(
            "TERBET_PROXY_ENCRYPTION_KEY contains no valid Fernet keys."
        )
    try:
        fernets = [Fernet(k.encode("ascii")) for k in keys]
    except Exception as exc:
        raise EncryptionKeyMissingError(
            "TERBET_PROXY_ENCRYPTION_KEY contains an invalid Fernet key format."
        ) from exc
    return MultiFernet(fernets)


def encrypt_secret(plaintext: str) -> str:
    """Encrypt a non-empty secret using MultiFernet (empty input returns empty string)."""
    if not plaintext:
        return ""
    mf = _load_multi_fernet()
    return mf.encrypt(plaintext.encode("utf-8")).decode("ascii")


def decrypt_secret(ciphertext: str) -> str:
    """Decrypt a non-empty Fernet ciphertext (empty input returns empty string)."""
    if not ciphertext:
        return ""
    mf = _load_multi_fernet()
    try:
        return mf.decrypt(ciphertext.encode("ascii")).decode("utf-8")
    except (InvalidToken, ValueError) as exc:
        raise SecretDecryptionError("Failed to decrypt stored secret with configured key(s).") from exc


def validate_proxy_server(server: str, *, has_auth: bool = False) -> str:
    """Validate and normalize proxy server URL (no embedded creds, no authenticated SOCKS5)."""
    cleaned = (server or "").strip()
    if not cleaned:
        return ""
    if "://" not in cleaned:
        cleaned = f"http://{cleaned}"
    parsed = urlparse(cleaned)
    scheme = (parsed.scheme or "").lower()
    if scheme not in ("http", "https", "socks5", "socks5h"):
        raise ValueError(f"Unsupported proxy scheme {scheme!r}. Use http://, https://, or IP-whitelisted socks5://.")
    if parsed.username is not None or parsed.password is not None:
        raise ValueError(
            "Do not embed username:password inside proxy_server; use the quick-paste parser or separate username/password fields."
        )
    if not parsed.hostname or not parsed.port:
        raise ValueError("proxy_server must include both host and port (e.g. http://host:port).")
    if scheme in ("socks5", "socks5h") and has_auth:
        raise ValueError(
            "Authenticated SOCKS5 proxies are not supported by Chromium. Use an authenticated HTTP proxy (http://host:port) or an IP-whitelisted SOCKS5 proxy without credentials."
        )
    normalized_netloc = f"{parsed.hostname}:{parsed.port}"
    return urlunparse((scheme, normalized_netloc, "", "", "", ""))


def parse_proxy_string(raw: str) -> dict[str, str]:
    """Parse pasted 'http://user:pass@host:port' or 'host:port:user:pass' into separate fields."""
    text = (raw or "").strip()
    if not text:
        raise ValueError("Proxy string is empty.")

    if "://" in text:
        parsed = urlparse(text)
        scheme = (parsed.scheme or "").lower()
        if scheme not in ("http", "https", "socks5", "socks5h"):
            raise ValueError(f"Unsupported proxy scheme {scheme!r}.")
        if not parsed.hostname or not parsed.port:
            raise ValueError("Proxy URL must contain host and port.")
        username = parsed.username or ""
        password = parsed.password or ""
        has_auth = bool(username or password)
        if scheme in ("socks5", "socks5h") and has_auth:
            raise ValueError(
                "Authenticated SOCKS5 proxies are not supported by Chromium. Use an authenticated HTTP proxy (http://host:port) or IP-whitelisted SOCKS5."
            )
        server = urlunparse((scheme, f"{parsed.hostname}:{parsed.port}", "", "", "", ""))
        return {"server": server, "username": username, "password": password}

    parts = text.split(":")
    if len(parts) == 2:
        host, port_str = parts
        server = validate_proxy_server(f"http://{host.strip()}:{port_str.strip()}", has_auth=False)
        return {"server": server, "username": "", "password": ""}
    if len(parts) >= 4:
        host = parts[0].strip()
        port_str = parts[1].strip()
        username = parts[2].strip()
        password = ":".join(parts[3:]).strip()
        if not host or not port_str.isdigit():
            raise ValueError("Expected format host:port:user:pass or http://user:pass@host:port.")
        server = validate_proxy_server(f"http://{host}:{port_str}", has_auth=bool(username or password))
        return {"server": server, "username": username, "password": password}
    raise ValueError("Expected format host:port, host:port:user:pass, or http://user:pass@host:port.")


def redact_proxy_server_label(server: str) -> str:
    """Return scheme://host:port without any credentials for safe logging/audit."""
    cleaned = (server or "").strip()
    if not cleaned:
        return ""
    if "://" not in cleaned:
        cleaned = f"http://{cleaned}"
    try:
        parsed = urlparse(cleaned)
        if parsed.hostname and parsed.port:
            return f"{parsed.scheme.lower()}://{parsed.hostname}:{parsed.port}"
        return parsed.hostname or ""
    except Exception:
        return "<proxy>"
