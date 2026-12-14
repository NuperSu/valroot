package io.valroot.core.evm

import io.valroot.core.storage.PathPacer
import io.valroot.core.storage.openHttpConnection
import io.valroot.core.storage.postJson
import io.valroot.core.storage.readCappedUtf8
import io.valroot.core.storage.retryAfterMillis
import io.valroot.core.storage.withHttpConnection
import java.net.HttpURLConnection

private const val RATE_LIMIT_MESSAGE = "Alchemy's request limit was reached. Try again shortly."

/** Spaces Alchemy requests at least 200 ms apart across the process (five per second) and holds a cooldown after a rate limit. */
class AlchemyPacer(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {
    private val pacer = PathPacer(200L)

    fun await(beforeRequest: () -> Unit) =
        pacer.await(null, clock, sleep, beforeRequest) {
            throw IllegalStateException(RATE_LIMIT_MESSAGE)
        }

    fun rateLimited(delayMillis: Long) = pacer.block(clock, delayMillis)
}

/**
 * POSTs JSON to Alchemy's Portfolio APIs and per-network JSON-RPC. [post] accepts only the URL templates from [Alchemy]
 * with their literal `{key}` placeholder; the API key from [apiKey] is inserted into the path and nowhere else.
 * [beforeRequest] runs before each request and may throw to stop a refresh that was cancelled.
 */
class AlchemyTransport(
    private val apiKey: () -> String?,
    private val beforeRequest: () -> Unit = {},
    private val openConnection: (String) -> HttpURLConnection = ::openHttpConnection,
    private val pacer: AlchemyPacer = sharedPacer,
    private val wallClock: () -> Long = System::currentTimeMillis,
) {
    private companion object {
        val sharedPacer = AlchemyPacer()
        val TEMPLATES: Set<String> =
            setOf(Alchemy.transfersUrl(), Alchemy.tokensUrl()) + Alchemy.NETWORKS.map { Alchemy.rpcUrl(it.chainId) }
        val API_KEY = Regex("[A-Za-z0-9_-]{16,100}")
        const val KEY_PLACEHOLDER = "{key}"
        const val MISSING_KEY_MESSAGE = "Add a free Alchemy API key in Settings › Provider access."
        const val INVALID_KEY_MESSAGE = "The Alchemy API key is not valid. Replace it in Settings › Provider access."
        const val REJECTED_KEY_MESSAGE =
            "Alchemy rejected the API key, or this network is not enabled for it in the Alchemy dashboard."
        const val MAX_REQUEST_BYTES = 1024 * 1024
        const val MAX_RESPONSE_BYTES = 16 * 1024 * 1024
        const val MAX_RETRY_AFTER_MILLIS = 60_000L
    }

    fun post(
        url: String,
        body: String,
    ): String {
        require(url in TEMPLATES) { "Unsupported Alchemy request" }
        val payload = body.toByteArray(Charsets.UTF_8)
        require(payload.size <= MAX_REQUEST_BYTES) { "Alchemy request is too large." }
        val key = apiKey()?.takeIf { it.isNotEmpty() } ?: throw IllegalStateException(MISSING_KEY_MESSAGE)
        check(key.matches(API_KEY)) { INVALID_KEY_MESSAGE }
        pacer.await(beforeRequest)
        // Failure messages from the connection layer may contain the keyed URL, so only fixed messages leave this function.
        return withHttpConnection(url.replace(KEY_PLACEHOLDER, key), openConnection, provider = "Alchemy") { connection ->
            connection.postJson(payload, fixedLength = true)
            when (connection.responseCode) {
                429 -> {
                    pacer.rateLimited(retryAfterMillis(connection, wallClock, MAX_RETRY_AFTER_MILLIS, maxMillis = MAX_RETRY_AFTER_MILLIS))
                    throw IllegalStateException(RATE_LIMIT_MESSAGE)
                }
                401, 403 -> throw IllegalStateException(REJECTED_KEY_MESSAGE)
                !in 200..299 -> throw IllegalStateException("Alchemy is unavailable.")
            }
            readCappedUtf8(connection.inputStream, MAX_RESPONSE_BYTES) {
                throw EvmResponseTooLarge("Alchemy returned a response that is too large.")
            }
        }
    }
}
