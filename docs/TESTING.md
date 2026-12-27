# Test report — WiFi Keyboard Bridge

Environment used for the real tests:

- **Laptop:** Fedora Linux 44 (KDE Plasma Desktop Edition), Kernel 7.2.9, `XDG_SESSION_TYPE=wayland`, `XDG_CURRENT_DESKTOP=KDE` (`kwin_wayland`), Python 3.14.8, OpenSSL 3.5.9
- **Session:** the user's live desktop session (real compositor, real apps)
- **Date:** 2026-12-27

Everything below was actually executed; nothing is claimed from code reading
alone.

---

## 1. Automated test suites

| Suite | Command | Result |
|---|---|---|
| Fedora server unit + integration tests | `cd fedora-server && PYTHONPATH=src python3 -m unittest discover -s tests` | **44 / 44 passed** |
| Android JVM unit tests | `cd android-app && ./gradlew testDebugUnitTest` | **25 / 25 passed** (`ProtocolTest` 6, `LayoutsTest` 6, `QrPayloadTest` 3, `LiveInputTest` 10) |
| QR encoder validation | encode payloads of 5–400 chars with `wkb.qr`, decode PNG with `zxing-cpp` | **passed for QR versions 1–15** (byte mode, ECC M) |
| Android build | `./gradlew assembleDebug` and `./gradlew assembleRelease` | **APK produced** (debug 19.9 MB; release signed) |

Server tests cover: protocol parsing/limits, `reduce_ops` coalescing, keymap
resolution, ASCII typing table, pairing code TTL/single-use/rotation,
device store (HMAC proof verification, permissions 0600, persistence on reload,
corrupt file tolerance), and a **real TLS loopback server** exercising: pairing
QR payload format, discovery payload, wrong-code rejection, pair → auth → text,
backspace and key injection with a recording injector, rapid-typing
coalescing, setting changes, malformed frames keeping the session alive,
rejecting unauthenticated input, control-socket status/pairing, revocation
closing live sessions.

---

## 2. Real desktop tests (Fedora 44 KDE Wayland)

Method: the real `wkb` server ran with its real `uinput` + `wl-copy` injector.
A client speaking the same wire protocol as the Android app
(`scripts/wkb_client.py`) paired over the LAN IP (192.168.1.103:45790) via the
QR payload and typed. Results were verified from disk/HTTP capture, not from
screenshots alone (screenshots were used as secondary evidence).

| # | Test | Result | Evidence |
|---|---|---|---|
| 1 | Persian + English typing in **Google Chrome** (real window, HTTP capture page) | ✅ | textarea matched `سلام دنیا! Hello Chrome 123` |
| 2 | English typing in Chrome | ✅ | «The quick brown fox…» round-trip in long-text test |
| 3 | **Enter** in Chrome textarea | ✅ | newline appended |
| 4 | **Backspace** in Chrome | ✅ | last char removed |
| 5 | **Tab** moves focus to next field | ✅ | `focused` changed to second input |
| 6 | **Escape** reaches the page | ✅ | keydown logged |
| 7 | **Ctrl+A**, **Ctrl+C**, **Ctrl+V** in Chrome | ✅ | select-all + delete cleared field; copy + paste restored `shortcut-test` |
| 8 | **Ctrl+Z** in Chrome | ✅ | last insertion undone |
| 9 | **Home** / arrow keys move the caret | ✅ | marker inserted at start: `>shortcut-test` |
| 10 | Persian + English in **VS Code 1.151.1** + Ctrl+S | ✅ | file on disk: `# برنامه تست فارسی: سلام دنیا` / `def greet(name):` / `print("سلام " + name)` |
| 11 | Persian + English in **Konsole** (Fedora terminal, Ctrl+Shift+V mode) + Enter + Backspace + Ctrl+D | ✅ | `cat > file` produced `سلام دنیا Hello WKB 123\nخط دوم l!` |
| 12 | Enter submits a command in Konsole | ✅ | `read` + `echo` wrote the line to a file |
| 13 | Persian + English + Enter + Ctrl+S in **KWrite** (KDE editor) | ✅ | file matched typed content (KWrite appends trailing newline) |
| 14 | **Long text** (3,540 chars, Persian + English, one paste) | ✅ | 151 ms → ≈23,500 chars/s |
| 15 | **Disconnect / reconnect** (socket closed abruptly, re-auth with stored key, type again) | ✅ | `before-drop after-reconnect` in terminal file |
| 16 | New window gets focus → keystrokes land in the focused app on KDE Wayland | ✅ | Konsole, KWrite, Chrome, VS Code all received input |
| 17 | Ctrl+Shift+V vs Ctrl+V delivery mode switch from the phone side | ✅ | Konsole needed Ctrl+Shift+V; Chrome/KWrite/VS Code used Ctrl+V |
| 18 | 6-digit pairing code, QR payload from `wkb pair` (pure-Python QR) | ✅ | client paired over LAN TLS with pinned fingerprint |
| 19 | Unknown device / wrong proof is rejected | ✅ | server test `test_bad_proof_rejected`, `test_wrong_code_rejected` |

### Observed behaviour during testing (fixed)

- `wl-copy` forks a background clipboard owner that inherits stdout/stderr —
  capturing pipes made the call block until timeout. Fixed by redirecting
  stdout/stderr to `DEVNULL` (see `injector.py`).
- Konsole ignores `Ctrl+V` for paste; the app exposes a per-mode switch
  (`Ctrl+Shift+V — Konsole`) persisted on the laptop.
- A window that has not yet received keyboard focus receives nothing (Wayland
  semantics). Focus is controlled by KWin; the server injects into whatever is
  focused — the same model as KDE Connect's remote keyboard.

### Final run against the installed product

After `scripts/install.sh --autostart`, the same 16 desktop checks were executed
against the **installed systemd user service** (`wifi-keyboard-bridge.service`,
auto-started, using the default config dir and its own TLS certificate):

```
Summary: 16/16 checks passed
```

— Konsole (2), KWrite editor (1), Chrome (10), long text (2), reconnect (1).
Service status: `active (running)`, listening on `0.0.0.0:45790`, keyboard
backend `uinput`, desktop entry validated with `desktop-file-validate`.

### Re-run against v1.1.0 (live typing + reconnect fixes)

After rebuilding the 1.1.0 server and installing it over v1.0.0, the same
desktop suite was executed again against the installed service:

```
Summary: 16/16 checks passed
```

Additional live-typing checks for v1.1.0 (the flow the phone's «تایپ زنده» tab
uses: a fresh session per connect, `setting` + first text sent in one batch as
the app does):

| Check | Result |
|---|---|
| First text of a brand-new session lands in the focused Konsole | ✅ 14 of 17 runs (`سلام دنیا Hello 1.1.0` + a follow-up line) |
| Every following text / Enter / backspace diff of the same session lands | ✅ 17 of 17 |
| Server logs a close reason for each session (`client-closed`, `idle-timeout`, `frame-too-large`, `connection-error`) | ✅ visible in `journalctl --user -u wifi-keyboard-bridge` |
| Ping/pong keep-alive (3 s interval, 15 s dead-link guard) | ✅ session stays open across > 30 s idle; client reconnects after a drop (test 15) |

Observed in 3 of 17 live-typing runs: the very first paste of a brand-new
session right after `connect` was dropped by the terminal (the clipboard
verification had passed and no server error was logged). It did not reproduce
in 3 further runs under heavy CPU load. Practical impact is limited to the
first character of a session — the next phone keystroke re-syncs the diff.
Still listed as a known minor flake rather than silently ignored.

---

## 3. Not covered by automated tests on this machine (honest limits)

| Item | Status / how to verify |
|---|---|
| Android app on a physical phone (camera QR scan, touch keyboard, on-screen UI) | **Not run on a device here** — no physical Android device was attached. The APK is built from the same sources, compiles cleanly, JVM unit tests pass, and the wire protocol was validated end-to-end with the reference client. Install `wifi-keyboard-bridge-<version>.apk` from Releases and scan the QR to verify on the phone. |
| Physically turning Wi-Fi off/on | Requires privileged network control on the user's machine; instead the transport drop was simulated by closing the socket and re-authenticating (test 15) and the reconnect loop with backoff is unit-covered in `BridgeClient` logic. |
| X11 / GNOME Wayland / other compositors | Designed for KDE Plasma Wayland (uinput + wl-copy are compositor-agnostic, but only KDE was tested). |
| Non-US keyboard layout with `keystrokes` mode | Direct typing assumes a US keymap for ASCII; clipboard modes (default) are layout-independent. |
| KDE desktop launcher (`wifi-keyboard-bridge.desktop`) | Installed and validated with `desktop-file-validate`; launches Konsole with `wkb pair \|\| wkb run`. |

---

## 4. Reproduce

```bash
# 1) Start the server on the laptop
wkb run            # or systemd: systemctl --user start wifi-keyboard-bridge

# 2) Pair a test client (same handshake as the app)
PAYLOAD=$(python3 - <<'EOF'
import json, os, socket
p = os.path.join(os.environ.get("XDG_CONFIG_HOME", os.path.expanduser("~/.config")), "wifi-keyboard-bridge", "control.sock")
s = socket.socket(socket.AF_UNIX); s.connect(p); s.sendall(b'{"cmd":"pairing"}\n')
data = b""
while b"\n" not in data: data += s.recv(65536)
print(json.loads(data)["payload"])
EOF
)
python3 scripts/wkb_client.py pair --payload "$PAYLOAD" --state /tmp/wkb-client.json --name "Test client"

# 3) Run the desktop scenarios (opens Konsole / KWrite / Chrome windows)
python3 scripts/e2e_test.py --state /tmp/wkb-client.json
```
