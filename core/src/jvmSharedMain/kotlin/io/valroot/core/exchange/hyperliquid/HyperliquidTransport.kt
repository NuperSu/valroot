package io.valroot.core.exchange.hyperliquid

import io.valroot.core.exchange.ExchangeTransport
import io.valroot.core.model.AccountId
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI

/**
 * Spaces Hyperliquid requests across the process by weight: Hyperliquid allows 1,200 a minute per IP address, so each
 * request waits until the weight of the ones before it has drained at 20 a second. HTTP 429 stops requests for a minute.
 */
class HyperliquidPacer(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {
    private var readyAt: Long? = null
    private var blockedUntil: Long? = null

    @Synchronized
    fun await(
        weight: Int,
        beforeRequest: () -> Unit,
    ) {
        blockedUntil?.let { if (clock() < it) throw HyperliquidException(429, RATE_LIMITED) }
        readyAt?.let { at -> (at - clock()).takeIf { it > 0 }?.let(sleep) }
        beforeRequest()
        readyAt = clock() + weight * MILLIS_PER_WEIGHT
    }

    /** Adds weight learned from the answer, such as fills returned. */
    @Synchronized
    fun charge(weight: Int) {
        readyAt = (readyAt ?: clock()) + weight * MILLIS_PER_WEIGHT
    }

    @Synchronized
    fun rateLimited() {
        blockedUntil = clock() + BLOCK_MILLIS
    }

    companion object {
        const val MILLIS_PER_WEIGHT = 50L
        const val BLOCK_MILLIS = 60_000L
        const val RATE_LIMITED = "Hyperliquid asked to slow down. It is tried again later."

        /** The pacer every transport in this process shares, since the limit is per IP address. */
        val shared = HyperliquidPacer()
    }
}

/**
 * POSTs info requests built by [Hyperliquid] to `api.hyperliquid.xyz/info`. Only [Hyperliquid.TYPES] are sent, and
 * nothing carries a credential: the request names the account by its public address. Balance reads weigh 2,
 * `userRole` 60, other reads 20, and fills one more per 20 returned ([HyperliquidPacer]). Failures have fixed messages
 * that name no address.
 *
 * [beforeRequest] runs before each request and may throw to stop a refresh that was cancelled.
 */
class HyperliquidTransport(
    private val beforeRequest: () -> Unit = {},
    private val openConnection: (String) -> HttpURLConnection = { URI(it).toURL().openConnection() as HttpURLConnection },
    private val pacer: HyperliquidPacer = HyperliquidPacer.shared,
) : ExchangeTransport<HyperliquidRequest> {
    private companion object {
        const val MAX_RESPONSE_BYTES = 32 * 1024 * 1024
        val LIGHT = setOf("spotClearinghouseState", "clearinghouseState")
        val ITEM_MARKERS =
            mapOf(
                "userFillsByTime" to "\"tid\":",
                "userFunding" to "\"fundingRate\":",
                "historicalOrders" to "\"statusTimestamp\":",
                "candleSnapshot" to "\"T\":",
            )
    }

    override fun get(
        account: AccountId,
        request: HyperliquidRequest,
    ): String {
        require(request.type in Hyperliquid.TYPES && request.body.contains("\"type\":\"${request.type}\"")) {
            "Unsupported Hyperliquid request"
        }
        pacer.await(weight(request.type), beforeRequest)
        val answer = send(request)
        // Candle answers add one unit per 60 candles; account-history answers add one per 20 items.
        ITEM_MARKERS[request.type]?.let { marker ->
            val perWeight = if (request.type == "candleSnapshot") 60 else 20
            pacer.charge((answer.split(marker).size - 1 + perWeight - 1) / perWeight)
        }
        return answer
    }

    private fun weight(type: String): Int =
        when (type) {
            in LIGHT -> 2
            "userRole" -> 60
            else -> 20
        }

    private fun send(request: HyperliquidRequest): String {
        val connection =
            try {
                openConnection(Hyperliquid.URL)
            } catch (_: Exception) {
                throw HyperliquidException(-1, "Could not reach Hyperliquid.")
            }
        try {
            connection.requestMethod = "POST"
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Accept", "application/json")
            connection.connectTimeout = 10_000
            connection.readTimeout = 60_000
            connection.instanceFollowRedirects = false
            connection.outputStream.use { it.write(request.body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            when {
                code == 429 -> {
                    pacer.rateLimited()
                    throw HyperliquidException(429, HyperliquidPacer.RATE_LIMITED)
                }
                code in 200..299 -> return read(connection.inputStream)
                code in 300..399 -> throw IllegalStateException("Hyperliquid answered from an unexpected place.")
                code in 400..499 -> throw HyperliquidException(code, "Hyperliquid refused the request.")
                else -> throw HyperliquidException(code, "Hyperliquid is unavailable.")
            }
        } catch (_: SocketTimeoutException) {
            throw HyperliquidException(-1, "Hyperliquid did not respond in time.")
        } catch (_: IOException) {
            throw HyperliquidException(-1, "Could not reach Hyperliquid.")
        } finally {
            connection.disconnect()
        }
    }

    private fun read(stream: InputStream): String =
        stream.use { input ->
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                check(output.size() + count <= MAX_RESPONSE_BYTES) { "Hyperliquid returned a response that is too large." }
                output.write(buffer, 0, count)
            }
            output.toByteArray().toString(Charsets.UTF_8)
        }
}
