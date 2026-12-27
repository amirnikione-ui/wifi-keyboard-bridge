import unittest

from wkb import keymap, protocol


class ProtocolTests(unittest.TestCase):
    def test_encode_decode_roundtrip(self):
        msg = {"t": "text", "s": "سلام دنیا 123"}
        self.assertEqual(protocol.decode(protocol.encode(msg)), msg)

    def test_parse_text(self):
        self.assertEqual(protocol.parse_input_event({"t": "text", "s": "abc"}), ("text", "abc"))
        with self.assertRaises(protocol.ProtocolError):
            protocol.parse_input_event({"t": "text", "s": ""})
        with self.assertRaises(protocol.ProtocolError):
            protocol.parse_input_event({"t": "text", "s": "a\x00b"})
        with self.assertRaises(protocol.ProtocolError):
            protocol.parse_input_event({"t": "text", "s": "x" * (protocol.MAX_TEXT_LENGTH + 1)})

    def test_parse_back(self):
        self.assertEqual(protocol.parse_input_event({"t": "back"}), ("back", 1))
        self.assertEqual(protocol.parse_input_event({"t": "back", "n": 5}), ("back", 5))
        for bad in [0, -1, 500, "3", True, 1.5]:
            with self.assertRaises(protocol.ProtocolError):
                protocol.parse_input_event({"t": "back", "n": bad})

    def test_parse_key(self):
        self.assertEqual(protocol.parse_input_event({"t": "key", "k": "enter"}), ("key", keymap.KEY_ENTER, ()))
        self.assertEqual(
            protocol.parse_input_event({"t": "key", "k": "a", "m": ["ctrl"]}),
            ("key", keymap.KEY_A, (keymap.KEY_LEFTCTRL,)),
        )
        self.assertEqual(
            protocol.parse_input_event({"t": "key", "k": "left", "m": ["shift", "alt"]}),
            ("key", keymap.KEY_LEFT, (keymap.KEY_LEFTSHIFT, keymap.KEY_LEFTALT)),
        )
        with self.assertRaises(protocol.ProtocolError):
            protocol.parse_input_event({"t": "key", "k": "nope"})
        with self.assertRaises(protocol.ProtocolError):
            protocol.parse_input_event({"t": "key", "k": "a", "m": ["hyper"]})

    def test_parse_setting(self):
        self.assertEqual(
            protocol.parse_input_event({"t": "setting", "key": "input_mode", "value": "ctrl+shift+v"}),
            ("setting", "input_mode", "ctrl+shift+v"),
        )
        with self.assertRaises(protocol.ProtocolError):
            protocol.parse_input_event({"t": "setting", "key": "input_mode", "value": "eval"})
        with self.assertRaises(protocol.ProtocolError):
            protocol.parse_input_event({"t": "setting", "key": "other", "value": "x"})

    def test_parse_mouse(self):
        self.assertEqual(protocol.parse_input_event({"t": "move", "dx": 4, "dy": -2}), ("move", 4, -2))
        self.assertEqual(protocol.parse_input_event({"t": "scroll", "dy": -1}), ("scroll", -1, 0))
        self.assertEqual(protocol.parse_input_event({"t": "click", "b": "left"}), ("click", "left"))
        self.assertEqual(
            protocol.parse_input_event({"t": "button", "b": "right", "down": True}), ("button", "right", True)
        )
        for bad in (
            {"t": "move", "dx": 9999, "dy": 0},
            {"t": "move", "dx": "5", "dy": 0},
            {"t": "click", "b": "thumb"},
            {"t": "button", "b": "left", "down": "yes"},
            {"t": "scroll", "dy": 500},
        ):
            with self.assertRaises(protocol.ProtocolError):
                protocol.parse_input_event(bad)

    def test_reduce_mouse_merges_moves(self):
        ops = [("move", 3, 4), ("move", -1, 2), ("click", "left"), ("move", 5, 5)]
        self.assertEqual(
            protocol.reduce_ops(ops),
            [("move", 2, 6), ("click", "left"), ("move", 5, 5)],
        )

    def test_unknown_message(self):
        with self.assertRaises(protocol.ProtocolError):
            protocol.parse_input_event({"t": "exec", "cmd": "rm -rf /"})

    def test_reduce_text_merge(self):
        ops = [("text", "a"), ("text", "b"), ("text", "c")]
        self.assertEqual(protocol.reduce_ops(ops), [("text", "abc")])

    def test_reduce_backspace_cancels_text(self):
        ops = [("text", "hello"), ("back", 1), ("text", "!"), ("back", 2)]
        self.assertEqual(protocol.reduce_ops(ops), [("text", "hel")])
        ops = [("text", "ab"), ("back", 3)]
        self.assertEqual(protocol.reduce_ops(ops), [("back", 1)])

    def test_reduce_keeps_order_around_keys(self):
        ops = [("text", "a"), ("key", keymap.KEY_ENTER, ()), ("text", "b"), ("text", "c")]
        self.assertEqual(
            protocol.reduce_ops(ops),
            [("text", "a"), ("key", keymap.KEY_ENTER, ()), ("text", "bc")],
        )


if __name__ == "__main__":
    unittest.main()
