package io.valroot.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.valroot.core.market.CandleRange
import io.valroot.core.market.CandleSeries
import io.valroot.core.model.AssetId
import io.valroot.ui.model.Candle
import io.valroot.ui.model.ChartData
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * Market candles of one coin: [series] is the latest loaded, of [range], which while [loading] may still be the previous
 * range's, and must be filtered to the selected range before drawing. [message] says why none could be loaded.
 */
internal class CoinCandlesState(
    val series: CandleSeries?,
    val message: String?,
    val loading: Boolean,
    val range: CandleRange? = null,
)

/** Candles loaded less than this long ago are shown again without a request. */
internal const val CANDLES_REUSE_MILLIS = 60_000L

private class LoadedCandles(
    val series: CandleSeries,
    val atMillis: Long,
)

/**
 * Loads candles of [coinId] for [range] while [active]. Each range's candles are kept while the coin page is open: a
 * range shown again appears at once and is loaded again in the background when older than [CANDLES_REUSE_MILLIS].
 * The cache retains other ranges while a range loads; only the selected range is eligible for drawing.
 */
@Composable
internal fun rememberCoinCandles(
    host: PlatformActions,
    coinId: String?,
    range: CandleRange?,
    currency: AssetId,
    active: Boolean,
    now: () -> Long = {
        kotlin.time.Clock.System
            .now()
            .toEpochMilliseconds()
    },
): CoinCandlesState {
    val loaded = remember(coinId, currency) { androidx.compose.runtime.mutableStateMapOf<CandleRange, LoadedCandles>() }
    var shown by remember(coinId, currency) { mutableStateOf<CandleSeries?>(null) }
    var shownRange by remember(coinId, currency) { mutableStateOf<CandleRange?>(null) }
    var message by remember(coinId, range, currency) { mutableStateOf<String?>(null) }
    var loading by remember(coinId, currency) { mutableStateOf(false) }
    LaunchedEffect(host, coinId, range, currency, active) {
        if (coinId == null || range == null || !active) return@LaunchedEffect
        val saved = loaded[range]
        if (saved != null) {
            shown = saved.series
            shownRange = range
            if (now() - saved.atMillis < CANDLES_REUSE_MILLIS) return@LaunchedEffect
        }
        loading = true
        val result =
            try {
                suspendCancellableCoroutine { continuation ->
                    host.fetchCandles(coinId, range) { result -> if (continuation.isActive) continuation.resume(result) }
                }
            } finally {
                loading = false
            }
        when (result) {
            is CandleResult.Loaded -> {
                loaded[range] = LoadedCandles(result.series, now())
                shown = result.series
                shownRange = range
                message = null
            }
            is CandleResult.Unavailable ->
                if (saved == null) {
                    // Another range's candles would mislabel this one: the chart shows its line and why.
                    shown = null
                    shownRange = null
                    message = result.message
                }
        }
    }
    return CoinCandlesState(shown, message, loading, shownRange)
}

/** Chart data drawing [series] as candles, with each candle's close for the line. */
internal fun candleChartData(
    series: CandleSeries,
    currency: AssetId,
): ChartData {
    val slots = series.withGaps()
    val candles =
        slots.map { (_, candle) ->
            candle?.let {
                Candle(
                    it.open.toString().toDouble(),
                    it.high.toString().toDouble(),
                    it.low.toString().toDouble(),
                    it.close.toString().toDouble(),
                    it.openMillis,
                    it.closeMillis,
                    it.forming,
                )
            }
        }
    val span = series.candles.last().closeMillis - series.candles.first().openMillis
    return ChartData(
        candles.map { it?.close },
        slots.map { it.first },
        { sparklinePrice(it, currency) },
        { chartTime(it, span) },
        candles = candles,
    )
}

/** Ranges whose line is drawn from candles: saved prices are hourly at best, too coarse for them. */
internal val CANDLE_LINE_RANGES = setOf("4H", "12H", "1D")

/** Chart data drawing [series] as a line: the first candle's open, then each candle's close. */
internal fun candleLineData(
    series: CandleSeries,
    currency: AssetId,
): ChartData {
    val first = series.candles.first()
    val slots = series.withGaps()
    val values = listOf(first.open) + slots.map { it.second?.close }
    val times = listOf(first.openMillis) + slots.map { it.first }
    val span = times.last() - times.first()
    return ChartData(values.map { it?.toString()?.toDouble() }, times, { sparklinePrice(it, currency) }, { chartTime(it, span) })
}

/** Leaves an empty chart slot between candles when at least one interval is missing. */
private fun CandleSeries.withGaps(): List<Pair<Long, io.valroot.core.market.MarketCandle?>> =
    buildList {
        candles.forEachIndexed { index, candle ->
            if (index > 0) {
                val previousClose = candles[index - 1].closeMillis
                if (candle.openMillis - previousClose > intervalMillis / 2) add(candle.openMillis to null)
            }
            add(candle.closeMillis to candle)
        }
    }

/** The line under a candle chart: where the candles come from and how long each is, or why there are none. */
internal fun candleNote(state: CoinCandlesState): String? =
    if (state.loading) {
        "Loading candles…"
    } else {
        state.series?.let {
            "${it.source} · ${candleLength(it.intervalMillis)} candles" + if (it.stale) " · could not update, showing saved candles" else ""
        } ?: state.message
    }

private fun candleLength(millis: Long): String {
    val minutes = millis / 60_000
    return when {
        minutes < 60 -> "$minutes-minute"
        minutes < 1440 -> "${minutes / 60}-hour"
        minutes % 10080 == 0L -> if (minutes == 10080L) "weekly" else "${minutes / 10080}-week"
        minutes == 1440L -> "daily"
        else -> "${minutes / 1440}-day"
    }
}

/** What the coin chart shows for the chosen range: the chip, the price change across it, and its chart. */
internal class CoinChartChoice(
    val selectedRange: String,
    val change: String,
    val chart: ChartData?,
)

/**
 * The coin chart for [range]. In candle mode the chip and price change follow the candles of [range] once they arrive;
 * until then, and when none can be loaded, a [line] drawn for that range is shown. [weekListing] says the line is
 * CoinGecko's 7-day sparkline ([listingChange] its change), which covers only 1W: under another range it would mislabel
 * the chart, so none is drawn. [savedChange] is the change across saved prices, when there are enough. A
 * [candleLineRange] draws its line from candles, so it stays chosen while they load or when they fail.
 */
internal fun coinChartChoice(
    range: String,
    candleMode: Boolean,
    candles: CoinCandlesState,
    candleChart: ChartData?,
    line: ChartData?,
    weekListing: Boolean,
    listingChange: String,
    savedChange: String?,
    candleLineRange: Boolean = false,
): CoinChartChoice {
    val current = candles.series?.takeIf { candleMode && candles.range?.label == range && it.candles.isNotEmpty() }
    val listingFits = weekListing && (range == "1W" || (!candleMode && !candleLineRange))
    val change =
        when {
            current != null -> unitPriceChange(current.candles.first().open, current.candles.last().close, range)
            listingFits -> "Price change · 1W · $listingChange"
            savedChange != null -> savedChange
            else -> "Price change · $range · —"
        }
    val rangeLine = line.takeIf { !weekListing || listingFits }
    val chart = if (candleMode) candleChart.takeIf { current != null } ?: rangeLine.takeUnless { candles.loading } else rangeLine
    return CoinChartChoice(if (weekListing && !candleMode && !candleLineRange) "1W" else range, change, chart)
}

/** The plain detail-chart fallback may use listing values only when the selected chart is that listing line. */
internal fun usesListingChartFallback(
    weekListing: Boolean,
    selectedChart: ChartData?,
    listingChart: ChartData?,
): Boolean = weekListing && selectedChart != null && selectedChart === listingChart
