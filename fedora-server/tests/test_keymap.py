import unittest

from wkb import keymap


class KeymapTests(unittest.TestCase):
    def test_named_keys(self):
        self.assertEqual(keymap.resolve_key("enter"), keymap.KEY_ENTER)
        self.assertEqual(keymap.resolve_key("Enter"), keymap.KEY_ENTER)
        self.assertEqual(keymap.resolve_key("tab"), keymap.KEY_TAB)
        self.assertEqual(keymap.resolve_key("esc"), keymap.KEY_ESC)
        self.assertEqual(keymap.resolve_key("backspace"), keymap.KEY_BACKSPACE)
        self.assertEqual(keymap.resolve_key("up"), keymap.KEY_UP)
        self.assertEqual(keymap.resolve_key("a"), keymap.KEY_A)
        self.assertEqual(keymap.resolve_key("Z"), keymap.KEY_Z)
        self.assertEqual(keymap.resolve_key("7"), keymap.KEY_7)
        self.assertIsNone(keymap.resolve_key("does-not-exist"))

    def test_modifiers(self):
        self.assertEqual(keymap.resolve_modifier("ctrl"), keymap.KEY_LEFTCTRL)
        self.assertEqual(keymap.resolve_modifier("shift"), keymap.KEY_LEFTSHIFT)
        self.assertEqual(keymap.resolve_modifier("alt"), keymap.KEY_LEFTALT)
        self.assertIsNone(keymap.resolve_modifier("shift+"))


class AsciiTests(unittest.TestCase):
    def test_ascii_strokes(self):
        strokes = keymap.ascii_keystrokes("aA1!")
        self.assertEqual(
            strokes,
            [
                (keymap.KEY_A, False),
                (keymap.KEY_A, True),
                (keymap.KEY_1, False),
                (keymap.KEY_1, True),
            ],
        )

    def test_non_ascii_returns_none(self):
        self.assertIsNone(keymap.ascii_keystrokes("سلام"))
        self.assertIsNone(keymap.ascii_keystrokes("é"))
        self.assertIsNotNone(keymap.ascii_keystrokes("hello world\n"))


if __name__ == "__main__":
    unittest.main()
