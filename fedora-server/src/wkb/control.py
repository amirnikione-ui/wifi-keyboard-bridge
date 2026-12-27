"""Client for the local control socket (used by the wkb CLI)."""

from __future__ import annotations

import json
import socket

from . import protocol
from .paths import control_socket


class ControlError(RuntimeError):
    pass


def control_request(cmd: dict, timeout: float = 4.0) -> dict:
    sock_path = control_socket()
    if not sock_path.exists():
        raise ControlError("server is not running")
    sock = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    sock.settimeout(timeout)
    try:
        sock.connect(str(sock_path))
        sock.sendall(protocol.encode(cmd))
        data = b""
        while b"\n" not in data:
            chunk = sock.recv(65536)
            if not chunk:
                break
            data += chunk
    except OSError as exc:
        raise ControlError(str(exc)) from exc
    finally:
        sock.close()
    try:
        return json.loads(data.decode("utf-8"))
    except ValueError as exc:
        raise ControlError("invalid response from server") from exc


def server_running() -> bool:
    try:
        reply = control_request({"cmd": "status"}, timeout=1.5)
        return bool(reply.get("ok"))
    except ControlError:
        return False
