"""LAN address discovery (no external dependencies, works offline)."""

from __future__ import annotations

import re
import socket
import subprocess


def _run(cmd: list[str]) -> str:
    try:
        return subprocess.run(cmd, capture_output=True, text=True, timeout=3).stdout
    except (OSError, subprocess.SubprocessError):
        return ""


def local_addresses() -> list[str]:
    """All non-loopback IPv4 addresses of this machine."""
    addrs: list[str] = []
    out = _run(["ip", "-4", "-o", "addr", "show"])
    for line in out.splitlines():
        m = re.search(r"inet (\d+\.\d+\.\d+\.\d+)/", line)
        if m and not m.group(1).startswith("127."):
            addrs.append(m.group(1))
    if not addrs:
        try:
            for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
                ip = info[4][0]
                if not ip.startswith("127.") and ip not in addrs:
                    addrs.append(ip)
        except OSError:
            pass
    return addrs


def primary_ip() -> str:
    """The IP address used for the default route (the one a phone can reach)."""
    out = _run(["ip", "-4", "route", "get", "192.0.2.1"])
    m = re.search(r"src (\d+\.\d+\.\d+\.\d+)", out)
    if m:
        return m.group(1)
    probe = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        probe.connect(("192.0.2.1", 9))
        ip = probe.getsockname()[0]
        if ip and not ip.startswith("127."):
            return ip
    except OSError:
        pass
    finally:
        probe.close()
    addrs = local_addresses()
    return addrs[0] if addrs else "127.0.0.1"


def broadcast_addresses() -> list[str]:
    """Directed broadcast addresses of every IPv4 interface, plus 255.255.255.255."""
    result: list[str] = []
    out = _run(["ip", "-4", "-o", "addr", "show"])
    for line in out.splitlines():
        m = re.search(r"inet (\d+\.\d+\.\d+\.\d+)/(\d+)", line)
        if not m:
            continue
        ip, prefix = m.group(1), int(m.group(2))
        if ip.startswith("127."):
            continue
        b = re.search(r"brd (\d+\.\d+\.\d+\.\d+)", line)
        if b:
            addr = b.group(1)
        else:
            packed = int.from_bytes(socket.inet_aton(ip), "big")
            mask = (0xFFFFFFFF << (32 - prefix)) & 0xFFFFFFFF if prefix < 32 else 0xFFFFFFFF
            addr = socket.inet_ntoa((packed | (~mask & 0xFFFFFFFF)).to_bytes(4, "big"))
        if addr not in result:
            result.append(addr)
    if "255.255.255.255" not in result:
        result.append("255.255.255.255")
    return result
