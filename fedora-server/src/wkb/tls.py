"""Self-signed TLS certificate management and pinning fingerprint."""

from __future__ import annotations

import hashlib
import os
import shutil
import ssl
import subprocess
from pathlib import Path


class TlsSetupError(RuntimeError):
    pass


def ensure_cert(cert_path: Path, key_path: Path, hostname: str, ips: list[str]) -> None:
    cert_path, key_path = Path(cert_path), Path(key_path)
    if cert_path.is_file() and key_path.is_file():
        return
    openssl = shutil.which("openssl")
    if not openssl:
        raise TlsSetupError("openssl not found; install the openssl package (sudo dnf install openssl)")
    san = [f"DNS:{hostname}", "DNS:localhost"]
    for ip in dict.fromkeys(ips + ["127.0.0.1"]):
        if ip and ":" not in ip:
            san.append(f"IP:{ip}")
    tmp_key = key_path.with_suffix(".pem.tmp")
    cmd = [
        openssl, "req", "-x509", "-newkey", "rsa:2048", "-nodes",
        "-keyout", str(tmp_key), "-out", str(cert_path),
        "-days", "3650", "-subj", "/CN=wifi-keyboard-bridge",
        "-addext", "subjectAltName=" + ",".join(san),
        "-addext", "basicConstraints=critical,CA:FALSE",
        "-addext", "keyUsage=critical,digitalSignature,keyEncipherment",
        "-addext", "extendedKeyUsage=serverAuth",
    ]
    proc = subprocess.run(cmd, capture_output=True, text=True, timeout=60)
    if proc.returncode != 0:
        tmp_key.unlink(missing_ok=True)
        raise TlsSetupError(f"openssl failed: {proc.stderr.strip()[:400]}")
    os.chmod(tmp_key, 0o600)
    tmp_key.replace(key_path)
    os.chmod(cert_path, 0o644)
    os.chmod(key_path, 0o600)


def cert_fingerprint(cert_path: Path) -> str:
    pem = Path(cert_path).read_text(encoding="ascii")
    der = ssl.PEM_cert_to_DER_cert(pem)
    return hashlib.sha256(der).hexdigest()


def make_server_context(cert_path: Path, key_path: Path) -> ssl.SSLContext:
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    ctx.load_cert_chain(certfile=str(cert_path), keyfile=str(key_path))
    ctx.options |= ssl.OP_NO_COMPRESSION
    return ctx
