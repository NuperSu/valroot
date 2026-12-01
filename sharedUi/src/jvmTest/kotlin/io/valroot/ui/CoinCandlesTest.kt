package io.valroot.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.market.CandleRange
import io.valroot.core.market.CandleSeries
import io.valroot.core.market.MarketCandle
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

@OptIn(ExperimentalTestApi::class)
class CoinCandlesTest {
    private fun candle(
        close: Long,
        open: String,
        high: String,
        low: String,
        last: String,
    ) = MarketCandle(
        close - 1_800_000L,
        close,
        ExactDecimal.parse(open),
        ExactDecimal.parse(high),
        ExactDecimal.parse(low),
        ExactDecimal.parse(last),
    )

    @Test fun candlesBecomeChartCandlesWithTheirClosesAsTheLine() {
        val series =
            CandleSeries(
                "CoinGecko",
                1_800_000L,
                listOf(candle(1_800_000L, "1", "2", "0.5", "1.5"), candle(3_600_000L, "1.5", "3", "1.2", "2.5")),
            )
        val chart = candleChartData(series, AssetId("USD"))
        assertEquals(listOf(1.5, 2.5), chart.values)
        assertEquals(listOf(1_800_000L, 3_600_000L), chart.times)
        val candles = requireNotNull(chart.candles)
        assertEquals(3.0, candles[1]?.high)
        assertEquals(0L, candles[0]?.start)
    }

    @Test fun missingIntervalsLeaveAGapInBothChartStyles() {
        val interval = 1_800_000L
        val series =
            CandleSeries(
                "CoinGecko",
                interval,
                listOf(candle(interval, "1", "2", "0.5", "1.5"), candle(3 * interval, "1.5", "3", "1.2", "2.5")),
            )
        val candles = candleChartData(series, AssetId("USD"))
        val line = candleLineData(series, AssetId("USD"))
        assertEquals(listOf(1.5, null, 2.5), candles.values)
        assertEquals(null, candles.candles!![1])
        assertEquals(listOf(1.0, 1.5, null, 2.5), line.values)
        assertEquals(listOf(0L, interval, 2 * interval, 3 * interval), line.times)
    }

    @Test fun aShortRangesLineStartsAtTheFirstOpenAndFollowsEachClose() {
        val series =
            CandleSeries(
                "CoinGecko",
                1_800_000L,
                listOf(candle(1_800_000L, "1", "2", "0.5", "1.5"), candle(3_600_000L, "1.5", "3", "1.2", "2.5")),
            )
        val line = candleLineData(series, AssetId("USD"))
        assertEquals(listOf(1.0, 1.5, 2.5), line.values)
        assertEquals(listOf(0L, 1_800_000L, 3_600_000L), line.times)
        assertEquals(null, line.candles)
        assertEquals(setOf("4H", "12H", "1D"), CANDLE_LINE_RANGES)
    }

    @Test fun theNoteNamesTheSourceAndCandleLength() {
        val one = listOf(candle(1_800_000L, "1", "2", "0.5", "1.5"))
        assertEquals("CoinGecko · 30-minute candles", candleNote(CoinCandlesState(CandleSeries("CoinGecko", 1_800_000L, one), null, false)))
        assertEquals("CoinGecko · 4-hour candles", candleNote(CoinCandlesState(CandleSeries("CoinGecko", 14_400_000L, one), null, false)))
        assertEquals("CoinGecko · 4-day candles", candleNote(CoinCandlesState(CandleSeries("CoinGecko", 345_600_000L, one), null, false)))
        assertEquals(
            "Kraken XBT/USD · weekly candles",
            candleNote(CoinCandlesState(CandleSeries("Kraken XBT/USD", 604_800_000L, one), null, false)),
        )
        assertEquals(
            "Kraken XBT/USD · daily candles",
            candleNote(CoinCandlesState(CandleSeries("Kraken XBT/USD", 86_400_000L, one), null, false)),
        )
        assertEquals("Loading candles…", candleNote(CoinCandlesState(null, null, true)))
        assertEquals("No candles", candleNote(CoinCandlesState(null, "No candles", false)))
    }

    @Test fun aNewRangeKeepsThePreviousCandlesUntilItsOwnArriveAndAShownRangeIsReused() {
        ModelWorkspaceRestorationTest.RestorationHost().use { delegate ->
            val pending = mutableListOf<Pair<CandleRange, (CandleResult) -> Unit>>()
            val host =
                object : PlatformActions by delegate {
                    override fun fetchCandles(
                        coinId: String,
                        range: CandleRange,
                        onResult: (CandleResult) -> Unit,
                    ) {
                        pending += range to onResult
                    }
                }
            val day = CandleSeries("CoinGecko", 1_800_000L, listOf(candle(1_800_000L, "1", "2", "0.5", "1.5")))
            val week = CandleSeries("CoinGecko", 14_400_000L, listOf(candle(14_400_000L, "1", "3", "0.5", "2")))
            var range by mutableStateOf(CandleRange.DAY)
            var state: CoinCandlesState? = null
            runDesktopComposeUiTest {
                setContent { state = rememberCoinCandles(host, "bitcoin", range, AssetId("USD"), active = true, now = { 0L }) }
                waitForIdle()
                assertEquals("Loading candles…", candleNote(state!!))
                runOnIdle { pending.removeAt(0).second(CandleResult.Loaded(day)) }
                waitForIdle()
                assertSame(day, state!!.series)
                assertEquals(CandleRange.DAY, state!!.range)
                range = CandleRange.WEEK
                waitForIdle()
                // The day's candles stay on screen, dimmed, while the week's load; they still say they are the day's.
                assertSame(day, state!!.series)
                assertEquals(CandleRange.DAY, state!!.range)
                assertEquals(true, state!!.loading)
                runOnIdle { pending.removeAt(0).second(CandleResult.Loaded(week)) }
                waitForIdle()
                assertSame(week, state!!.series)
                // Back to the day: shown at once, without a request.
                range = CandleRange.DAY
                waitForIdle()
                assertSame(day, state!!.series)
                assertEquals(false, state!!.loading)
                assertEquals(0, pending.size)
            }
        }
    }

    @Test fun aRangeLeftWhileLoadingLeavesTheNextRangeLoading() {
        ModelWorkspaceRestorationTest.RestorationHost().use { delegate ->
            val pending = mutableListOf<Pair<CandleRange, (CandleResult) -> Unit>>()
            val host =
                object : PlatformActions by delegate {
                    override fun fetchCandles(
                        coinId: String,
                        range: CandleRange,
                        onResult: (CandleResult) -> Unit,
                    ) {
                        pending += range to onResult
                    }
                }
            var range by mutableStateOf(CandleRange.DAY)
            var state: CoinCandlesState? = null
            runDesktopComposeUiTest {
                setContent { state = rememberCoinCandles(host, "bitcoin", range, AssetId("USD"), active = true, now = { 0L }) }
                waitForIdle()
                range = CandleRange.WEEK
                waitForIdle()
                range = CandleRange.MONTH
                waitForIdle()
                assertEquals(true, state!!.loading, "the month is still loading")
                assertEquals("Loading candles…", candleNote(state!!))
            }
        }
    }

    private val day = CandleSeries("CoinGecko", 1_800_000L, listOf(candle(1_800_000L, "100", "120", "90", "110")))
    private val line =
        io.valroot.ui.model
            .ChartData(listOf(1.0, 2.0), listOf(0L, 1L), { "" }, { "" })
    private val dayChart = candleChartData(day, AssetId("USD"))

    @Test fun aCoinChartedByItsWeekSparklineFollowsTheChosenRangesCandles() {
        val choice =
            coinChartChoice("1D", true, CoinCandlesState(day, null, false, CandleRange.DAY), dayChart, line, true, "-8.30%", null)
        assertEquals("1D", choice.selectedRange, "the chip shows the range the candles are for")
        assertEquals("Price change · 1D · +10.00%", choice.change)
        assertEquals(io.valroot.ui.model.ModelChangeTone.POSITIVE, changeToneOf(choice.change))
        assertEquals(io.valroot.ui.model.ModelChangeTone.NEGATIVE, changeToneOf("Price change · 1D · -3.10%"))
        assertEquals(io.valroot.ui.model.ModelChangeTone.NEUTRAL, changeToneOf("Price change · 1D · 0.00%"))
        assertEquals(io.valroot.ui.model.ModelChangeTone.NEUTRAL, changeToneOf("Price change · 1D · —"))
        assertSame(dayChart, choice.chart)
    }

    @Test fun aSparklineCoinKeepsAShortLineRangeChosenWhileItsCandlesLoad() {
        val loading = CoinCandlesState(null, null, true)
        val choice = coinChartChoice("1D", false, loading, null, line, true, "-8.30%", null, candleLineRange = true)
        assertEquals("1D", choice.selectedRange)
        assertEquals(null, choice.chart, "the 7-day sparkline would mislabel the day")
        assertEquals("Price change · 1D · —", choice.change)
        // Without a candle line the line mode stays on the sparkline's week.
        assertEquals("1W", coinChartChoice("1D", false, loading, null, line, true, "-8.30%", null).selectedRange)
    }

    @Test fun withoutCandlesTheWeekSparklineIsNotShownUnderAnotherRange() {
        val unavailable = CoinCandlesState(null, "No candles", false)
        val day = coinChartChoice("1D", true, unavailable, null, line, true, "-8.30%", null)
        assertEquals("1D", day.selectedRange)
        assertEquals("Price change · 1D · —", day.change)
        assertEquals(null, day.chart, "a 7-day line would mislabel the day")
        val week = coinChartChoice("1W", true, unavailable, null, line, true, "-8.30%", null)
        assertSame(line, week.chart)
        assertEquals("Price change · 1W · -8.30%", week.change)
    }

    @Test fun plainChartFallbackUsesListingPointsOnlyWhenTheSelectedChartIsTheWeekListing() {
        val unavailable = CoinCandlesState(null, "No candles", false)
        val day = coinChartChoice("1D", true, unavailable, null, line, true, "-8.30%", null)
        val week = coinChartChoice("1W", true, unavailable, null, line, true, "-8.30%", null)
        assertEquals(false, usesListingChartFallback(true, day.chart, line))
        assertEquals(true, usesListingChartFallback(true, week.chart, line))
    }

    @Test fun theLineChartOfASparklineCoinStaysOnItsWeek() {
        val choice = coinChartChoice("1D", false, CoinCandlesState(null, null, false), null, line, true, "-8.30%", null)
        assertEquals("1W", choice.selectedRange)
        assertEquals("Price change · 1W · -8.30%", choice.change)
        assertSame(line, choice.chart)
    }

    @Test fun anotherRangesCandlesStillOnScreenDoNotGiveThePriceChange() {
        val loading = CoinCandlesState(day, null, true, CandleRange.DAY)
        val choice = coinChartChoice("1W", true, loading, dayChart, line, false, "", "Price change · 1W · 2.00%")
        assertEquals("1W", choice.selectedRange)
        assertEquals("Price change · 1W · 2.00%", choice.change)
        assertSame(dayChart, choice.chart, "the day's candles stay, dimmed, while the week's load")
    }
}
