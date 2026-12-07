package io.valroot.core.evm

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI

/**
 * GETs [Etherscan] queries (HyperEVM internal transactions by address only) from Etherscan's V2 API with the key from
 * [apiKey], which is appended to the URL and appears in no message. Requests are at least 250 ms apart across the
 * process; HTTP 429 stops requests for a minute. [beforeRequest] runs before each request and may throw to cancel.
 */
class EtherscanTransport(
    private val apiKey: () -> String?,
    private val beforeRequest: () -> Unit = {},
    private val openConnection: (String) -> HttpURLConnection = { URI(it).toURL().openConnection() as HttpURLConnection },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {
    private companion object {
        const val INTERVAL_MILLIS = 250L
        const val BLOCK_MILLIS = 60_000L
        const val MAX_RESPONSE_BYTES = 32 * 1024 * 1024
        val KEY = Regex("[A-Za-z0-9]{20,64}")
        val lock = Any()
        var lastAt: Long? = null
        var blockedUntil: Long? = null
    }

    fun get(query: String): String {
        require(Etherscan.allowed(query)) { "Unsupported Etherscan request" }
        val key =
            apiKey()?.takeIf { it.matches(KEY) }
                ?: throw IllegalStateException("Add an Etherscan API key in Settings › Provider access.")
        synchronized(lock) {
            blockedUntil?.let { if (clock() < it) throw IllegalStateException("Etherscan asked to slow down. It is tried again later.") }
            lastAt?.let { previous -> (INTERVAL_MILLIS - (clock() - previous)).takeIf { it > 0 }?.let(sleep) }
            beforeRequest()
            lastAt = clock()
        }
        // Messages from the connection layer may contain the keyed URL, so only fixed messages leave this function.
        val connection =
            try {
                openConnection(Etherscan.BASE_URL + query + "&apikey=" + key)
            } catch (_: Exception) {
                throw IllegalStateException("Could not reach Etherscan.")
            }
        try {
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept", "application/json")
            connection.connectTimeout = 10_000
            connection.readTimeout = 60_000
            connection.instanceFollowRedirects = false
            when (connection.responseCode) {
                429 -> {
                    synchronized(lock) { blockedUntil = clock() + BLOCK_MILLIS }
                    throw IllegalStateException("Etherscan asked to slow down. It is tried again later.")
                }
                !in 200..299 -> throw IllegalStateException("Etherscan is unavailable.")
            }
            return connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    check(output.size() + count <= MAX_RESPONSE_BYTES) { "Etherscan returned a response that is too large." }
                    output.write(buffer, 0, count)
                }
                output.toByteArray().toString(Charsets.UTF_8)
            }
        } catch (_: SocketTimeoutException) {
            throw IllegalStateException("Etherscan did not respond in time.")
        } catch (_: IOException) {
            throw IllegalStateException("Could not reach Etherscan.")
        } finally {
            connection.disconnect()
        }
    }
}
