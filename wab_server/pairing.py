"""One-time codes that let a phone sign in by scanning a QR code."""

from __future__ import annotations

import base64
import ipaddress
import re
import secrets
import threading
import time
from urllib.parse import urlencode, urlsplit

CODE_SECONDS = 10 * 60
_NAME_RE = re.compile(r"[a-z0-9]([a-z0-9.-]{0,251}[a-z0-9])?")


class Codes:
    """Kept in memory only: a code is worth a password for as long as it lives."""

    def __init__(self):
        self._codes: dict[str, tuple[int, float]] = {}
        self._lock = threading.Lock()

    def new(self, user_id: int) -> str:
        """A fresh code. Any earlier code of this user stops working."""
        code = secrets.token_urlsafe(24)
        now = time.monotonic()
        with self._lock:
            self._codes = {
                c: (u, end) for c, (u, end) in self._codes.items() if end > now and u != user_id
            }
            self._codes[code] = (user_id, now + CODE_SECONDS)
        return code

    def use(self, code: str) -> int | None:
        with self._lock:
            user_id, end = self._codes.pop(code, (None, 0.0))
        return user_id if end > time.monotonic() else None

    def forget(self, user_id: int) -> None:
        with self._lock:
            self._codes = {c: v for c, v in self._codes.items() if v[0] != user_id}


def reachable_host(text: str) -> str | None:
    """The host in what the user typed or the browser used; None if a phone cannot reach it."""
    text = text.strip().lower()
    try:
        host = urlsplit(text if "://" in text else "//" + text).hostname or ""
        address = ipaddress.ip_address(host)
    except ValueError:
        if "://" not in text and ":" in text.partition(":")[2]:
            return None
        ok = _NAME_RE.fullmatch(host) and host != "localhost" and not host.endswith(".localhost")
        return host if ok else None
    if address.version != 4 or address.is_loopback or address.is_unspecified:
        return None
    return host


def target(origin: str, direct_tls: bool, typed: str, tls: dict | None) -> tuple[str, str] | None:
    """Address and certificate fingerprint for the phone, or None if the address must be typed.

    `origin` is how the browser reached this page. HTTPS that did not end at this server came through
    a reverse proxy, whose certificate the phone can check by itself. `typed` is an address from the
    user or from the server's settings, and wins; "https://" in it means such a proxy.
    """
    if typed.lower().startswith("https://") and (host := reachable_host(typed)):
        try:
            port = urlsplit(typed).port
        except ValueError:
            return None
        if tls is None or port != tls["port"]:
            return f"https://{host}" + (f":{port}" if port else ""), ""
    if not typed and urlsplit(origin).scheme == "https" and not direct_tls:
        return origin, ""
    host = reachable_host(typed or origin)
    if host is None or tls is None:
        return None
    return f"https://{host}:{tls['port']}", tls["sha256"]


def link(server: str, fingerprint: str, code: str) -> str:
    """What the QR code says. Read by the app in Pairing.kt."""
    # Kept short, so that the code has fewer and larger squares.
    pin = base64.urlsafe_b64encode(bytes.fromhex(fingerprint)).decode().rstrip("=")
    return "chatich://pair?" + urlencode({"v": 1, "s": server, "f": pin, "c": code}, safe=":/")
