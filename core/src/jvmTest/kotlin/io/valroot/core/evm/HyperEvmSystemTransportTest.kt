package io.valroot.core.evm

import java.net.HttpURLConnection
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertTrue

class HyperEvmSystemTransportTest {
    private fun answer() =
        object : HttpURLConnection(URI(HyperEvm.SYSTEM_RPC_URL).toURL()) {
            override fun connect() = Unit

            override fun disconnect() = Unit

            override fun usingProxy() = false

            override fun getResponseCode() = 200

            override fun getOutputStream() = java.io.ByteArrayOutputStream()

            override fun getInputStream() = "[]".byteInputStream()
        }

    private fun batch(size: Int) =
        (0 until size).joinToString(",", "[", "]") {
            """{"jsonrpc":"2.0","id":$it,"method":"${HyperEvm.SYSTEM_METHOD}","params":["0x${it + 1}"]}"""
        }

    @Test fun noMinuteHoldsMoreCallsThanTheLimit() {
        var now = 5_000_000_000L
        val sent = mutableListOf<Pair<Long, Int>>()
        val transport = HyperEvmSystemTransport(openConnection = { answer() }, clock = { now }, sleep = { now += it })
        listOf(50, 25, 50, 50, 10).forEach { size ->
            transport.post(batch(size))
            sent += now to size
        }
        sent.forEach { (at, _) ->
            assertTrue(sent.filter { it.first in at until at + 60_000 }.sumOf { it.second } <= 90, sent.toString())
        }
    }
}
