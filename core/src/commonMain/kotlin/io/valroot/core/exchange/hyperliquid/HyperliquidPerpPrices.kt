package io.valroot.core.exchange.hyperliquid

import io.valroot.core.application.RefreshCancelled
import io.valroot.core.exchange.RequestBudget
import io.valroot.core.market.CandleStore
import io.valroot.core.market.MarketCandle
import io.valroot.core.model.ExactDecimal
import io.valroot.core.storage.SqliteDatabase
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlin.coroutines.cancellation.CancellationException

/** Device-local first-DEX perpetual trade closes, used as an approximation of historical marks. */
internal class HyperliquidPerpPrices(
    db: SqliteDatabase,
) {
    private val store = CandleStore(db)

    /** Closed prices only, with no carry across a missing candle; finer saved intervals take precedence. */
    fun prices(
        instruments: Set<String>,
        times: List<Long>,
    ): Map<String, Map<Long, ExactDecimal>> {
        if (times.isEmpty()) return emptyMap()
        return instruments.associateWith { coin ->
            val found = mutableMapOf<Long, ExactDecimal>()
            for (tier in TIERS.sortedBy { it.millis }) {
                val series = store.findSeries(SOURCE, coin, CURRENCY, tier.millis) ?: continue
                val candles = store.candles(series, (times.min() - tier.millis).coerceAtLeast(0))
                val sorted = times.filter { it !in found }.sorted()
                var index = 0
                for (at in sorted) {
                    while (index < candles.size && candles[index].closeMillis <= at) index++
                    val candle = candles.getOrNull(index - 1) ?: continue
                    if (at - candle.closeMillis < tier.millis) found[at] = candle.close
                }
            }
            found
        }
    }

    /** Bounded optional enrichment after account records have been saved; a failure leaves existing coverage intact. */
    fun refresh(
        instruments: List<String>,
        earliest: Long,
        now: Long,
        budget: RequestBudget<HyperliquidRequest>,
    ) {
        var requests = 0
        for (coin in instruments.distinct().filter { ':' !in it && !HyperliquidPerps.isSpot(it) }) {
            for (tier in TIERS) {
                if (budget.spent || requests >= MAX_REQUESTS) return
                val series = store.series(SOURCE, coin, CURRENCY, tier.millis)
                val end = now / tier.millis * tier.millis
                if (series.fetchedAt >= end) continue
                val desired = maxOf(0, earliest - tier.millis, end - tier.millis * tier.retained)
                val span = store.span(series)
                val from =
                    if (series.coveredFrom != null && series.coveredFrom <= desired) {
                        maxOf(desired, span?.second ?: series.fetchedAt)
                    } else {
                        desired
                    }
                try {
                    requests++
                    val payload = budget.send(Hyperliquid.candles(coin, tier.name, from, now))
                    val candles = parse(payload, coin, tier.millis, now)
                    store.save(series, candles, end, from)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: RefreshCancelled) {
                    throw e
                } catch (_: Exception) {
                    // Price history is optional; account records and funding remain available independently.
                    return
                }
            }
        }
    }

    companion object {
        internal const val SOURCE = "hyperliquid-perp-trade"
        private const val CURRENCY = "usdc"
        private const val MAX_REQUESTS = 25

        private data class Tier(
            val name: String,
            val millis: Long,
            val retained: Long,
        )

        private val TIERS =
            listOf(
                Tier("1d", 86_400_000L, 4998),
                Tier("4h", 14_400_000L, 4800),
                Tier("1h", 3_600_000L, 4320),
                Tier("5m", 300_000L, 2016),
                Tier("1m", 60_000L, 1440),
            )

        internal fun parse(
            payload: String,
            coin: String,
            interval: Long,
            now: Long,
        ): List<MarketCandle> =
            (Hyperliquid.body(payload) as JsonArray)
                .mapNotNull { element ->
                    val row = element.jsonObject
                    with(Hyperliquid) {
                        if (row.text("s") != coin) return@mapNotNull null
                        val open = row.text("t").toLong()
                        val close = row.text("T").toLong() + 1
                        if (close > now || close - open != interval) return@mapNotNull null
                        val values = listOf("o", "h", "l", "c").map { ExactDecimal.parse(row.text(it)) }
                        if (values.any { it.coefficient.sign <= 0 }) return@mapNotNull null
                        MarketCandle(open, close, values[0], values[1], values[2], values[3])
                    }
                }.sortedBy { it.closeMillis }
    }
}
