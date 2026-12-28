"""Filesystem locations for configuration, keys and runtime state."""

from __future__ import annotations

import os
from pathlib import Path


def config_dir() -> Path:
    override = os.environ.get("WKB_CONFIG_DIR")
    if override:
        base = Path(override)
    else:
        xdg = os.environ.get("XDG_CONFIG_HOME")
        base = (Path(xdg) if xdg else Path.home() / ".config") / "wifi-keyboard-bridge"
    base.mkdir(parents=True, exist_ok=True)
    try:
        os.chmod(base, 0o700)
    except OSError:
        pass
    return base


def config_file() -> Path:
    return config_dir() / "config.json"


def devices_file() -> Path:
    return config_dir() / "devices.json"


def tls_dir() -> Path:
    d = config_dir() / "tls"
    d.mkdir(parents=True, exist_ok=True)
    try:
        os.chmod(d, 0o700)
    except OSError:
        pass
    return d


def cert_file() -> Path:
    return tls_dir() / "cert.pem"


def key_file() -> Path:
    return tls_dir() / "key.pem"


def control_socket() -> Path:
    return config_dir() / "control.sock"


def uploads_dir() -> Path:
    """Files pushed from the phone, kept so the clipboard can reference them."""
    override = os.environ.get("WKB_UPLOADS_DIR")
    if override:
        base = Path(override)
    else:
        cache = os.environ.get("XDG_CACHE_HOME")
        base = (Path(cache) if cache else Path.home() / ".cache") / "wifi-keyboard-bridge" / "files"
    base.mkdir(parents=True, exist_ok=True)
    return base


def download_dir() -> Path:
    """Where files pulled from the phone are saved (the user's Downloads)."""
    override = os.environ.get("WKB_DOWNLOAD_DIR")
    if override:
        base = Path(override)
    else:
        base = Path.home() / "Downloads" / "wkb"
    base.mkdir(parents=True, exist_ok=True)
    return base
