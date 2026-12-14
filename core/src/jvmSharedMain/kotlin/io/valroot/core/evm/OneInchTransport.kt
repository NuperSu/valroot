package io.valroot.core.evm

import io.valroot.core.storage.PathPacer
import io.valroot.core.storage.openHttpConnection
import io.valroot.core.storage.readCappedUtf8
import io.valroot.core.storage.withHttpConnection
import java.net.HttpURLConnection

/**
 * GETs 1inch's History and Traces paths with the key from [apiKey] as a bearer token; any other path is refused. Requests
 * are spaced at least 1.1 seconds apart across the process, within the free plan's 60 a minute. [beforeRequest] runs
 * before each request and may throw to stop a refresh that was cancelled.
 */
class OneInchTransport(
    private val apiKey: () -> String?,
    private val beforeRequest: () -> Unit = {},
    private val openConnection: (String) -> HttpURLConnection = ::openHttpConnection,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
) {
    private companion object {
        val HISTORY =
            Regex("/history/v2\\.0/history/0x[0-9a-f]{40}/events\\?chainId=[0-9]{1,10}&limit=[0-9]{1,5}(&toTimestampMs=[0-9]{1,15})?")
        val TRACE = Regex("/traces/v1\\.0/chain/[0-9]{1,10}/block-trace/[0-9]{1,12}/tx-hash/0x[0-9a-f]{64}")
        val API_KEY = Regex("[A-Za-z0-9_-]{16,200}")
        const val MAX_RESPONSE_BYTES = 32 * 1024 * 1024
        val pacer = PathPacer(1_100L)
    }

    fun get(path: String): String {
        require(path.matches(HISTORY) || path.matches(TRACE)) { "Unsupported 1inch request" }
        val key = apiKey()?.takeIf { it.isNotEmpty() } ?: throw IllegalStateException("Add a 1inch API key in Settings › Provider access.")
        check(key.matches(API_KEY)) { "The 1inch API key is not valid. Replace it in Settings › Provider access." }
        pacer.await(null, clock, sleep, beforeRequest) {
            throw IllegalStateException("1inch's request limit was reached. Try again shortly.")
        }
        return withHttpConnection(OneInch.BASE_URL + path, openConnection, provider = "1inch") { connection ->
            connection.setRequestProperty("Authorization", "Bearer $key")
            connection.setRequestProperty("Accept", "application/json")
            when (connection.responseCode) {
                429 -> throw IllegalStateException("1inch's request limit was reached. Try again shortly.")
                401, 403 -> throw IllegalStateException("1inch rejected the API key. Replace it in Settings › Provider access.")
                !in 200..299 -> throw IllegalStateException("1inch is unavailable.")
            }
            readCappedUtf8(connection.inputStream, MAX_RESPONSE_BYTES) {
                throw IllegalStateException("1inch returned a response that is too large.")
            }
        }
    }
}
