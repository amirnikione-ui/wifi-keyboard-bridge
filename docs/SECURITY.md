# Security model — WiFi Keyboard Bridge

## Goals

- Only **paired devices** on the **local network** can send input.
- Everything on the wire is **encrypted and authenticated**.
- No dependency on the internet, no cloud service, no open port to the public
  internet.
- The person at the laptop can **revoke** devices at any time.

## Threat model and controls

| Threat | Control |
|---|---|
| Eavesdropping on Wi-Fi | TLS 1.2/1.3 for all traffic (TLS 1.2 is the minimum for Android 8/9 compatibility; TLS 1.3 is negotiated when available). |
| Man-in-the-middle / fake laptop | Certificate pinning: the SHA-256 fingerprint of the server certificate is delivered out-of-band in the QR code; the app's TrustManager accepts nothing else (constant-time compare). The `paired` reply also carries the fingerprint and is rejected if it differs. |
| Fake phone with a guessed pairing code | 6-digit one-time code, valid 10 minutes, invalidated on first use, max 5 failed attempts per minute per server (then rejected with a delay), max 4 pending unauthenticated connections. |
| Replay of a captured auth message | Server sends a fresh 32-byte nonce for every connection; the client proves possession of its 32-byte key with `HMAC-SHA256(key, nonce)`. |
| Unknown device trying to send input | Before authentication only `pair`/`auth` are accepted; anything else receives an error and the connection is closed. Input is only accepted after `ok`/`paired`. |
| Stolen phone / lost device | `wkb forget <id>` removes the key and **immediately closes** its active sessions; `wkb forget all` revokes everything. The app notices `auth_failed` and deletes its local key. |
| Brute force on the pairing code | Rate limiting + 10-minute TTL + 1,000,000 possibilities + per-connection attempt accounting. |
| Local privilege issues on the laptop | Server runs as the normal user. Keys, config and control socket are created `0600` in a `0700` directory. The control socket is only usable by the same user. |
| Port exposure beyond LAN | Server binds `0.0.0.0` but is intended for the LAN; the app and beacon only use private addresses. Do not port-forward 45790/45789 to the internet. Fedora's default `FedoraWorkstation` firewalld zone keeps these ports on the local network zone only. |
| Unauthorized local process reading the clipboard | Text is passed to `wl-copy`, which takes clipboard ownership in the user's Wayland session (same trust boundary as the user's own copy/paste). |
| Malicious/malformed frames | Frames capped at 64 KiB; JSON validated; unknown message types, unknown keys/modifiers, oversized text (>16,000 chars) and out-of-range backspace counts are rejected with an error without killing the session; control characters (NUL) rejected. |

## Pairing flows

**QR flow (default, strict pinning)**

1. Server generates (on first run) a self-signed certificate and computes its
   SHA-256 fingerprint.
2. `wkb run` / `wkb pair` prints `wkb://pair?h=<ip>&p=<port>&c=<code>&f=<fp>` as
   a QR code.
3. The phone scans it, connects, pins the certificate to `<fp>` and pairs with
   `<code>`.
4. Server stores a fresh device record `{id, name, key(32B), created_at,
   last_seen_at}` and invalidates the code.

**Manual IP flow (when broadcast/QR are not usable)**

- The first TLS handshake is trust-on-first-use because the fingerprint is not
  known yet. The pairing code is still required, and the server returns its own
  certificate fingerprint in the authenticated `paired` reply; the app stores
  what it observed and checks consistency. An attacker who does not know the
  code cannot complete pairing; a MITM who relays the code within its 10-minute
  window could complete pairing against both sides (inherent to manually typed
  codes). For maximum security use the QR flow, or verify the fingerprint with
  `wkb status` (it prints the fingerprint).

## What is stored where

| Data | Phone (private app storage) | Laptop (`~/.config/wifi-keyboard-bridge`, 0700) |
|---|---|---|
| Device id | ✓ | ✓ |
| Device name | ✓ | ✓ |
| 32-byte device key | ✓ | ✓ (`devices.json`, 0600) |
| Server certificate public cert | pinned fingerprint | `tls/cert.pem` |
| Server private key | — | `tls/key.pem`, 0600 |
| Settings | SharedPreferences | `config.json` |

No analytics, telemetry or network calls other than between phone and laptop.

## Operational recommendations

- Use `wkb pair` only when you actually want to pair a new device; the QR
  expires in 10 minutes.
- Run `wkb devices` periodically and `wkb forget all` if you lose the phone.
- Keep Fedora and the app updated; prefer TLS 1.3 capable devices (Android 10+).
- The virtual keyboard device (`/dev/uinput`) can send keystrokes to any
  focused window — that is its purpose — so treat the laptop's user session
  with the same care as any remote-input tool (e.g. KDE Connect).
- Do not expose ports 45790 (TCP) or 45789 (UDP) to untrusted networks beyond
  your home LAN.
