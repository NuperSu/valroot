package io.valroot.core.evm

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
 * the next batch waits [INTERVAL_MILLIS] per call of the previous one, across the process. HTTP 429 stops requests for
 * a minute.
 * [beforeRequest] runs before each request and may throw to stop a refresh that was cancelled.
 */
class HyperEvmSystemTransport(
    private val beforeRequest: () -> Unit = {},
    private val openConnection: (String) -> HttpURLConnection = { URI(it).toURL().openConnection() as HttpURLConnection },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {
    private companion object {
        /** Hyperliquid allows 100 HyperEVM JSON-RPC requests a minute per IP address; this keeps calls under 93. */
        const val INTERVAL_MILLIS = 650L
        const val BLOCK_MILLIS = 60_000L
        const val MAX_RESPONSE_BYTES = 16 * 1024 * 1024
        val lock = Any()
        var nextAt: Long? = null
        var blockedUntil: Long? = null
    }

    fun post(body: String): String {
        val calls = Json.parseToJsonElement(body).jsonArray
        require(
            calls.size in 1..HyperEvm.BATCH &&
                calls.all { (it as? JsonObject)?.get("method") == JsonPrimitive(HyperEvm.SYSTEM_METHOD) },
        ) { "Unsupported HyperEVM request" }
        synchronized(lock) {
            blockedUntil?.let { if (clock() < it) throw IllegalStateException("HyperEVM asked to slow down. It is tried again later.") }
            nextAt?.let { at -> (at - clock()).takeIf { it > 0 }?.let(sleep) }
            beforeRequest()
            nextAt = clock() + INTERVAL_MILLIS * calls.size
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
