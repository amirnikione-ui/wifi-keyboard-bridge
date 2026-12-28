#!/usr/bin/env python3
"""Real end-to-end tests on a live Fedora KDE Wayland desktop.

Requires a running wkb server and a paired client state file (see
scripts/wkb_client.py pair). Each scenario opens a real application window,
types through the server (uinput + clipboard) and verifies the result from
disk or from an HTTP capture endpoint.

Usage:
    python3 scripts/e2e_test.py --state /path/to/client.json [--only konsole,editor,chrome] [--workdir DIR]
"""

from __future__ import annotations

import argparse
import http.server
import json
import os
import shutil
import socket
import subprocess
import sys
import tempfile
import threading
import time
import struct
import zlib
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
from wkb_client import BridgeClient, connect_paired  # noqa: E402

RESULTS: list[dict] = []


def record(name: str, ok: bool, detail: str = "") -> None:
    RESULTS.append({"test": name, "ok": ok, "detail": detail})
    mark = "\033[32mPASS\033[0m" if ok else "\033[31mFAIL\033[0m"
    print(f"[{mark}] {name}" + (f" — {detail}" if detail else ""), flush=True)


def wait_for(predicate, timeout: float = 6.0, interval: float = 0.05):
    deadline = time.monotonic() + timeout
    while time.monotonic() < deadline:
        value = predicate()
        if value:
            return value
        time.sleep(interval)
    return predicate()


def set_mode(client: BridgeClient, mode: str) -> None:
    client.set_input_mode(mode)
    time.sleep(0.25)


# --------------------------------------------------------------------------- voice


def test_voice(client: BridgeClient, workdir: Path, pcm_path: Path) -> None:
    out = workdir / "voice_out.txt"
    out.unlink(missing_ok=True)
    proc = subprocess.Popen(
        [
            "konsole", "--nofork", "-p", "tabtitle=WKB Voice Test",
            "-e", "bash", "--norc", "--noprofile", "-c", f"cat > {out}",
        ],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    try:
        time.sleep(4.0)  # let the window map and take keyboard focus
        set_mode(client, "ctrl+shift+v")
        reply = client.send_voice(pcm_path.read_bytes())
        text = reply.get("text", "")
        record("voice: laptop answered with a transcript", bool(text), json.dumps(reply, ensure_ascii=False))
        time.sleep(1.5)
        client.send_key("d", ["ctrl"])  # EOF flushes cat's block buffer
        ok = wait_for(lambda: out.exists() and out.read_text(encoding="utf-8").strip() != "", timeout=6.0)
        got = out.read_text(encoding="utf-8").strip() if out.exists() else "<missing>"
        record("voice: transcript was typed into the focused window", bool(ok and got == text), f"got={got!r}")
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=3)
        except subprocess.TimeoutExpired:
            proc.kill()


# --------------------------------------------------------------------------- konsole


def test_konsole(client: BridgeClient, workdir: Path) -> None:
    out = workdir / "terminal_out.txt"
    out.unlink(missing_ok=True)
    proc = subprocess.Popen(
        [
            "konsole", "--nofork", "-p", "tabtitle=WKB Terminal Test",
            "-e", "bash", "--norc", "--noprofile", "-c", f"cat > {out}",
        ],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    try:
        time.sleep(4.0)  # let the window map and take keyboard focus
        set_mode(client, "ctrl+shift+v")  # Konsole paste shortcut

        # typing, Enter, second line
        client.send_text("سلام دنیا Hello WKB 123")
        time.sleep(0.6)
        client.send_key("enter")
        time.sleep(0.4)
        client.send_text("خط دوم line2")
        time.sleep(0.6)
        # Backspace x 4 ("line2" removed) then retype "!"
        client.send_backspace(4)
        time.sleep(0.5)
        client.send_text("!")
        time.sleep(0.6)
        # finish cat with Ctrl+D
        client.send_key("d", ["ctrl"])
        expected = "سلام دنیا Hello WKB 123\nخط دوم l!"
        ok = wait_for(lambda: out.exists() and out.read_text(encoding="utf-8") == expected, timeout=4.0)
        got = out.read_text(encoding="utf-8") if out.exists() else "<missing>"
        record("terminal: Persian + English typing, Enter, Backspace, Ctrl+D", bool(ok), f"got={got!r}" if not ok else "")

        # Ctrl+C in a running command? use a second short test: type into a shell and echo
        out2 = workdir / "terminal_out2.txt"
        out2.unlink(missing_ok=True)
        try:
            proc.terminate()
        except OSError:
            pass
        proc.wait(timeout=3)

        proc = subprocess.Popen(
            [
                "konsole", "--nofork", "-p", "tabtitle=WKB Terminal Test 2",
                "-e", "bash", "--norc", "--noprofile", "-c",
                f"read -r LINE < /dev/stdin; echo \"$LINE\" > {out2}",
            ],
            stdout=subprocess.DEVNULL,
            stderr=subprocess.DEVNULL,
        )
        time.sleep(4.0)
        client.send_text("echo-through-terminal")
        time.sleep(0.5)
        client.send_key("enter")
        ok2 = wait_for(lambda: out2.exists() and out2.read_text().strip() == "echo-through-terminal", timeout=4.0)
        record("terminal: Enter submits a command", bool(ok2), out2.read_text().strip() if out2.exists() else "<missing>")
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=3)
        except subprocess.TimeoutExpired:
            proc.kill()


# --------------------------------------------------------------------------- kwrite (code editor)


def test_editor(client: BridgeClient, workdir: Path) -> None:
    editor = shutil.which("kwrite") or shutil.which("kate")
    if not editor:
        record("editor: skipped (kwrite/kate not found)", True, "skipped")
        return
    target = workdir / "editor_out.txt"
    target.write_text("", encoding="utf-8")
    proc = subprocess.Popen([editor, str(target)], stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    try:
        time.sleep(5.0)
        set_mode(client, "ctrl+v")
        client.send_text("// کد نمونه: Hello World\n")
        time.sleep(0.6)
        client.send_text("const answer = 42;")
        time.sleep(0.6)
        client.send_key("enter")
        time.sleep(0.3)
        client.send_text("سلام از اندروید")
        time.sleep(0.6)
        client.send_key("s", ["ctrl"])
        expected = "// کد نمونه: Hello World\nconst answer = 42;\nسلام از اندروید"
        ok = wait_for(lambda: target.read_text(encoding="utf-8").rstrip("\n") == expected, timeout=5.0)
        got = target.read_text(encoding="utf-8")
        record("editor: Persian + English + Enter + Ctrl+S", bool(ok), "" if ok else f"got={got!r}")
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=3)
        except subprocess.TimeoutExpired:
            proc.kill()


# --------------------------------------------------------------------------- chrome


def _tiny_png() -> bytes:
    """A valid 4x4 PNG, built by hand so the test has no image dependency."""
    def chunk(tag: bytes, data: bytes) -> bytes:
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    raw = b"".join(b"\x00" + b"\xff\x00\x00" * 4 for _ in range(4))
    return (
        b"\x89PNG\r\n\x1a\n"
        + chunk(b"IHDR", struct.pack(">IIBBBBB", 4, 4, 8, 2, 0, 0, 0))
        + chunk(b"IDAT", zlib.compress(raw))
        + chunk(b"IEND", b"")
    )


def _tiny_jpeg() -> bytes | None:
    """A valid 8x8 JPEG; skipped when Pillow is not installed."""
    try:
        import io

        from PIL import Image
    except Exception:
        return None
    out = io.BytesIO()
    Image.new("RGB", (8, 8), (200, 30, 30)).save(out, format="JPEG")
    return out.getvalue()


PAGE = """<!doctype html>
<html lang="fa" dir="rtl"><head><meta charset="utf-8"><title>WKB Test Page</title>
<style>body{font-family:sans-serif;margin:40px;background:#fff}
textarea{width:100%;height:220px;font-size:22px;padding:10px}
input{width:100%;font-size:22px;padding:8px;margin-top:12px}</style></head>
<body><h2>WiFi Keyboard Bridge — Test Page</h2>
<textarea id="t1" autofocus></textarea>
<input id="t2" placeholder="second field (Tab target)">
<script>
const state = {keys: [], focused: null, pasted: []};
function sync() { fetch('/update', {method: 'POST', headers: {'Content-Type': 'application/json'},
  body: JSON.stringify({t1: t1.value, t2: t2.value, keys: state.keys.slice(-50), focused: state.focused,
    pasted: state.pasted})}); }
document.addEventListener('paste', e => {
  const files = e.clipboardData ? Array.from(e.clipboardData.files || []) : [];
  state.pasted = files.map(f => ({name: f.name, size: f.size, type: f.type}));
  sync();
});
t1.addEventListener('input', sync);
t2.addEventListener('input', sync);
document.addEventListener('keydown', e => { state.keys.push(e.key); sync(); });
document.addEventListener('focusin', e => { state.focused = e.target.id || e.target.tagName; sync(); });
sync();
</script></body></html>"""


class CaptureServer:
    def __init__(self, port: int) -> None:
        self.port = port
        self.state: dict = {"t1": "", "t2": "", "keys": [], "focused": None, "pasted": []}
        outer = self

        class Handler(http.server.BaseHTTPRequestHandler):
            def do_GET(self):
                body = PAGE.encode("utf-8")
                self.send_response(200)
                self.send_header("Content-Type", "text/html; charset=utf-8")
                self.send_header("Content-Length", str(len(body)))
                self.end_headers()
                self.wfile.write(body)

            def do_POST(self):
                length = int(self.headers.get("Content-Length", "0"))
                try:
                    outer.state = json.loads(self.rfile.read(length).decode("utf-8"))
                except ValueError:
                    pass
                self.send_response(204)
                self.end_headers()

            def log_message(self, *args):
                pass

        self.httpd = http.server.ThreadingHTTPServer(("127.0.0.1", port), Handler)
        self.thread = threading.Thread(target=self.httpd.serve_forever, daemon=True)

    def start(self):
        self.thread.start()

    def stop(self):
        self.httpd.shutdown()
        self.httpd.server_close()


def _free_port() -> int:
    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    port = s.getsockname()[1]
    s.close()
    return port


def test_chrome(client: BridgeClient, workdir: Path) -> None:
    chrome = shutil.which("google-chrome") or shutil.which("chromium") or shutil.which("chromium-browser")
    if not chrome:
        record("chrome: skipped (no chrome/chromium found)", True, "skipped")
        return
    port = _free_port()
    server = CaptureServer(port)
    server.start()
    profile = Path(tempfile.mkdtemp(prefix="wkb-chrome-"))
    proc = subprocess.Popen(
        [
            chrome,
            f"--app=http://127.0.0.1:{port}/",
            f"--user-data-dir={profile}",
            "--no-first-run",
            "--no-default-browser-check",
            "--window-size=1100,760",
            "--window-position=120,60",
        ],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    try:
        # wait until the page has loaded and reported its initial state
        deadline = time.monotonic() + 20
        while time.monotonic() < deadline:
            if server.state.get("focused") == "t1":
                break
            time.sleep(0.2)
        time.sleep(1.5)  # let the window get keyboard focus
        set_mode(client, "ctrl+v")

        client.send_text("سلام دنیا! Hello Chrome 123")
        ok = wait_for(lambda: server.state.get("t1") == "سلام دنیا! Hello Chrome 123", timeout=4)
        record("chrome: Persian + English typing", bool(ok), "" if ok else f"t1={server.state.get('t1')!r}")

        # Enter inserts a newline inside the textarea
        client.send_key("enter")
        ok = wait_for(lambda: server.state.get("t1") == "سلام دنیا! Hello Chrome 123\n", timeout=3)
        record("chrome: Enter", bool(ok))

        # Backspace removes one character
        client.send_backspace(1)
        ok = wait_for(lambda: server.state.get("t1") == "سلام دنیا! Hello Chrome 123", timeout=3)
        record("chrome: Backspace", bool(ok))

        # Tab moves focus to the second input
        client.send_key("tab")
        ok = wait_for(lambda: server.state.get("focused") == "t2", timeout=3)
        record("chrome: Tab moves focus to next field", bool(ok), f"focused={server.state.get('focused')}")

        # Escape is seen by the page
        client.send_key("esc")
        ok = wait_for(lambda: "Escape" in server.state.get("keys", []), timeout=3)
        record("chrome: Escape keydown received", bool(ok))

        # Type in second field, then keyboard shortcuts: Ctrl+A, Ctrl+C, Backspace, Ctrl+V
        client.send_text("shortcut-test")
        ok = wait_for(lambda: server.state.get("t2") == "shortcut-test", timeout=3)
        record("chrome: typing in second field (after Tab)", bool(ok), f"t2={server.state.get('t2')!r}")

        client.send_key("a", ["ctrl"])
        time.sleep(0.35)
        client.send_key("c", ["ctrl"])
        time.sleep(0.35)
        client.send_backspace(1)
        ok = wait_for(lambda: server.state.get("t2") == "", timeout=3)
        record("chrome: Ctrl+A + Backspace clears the field", bool(ok), f"t2={server.state.get('t2')!r}")

        time.sleep(0.3)
        client.send_key("v", ["ctrl"])
        ok = wait_for(lambda: server.state.get("t2") == "shortcut-test", timeout=3)
        record("chrome: Ctrl+C then Ctrl+V restores the text", bool(ok), f"t2={server.state.get('t2')!r}")

        # Ctrl+Z undo
        client.send_text("ZZZ")
        ok = wait_for(lambda: server.state.get("t2", "").endswith("ZZZ"), timeout=3)
        time.sleep(0.4)
        client.send_key("z", ["ctrl"])
        ok = wait_for(lambda: server.state.get("t2") == "shortcut-test", timeout=3)
        record("chrome: Ctrl+Z undoes the last insertion", bool(ok), f"t2={server.state.get('t2')!r}")

        # arrow keys + Home/End: move caret to start and insert a marker
        client.send_key("home")
        time.sleep(0.25)
        client.send_text(">")
        ok = wait_for(lambda: server.state.get("t2") == ">shortcut-test", timeout=3)
        record("chrome: arrow/Home key moves the caret", bool(ok), f"t2={server.state.get('t2')!r}")

        # photo/file attachment: the server puts it on the clipboard, the paste adds it to the page
        png = _tiny_png()
        client.send_file("photo.png", "image/png", png)
        ok = wait_for(
            lambda: any(
                f.get("size") == len(png) and str(f.get("type", "")).startswith("image/")
                for f in (server.state.get("pasted") or [])
            ),
            timeout=6,
        )
        record("chrome: photo pasted as an image attachment", bool(ok), f"pasted={server.state.get('pasted')!r}")

        # a JPEG (camera/phone screenshot) must reach the page as a PNG image
        jpeg = _tiny_jpeg()
        if jpeg is None:
            record("chrome: JPEG photo pasted as PNG (skipped, no Pillow)", True, "skipped")
        else:
            server.state["pasted"] = []
            client.send_file("shot.jpg", "image/jpeg", jpeg)
            ok = wait_for(
                lambda: any(
                    str(f.get("type", "")) == "image/png" for f in (server.state.get("pasted") or [])
                ),
                timeout=6,
            )
            record("chrome: JPEG photo pasted as PNG", bool(ok), f"pasted={server.state.get('pasted')!r}")
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=5)
        except subprocess.TimeoutExpired:
            proc.kill()
        server.stop()
        shutil.rmtree(profile, ignore_errors=True)


# --------------------------------------------------------------------------- long text


def test_long_text(client: BridgeClient) -> None:
    """Sends a 4000-character two-language text into a background capture via Chrome."""
    chrome = shutil.which("google-chrome") or shutil.which("chromium") or shutil.which("chromium-browser")
    if not chrome:
        record("long text: skipped (no chrome)", True, "skipped")
        return
    port = _free_port()
    server = CaptureServer(port)
    server.start()
    profile = Path(tempfile.mkdtemp(prefix="wkb-chrome-long-"))
    proc = subprocess.Popen(
        [
            chrome,
            f"--app=http://127.0.0.1:{port}/",
            f"--user-data-dir={profile}",
            "--no-first-run",
            "--no-default-browser-check",
            "--window-size=1100,760",
            "--window-position=120,60",
        ],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    try:
        deadline = time.monotonic() + 20
        while time.monotonic() < deadline and server.state.get("focused") != "t1":
            time.sleep(0.2)
        time.sleep(1.5)
        client.set_input_mode("auto")
        time.sleep(0.25)
        line_fa = "این یک متن طولانی فارسی برای آزمایش ارسال متن است. ۱۲۳۴۵۶۷۸۹۰ "
        line_en = "The quick brown fox jumps over the lazy dog 0123456789. "
        text = (line_fa * 30 + "\n") + (line_en * 30)
        start = time.monotonic()
        client.send_text(text.strip())
        ok = wait_for(lambda: server.state.get("t1", "").strip() == text.strip(), timeout=8)
        elapsed = time.monotonic() - start
        record(
            "long text: 2-language block (≈3.6k chars) in one paste",
            bool(ok),
            f"{len(text.strip())} chars in {elapsed*1000:.0f} ms",
        )
        if ok:
            record(
                "long text: throughput",
                True,
                f"{len(text)/(elapsed):.0f} chars/s (one clipboard paste)",
            )
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=5)
        except subprocess.TimeoutExpired:
            proc.kill()
        server.stop()
        shutil.rmtree(profile, ignore_errors=True)


# --------------------------------------------------------------------------- reconnect


def test_reconnect(state_path: str, workdir: Path) -> None:
    """Simulates a Wi-Fi drop: closes the socket, re-authenticates and types again."""
    out = workdir / "reconnect_out.txt"
    out.unlink(missing_ok=True)
    proc = subprocess.Popen(
        [
            "konsole", "--nofork", "-p", "tabtitle=WKB Reconnect Test",
            "-e", "bash", "--norc", "--noprofile", "-c", f"cat > {out}",
        ],
        stdout=subprocess.DEVNULL,
        stderr=subprocess.DEVNULL,
    )
    try:
        time.sleep(4.0)
        client = connect_paired(state_path)
        client.set_input_mode("ctrl+shift+v")
        time.sleep(0.25)
        client.send_text("before-drop ")
        time.sleep(0.6)
        client.close()  # abrupt disconnect (like losing Wi-Fi)
        time.sleep(0.6)
        client = connect_paired(state_path)  # re-authenticates with the stored key
        client.set_input_mode("ctrl+shift+v")
        time.sleep(0.25)
        client.send_text("after-reconnect")
        time.sleep(0.6)
        client.send_key("d", ["ctrl"])
        expected = "before-drop after-reconnect"
        ok = wait_for(lambda: out.exists() and out.read_text() == expected, timeout=4)
        record("reconnect: authenticate again after a dropped connection", bool(ok), out.read_text() if out.exists() and not ok else "")
        client.close()
    finally:
        proc.terminate()
        try:
            proc.wait(timeout=3)
        except subprocess.TimeoutExpired:
            proc.kill()


# --------------------------------------------------------------------------- main


def main() -> int:
    parser = argparse.ArgumentParser()
    parser.add_argument("--state", required=True)
    parser.add_argument("--workdir", default=None)
    parser.add_argument("--only", default="")
    parser.add_argument("--voice-pcm", default="", help="16 kHz mono s16le PCM used by the voice test")
    args = parser.parse_args()
    workdir = Path(args.workdir or tempfile.mkdtemp(prefix="wkb-e2e-"))
    workdir.mkdir(parents=True, exist_ok=True)
    only = set(filter(None, args.only.split(",")))

    def want(name: str) -> bool:
        return not only or name in only

    if want("voice") and args.voice_pcm:
        test_voice(connect_paired(args.state), workdir, Path(args.voice_pcm))
        time.sleep(0.5)
    if want("konsole"):
        test_konsole(connect_paired(args.state), workdir)
        time.sleep(0.5)
    if want("editor"):
        test_editor(connect_paired(args.state), workdir)
        time.sleep(0.5)
    if want("chrome"):
        test_chrome(connect_paired(args.state), workdir)
        time.sleep(0.5)
    if want("long"):
        test_long_text(connect_paired(args.state))
        time.sleep(0.5)
    if want("reconnect"):
        test_reconnect(args.state, workdir)

    print()
    passed = sum(1 for r in RESULTS if r["ok"])
    print(f"Summary: {passed}/{len(RESULTS)} checks passed")
    (workdir / "results.json").write_text(json.dumps(RESULTS, indent=2, ensure_ascii=False), encoding="utf-8")
    return 0 if passed == len(RESULTS) else 1


if __name__ == "__main__":
    sys.exit(main())
