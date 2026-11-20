package io.valroot.core.exchange.hyperliquid

import io.valroot.core.model.AccountId
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HyperliquidTransportTest {
    private class Response(
        private val code: Int,
        private val body: String = "[]",
    ) : HttpURLConnection(URI(Hyperliquid.URL).toURL()) {
        val sent = ByteArrayOutputStream()
        var disconnected = false

        override fun connect() = Unit

        override fun disconnect() {
            disconnected = true
        }

        override fun usingProxy() = false

        override fun getResponseCode() = code

        override fun getOutputStream() = sent

        override fun getInputStream() = body.byteInputStream()
    }

    private val account = AccountId("hl")
    private val address = "0x00000000000000000000000000000000000000a1"

    @Test fun onlyAllowlistedReadsArePostedWithoutCredentialsOrRedirects() {
        val responses = mutableListOf<Response>()
        val urls = mutableListOf<String>()
        val transport =
            HyperliquidTransport(
                openConnection = { url ->
                    urls += url
                    Response(200, "\"disabled\"").also { responses += it }
                },
                pacer = HyperliquidPacer(clock = { 0L }, sleep = {}),
            )
        assertEquals("\"disabled\"", transport.get(account, Hyperliquid.abstraction(address)))
        val response = responses.single()
        assertEquals(Hyperliquid.URL, urls.single())
        assertEquals("POST", response.requestMethod)
        assertEquals("""{"type":"userAbstraction","user":"$address"}""", response.sent.toString(Charsets.UTF_8))
        assertFalse(response.instanceFollowRedirects)
        assertEquals(null, response.getRequestProperty("Authorization"))
        assertTrue(response.disconnected)
        // A body whose type differs from the request's is refused before anything is sent.
        assertFailsWith<IllegalArgumentException> {
            transport.get(account, HyperliquidRequest("spotMeta", """{"type":"order","action":{}}"""))
        }
        assertEquals(1, urls.size)
    }

    @Test fun requestsWaitForTheirWeightAndARateLimitStopsTheNextOnes() {
        var now = 0L
        val waits = mutableListOf<Long>()
        val pacer =
            HyperliquidPacer(clock = { now }, sleep = {
                waits += it
                now += it
            })
        val fills = (1..40).joinToString(",", "[", "]") { """{"tid":$it}""" }
        var status = 200
        val transport = HyperliquidTransport(openConnection = { Response(status, fills) }, pacer = pacer)
        transport.get(account, Hyperliquid.fills(address, 0, 10))
        transport.get(account, Hyperliquid.spotState(address))
        // 20 for the request and 2 for its 40 fills, at 50 ms each.
        assertEquals(listOf(1100L), waits.toList())
        status = 429
        val limited = assertFailsWith<HyperliquidException> { transport.get(account, Hyperliquid.spotMeta()) }
        assertTrue(limited.rateLimited)
        assertFailsWith<HyperliquidException> { transport.get(account, Hyperliquid.spotMeta()) }
        status = 302
        now += HyperliquidPacer.BLOCK_MILLIS
        assertFailsWith<IllegalStateException> { transport.get(account, Hyperliquid.spotMeta()) }
        status = 503
        val failure = assertFailsWith<HyperliquidException> { transport.get(account, Hyperliquid.spotState(address)) }
        assertTrue(failure.serverError)
        assertFalse(failure.message!!.contains(address))
    }
}
