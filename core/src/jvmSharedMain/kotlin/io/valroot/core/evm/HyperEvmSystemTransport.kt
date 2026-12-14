package io.valroot.core.evm

import io.valroot.core.model.parseBounded
import io.valroot.core.storage.openHttpConnection
import io.valroot.core.storage.postJson
import io.valroot.core.storage.readCappedUtf8
import io.valroot.core.storage.withHttpConnection
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import java.net.HttpURLConnection

/**
 * POSTs JSON-RPC batches to HyperEVM's official RPC ([HyperEvm.SYSTEM_RPC_URL]) that ask only for system transactions
 * by block number ([HyperEvm.SYSTEM_METHOD]); any other method is refused. Requests carry block numbers and no
 * address or key. Hyperliquid does not say how it counts a batch against its limit, so every call in a batch counts:
 * across the process, a batch waits until it and the calls of the past minute together stay within [CALLS_PER_MINUTE].
 * HTTP 429 stops requests for a minute.
 * [beforeRequest] runs before each request and may throw to stop a refresh that was cancelled.
 */
class HyperEvmSystemTransport(
    private val beforeRequest: () -> Unit = {},
    private val openConnection: (String) -> HttpURLConnection = ::openHttpConnection,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {
    private companion object {
        /** Hyperliquid allows 100 HyperEVM JSON-RPC requests a minute per IP address; this leaves a margin. */
        const val CALLS_PER_MINUTE = 90
        const val MINUTE_MILLIS = 60_000L
        const val BLOCK_MILLIS = 60_000L
        const val MAX_RESPONSE_BYTES = 16 * 1024 * 1024
        val lock = Any()

        /** When each recent batch was sent and how many calls it held, oldest first. */
        val recent = ArrayDeque<Pair<Long, Int>>()
        var blockedUntil: Long? = null
    }

    fun post(body: String): String {
        val calls = Json.parseBounded(body).jsonArray
        require(
            calls.size in 1..HyperEvm.BATCH &&
                calls.all { (it as? JsonObject)?.get("method") == JsonPrimitive(HyperEvm.SYSTEM_METHOD) },
        ) { "Unsupported HyperEVM request" }
        synchronized(lock) {
            blockedUntil?.let { if (clock() < it) throw IllegalStateException("HyperEVM asked to slow down. It is tried again later.") }
            while (true) {
                val now = clock()
                while (recent.isNotEmpty() && recent.first().first <= now - MINUTE_MILLIS) recent.removeFirst()
                if (recent.sumOf { it.second } + calls.size <= CALLS_PER_MINUTE) break
                sleep(recent.first().first + MINUTE_MILLIS - now)
            }
            beforeRequest()
            recent.addLast(clock() to calls.size)
        }
        return withHttpConnection(HyperEvm.SYSTEM_RPC_URL, openConnection, provider = "HyperEVM") { connection ->
            connection.postJson(body.toByteArray(Charsets.UTF_8))
            when (connection.responseCode) {
                429 -> {
                    synchronized(lock) { blockedUntil = clock() + BLOCK_MILLIS }
                    throw IllegalStateException("HyperEVM asked to slow down. It is tried again later.")
                }
                !in 200..299 -> throw IllegalStateException("HyperEVM is unavailable.")
            }
            readCappedUtf8(connection.inputStream, MAX_RESPONSE_BYTES) {
                throw IllegalStateException("HyperEVM returned a response that is too large.")
            }
        }
    }
}
