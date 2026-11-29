package io.valroot.core.market

import kotlin.concurrent.Volatile

/**
 * CoinGecko requests someone waits for, such as a coin chart's candles, come first: background price history makes no
 * request for [YIELD_MILLIS] after one, so the two do not spend the free request limit at the same moment.
 */
object CoingeckoPriority {
    const val YIELD_MILLIS = 60_000L

    @Volatile
    private var foregroundAt: Long? = null

    /** Records a request made for what is on screen at [nowMillis]. */
    fun foreground(nowMillis: Long) {
        foregroundAt = nowMillis
    }

    /** Whether background history may request at [nowMillis]: no request for the screen in the last [YIELD_MILLIS]. */
    fun backgroundMayRun(nowMillis: Long): Boolean = foregroundAt?.let { nowMillis - it >= YIELD_MILLIS } ?: true
}
