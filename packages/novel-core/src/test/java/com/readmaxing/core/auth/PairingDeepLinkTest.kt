package com.readmaxing.core.auth

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PairingDeepLinkTest {

    @Test
    fun `parses valid percent-encoded deep link and normalizes code and trailing slash`() {
        val raw = "readmaxing://pair?url=https%3A%2F%2Freadmaxing.example.workers.dev%2F&code=abcd1234"
        val result = PairingDeepLink.parse(raw)

        val valid = assertInstanceOf(PairingLinkParseResult.Valid::class.java, result)
        assertEquals("https://readmaxing.example.workers.dev", valid.serverUrl)
        assertEquals("ABCD-1234", valid.code)
    }

    @Test
    fun `round trips build and parse`() {
        val uri = PairingDeepLink.build("http://10.0.2.2:8787/", "efgh-5678")
        val parsed = PairingDeepLink.parse(uri)

        val valid = assertInstanceOf(PairingLinkParseResult.Valid::class.java, parsed)
        assertEquals("http://10.0.2.2:8787", valid.serverUrl)
        assertEquals("EFGH-5678", valid.code)
    }

    @Test
    fun `rejects invalid scheme, host, URL scheme, or short code`() {
        assertInstanceOf(
            PairingLinkParseResult.Invalid::class.java,
            PairingDeepLink.parse("https://pair?url=https://a.com&code=ABCD-1234"),
        )
        assertInstanceOf(
            PairingLinkParseResult.Invalid::class.java,
            PairingDeepLink.parse("readmaxing://other?url=https://a.com&code=ABCD-1234"),
        )
        assertInstanceOf(
            PairingLinkParseResult.Invalid::class.java,
            PairingDeepLink.parse("readmaxing://pair?url=ftp://a.com&code=ABCD-1234"),
        )
        assertInstanceOf(
            PairingLinkParseResult.Invalid::class.java,
            PairingDeepLink.parse("readmaxing://pair?url=https://a.com&code=ABC"),
        )
        assertNull(PairingDeepLink.normalizePairingCode("123"))
    }

    @Test
    fun `rejects cleartext http for non-loopback hosts by default`() {
        assertInstanceOf(
            PairingLinkParseResult.Invalid::class.java,
            PairingDeepLink.parse("readmaxing://pair?url=http%3A%2F%2Fevil.example.com&code=ABCD-1234"),
        )
        assertNull(PairingDeepLink.normalizeServerUrl("http://readmaxing.example.com"))
        assertEquals(
            "http://readmaxing.example.com",
            PairingDeepLink.normalizeServerUrl("http://readmaxing.example.com/", allowCleartext = true),
        )
        assertEquals("http://localhost:8787", PairingDeepLink.normalizeServerUrl("http://localhost:8787/"))
        assertEquals("http://127.0.0.1:8787", PairingDeepLink.normalizeServerUrl("http://127.0.0.1:8787/"))
        assertEquals("http://10.0.2.2:8787", PairingDeepLink.normalizeServerUrl("http://10.0.2.2:8787/"))
    }
}
