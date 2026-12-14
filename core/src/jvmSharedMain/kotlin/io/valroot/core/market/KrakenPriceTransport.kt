package io.valroot.core.market

import io.valroot.core.storage.PathPacer
import io.valroot.core.storage.openHttpConnection
import io.valroot.core.storage.readCappedUtf8
import io.valroot.core.storage.retryAfterMillis
import java.net.HttpURLConnection

class KrakenPricePacer(
    private val clock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) {
    private val pacer = PathPacer(1_100L)

    fun await(beforeRequest: () -> Unit) = pacer.await(null, clock, sleep, beforeRequest) { throw KrakenRateLimitedException(it) }

    fun rateLimited(delay: Long) = pacer.block(clock, delay)
}

class KrakenPriceTransport(
    private val openConnection: (String) -> HttpURLConnection = ::openHttpConnection,
    private val pacer: KrakenPricePacer = sharedPacer,
    private val beforeRequest: () -> Unit = {},
    private val wallClock: () -> Long = System::currentTimeMillis,
) {
    companion object {
        private val sharedPacer = KrakenPricePacer()
        private val OHLC_URL = Regex("https://api\\.kraken\\.com/0/public/OHLC\\?pair=XBT(USD|EUR|GBP)&interval=(60|1440)")

        /** Coin chart candles ([KrakenCandles.url]). */
        private val CANDLES_URL =
            Regex("https://api\\.kraken\\.com/0/public/OHLC\\?pair=[A-Z0-9]{4,20}&interval=(5|15|30|60|240|1440|10080)&since=[0-9]{1,12}")
        private val DEPTH_URL = Regex("https://api\\.kraken\\.com/0/public/Depth\\?pair=[A-Z0-9]{4,20}&count=([1-9]|1[0-9]|2[0-5])")
    }

    /** Public OHLC candles for the Bitcoin price series, or a public order book Depth request; both share one pacer. */
    fun get(url: String): String {
        require(url.matches(OHLC_URL) || url.matches(CANDLES_URL) || url.matches(DEPTH_URL))
        pacer.await(beforeRequest)
        val connection = openConnection(url)
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 20_000
            connection.instanceFollowRedirects = false
            val response = connection.responseCode
            if (response == 429) {
                val delay = retryAfterMillis(connection, wallClock, 60_000L, minMillis = 60_000L, maxMillis = 86_400_000L)
                pacer.rateLimited(delay)
                throw KrakenRateLimitedException(delay)
            }
            require(response in 200..299) { "Price provider unavailable" }
            return readCappedUtf8(connection.inputStream, 1_048_576) {
                throw IllegalArgumentException("Price response too large")
            }
        } finally {
            connection.disconnect()
        }
    }
}
