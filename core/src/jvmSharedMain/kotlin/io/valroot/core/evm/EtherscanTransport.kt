package io.valroot.core.evm

import io.valroot.core.storage.PathPacer
import io.valroot.core.storage.openHttpConnection
import io.valroot.core.storage.readCappedUtf8
import io.valroot.core.storage.withHttpConnection
import java.net.HttpURLConnection

/**
 * GETs [Etherscan] queries (HyperEVM internal transactions by address only) from Etherscan's V2 API with the key from
 * [apiKey], which is appended to the URL and appears in no message. Requests are at least 250 ms apart across the
 * process; HTTP 429 stops requests for a minute. [beforeRequest] runs before each request and may throw to cancel.
 */
class EtherscanTransport(
    private val apiKey: () -> String?,
    private val beforeRequest: () -> Unit = {},
    private val openConnection: (String) -> HttpURLConnection = ::openHttpConnection,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {
    private companion object {
        const val BLOCK_MILLIS = 60_000L
        const val MAX_RESPONSE_BYTES = 32 * 1024 * 1024
        val KEY = Regex("[A-Za-z0-9]{20,64}")
        val pacer = PathPacer(250L)
    }

    fun get(query: String): String {
        require(Etherscan.allowed(query)) { "Unsupported Etherscan request" }
        val key =
            apiKey()?.takeIf { it.matches(KEY) }
                ?: throw IllegalStateException("Add an Etherscan API key in Settings › Provider access.")
        pacer.await(null, clock, sleep, beforeRequest) {
            throw IllegalStateException("Etherscan asked to slow down. It is tried again later.")
        }
        // Messages from the connection layer may contain the keyed URL, so only fixed messages leave this function.
        return withHttpConnection(Etherscan.BASE_URL + query + "&apikey=" + key, openConnection, provider = "Etherscan") { connection ->
            connection.requestMethod = "GET"
            connection.setRequestProperty("Accept", "application/json")
            when (connection.responseCode) {
                429 -> {
                    pacer.block(clock, BLOCK_MILLIS)
                    throw IllegalStateException("Etherscan asked to slow down. It is tried again later.")
                }
                !in 200..299 -> throw IllegalStateException("Etherscan is unavailable.")
            }
            readCappedUtf8(connection.inputStream, MAX_RESPONSE_BYTES) {
                throw IllegalStateException("Etherscan returned a response that is too large.")
            }
        }
    }
}
