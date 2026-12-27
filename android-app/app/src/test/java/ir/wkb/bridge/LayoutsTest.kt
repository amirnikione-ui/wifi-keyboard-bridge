package ir.wkb.bridge

import ir.wkb.bridge.ui.KeyKind
import ir.wkb.bridge.ui.Lang
import ir.wkb.bridge.ui.Layouts
import ir.wkb.bridge.ui.UtilityKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LayoutsTest {
    @Test
    fun persianLayoutHasStandardLetters() {
        val rows = Layouts.charRows(Lang.FA, symbols = false, shifted = false)
        assertEquals(3, rows.size)
        assertEquals(listOf("ض", "ص", "ث", "ق", "ف", "غ", "ع", "ه", "خ", "ح", "ج", "چ"), rows[0].map { it.label })
        assertEquals(listOf("ش", "س", "ی", "ب", "ل", "ا", "ت", "ن", "م", "ک", "گ"), rows[1].map { it.label })
        assertEquals(listOf("ظ", "ط", "ز", "ر", "ذ", "د", "پ", "و", ".", "/"), rows[2].map { it.label })
        assertTrue(rows.flatten().all { it.kind == KeyKind.CHAR })
    }

    @Test
    fun persianShiftLayerHasDiacriticsAndPunctuation() {
        val rows = Layouts.charRows(Lang.FA, symbols = false, shifted = true)
        assertTrue(rows[0].any { it.label == "ژ" })
        assertTrue(rows[0].any { it.label == "آ" })
        assertTrue(rows[2].any { it.label == "؟" })
        assertTrue(rows[2].any { it.label == "!" })
        // each shifted key keeps its own character as its value
        assertEquals(rows[2][0].label, rows[2][0].value)
    }

    @Test
    fun englishLayoutUppercasesWithShift() {
        val lower = Layouts.charRows(Lang.EN, symbols = false, shifted = false)
        val upper = Layouts.charRows(Lang.EN, symbols = false, shifted = true)
        assertEquals(listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p"), lower[0].map { it.label })
        assertEquals(listOf("Q", "W", "E", "R", "T", "Y", "U", "I", "O", "P"), upper[0].map { it.label })
        assertEquals(listOf("Z", "X", "C", "V", "B", "N", "M"), upper[2].map { it.label })
        assertEquals("A", upper[1][0].value)
    }

    @Test
    fun symbolsLayerHasDigitsAndPunctuation() {
        val rows = Layouts.charRows(Lang.FA, symbols = true, shifted = false)
        assertEquals(listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"), rows[0].map { it.label })
        assertTrue(rows[1].map { it.label }.containsAll(listOf("@", "#", "$", "%", "&", "*")))
        assertTrue(rows[2].any { it.label == "?" })
        // symbols do not depend on the language
        assertEquals(rows, Layouts.charRows(Lang.EN, symbols = true, shifted = true))
    }

    @Test
    fun specialKeysExist() {
        assertEquals(KeyKind.SHIFT, Layouts.shiftKey().kind)
        assertEquals(KeyKind.BACKSPACE, Layouts.backspaceKey().kind)
        assertTrue(Layouts.backspaceKey().repeatable)
        assertEquals(KeyKind.ENTER, Layouts.enterKey().kind)
        assertEquals(KeyKind.SPACE, Layouts.spaceKey("Space").kind)
        assertEquals(KeyKind.CTRL, Layouts.ctrlKey().kind)
        assertEquals(KeyKind.ALT, Layouts.altKey().kind)
        assertEquals(KeyKind.LANG, Layouts.langKey(Lang.FA).kind)
        assertEquals(KeyKind.SYMBOLS, Layouts.symbolsKey("123").kind)
    }

    @Test
    fun utilityKeysCoverNavigationAndShortcuts() {
        val names = UtilityKeys.all.map { it.value }
        assertEquals(listOf("esc", "tab", "left", "up", "down", "right"), names)
        val combos = UtilityKeys.combos.associate { it.label to it.mods }
        assertEquals(listOf("ctrl"), combos["^A"])
        assertEquals(listOf("ctrl"), combos["^C"])
        assertEquals(listOf("ctrl"), combos["^V"])
        assertEquals(listOf("ctrl"), combos["^Z"])
    }
}
