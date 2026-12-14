package io.valroot.core.exchange.binance

import io.valroot.core.exchange.ExchangeTransport
import io.valroot.core.model.AccountId
import io.valroot.core.storage.PathPacer
import io.valroot.core.storage.openHttpConnection
import io.valroot.core.storage.readCappedUtf8
import io.valroot.core.storage.withHttpConnection
import java.net.HttpURLConnection

/**
 * GETs Binance's read-only account paths, signed with the account's key and secret from [credentials]; any other path
 * is refused. The key travels only in the `X-MBX-APIKEY` header and the secret never leaves this process.
 *
 * - **Pacing:** each path keeps its own spacing, from Binance's weights: withdrawal history 6.5 s (a tenth of the
 *   per-minute allowance each), converts and Pay 1.1 s, Simple Earn 0.8 s, trades 0.25 s, everything else 0.15 s.
 * - **Limits:** HTTP 429 or 418 stops requests for Binance's `Retry-After` (at least a minute, at most an hour).
 * - **Clock:** a `-1021` answer reads Binance's time, keeps the offset and tries once more.
 * - **Errors:** Binance's error answers are returned as they are, so the caller sees their codes; other failures have
 *   fixed messages.
 *
 * [beforeRequest] runs before each request and may throw to stop a refresh that was cancelled.
 */
class BinanceTransport(
    private val credentials: (AccountId) -> Pair<String, String>?,
    private val beforeRequest: () -> Unit = {},
    private val openConnection: (String) -> HttpURLConnection = ::openHttpConnection,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val wallClock: () -> Long = System::currentTimeMillis,
) : ExchangeTransport<BinanceRequest> {
    private companion object {
        val SPACING =
            mapOf(
                "/sapi/v1/account/apiRestrictions" to 150L,
                "/api/v3/account" to 250L,
                "/sapi/v1/asset/wallet/balance" to 150L,
                "/sapi/v1/simple-earn/flexible/position" to 800L,
                "/sapi/v1/simple-earn/locked/position" to 800L,
                "/api/v3/ticker/price" to 250L,
                "/api/v3/time" to 150L,
                "/sapi/v1/capital/config/getall" to 150L,
                "/api/v3/myTrades" to 250L,
                "/sapi/v1/capital/deposit/hisrec" to 150L,
                "/sapi/v1/capital/withdraw/history" to 6_500L,
                "/sapi/v1/convert/tradeFlow" to 1_100L,
                "/sapi/v1/asset/dribblet" to 150L,
                "/sapi/v1/asset/assetDividend" to 150L,
                "/sapi/v1/simple-earn/flexible/history/rewardsRecord" to 800L,
                "/sapi/v1/simple-earn/locked/history/rewardsRecord" to 800L,
                "/sapi/v1/pay/transactions" to 1_100L,
                "/sapi/v1/fiat/payments" to 150L,
                "/sapi/v1/c2c/orderMatch/listUserOrderHistory" to 150L,
            )
        const val MIN_BLOCK_MILLIS = 60_000L
        const val MAX_BLOCK_MILLIS = 3_600_000L
        const val MAX_RESPONSE_BYTES = 16 * 1024 * 1024
        val CLOCK_SKEW = Regex("\"code\"\\s*:\\s*-1021\\b")
        val pacer = PathPacer(150L, SPACING)
    }

    /** Binance's clock less this device's, learned when Binance rejects a timestamp. */
    @Volatile private var clockOffset = 0L

    override fun get(
        account: AccountId,
        request: BinanceRequest,
    ): String {
        require(request.path in SPACING) { "Unsupported Binance request" }
        val credentials =
            if (request.signed) {
                credentials(account) ?: throw IllegalStateException("Add this Binance account's API key again.")
            } else {
                null
            }
        var answer = send(request, credentials)
        if (CLOCK_SKEW.containsMatchIn(answer)) {
            clockOffset = BinanceParsers.parseServerTime(send(Binance.time(), null)) - wallClock()
            answer = send(request, credentials)
        }
        return answer
    }

    private fun send(
        request: BinanceRequest,
        credentials: Pair<String, String>?,
    ): String {
        pacer.await(request.path, clock, sleep, beforeRequest) {
            throw IllegalStateException("Binance asked to slow down. It is tried again later.")
        }
        val url = Binance.url(request, credentials?.second, wallClock() + clockOffset)
        return withHttpConnection(url, openConnection, provider = "Binance") { connection ->
            credentials?.let { connection.setRequestProperty("X-MBX-APIKEY", it.first) }
            connection.setRequestProperty("Accept", "application/json")
            val read = { stream: java.io.InputStream ->
                readCappedUtf8(stream, MAX_RESPONSE_BYTES) {
                    throw IllegalStateException("Binance returned a response that is too large.")
                }
            }
            when (val code = connection.responseCode) {
                429, 418 -> {
                    val wait =
                        (connection.getHeaderField("Retry-After")?.toLongOrNull()?.times(1000) ?: MIN_BLOCK_MILLIS)
                            .coerceIn(MIN_BLOCK_MILLIS, MAX_BLOCK_MILLIS)
                    pacer.block(clock, wait)
                    throw IllegalStateException("Binance asked to slow down. It is tried again later.")
                }
                in 200..299 -> read(connection.inputStream)
                // Binance explains a refused request in its body (a code and a message), which the caller reads.
                in 400..499 -> connection.errorStream?.let(read) ?: throw IllegalStateException("Binance refused the request.")
                else -> throw IllegalStateException("Binance is unavailable.")
            }
        }
    }
}
