# Changelog

## v1.1.0 — live typing with the phone keyboard

### Added
- **Live typing (default keyboard screen):** a focused text field that opens the
  phone's own keyboard; every change (Persian/English/emoji, middle-text edits,
  Backspace, Enter) is mirrored to the laptop's focused window in real time with
  no send button. Implemented as a character diff (`LiveInput.diff`) sent as
  backspaces + inserted text, so IME composition and autocorrect are reflected
  correctly.
- **In-app connection log:** the last 60 client events (connecting, TLS
  connected, authenticated, write failures, reconnect attempts, server errors)
  are shown in a “لاگ اتصال” card on the connect screen with a copy button.
- Server: session-close reason logging (`client-closed`, `idle-timeout`,
  `frame-too-large`, `connection-error`) and unexpected session errors are now
  reported to the CLI/journal instead of being swallowed.

### Fixed
- **Connection flapping (connect → disconnect loop, nothing typed):**
  `BridgeClient` now gives every connection attempt its own session object.
  Previously a cancelled/old reconnect loop could call `closeSocket()` on the
  shared field and tear down a newer, healthy connection; it could also stay
  blocked in `readLine()` on the old socket for up to the 12 s read timeout
  while a new attempt was already running. `connect()`/`disconnect()` now close
  the previous socket first, pings run every 3 s with a 15 s dead-link guard,
  and only the loop that owns the current session may clear or close it.
- Android handshake no longer wraps the TLS input stream in a new
  `BufferedReader` per message (which could lose buffered bytes).
- Server returns its certificate fingerprint in the `paired` reply and the app
  verifies it against the observed certificate.

### Changed
- Keyboard screen has two tabs: “تایپ زنده” (phone keyboard, default) and
  “کیبورد سفارشی” (the built-in Persian/English keyboard with special keys).
- Version 1.1.0 (`versionCode` 2).

## v1.0.0 — initial release

- Android app (Kotlin + Jetpack Compose): QR pairing with certificate pinning,
  UDP discovery, manual IP pairing, Persian/English/symbols on-screen keyboard,
  sticky Ctrl/Alt/Shift, arrow/Esc/Tab/Enter/Backspace keys, Ctrl+A/C/V/Z/X/S
  shortcuts, long-text sheet, dark/light themes, Persian RTL UI.
- Fedora server (Python 3 stdlib): TLS server with pinned self-signed
  certificate, one-time pairing codes, HMAC challenge-response device auth,
  UDP beacon, control socket CLI (`wkb run/pair/show/status/devices/forget/doctor`),
  uinput virtual keyboard + wl-copy clipboard injection with three text
  delivery modes, pure-Python QR encoder (ANSI/SVG/PNG), systemd user service,
  KDE launcher, installer/uninstaller.
- Docs (Persian install guide, architecture, security, protocol, test report),
  CI and release workflows (signed APK + server tarball).
