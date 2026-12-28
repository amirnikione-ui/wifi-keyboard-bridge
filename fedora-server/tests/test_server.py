import asyncio
import base64
import hashlib
import hmac
import json
import os
import socket
import ssl
import tempfile
import unittest
from pathlib import Path
from urllib.parse import parse_qs, urlparse

from wkb import keymap, paths, protocol, tls
from wkb.config import Config
from wkb.control import control_request
from wkb.devices import DeviceStore
from wkb.pairing import PairingCode
from wkb.server import BridgeServer


class FakeInjector:
    def __init__(self) -> None:
        self.input_mode = "auto"
        self.backend_name = "fake"
        self.executed: list[tuple] = []
        self.closed = False

    def execute(self, op: tuple) -> None:
        self.executed.append(op)
        if op[0] == "setting":
            self.set_input_mode(op[2])

    def send_text(self, text: str) -> None:
        self.executed.append(("text", text))

    def set_input_mode(self, mode: str) -> None:
        if mode not in ("auto", "ctrl+v", "ctrl+shift+v", "keystrokes"):
            raise ValueError(f"unsupported input mode: {mode}")
        self.input_mode = mode

    def close(self) -> None:
        self.closed = True

    def texts(self) -> str:
        return "".join(op[1] for op in self.executed if op[0] == "text")


def _free_port() -> int:
    import socket

    s = socket.socket()
    s.bind(("127.0.0.1", 0))
    port = s.getsockname()[1]
    s.close()
    return port


class ServerTests(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.old_env = os.environ.get("WKB_CONFIG_DIR")
        os.environ["WKB_CONFIG_DIR"] = self.tmp.name
        self.old_envs = {k: os.environ.get(k) for k in ("WKB_UPLOADS_DIR", "WKB_DOWNLOAD_DIR")}
        os.environ["WKB_UPLOADS_DIR"] = os.path.join(self.tmp.name, "uploads")
        os.environ["WKB_DOWNLOAD_DIR"] = os.path.join(self.tmp.name, "downloads")
        self.hostname = "wkb-test"
        self.cert = Path(self.tmp.name) / "cert.pem"
        self.key = Path(self.tmp.name) / "key.pem"
        tls.ensure_cert(self.cert, self.key, self.hostname, ["127.0.0.1"])
        self.fp = tls.cert_fingerprint(self.cert)
        self.port = _free_port()
        self.cfg = Config(
            port=self.port,
            discovery_port=_free_port(),
            bind_host="127.0.0.1",
            advertised_host="127.0.0.1",
            pairing_ttl_seconds=600,
        )
        self.cfg_path = Path(self.tmp.name) / "config.json"
        self.devices = DeviceStore(Path(self.tmp.name) / "devices.json")
        self.pairing = PairingCode(600)
        self.injector = FakeInjector()
        self.server = BridgeServer(
            self.cfg, self.cfg_path, self.cert, self.key, self.devices, self.pairing, self.injector
        )
        await self.server.start()

    async def asyncTearDown(self):
        await self.server.stop()
        if self.old_env is None:
            os.environ.pop("WKB_CONFIG_DIR", None)
        else:
            os.environ["WKB_CONFIG_DIR"] = self.old_env
        for key, value in self.old_envs.items():
            if value is None:
                os.environ.pop(key, None)
            else:
                os.environ[key] = value
        self.tmp.cleanup()

    # -- helpers -------------------------------------------------------------
    def parse_payload(self, payload: str) -> dict:
        parsed = urlparse(payload)
        self.assertEqual(parsed.scheme, "wkb")
        self.assertEqual(parsed.netloc, "pair")
        q = parse_qs(parsed.query)
        return {k: v[0] for k, v in q.items()}

    def client_ssl_context(self) -> ssl.SSLContext:
        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
        ctx.check_hostname = False
        ctx.verify_mode = ssl.CERT_NONE
        return ctx

    async def open(self, expected_fp: str | None = None):
        reader, writer = await asyncio.open_connection("127.0.0.1", self.port, ssl=self.client_ssl_context())
        ssl_obj = writer.get_extra_info("ssl_object")
        der = ssl_obj.getpeercert(binary_form=True)
        actual = hashlib.sha256(der).hexdigest()
        self.assertEqual(actual, expected_fp or self.fp)
        challenge = await self.read(reader)
        self.assertEqual(challenge["t"], "challenge")
        return reader, writer, base64.b64decode(challenge["nonce"])

    async def read(self, reader) -> dict:
        line = await asyncio.wait_for(reader.readline(), timeout=5)
        self.assertTrue(line, "connection closed unexpectedly")
        return json.loads(line)

    async def send(self, writer, msg: dict) -> None:
        writer.write(protocol.encode(msg))
        await writer.drain()

    async def wait_for(self, predicate, timeout: float = 3.0):
        deadline = asyncio.get_running_loop().time() + timeout
        while asyncio.get_running_loop().time() < deadline:
            if predicate():
                return True
            await asyncio.sleep(0.01)
        return False

    # -- tests ---------------------------------------------------------------
    async def test_pairing_payload_format(self):
        payload = self.server.pairing_payload()
        self.assertTrue(payload.startswith("wkb://pair?"))
        fields = self.parse_payload(payload)
        self.assertEqual(fields["h"], "127.0.0.1")
        self.assertEqual(fields["p"], str(self.port))
        self.assertEqual(fields["f"], self.fp)
        self.assertEqual(fields["c"], self.pairing.current())
        self.assertEqual(len(fields["c"]), 6)

    async def test_discovery_payload(self):
        data = json.loads(self.server.discovery_payload().decode())
        self.assertEqual(data["t"], "wkb")
        self.assertEqual(data["port"], self.port)
        self.assertEqual(data["fp"], self.fp)
        self.assertEqual(data["v"], 1)

    async def test_wrong_code_rejected(self):
        reader, writer, _ = await self.open()
        code = self.pairing.current()
        wrong = "000000" if code != "000000" else "111111"
        await self.send(writer, {"t": "pair", "code": wrong, "name": "Intruder"})
        reply = await self.read(reader)
        self.assertEqual(reply["t"], "error")
        self.assertEqual(reply["code"], "invalid_code")
        self.assertEqual(len(self.devices), 0)
        writer.close()

    async def test_pair_then_authenticate(self):
        reader, writer, _ = await self.open()
        old_code = self.pairing.current()
        await self.send(writer, {"t": "pair", "code": old_code, "name": "Pixel 8"})
        reply = await self.read(reader)
        self.assertEqual(reply["t"], "paired")
        device_id, key = reply["id"], reply["key"]
        self.assertEqual(reply["name"], "Pixel 8")
        self.assertEqual(reply["fp"], self.fp)
        self.assertEqual(reply["server"], socket.gethostname())
        self.assertEqual(len(self.devices), 1)
        # The one-time code is invalidated after a successful pairing.
        self.assertFalse(self.pairing.verify(old_code))
        writer.close()
        await asyncio.sleep(0.05)

        reader, writer, nonce = await self.open()
        proof = hmac.new(base64.b64decode(key), nonce, hashlib.sha256).hexdigest()
        await self.send(writer, {"t": "auth", "id": device_id, "proof": proof})
        reply = await self.read(reader)
        self.assertEqual(reply["t"], "ok")
        self.assertEqual(len(self.server.status()["sessions"]), 1)
        writer.close()
        await asyncio.sleep(0.05)
        self.assertEqual(len(self.server.status()["sessions"]), 0)

    async def test_bad_proof_rejected(self):
        device, key = self.devices.add("Pixel")
        reader, writer, nonce = await self.open()
        await self.send(writer, {"t": "auth", "id": device["id"], "proof": "00" * 32})
        reply = await self.read(reader)
        self.assertEqual(reply["t"], "error")
        self.assertEqual(reply["code"], "auth_failed")
        self.assertEqual(len(self.server.status()["sessions"]), 0)
        writer.close()

    async def _auth(self):
        device, key = self.devices.add("Pixel 8")
        reader, writer, nonce = await self.open()
        proof = hmac.new(base64.b64decode(key), nonce, hashlib.sha256).hexdigest()
        await self.send(writer, {"t": "auth", "id": device["id"], "proof": proof})
        reply = await self.read(reader)
        self.assertEqual(reply["t"], "ok")
        return reader, writer

    async def test_text_backspace_and_keys(self):
        reader, writer = await self._auth()
        await self.send(writer, {"t": "text", "s": "سلام "})
        self.assertTrue(await self.wait_for(lambda: self.injector.executed), "text was not injected")
        self.assertEqual(self.injector.executed[-1], ("text", "سلام "))

        await self.send(writer, {"t": "back", "n": 3})
        self.assertTrue(await self.wait_for(lambda: ("back", 3) in self.injector.executed))

        await self.send(writer, {"t": "key", "k": "enter"})
        self.assertTrue(await self.wait_for(lambda: ("key", keymap.KEY_ENTER, ()) in self.injector.executed))

        await self.send(writer, {"t": "key", "k": "a", "m": ["ctrl"]})
        self.assertTrue(
            await self.wait_for(
                lambda: ("key", keymap.KEY_A, (keymap.KEY_LEFTCTRL,)) in self.injector.executed
            )
        )

        await self.send(writer, {"t": "ping"})
        self.assertEqual((await self.read(reader))["t"], "pong")
        writer.close()

    async def test_mouse_ops(self):
        reader, writer = await self._auth()
        await self.send(writer, {"t": "move", "dx": 5, "dy": -3})
        await self.send(writer, {"t": "click", "b": "left"})
        await self.send(writer, {"t": "button", "b": "right", "down": True})
        await self.send(writer, {"t": "scroll", "dy": 2})
        self.assertTrue(await self.wait_for(lambda: ("click", "left") in self.injector.executed))
        executed = self.injector.executed
        self.assertIn(("move", 5, -3), executed)
        self.assertIn(("button", "right", True), executed)
        self.assertIn(("scroll", 2, 0), executed)
        await self.send(writer, {"t": "click", "b": "thumb"})
        reply = await self.read(reader)
        self.assertEqual(reply["code"], "bad_request")
        writer.close()

    async def test_file_upload_reaches_injector(self):
        reader, writer = await self._auth()
        payload = b"\x89PNG\r\n\x1a\n" + bytes(range(256)) * 8
        await self.send(writer, {"t": "file", "n": "screen shot.png", "m": "image/png", "s": len(payload)})
        await self.send(writer, {"t": "fchunk", "d": base64.b64encode(payload[:1024]).decode()})
        await self.send(writer, {"t": "fchunk", "d": base64.b64encode(payload[1024:]).decode()})
        await self.send(writer, {"t": "fend"})
        self.assertTrue(
            await self.wait_for(lambda: any(op[0] == "file" for op in self.injector.executed)),
            "file op was not delivered",
        )
        op = next(op for op in self.injector.executed if op[0] == "file")
        self.assertEqual(op[2], "image/png")
        path = Path(op[1])
        self.assertEqual(path.read_bytes(), payload)
        self.assertTrue(path.name.endswith("-screen_shot.png"))
        path.unlink()
        writer.close()

    async def test_incomplete_file_upload_is_rejected(self):
        reader, writer = await self._auth()
        await self.send(writer, {"t": "file", "n": "a.bin", "m": "application/octet-stream", "s": 10})
        await self.send(writer, {"t": "fchunk", "d": base64.b64encode(b"12345").decode()})
        await self.send(writer, {"t": "fend"})
        reply = await self.read(reader)
        self.assertEqual(reply["code"], "bad_request")
        self.assertFalse(any(op[0] == "file" for op in self.injector.executed))
        writer.close()

    TINY_JPEG_B64 = (
        "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDABsSFBcUERsXFhceHBsgKEIrKCUlKFE6PTBCYFVlZF9VXVtqeJmBanGQc1tdhbWGkJ6jq62rZ4C8ybqmx5moq6T/"
        "2wBDARweHigjKE4rK06kbl1upKSkpKSkpKSkpKSkpKSkpKSkpKSkpKSkpKSkpKSkpKSkpKSkpKSkpKSkpKSkpKT/wAARCAAEAAQDASIAAhEBAxEB/8QA"
        "HwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2Jy"
        "ggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5"
        "usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQD"
        "BAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVm"
        "Z2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/"
        "9oADAMBAAIRAxEAPwDnqKKKok//2Q=="
    )

    async def test_screen_frame_is_stored(self):
        reader, writer = await self._auth()
        await self.send(writer, {"t": "screen", "w": 4, "h": 4, "d": self.TINY_JPEG_B64})
        self.assertTrue(await self.wait_for(lambda: self.server.status()["screen"]["ts"] > 0))
        screen = self.server.status()["screen"]
        self.assertEqual((screen["w"], screen["h"]), (4, 4))
        data = Path(screen["jpeg"]).read_bytes()
        self.assertTrue(data.startswith(b"\xff\xd8"), "stored frame is not a JPEG")
        self.assertNotEqual(screen["png"], "", "no viewable PNG was produced")
        writer.close()

    async def test_phone_info_and_file_requests(self):
        reader, writer = await self._auth()
        await self.send(
            writer,
            {"t": "info", "model": "Pixel 8", "android": "15", "battery": 77, "charging": True, "free": 1, "total": 2},
        )
        self.assertTrue(await self.wait_for(lambda: self.server.status()["phone"].get("model") == "Pixel 8"))
        self.assertTrue(self.server.status()["phone"]["charging"])

        # list request: the server asks the phone, the phone answers
        listing = asyncio.create_task(asyncio.to_thread(control_request, {"cmd": "phone_ls", "kind": "images"}))
        request = await self.read(reader)
        self.assertEqual(request["t"], "req")
        self.assertEqual(request["what"], "ls")
        self.assertEqual(request["kind"], "images")
        await self.send(
            writer,
            {"t": "res", "id": request["id"], "files": [{"name": "a.jpg", "size": 3, "key": "content://x/1"}]},
        )
        reply = await listing
        self.assertTrue(reply["ok"])
        self.assertEqual(reply["files"][0]["name"], "a.jpg")

        # download request: the phone streams the bytes
        download = asyncio.create_task(
            asyncio.to_thread(control_request, {"cmd": "phone_get", "key": "content://x/1", "name": "a.jpg"})
        )
        request = await self.read(reader)
        self.assertEqual(request["what"], "get")
        await self.send(writer, {"t": "fdata", "id": request["id"], "d": base64.b64encode(b"JPEGDATA").decode()})
        await self.send(writer, {"t": "rend", "id": request["id"]})
        reply = await download
        self.assertTrue(reply["ok"], reply)
        self.assertEqual(Path(reply["path"]).name, "a.jpg")
        self.assertEqual(Path(reply["path"]).read_bytes(), b"JPEGDATA")
        writer.close()

    async def test_voice_frames_are_transcribed_and_typed(self):
        from unittest import mock

        pcm = b"\x00\x01" * 1600
        with mock.patch("wkb.asr.transcribe", return_value="سلام دنیا") as transcribe:
            reader, writer = await self._auth()
            await self.send(writer, {"t": "voice", "state": "start"})
            await self.send(writer, {"t": "vpcm", "d": base64.b64encode(pcm[:1000]).decode()})
            await self.send(writer, {"t": "vpcm", "d": base64.b64encode(pcm[1000:]).decode()})
            await self.send(writer, {"t": "voice", "state": "stop"})
            reply = await self.read(reader)
            self.assertEqual(reply["t"], "heard")
            self.assertEqual(reply["text"], "سلام دنیا")
            transcribe.assert_called_once_with(pcm)
        self.assertTrue(await self.wait_for(lambda: "سلام دنیا" in self.injector.texts()))
        writer.close()

    async def test_voice_failure_reports_back(self):
        from unittest import mock

        with mock.patch("wkb.asr.transcribe", side_effect=RuntimeError("model missing")):
            reader, writer = await self._auth()
            await self.send(writer, {"t": "voice", "state": "start"})
            await self.send(writer, {"t": "vpcm", "d": base64.b64encode(b"\x00\x01" * 100).decode()})
            await self.send(writer, {"t": "voice", "state": "stop"})
            reply = await self.read(reader)
            self.assertEqual(reply["t"], "heard")
            self.assertEqual(reply["text"], "")
            self.assertIn("model missing", reply["error"])
        self.assertEqual(self.injector.texts(), "")
        writer.close()

    async def test_voice_asr_module_parses_cli_output(self):
        import sys
        from unittest import mock

        from wkb import asr

        out = '[{"text": "سلام", "start": 0.0, "end": 0.4}]\n[{"text": "دنیا", "start": 0.4, "end": 0.9}]\n'.encode()
        done = mock.Mock(returncode=0, stdout=out, stderr=b"")
        with (
            mock.patch.object(asr, "cli_path", return_value=Path("/usr/bin/true")),
            mock.patch.object(asr, "ensure_models", return_value=(Path("/m.tzf"), Path("/v.onnx"))),
            mock.patch.object(asr.subprocess, "run", return_value=done) as run,
        ):
            self.assertEqual(asr.transcribe(b"\x00\x00" * 100), "سلام دنیا")
        argv = run.call_args.args[0]
        self.assertEqual(argv[3], "fa")
        self.assertTrue(argv[4].endswith(".pcm"))

        done = mock.Mock(returncode=2, stdout=b"", stderr=b"model load failed: bad file")
        with (
            mock.patch.object(asr, "cli_path", return_value=Path("/usr/bin/true")),
            mock.patch.object(asr, "ensure_models", return_value=(Path("/m.tzf"), Path("/v.onnx"))),
            mock.patch.object(asr.subprocess, "run", return_value=done),
        ):
            with self.assertRaises(asr.AsrError):
                asr.transcribe(b"\x00\x00" * 100)

    async def test_phone_touch_requests(self):
        reader, writer = await self._auth()
        task = asyncio.create_task(
            asyncio.to_thread(control_request, {"cmd": "phone_touch", "action": "tap", "x": 0.5, "y": 0.25})
        )
        request = await self.read(reader)
        self.assertEqual((request["t"], request["what"]), ("req", "tap"))
        self.assertAlmostEqual(request["x"], 0.5)
        self.assertAlmostEqual(request["y"], 0.25)
        await self.send(writer, {"t": "res", "id": request["id"], "ok": True, "reason": ""})
        reply = await task
        self.assertTrue(reply["ok"], reply)

        task = asyncio.create_task(
            asyncio.to_thread(
                control_request,
                {"cmd": "phone_touch", "action": "swipe", "x": 0.1, "y": 0.2, "x2": 0.6, "y2": 0.7, "ms": 250},
            )
        )
        request = await self.read(reader)
        self.assertEqual(request["what"], "swipe")
        self.assertAlmostEqual(request["x2"], 0.6)
        await self.send(
            writer, {"t": "res", "id": request["id"], "ok": False, "reason": "accessibility service is off"}
        )
        reply = await task
        self.assertFalse(reply["ok"])
        self.assertIn("accessibility", reply["error"])
        writer.close()

    async def test_rapid_typing_is_coalesced(self):
        reader, writer = await self._auth()
        for ch in "hello world":
            await self.send(writer, {"t": "text", "s": ch})
        await self.send(writer, {"t": "ping"})
        self.assertEqual((await self.read(reader))["t"], "pong")
        self.assertTrue(await self.wait_for(lambda: self.injector.texts() == "hello world"))
        # coalescing should turn 11 keystrokes into far fewer clipboard pastes
        text_ops = [op for op in self.injector.executed if op[0] == "text"]
        self.assertLessEqual(len(text_ops), 3)
        writer.close()

    async def test_setting_updates_input_mode(self):
        reader, writer = await self._auth()
        await self.send(writer, {"t": "setting", "key": "input_mode", "value": "ctrl+shift+v"})
        self.assertTrue(await self.wait_for(lambda: self.injector.input_mode == "ctrl+shift+v"))
        self.assertEqual(self.cfg.input_mode, "ctrl+shift+v")
        writer.close()

    async def test_malformed_messages_do_not_kill_session(self):
        reader, writer = await self._auth()
        writer.write(b"this is not json\n")
        await writer.drain()
        reply = await self.read(reader)
        self.assertEqual(reply["t"], "error")
        await self.send(writer, {"t": "key", "k": "evil-key"})
        reply = await self.read(reader)
        self.assertEqual(reply["t"], "error")
        await self.send(writer, {"t": "text", "s": "still alive"})
        self.assertTrue(await self.wait_for(lambda: self.injector.texts() == "still alive"))
        writer.close()

    async def test_control_socket_pairing_and_status(self):
        reply = await asyncio.to_thread(control_request, {"cmd": "pairing"})
        self.assertTrue(reply["ok"])
        self.assertEqual(reply["code"], self.pairing.current())
        self.assertTrue(reply["payload"].startswith("wkb://pair?"))
        status = await asyncio.to_thread(control_request, {"cmd": "status"})
        self.assertTrue(status["ok"])
        self.assertTrue(status["running"])
        self.assertEqual(status["port"], self.port)

    async def test_control_socket_revoke_closes_session(self):
        reader, writer = await self._auth()
        await self.send(writer, {"t": "ping"})
        await self.read(reader)
        status = await asyncio.to_thread(control_request, {"cmd": "status"})
        self.assertEqual(len(status["sessions"]), 1)
        device_id = status["sessions"][0]["device_id"]
        revoke = await asyncio.to_thread(control_request, {"cmd": "revoke", "id": device_id})
        self.assertTrue(revoke["ok"])
        self.assertTrue(revoke["removed"])
        self.assertEqual(revoke["closed_sessions"], 1)
        self.assertEqual(len(self.devices), 0)
        line = await asyncio.wait_for(reader.readline(), timeout=2)
        self.assertEqual(line, b"")
        writer.close()

    async def test_control_socket_revoke_all(self):
        _reader, writer = await self._auth()
        reply = await asyncio.to_thread(control_request, {"cmd": "revoke_all"})
        self.assertTrue(reply["ok"])
        self.assertEqual(reply["removed"], 1)
        self.assertEqual(reply["closed_sessions"], 1)
        self.assertEqual(len(self.devices), 0)
        writer.close()

    async def test_control_setting(self):
        reply = await asyncio.to_thread(control_request, {"cmd": "setting", "key": "input_mode", "value": "keystrokes"})
        self.assertTrue(reply["ok"])
        self.assertEqual(self.injector.input_mode, "keystrokes")
        bad = await asyncio.to_thread(control_request, {"cmd": "setting", "key": "input_mode", "value": "bogus"})
        self.assertFalse(bad["ok"])

    async def test_unauthenticated_connection_gets_no_input(self):
        reader, writer, _ = await self.open()
        await self.send(writer, {"t": "text", "s": "should not be injected"})
        reply = await self.read(reader)
        self.assertEqual(reply["t"], "error")
        line = await asyncio.wait_for(reader.readline(), timeout=3)
        self.assertEqual(line, b"")  # connection closed, nothing was injected
        self.assertEqual(self.injector.executed, [])
        writer.close()


if __name__ == "__main__":
    unittest.main()
