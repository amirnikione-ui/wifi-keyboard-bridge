package ir.wkb.bridge

import ir.wkb.bridge.core.Protocol
import ir.wkb.bridge.core.ServerMessage
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolTest {
    @Test
    fun voiceMessagesAndTranscriptReply() {
        val start = JSONObject(Protocol.voiceStart())
        assertEquals("voice", start.getString("t"))
        assertEquals("start", start.getString("state"))
        val stop = JSONObject(Protocol.voiceStop())
        assertEquals("voice", stop.getString("t"))
        assertEquals("stop", stop.getString("state"))
        val chunk = JSONObject(Protocol.voiceChunk("AAEC"))
        assertEquals("vpcm", chunk.getString("t"))
        assertEquals("AAEC", chunk.getString("d"))

        val heard = Protocol.parseServerMessage("""{"t":"heard","text":"سلام دنیا"}""")
        assertEquals(ServerMessage.Heard("سلام دنیا", ""), heard)
        val failed = Protocol.parseServerMessage("""{"t":"heard","text":"","error":"model missing"}""")
        assertEquals(ServerMessage.Heard("", "model missing"), failed)
    }

    @Test
    fun textMessageIsUtf8Json() {
        val parsed = JSONObject(Protocol.text("سلام دنیا Hello"))
        assertEquals("text", parsed.getString("t"))
        assertEquals("سلام دنیا Hello", parsed.getString("s"))
    }

    @Test
    fun backAndKeyMessages() {
        assertEquals(3, JSONObject(Protocol.back(3)).getInt("n"))
        val key = JSONObject(Protocol.key("enter"))
        assertEquals("enter", key.getString("k"))
        assertTrue(!key.has("m"))
        val combo = JSONObject(Protocol.key("a", listOf("ctrl", "shift")))
        assertEquals(2, combo.getJSONArray("m").length())
        assertEquals("ctrl", combo.getJSONArray("m").getString(0))
        assertEquals("shift", combo.getJSONArray("m").getString(1))
    }

    @Test
    fun settingAndPingAndPairMessages() {
        val setting = JSONObject(Protocol.setting("input_mode", "ctrl+shift+v"))
        assertEquals("setting", setting.getString("t"))
        assertEquals("ctrl+shift+v", setting.getString("value"))
        assertEquals("ping", JSONObject(Protocol.ping()).getString("t"))
        assertEquals("pair", JSONObject(Protocol.pair("123456", "Pixel")).getString("t"))
        assertEquals("auth", JSONObject(Protocol.auth("id", "proof")).getString("t"))
    }

    @Test
    fun hmacProofMatchesReferenceVector() {
        val proof = Protocol.hmacProof("AQIDBAUGBwgJCgsMDQ4PEBESExQVFhcYGRobHB0eHyA=", "MDEyMzQ1Njc4OWFiY2RlZg==")
        assertEquals("a84e1cb0a69aa71393ba48b3a151884825a144965ee71d9956ab8bc09ff19d8c", proof)
    }

    @Test
    fun parsesServerMessages() {
        val challenge = Protocol.parseServerMessage("""{"t":"challenge","nonce":"AAAA"}""")
        assertTrue(challenge is ServerMessage.Challenge)
        assertEquals("AAAA", (challenge as ServerMessage.Challenge).nonce)

        val paired = Protocol.parseServerMessage(
            """{"t":"paired","id":"abc","key":"a2V5","name":"Pixel 8","server":"laptop","fp":"ff"}"""
        ) as ServerMessage.Paired
        assertEquals("abc", paired.id)
        assertEquals("a2V5", paired.key)
        assertEquals("laptop", paired.server)
        assertEquals("ff", paired.fp)

        val ok = Protocol.parseServerMessage("""{"t":"ok","name":"laptop"}""")
        assertEquals("laptop", (ok as ServerMessage.Ok).server)

        assertTrue(Protocol.parseServerMessage("""{"t":"pong"}""") is ServerMessage.Pong)

        val error = Protocol.parseServerMessage("""{"t":"error","code":"invalid_code"}""") as ServerMessage.Error
        assertEquals("invalid_code", error.code)

        assertTrue(Protocol.parseServerMessage("not json") is ServerMessage.Unknown)
        assertTrue(Protocol.parseServerMessage("""{"t":"mystery"}""") is ServerMessage.Unknown)
    }

    @Test
    fun mouseAndFileMessages() {
        val move = org.json.JSONObject(Protocol.move(3, -4))
        assertEquals("move", move.getString("t"))
        assertEquals(3, move.getInt("dx"))
        assertEquals(-4, move.getInt("dy"))

        val scroll = org.json.JSONObject(Protocol.scroll(2))
        assertEquals("scroll", scroll.getString("t"))
        assertEquals(2, scroll.getInt("dy"))

        val click = org.json.JSONObject(Protocol.click("right"))
        assertEquals("click", click.getString("t"))
        assertEquals("right", click.getString("b"))

        val drag = org.json.JSONObject(Protocol.button("left", true))
        assertEquals("button", drag.getString("t"))
        assertEquals("left", drag.getString("b"))
        assertTrue(drag.getBoolean("down"))

        val start = org.json.JSONObject(Protocol.fileStart("a.png", "image/png", 73))
        assertEquals("file", start.getString("t"))
        assertEquals("a.png", start.getString("n"))
        assertEquals("image/png", start.getString("m"))
        assertEquals(73, start.getInt("s"))

        assertEquals("fchunk", org.json.JSONObject(Protocol.fileChunk("AQID")).getString("t"))
        assertEquals("fend", org.json.JSONObject(Protocol.fileEnd()).getString("t"))
    }

    @Test
    fun chunkingPreservesTextAndOrder() {
        val text = "a".repeat(5) + "سلام".repeat(5000) + "z"
        val chunks = Protocol.chunkText(text, 1000)
        assertTrue(chunks.size > 1)
        assertTrue(chunks.all { it.length <= 1000 })
        assertEquals(text, chunks.joinToString(""))

        val emoji = "😀".repeat(600)
        val emojiChunks = Protocol.chunkText(emoji, 5)
        assertEquals(emoji, emojiChunks.joinToString(""))
        assertTrue(emojiChunks.all { it.length % 2 == 0 })
    }
}
