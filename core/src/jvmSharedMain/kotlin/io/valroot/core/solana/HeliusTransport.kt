package io.valroot.core.solana

import io.valroot.core.storage.PathPacer
import io.valroot.core.storage.openHttpConnection
import io.valroot.core.storage.postJson
import io.valroot.core.storage.readCappedUtf8
import io.valroot.core.storage.retryAfterMillis
import io.valroot.core.storage.withHttpConnection
import java.net.HttpURLConnection

private const val RATE_LIMIT_MESSAGE = "Helius's request limit was reached. Try again shortly."

/**
 * Spaces Helius requests across the process: RPC methods at least 120 ms apart (under the free plan's 10 per second)
 * and DAS asset lookups 500 ms apart (its 2 per second), with a cooldown after a rate limit.
 */
class HeliusPacer(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {
    private val pacer = PathPacer(120L, mapOf("assets" to 500L))

    fun await(
        assets: Boolean,
        beforeRequest: () -> Unit,
    ) = pacer.await(if (assets) "assets" else null, clock, sleep, beforeRequest) { throw IllegalStateException(RATE_LIMIT_MESSAGE) }

    fun rateLimited(delayMillis: Long) = pacer.block(clock, delayMillis)
}

/**
 * POSTs JSON-RPC bodies built by [Helius] to Helius's mainnet endpoint. Only [Helius.METHODS] are sent; the key from
 * [apiKey] goes into the query string and appears in no message. [beforeRequest] runs before each request and may
 * throw to stop a refresh that was cancelled.
 */
class HeliusTransport(
    private val apiKey: () -> String?,
    private val beforeRequest: () -> Unit = {},
    private val openConnection: (String) -> HttpURLConnection = ::openHttpConnection,
    private val pacer: HeliusPacer = sharedPacer,
    private val wallClock: () -> Long = System::currentTimeMillis,
) {
    private companion object {
        val sharedPacer = HeliusPacer()
        val API_KEY = Regex("[A-Za-z0-9-]{20,100}")
        const val MISSING_KEY_MESSAGE = "Add a free Helius API key in Settings › Provider access."
        const val INVALID_KEY_MESSAGE = "The Helius API key is not valid. Replace it in Settings › Provider access."
        const val REJECTED_KEY_MESSAGE = "Helius rejected the API key. Replace it in Settings › Provider access."
        const val MAX_REQUEST_BYTES = 256 * 1024
        const val MAX_RESPONSE_BYTES = 32 * 1024 * 1024
        const val MAX_RETRY_AFTER_MILLIS = 60_000L
    }

    fun post(body: String): String {
        val method = Helius.methodOf(body)
        require(method in Helius.METHODS) { "Unsupported Helius request" }
        val payload = body.toByteArray(Charsets.UTF_8)
        require(payload.size <= MAX_REQUEST_BYTES) { "Helius request is too large." }
        val key = apiKey()?.takeIf { it.isNotEmpty() } ?: throw IllegalStateException(MISSING_KEY_MESSAGE)
        check(key.matches(API_KEY)) { INVALID_KEY_MESSAGE }
        pacer.await(method == Helius.ASSETS, beforeRequest)
        // Failure messages from the connection layer may contain the keyed URL, so only fixed messages leave this function.
        return withHttpConnection("${Helius.URL}?api-key=$key", openConnection, provider = "Helius") { connection ->
            connection.postJson(payload, fixedLength = true)
            when (connection.responseCode) {
                429 -> {
                    pacer.rateLimited(retryAfterMillis(connection, wallClock, MAX_RETRY_AFTER_MILLIS, maxMillis = MAX_RETRY_AFTER_MILLIS))
                    throw IllegalStateException(RATE_LIMIT_MESSAGE)
                }
                401 -> throw IllegalStateException(REJECTED_KEY_MESSAGE)
                403 -> if (method == Helius.HISTORY) throw HeliusRpcException(403) else throw IllegalStateException(REJECTED_KEY_MESSAGE)
                !in 200..299 -> throw IllegalStateException("Helius is unavailable.")
            }
            readCappedUtf8(connection.inputStream, MAX_RESPONSE_BYTES) {
                throw IllegalStateException("Helius returned a response that is too large.")
            }
        }
    }
}
