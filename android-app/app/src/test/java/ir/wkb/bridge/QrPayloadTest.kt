package ir.wkb.bridge

import ir.wkb.bridge.core.PairingPayload
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QrPayloadTest {
    private val fp = "610d157cd6022676819ae017c5947029a0817cd8ae6fe2fea7b826a30096f2c8"

    @Test
    fun parsesValidPayload() {
        val payload = PairingPayload.parse("wkb://pair?h=192.168.1.103&p=45790&c=482913&f=$fp")
        assertEquals("192.168.1.103", payload?.host)
        assertEquals(45790, payload?.port)
        assertEquals("482913", payload?.code)
        assertEquals(fp, payload?.fingerprint)
    }

    @Test
    fun fingerprintsAreCaseInsensitive() {
        val payload = PairingPayload.parse("wkb://pair?h=10.0.0.2&p=45790&c=000123&f=${fp.uppercase()}")
        assertEquals(fp, payload?.fingerprint)
    }

    @Test
    fun rejectsInvalidPayloads() {
        assertNull(PairingPayload.parse("https://example.com"))
        assertNull(PairingPayload.parse("wkb://pair?h=1.2.3.4&p=45790&c=12345&f=$fp")) // 5-digit code
        assertNull(PairingPayload.parse("wkb://pair?h=1.2.3.4&p=45790&c=123456&f=abcd")) // short fingerprint
        assertNull(PairingPayload.parse("wkb://pair?h=1.2.3.4&p=99999&c=123456&f=$fp")) // bad port
        assertNull(PairingPayload.parse("wkb://pair?h=&p=45790&c=123456&f=$fp")) // empty host
        assertNull(PairingPayload.parse(""))
    }
}
