package ir.wkb.bridge.ui

enum class Lang(val code: String) {
    FA("fa"),
    EN("en"),
}

enum class KeyKind {
    CHAR,
    SPECIAL,
    BACKSPACE,
    ENTER,
    SPACE,
    SHIFT,
    CTRL,
    ALT,
    LANG,
    SYMBOLS,
    COMBO,
}

data class KeyDef(
    val label: String,
    val kind: KeyKind = KeyKind.CHAR,
    val value: String = label,
    val mods: List<String> = emptyList(),
    val weight: Float = 1f,
    val repeatable: Boolean = false,
)

/** Keyboard layouts for Persian (standard Iranian layout) and English. */
object Layouts {
    private val faRow1 = listOf("ض", "ص", "ث", "ق", "ف", "غ", "ع", "ه", "خ", "ح", "ج", "چ")
    private val faRow2 = listOf("ش", "س", "ی", "ب", "ل", "ا", "ت", "ن", "م", "ک", "گ")
    private val faRow3 = listOf("ظ", "ط", "ز", "ر", "ذ", "د", "پ", "و", ".", "/")

    private val faShiftRow1 = listOf("ً", "ٌ", "ٍ", "َ", "ُ", "ِ", "ّ", "ژ", "أ", "إ", "آ")
    private val faShiftRow3 = listOf("؟", "!", "،", "؛", ":", "«", "»", "(", ")", "-")

    private val enRow1 = listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p")
    private val enRow2 = listOf("a", "s", "d", "f", "g", "h", "j", "k", "l")
    private val enRow3 = listOf("z", "x", "c", "v", "b", "n", "m")

    private val symbols1 = listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0")
    private val symbols2 = listOf("@", "#", "$", "%", "&", "*", "(", ")", "-", "+", "=")
    private val symbols3 = listOf("!", "\"", "'", ":", ";", ",", ".", "/", "?", "\\")

    fun charRows(lang: Lang, symbols: Boolean, shifted: Boolean): List<List<KeyDef>> {
        fun chars(list: List<String>) = list.map { KeyDef(it) }
        if (symbols) return listOf(chars(symbols1), chars(symbols2), chars(symbols3))
        return when (lang) {
            Lang.FA -> listOf(
                chars(if (shifted) faShiftRow1 else faRow1),
                chars(faRow2),
                chars(if (shifted) faShiftRow3 else faRow3),
            )
            Lang.EN -> {
                val rows = listOf(enRow1, enRow2, enRow3)
                rows.map { row -> row.map { KeyDef(label = if (shifted) it.uppercase() else it, value = if (shifted) it.uppercase() else it) } }
            }
        }
    }

    fun shiftKey() = KeyDef(label = "⇧", kind = KeyKind.SHIFT, value = "shift", weight = 1.5f)
    fun backspaceKey() = KeyDef(label = "⌫", kind = KeyKind.BACKSPACE, value = "backspace", weight = 1.5f, repeatable = true)
    fun enterKey() = KeyDef(label = "⏎", kind = KeyKind.ENTER, value = "enter", weight = 1.4f)
    fun spaceKey(spaceLabel: String) = KeyDef(label = spaceLabel, kind = KeyKind.SPACE, value = " ", weight = 2.2f)
    fun ctrlKey() = KeyDef(label = "Ctrl", kind = KeyKind.CTRL, value = "ctrl", weight = 1.2f)
    fun altKey() = KeyDef(label = "Alt", kind = KeyKind.ALT, value = "alt", weight = 1.2f)
    fun langKey(lang: Lang) = KeyDef(label = if (lang == Lang.FA) "EN" else "فا", kind = KeyKind.LANG, value = "lang", weight = 1.2f)
    fun symbolsKey(label: String) = KeyDef(label = label, kind = KeyKind.SYMBOLS, value = "symbols", weight = 1.2f)
}

/** Utility row: navigation and editing keys. */
object UtilityKeys {
    val esc = KeyDef("Esc", KeyKind.SPECIAL, "esc")
    val tab = KeyDef("Tab", KeyKind.SPECIAL, "tab")
    val left = KeyDef("←", KeyKind.SPECIAL, "left", repeatable = true)
    val up = KeyDef("↑", KeyKind.SPECIAL, "up", repeatable = true)
    val down = KeyDef("↓", KeyKind.SPECIAL, "down", repeatable = true)
    val right = KeyDef("→", KeyKind.SPECIAL, "right", repeatable = true)
    val all = listOf(esc, tab, left, up, down, right)

    val combos = listOf(
        KeyDef("^A", KeyKind.COMBO, "a", listOf("ctrl")),
        KeyDef("^C", KeyKind.COMBO, "c", listOf("ctrl")),
        KeyDef("^V", KeyKind.COMBO, "v", listOf("ctrl")),
        KeyDef("^Z", KeyKind.COMBO, "z", listOf("ctrl")),
        KeyDef("^X", KeyKind.COMBO, "x", listOf("ctrl")),
        KeyDef("^S", KeyKind.COMBO, "s", listOf("ctrl")),
    )
}
