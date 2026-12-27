"""Text and key injection into the focused Wayland application.

Two primitives are combined:

* A virtual keyboard created through ``/dev/uinput`` (no root needed when the
  user is in the ``input`` group; this is the same mechanism ydotool uses).
  It delivers real evdev key events, so it works on KDE Plasma Wayland, X11
  and XWayland alike, regardless of the focused window.
* ``wl-copy`` from wl-clipboard, used to place arbitrary Unicode text (Persian,
  emoji, ...) on the clipboard before sending the paste shortcut. This is the
  only reliable way to type non-ASCII text on Wayland.

``ydotool`` is used as an optional fallback when uinput is not writable but the
ydotool daemon is available.
"""

from __future__ import annotations

import fcntl
import glob
import os
import shutil
import struct
import subprocess
import threading
import time
from pathlib import Path
from urllib.parse import quote

from . import keymap
from .config import Config

UI_SET_EVBIT = 0x40045564
UI_SET_KEYBIT = 0x40045565
UI_SET_RELBIT = 0x40045566
UI_DEV_CREATE = 0x5501
UI_DEV_DESTROY = 0x5502
EV_SYN = 0
EV_KEY = 1
EV_REL = 2
SYN_REPORT = 0
REL_X = 0
REL_Y = 1
REL_HWHEEL = 6
REL_WHEEL = 8
BTN_LEFT = 0x110
BTN_RIGHT = 0x111
BTN_MIDDLE = 0x112
MOUSE_BUTTON_CODES = {"left": BTN_LEFT, "right": BTN_RIGHT, "middle": BTN_MIDDLE}
POST_PASTE_DELAY_S = 0.05


class InjectorError(RuntimeError):
    pass


class InjectorUnavailable(InjectorError):
    pass


class UinputKeyboard:
    """A virtual keyboard device backed by /dev/uinput."""

    def __init__(self, name: str = "WiFi Keyboard Bridge", key_delay_ms: int = 8) -> None:
        self.name = name
        self.delay = max(1, key_delay_ms) / 1000.0
        self._fd: int | None = None
        self._lock = threading.RLock()

    @property
    def backend_name(self) -> str:
        return "uinput"

    def open(self) -> None:
        if self._fd is not None:
            return
        try:
            fd = os.open("/dev/uinput", os.O_WRONLY)
        except OSError as exc:
            raise InjectorUnavailable(
                "cannot open /dev/uinput (%s). Add the udev rule and join the 'input' group "
                "(scripts/install.sh does this), then log in again." % exc.strerror
            ) from exc
        try:
            fcntl.ioctl(fd, UI_SET_EVBIT, EV_KEY)
            for code in range(0, 256):
                fcntl.ioctl(fd, UI_SET_KEYBIT, code)
            dev = struct.pack(
                "80sHHHHi" + "i" * 256,
                self.name.encode("utf-8")[:80],
                0x03,  # BUS_USB
                0x1209,  # vendor
                0x0001,  # product
                1,  # version
                0,  # ff_effects_max
                *([0] * 256),
            )
            os.write(fd, dev)
            fcntl.ioctl(fd, UI_DEV_CREATE)
        except OSError as exc:
            os.close(fd)
            raise InjectorUnavailable(f"cannot create virtual keyboard: {exc}") from exc
        self._fd = fd
        time.sleep(0.25)  # let the compositor pick up the new device

    def _emit(self, ev_type: int, code: int, value: int) -> None:
        if self._fd is None:
            raise InjectorError("virtual keyboard is not open")
        try:
            os.write(self._fd, struct.pack("llHHi", 0, 0, ev_type, code, value))
        except OSError as exc:
            raise InjectorError(f"failed to write key event: {exc}") from exc

    def _sync(self) -> None:
        self._emit(EV_SYN, SYN_REPORT, 0)

    def tap(self, code: int, mods: tuple[int, ...] = ()) -> None:
        with self._lock:
            self.open()
            for mod in mods:
                self._emit(EV_KEY, mod, 1)
            if mods:
                self._sync()
                time.sleep(self.delay)
            self._emit(EV_KEY, code, 1)
            self._sync()
            time.sleep(self.delay)
            self._emit(EV_KEY, code, 0)
            self._sync()
            for mod in reversed(mods):
                self._emit(EV_KEY, mod, 0)
            if mods:
                self._sync()
            time.sleep(self.delay)

    def close(self) -> None:
        with self._lock:
            if self._fd is None:
                return
            try:
                fcntl.ioctl(self._fd, UI_DEV_DESTROY)
            except OSError:
                pass
            try:
                os.close(self._fd)
            except OSError:
                pass
            self._fd = None


class UinputMouse:
    """A virtual relative pointer (touchpad) device backed by /dev/uinput."""

    def __init__(self, name: str = "WiFi Keyboard Bridge Pointer") -> None:
        self.name = name
        self._fd: int | None = None
        self._lock = threading.RLock()

    def open(self) -> None:
        if self._fd is not None:
            return
        try:
            fd = os.open("/dev/uinput", os.O_WRONLY)
        except OSError as exc:
            raise InjectorUnavailable(f"cannot open /dev/uinput ({exc.strerror})") from exc
        try:
            fcntl.ioctl(fd, UI_SET_EVBIT, EV_KEY)
            fcntl.ioctl(fd, UI_SET_EVBIT, EV_REL)
            for code in MOUSE_BUTTON_CODES.values():
                fcntl.ioctl(fd, UI_SET_KEYBIT, code)
            for code in (REL_X, REL_Y, REL_WHEEL, REL_HWHEEL):
                fcntl.ioctl(fd, UI_SET_RELBIT, code)
            dev = struct.pack(
                "80sHHHHi" + "i" * 256,
                self.name.encode("utf-8")[:80],
                0x03,  # BUS_USB
                0x1209,
                0x0002,
                1,
                0,
                *([0] * 256),
            )
            os.write(fd, dev)
            fcntl.ioctl(fd, UI_DEV_CREATE)
        except OSError as exc:
            os.close(fd)
            raise InjectorUnavailable(f"cannot create virtual pointer: {exc}") from exc
        self._fd = fd
        time.sleep(0.2)

    def _emit(self, ev_type: int, code: int, value: int) -> None:
        if self._fd is None:
            raise InjectorError("virtual pointer is not open")
        try:
            os.write(self._fd, struct.pack("llHHi", 0, 0, ev_type, code, value))
        except OSError as exc:
            raise InjectorError(f"failed to write pointer event: {exc}") from exc

    def _sync(self) -> None:
        self._emit(EV_SYN, SYN_REPORT, 0)

    def move(self, dx: int, dy: int) -> None:
        with self._lock:
            self.open()
            if dx:
                self._emit(EV_REL, REL_X, int(dx))
            if dy:
                self._emit(EV_REL, REL_Y, int(dy))
            self._sync()

    def scroll(self, dy: int = 0, dx: int = 0) -> None:
        with self._lock:
            self.open()
            if dy:
                self._emit(EV_REL, REL_WHEEL, int(dy))
            if dx:
                self._emit(EV_REL, REL_HWHEEL, int(dx))
            self._sync()

    def button(self, name: str, down: bool) -> None:
        with self._lock:
            self.open()
            self._emit(EV_KEY, MOUSE_BUTTON_CODES.get(name, BTN_LEFT), 1 if down else 0)
            self._sync()

    def click(self, name: str) -> None:
        with self._lock:
            self.open()
            code = MOUSE_BUTTON_CODES.get(name, BTN_LEFT)
            self._emit(EV_KEY, code, 1)
            self._sync()
            time.sleep(0.03)
            self._emit(EV_KEY, code, 0)
            self._sync()

    def close(self) -> None:
        with self._lock:
            if self._fd is None:
                return
            try:
                fcntl.ioctl(self._fd, UI_DEV_DESTROY)
            except OSError:
                pass
            try:
                os.close(self._fd)
            except OSError:
                pass
            self._fd = None


class YdotoolKeyboard:
    """Fallback that shells out to ydotool (needs the ydotoold daemon)."""

    def __init__(self, key_delay_ms: int = 8) -> None:
        self.binary = shutil.which("ydotool")
        if not self.binary:
            raise InjectorUnavailable("ydotool is not installed")
        self.delay_ms = max(1, key_delay_ms)

    @property
    def backend_name(self) -> str:
        return "ydotool"

    def open(self) -> None:
        return None

    def tap(self, code: int, mods: tuple[int, ...] = ()) -> None:
        args = [f"{m}:1" for m in mods] + [f"{code}:1", f"{code}:0"] + [f"{m}:0" for m in reversed(mods)]
        proc = subprocess.run(
            [self.binary, "key", "--key-delay", str(self.delay_ms), *args],
            capture_output=True,
            text=True,
            timeout=5,
        )
        if proc.returncode != 0:
            raise InjectorError(f"ydotool failed: {proc.stderr.strip()[:200]}")

    def close(self) -> None:
        return None


class Clipboard:
    """Wayland clipboard access through wl-copy."""

    def __init__(self) -> None:
        self._wl_copy = shutil.which("wl-copy")
        self._wl_paste = shutil.which("wl-paste")

    @staticmethod
    def _environment() -> dict[str, str] | None:
        env = os.environ.copy()
        if not env.get("XDG_RUNTIME_DIR"):
            env["XDG_RUNTIME_DIR"] = f"/run/user/{os.getuid()}"
        if not env.get("WAYLAND_DISPLAY"):
            candidates = [
                c
                for c in sorted(glob.glob(os.path.join(env["XDG_RUNTIME_DIR"], "wayland-*")))
                if not c.endswith(".lock")
            ]
            if candidates:
                env["WAYLAND_DISPLAY"] = os.path.basename(candidates[0])
        if not env.get("WAYLAND_DISPLAY"):
            return None
        return env

    def available(self) -> bool:
        return bool(self._wl_copy) and self._environment() is not None

    def set_text(self, text: str) -> None:
        self.set_data(text.encode("utf-8"), "text/plain;charset=utf-8")

    def set_data(self, data: bytes, mime: str) -> None:
        """Put arbitrary bytes on the clipboard and wait until it serves them."""
        if not self._wl_copy:
            raise InjectorUnavailable("wl-copy not found (sudo dnf install wl-clipboard)")
        env = self._environment()
        if env is None:
            raise InjectorUnavailable("no Wayland session found for the clipboard")
        try:
            # wl-copy forks a background process that keeps owning the clipboard;
            # it inherits stdout/stderr, so they must not be pipes or the call
            # would block until the selection is replaced.
            proc = subprocess.run(
                [self._wl_copy, "--type", mime],
                input=data,
                stdout=subprocess.DEVNULL,
                stderr=subprocess.DEVNULL,
                timeout=5,
                env=env,
            )
        except (OSError, subprocess.SubprocessError) as exc:
            raise InjectorError(f"wl-copy failed: {exc}") from exc
        if proc.returncode != 0:
            raise InjectorError(f"wl-copy failed with exit code {proc.returncode}")
        # wl-copy forks a background process that claims the selection a little
        # later; wait until the clipboard really serves the new data, otherwise
        # an immediate paste shortcut would paste the previous clipboard.
        self._wait_until_clipboard_serves(data, env, mime)

    def _wait_until_clipboard_serves(
        self, data: bytes, env: dict[str, str], mime: str | None = None, timeout: float = 2.0
    ) -> None:
        if not self._wl_paste:
            time.sleep(0.08)
            return
        deadline = time.monotonic() + timeout
        command = [self._wl_paste, "--no-newline"]
        if mime:
            command += ["--type", mime]
        while time.monotonic() < deadline:
            try:
                proc = subprocess.run(
                    command,
                    stdout=subprocess.PIPE,
                    stderr=subprocess.DEVNULL,
                    timeout=1,
                    env=env,
                )
                if proc.returncode == 0 and proc.stdout == data:
                    return
            except (OSError, subprocess.SubprocessError):
                pass
            time.sleep(0.012)
        # last resort: give the selection owner a moment
        time.sleep(0.08)


def _to_png(data: bytes, mime: str) -> tuple[bytes, str]:
    """Re-encodes any picture as PNG; falls back to the original bytes."""
    if mime == "image/png":
        return data, mime
    try:
        import io

        from PIL import Image

        with Image.open(io.BytesIO(data)) as image:
            out = io.BytesIO()
            image.convert("RGBA").save(out, format="PNG")
            return out.getvalue(), "image/png"
    except Exception:
        pass
    for tool in ("magick", "convert"):
        binary = shutil.which(tool)
        if not binary:
            continue
        try:
            proc = subprocess.run(
                [binary, "-", "PNG:-"], input=data, stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, timeout=10
            )
            if proc.returncode == 0 and proc.stdout[:8] == b"\x89PNG\r\n\x1a\n":
                return proc.stdout, "image/png"
        except (OSError, subprocess.SubprocessError):
            pass
    return data, mime


class Injector:
    """High level input injector: turns protocol operations into real input."""

    def __init__(
        self,
        config: Config,
        keyboard: UinputKeyboard | YdotoolKeyboard | None = None,
        clipboard: Clipboard | None = None,
        require_keyboard: bool = True,
    ) -> None:
        self.config = config
        self._lock = threading.RLock()
        self.input_mode = config.normalized_input_mode()
        self.keyboard = keyboard if keyboard is not None else self._make_keyboard(require_keyboard)
        self.clipboard = clipboard if clipboard is not None else Clipboard()
        self.mouse = UinputMouse()

    def _make_keyboard(self, require: bool):
        keyboard = UinputKeyboard(key_delay_ms=int(self.config.key_delay_ms))
        try:
            keyboard.open()
            return keyboard
        except InjectorUnavailable as uinput_error:
            try:
                fallback = YdotoolKeyboard(key_delay_ms=int(self.config.key_delay_ms))
                fallback.open()
                return fallback
            except InjectorUnavailable:
                if require:
                    raise uinput_error
                return keyboard  # lazily opened on first use

    @property
    def backend_name(self) -> str:
        return getattr(self.keyboard, "backend_name", "unknown")

    def set_input_mode(self, mode: str) -> None:
        mode = (mode or "auto").lower()
        if mode not in ("auto", "ctrl+v", "ctrl+shift+v", "keystrokes"):
            raise InjectorError(f"unsupported input mode: {mode}")
        with self._lock:
            self.input_mode = mode

    def _paste(self, text: str, shortcut: str) -> None:
        self.clipboard.set_text(text)
        time.sleep(max(0, int(self.config.paste_delay_ms)) / 1000.0)
        if shortcut == "ctrl+shift+v":
            self.keyboard.tap(keymap.KEY_V, (keymap.KEY_LEFTCTRL, keymap.KEY_LEFTSHIFT))
        else:
            self.keyboard.tap(keymap.KEY_V, (keymap.KEY_LEFTCTRL,))
        time.sleep(POST_PASTE_DELAY_S)

    def send_text(self, text: str) -> None:
        if not text:
            return
        with self._lock:
            mode = self.input_mode
            if mode == "keystrokes":
                strokes = keymap.ascii_keystrokes(text)
                if strokes is not None:
                    for code, shift in strokes:
                        self.keyboard.tap(code, (keymap.KEY_LEFTSHIFT,) if shift else ())
                    return
                # Non-ASCII text falls back to clipboard paste.
                self._paste(text, "ctrl+v")
                return
            self._paste(text, "ctrl+shift+v" if mode == "ctrl+shift+v" else "ctrl+v")

    def send_backspace(self, count: int) -> None:
        with self._lock:
            for _ in range(max(0, int(count))):
                self.keyboard.tap(keymap.KEY_BACKSPACE)

    def send_key(self, code: int, mods: tuple[int, ...] = ()) -> None:
        with self._lock:
            self.keyboard.tap(code, tuple(mods))

    def send_move(self, dx: int, dy: int) -> None:
        with self._lock:
            self.mouse.move(dx, dy)

    def send_scroll(self, dy: int, dx: int = 0) -> None:
        with self._lock:
            self.mouse.scroll(dy, dx)

    def send_click(self, button: str = "left") -> None:
        with self._lock:
            self.mouse.click(button)

    def send_button(self, button: str, down: bool) -> None:
        with self._lock:
            self.mouse.button(button, down)

    def send_file(self, path: str, mime: str) -> None:
        """Put a file the phone sent on the clipboard and paste it into the focused app.

        Images go on as PNG data — Chromium (and with it every web chat) only
        reads image/png from the clipboard — anything else as a file URI list
        (file managers, Telegram, editors).
        """
        with self._lock:
            data = Path(path).read_bytes()
            if mime.startswith("image/"):
                png, png_mime = _to_png(data, mime)
                self.clipboard.set_data(png, png_mime)
            else:
                self.clipboard.set_data(("file://" + quote(path) + "\r\n").encode("utf-8"), "text/uri-list")
            time.sleep(max(0, int(self.config.paste_delay_ms)) / 1000.0)
            if self.input_mode == "ctrl+shift+v":
                self.keyboard.tap(keymap.KEY_V, (keymap.KEY_LEFTCTRL, keymap.KEY_LEFTSHIFT))
            else:
                self.keyboard.tap(keymap.KEY_V, (keymap.KEY_LEFTCTRL,))
            time.sleep(POST_PASTE_DELAY_S)

    def execute(self, op: tuple) -> None:
        kind = op[0]
        if kind == "text":
            self.send_text(op[1])
        elif kind == "back":
            self.send_backspace(op[1])
        elif kind == "key":
            self.send_key(op[1], op[2])
        elif kind == "move":
            self.send_move(op[1], op[2])
        elif kind == "scroll":
            self.send_scroll(op[1], op[2])
        elif kind == "click":
            self.send_click(op[1])
        elif kind == "button":
            self.send_button(op[1], op[2])
        elif kind == "file":
            self.send_file(op[1], op[2])
        elif kind == "setting":
            self.set_input_mode(op[2])

    def close(self) -> None:
        for device in (self.keyboard, self.mouse):
            try:
                device.close()
            except Exception:
                pass
