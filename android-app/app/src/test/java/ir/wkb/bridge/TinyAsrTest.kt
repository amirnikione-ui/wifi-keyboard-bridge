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
    fun liveCommitAndPartialEventsAreParsed() {
        val commit = "{\"type\":\"commit\",\"words\":[{\"text\":\"سلام\",\"start\":0.1,\"end\":0.3},{\"text\":\"دنیا\",\"start\":0.4,\"end\":0.8}]}"
        val partial = "{\"type\":\"partial\",\"open\":[{\"text\":\"امروز\"}],\"tail\":[{\"text\":\"هوا\"}]}"
        val both = TinyAsr.parseEvents("[$commit,$partial]")
        assertEquals("سلام دنیا", both.commit)
        assertEquals("امروز هوا", both.partial)

        val onlyPartial = TinyAsr.parseEvents("[$partial]")
        assertEquals("", onlyPartial.commit)
        assertEquals("امروز هوا", onlyPartial.partial)

        val eou = TinyAsr.parseEvents("[{\"type\":\"eou\",\"at\":3.1,\"p\":0.93}]")
        assertEquals("", eou.commit)
        assertEquals("", eou.partial)

        assertEquals("", TinyAsr.parseEvents(null).commit)
        assertEquals("", TinyAsr.parseEvents("[]").partial)
    }

    @Test
    fun emptyOrGarbageGivesEmptyText() {
        assertEquals("", TinyAsr.parsePieces(""))
        assertEquals("", TinyAsr.parsePieces("[{\"start\":0.1}]"))
    }
}
