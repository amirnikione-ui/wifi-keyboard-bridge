"""Minimal, dependency-free QR Code encoder (byte mode, ECC level M, versions 1-15).

Used to render the pairing QR code directly inside a terminal or to a PNG/SVG
file without requiring `qrencode` or any third party Python package.
"""

from __future__ import annotations

import zlib

# --- GF(256) arithmetic (primitive polynomial 0x11D) -------------------------

_EXP = [0] * 512
_LOG = [0] * 256
_x = 1
for _i in range(255):
    _EXP[_i] = _x
    _LOG[_x] = _i
    _x <<= 1
    if _x & 0x100:
        _x ^= 0x11D
for _i in range(255, 512):
    _EXP[_i] = _EXP[_i - 255]


def _gf_mul(a: int, b: int) -> int:
    if a == 0 or b == 0:
        return 0
    return _EXP[_LOG[a] + _LOG[b]]


def _rs_generator(degree: int) -> list[int]:
    poly = [1]
    for i in range(degree):
        nxt = [0] * (len(poly) + 1)
        root = _EXP[i]
        for j, c in enumerate(poly):
            nxt[j] ^= c
            nxt[j + 1] ^= _gf_mul(c, root)
        poly = nxt
    return poly


def _rs_encode(data: list[int], ec_len: int) -> list[int]:
    gen = _rs_generator(ec_len)
    rem = [0] * ec_len
    for byte in data:
        factor = byte ^ rem[0]
        rem = rem[1:] + [0]
        if factor:
            for i in range(ec_len):
                rem[i] ^= _gf_mul(gen[i + 1], factor)
    return rem


# --- Version tables for ECC level M ------------------------------------------
# Each entry: (total data codewords, ec codewords per block, [(block_count, data_cw), ...])
_LEVEL_M: dict[int, tuple[int, list[tuple[int, int]]]] = {
    # version: (ec_per_block, [(count, data_codewords_per_block), ...])
    1: (10, [(1, 16)]),
    2: (16, [(1, 28)]),
    3: (26, [(1, 44)]),
    4: (18, [(2, 32)]),
    5: (24, [(2, 43)]),
    6: (16, [(4, 27)]),
    7: (18, [(4, 31)]),
    8: (22, [(2, 38), (2, 39)]),
    9: (22, [(3, 36), (2, 37)]),
    10: (26, [(4, 43), (1, 44)]),
    11: (30, [(1, 50), (4, 51)]),
    12: (22, [(6, 36), (2, 37)]),
    13: (22, [(8, 37), (1, 38)]),
    14: (24, [(4, 40), (5, 41)]),
    15: (24, [(5, 41), (5, 42)]),
}

_ALIGN: dict[int, list[int]] = {
    1: [],
    2: [6, 18],
    3: [6, 22],
    4: [6, 26],
    5: [6, 30],
    6: [6, 34],
    7: [6, 22, 38],
    8: [6, 24, 42],
    9: [6, 26, 46],
    10: [6, 28, 50],
    11: [6, 30, 54],
    12: [6, 32, 58],
    13: [6, 34, 62],
    14: [6, 26, 46, 66],
    15: [6, 26, 48, 70],
}


def _data_capacity(version: int) -> int:
    _, groups = _LEVEL_M[version]
    return sum(count * data for count, data in groups)


def _char_count_bits(version: int) -> int:
    return 8 if version <= 9 else 16


def _choose_version(payload_len: int) -> int:
    for v in range(1, 16):
        bits = _data_capacity(v) * 8
        overhead = 4 + _char_count_bits(v)
        if payload_len * 8 <= bits - overhead:
            return v
    raise ValueError("payload too large for QR versions 1-15")


def _bch(value: int, poly: int, bits: int) -> int:
    rem = value << (bits - 1)
    poly_deg = poly.bit_length()
    for _ in range(bits):
        if rem.bit_length() >= poly_deg:
            rem ^= poly << (rem.bit_length() - poly_deg)
    return rem


def _format_bits(mask: int) -> int:
    data = (0b00 << 3) | mask  # ECC level M = 00
    rem = data << 10
    for i in range(14, 9, -1):
        if rem & (1 << i):
            rem ^= 0x537 << (i - 10)
    return ((data << 10) | rem) ^ 0x5412


def _version_bits(version: int) -> int:
    rem = version << 12
    for i in range(17, 11, -1):
        if rem & (1 << i):
            rem ^= 0x1F25 << (i - 12)
    return (version << 12) | rem


# --- Bit stream ---------------------------------------------------------------


class _Bits:
    def __init__(self) -> None:
        self.bits: list[int] = []

    def put(self, value: int, length: int) -> None:
        for i in range(length - 1, -1, -1):
            self.bits.append((value >> i) & 1)


def _encode_data(payload: bytes, version: int) -> list[int]:
    bits = _Bits()
    bits.put(0b0100, 4)  # byte mode
    bits.put(len(payload), _char_count_bits(version))
    for b in payload:
        bits.put(b, 8)
    capacity = _data_capacity(version) * 8
    bits.put(0, min(4, capacity - len(bits.bits)))
    while len(bits.bits) % 8:
        bits.bits.append(0)
    pad = [0xEC, 0x11]
    i = 0
    while len(bits.bits) < capacity:
        bits.put(pad[i % 2], 8)
        i += 1
    out = []
    for i in range(0, len(bits.bits), 8):
        byte = 0
        for b in bits.bits[i : i + 8]:
            byte = (byte << 1) | b
        out.append(byte)
    return out


def _interleave(data: list[int], version: int) -> list[int]:
    ec_len, groups = _LEVEL_M[version]
    blocks: list[list[int]] = []
    pos = 0
    for count, size in groups:
        for _ in range(count):
            blocks.append(data[pos : pos + size])
            pos += size
    ec_blocks = [_rs_encode(b, ec_len) for b in blocks]
    result: list[int] = []
    max_len = max(len(b) for b in blocks)
    for i in range(max_len):
        for b in blocks:
            if i < len(b):
                result.append(b[i])
    for i in range(ec_len):
        for b in ec_blocks:
            result.append(b[i])
    return result


class _Matrix:
    def __init__(self, size: int) -> None:
        self.size = size
        self.modules = [[0] * size for _ in range(size)]
        self.function = [[False] * size for _ in range(size)]

    def set_function(self, x: int, y: int, dark: bool) -> None:
        if 0 <= x < self.size and 0 <= y < self.size:
            self.modules[y][x] = 1 if dark else 0
            self.function[y][x] = True

    def draw_finder(self, cx: int, cy: int) -> None:
        for dy in range(-4, 5):
            for dx in range(-4, 5):
                x, y = cx + dx, cy + dy
                if not (0 <= x < self.size and 0 <= y < self.size):
                    continue
                dist = max(abs(dx), abs(dy))
                dark = dist != 2 and dist != 4
                self.set_function(x, y, dark)

    def draw_alignment(self, cx: int, cy: int) -> None:
        for dy in range(-2, 3):
            for dx in range(-2, 3):
                self.set_function(cx + dx, cy + dy, max(abs(dx), abs(dy)) != 1)

    def draw_format(self, mask: int) -> None:
        bits = _format_bits(mask)
        size = self.size
        for i in range(6):
            self.set_function(8, i, (bits >> i) & 1 == 1)
        self.set_function(8, 7, (bits >> 6) & 1 == 1)
        self.set_function(8, 8, (bits >> 7) & 1 == 1)
        self.set_function(7, 8, (bits >> 8) & 1 == 1)
        for i in range(9, 15):
            self.set_function(14 - i, 8, (bits >> i) & 1 == 1)
        for i in range(8):
            self.set_function(size - 1 - i, 8, (bits >> i) & 1 == 1)
        for i in range(8, 15):
            self.set_function(8, size - 15 + i, (bits >> i) & 1 == 1)
        self.set_function(8, size - 8, True)

    def draw_version(self, version: int) -> None:
        if version < 7:
            return
        bits = _version_bits(version)
        for i in range(18):
            bit = (bits >> i) & 1 == 1
            a = self.size - 11 + i % 3
            b = i // 3
            self.set_function(a, b, bit)
            self.set_function(b, a, bit)


def _build_matrix(payload: bytes, version: int) -> tuple[list[list[int]], list[list[bool]]]:
    size = version * 4 + 17
    m = _Matrix(size)

    # finders + separators + timing
    m.draw_finder(3, 3)
    m.draw_finder(size - 4, 3)
    m.draw_finder(3, size - 4)
    for i in range(size):
        if not m.function[6][i]:
            m.set_function(i, 6, i % 2 == 0)
        if not m.function[i][6]:
            m.set_function(6, i, i % 2 == 0)

    # alignment patterns (all centre combinations except the three that
    # collide with finder patterns; patterns centred on the timing lines are
    # drawn and overwrite it, as the spec requires)
    centers = _ALIGN[version]
    canvas = size - 7
    for cy in centers:
        for cx in centers:
            if (cx == 6 and cy == 6) or (cx == 6 and cy == canvas) or (cx == canvas and cy == 6):
                continue
            m.draw_alignment(cx, cy)

    m.draw_format(0)  # reserve format areas; real bits drawn later
    m.draw_version(version)

    codewords = _interleave(_encode_data(payload, version), version)
    bits: list[int] = []
    for cw in codewords:
        for i in range(7, -1, -1):
            bits.append((cw >> i) & 1)

    idx = 0
    col = size - 1
    upward = True
    while col > 0:
        if col == 6:
            col -= 1
        rows = range(size - 1, -1, -1) if upward else range(size)
        for row in rows:
            for c in (col, col - 1):
                if not m.function[row][c]:
                    m.modules[row][c] = bits[idx] if idx < len(bits) else 0
                    idx += 1
        col -= 2
        upward = not upward
    return m.modules, m.function


def _mask_condition(mask: int, x: int, y: int) -> bool:
    return [
        (x + y) % 2 == 0,
        y % 2 == 0,
        x % 3 == 0,
        (x + y) % 3 == 0,
        (y // 2 + x // 3) % 2 == 0,
        (x * y) % 2 + (x * y) % 3 == 0,
        ((x * y) % 2 + (x * y) % 3) % 2 == 0,
        ((x + y) % 2 + (x * y) % 3) % 2 == 0,
    ][mask]


def _apply_mask(modules: list[list[int]], function: list[list[bool]], mask: int) -> list[list[int]]:
    size = len(modules)
    out = [row[:] for row in modules]
    for y in range(size):
        for x in range(size):
            if not function[y][x] and _mask_condition(mask, x, y):
                out[y][x] ^= 1
    return out


def _penalty(modules: list[list[int]]) -> int:
    size = len(modules)
    score = 0
    # rule 1: runs of five or more same-colour modules
    for line in list(modules) + [[modules[y][x] for y in range(size)] for x in range(size)]:
        run = 1
        for i in range(1, size):
            if line[i] == line[i - 1]:
                run += 1
            else:
                if run >= 5:
                    score += run - 2
                run = 1
        if run >= 5:
            score += run - 2
    # rule 2: 2x2 blocks
    for y in range(size - 1):
        for x in range(size - 1):
            v = modules[y][x]
            if v == modules[y][x + 1] == modules[y + 1][x] == modules[y + 1][x + 1]:
                score += 3
    # rule 3: finder-like patterns
    p1 = [1, 0, 1, 1, 1, 0, 1, 0, 0, 0, 0]
    p2 = [0, 0, 0, 0, 1, 0, 1, 1, 1, 0, 1]
    for line in list(modules) + [[modules[y][x] for y in range(size)] for x in range(size)]:
        for i in range(size - 10):
            seg = line[i : i + 11]
            if seg == p1 or seg == p2:
                score += 40
    # rule 4: balance
    dark = sum(sum(row) for row in modules)
    total = size * size
    pct = dark * 100 / total
    k = int(abs(pct - 50) // 5)
    score += k * 10
    return score


def encode(data: str | bytes, ecc: str = "M") -> list[list[int]]:
    """Return a QR module matrix (True/1 = dark) for the given payload (ECC level M)."""
    if ecc != "M":
        raise ValueError("only ECC level M is supported")
    payload = data.encode("utf-8") if isinstance(data, str) else data
    version = _choose_version(len(payload))
    base, function = _build_matrix(payload, version)
    best: list[list[int]] | None = None
    best_score = 10**9
    best_mask = 0
    for mask in range(8):
        candidate = _apply_mask(base, function, mask)
        size = len(candidate)
        bits = _format_bits(mask)
        # write format bits into the candidate
        coords1 = [(8, i) for i in range(6)] + [(8, 7), (8, 8), (7, 8)] + [(14 - i, 8) for i in range(9, 15)]
        for i, (x, y) in enumerate(coords1):
            candidate[y][x] = (bits >> i) & 1
        coords2 = [(size - 1 - i, 8) for i in range(8)] + [(8, size - 15 + i) for i in range(8, 15)]
        for j, (x, y) in enumerate(coords2):
            candidate[y][x] = (bits >> j) & 1
        candidate[size - 8][8] = 1
        score = _penalty(candidate)
        if score < best_score:
            best_score = score
            best = candidate
            best_mask = mask
    assert best is not None
    _ = best_mask
    return best


# --- Renderers ----------------------------------------------------------------


def matrix_size(matrix: list[list[int]]) -> int:
    return len(matrix)


def _pad(matrix: list[list[int]], border: int = 4) -> list[list[int]]:
    size = len(matrix)
    full = size + border * 2
    out = [[0] * full for _ in range(full)]
    for y in range(size):
        for x in range(size):
            out[y + border][x + border] = matrix[y][x]
    return out


def render_ansi(matrix: list[list[int]], border: int = 2) -> str:
    """Render using half-block characters with explicit black/white colours.

    Two vertical modules share one terminal line, so the result stays compact
    and scannable regardless of the terminal's own colour scheme.
    """
    padded = _pad(matrix, border)
    if len(padded) % 2:
        padded.append([0] * len(padded))
    lines = []
    white = "\x1b[48;5;255m"
    black = "\x1b[48;5;16m"
    reset = "\x1b[0m"
    for y in range(0, len(padded), 2):
        row_top = padded[y]
        row_bottom = padded[y + 1]
        line = []
        prev = None
        for x in range(len(row_top)):
            bg = white if row_top[x] == 0 else black
            fg = white if row_bottom[x] == 0 else black
            if prev is not None and bg != prev:
                line.append(reset)
            prev = bg
            line.append(bg + fg + "\u2580")
        line.append(reset)
        lines.append("".join(line))
    return "\n".join(lines)


def render_svg(matrix: list[list[int]], border: int = 4, scale: int = 8) -> str:
    padded = _pad(matrix, border)
    n = len(padded)
    rects = []
    for y, row in enumerate(padded):
        x = 0
        while x < n:
            if row[x]:
                start = x
                while x < n and row[x]:
                    x += 1
                rects.append(f'<rect x="{start}" y="{y}" width="{x - start}" height="1"/>')
            else:
                x += 1
    return (
        f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {n} {n}" '
        f'width="{n * scale}" height="{n * scale}" shape-rendering="crispEdges">'
        f'<rect width="{n}" height="{n}" fill="#fff"/><g fill="#000">'
        + "".join(rects)
        + "</g></svg>"
    )


def render_png(matrix: list[list[int]], path: str, border: int = 4, scale: int = 8) -> None:
    padded = _pad(matrix, border)
    n = len(padded) * scale
    rows = bytearray()
    for row in padded:
        line = bytearray([0])  # filter type 0
        for v in row:
            b = 0 if v else 255
            line.extend([b] * scale)
        for _ in range(scale):
            rows.extend(line)
    raw = bytes(rows)

    def chunk(tag: bytes, data: bytes) -> bytes:
        import struct

        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    import struct

    png = b"\x89PNG\r\n\x1a\n"
    png += chunk(b"IHDR", struct.pack(">IIBBBBB", n, n, 8, 0, 0, 0, 0))
    png += chunk(b"IDAT", zlib.compress(raw, 9))
    png += chunk(b"IEND", b"")
    with open(path, "wb") as fh:
        fh.write(png)
