"""Command line interface for WiFi Keyboard Bridge (Fedora side)."""

from __future__ import annotations

import argparse
import asyncio
import contextlib
import os
import shutil
import signal
import socket
import stat
import subprocess
import sys
import time
from pathlib import Path

from . import APP_NAME, __version__, addresses, paths, qr
from .config import INPUT_MODES, load_config
from .control import ControlError, control_request, server_running
from .devices import DeviceStore
from .injector import Injector, InjectorUnavailable
from .pairing import PairingCode
from .server import BridgeServer

COLOR = sys.stdout.isatty()


def _c(text: str, code: str) -> str:
    return f"\033[{code}m{text}\033[0m" if COLOR else text


def _bold(text: str) -> str:
    return _c(text, "1")


def _dim(text: str) -> str:
    return _c(text, "2")


def _green(text: str) -> str:
    return _c(text, "32")


def _yellow(text: str) -> str:
    return _c(text, "33")


def _red(text: str) -> str:
    return _c(text, "31")


def _log(message: str) -> None:
    stamp = time.strftime("%H:%M:%S")
    print(f"{_dim(stamp)} {message}", file=sys.stderr, flush=True)


def _print_qr(payload: str) -> None:
    matrix = qr.encode(payload)
    print(qr.render_ansi(matrix, border=2))


def _print_pairing_box(payload: str, code: str, host: str, port: int, expires_in: int, server_name: str) -> None:
    print()
    print(_bold(f"  {APP_NAME} — Pairing"))
    print(f"  Server   : {server_name}  ({host}:{port})")
    print(f"  Code     : {_bold(code)}   valid for {expires_in // 60} min {expires_in % 60:02d} s")
    print("  Scan the QR code with the Android app (or enter host + code manually)")
    print()
    _print_qr(payload)
    print()
    print(_dim("  payload: ") + payload)
    print()


# --------------------------------------------------------------------------- run


def cmd_run(args: argparse.Namespace) -> int:
    cfg_path = paths.config_file()
    cfg = load_config(cfg_path)
    if args.port:
        cfg.port = int(args.port)
    if args.host:
        cfg.advertised_host = args.host
    if args.input_mode:
        if args.input_mode not in INPUT_MODES:
            print(f"invalid --input-mode, choose from: {', '.join(INPUT_MODES)}", file=sys.stderr)
            return 2
        cfg.input_mode = args.input_mode

    hostname = socket.gethostname()
    ips = addresses.local_addresses()
    try:
        from . import tls

        tls.ensure_cert(paths.cert_file(), paths.key_file(), hostname, ips)
    except Exception as exc:
        print(_red(f"TLS setup failed: {exc}"), file=sys.stderr)
        return 2

    devices = DeviceStore(paths.devices_file())
    pairing = PairingCode(int(cfg.pairing_ttl_seconds))
    try:
        injector = Injector(cfg, require_keyboard=True)
    except InjectorUnavailable as exc:
        print(_red(f"Cannot inject input: {exc}"), file=sys.stderr)
        print("Hint: run 'wkb doctor' to check permissions.", file=sys.stderr)
        return 3

    quiet = bool(args.quiet)
    state = {"server": None}

    def on_event(kind: str, data: dict) -> None:
        if kind == "started":
            if quiet:
                _log(f"listening on {data.get('host')}:{data.get('port')} (keyboard: {data.get('keyboard_backend')})")
            return
        if kind == "paired":
            _log(_green(f"paired: {data.get('name')} ({data.get('peer')})"))
            if not quiet and state["server"] is not None:
                print(_green("  ✓ Device paired. You can now type from the phone."))
                print(_dim("  Run 'wkb pair' to show a new pairing QR for another device."))
                print()
        elif kind == "connected":
            _log(_green(f"connected: {data.get('name')} from {data.get('peer')}"))
        elif kind == "disconnected":
            _log(_yellow(f"disconnected: {data.get('name')} ({data.get('peer')})"))
        elif kind == "auth_failed":
            _log(_yellow(f"rejected unknown device from {data.get('peer')}"))
        elif kind == "pair_failed":
            _log(_yellow(f"bad pairing code from {data.get('peer')}"))
        elif kind == "session_closed":
            _log(f"session closed: {data.get('name')} ({data.get('peer')}) — {data.get('reason')}")
        elif kind == "session_stats":
            counts = ", ".join(f"{k}={v}" for k, v in sorted((data.get("frames") or {}).items())) or "none"
            _log(f"session frames: {data.get('name')} ({data.get('peer')}) — {counts}")
        elif kind == "session_error":
            _log(_yellow(f"session error from {data.get('peer')}: {data.get('message')}"))
        elif kind == "pairing_rotated":
            _log(f"pairing code rotated -> {data.get('code')}")
        elif kind == "error":
            _log(_red(f"injector error: {data.get('message')}"))
        elif kind == "stopped":
            _log("server stopped")

    async def main_async() -> int:
        server = BridgeServer(
            cfg,
            cfg_path,
            paths.cert_file(),
            paths.key_file(),
            devices,
            pairing,
            injector,
            on_event=on_event,
        )
        state["server"] = server
        try:
            await server.start()
        except OSError as exc:
            print(_red(f"Cannot start server on port {cfg.port}: {exc}"), file=sys.stderr)
            return 4
        loop = asyncio.get_running_loop()
        stop = asyncio.Event()
        for sig in (signal.SIGINT, signal.SIGTERM):
            try:
                loop.add_signal_handler(sig, stop.set)
            except (NotImplementedError, RuntimeError):
                pass
        if not quiet and not args.no_qr:
            info = server.status()
            _print_pairing_box(
                server.pairing_payload(),
                pairing.current(),
                info["host"],
                int(cfg.port),
                pairing.seconds_left(),
                info["name"],
            )
            print(_dim(f"  other local addresses: {', '.join(ips) or '-'}"))
            print(_dim(f"  keyboard backend: {injector.backend_name} · input mode: {injector.input_mode}"))
            print(_dim("  press Ctrl+C to stop"))
            print()
        elif not quiet:
            _log(f"listening on {addresses.primary_ip()}:{cfg.port} — run 'wkb pair' for the QR code")
        await stop.wait()
        await server.stop()
        return 0

    try:
        return asyncio.run(main_async())
    except KeyboardInterrupt:
        return 0


# --------------------------------------------------------------------------- pair


def cmd_pair(args: argparse.Namespace) -> int:
    try:
        resp = control_request({"cmd": "pairing"})
    except ControlError:
        print(_yellow("Server is not running."), file=sys.stderr)
        print("Start it first with:  wkb run   (or: systemctl --user start wifi-keyboard-bridge)", file=sys.stderr)
        return 1
    if not resp.get("ok"):
        print(_red(f"error: {resp.get('error')}"), file=sys.stderr)
        return 1
    payload = resp["payload"]
    if getattr(args, "svg", None):
        Path(args.svg).write_text(qr.render_svg(qr.encode(payload)), encoding="utf-8")
        print(f"SVG written to {args.svg}")
    if getattr(args, "png", None):
        qr.render_png(qr.encode(payload), args.png)
        print(f"PNG written to {args.png}")
    _print_pairing_box(payload, resp["code"], resp["host"], int(resp["port"]), int(resp.get("expires_in", 0)), resp.get("server", ""))
    print(f"  Android app: scan the QR, or enter  {resp['host']}:{resp['port']}  and code {_bold(resp['code'])}")
    print()
    return 0


# --------------------------------------------------------------------------- status / devices


def cmd_show(args: argparse.Namespace) -> int:
    """Show the pairing QR: from the running server, or start one in the foreground."""
    if server_running():
        return cmd_pair(argparse.Namespace(svg=None, png=None))
    return cmd_run(argparse.Namespace(port=None, host=None, input_mode=None, quiet=False, no_qr=False))


def cmd_status(args: argparse.Namespace) -> int:
    try:
        resp = control_request({"cmd": "status"})
    except ControlError:
        print(_yellow("Server: not running"))
        store = DeviceStore(paths.devices_file())
        print(f"Paired devices: {len(store)}")
        return 1
    if not resp.get("ok"):
        print(_red(f"error: {resp.get('error')}"))
        return 1
    print(_bold(f"{APP_NAME} {__version__}"))
    print(f"Status        : {_green('running')}")
    print(f"Server        : {resp['name']}  {resp['host']}:{resp['port']}")
    print(f"Addresses     : {', '.join(resp.get('addresses') or []) or '-'}")
    print(f"Keyboard      : {resp['keyboard_backend']}  ·  input mode: {resp['input_mode']}")
    print(f"TLS pin (fp)  : {resp['fingerprint']}")
    print(f"Uptime        : {resp['uptime']} s")
    sessions = resp.get("sessions") or []
    print(f"Connected     : {len(sessions)}")
    for s in sessions:
        print(f"   - {s['name']}  from {s['peer']}")
    phone = resp.get("phone") or {}
    if phone:
        battery = phone.get("battery")
        charge = " (charging)" if phone.get("charging") else ""
        print(f"Phone         : {phone.get('model')}  Android {phone.get('android')}  battery {battery}%{charge}")
    screen = resp.get("screen") or {}
    if screen.get("ts"):
        print(f"Screen share  : {screen.get('w')}x{screen.get('h')}  last frame {int(time.time() - screen['ts'])} s ago")
    devices = resp.get("devices") or []
    print(f"Paired devices: {len(devices)}")
    for d in devices:
        last = time.strftime("%Y-%m-%d %H:%M", time.localtime(d.get("last_seen_at", 0))) if d.get("last_seen_at") else "-"
        print(f"   - {d['id']}  {d['name']}  (last seen {last})")
    print(f"Next pairing code expires in {resp.get('pairing_expires_in', 0)} s")
    return 0


def cmd_devices(args: argparse.Namespace) -> int:
    store = DeviceStore(paths.devices_file())
    devices = store.list()
    if not devices:
        print("No paired devices.")
        return 0
    for d in devices:
        last = time.strftime("%Y-%m-%d %H:%M", time.localtime(d.get("last_seen_at", 0))) if d.get("last_seen_at") else "-"
        print(f"{d['id']}  {d['name']}  last seen {last}")
    return 0


def cmd_forget(args: argparse.Namespace) -> int:
    target = args.id
    if server_running():
        if target == "all":
            resp = control_request({"cmd": "revoke_all"})
            print(f"Revoked {resp.get('removed', 0)} device(s), closed {resp.get('closed_sessions', 0)} session(s).")
        else:
            resp = control_request({"cmd": "revoke", "id": target})
            if not resp.get("removed"):
                print(_yellow(f"No paired device with id {target}"), file=sys.stderr)
                return 1
            print(f"Revoked {target}, closed {resp.get('closed_sessions', 0)} session(s).")
        return 0
    store = DeviceStore(paths.devices_file())
    if target == "all":
        count = store.clear()
        print(f"Removed {count} paired device(s).")
        return 0
    if not store.remove(target):
        print(_yellow(f"No paired device with id {target}"), file=sys.stderr)
        return 1
    print(f"Removed {target}.")
    return 0


# --------------------------------------------------------------------------- doctor


def cmd_doctor(args: argparse.Namespace) -> int:
    ok = True
    checks: list[tuple[bool, str, str]] = []

    def add(good: bool, title: str, hint: str = "") -> None:
        nonlocal ok
        checks.append((good, title, hint))
        if not good:
            ok = False

    add(sys.version_info >= (3, 9), f"Python {sys.version.split()[0]}", "Python 3.9+ is required")
    add(bool(shutil.which("openssl")), "openssl available", "sudo dnf install openssl")
    uinput = Path("/dev/uinput")
    if uinput.exists():
        writable = os.access(uinput, os.W_OK)
        add(writable, "/dev/uinput writable", "run scripts/install.sh (udev rule + input group), then log out/in")
    else:
        add(False, "/dev/uinput present", "sudo modprobe uinput && run scripts/install.sh")
    add(bool(shutil.which("wl-copy")), "wl-copy available", "sudo dnf install wl-clipboard")
    wayland = os.environ.get("WAYLAND_DISPLAY") or any(
        p.name.startswith("wayland-") and not p.name.endswith(".lock")
        for p in Path(f"/run/user/{os.getuid()}").glob("wayland-*")
    ) if Path(f"/run/user/{os.getuid()}").exists() else bool(os.environ.get("WAYLAND_DISPLAY"))
    add(bool(wayland), "Wayland session found", "run inside the KDE Plasma Wayland session")

    print(_bold(f"{APP_NAME} doctor"))
    for good, title, hint in checks:
        mark = _green("✓") if good else _red("✗")
        print(f"  {mark} {title}" + (f"  — {hint}" if not good and hint else ""))
    running = server_running()
    print(f"  {'✓' if running else '·'} Server currently running" + ("" if running else "  (start with: wkb run)"))
    try:
        store = DeviceStore(paths.devices_file())
        print(f"  · paired devices: {len(store)}")
    except Exception:
        pass
    print()
    if ok:
        print(_green("Everything needed for injection is ready."))
        return 0
    print(_yellow("Some checks failed; see hints above."))
    return 1


def cmd_version(args: argparse.Namespace) -> int:
    print(f"{APP_NAME} {__version__}")
    return 0


def cmd_models(args: argparse.Namespace) -> int:
    """Downloads the tinyasr speech models (voice-to-text) ahead of time."""
    from . import asr

    lang = getattr(args, "lang", None) or asr.DEFAULT_LANG
    try:
        model, vad = asr.ensure_models(lang)
    except Exception as exc:
        print(f"model download failed: {exc}", file=sys.stderr)
        return 1
    print(f"speech model ({lang}): {model} ({model.stat().st_size // (1024 * 1024)} MB)")
    print(f"voice detector: {vad}")
    print(f"tinyasr_cli: {asr.cli_path() or 'not installed'}")
    return 0


# --------------------------------------------------------------------------- start (desktop icon)


def _notify(title: str, body: str) -> None:
    sender = shutil.which("notify-send")
    if not sender:
        return
    try:
        subprocess.run(
            [sender, "-a", APP_NAME, "-i", "input-keyboard", title, body],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
            timeout=5,
        )
    except (OSError, subprocess.SubprocessError):
        pass


def _service_unit_installed(unit: str) -> bool:
    systemctl = shutil.which("systemctl")
    if not systemctl:
        return False
    try:
        proc = subprocess.run(
            [systemctl, "--user", "list-unit-files", unit],
            stdout=subprocess.PIPE,
            stderr=subprocess.DEVNULL,
            text=True,
            timeout=5,
        )
    except (OSError, subprocess.SubprocessError):
        return False
    return proc.returncode == 0 and unit in proc.stdout


def cmd_panel(args: argparse.Namespace) -> int:
    """Opens the desktop panel: the phone's screen, its info and its files."""
    if not server_running():
        cmd_start(argparse.Namespace(notify=False))
    from .panel import run_panel

    return run_panel()


def _wait_for_server(timeout: float = 8.0) -> bool:
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        if server_running():
            return True
        time.sleep(0.25)
    return server_running()


def cmd_start(args: argparse.Namespace) -> int:
    """Start the server (systemd user service if installed) so the phone can connect."""
    unit = "wifi-keyboard-bridge.service"
    if not server_running():
        if _service_unit_installed(unit):
            with contextlib.suppress(OSError, subprocess.SubprocessError):
                subprocess.run(
                    [shutil.which("systemctl") or "systemctl", "--user", "start", unit],
                    stdout=subprocess.DEVNULL,
                    stderr=subprocess.DEVNULL,
                    timeout=20,
                )
            _wait_for_server()
        if not server_running():
            # No service (or it refused to start): run the server detached.
            log = paths.config_dir() / "server.log"
            launcher = shutil.which("wkb") or str(Path.home() / ".local/bin/wkb")
            if os.path.exists(launcher):
                command = [launcher, "run", "--quiet"]
            else:
                command = [sys.executable, "-m", "wkb.cli", "run", "--quiet"]
            try:
                with open(log, "ab") as out:
                    subprocess.Popen(  # noqa: S603 - headless background daemon
                        command,
                        stdin=subprocess.DEVNULL,
                        stdout=out,
                        stderr=out,
                        start_new_session=True,
                    )
            except OSError as exc:
                print(_red(f"Could not start the server: {exc}"), file=sys.stderr)
                return 1
            _wait_for_server()
    if not server_running():
        print(_red("The server did not come up."), file=sys.stderr)
        _notify("WiFi Keyboard Bridge", "سرور روشن نشد — لاگ را در ترمینال ببینید (wkb status)")
        return 1
    try:
        info = control_request({"cmd": "status"})
    except ControlError:
        info = {}
    where = f"{info.get('host', '')}:{info.get('port', '')}" if info else ""
    print(_green(f"Server is running{f' at {where}' if where else ''}."))
    print(_dim("The Android app finds this laptop by itself on the same Wi-Fi and connects."))
    if getattr(args, "notify", False):
        _notify("WiFi Keyboard Bridge", f"سرور روشن شد ({where}) — اپ گوشی خودکار وصل می‌شود")
    return 0


# --------------------------------------------------------------------------- parser


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(prog="wkb", description=f"{APP_NAME} — Fedora server")
    parser.add_argument("--version", action="version", version=f"{APP_NAME} {__version__}")
    sub = parser.add_subparsers(dest="command")

    p_run = sub.add_parser("run", help="start the server in the foreground")
    p_run.add_argument("--port", type=int, default=None, help="TCP port (default 45790)")
    p_run.add_argument("--host", default=None, help="advertised LAN IP (default: auto)")
    p_run.add_argument("--input-mode", default=None, help=f"one of: {', '.join(INPUT_MODES)}")
    p_run.add_argument("--quiet", action="store_true", help="log only (used by the systemd service)")
    p_run.add_argument("--no-qr", action="store_true", help="do not print the QR code")
    p_run.set_defaults(func=cmd_run)

    p_pair = sub.add_parser("pair", help="show the pairing QR code of the running server")
    p_pair.add_argument("--svg", default=None, help="also write the QR as SVG to this path")
    p_pair.add_argument("--png", default=None, help="also write the QR as PNG to this path")
    p_pair.set_defaults(func=cmd_pair)

    p_show = sub.add_parser("show", help="show the pairing QR, starting the server if needed")
    p_show.set_defaults(func=cmd_show)

    p_status = sub.add_parser("status", help="show server status")
    p_status.set_defaults(func=cmd_status)

    p_devices = sub.add_parser("devices", help="list paired devices")
    p_devices.set_defaults(func=cmd_devices)

    p_forget = sub.add_parser("forget", help="revoke a paired device (or 'all')")
    p_forget.add_argument("id", help="device id, or 'all'")
    p_forget.set_defaults(func=cmd_forget)

    p_doctor = sub.add_parser("doctor", help="check the environment")
    p_doctor.set_defaults(func=cmd_doctor)

    p_version = sub.add_parser("version", help="print version")
    p_version.set_defaults(func=cmd_version)

    p_models = sub.add_parser("models", help="download the voice-to-text speech models")
    p_models.add_argument("--lang", default=None, help="language code (default: fa)")
    p_models.set_defaults(func=cmd_models)

    p_panel = sub.add_parser("panel", help="open the phone panel (live screen, info, files)")
    p_panel.set_defaults(func=cmd_panel)

    p_start = sub.add_parser("start", help="start the server in the background (desktop icon)")
    p_start.add_argument("--notify", action="store_true", help="show a desktop notification when ready")
    p_start.set_defaults(func=cmd_start)
    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    if not getattr(args, "command", None):
        args = parser.parse_args(["run", *(argv or [])])
    return int(args.func(args) or 0)


if __name__ == "__main__":
    sys.exit(main())
