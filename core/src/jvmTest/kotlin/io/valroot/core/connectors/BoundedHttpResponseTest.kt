package io.valroot.core.connectors

import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame

class BoundedHttpResponseTest {
    private class Response(
        text: String,
    ) : ByteArrayInputStream(text.encodeToByteArray()) {
        val events = mutableListOf<String>()

        override fun read(buffer: ByteArray): Int {
            events += "read"
            return super.read(buffer, 0, 1)
        }

        override fun close() {
            events += "close"
            super.close()
        }
    }

    @Test
    fun splitUtf8AtExactByteLimitIsAcceptedAndClosed() {
        val response = Response("€")
        assertEquals("€", response.readBoundedUtf8(3) { error("unexpected overflow") })
        assertEquals(listOf("read", "read", "read", "read", "close"), response.events)
    }

    @Test
    fun byteOverflowStopsImmediatelyAndPreservesProviderFailure() {
        val response = Response("€!")
        val failure = IOException("provider limit")
        val thrown = assertFailsWith<IOException> { response.readBoundedUtf8(2) { failure } }
        assertSame(failure, thrown)
        assertEquals(listOf("read", "read", "read", "close"), response.events)
    }

    @Test
    fun cancellationIsCheckedBeforeReadingEvenAtEof() {
        val response = Response("x")
        val cancelled = CancellationException("cancelled")
        val check: () -> Unit = {
            response.events += "check"
            if (response.available() == 0) throw cancelled
        }
        val thrown = assertFailsWith<CancellationException> { response.readBoundedUtf8(1, check) { error("overflow") } }
        assertSame(cancelled, thrown)
        assertEquals(listOf("check", "read", "check", "close"), response.events)
    }
}
