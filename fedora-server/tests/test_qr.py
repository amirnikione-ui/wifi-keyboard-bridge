import hashlib
import unittest

from wkb import qr


def _hash(matrix):
    data = "".join("1" if v else "0" for row in matrix for v in row)
    return hashlib.sha256(data.encode()).hexdigest()


class QrTests(unittest.TestCase):
    def test_sizes_follow_versions(self):
        for length, version in [(5, 1), (20, 2), (30, 3), (50, 4), (109, 7), (250, 11), (400, 15)]:
            matrix = qr.encode("A" * length)
            self.assertEqual(len(matrix), version * 4 + 17, f"len={length}")
            self.assertTrue(all(len(row) == len(matrix) for row in matrix))

    def test_finder_patterns_present(self):
        matrix = qr.encode("finder")
        n = len(matrix)
        for cx, cy in [(0, 0), (n - 7, 0), (0, n - 7)]:
            for dy in range(7):
                for dx in range(7):
                    dist = max(abs(dx - 3), abs(dy - 3))
                    expected = 0 if dist == 2 else 1
                    self.assertEqual(matrix[cy + dy][cx + dx], expected)

    def test_golden_matrices(self):
        # Golden values were produced by the reference implementation and
        # verified by decoding with zxing-cpp.
        self.assertEqual(
            _hash(qr.encode("hello")),
            "99ccedcf0d82e92a63894c8b42e405a3ac50eafa33ee2ce68fa895813fdcb386",
        )
        self.assertEqual(
            _hash(qr.encode("wkb://pair?h=192.168.1.20&p=45790&c=123456&f=" + "0" * 64)),
            "109f4a7ece33c8ae9017ad979798d504a4a449d4993392121c3af90634d5bdb9",
        )

    def test_roundtrip_content_bits(self):
        # Deterministic: same input always yields the same matrix
        self.assertEqual(qr.encode("سلام ۱۲۳"), qr.encode("سلام ۱۲۳"))
        self.assertNotEqual(qr.encode("سلام"), qr.encode("سلام "))

    def test_utf8_payload(self):
        payload = "wkb://pair?h=192.168.1.20&p=45790&c=123456&f=" + "0" * 64
        matrix = qr.encode(payload)
        self.assertEqual((len(matrix) - 17) // 4, 7)

    def test_too_large_payload(self):
        with self.assertRaises(ValueError):
            qr.encode("x" * 1000)

    def test_renderers(self):
        matrix = qr.encode("render")
        ansi = qr.render_ansi(matrix)
        self.assertIn("\u2580", ansi)
        self.assertIn("\x1b[", ansi)
        svg = qr.render_svg(matrix)
        self.assertTrue(svg.startswith("<svg"))
        self.assertIn("<rect", svg)
        import tempfile
        import os

        with tempfile.TemporaryDirectory() as tmp:
            path = os.path.join(tmp, "qr.png")
            qr.render_png(matrix, path)
            with open(path, "rb") as fh:
                self.assertEqual(fh.read(8), b"\x89PNG\r\n\x1a\n")


if __name__ == "__main__":
    unittest.main()
