"""Wire protocol: newline-delimited JSON messages over TLS."""

from __future__ import annotations

import json
from typing import Any

from . import keymap

MAX_TEXT_LENGTH = 16000
MAX_BACKSPACES = 200
MAX_FRAME_BYTES = 64 * 1024
# Screen frames and phone-to-laptop file chunks are bigger than input frames.
MAX_LARGE_FRAME_BYTES = 600 * 1024

VALID_INPUT_MODES = ("auto", "ctrl+v", "ctrl+shift+v", "keystrokes")


class ProtocolError(ValueError):
    pass


def encode(message: dict[str, Any]) -> bytes:
    return (json.dumps(message, ensure_ascii=False, separators=(",", ":")) + "\n").encode("utf-8")


def decode(line: bytes | str, max_bytes: int | None = None) -> dict[str, Any]:
    if isinstance(line, bytes):
        if len(line) > (max_bytes or MAX_FRAME_BYTES):
            raise ProtocolError("frame too large")
        try:
            line = line.decode("utf-8")
        except UnicodeDecodeError as exc:
            raise ProtocolError("invalid utf-8") from exc
    try:
        obj = json.loads(line)
    except ValueError as exc:
        raise ProtocolError("invalid json") from exc
    if not isinstance(obj, dict):
        raise ProtocolError("message must be an object")
    return obj


def parse_input_event(obj: dict[str, Any]) -> tuple:
    """Validate a client input message and return a normalized operation tuple.

    Operations:
        ("text", str)
        ("back", int)
        ("key", keycode, tuple_of_modifier_codes)
        ("setting", key, value)
        ("ping",)
    """
    kind = obj.get("t")
    if kind == "text":
        text = obj.get("s")
        if not isinstance(text, str) or text == "":
            raise ProtocolError("text must be a non-empty string")
        if len(text) > MAX_TEXT_LENGTH:
            raise ProtocolError("text too long")
        if "\x00" in text:
            raise ProtocolError("invalid characters in text")
        return ("text", text)
    if kind == "back":
        n = obj.get("n", 1)
        if isinstance(n, bool) or not isinstance(n, int) or not (1 <= n <= MAX_BACKSPACES):
            raise ProtocolError("back count out of range")
        return ("back", n)
    if kind == "key":
        name = obj.get("k")
        code = keymap.resolve_key(name) if isinstance(name, str) else None
        if code is None:
            raise ProtocolError("unknown key")
        mods_raw = obj.get("m") or []
        if not isinstance(mods_raw, list) or len(mods_raw) > 4:
            raise ProtocolError("invalid modifiers")
        mods: list[int] = []
        for mod in mods_raw:
            mod_code = keymap.resolve_modifier(mod) if isinstance(mod, str) else None
            if mod_code is None:
                raise ProtocolError("unknown modifier")
            if mod_code not in mods:
                mods.append(mod_code)
        return ("key", code, tuple(mods))
    if kind == "setting":
        key = obj.get("key")
        value = obj.get("value")
        if key == "input_mode":
            if value not in VALID_INPUT_MODES:
                raise ProtocolError("invalid input_mode")
            return ("setting", "input_mode", value)
        raise ProtocolError("unknown setting")
    if kind == "move":
        dx, dy = obj.get("dx"), obj.get("dy")
        if isinstance(dx, bool) or isinstance(dy, bool):
            raise ProtocolError("invalid move")
        if not isinstance(dx, int) or not isinstance(dy, int):
            raise ProtocolError("invalid move")
        if abs(dx) > 3000 or abs(dy) > 3000:
            raise ProtocolError("move too large")
        return ("move", dx, dy)
    if kind == "scroll":
        dy = obj.get("dy", 0)
        dx = obj.get("dx", 0)
        if isinstance(dx, bool) or isinstance(dy, bool) or not isinstance(dx, int) or not isinstance(dy, int):
            raise ProtocolError("invalid scroll")
        if abs(dx) > 50 or abs(dy) > 50:
            raise ProtocolError("scroll too large")
        return ("scroll", dy, dx)
    if kind == "click":
        return ("click", _mouse_button(obj.get("b")))
    if kind == "button":
        down = obj.get("down")
        if not isinstance(down, bool):
            raise ProtocolError("invalid button state")
        return ("button", _mouse_button(obj.get("b")), down)
    if kind == "ping":
        return ("ping",)
    raise ProtocolError("unknown message type")


MOUSE_BUTTONS = ("left", "right", "middle")


def _mouse_button(name: Any) -> str:
    if not isinstance(name, str) or name not in MOUSE_BUTTONS:
        raise ProtocolError("unknown mouse button")
    return name


def reduce_ops(ops: list[tuple]) -> list[tuple]:
    """Coalesce queued operations so live typing becomes a few clipboard pastes.

    Consecutive text chunks are merged, and backspaces cancel characters that
    were typed just before them (in the same still-unflushed batch).
    """
    out: list[tuple] = []
    for op in ops:
        if op[0] == "ping":
            continue
        if op[0] == "text":
            if out and out[-1][0] == "text":
                out[-1] = ("text", out[-1][1] + op[1])
            else:
                out.append(op)
        elif op[0] == "back":
            remaining = op[1]
            while remaining > 0 and out and out[-1][0] == "text":
                text = out[-1][1]
                if len(text) > remaining:
                    out[-1] = ("text", text[: len(text) - remaining])
                    remaining = 0
                else:
                    remaining -= len(text)
                    out.pop()
            if remaining > 0:
                if out and out[-1][0] == "back":
                    out[-1] = ("back", out[-1][1] + remaining)
                else:
                    out.append(("back", remaining))
        elif op[0] == "move":
            if out and out[-1][0] == "move":
                out[-1] = ("move", out[-1][1] + op[1], out[-1][2] + op[2])
            else:
                out.append(op)
        elif op[0] == "scroll":
            if out and out[-1][0] == "scroll":
                out[-1] = ("scroll", out[-1][1] + op[1], out[-1][2] + op[2])
            else:
                out.append(op)
        else:
            out.append(op)
    return out
