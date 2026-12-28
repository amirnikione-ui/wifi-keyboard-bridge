#!/usr/bin/env python3
"""Reference client for the WiFi Keyboard Bridge protocol.

The Android app implements the same protocol natively; this script is used for
integration tests and diagnostics. It speaks TLS with certificate pinning,
pairs with a one-time code from the QR payload and then sends input events.
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import hmac
import json
import socket
import ssl
import sys
import time
from dataclasses import dataclass
from pathlib import Path
from urllib.parse import parse_qs, urlparse


@dataclass
class PairingInfo:
    host: str
    port: int
    code: str
    fingerprint: str
    server_name: str = ""


def parse_pairing_payload(payload: str) -> PairingInfo:
    parsed = urlparse(payload.strip())
    if parsed.scheme != "wkb" or parsed.netloc != "pair":
        raise ValueError("not a wkb://pair?... payload")
    q = parse_qs(parsed.query)
    try:
        return PairingInfo(
            host=q["h"][0],
            port=int(q["p"][0]),
            code=q["c"][0],
            fingerprint=q["f"][0].lower(),
            server_name=q.get("n", [""])[0],
        )
    except (KeyError, IndexError, ValueError) as exc:
        raise ValueError(f"invalid pairing payload: {exc}") from exc


class PinnedTls:
    """SSL context that accepts exactly one certificate (by SHA-256 fingerprint)."""

    def __init__(self, fingerprint_hex: str) -> None:
        self.fingerprint = fingerprint_hex.lower()
        self._ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        self._ctx.check_hostname = False
        self._ctx.verify_mode = ssl.CERT_NONE
        self._ctx.minimum_version = ssl.TLSVersion.TLSv1_2

    def wrap(self, raw: socket.socket) -> ssl.SSLSocket:
        sock = self._ctx.wrap_socket(raw, server_hostname="wifi-keyboard-bridge")
        der = sock.getpeercert(binary_form=True) or b""
        actual = hashlib.sha256(der).hexdigest()
        if not hmac.compare_digest(actual, self.fingerprint):
            sock.close()
            raise ssl.SSLCertVerificationError(
                f"certificate fingerprint mismatch: expected {self.fingerprint[:16]}… got {actual[:16]}…"
            )
        return sock


class BridgeClient:
    def __init__(self, host: str, port: int, fingerprint: str, timeout: float = 10.0) -> None:
        self.host = host
        self.port = int(port)
        self.fingerprint = fingerprint
        self.timeout = timeout
        self.sock: ssl.SSLSocket | None = None
        self._buffer = b""

    # -- transport -----------------------------------------------------------
    def connect(self) -> None:
        raw = socket.create_connection((self.host, self.port), timeout=self.timeout)
        raw.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
        self.sock = PinnedTls(self.fingerprint).wrap(raw)
        self.sock.settimeout(self.timeout)
        self._buffer = b""

    def close(self) -> None:
        if self.sock is not None:
            try:
                self.sock.close()
            except OSError:
                pass
            self.sock = None

    def __enter__(self) -> "BridgeClient":
        self.connect()
        return self

    def __exit__(self, *exc) -> None:
        self.close()

    def _readline(self) -> dict:
        assert self.sock is not None
        while b"\n" not in self._buffer:
            chunk = self.sock.recv(65536)
            if not chunk:
                raise ConnectionError("server closed the connection")
            self._buffer += chunk
        line, self._buffer = self._buffer.split(b"\n", 1)
        return json.loads(line.decode("utf-8"))

    def _write(self, message: dict) -> None:
        assert self.sock is not None
        self.sock.sendall((json.dumps(message, ensure_ascii=False, separators=(",", ":")) + "\n").encode("utf-8"))

    # -- handshake -----------------------------------------------------------
    def pair(self, code: str, device_name: str) -> dict:
        """Pair with the one-time code. Returns {'id', 'key', 'name', 'server'}."""
        challenge = self._readline()
        if challenge.get("t") != "challenge":
            raise RuntimeError(f"unexpected message: {challenge}")
        self._write({"t": "pair", "code": code, "name": device_name})
        reply = self._readline()
        if reply.get("t") != "paired":
            raise RuntimeError(f"pairing failed: {reply}")
        return reply

    def authenticate(self, device_id: str, key_b64: str) -> dict:
        challenge = self._readline()
        if challenge.get("t") != "challenge":
            raise RuntimeError(f"unexpected message: {challenge}")
        nonce = base64.b64decode(challenge["nonce"])
        proof = hmac.new(base64.b64decode(key_b64), nonce, hashlib.sha256).hexdigest()
        self._write({"t": "auth", "id": device_id, "proof": proof})
        reply = self._readline()
        if reply.get("t") != "ok":
            raise RuntimeError(f"authentication failed: {reply}")
        return reply

    # -- input events --------------------------------------------------------
    def send_text(self, text: str) -> None:
        self._write({"t": "text", "s": text})

    def send_backspace(self, count: int = 1) -> None:
        self._write({"t": "back", "n": count})

    def send_key(self, key: str, mods: list[str] | None = None) -> None:
        message: dict = {"t": "key", "k": key}
        if mods:
            message["m"] = mods
        self._write(message)

    def set_input_mode(self, mode: str) -> None:
        self._write({"t": "setting", "key": "input_mode", "value": mode})

    def send_move(self, dx: int, dy: int) -> None:
        self._write({"t": "move", "dx": dx, "dy": dy})

    def send_scroll(self, dy: int, dx: int = 0) -> None:
        self._write({"t": "scroll", "dy": dy, "dx": dx})

    def send_click(self, button: str = "left") -> None:
        self._write({"t": "click", "b": button})

    def send_button(self, button: str, down: bool) -> None:
        self._write({"t": "button", "b": button, "down": down})

    def send_file(self, name: str, mime: str, data: bytes, chunk_size: int = 32 * 1024) -> None:
        self._write({"t": "file", "n": name, "m": mime, "s": len(data)})
        for offset in range(0, len(data), chunk_size):
            chunk = data[offset : offset + chunk_size]
            self._write({"t": "fchunk", "d": base64.b64encode(chunk).decode("ascii")})
        self._write({"t": "fend"})

    def send_voice(self, pcm: bytes, chunk_size: int = 3200, timeout: float = 120.0) -> dict:
        """Streams 16 kHz mono s16le PCM and returns the laptop's `heard` reply."""
        self._write({"t": "voice", "state": "start"})
        for offset in range(0, len(pcm), chunk_size):
            chunk = pcm[offset : offset + chunk_size]
            self._write({"t": "vpcm", "d": base64.b64encode(chunk).decode("ascii")})
        self._write({"t": "voice", "state": "stop"})
        assert self.sock is not None
        self.sock.settimeout(timeout)
        try:
            while True:
                reply = self._readline()
                if reply.get("t") == "heard":
                    return reply
                if reply.get("t") == "error":
                    raise RuntimeError(f"server error: {reply}")
        finally:
            self.sock.settimeout(self.timeout)

    def ping(self) -> float:
        start = time.monotonic()
        self._write({"t": "ping"})
        while True:
            reply = self._readline()
            if reply.get("t") == "pong":
                return (time.monotonic() - start) * 1000.0
            if reply.get("t") == "error":
                raise RuntimeError(f"server error: {reply}")

    def read_error(self) -> dict | None:
        """Read one message if one is pending (non-blocking-ish, short timeout)."""
        assert self.sock is not None
        self.sock.settimeout(1.0)
        try:
            return self._readline()
        except (socket.timeout, TimeoutError):
            return None
        finally:
            self.sock.settimeout(self.timeout)


def load_state(path: str | Path) -> dict:
    return json.loads(Path(path).read_text(encoding="utf-8"))


def save_state(path: str | Path, state: dict) -> None:
    p = Path(path)
    p.write_text(json.dumps(state, indent=2), encoding="utf-8")
    try:
        p.chmod(0o600)
    except OSError:
        pass


def connect_paired(state_path: str | Path) -> BridgeClient:
    state = load_state(state_path)
    client = BridgeClient(state["host"], state["port"], state["fp"])
    client.connect()
    client.authenticate(state["id"], state["key"])
    return client


# --------------------------------------------------------------------------- CLI


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="WiFi Keyboard Bridge reference client")
    sub = parser.add_subparsers(dest="cmd", required=True)

    p_pair = sub.add_parser("pair", help="pair with a wkb://pair? payload")
    p_pair.add_argument("--payload", required=True)
    p_pair.add_argument("--state", required=True, help="file to store host/port/id/key")
    p_pair.add_argument("--name", default="Test client")

    p_auth = sub.add_parser("auth", help="authenticate with saved state (checks the key)")
    p_auth.add_argument("--state", required=True)

    p_send = sub.add_parser("send", help="send input events")
    p_send.add_argument("--state", required=True)
    p_send.add_argument("--text", action="append", default=[])
    p_send.add_argument("--back", type=int, default=0)
    p_send.add_argument("--key", action="append", default=[], help="key name (optionally key:mod,mod)")
    p_send.add_argument("--mode", default=None, help="set input mode (auto/ctrl+v/ctrl+shift+v/keystrokes)")
    p_send.add_argument("--ping", action="store_true")

    p_ping = sub.add_parser("ping", help="measure handshake + round trip latency")
    p_ping.add_argument("--state", required=True)

    args = parser.parse_args(argv)

    if args.cmd == "pair":
        info = parse_pairing_payload(args.payload)
        client = BridgeClient(info.host, info.port, info.fingerprint)
        client.connect()
        reply = client.pair(info.code, args.name)
        state = {
            "host": info.host,
            "port": info.port,
            "fp": info.fingerprint,
            "id": reply["id"],
            "key": reply["key"],
            "name": reply.get("name", args.name),
            "server": reply.get("server", ""),
        }
        save_state(args.state, state)
        print(json.dumps({"paired": True, "id": state["id"], "server": state["server"]}))
        client.close()
        return 0

    if args.cmd == "auth":
        client = connect_paired(args.state)
        print(json.dumps({"authenticated": True}))
        client.close()
        return 0

    if args.cmd == "ping":
        client = connect_paired(args.state)
        print(f"{client.ping():.1f} ms")
        client.close()
        return 0

    if args.cmd == "send":
        client = connect_paired(args.state)
        if args.mode:
            client.set_input_mode(args.mode)
        for text in args.text:
            client.send_text(text)
        if args.back:
            client.send_backspace(args.back)
        for spec in args.key:
            name, _, mods = spec.partition(":")
            client.send_key(name, [m for m in mods.split(",") if m] or None)
        if args.ping or True:
            print(f"ping {client.ping():.1f} ms")
        client.close()
        return 0
    return 0


if __name__ == "__main__":
    sys.exit(main())
