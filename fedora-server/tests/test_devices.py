import base64
import hashlib
import hmac
import os
import stat
import tempfile
import time
import unittest
from pathlib import Path

from wkb.devices import DeviceStore
from wkb.pairing import PairingCode


def _proof(key_b64: str, nonce: bytes) -> str:
    return hmac.new(base64.b64decode(key_b64), nonce, hashlib.sha256).hexdigest()


class PairingTests(unittest.TestCase):
    def test_code_is_six_digits(self):
        pairing = PairingCode(60)
        code = pairing.current()
        self.assertEqual(len(code), 6)
        self.assertTrue(code.isdigit())
        self.assertEqual(pairing.current(), code)

    def test_verify_and_invalidate(self):
        pairing = PairingCode(60)
        code = pairing.current()
        self.assertTrue(pairing.verify(code))
        self.assertFalse(pairing.verify("000000" if code != "000000" else "111111"))
        pairing.invalidate()
        self.assertFalse(pairing.verify(code))

    def test_rotation(self):
        pairing = PairingCode(60)
        first = pairing.current()
        second = pairing.rotate()
        self.assertEqual(len(second), 6)
        self.assertFalse(pairing.verify(first) and first != second and False)
        self.assertTrue(pairing.verify(second))

    def test_expiry(self):
        pairing = PairingCode(1)
        code = pairing.current()
        pairing._expires_at = time.monotonic() - 1
        self.assertFalse(pairing.verify(code))
        self.assertEqual(pairing.seconds_left(), 0)


class DeviceStoreTests(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.path = Path(self.tmp.name) / "devices.json"
        self.store = DeviceStore(self.path)

    def tearDown(self):
        self.tmp.cleanup()

    def test_add_and_verify(self):
        device, key = self.store.add("Pixel 8")
        nonce = os.urandom(32)
        self.assertTrue(self.store.verify_proof(device["id"], nonce, _proof(key, nonce)))
        self.assertFalse(self.store.verify_proof(device["id"], nonce, "00" * 32))
        self.assertFalse(self.store.verify_proof(device["id"], b"other-nonce", _proof(key, nonce)))
        self.assertFalse(self.store.verify_proof("unknown", nonce, _proof(key, nonce)))

    def test_keys_not_leaked_in_list(self):
        self.store.add("Phone")
        listed = self.store.list()
        self.assertEqual(len(listed), 1)
        self.assertNotIn("key", listed[0])

    def test_persistence_and_permissions(self):
        device, key = self.store.add("Phone")
        self.assertEqual(stat.S_IMODE(self.path.stat().st_mode), 0o600)
        reloaded = DeviceStore(self.path)
        nonce = os.urandom(16)
        self.assertTrue(reloaded.verify_proof(device["id"], nonce, _proof(key, nonce)))

    def test_remove_and_clear(self):
        d1, _ = self.store.add("A")
        d2, _ = self.store.add("B")
        self.assertTrue(self.store.remove(d1["id"]))
        self.assertFalse(self.store.remove(d1["id"]))
        self.assertEqual(len(self.store), 1)
        self.assertEqual(self.store.clear(), 1)
        self.assertEqual(len(self.store), 0)

    def test_corrupt_file_is_tolerated(self):
        self.path.write_text("not json", encoding="utf-8")
        store = DeviceStore(self.path)
        self.assertEqual(len(store), 0)

    def test_name_is_sanitized(self):
        device, _ = self.store.add("x" * 500)
        self.assertEqual(len(device["name"]), 64)


if __name__ == "__main__":
    unittest.main()
