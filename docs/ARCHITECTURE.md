# Architecture — WiFi Keyboard Bridge

## High-level overview

```
┌──────────────────────────── Android phone ────────────────────────────┐
│  Jetpack Compose UI                                                    │
│   • ConnectScreen  • ScannerScreen (CameraX + ZXing)  • KeyboardScreen │
│   • LongTextSheet  • SettingsSheet                                     │
│                     │                                                  │
│             BridgeClient (StateFlow)                                   │
│   • TLS socket with certificate pinning (PinnedTls)                    │
│   • pair / challenge-response auth (HMAC-SHA256)                      │
│   • reconnect loop + 4 s ping / 12 s dead-link detection               │
│   • NDJSON protocol (Protocol.kt)                                      │
│   • DiscoveryManager (UDP broadcast listener)  • DeviceStore (prefs)   │
└───────────────────────────┬───────────────────────────────────────────┘
                            │  Wi-Fi LAN, TLS 1.2/1.3, newline-delimited JSON
                            │  TCP 45790 (control)   UDP 45789 (beacon, broadcast)
┌───────────────────────────▼───────────────────────────────────────────┐
│                       Fedora server (wkb, Python 3)                    │
│  BridgeServer (asyncio)                                               │
│   • TLS listener (self-signed cert, SHA-256 pin shown in QR)           │
│   • PairingCode (6 digits, 10 min TTL, single use, rate-limited)       │
│   • DeviceStore (0600 JSON: per-device 32-byte keys)                  │
│   • control socket (unix, 0600): wkb pair/status/forget from CLI       │
│   • UDP broadcast beacon every 2 s                                     │
│            │ coalescing worker thread (8 ms batch → reduce_ops)        │
│            ▼                                                           │
│  Injector                                                              │
│   • UinputKeyboard (/dev/uinput virtual keyboard; fallback: ydotool)   │
│   • Clipboard (wl-copy + paste shortcut: Ctrl+V or Ctrl+Shift+V)       │
│   • optional direct ASCII typing (US keymap)                          │
└────────────────────────────────────────────────────────────────────────┘
```

## Why these building blocks?

### Input injection on KDE Plasma Wayland

Wayland deliberately prevents one application from injecting input into another
(X11 `XTest`/`xdotool` is gone for native Wayland clients, and `wtype` relies on
the `virtual-keyboard-unstable-v1` protocol which KWin does not expose to
normal clients). The mechanisms that *do* work on KDE Plasma 6 Wayland:

| Mechanism | Works on KDE Wayland | Root needed | Handles Unicode | Chosen |
|---|---|---|---|---|
| `xdotool` / XTest | only XWayland | no | partly | ✗ |
| `wtype` (virtual-keyboard protocol) | ✗ KWin does not implement it for clients | no | yes | ✗ |
| `xclip` | no (XWayland clipboard not shared for paste shortcuts) | no | yes | ✗ |
| **`/dev/uinput` virtual keyboard** | ✅ compositor reads it like a real keyboard | no (group `input` + udev rule) | ASCII via keymap only | ✅ keys |
| **`wl-copy` + paste shortcut** | ✅ (clipboard is a Wayland protocol) | no | ✅ any UTF-8 | ✅ text |
| `ydotool` | ✅ (uses its own uinput daemon) | daemon setup | ASCII only | fallback |

So the server combines both: **special keys and shortcuts are delivered as real
evdev key events through a virtual keyboard created via `/dev/uinput`**, while
**text is placed on the Wayland clipboard with `wl-copy` and pasted with the
configured shortcut**. That gives:

- correct Persian/Arabic shaping, emoji and any Unicode in every toolkit
  (Chromium, Electron, Qt/KTextEditor, Konsole);
- a single clipboard round-trip for a burst of rapid keystrokes (the queue
  coalesces adjacent text/backspace operations within an 8 ms window), so
  typing stays fast: a burst of keys becomes one paste, and a 3.5k-char block is
  pasted in one go;
- zero root requirement at runtime: the installer adds one udev rule and the
  user to the `input` group (the same pattern ydotool uses).

The paste shortcut differs between toolkits (Konsole uses `Ctrl+Shift+V`), so
the delivery mode is user-selectable from the phone **and** persisted on the
laptop (`~/.config/wifi-keyboard-bridge/config.json`):

| Mode | Behaviour |
|---|---|
| `auto` / `ctrl+v` | clipboard paste with Ctrl+V (browsers, editors, IDE) |
| `ctrl+shift+v` | clipboard paste with Ctrl+Shift+V (Konsole) |
| `keystrokes` | ASCII is typed key-by-key through uinput (US keymap), non-ASCII falls back to clipboard |

Virtual keyboard details: the device is created once at server start with
`EV_KEY` capability bits 0–255 (bus USB, vendor 0x1209). Each `tap()` emits
modifier-down + sync, key-down, sync, key-up, sync, modifier-up, with a short
delay (8 ms) so the compositor's keymap state machine sees every event.

### Transport & protocol

- TCP + TLS with a **self-signed certificate generated at first run**
  (`openssl req -x509 …` EC/RSA 2048, SAN includes hostname and LAN IPs).
- The certificate's **SHA-256 fingerprint is embedded in the pairing QR**
  (`wkb://pair?h=…&p=…&c=…&f=<64 hex>`). The Android trust manager accepts only
  that exact certificate (constant-time compare), so there is no CA and no
  trust-on-first-use in the QR flow. The fingerprint is also part of the UDP
  beacon so the app can recognise already-paired servers.
- Messages are newline-delimited JSON (UTF-8), max 64 KiB per frame.

### Discovery

The server broadcasts a small JSON beacon to every interface's directed
broadcast address and `255.255.255.255` on UDP 45789 every 2 s:

```json
{"t":"wkb","v":1,"name":"laptop","port":45790,"fp":"<sha256>"}
```

The Android app binds UDP 45789 (with `WifiManager.MulticastLock`), keeps
servers alive for 8 s after the last beacon and drops stale entries. Discovery
is only a convenience: QR scanning and manual IP entry work without it.

### Concurrency model (server)

- `asyncio` event loop owns all sockets, the TLS handshake and per-client
  sessions (`asyncio.start_server` with an SSL context).
- A single worker thread drains an in-memory `queue.Queue` of input operations
  and executes them on the `Injector`. It batches operations that arrive within
  8 ms and passes them through `protocol.reduce_ops()` which merges adjacent
  text chunks and cancels out text/backspace pairs (e.g. `"ab"` + backspace →
  `"a"`), then executes the reduced list.
- Several phones can be connected at once; their operations are serialised in
  arrival order.

### Session & reconnection

1. TCP/TLS connect → server sends `{"t":"challenge","nonce":"<base64 32B>"}`.
2. Client authenticates in one of two ways:
   - **pair:** `{"t":"pair","code":"123456","name":"Pixel 8"}` (only with a valid
     one-time code) → server creates a device key and replies
     `{"t":"paired","id":…,"key":<base64 32B>,"name":…,"server":…,"fp":<pin>}`;
   - **auth:** `{"t":"auth","id":…,"proof":HMAC-SHA256(key, nonce)}` →
     `{"t":"ok","name":…}`.
3. The client then streams input events. It pings every 4 s; the server answers
   `pong` (used to display latency). If no pong arrives for 12 s or the socket
   closes, the app enters `Reconnecting` with backoff (0.4 s → 4 s) and
   re-authenticates with the stored key — no QR needed after a Wi-Fi drop.
4. If the laptop no longer knows the device (`auth_failed`), the app deletes
   its local key and returns to the connect screen.

### Android app structure

- `core/` is pure Kotlin/JVM testable: `Protocol.kt` (NDJSON + HMAC),
  `QrPayload.kt`, `Tls.kt` (pinned SSLSocket), `BridgeClient.kt`
  (StateFlows, reconnect loop, stats), `Discovery.kt`, `DeviceStore.kt`
  (SharedPreferences).
- `ui/` is Jetpack Compose Material 3: `ConnectScreen`, `ScannerScreen`
  (CameraX + ZXing `MultiFormatReader` on Y-plane luminance), `KeyboardScreen`
  (custom keys with press animation, haptics, long-press repeat, sticky
  Ctrl/Alt, one-shot/locked Shift, Persian/English/symbols layers, long-text
  sheet), `SettingsSheet` (theme, language fa/en, input mode), `App.kt`
  (navigation, theme, RTL/LTR switching per language).
- State lives in a `WkbApplication` singleton so a rotation or activity
  recreation does not drop the connection (the activity also declares
  `configChanges`).

### Fedora package layout

```
~/.local/bin/wkb                           single-file zipapp (python3)
~/.config/wifi-keyboard-bridge/
    config.json                            settings (input_mode, ports…)
    devices.json                           paired devices + keys (0600)
    tls/{cert,key}.pem                     self-signed cert + key (0600)
    control.sock                           CLI ↔ running server control socket (0600)
~/.config/systemd/user/wifi-keyboard-bridge.service
~/.local/share/applications/wifi-keyboard-bridge.desktop
/etc/udev/rules.d/99-wifi-keyboard-bridge.rules        (sudo, one time)
/etc/modules-load.d/wifi-keyboard-bridge.conf          (sudo, one time)
```

### QR code generation without dependencies

The server ships a small pure-Python QR encoder (`wkb/qr.py`): byte mode, ECC
level M, versions 1–15, Reed–Solomon over GF(256), all eight masks with the
standard penalty evaluation, and renderers for ANSI true-colour terminal
half-blocks, SVG and PNG (zlib). It was verified by decoding its output with
ZXing for payloads across versions 1–15 (see `docs/TESTING.md`).
