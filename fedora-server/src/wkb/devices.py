"""Storage and verification of paired devices."""

from __future__ import annotations

import base64
import hashlib
import hmac
import json
import os
import secrets
import threading
import time
from pathlib import Path


class DeviceStore:
    """Paired devices and their long-term keys, stored in a 0600 JSON file."""

    def __init__(self, path: Path) -> None:
        self.path = Path(path)
        self._lock = threading.RLock()
        self._devices: dict[str, dict] = {}
        self._load()

    # -- persistence ---------------------------------------------------------
    def _load(self) -> None:
        try:
            raw = json.loads(self.path.read_text(encoding="utf-8"))
        except (OSError, ValueError):
            return
        devices = raw.get("devices") if isinstance(raw, dict) else None
        if isinstance(devices, dict):
            for dev_id, dev in devices.items():
                if isinstance(dev, dict) and isinstance(dev.get("key"), str):
                    self._devices[str(dev_id)] = dev

    def _save(self) -> None:
        payload = {"version": 1, "devices": self._devices}
        self.path.parent.mkdir(parents=True, exist_ok=True)
        tmp = self.path.with_suffix(".json.tmp")
        fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
        with os.fdopen(fd, "w", encoding="utf-8") as fh:
            json.dump(payload, fh, indent=2, ensure_ascii=False)
        os.chmod(tmp, 0o600)
        tmp.replace(self.path)

    # -- operations ----------------------------------------------------------
    def list(self) -> list[dict]:
        with self._lock:
            return [
                {
                    "id": dev_id,
                    "name": dev.get("name", "Unknown"),
                    "created_at": dev.get("created_at", 0),
                    "last_seen_at": dev.get("last_seen_at", 0),
                }
                for dev_id, dev in sorted(self._devices.items(), key=lambda kv: kv[1].get("created_at", 0))
            ]

    def get(self, device_id: str) -> dict | None:
        with self._lock:
            dev = self._devices.get(device_id)
            return dict(dev) if dev else None

    def add(self, name: str) -> tuple[dict, str]:
        """Register a new device; returns (record, base64 key)."""
        with self._lock:
            device_id = secrets.token_hex(8)
            key = secrets.token_bytes(32)
            now = time.time()
            record = {
                "id": device_id,
                "name": (name or "Android device").strip()[:64] or "Android device",
                "key": base64.b64encode(key).decode("ascii"),
                "created_at": now,
                "last_seen_at": now,
            }
            self._devices[device_id] = record
            self._save()
            return dict(record), record["key"]

    def verify_proof(self, device_id: str, nonce: bytes, proof_hex: str) -> bool:
        with self._lock:
            dev = self._devices.get(device_id)
        if not dev:
            return False
        try:
            key = base64.b64decode(dev["key"])
        except (ValueError, KeyError):
            return False
        expected = hmac.new(key, nonce, hashlib.sha256).hexdigest()
        return hmac.compare_digest(expected, (proof_hex or "").strip().lower())

    def touch(self, device_id: str) -> None:
        with self._lock:
            dev = self._devices.get(device_id)
            if dev is None:
                return
            dev["last_seen_at"] = time.time()
            self._save()

    def remove(self, device_id: str) -> bool:
        with self._lock:
            if device_id in self._devices:
                del self._devices[device_id]
                self._save()
                return True
            return False

    def clear(self) -> int:
        with self._lock:
            count = len(self._devices)
            self._devices.clear()
            self._save()
            return count

    def __len__(self) -> int:
        with self._lock:
            return len(self._devices)
