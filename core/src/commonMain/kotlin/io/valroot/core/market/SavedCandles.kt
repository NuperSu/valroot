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
     * Candles of [tier] closing after [fromMillis]: the saved ones, then those built from shorter candles, the one still
     * forming last. A failed request leaves what is saved when earlier requests reached back to [fromMillis], marked
     * [CandleSeries.stale] by the caller through [failed]; otherwise the failure is thrown.
     */
    fun candles(
        tier: CoingeckoTier,
        fromMillis: Long,
    ): List<MarketCandle> {
        failed = false
        val built =
            try {
                refresh(tier, fromMillis)
            } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                val covered = series(tier).coveredFrom
                if (covered == null || covered > fromMillis) throw failure
                failed = true
                emptyList()
            }
        return store.candles(series(tier), fromMillis) + built
    }

    /** Whether the last [candles] call showed saved candles because a request failed. */
    var failed = false
        private set

    /** Brings [tier] up to date back to [fromMillis] and returns its candles built from shorter ones, not yet saved. */
    private fun refresh(
        tier: CoingeckoTier,
        fromMillis: Long,
    ): List<MarketCandle> {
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
        if (days != null) fetchInto(tier, days)
        val finer = tier.finer ?: return emptyList()
        val newest = store.span(series)?.second ?: return emptyList()
        try {
            refresh(finer, newest)
        } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
            return emptyList()
        }
        val built = rollUp(tier, newest)
        // Shorter candles with a hole cannot make this length's candle; the provider's own fills it once not fresh.
        if (built.gap && days == null && now - series(tier).fetchedAt >= FRESH_MILLIS) {
            fetchInto(tier, tier.daysCovering(now - newest))
            return rollUp(tier, store.span(series)?.second ?: newest).candles
        }
        return built.candles
    }

    private fun fetchInto(
        tier: CoingeckoTier,
        days: Int,
    ) {
        val series = series(tier)
        store.save(series, fetch(days), now, now - days * DAY_MILLIS)
        store.prune(series, now - tier.keepMillis)
    }

    /** Candles built from shorter ones, and whether a historical bucket needs a native candle. */
    private class Built(
        val candles: List<MarketCandle>,
        val gap: Boolean,
    )

    /**
     * Builds [tier]'s candles after [lastClose] from shorter saved candles. A bucket whose pieces cover it without a hole
     * is complete. Only the unbroken run of complete buckets after [lastClose] is saved, so gaps stay eligible for a
     * native fetch. A contiguous prefix of the current bucket can be shown while it forms.
     */
    private fun rollUp(
        tier: CoingeckoTier,
        lastClose: Long,
    ): Built {
        val pieces = pieces(tier, lastClose)
        val buckets = pieces.groupBy { (it.openMillis - lastClose) / tier.intervalMillis }.entries.sortedBy { it.key }
        val saved = mutableListOf<MarketCandle>()
        val shown = mutableListOf<MarketCandle>()
        var unbroken = true
        var gap = false
        var expected = 0L
        buckets.forEach { (index, group) ->
            val start = lastClose + index * tier.intervalMillis
            val end = start + tier.intervalMillis
            val skipped = index != expected
            val lastPieceClose = group.last().closeMillis
            val contiguous =
                group.first().openMillis - start <= TOLERANCE_MILLIS &&
                    lastPieceClose <= end &&
                    group.zipWithNext().all { (a, b) -> b.openMillis - a.closeMillis <= TOLERANCE_MILLIS }
            val complete = contiguous && end <= now && end - lastPieceClose <= TOLERANCE_MILLIS
            if (skipped || (!complete && end <= now)) {
                unbroken = false
                gap = true
            }
            expected = index + 1
            val candle = CoingeckoCandles.forming(start, group) ?: return@forEach
            when {
                complete && unbroken -> saved += candle.copy(closeMillis = end, forming = false)
                complete -> shown += candle.copy(closeMillis = end, forming = false)
                contiguous && now in start until end && lastPieceClose <= now -> shown += candle
            }
        }
        val nextBucketEnd = lastClose + (expected + 1) * tier.intervalMillis
        if (nextBucketEnd <= now) gap = true
        if (saved.isNotEmpty()) store.save(series(tier), saved)
        return Built(shown, gap)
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

        /** Shorter candles this close together, or to a bucket's edge, leave no hole. */
        const val TOLERANCE_MILLIS = MINUTE_MILLIS

        /** A length fetched this recently is not asked for again. */
        const val FRESH_MILLIS = 3 * MINUTE_MILLIS
    }
}

/**
 * Kraken candles of one pair at one length, saved in [store]: each request asks only from the newest saved candle
 * (`since`), or from the range start when earlier requests did not reach it, and none within
 * [CoingeckoCandleHistory.FRESH_MILLIS] of the last. Kraken's last row is the candle still forming: it is kept in this
 * process ([KrakenFormingCandles]) rather than saved, so it shows between requests. A failed refresh leaves the saved
 * candles when earlier requests reached the range start ([failed]); otherwise the failure is thrown.
 */
internal class KrakenCandleHistory(
    private val store: CandleStore,
    private val pair: KrakenPair,
    private val coin: String,
    private val minutes: Int,
    private val now: Long,
    private val fetch: (sinceMillis: Long) -> List<MarketCandle>,
) {
    /** Whether the last [candles] call showed saved candles because a request failed. */
    var failed = false
        private set

    fun candles(fromMillis: Long): List<MarketCandle> {
        val interval = minutes * MINUTE_MILLIS
        val series = store.series("kraken:${pair.display}", coin, pair.quote, interval)
        val span = store.span(series)
        val reaches = (series.coveredFrom ?: Long.MAX_VALUE) <= fromMillis
        failed = false
        if (!reaches || now - series.fetchedAt >= CoingeckoCandleHistory.FRESH_MILLIS) {
            val since = if (reaches && span != null) span.second - interval else fromMillis
            try {
                val rows = fetch(since)
                store.save(series, rows, now, since)
                store.prune(series, now - KRAKEN_ROWS * interval)
                KrakenFormingCandles.put(series.id, rows.lastOrNull()?.takeIf { it.forming })
            } catch (cancelled: kotlin.coroutines.cancellation.CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (!reaches) throw failure
                failed = true
            }
        }
        val saved = store.candles(series, fromMillis)
        val forming =
            KrakenFormingCandles.get(series.id)?.takeIf { candle ->
                now < candle.closeMillis && (saved.lastOrNull()?.let { candle.openMillis >= it.closeMillis } ?: true)
            }
        return saved + listOfNotNull(forming)
    }

    private companion object {
        /** Kraken returns at most this many candles per request. */
        const val KRAKEN_ROWS = 720
    }
}

/** Kraken's latest forming candle per saved candle series, in this process. */
internal object KrakenFormingCandles {
    private val candles = mutableMapOf<Long, MarketCandle>()
    private val lock = kotlinx.atomicfu.locks.SynchronizedObject()

    fun get(series: Long): MarketCandle? = kotlinx.atomicfu.locks.synchronized(lock) { candles[series] }

    fun put(
        series: Long,
        candle: MarketCandle?,
    ) = kotlinx.atomicfu.locks.synchronized(lock) {
        if (candle == null) candles.remove(series) else candles[series] = candle
    }
}

private const val MINUTE_MILLIS = 60_000L
private const val HOUR_MILLIS = 60 * MINUTE_MILLIS
private const val DAY_MILLIS = 24 * HOUR_MILLIS
