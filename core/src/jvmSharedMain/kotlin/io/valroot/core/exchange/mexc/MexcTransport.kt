package io.valroot.core.exchange.mexc

import io.valroot.core.exchange.ExchangeTransport
import io.valroot.core.model.AccountId
import io.valroot.core.storage.PathPacer
import io.valroot.core.storage.openHttpConnection
import io.valroot.core.storage.readCappedUtf8
import io.valroot.core.storage.withHttpConnection
import java.net.HttpURLConnection

/**
 * GETs MEXC's read-only account paths, signed with the account's key and secret from [credentials]; any other path is
 * refused. The key travels only in the `X-MEXC-APIKEY` header and the secret never leaves this process.
 *
 * - **Pacing:** requests are at least 0.25 s apart, and account balances 0.6 s (MEXC allows 2 a second).
 * - **Limits:** HTTP 429 stops requests for 10 minutes, as long as MEXC locks an IP that went over its limit.
 * - **Clock:** a `700003` answer reads MEXC's time, keeps the offset and tries once more.
 * - **Errors:** MEXC's error answers are returned as they are, so the caller sees their codes; other failures have
 *   fixed messages.
 *
 * [beforeRequest] runs before each request and may throw to stop a refresh that was cancelled.
 */
class MexcTransport(
    private val credentials: (AccountId) -> Pair<String, String>?,
    private val beforeRequest: () -> Unit = {},
    private val openConnection: (String) -> HttpURLConnection = ::openHttpConnection,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val wallClock: () -> Long = System::currentTimeMillis,
) : ExchangeTransport<MexcRequest> {
    private companion object {
        val SPACING =
            mapOf(
                "/api/v3/uid" to 250L,
                "/api/v3/account" to 600L,
                "/api/v3/ticker/price" to 250L,
                "/api/v3/time" to 250L,
                "/api/v3/capital/config/getall" to 250L,
                "/api/v3/myTrades" to 250L,
                "/api/v3/capital/deposit/hisrec" to 250L,
                "/api/v3/capital/withdraw/history" to 250L,
                "/api/v3/capital/transfer/internal" to 250L,
                "/api/v3/capital/transfer" to 250L,
                "/api/v3/capital/convert" to 250L,
            )
        const val BLOCK_MILLIS = 600_000L
        const val MAX_RESPONSE_BYTES = 16 * 1024 * 1024
        val CLOCK_SKEW = Regex("\"code\"\\s*:\\s*700003\\b")
        val pacer = PathPacer(250L, SPACING)
    }

    /** MEXC's clock less this device's, learned when MEXC rejects a timestamp. */
    @Volatile private var clockOffset = 0L

    override fun get(
        account: AccountId,
        request: MexcRequest,
    ): String {
        require(request.path in SPACING) { "Unsupported MEXC request" }
        val credentials =
            if (request.signed) {
                credentials(account) ?: throw IllegalStateException("Add this MEXC account's API key again.")
            } else {
                null
            }
        var answer = send(request, credentials)
        if (CLOCK_SKEW.containsMatchIn(answer)) {
            clockOffset = Mexc.parseServerTime(send(Mexc.time(), null)) - wallClock()
            answer = send(request, credentials)
        }
        return answer
    }

    private fun send(
        request: MexcRequest,
        credentials: Pair<String, String>?,
    ): String {
        pacer.await(request.path, clock, sleep, beforeRequest) {
            throw IllegalStateException("MEXC asked to slow down. It is tried again later.")
        }
        val url = Mexc.url(request, credentials?.second, wallClock() + clockOffset)
        return withHttpConnection(url, openConnection, provider = "MEXC") { connection ->
            credentials?.let { connection.setRequestProperty("X-MEXC-APIKEY", it.first) }
            connection.setRequestProperty("Accept", "application/json")
            val read = { stream: java.io.InputStream ->
                readCappedUtf8(stream, MAX_RESPONSE_BYTES) {
                    throw IllegalStateException("MEXC returned a response that is too large.")
                }
            }
            when (connection.responseCode) {
                429 -> {
                    pacer.block(clock, BLOCK_MILLIS)
                    throw IllegalStateException("MEXC asked to slow down. It is tried again later.")
                }
                in 200..299 -> read(connection.inputStream)
                // MEXC explains a refused request in its body (a code and a message), which the caller reads.
                in 400..499 -> connection.errorStream?.let(read) ?: throw IllegalStateException("MEXC refused the request.")
                else -> throw IllegalStateException("MEXC is unavailable.")
            }
        }
    }
}
