# Wire protocol — WiFi Keyboard Bridge v1

All control and input traffic runs over a single **TCP connection secured with
TLS** (default port `45790`). The server also sends UDP beacons (port `45789`).

Messages are **UTF-8 JSON objects separated by `\n`** (newline-delimited JSON).
Each frame is at most 64 KiB. The server never sends more than one message per
line and never before the TLS handshake completes.

## Discovery beacon (UDP broadcast, port 45789)

Server → LAN, every ~2 seconds, to each interface's broadcast address and `255.255.255.255`:

```json
{"t":"wkb","v":1,"name":"laptop","port":45790,"fp":"<sha256 hex of certificate>"}
```

Clients should treat beacons as hints only and expire entries after ~8 s.

## QR pairing payload

```
wkb://pair?h=<host>&p=<port>&c=<6-digit code>&f=<sha256 hex fingerprint>
```

| param | meaning |
|---|---|
| `h` | laptop IPv4 address |
| `p` | TLS port (default 45790) |
| `c` | one-time pairing code (6 digits, 10 min, single use) |
| `f` | SHA-256 of the server certificate DER, lowercase hex (64 chars) |

## Connection handshake

1. **Server → client** (immediately after TLS):

   ```json
   {"t":"challenge","v":1,"nonce":"<base64 of 32 random bytes>"}
   ```

2. **Client → server**, either pairing or authentication (timeout 10 s):

   ```json
   {"t":"pair","code":"482913","name":"Pixel 8"}
   ```
   ```json
   {"t":"auth","id":"cd264dec573f8747","proof":"<hex HMAC-SHA256(key, nonce bytes)>"}
   ```

3. **Server → client**:

   | result | message |
   |---|---|
   | paired ok | `{"t":"paired","id":"<hex 16>","key":"<base64 32 bytes>","name":"Pixel 8","server":"laptop","fp":"<sha256>"}` |
   | auth ok | `{"t":"ok","name":"laptop"}` |
   | bad code | `{"t":"error","code":"invalid_code","msg":"Invalid or expired pairing code"}` |
   | too many attempts | `{"t":"error","code":"rate_limited",...}` then slow close |
   | bad credentials | `{"t":"error","code":"auth_failed","msg":"Unknown device or bad credentials"}` |
   | busy | `{"t":"error","code":"busy"}` (too many pending handshakes) |
   | malformed | `{"t":"error","code":"bad_request","msg":"..."}` |

   On `invalid_code` / `auth_failed` / `bad_request` during the handshake the
   server closes the connection. The client must reconnect and start over.

## Input session (after `ok` / `paired`)

### Client → server

| Message | Meaning |
|---|---|
| `{"t":"text","s":"سلام دنیا"}` | Insert Unicode text (max 16,000 chars per frame, NUL rejected) |
| `{"t":"back","n":3}` | Press Backspace `n` times (1..200) |
| `{"t":"key","k":"enter"}` | Press a key. `k` is a name from the key table below |
| `{"t":"key","k":"a","m":["ctrl","shift"]}` | Key combo. `m` ⊆ `{ctrl, shift, alt, meta}` |
| `{"t":"setting","key":"input_mode","value":"ctrl+shift+v"}` | Change text delivery mode: `auto`, `ctrl+v`, `ctrl+shift+v`, `keystrokes` |
| `{"t":"ping"}` | Liveness / latency probe |

`k` accepts: `enter`, `tab`, `esc`, `backspace`, `delete`, `insert`, `home`,
`end`, `pageup`, `pagedown`, `up`, `down`, `left`, `right`, `space`, single
letters `a`–`z`, digits `0`–`9`, and single punctuation characters
(`- = [ ] \ ; ' , . /` plus shifted ones).

### Server → client

| Message | Meaning |
|---|---|
| `{"t":"pong"}` | Reply to `ping` |
| `{"t":"error","code":"bad_request","msg":"…"}` | A frame was rejected; session stays open |

The server closes a session that is idle for 75 s (the Android app pings every
4 s) or that sends a frame larger than 64 KiB.

### Ordering & coalescing

Operations from one client are executed strictly in order. The server batches
operations arriving within ~8 ms and applies this reduction before execution:

- adjacent `text` chunks are concatenated;
- `text` + `back` cancels characters from the tail of the queued text;
- remaining `back`s are executed as Backspace keystrokes.

This makes fast typing one clipboard paste per burst, while preserving exact
final content.

## Reference implementation of the client

`scripts/wkb_client.py` implements the whole protocol (pairing, HMAC auth,
pinned TLS, sending events). It is used by the integration tests and is handy
for debugging:

```bash
python3 scripts/wkb_client.py pair --payload "wkb://pair?..." --state /tmp/state.json --name "CLI"
python3 scripts/wkb_client.py send --state /tmp/state.json --text "سلام" --key enter
python3 scripts/wkb_client.py ping --state /tmp/state.json
```
