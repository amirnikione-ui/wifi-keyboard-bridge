"""Voice-to-text on the laptop with tinyasr (https://github.com/dkaraush/tinyasr).

The phone streams 16 kHz mono PCM while the mic button is held; this module
runs the native tinyasr build over it and returns the Persian text.
"""

from __future__ import annotations

import gzip
import json
import os
import shutil
import subprocess
import tempfile
import threading
import urllib.request
from pathlib import Path

MODEL_BASE = "https://raw.githubusercontent.com/dkaraush/tinyasr/main/models"
LANGUAGES = {"fa": "fa.tzf.gz"}
VAD_FILE = "silero_vad.onnx.gz"
DEFAULT_LANG = "fa"
_LOCK = threading.Lock()


class AsrError(RuntimeError):
    pass


def models_dir() -> Path:
    override = os.environ.get("WKB_MODELS_DIR")
    if override:
        base = Path(override)
    else:
        data = os.environ.get("XDG_DATA_HOME")
        base = (Path(data) if data else Path.home() / ".local" / "share") / "wifi-keyboard-bridge" / "models"
    base.mkdir(parents=True, exist_ok=True)
    return base


def cli_path() -> Path | None:
    for candidate in (
        os.environ.get("WKB_TINYASR_CLI"),
        shutil.which("tinyasr_cli"),
        str(Path.home() / ".local" / "share" / "wifi-keyboard-bridge" / "tinyasr_cli"),
    ):
        if candidate and Path(candidate).exists():
            return Path(candidate)
    return None


def _download(name: str) -> Path:
    target = models_dir() / name.removesuffix(".gz")
    if target.exists():
        return target
    gz = models_dir() / name
    url = f"{MODEL_BASE}/{name}"
    with urllib.request.urlopen(url, timeout=120) as response, open(gz, "wb") as out:  # noqa: S310 - fixed host
        shutil.copyfileobj(response, out)
    with gzip.open(gz, "rb") as src, open(target, "wb") as dst:
        shutil.copyfileobj(src, dst)
    gz.unlink(missing_ok=True)
    return target


def ensure_models(lang: str = DEFAULT_LANG) -> tuple[Path, Path]:
    name = LANGUAGES.get(lang)
    if name is None:
        raise AsrError(f"no speech model for language {lang!r}")
    with _LOCK:
        model = _download(name)
        vad = _download(VAD_FILE)
    return model, vad


def transcribe(pcm16: bytes, lang: str = DEFAULT_LANG) -> str:
    """Runs tinyasr over 16 kHz mono s16le audio and returns the plain text."""
    if not pcm16:
        return ""
    binary = cli_path()
    if binary is None:
        raise AsrError("tinyasr_cli is not installed (run scripts/install.sh)")
    model, vad = ensure_models(lang)
    with tempfile.NamedTemporaryFile(suffix=".pcm", delete=False) as handle:
        handle.write(pcm16)
        audio_path = handle.name
    try:
        proc = subprocess.run(
            [str(binary), str(model), str(vad), lang, audio_path],
            capture_output=True,
            timeout=120,
        )
    except (OSError, subprocess.SubprocessError) as exc:
        raise AsrError(f"tinyasr failed: {exc}") from exc
    finally:
        with _suppress():
            os.unlink(audio_path)
    if proc.returncode != 0:
        detail = proc.stderr.decode("utf-8", "replace").strip()[:300]
        raise AsrError(detail or f"tinyasr exited with {proc.returncode}")
    parts: list[str] = []
    for line in proc.stdout.decode("utf-8", "replace").splitlines():
        line = line.strip()
        if not line:
            continue
        try:
            pieces = json.loads(line)
        except ValueError:
            continue
        for piece in pieces if isinstance(pieces, list) else []:
            text = str(piece.get("text") or "").strip()
            if text:
                parts.append(text)
    return " ".join(parts).strip()


class _suppress:
    def __enter__(self) -> None:
        return None

    def __exit__(self, *_exc) -> bool:
        return True
