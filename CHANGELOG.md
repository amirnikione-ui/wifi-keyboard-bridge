# Changelog

## v1.5.0 — organised home menu, live voice typing, floating mic button

### Added
- **Home menu with bottom navigation:** a hub screen (وصل/قطع، ابزارها در یک نگاه)
  and three tabs: خانه / تایپ / صدا. All features (live typing, voice-to-text,
  floating button, screen sharing, settings) are reachable from one place.
- **Live voice typing:** the tinyasr streaming session (`session_push` /
  `session_finish`) now feeds words while you speak — tentative words show as a
  faded tail and turn final at pauses, so text is typed in real time instead of
  after the recording ends. New tab «صدا» has the big mic button, the live text
  and the bubble switch.
- **Floating mic button (دکمهٔ شناور):** a small draggable bubble that stays on
  top of other apps (`VoiceBubbleService`, overlay + foreground service). Tap →
  speak → words appear live in the focused field of the app underneath, via the
  accessibility service (rewrites the field with committed + pending words, so
  the tentative tail is replaced as it firms up). Requires draw-over-apps
  permission, the accessibility service and mic permission (all requested from
  the app).
- JNI: streaming session entry points (`nativeSessionNew/Push/Finish/Free`) and
  unit tests for the live event parser.

## v1.4.0 — offline voice typing in the app + a «تایپ صوتی آفلاین» shortcut

### Added
- **On-device speech recognition:** the APK now ships the tinyasr engine
  (`libtinyasr_jni.so`, arm64-v8a) and the Persian model (`fa.tzf` +
  `silero_vad.onnx`) as assets. The mic button transcribes on the phone itself —
  no laptop and no network needed — and the result still lands in the live field
  (and on the laptop while connected). If the engine cannot load, the app falls
  back to the server-side transcription added in 1.3.0.
- **«تایپ صوتی آفلاین» launcher icon:** a second icon in the app list that
  records your voice, transcribes offline and types the text into whatever field
  is focused in the app you came from. It uses the accessibility service
  (clipboard paste into the focused editable field); when the service is off the
  text stays on the clipboard and a toast explains how to enable it.
- `scripts/build-tinyasr-android.sh`: cross-compiles tinyasr for
  `aarch64-linux-android` and links `android-app/app/src/main/jni/tinyasr_jni.c`.
- JNI bridge (`TinyAsr.kt`) with unit tests for the piece-joining parser.

### Changed
- The accessibility config now retrieves window content, so the service can
  find the focused text field.
- Live tab shows «آفلاین — روی گوشی» while transcribing locally.

## v1.3.0 — voice-to-text (tinyasr), cleaner live tab

### Added
- **Voice-to-text in the typing area:** the mic button next to the live text
  field records 16 kHz mono audio and streams it to the laptop, which runs the
  Persian [tinyasr](https://github.com/dkaraush/tinyasr) model and types the
  transcript straight into the focused window. The transcript is also mirrored
  back into the phone's field, and a listening/transcribing indicator shows
  while it works.
- New protocol frames `voice` (`start`/`stop`) and `vpcm` (base64 PCM chunks);
  the laptop answers with `heard` (text or a short error).
- `wkb models` downloads the speech model (`fa.tzf.gz`) and the voice-activity
  detector once; the installer runs it when the `tinyasr_cli` helper is present.
- `scripts/build-tinyasr-cli.sh` builds that helper from the tinyasr crate, and
  the release workflow bundles it into the server tarball.

### Changed
- Live tab: the mic button lives beside the attach button, and the status line
  swaps to a listening/transcribing indicator, otherwise keeps the hint.
- Android: `RECORD_AUDIO` permission is requested the first time the mic button
  is tapped.

## v1.2.1 — touch control of the phone from the laptop panel

### Added
- **Remote touch (control the phone screen):** the phone runs an
  AccessibilityService (`TouchService`, `canPerformGestures`) that dispatches
  taps and swipes received from the laptop. Enable it once on the phone under
  Settings → Accessibility → WiFi Keyboard Bridge.
- The GTK panel's screen view is now clickable: a click sends a tap at that
  point of the phone screen, a drag sends a swipe — so the laptop can drive the
  phone (and an agent can do it through the control socket:
  `wkb` control command `phone_touch`).
- Protocol: `req` messages carry `tap` / `swipe` with normalised coordinates;
  the phone answers with `res` (`ok`, `reason`).

## v1.2.0 — phone screen sharing, phone panel, file pull, paste fix

### Added
- **Screen sharing (phone → laptop):** a «اشتراک صفحه» toggle in the live tab
  asks Android for capture consent and starts a media-projection foreground
  service that sends scaled JPEG frames (~4/s, 480 px wide) over the same TLS
  session. The server stores the latest frame and converts it to PNG.
- **Phone panel (`wkb panel`):** a GTK desktop window — live view of the phone
  screen, its info (model, Android version, battery, charging, storage, input
  mode) and a file browser (تصاویر/ویدیوها/دانلودها) that pulls files from the
  phone into `~/Downloads/wkb/` — a wireless USB-style companion app. Also in
  the applications menu as «پنل گوشی — پل کیبورد وای‌فای».
- **Phone info push:** the app reports model, Android version, battery and
  storage on every connect and every 30 s (`wkb status` shows it too).
- New protocol messages: `screen` / `info` (phone → laptop), `req` (laptop asks
  the phone to list or send a file), `res` / `fdata` / `rend` (phone → laptop).
  Large frames are allowed for screen and file data only (600 KB limit).

### Fixed
- **Pasted multi-line text was sent line by line:** the live field turned every
  newline into a separate Enter keystroke. Now the whole pasted block goes over
  as one text operation, so a multi-line message stays one message in the input.

## v1.1.5 — photo fixes, image editor, mouse speed, inset fixes

### Fixed
- **Photos sent from the phone did not appear in the input:** the app uploaded
  phone screenshots as `image/jpeg` and the server put them on the clipboard
  with that type. Chromium (and every web chat running in it) only reads
  `image/png` from the clipboard, so the paste was silently empty. The server
  now re-encodes any picture to PNG (Pillow, or ImageMagick as a fallback)
  before putting it on the clipboard; verified end-to-end with a real JPEG in
  Chrome.
- The main screen no longer draws under the system status bar (`systemBarsPadding`).

### Added
- **Image editor before sending:** picking a photo opens an editor — draw with
  a pen, add arrows, boxes and circles, choose colour (red/yellow/green/blue/
  white/black) and line thickness, undo or clear, then «ارسال به لپ‌تاپ». The
  annotated picture is baked into a PNG and sent.
- **Mouse speed** slider in Settings (0.4×–2.5×) that scales the touchpad
  pointer movement.

## v1.1.4 — touchpad and photo/file attachment

### Added
- **Touchpad:** the empty middle of the «تایپ زنده» tab is now a laptop
  touchpad — drag with one finger to move the pointer, tap for a left click,
  drag with two fingers to scroll, two-finger tap for a right click. Buttons at
  the bottom give explicit left/right click and a hold-to-drag button. The
  server creates a second virtual uinput device (`WiFi Keyboard Bridge Pointer`)
  with REL_X/REL_Y/REL_WHEEL and BTN_LEFT/RIGHT/MIDDLE.
- **Attach photos and files:** a paperclip button next to the live text field
  opens the Android file picker. The file is uploaded over the same TLS session
  (`file` / `fchunk` / `fend` frames, 32 KB chunks, 8 MB limit), saved under
  `~/.cache/wifi-keyboard-bridge/files/`, put on the laptop clipboard (images as
  `image/png`, other files as a `text/uri-list`) and pasted with the normal
  paste shortcut — so it drops straight into the focused input of chat sites
  and apps that accept attachments, next to whatever you typed.
- Server logs the frames received per session (`ping=`, `text=`, `move=`, …).

### Fixed
- `install.sh` now restarts an already running service so a re-install actually
  loads the new code.

## v1.1.3 — desktop icon that starts the server

### Added
- `wkb start [--notify]`: starts the server (systemd user service when installed,
  otherwise a detached `wkb run --quiet`), waits until the control socket
  answers and optionally shows a desktop notification. The KDE launcher now runs
  it, so one click on the desktop icon / menu entry turns the server on and the
  phone app connects by itself (discovery).
- The installer copies the launcher onto the user's desktop (`~/Desktop`) as
  well; right-click actions show the pairing QR code or the server status.

## v1.1.2 — auto-connect without scanning

### Added
- **Automatic reconnect without the QR code:** the app matches the UDP discovery
  beacons (port 45789) against the fingerprints of already-paired laptops and
  connects by itself whenever both devices share a network — home Wi-Fi, or the
  laptop joined to the phone's hotspot — updating the stored IP if the laptop
  moved to a new subnet. On launch the app also tries the most recently used
  laptop immediately. A manual «قطع اتصال» disables auto-connect until the next
  manual connect.

## v1.1.1 — fix: typing no longer kills the connection

### Fixed
- **Typing dropped the connection (`NetworkOnMainThreadException`):** every
  `sendText`/`sendBackspace`/`sendKey` call from the Compose callbacks wrote to
  the TLS socket on Android's main thread. Android forbids network I/O there, so
  the write threw, the error handler closed the socket, and the app reconnected
  in a loop — the phone keystroke that killed the session was never delivered.
  Outgoing protocol lines now go through an unbounded `Channel` drained by a
  coroutine on `Dispatchers.IO`; the handshake/setting writes are synchronised
  on the same session object so lines can never interleave.
- Server: each session now logs the frames it received
  (`session frames: name (peer) — ping=3, text=2 …`) in `journalctl`, which is
  what exposed the main-thread write above.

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
