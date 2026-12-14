package io.valroot.core.exchange.bybit

import io.valroot.core.exchange.ExchangeTransport
import io.valroot.core.model.AccountId
import io.valroot.core.storage.PathPacer
import io.valroot.core.storage.openHttpConnection
import io.valroot.core.storage.readCappedUtf8
import io.valroot.core.storage.withHttpConnection
import java.net.HttpURLConnection

/**
 * GETs Bybit's read-only account paths, signed with the account's key and secret from [credentials]; any other path
 * is refused, and neither the key nor the secret appears in a URL, log or error.
 *
 * - **Pacing:** requests are spaced 150 ms apart across the process, and deposit records 650 ms (Bybit allows 100 a
 *   minute). When Bybit answers HTTP 403 for too many requests, nothing is sent for 10 minutes.
 * - **Limits per account:** a `10006` answer waits a second, Bybit's limit window, and tries once more.
 * - **Clock:** a `10002` answer (timestamp outside the receive window) reads Bybit's time, keeps the offset and tries
 *   once more.
 *
 * [beforeRequest] runs before each request and may throw to stop a refresh that was cancelled.
 */
class BybitTransport(
    private val credentials: (AccountId) -> Pair<String, String>?,
    private val beforeRequest: () -> Unit = {},
    private val openConnection: (String) -> HttpURLConnection = ::openHttpConnection,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val wallClock: () -> Long = System::currentTimeMillis,
) : ExchangeTransport<BybitRequest> {
    private companion object {
        val PATHS =
            setOf(
                "/v5/user/query-api",
                "/v5/account/wallet-balance",
                "/v5/asset/transfer/query-account-coins-balance",
                "/v5/asset/asset-overview",
                "/v5/asset/coin/query-info",
                "/v5/account/transaction-log",
                "/v5/asset/fundinghistory",
                "/v5/asset/deposit/query-record",
                "/v5/asset/withdraw/query-record",
                "/v5/asset/exchange/query-convert-history",
                "/v5/position/list",
                "/v5/order/realtime",
                "/v5/order/history",
                "/v5/execution/list",
                "/v5/position/closed-pnl",
            )
        const val TIME_PATH = "/v5/market/time"
        const val BLOCKED_MILLIS = 600_000L
        const val LIMIT_WAIT_MILLIS = 1_000L
        const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
        val RET_CODE = Regex("\"retCode\"\\s*:\\s*(-?\\d+)")
        val pacer = PathPacer(150L, mapOf("/v5/asset/deposit/query-record" to 650L))
    }

    /** Bybit's clock less this device's, learned when Bybit rejects a timestamp. */
    @Volatile private var clockOffset = 0L

    override fun get(
        account: AccountId,
        request: BybitRequest,
    ): String {
        require(request.path in PATHS) { "Unsupported Bybit request" }
        val signer = credentials(account) ?: throw IllegalStateException("Add this Bybit account's API key again.")
        var answer = send(request, signer)
        if (code(answer) == BybitException.CLOCK_SKEW) {
            clockOffset = Bybit.parseServerTime(send(BybitRequest(TIME_PATH), null)) - wallClock()
            answer = send(request, signer)
        }
        if (code(answer) == BybitException.RATE_LIMITED) {
            sleep(LIMIT_WAIT_MILLIS)
            answer = send(request, signer)
        }
        return answer
    }

    private fun code(payload: String) =
        RET_CODE
            .find(payload)
            ?.groupValues
            ?.get(1)
            ?.toIntOrNull()

    private fun send(
        request: BybitRequest,
        signer: Pair<String, String>?,
    ): String {
        pacer.await(request.path, clock, sleep, beforeRequest) {
            throw IllegalStateException("Bybit asked to slow down. It is tried again later.")
        }
        val url = Bybit.BASE_URL + request.path + if (request.query.isEmpty()) "" else "?" + request.queryString
        return withHttpConnection(url, openConnection, provider = "Bybit") { connection ->
            if (signer != null) {
                val timestamp = wallClock() + clockOffset
                Bybit.headers(signer.second, signer.first, timestamp, request).forEach { (name, value) ->
                    connection.setRequestProperty(name, value)
                }
            }
            connection.setRequestProperty("Accept", "application/json")
            when (connection.responseCode) {
                403 -> {
                    pacer.block(clock, BLOCKED_MILLIS)
                    throw IllegalStateException("Bybit asked to slow down. It is tried again later.")
                }
                401 -> throw IllegalStateException("Bybit did not accept this API key.")
                !in 200..299 -> throw IllegalStateException("Bybit is unavailable.")
            }
            readCappedUtf8(connection.inputStream, MAX_RESPONSE_BYTES) {
                throw IllegalStateException("Bybit returned a response that is too large.")
            }
        }
    }
}
