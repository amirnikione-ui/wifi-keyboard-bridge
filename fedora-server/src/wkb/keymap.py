"""Linux evdev key codes and helpers for the virtual keyboard."""

from __future__ import annotations

# Linux input-event-codes.h (KEY_*)
KEY_ESC = 1
KEY_1 = 2
KEY_2 = 3
KEY_3 = 4
KEY_4 = 5
KEY_5 = 6
KEY_6 = 7
KEY_7 = 8
KEY_8 = 9
KEY_9 = 10
KEY_0 = 11
KEY_MINUS = 12
KEY_EQUAL = 13
KEY_BACKSPACE = 14
KEY_TAB = 15
KEY_Q = 16
KEY_W = 17
KEY_E = 18
KEY_R = 19
KEY_T = 20
KEY_Y = 21
KEY_U = 22
KEY_I = 23
KEY_O = 24
KEY_P = 25
KEY_LEFTBRACE = 26
KEY_RIGHTBRACE = 27
KEY_ENTER = 28
KEY_LEFTCTRL = 29
KEY_A = 30
KEY_S = 31
KEY_D = 32
KEY_F = 33
KEY_G = 34
KEY_H = 35
KEY_J = 36
KEY_K = 37
KEY_L = 38
KEY_SEMICOLON = 39
KEY_APOSTROPHE = 40
KEY_GRAVE = 41
KEY_LEFTSHIFT = 42
KEY_BACKSLASH = 43
KEY_Z = 44
KEY_X = 45
KEY_C = 46
KEY_V = 47
KEY_B = 48
KEY_N = 49
KEY_M = 50
KEY_COMMA = 51
KEY_DOT = 52
KEY_SLASH = 53
KEY_RIGHTSHIFT = 54
KEY_LEFTALT = 56
KEY_SPACE = 57
KEY_CAPSLOCK = 58
KEY_HOME = 102
KEY_UP = 103
KEY_PAGEUP = 104
KEY_LEFT = 105
KEY_RIGHT = 106
KEY_END = 107
KEY_DOWN = 108
KEY_PAGEDOWN = 109
KEY_INSERT = 110
KEY_DELETE = 111
KEY_LEFTMETA = 125

MODIFIER_CODES: dict[str, int] = {
    "ctrl": KEY_LEFTCTRL,
    "shift": KEY_LEFTSHIFT,
    "alt": KEY_LEFTALT,
    "meta": KEY_LEFTMETA,
}

_NAMED_KEYS: dict[str, int] = {
    "esc": KEY_ESC,
    "escape": KEY_ESC,
    "enter": KEY_ENTER,
    "return": KEY_ENTER,
    "tab": KEY_TAB,
    "backspace": KEY_BACKSPACE,
    "back": KEY_BACKSPACE,
    "delete": KEY_DELETE,
    "del": KEY_DELETE,
    "insert": KEY_INSERT,
    "home": KEY_HOME,
    "end": KEY_END,
    "pageup": KEY_PAGEUP,
    "pagedown": KEY_PAGEDOWN,
    "up": KEY_UP,
    "down": KEY_DOWN,
    "left": KEY_LEFT,
    "right": KEY_RIGHT,
    "space": KEY_SPACE,
    "minus": KEY_MINUS,
    "equal": KEY_EQUAL,
    "slash": KEY_SLASH,
    "comma": KEY_COMMA,
    "dot": KEY_DOT,
    "period": KEY_DOT,
    "semicolon": KEY_SEMICOLON,
    "apostrophe": KEY_APOSTROPHE,
}

_LETTER_CODES: dict[str, int] = {
    "a": KEY_A, "b": KEY_B, "c": KEY_C, "d": KEY_D, "e": KEY_E, "f": KEY_F, "g": KEY_G,
    "h": KEY_H, "i": KEY_I, "j": KEY_J, "k": KEY_K, "l": KEY_L, "m": KEY_M, "n": KEY_N,
    "o": KEY_O, "p": KEY_P, "q": KEY_Q, "r": KEY_R, "s": KEY_S, "t": KEY_T, "u": KEY_U,
    "v": KEY_V, "w": KEY_W, "x": KEY_X, "y": KEY_Y, "z": KEY_Z,
}

_DIGIT_CODES: dict[str, int] = {
    "1": KEY_1, "2": KEY_2, "3": KEY_3, "4": KEY_4, "5": KEY_5,
    "6": KEY_6, "7": KEY_7, "8": KEY_8, "9": KEY_9, "0": KEY_0,
}

# US-layout ASCII typing table: character -> (keycode, needs_shift)
SHIFTED_SYMBOLS: dict[str, tuple[int, bool]] = {
    "!": (KEY_1, True), "@": (KEY_2, True), "#": (KEY_3, True), "$": (KEY_4, True),
    "%": (KEY_5, True), "^": (KEY_6, True), "&": (KEY_7, True), "*": (KEY_8, True),
    "(": (KEY_9, True), ")": (KEY_0, True), "_": (KEY_MINUS, True), "+": (KEY_EQUAL, True),
    "{": (KEY_LEFTBRACE, True), "}": (KEY_RIGHTBRACE, True), "|": (KEY_BACKSLASH, True),
    ":": (KEY_SEMICOLON, True), '"': (KEY_APOSTROPHE, True), "~": (KEY_GRAVE, True),
    "<": (KEY_COMMA, True), ">": (KEY_DOT, True), "?": (KEY_SLASH, True),
    "-": (KEY_MINUS, False), "=": (KEY_EQUAL, False), "[": (KEY_LEFTBRACE, False),
    "]": (KEY_RIGHTBRACE, False), "\\": (KEY_BACKSLASH, False), ";": (KEY_SEMICOLON, False),
    "'": (KEY_APOSTROPHE, False), "`": (KEY_GRAVE, False), ",": (KEY_COMMA, False),
    ".": (KEY_DOT, False), "/": (KEY_SLASH, False), " ": (KEY_SPACE, False),
    "\n": (KEY_ENTER, False), "\t": (KEY_TAB, False),
}

_NAMED_ALIASES = {
    "ctrl": KEY_LEFTCTRL,
    "control": KEY_LEFTCTRL,
    "shift": KEY_LEFTSHIFT,
    "alt": KEY_LEFTALT,
    "meta": KEY_LEFTMETA,
    "win": KEY_LEFTMETA,
    "super": KEY_LEFTMETA,
}


def resolve_key(name: str) -> int | None:
    """Map a key name from the wire protocol to an evdev key code."""
    if not isinstance(name, str):
        return None
    key = name.strip()
    low = key.lower()
    if low in _NAMED_KEYS:
        return _NAMED_KEYS[low]
    if low in _NAMED_ALIASES:
        return _NAMED_ALIASES[low]
    if low in _LETTER_CODES:
        return _LETTER_CODES[low]
    if low in _DIGIT_CODES:
        return _DIGIT_CODES[low]
    if len(key) == 1 and key in SHIFTED_SYMBOLS:
        return SHIFTED_SYMBOLS[key][0]
    return None


def resolve_modifier(name: str) -> int | None:
    if not isinstance(name, str):
        return None
    return MODIFIER_CODES.get(name.strip().lower())


def ascii_keystrokes(text: str) -> list[tuple[int, bool]] | None:
    """Return (keycode, shift) pairs for typing ASCII text, or None if not possible."""
    out: list[tuple[int, bool]] = []
    for ch in text:
        if ch in _LETTER_CODES:
            out.append((_LETTER_CODES[ch], False))
        elif ch in _DIGIT_CODES:
            out.append((_DIGIT_CODES[ch], False))
        elif ch in SHIFTED_SYMBOLS:
            out.append(SHIFTED_SYMBOLS[ch])
        elif "A" <= ch <= "Z":
            out.append((_LETTER_CODES[ch.lower()], True))
        else:
            return None
    return out
