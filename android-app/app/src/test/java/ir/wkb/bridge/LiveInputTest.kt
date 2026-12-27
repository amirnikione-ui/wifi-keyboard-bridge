package ir.wkb.bridge

import ir.wkb.bridge.ui.LiveInput
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveInputTest {
    @Test
    fun appendingCharacters() {
        val edit = LiveInput.diff("سل", "سلام")
        assertEquals(0, edit.removed)
        assertEquals("ام", edit.inserted)
    }

    @Test
    fun appendingAtStartFromEmpty() {
        val edit = LiveInput.diff("", "a")
        assertEquals(0, edit.removed)
        assertEquals("a", edit.inserted)
    }

    @Test
    fun backspaceRemovesOneCharacter() {
        val edit = LiveInput.diff("سلام", "سلا")
        assertEquals(1, edit.removed)
        assertEquals("", edit.inserted)
    }

    @Test
    fun imeCompositionReplacement() {
        // an IME replaces the composing word "teh" with "the"
        val edit = LiveInput.diff("teh", "the")
        assertEquals(2, edit.removed)
        assertEquals("he", edit.inserted)

        val edit2 = LiveInput.diff("teh ", "the ")
        assertEquals(2, edit2.removed)
        assertEquals("he", edit2.inserted)
    }

    @Test
    fun middleEditIsBackspacePlusInsert() {
        val edit = LiveInput.diff("abcd", "abXcd")
        assertEquals(0, edit.removed)
        assertEquals("X", edit.inserted)

        val replaced = LiveInput.diff("abXcd", "abYcd")
        assertEquals(1, replaced.removed)
        assertEquals("Y", replaced.inserted)
    }

    @Test
    fun deletingEverything() {
        val edit = LiveInput.diff("hello", "")
        assertEquals(5, edit.removed)
        assertEquals("", edit.inserted)
    }

    @Test
    fun equalStringsProduceNoEdit() {
        val edit = LiveInput.diff("same", "same")
        assertEquals(0, edit.removed)
        assertEquals("", edit.inserted)
    }

    @Test
    fun emojiSurrogatePairsAreNotSplit() {
        val edit = LiveInput.diff("a😀", "a😁")
        assertEquals(1, edit.removed)
        assertEquals("😁", edit.inserted)

        val append = LiveInput.diff("a", "a😀")
        assertEquals(0, append.removed)
        assertEquals("😀", append.inserted)

        val delete = LiveInput.diff("a😀", "a")
        assertEquals(1, delete.removed)
        assertEquals("", delete.inserted)
    }

    @Test
    fun dropLastCodePointKeepsPairsIntact() {
        assertEquals("a", LiveInput.dropLastCodePoint("a😀"))
        assertEquals("سلام", LiveInput.dropLastCodePoint("سلامم"))
        assertEquals("", LiveInput.dropLastCodePoint("😀"))
        assertEquals("", LiveInput.dropLastCodePoint(""))
    }

    @Test
    fun longTypingProducesOnlyTheNewTail() {
        val old = "a".repeat(120)
        val new = old + "سلام"
        val edit = LiveInput.diff(old, new)
        assertEquals(0, edit.removed)
        assertEquals("سلام", edit.inserted)
    }
}
