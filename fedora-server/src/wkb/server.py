"""The LAN server: TLS listener, pairing, discovery beacon and control socket."""

from __future__ import annotations

import asyncio
import base64
import contextlib
import json
import os
import queue
import re
import secrets
import socket
import ssl
import threading
import time
from pathlib import Path
from typing import Callable

from . import PROTOCOL_VERSION, addresses, protocol, tls
from .config import INPUT_MODES, Config, save_config
from .devices import DeviceStore
from .injector import Injector, _to_png
from .pairing import PairingCode
from . import asr
from .paths import control_socket, download_dir, uploads_dir

EventCallback = Callable[[str, dict], None]

MAX_FILE_BYTES = 8 * 1024 * 1024
MAX_VOICE_BYTES = 10 * 1024 * 1024
_SAFE_NAME = re.compile(r"[^A-Za-z0-9._-]+")


class BridgeServer:
    def __init__(
        self,
        config: Config,
        config_path: Path,
        cert_path: Path,
        key_path: Path,
        devices: DeviceStore,
        pairing: PairingCode,
        injector: Injector,
        on_event: EventCallback | None = None,
    ) -> None:
        self.config = config
        self.config_path = Path(config_path)
        self.cert_path = Path(cert_path)
        self.key_path = Path(key_path)
        self.devices = devices
        self.pairing = pairing
        self.injector = injector
        self.on_event = on_event or (lambda _kind, _data: None)
        self.hostname = socket.gethostname()
        self.fp = tls.cert_fingerprint(self.cert_path)

        self._server: asyncio.AbstractServer | None = None
        self._control: asyncio.AbstractServer | None = None
        self._tasks: list[asyncio.Task] = []
        self._sessions: dict[int, dict] = {}
        self._writers: dict[str, set[asyncio.StreamWriter]] = {}
        self._pending = 0
        self._pair_failures: list[float] = []
        self._op_queue: queue.Queue = queue.Queue()
        self._loop: asyncio.AbstractEventLoop | None = None
        self._worker: threading.Thread | None = None
        self._worker_stop = threading.Event()
        self._stop_event: asyncio.Event | None = None
        self._started_at = time.time()
        self._next_session_id = 1
        # Latest screen frame the phone shared, and the last device info it sent.
        self._screen: dict = {"ts": 0.0, "w": 0, "h": 0, "jpeg": None, "png": None}
        self._phone: dict = {}
        self._phone_device: str = ""
        self._requests: dict[str, asyncio.Future] = {}
        self._pending_buffers: dict[str, bytearray] = {}
        self._req_counter = 0

    # -- lifecycle -----------------------------------------------------------
    @property
    def running(self) -> bool:
        return self._server is not None and self._server.is_serving()

    async def start(self) -> None:
        self._stop_event = asyncio.Event()
        ctx = tls.make_server_context(self.cert_path, self.key_path)
        self._server = await asyncio.start_server(
            self._handle_client,
            host=self.config.bind_host,
            port=int(self.config.port),
            ssl=ctx,
            reuse_address=True,
        )
        sock_path = control_socket()
        with contextlib.suppress(FileNotFoundError):
            sock_path.unlink()
        self._control = await asyncio.start_unix_server(self._handle_control, path=str(sock_path))
        os.chmod(sock_path, 0o600)

        self._loop = asyncio.get_running_loop()
        self._worker_stop.clear()
        self._worker = threading.Thread(target=self._injector_loop, name="wkb-injector", daemon=True)
        self._worker.start()
        self._tasks = [
            asyncio.create_task(self._beacon_loop(), name="wkb-beacon"),
            asyncio.create_task(self._pairing_watch_loop(), name="wkb-pairing"),
        ]
        self._emit("started", self.status())

    async def stop(self) -> None:
        for task in self._tasks:
            task.cancel()
        for task in self._tasks:
            with contextlib.suppress(asyncio.CancelledError, Exception):
                await task
        for writer in [w for ws in self._writers.values() for w in ws]:
            with contextlib.suppress(Exception):
                writer.close()
        if self._server is not None:
            self._server.close()
            with contextlib.suppress(Exception):
                await self._server.wait_closed()
            self._server = None
        if self._control is not None:
            self._control.close()
            with contextlib.suppress(Exception):
                await self._control.wait_closed()
            self._control = None
        with contextlib.suppress(FileNotFoundError):
            control_socket().unlink()
        self._worker_stop.set()
        if self._worker is not None:
            self._worker.join(timeout=3)
            self._worker = None
        self.injector.close()
        self._emit("stopped", {})

    def _emit(self, kind: str, data: dict) -> None:
        try:
            self.on_event(kind, data)
        except Exception:
            pass

    # -- pairing / status ----------------------------------------------------
    def pairing_payload(self) -> str:
        code = self.pairing.current()
        host = self.config.advertised_host or addresses.primary_ip()
        return f"wkb://pair?h={host}&p={int(self.config.port)}&c={code}&f={self.fp}"

    def status(self) -> dict:
        return {
            "running": self.running,
            "name": self.hostname,
            "port": int(self.config.port),
            "fingerprint": self.fp,
            "addresses": addresses.local_addresses(),
            "host": self.config.advertised_host or addresses.primary_ip(),
            "devices": self.devices.list(),
            "sessions": [
                {
                    "id": s["id"],
                    "device_id": s["device_id"],
                    "name": s["name"],
                    "peer": s["peer"],
                    "connected_at": s["connected_at"],
                }
                for s in self._sessions.values()
            ],
            "input_mode": self.injector.input_mode,
            "keyboard_backend": self.injector.backend_name,
            "pairing_expires_in": self.pairing.seconds_left(),
            "uptime": int(time.time() - self._started_at),
            "phone": self._phone,
            "phone_device": self._phone_device,
            "screen": {
                "ts": self._screen["ts"],
                "w": self._screen["w"],
                "h": self._screen["h"],
                "jpeg": str(self._screen["jpeg"]) if self._screen["jpeg"] else "",
                "png": str(self._screen["png"]) if self._screen["png"] else "",
            },
        }

    # -- injector worker thread ---------------------------------------------
    def _injector_loop(self) -> None:
        while not self._worker_stop.is_set():
            try:
                first = self._op_queue.get(timeout=0.2)
            except queue.Empty:
                continue
            batch = [first]
            deadline = time.monotonic() + 0.008
            while True:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    break
                try:
                    batch.append(self._op_queue.get(timeout=remaining))
                except queue.Empty:
                    break
            voices = [op for op in batch if op[0] == "voice"]
            rest = [op for op in batch if op[0] != "voice"]
            for op in voices:
                self._run_voice(op)
            for op in protocol.reduce_ops(rest):
                try:
                    self.injector.execute(op)
                    if op[0] == "setting":
                        self.config.input_mode = op[2]
                        with contextlib.suppress(OSError):
                            save_config(self.config, self.config_path)
                        self._emit("setting", {"input_mode": op[2]})
                except Exception as exc:  # keep serving even if one injection fails
                    self._emit("error", {"message": str(exc)})

    def _run_voice(self, op: tuple) -> None:
        _kind, pcm, writer = op
        text, error = "", None
        try:
            text = asr.transcribe(pcm)
        except Exception as exc:
            error = str(exc)
            self._emit("error", {"message": f"voice: {error}"})
        if text:
            with contextlib.suppress(Exception):
                self.injector.send_text(text)
        self._emit("voice", {"text": text, "seconds": round(len(pcm) / 32000, 1), "error": error})
        if writer is not None and self._loop is not None:
            message = {"t": "heard", "text": text}
            if error:
                message["error"] = error[:200]
            with contextlib.suppress(RuntimeError):
                asyncio.run_coroutine_threadsafe(self._send(writer, message), self._loop)

    def _voice_frame(self, kind: str, msg: dict, buf: bytearray, writer) -> tuple | None:
        if kind == "voice":
            state = msg.get("state")
            if state == "start":
                buf.clear()
            elif state == "stop" and buf:
                pcm = bytes(buf)
                buf.clear()
                return ("voice", pcm, writer)
            return None
        data = msg.get("d")
        if not isinstance(data, str) or len(data) > protocol.MAX_LARGE_FRAME_BYTES:
            return None
        try:
            raw = base64.b64decode(data, validate=True)
        except ValueError:
            return None
        if len(buf) + len(raw) > MAX_VOICE_BYTES:
            return None
        buf.extend(raw)
        return None

    # -- network loops -------------------------------------------------------
    def discovery_payload(self) -> bytes:
        return protocol.encode(
            {
                "t": "wkb",
                "v": PROTOCOL_VERSION,
                "name": self.hostname,
                "port": int(self.config.port),
                "fp": self.fp,
            }
        )

    async def _pairing_watch_loop(self) -> None:
        while True:
            await asyncio.sleep(5)
            if self.pairing.seconds_left() == 0:
                self._emit("pairing_rotated", {"code": self.pairing.current()})

    async def _beacon_loop(self) -> None:
        sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
        sock.setsockopt(socket.SOL_SOCKET, socket.SO_BROADCAST, 1)
        sock.setblocking(False)
        broadcasts: list[str] = []
        last_refresh = 0.0
        try:
            while True:
                now = time.monotonic()
                if now - last_refresh > 10:
                    broadcasts = addresses.broadcast_addresses()
                    last_refresh = now
                payload = self.discovery_payload()
                for addr in broadcasts:
                    with contextlib.suppress(OSError):
                        sock.sendto(payload, (addr, int(self.config.discovery_port)))
                await asyncio.sleep(max(0.5, float(self.config.discovery_interval_seconds)))
        except asyncio.CancelledError:
            raise
        finally:
            sock.close()

    # -- client handling -----------------------------------------------------
    async def _send(self, writer: asyncio.StreamWriter, message: dict) -> None:
        writer.write(protocol.encode(message))
        await writer.drain()

    async def _handle_client(self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
        peer = writer.get_extra_info("peername") or ("?", 0)
        peer_str = f"{peer[0]}:{peer[1]}" if isinstance(peer, tuple) and len(peer) >= 2 else str(peer)
        session: dict | None = None
        if self._pending >= int(self.config.max_pending_clients):
            with contextlib.suppress(Exception):
                await self._send(writer, {"t": "error", "code": "busy"})
            writer.close()
            return
        self._pending += 1
        try:
            session = await self._authenticate(reader, writer, peer_str)
            if session is not None:
                reason = await self._serve_session(session, reader, writer)
                self._emit("session_closed", {"name": session["name"], "peer": peer_str, "reason": reason})
        except asyncio.TimeoutError:
            self._emit("session_error", {"peer": peer_str, "message": "handshake timeout"})
        except (ConnectionError, OSError, ssl.SSLError) as exc:
            self._emit("session_error", {"peer": peer_str, "message": f"{type(exc).__name__}: {exc}"})
        except asyncio.CancelledError:
            raise
        except Exception as exc:  # never die silently: report unexpected errors
            self._emit("session_error", {"peer": peer_str, "message": f"{type(exc).__name__}: {exc}"})
        finally:
            self._pending = max(0, self._pending - 1)
            if session is not None:
                self._drop_session(session)
            with contextlib.suppress(Exception):
                writer.close()
            with contextlib.suppress(Exception):
                await writer.wait_closed()

    def _register_session(self, device: dict, peer_str: str, writer: asyncio.StreamWriter) -> dict:
        session = {
            "id": self._next_session_id,
            "device_id": device["id"],
            "name": device.get("name", "Android device"),
            "peer": peer_str,
            "connected_at": time.time(),
            "writer": writer,
        }
        self._next_session_id += 1
        self._sessions[session["id"]] = session
        self._writers.setdefault(device["id"], set()).add(writer)
        return session

    def _drop_session(self, session: dict) -> None:
        removed = self._sessions.pop(session["id"], None)
        if removed is None:
            return
        writers = self._writers.get(session["device_id"])
        if writers is not None:
            writers.discard(session["writer"])
            if not writers:
                self._writers.pop(session["device_id"], None)
        self._emit("disconnected", {"name": session["name"], "peer": session["peer"]})

    async def _authenticate(self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter, peer_str: str) -> dict | None:
        nonce = secrets.token_bytes(32)
        await self._send(
            writer,
            {"t": "challenge", "v": PROTOCOL_VERSION, "nonce": base64.b64encode(nonce).decode("ascii")},
        )
        line = await asyncio.wait_for(reader.readline(), timeout=10)
        if not line:
            return None
        try:
            msg = protocol.decode(line)
        except protocol.ProtocolError:
            await self._send(writer, {"t": "error", "code": "bad_request"})
            return None
        kind = msg.get("t")
        if kind == "pair":
            code = msg.get("code")
            now = time.monotonic()
            self._pair_failures = [t for t in self._pair_failures if now - t < 60]
            if len(self._pair_failures) >= 5:
                await self._send(writer, {"t": "error", "code": "rate_limited", "msg": "Too many attempts"})
                await asyncio.sleep(1.0)
                return None
            if not isinstance(code, str) or not self.pairing.verify(code):
                self._pair_failures.append(now)
                await self._send(writer, {"t": "error", "code": "invalid_code", "msg": "Invalid or expired pairing code"})
                self._emit("pair_failed", {"peer": peer_str})
                return None
            name = msg.get("name") if isinstance(msg.get("name"), str) else "Android device"
            device, key = self.devices.add(name)
            self.pairing.invalidate()
            self._pair_failures.clear()
            session = self._register_session(device, peer_str, writer)
            await self._send(
                writer,
                {
                    "t": "paired",
                    "id": device["id"],
                    "key": key,
                    "name": device["name"],
                    "server": self.hostname,
                    "fp": self.fp,
                },
            )
            self._emit("paired", {"id": device["id"], "name": device["name"], "peer": peer_str})
            return session
        if kind == "auth":
            device_id = msg.get("id")
            proof = msg.get("proof")
            ok = (
                isinstance(device_id, str)
                and isinstance(proof, str)
                and self.devices.verify_proof(device_id, nonce, proof)
            )
            if not ok:
                await self._send(writer, {"t": "error", "code": "auth_failed", "msg": "Unknown device or bad credentials"})
                self._emit("auth_failed", {"peer": peer_str})
                return None
            device = self.devices.get(device_id)
            if device is None:
                await self._send(writer, {"t": "error", "code": "auth_failed"})
                return None
            self.devices.touch(device_id)
            session = self._register_session(device, peer_str, writer)
            await self._send(writer, {"t": "ok", "name": self.hostname})
            self._emit("connected", {"name": device.get("name", ""), "peer": peer_str, "id": device_id})
            return session
        await self._send(writer, {"t": "error", "code": "bad_request"})
        return None

    async def _serve_session(self, session: dict, reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> str:
        frames: dict[str, int] = {}
        reason = await self._serve_session_loop(session, reader, writer, frames)
        self._emit(
            "session_stats",
            {"name": session.get("name", ""), "peer": session.get("peer", ""), "reason": reason, "frames": frames},
        )
        return reason

    async def _serve_session_loop(
        self,
        session: dict,
        reader: asyncio.StreamReader,
        writer: asyncio.StreamWriter,
        frames: dict[str, int],
    ) -> str:
        idle = max(15, int(self.config.idle_timeout_seconds))
        upload: dict = {}
        voice = bytearray()
        while True:
            try:
                line = await asyncio.wait_for(reader.readline(), timeout=idle)
            except asyncio.TimeoutError:
                return "idle-timeout"
            except (ConnectionError, OSError, ssl.SSLError) as exc:
                return f"connection-error: {type(exc).__name__}"
            if not line:
                return "client-closed"
            large = b'"t":"screen"' in line[:32] or b'"t":"fdata"' in line[:32] or b'"t":"vpcm"' in line[:32]
            limit = protocol.MAX_LARGE_FRAME_BYTES if large else protocol.MAX_FRAME_BYTES
            if len(line) > limit:
                return "frame-too-large"
            try:
                msg = protocol.decode(line, max_bytes=limit)
                kind = msg.get("t") if isinstance(msg, dict) else None
                if kind in ("screen", "info", "res", "fdata", "rend"):
                    frames[str(kind)] = frames.get(str(kind), 0) + 1
                    self._handle_aux_frame(str(kind), msg)
                    continue
                if kind in ("voice", "vpcm"):
                    frames[str(kind)] = frames.get(str(kind), 0) + 1
                    op = self._voice_frame(str(kind), msg, voice, writer)
                    if op is not None:
                        self._op_queue.put(op)
                    continue
                if kind in ("file", "fchunk", "fend"):
                    frames[str(kind)] = frames.get(str(kind), 0) + 1
                    op = self._file_frame(str(kind), msg, upload)
                    if op is not None:
                        self._op_queue.put(op)
                    continue
                op = protocol.parse_input_event(msg)
            except protocol.ProtocolError as exc:
                frames["bad_request"] = frames.get("bad_request", 0) + 1
                with contextlib.suppress(Exception):
                    await self._send(writer, {"t": "error", "code": "bad_request", "msg": str(exc)})
                continue
            frames[op[0]] = frames.get(op[0], 0) + 1
            if op[0] == "ping":
                with contextlib.suppress(Exception):
                    await self._send(writer, {"t": "pong"})
                continue
            self._op_queue.put(op)

    # -- screen sharing, phone info, phone requests --------------------------

    def _handle_aux_frame(self, kind: str, msg: dict) -> None:
        """Handles the frames that are not input events (screen, info, replies)."""
        if kind == "screen":
            data = msg.get("d")
            if not isinstance(data, str) or len(data) > protocol.MAX_LARGE_FRAME_BYTES:
                return
            try:
                jpeg = base64.b64decode(data, validate=True)
            except ValueError:
                return
            if jpeg[:2] != b"\xff\xd8":
                return
            screen_dir = uploads_dir()
            jpeg_path = screen_dir / "screen.jpg"
            try:
                jpeg_path.write_bytes(jpeg)
            except OSError:
                return
            png_path = screen_dir / "screen.png"
            png, _mime = _to_png(jpeg, "image/jpeg")
            if png[:4] == b"\x89PNG":
                with contextlib.suppress(OSError):
                    png_path.write_bytes(png)
            self._screen.update(
                {
                    "ts": time.time(),
                    "w": int(msg.get("w") or 0),
                    "h": int(msg.get("h") or 0),
                    "jpeg": jpeg_path,
                    "png": png_path if png_path.exists() else jpeg_path,
                }
            )
            return
        if kind == "info":
            self._phone = {
                "model": str(msg.get("model") or ""),
                "android": str(msg.get("android") or ""),
                "battery": msg.get("battery"),
                "charging": bool(msg.get("charging")),
                "free": msg.get("free"),
                "total": msg.get("total"),
                "ts": time.time(),
            }
            self._phone_device = str(msg.get("id") or "")
            return
        if kind == "res":
            fut = self._requests.pop(str(msg.get("id") or ""), None)
            if fut is not None and not fut.done():
                fut.set_result(msg)
            return
        if kind == "fdata":
            rid = str(msg.get("id") or "")
            buf = self._pending_buffers.get(rid)
            data = msg.get("d")
            if buf is not None and isinstance(data, str):
                with contextlib.suppress(ValueError):
                    buf.extend(base64.b64decode(data, validate=True))
            return
        if kind == "rend":
            rid = str(msg.get("id") or "")
            fut = self._requests.pop(rid, None)
            if fut is not None and not fut.done():
                fut.set_result({"ok": True, "size": len(self._pending_buffers.get(rid, b""))})

    async def _broadcast(self, message: dict) -> int:
        sent = 0
        for writer in [w for ws in self._writers.values() for w in ws]:
            try:
                await self._send(writer, message)
                sent += 1
            except Exception:
                continue
        return sent

    async def _ask_phone(self, what: str, timeout: float = 10.0, **fields) -> dict:
        """Sends a request to the connected phone and waits for its reply."""
        self._req_counter += 1
        rid = f"r{self._req_counter}"
        fut: asyncio.Future = asyncio.get_running_loop().create_future()
        self._requests[rid] = fut
        message = {"t": "req", "id": rid, "what": what, **fields}
        try:
            if not await self._broadcast(message):
                raise RuntimeError("no phone connected")
            return await asyncio.wait_for(fut, timeout)
        except asyncio.TimeoutError as exc:
            self._requests.pop(rid, None)
            raise RuntimeError("the phone did not answer") from exc

    async def _phone_list(self, kind: str) -> list:
        reply = await self._ask_phone("ls", kind=kind)
        files = reply.get("files")
        return files if isinstance(files, list) else []

    async def _phone_download(self, key: str, name: str) -> Path:
        self._req_counter += 1
        rid = f"r{self._req_counter}"
        fut: asyncio.Future = asyncio.get_running_loop().create_future()
        self._requests[rid] = fut
        self._pending_buffers[rid] = bytearray()
        try:
            if not await self._broadcast({"t": "req", "id": rid, "what": "get", "key": key}):
                raise RuntimeError("no phone connected")
            await asyncio.wait_for(fut, 120)
        except asyncio.TimeoutError as exc:
            self._requests.pop(rid, None)
            raise RuntimeError("the phone did not send the file") from exc
        finally:
            data = self._pending_buffers.pop(rid, bytearray())
        safe = _SAFE_NAME.sub("_", name).strip("._")[:100] or "file"
        target = download_dir() / safe
        target.write_bytes(bytes(data))
        return target

    def _file_frame(self, kind: str, msg: dict, upload: dict) -> tuple | None:
        """Assemble a file pushed by the phone (start / chunks / end)."""
        if kind == "file":
            upload.clear()
            raw_name = str(msg.get("n") or "file")
            name = _SAFE_NAME.sub("_", raw_name).strip("._")[:80] or "file"
            mime = str(msg.get("m") or "application/octet-stream")[:80]
            size = msg.get("s")
            if isinstance(size, bool) or not isinstance(size, int) or not (0 < size <= MAX_FILE_BYTES):
                raise protocol.ProtocolError("invalid file size")
            upload.update({"name": name, "mime": mime, "size": size, "buf": bytearray()})
            return None
        if kind == "fchunk":
            if "size" not in upload:
                raise protocol.ProtocolError("no upload started")
            data = msg.get("d")
            if not isinstance(data, str) or len(data) > 100_000:
                raise protocol.ProtocolError("invalid chunk")
            try:
                raw = base64.b64decode(data, validate=True)
            except ValueError as exc:
                raise protocol.ProtocolError("invalid chunk encoding") from exc
            if len(upload["buf"]) + len(raw) > upload["size"]:
                raise protocol.ProtocolError("file too large")
            upload["buf"].extend(raw)
            return None
        if "size" not in upload:
            raise protocol.ProtocolError("no upload started")
        name, mime = upload["name"], upload["mime"]
        expected, buf = upload["size"], upload["buf"]
        upload.clear()
        if len(buf) != expected:
            raise protocol.ProtocolError("incomplete file")
        target = uploads_dir() / f"{int(time.time())}-{name}"
        target.write_bytes(bytes(buf))
        return ("file", str(target), mime)

    # -- control socket ------------------------------------------------------
    def _close_device_sessions(self, device_id: str) -> int:
        closed = 0
        for writer in list(self._writers.get(device_id, set())):
            with contextlib.suppress(Exception):
                writer.close()
            closed += 1
        return closed

    def _control_command(self, cmd: dict) -> dict:
        name = cmd.get("cmd")
        if name == "pairing":
            return {
                "ok": True,
                "payload": self.pairing_payload(),
                "host": self.config.advertised_host or addresses.primary_ip(),
                "port": int(self.config.port),
                "code": self.pairing.current(),
                "fp": self.fp,
                "server": self.hostname,
                "addresses": addresses.local_addresses(),
                "expires_in": self.pairing.seconds_left(),
            }
        if name == "status":
            return {"ok": True, **self.status()}
        if name == "setting":
            key = cmd.get("key")
            value = cmd.get("value")
            if key != "input_mode":
                return {"ok": False, "error": "unknown setting"}
            if value not in INPUT_MODES:
                return {"ok": False, "error": "invalid input_mode"}
            try:
                self.injector.set_input_mode(value)
            except Exception as exc:
                return {"ok": False, "error": str(exc)}
            self.config.input_mode = value
            with contextlib.suppress(OSError):
                save_config(self.config, self.config_path)
            return {"ok": True, "input_mode": value}
        if name == "revoke":
            device_id = str(cmd.get("id") or "")
            removed = self.devices.remove(device_id)
            closed = self._close_device_sessions(device_id)
            return {"ok": True, "removed": removed, "closed_sessions": closed}
        if name == "revoke_all":
            closed = sum(self._close_device_sessions(did) for did in list(self._writers))
            count = self.devices.clear()
            return {"ok": True, "removed": count, "closed_sessions": closed}
        if name == "rotate_code":
            self.pairing.rotate()
            return {"ok": True, "payload": self.pairing_payload(), "code": self.pairing.current()}
        return {"ok": False, "error": "unknown command"}

    async def _control_phone_command(self, cmd: dict) -> dict:
        name = cmd.get("cmd")
        try:
            if name == "phone_ls":
                files = await self._phone_list(str(cmd.get("kind") or "images"))
                return {"ok": True, "files": files}
            if name == "phone_get":
                path = await self._phone_download(str(cmd.get("key") or ""), str(cmd.get("name") or "file"))
                return {"ok": True, "path": str(path), "size": path.stat().st_size}
            if name == "phone_touch":
                action = str(cmd.get("action") or "tap")
                try:
                    x = float(cmd.get("x", 0.0))
                    y = float(cmd.get("y", 0.0))
                except (TypeError, ValueError):
                    return {"ok": False, "error": "invalid coordinates"}
                if action == "swipe":
                    x2 = float(cmd.get("x2", x))
                    y2 = float(cmd.get("y2", y))
                    reply = await self._ask_phone(
                        "swipe", timeout=6, x=x, y=y, x2=x2, y2=y2, ms=int(cmd.get("ms") or 300)
                    )
                else:
                    reply = await self._ask_phone("tap", timeout=6, x=x, y=y)
                ok = bool(reply.get("ok"))
                return {"ok": ok, "error": "" if ok else (reply.get("reason") or "the phone refused the touch")}
        except Exception as exc:
            return {"ok": False, "error": str(exc)}
        return {"ok": False, "error": "unknown command"}

    async def _handle_control(self, reader: asyncio.StreamReader, writer: asyncio.StreamWriter) -> None:
        try:
            line = await asyncio.wait_for(reader.readline(), timeout=5)
            cmd = json.loads(line.decode("utf-8")) if line else {}
            if not isinstance(cmd, dict):
                cmd = {}
            if cmd.get("cmd") in ("phone_ls", "phone_get", "phone_touch"):
                resp = await self._control_phone_command(cmd)
            else:
                resp = self._control_command(cmd)
        except Exception as exc:
            resp = {"ok": False, "error": str(exc)}
        with contextlib.suppress(Exception):
            writer.write(protocol.encode(resp))
            await writer.drain()
        with contextlib.suppress(Exception):
            writer.close()
            await writer.wait_closed()
