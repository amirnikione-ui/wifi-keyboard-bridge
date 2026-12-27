"""One-time pairing codes."""

from __future__ import annotations

import hmac
import secrets
import threading
import time


class PairingCode:
    """A rotating, single-use numeric pairing code."""

    def __init__(self, ttl_seconds: int = 600) -> None:
        self.ttl = ttl_seconds
        self._lock = threading.Lock()
        self._code: str | None = None
        self._expires_at: float = 0.0

    def rotate(self) -> str:
        with self._lock:
            self._code = f"{secrets.randbelow(10**6):06d}"
            self._expires_at = time.monotonic() + self.ttl
            return self._code

    def current(self) -> str:
        with self._lock:
            if self._code is None or time.monotonic() >= self._expires_at:
                self._code = f"{secrets.randbelow(10**6):06d}"
                self._expires_at = time.monotonic() + self.ttl
            return self._code

    def seconds_left(self) -> int:
        with self._lock:
            return max(0, int(self._expires_at - time.monotonic()))

    def verify(self, candidate: str) -> bool:
        with self._lock:
            if self._code is None or time.monotonic() >= self._expires_at:
                return False
            if not isinstance(candidate, str):
                return False
            return hmac.compare_digest(self._code, candidate.strip())

    def invalidate(self) -> None:
        with self._lock:
            self._code = None
            self._expires_at = 0.0
