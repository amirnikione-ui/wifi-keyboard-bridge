"""Persistent configuration for the Fedora server."""

from __future__ import annotations

import json
from dataclasses import asdict, dataclass, fields
from pathlib import Path

INPUT_MODES = ("auto", "ctrl+v", "ctrl+shift+v", "keystrokes")


@dataclass
class Config:
    port: int = 45790
    discovery_port: int = 45789
    bind_host: str = "0.0.0.0"
    advertised_host: str | None = None
    # How text is delivered to the focused application:
    #   auto         - clipboard paste using Ctrl+V
    #   ctrl+v       - clipboard paste using Ctrl+V
    #   ctrl+shift+v - clipboard paste using Ctrl+Shift+V (terminals such as Konsole)
    #   keystrokes   - type ASCII directly through the virtual keyboard (US layout)
    input_mode: str = "auto"
    paste_delay_ms: int = 35
    key_delay_ms: int = 8
    pairing_ttl_seconds: int = 600
    idle_timeout_seconds: int = 75
    max_pending_clients: int = 4
    discovery_interval_seconds: float = 2.0

    def normalized_input_mode(self) -> str:
        mode = (self.input_mode or "auto").strip().lower()
        return mode if mode in INPUT_MODES else "auto"

    def to_dict(self) -> dict:
        return asdict(self)


def load_config(path: Path) -> Config:
    cfg = Config()
    try:
        raw = json.loads(Path(path).read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return cfg
    if isinstance(raw, dict):
        known = {f.name for f in fields(Config)}
        for key, value in raw.items():
            if key in known:
                setattr(cfg, key, value)
    return cfg


def save_config(cfg: Config, path: Path) -> None:
    p = Path(path)
    tmp = p.with_suffix(".json.tmp")
    tmp.write_text(json.dumps(cfg.to_dict(), indent=2, ensure_ascii=False) + "\n", encoding="utf-8")
    tmp.replace(p)
