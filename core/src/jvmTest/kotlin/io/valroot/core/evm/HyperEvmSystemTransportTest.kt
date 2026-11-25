package io.valroot.core.evm

import java.net.HttpURLConnection
import java.net.URI
import kotlin.test.Test
import kotlin.test.assertEquals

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

    @Test fun everyCallInABatchCountsTowardTheWaitBeforeTheNext() {
        var now = 1_000_000_000L
        val waits = mutableListOf<Long>()
        val transport =
            HyperEvmSystemTransport(openConnection = { answer() }, clock = { now }, sleep = {
                waits += it
                now += it
            })
        transport.post(batch(3))
        transport.post(batch(1))
        assertEquals(3 * 650L, waits.last())
    }
}
