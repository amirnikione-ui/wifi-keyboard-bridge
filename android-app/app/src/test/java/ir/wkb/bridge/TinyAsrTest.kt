package ir.wkb.bridge

import ir.wkb.bridge.core.TinyAsr
import org.junit.Assert.assertEquals
import org.junit.Test

class TinyAsrTest {
    @Test
    fun piecesAreJoinedIntoOneSentence() {
        val raw = "[{\"text\":\"سلام\",\"start\":0.1,\"end\":0.4}]\n" +
            "[{\"text\":\"دنیا\",\"start\":0.4,\"end\":0.9}]\n"
        assertEquals("سلام دنیا", TinyAsr.parsePieces(raw))
    }

    @Test
    fun multiplePiecesOnOneLineAreJoined() {
        val raw = "[{\"text\":\"یک\"},{\"text\":\"دو\"}]\n"
        assertEquals("یک دو", TinyAsr.parsePieces(raw))
    }

    @Test
    fun escapedQuotesAreUnescaped() {
        val raw = "[{\"text\":\"say \\\"hi\\\" ok\"}]\n"
        assertEquals("say \"hi\" ok", TinyAsr.parsePieces(raw))
    }

    @Test
    fun emptyOrGarbageGivesEmptyText() {
        assertEquals("", TinyAsr.parsePieces(""))
        assertEquals("", TinyAsr.parsePieces("[{\"start\":0.1}]"))
    }
}
