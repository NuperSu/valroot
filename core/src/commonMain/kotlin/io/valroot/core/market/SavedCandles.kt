package io.valroot.core.market

/**
 * CoinGecko's candle lengths with the `days` values that return each, shortest window first. A gap since the newest
 * saved candle of a length up to [fillableMillis] is built from shorter candles instead of being fetched.
 */
internal enum class CoingeckoTier(
    val intervalMillis: Long,
    val days: List<Int>,
    val keepMillis: Long,
    val fillableMillis: Long,
) {
    HALF_HOUR(30 * MINUTE_MILLIS, listOf(1), 2 * DAY_MILLIS, 0),
    FOUR_HOURS(4 * HOUR_MILLIS, listOf(7, 30), 31 * DAY_MILLIS, DAY_MILLIS),
    FOUR_DAYS(4 * DAY_MILLIS, listOf(90, 180, 365), 370 * DAY_MILLIS, 30 * DAY_MILLIS),
    ;

    val finer: CoingeckoTier? get() = entries.getOrNull(ordinal - 1)

    /** The shortest of [days] reaching [spanMillis] back, or the longest. */
    fun daysCovering(spanMillis: Long): Int = days.firstOrNull { it * DAY_MILLIS >= spanMillis } ?: days.last()

    companion object {
        fun of(days: Int): CoingeckoTier = entries.first { days <= it.days.last() }
    }
}

/**
 * CoinGecko candles of one coin in one currency, saved in [store] so each chart asks only for what is missing:
 * - A length whose saved candles do not reach back to the range start is fetched for the range, once: only when that
 *   request reaches further back than what is saved.
 * - After that, a gap since its newest saved candle is fetched with the shortest window covering it, or, when shorter
 *   candles can cover it ([CoingeckoTier.fillableMillis]), built from them and saved.
 * - Nothing is fetched again within [FRESH_MILLIS] of the last fetch of a length.
 * CoinGecko lists closed candles only; the candle still forming is combined from shorter ones.
 */
internal class CoingeckoCandleHistory(
    private val store: CandleStore,
    private val coin: String,
    private val currency: String,
    private val now: Long,
    private val fetch: (days: Int) -> List<MarketCandle>,
) {
    private fun series(tier: CoingeckoTier) = store.series(SOURCE, coin, currency, tier.intervalMillis)

    /**
     * Candles of [tier] closing after [fromMillis], with the one still forming last. A failed request leaves what is
     * saved when earlier requests reached back to [fromMillis]; otherwise the failure is thrown.
     */
    fun candles(
        tier: CoingeckoTier,
        fromMillis: Long,
    ): List<MarketCandle> {
        val forming =
            try {
                refresh(tier, fromMillis)
            } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val covered = series(tier).coveredFrom
                if (covered == null || covered > fromMillis) throw failure
                null
            }
        return store.candles(series(tier), fromMillis) + listOfNotNull(forming)
    }

    /** Brings [tier] up to date back to [fromMillis] and returns its candle still forming, built from shorter ones. */
    private fun refresh(
        tier: CoingeckoTier,
        fromMillis: Long,
    ): MarketCandle? {
        val series = series(tier)
        val span = store.span(series)
        val wanted = tier.daysCovering(now - fromMillis)
        val covered = series.coveredFrom
        val days =
            when {
                covered == null -> wanted
                // Not asked back to the start: the range's own request, when it reaches further back than earlier ones.
                covered > fromMillis && now - wanted * DAY_MILLIS < covered -> wanted
                now - series.fetchedAt < FRESH_MILLIS -> null
                span == null -> wanted
                now - span.second > tier.fillableMillis && now - span.second > tier.intervalMillis -> tier.daysCovering(now - span.second)
                else -> null
            }
        if (days != null) {
            val fetched = fetch(days)
            store.save(series, fetched, now, now - days * DAY_MILLIS)
            store.prune(series, now - tier.keepMillis)
        }
        val newest = (if (days == null) span else store.span(series))?.second ?: return null
        val finer = tier.finer ?: return null
        try {
            refresh(finer, newest)
        } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Without shorter candles the closed ones still show.
            return null
        }
        return rollUp(tier, series, newest)
    }

    /**
     * Builds [tier]'s candles after [lastClose] from shorter saved candles: each length's whole buckets are saved as
     * closed candles, and the last partial one is returned as the candle forming.
     */
    private fun rollUp(
        tier: CoingeckoTier,
        series: CandleStore.Series,
        lastClose: Long,
    ): MarketCandle? {
        val pieces = pieces(tier, lastClose)
        if (pieces.isEmpty()) return null
        val buckets = pieces.groupBy { (it.openMillis - lastClose) / tier.intervalMillis }
        val covered = pieces.last().closeMillis
        val closed = mutableListOf<MarketCandle>()
        var forming: MarketCandle? = null
        buckets.toSortedMap().forEach { (index, group) ->
            val start = lastClose + index * tier.intervalMillis
            val end = start + tier.intervalMillis
            val candle = CoingeckoCandles.forming(start, group) ?: return@forEach
            if (covered >= end) closed += candle.copy(closeMillis = end, forming = false) else forming = candle
        }
        if (closed.isNotEmpty()) store.save(series, closed, null)
        return forming
    }

    /** Shorter saved candles opening at or after [after], each length taking over where the longer one ends. */
    private fun pieces(
        tier: CoingeckoTier,
        after: Long,
    ): List<MarketCandle> {
        val finer = tier.finer ?: return emptyList()
        val saved = store.candles(series(finer), after).filter { it.openMillis >= after }
        return saved + pieces(finer, saved.lastOrNull()?.closeMillis ?: after)
    }

    companion object {
        const val SOURCE = "coingecko"

        /** A length fetched this recently is not asked for again. */
        const val FRESH_MILLIS = 3 * MINUTE_MILLIS
    }
}

/**
 * Kraken candles of one pair at one length, saved in [store]: each request asks only from the newest saved candle
 * (`since`), or from the range start when the saved ones do not reach it, and none within
 * [CoingeckoCandleHistory.FRESH_MILLIS] of the last. Kraken's last row is the candle still forming; it is not saved.
 */
internal class KrakenCandleHistory(
    private val store: CandleStore,
    private val pair: KrakenPair,
    private val coin: String,
    private val minutes: Int,
    private val now: Long,
    private val fetch: (sinceMillis: Long) -> List<MarketCandle>,
) {
    fun candles(fromMillis: Long): List<MarketCandle> {
        val interval = minutes * MINUTE_MILLIS
        val series = store.series("kraken:${pair.display}", coin, pair.quote, interval)
        val span = store.span(series)
        val reaches = (series.coveredFrom ?: Long.MAX_VALUE) <= fromMillis
        var forming: MarketCandle? = null
        if (!reaches || now - series.fetchedAt >= CoingeckoCandleHistory.FRESH_MILLIS) {
            val since = if (reaches && span != null) span.second - interval else fromMillis
            val rows = fetch(since)
            store.save(series, rows, now, since)
            store.prune(series, now - KRAKEN_ROWS * interval)
            forming = rows.lastOrNull()?.takeIf { it.forming }
        }
        return store.candles(series, fromMillis) + listOfNotNull(forming)
    }

    private companion object {
        /** Kraken returns at most this many candles per request. */
        const val KRAKEN_ROWS = 720
    }
}

private const val MINUTE_MILLIS = 60_000L
private const val HOUR_MILLIS = 60 * MINUTE_MILLIS
private const val DAY_MILLIS = 24 * HOUR_MILLIS
