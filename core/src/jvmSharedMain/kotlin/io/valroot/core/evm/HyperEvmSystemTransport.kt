package io.valroot.core.evm

import io.valroot.core.model.parseBounded
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI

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
    private val openConnection: (String) -> HttpURLConnection = { URI(it).toURL().openConnection() as HttpURLConnection },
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
        val connection =
            try {
                openConnection(HyperEvm.SYSTEM_RPC_URL)
            } catch (_: Exception) {
                throw IllegalStateException("Could not reach HyperEVM.")
            }
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.connectTimeout = 10_000
            connection.readTimeout = 60_000
            connection.instanceFollowRedirects = false
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            when (connection.responseCode) {
                429 -> {
                    synchronized(lock) { blockedUntil = clock() + BLOCK_MILLIS }
                    throw IllegalStateException("HyperEVM asked to slow down. It is tried again later.")
                }
                !in 200..299 -> throw IllegalStateException("HyperEVM is unavailable.")
            }
            return connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    check(output.size() + count <= MAX_RESPONSE_BYTES) { "HyperEVM returned a response that is too large." }
                    output.write(buffer, 0, count)
                }
                output.toByteArray().toString(Charsets.UTF_8)
            }
        } catch (_: SocketTimeoutException) {
            throw IllegalStateException("HyperEVM did not respond in time.")
        } catch (_: IOException) {
            throw IllegalStateException("Could not reach HyperEVM.")
        } finally {
            connection.disconnect()
        }
    }
}
