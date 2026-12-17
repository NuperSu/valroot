package io.valroot.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import io.valroot.core.application.LandingPage
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.ui.model.Candle
import io.valroot.ui.model.ChartData
import io.valroot.ui.model.ChartStyle
import io.valroot.ui.model.ModelInteractiveChart
import io.valroot.ui.model.chartPercent
import io.valroot.ui.model.chartSummary
import io.valroot.ui.model.segmentFalls
import io.valroot.ui.model.segmentPercent
import io.valroot.ui.model.trendColor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class InteractiveChartTest {
    private val data =
        ChartData(
            listOf(100.0, 110.0, null, 90.0, 120.0, 130.0, 125.0, 140.0),
            (0L until 8L).map { it * 3_600_000L },
            { "$${it.toInt()}" },
            { "t${it / 3_600_000L}" },
        )

    /** Two market candles: 100 → 110 (high 115, low 95), then 110 → 140 so far (high 150, low 105). */
    private val withCandles =
        data.copy(
            values = listOf(110.0, 140.0),
            times = listOf(3_600_000L, 7_200_000L),
            candles =
                listOf(
                    Candle(100.0, 115.0, 95.0, 110.0, 0L, 3_600_000L),
                    Candle(110.0, 150.0, 105.0, 140.0, 3_600_000L, 7_200_000L, forming = true),
                ),
        )

    /** A line is drawn in the falling colour when its range ends lower than it starts, ignoring gaps. */
    @Test
    fun aFallingRangeUsesTheFallingColour() {
        assertTrue(!data.falls)
        assertTrue(data.copy(values = listOf(null, 100.0, 120.0, null, 90.0, null, null, null)).falls)
        assertEquals(Color.Red, trendColor(listOf(5.0, null, 4.0), Color.Green, Color.Red))
        assertEquals(Color.Green, trendColor(listOf(5.0, 5.0), Color.Green, Color.Red))
        assertEquals(Color.Green, trendColor(listOf(null, 3.0), Color.Green, Color.Red))
    }

    @Test fun lineSegmentsUseTheirOwnTrendAndTooltipBaseline() {
        val segments =
            ChartData(
                listOf(100.0, 110.0, 80.0, 90.0, null, 200.0, 180.0, 500.0),
                (0L..7L).toList(),
                { it.toString() },
                { it.toString() },
                breakBefore = setOf(2, 7),
            )
        assertEquals(false, segments.segmentFalls(0))
        assertEquals(false, segments.segmentFalls(3))
        assertEquals(true, segments.segmentFalls(5))
        assertEquals(false, segments.segmentFalls(7))
        assertEquals("+10.00%", segments.segmentPercent(1))
        assertEquals("+12.50%", segments.segmentPercent(3))
        assertEquals("-10.00%", segments.segmentPercent(6))
        assertEquals(null, segments.segmentPercent(4))
        assertEquals(null, segments.segmentPercent(7))
    }

    @Test fun aScreenReaderHearsTheRangeChangeLowAndHighButNoAmountsWhenHidden() {
        assertEquals("Chart from t0 to t7: from $100 to $140, change +40.00%, low $90, high $140", chartSummary(data))
        assertEquals("Chart from t0 to t7: change +40.00%", chartSummary(data.copy(hideValues = true)))
        runDesktopComposeUiTest(width = 400, height = 300) {
            setContent { ModelInteractiveChart(data.copy(hideValues = true), ChartStyle.LINE, Modifier.fillMaxWidth().height(200.dp)) }
            onNodeWithContentDescription("Chart from t0 to t7: change +40.00%").assertExists()
        }
    }

    @Test fun aCandleChartSummarySpeaksTheCandlesOpenCloseLowAndHigh() {
        val single =
            data.copy(
                values = listOf(110.0),
                times = listOf(0L),
                candles = listOf(Candle(100.0, 150.0, 80.0, 110.0, 0L, 3_600_000L)),
            )
        assertEquals(
            "Chart from t0 to t1: from $100 to $110, change +10.00%, low $80, high $150",
            chartSummary(single, single.candles!!),
        )
        runDesktopComposeUiTest(width = 400, height = 300) {
            setContent { ModelInteractiveChart(single, ChartStyle.CANDLES, Modifier.fillMaxWidth().height(200.dp)) }
            onNodeWithContentDescription("Chart from t0 to t1: from $100 to $110, change +10.00%, low $80, high $150").assertExists()
        }
    }

    @Test fun percentagesCompareWithTheFirstPrice() {
        assertEquals("+40.00%", chartPercent(100.0, 140.0))
        assertEquals("-10.00%", chartPercent(100.0, 90.0))
        assertEquals("—", chartPercent(null, 1.0))
    }

    @Test fun candlesShowTheMarketsOpenHighLowAndClose() {
        runDesktopComposeUiTest(width = 400, height = 300) {
            setContent {
                ValrootTheme(AppearanceTheme.DARK) {
                    ModelInteractiveChart(withCandles, ChartStyle.CANDLES, Modifier.fillMaxWidth().height(200.dp))
                }
            }
            onNodeWithTag("interactive-chart").performMouseInput {
                moveTo(
                    androidx.compose.ui.geometry
                        .Offset(width - 1f, height / 2f),
                )
            }
            waitForIdle()
            onNodeWithText("O $110  C $140").assertExists()
            onNodeWithText("H $150  L $105").assertExists()
            // The change is measured from the first candle's open; the last candle has not closed yet.
            onNodeWithText("+40.00%", substring = true).assertExists()
            onNodeWithText("– now", substring = true).assertExists()
        }
    }

    @Test fun withoutMarketCandlesTheCandleChoiceDrawsTheLine() {
        runDesktopComposeUiTest(width = 400, height = 300) {
            setContent {
                ValrootTheme(AppearanceTheme.DARK) {
                    ModelInteractiveChart(data, ChartStyle.CANDLES, Modifier.fillMaxWidth().height(200.dp))
                }
            }
            onNodeWithTag("interactive-chart").performMouseInput {
                moveTo(
                    androidx.compose.ui.geometry
                        .Offset(width - 1f, height / 2f),
                )
            }
            waitForIdle()
            onNodeWithText("$140 · +55.56%").assertExists()
            onNodeWithText("O ", substring = true).assertDoesNotExist()
        }
    }

    @Test fun hoverAndTouchShowValueChangeAndTime() {
        runDesktopComposeUiTest(width = 400, height = 300) {
            setContent {
                ValrootTheme(AppearanceTheme.DARK) {
                    ModelInteractiveChart(data, ChartStyle.LINE, Modifier.fillMaxWidth().height(200.dp))
                }
            }
            onNodeWithTag("chart-tooltip").assertDoesNotExist()
            onNodeWithTag("interactive-chart").performMouseInput {
                moveTo(
                    androidx.compose.ui.geometry
                        .Offset(width - 1f, height / 2f),
                )
            }
            waitForIdle()
            onNodeWithText("$140 · +55.56%").assertExists()
            onNodeWithText("t7").assertExists()
            onNodeWithTag("interactive-chart").performMouseInput { exit() }
            waitForIdle()
            onNodeWithTag("chart-tooltip").assertDoesNotExist()
            onNodeWithTag("interactive-chart").performTouchInput {
                down(
                    androidx.compose.ui.geometry
                        .Offset(1f, height / 2f),
                )
            }
            waitForIdle()
            onNodeWithText("$100 · 0.00%").assertExists()
            onNodeWithTag("interactive-chart").performTouchInput { up() }
            waitForIdle()
            onNodeWithTag("chart-tooltip").assertDoesNotExist()
        }
    }

    @Test fun lineCursorUsesExactSourceLabelsAndDoesNotExposeThemWhenHidden() {
        val hidden = mutableStateOf(false)
        val exact = "$9,999,999,999,999,999.01"
        val withExactLabels = data.copy(exactValueAt = { if (it == data.values.lastIndex) exact else null })
        runDesktopComposeUiTest(width = 460, height = 300) {
            setContent {
                ValrootTheme(AppearanceTheme.DARK) {
                    ModelInteractiveChart(
                        withExactLabels.copy(hideValues = hidden.value),
                        ChartStyle.LINE,
                        Modifier.fillMaxWidth().height(180.dp),
                    )
                }
            }
            onNodeWithTag("interactive-chart").performMouseInput {
                moveTo(
                    androidx.compose.ui.geometry
                        .Offset(width - 1f, height / 2f),
                )
            }
            onNodeWithText("$exact · +55.56%").assertExists()
            runOnIdle { hidden.value = true }
            onNodeWithText(exact, substring = true).assertDoesNotExist()
            onNodeWithText("***** · +55.56%").assertExists()
        }
    }

    @Test fun keyboardScrubbingRetainsGapsAndDoesNotCoverThePlot() {
        runDesktopComposeUiTest(width = 400, height = 300) {
            setContent {
                ValrootTheme(AppearanceTheme.DARK) {
                    ModelInteractiveChart(data, ChartStyle.LINE, Modifier.fillMaxWidth().height(180.dp))
                }
            }
            val chart = onNodeWithTag("interactive-chart")
            chart.performSemanticsAction(SemanticsActions.RequestFocus)
            chart.performKeyInput {
                keyDown(Key.DirectionRight)
                keyUp(Key.DirectionRight)
            }
            onNodeWithText("$100 · 0.00%").assertExists()
            repeat(2) {
                chart.performKeyInput {
                    keyDown(Key.DirectionRight)
                    keyUp(Key.DirectionRight)
                }
            }
            onNodeWithText("No value").assertExists()
            onNodeWithText("t2").assertExists()
            val plot = chart.fetchSemanticsNode().boundsInRoot
            val readout = onNodeWithTag("chart-tooltip").fetchSemanticsNode().boundsInRoot
            assertTrue(readout.top >= plot.bottom, "The readout must not overlap the plotted values")
        }
    }

    @Test fun aVerticalDragOnTheChartScrollsThePageAndASidewaysDragScrubs() {
        runDesktopComposeUiTest(width = 400, height = 300) {
            val scroll =
                androidx.compose.foundation
                    .ScrollState(0)
            setContent {
                ValrootTheme(AppearanceTheme.DARK) {
                    androidx.compose.foundation.layout.Column(
                        Modifier.fillMaxWidth().height(300.dp).verticalScroll(scroll),
                    ) {
                        ModelInteractiveChart(data, ChartStyle.LINE, Modifier.fillMaxWidth().height(200.dp))
                        androidx.compose.foundation.layout
                            .Spacer(Modifier.height(800.dp))
                    }
                }
            }
            onNodeWithTag("interactive-chart").performTouchInput {
                swipe(
                    androidx.compose.ui.geometry
                        .Offset(width / 2f, height * 0.8f),
                    androidx.compose.ui.geometry
                        .Offset(width / 2f, height * 0.2f),
                    300,
                )
            }
            waitForIdle()
            assertTrue(scroll.value > 0, "page scrolled: ${scroll.value}")
            onNodeWithTag("chart-tooltip").assertDoesNotExist()
            runOnIdle { kotlinx.coroutines.runBlocking { scroll.scrollTo(0) } }
            onNodeWithTag("interactive-chart").performTouchInput {
                down(
                    androidx.compose.ui.geometry
                        .Offset(10f, height / 2f),
                )
                moveTo(
                    androidx.compose.ui.geometry
                        .Offset(width - 1f, height / 2f + 20f),
                )
            }
            waitForIdle()
            assertEquals(0, scroll.value)
            onNodeWithText("$140 · +55.56%").assertExists()
            onNodeWithTag("interactive-chart").performTouchInput { up() }
        }
    }

    @Test fun hiddenAmountsKeepPercentagesInTheTooltip() {
        runDesktopComposeUiTest(width = 400, height = 300) {
            setContent {
                ValrootTheme(AppearanceTheme.DARK) {
                    ModelInteractiveChart(withCandles.copy(hideValues = true), ChartStyle.CANDLES, Modifier.fillMaxWidth().height(200.dp))
                }
            }
            assertTrue(onAllNodesWithText("$", substring = true).fetchSemanticsNodes().isEmpty())
            onNodeWithTag("interactive-chart").performMouseInput {
                moveTo(
                    androidx.compose.ui.geometry
                        .Offset(width - 1f, height / 2f),
                )
            }
            waitForIdle()
            onNodeWithText("O *****", substring = true).assertExists()
            onNodeWithText("+40.00%", substring = true).assertExists()
        }
    }

    @Test fun portfolioOmitsSingleHoldingAllocationAndUsesOnlyALine() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.demo.seed()
                app.settings.setLandingPage(LandingPage.PORTFOLIO)
                runDesktopComposeUiTest(width = 600, height = 1600) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("coin-BTC").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("insights-cost-basis").assertDoesNotExist()
                    onNodeWithTag("portfolio-allocation").assertDoesNotExist()
                    // A portfolio's value is not traded, so it offers no candles.
                    onNodeWithTag("chart-style-candles").assertDoesNotExist()
                    assertTrue(onAllNodesWithText("Portfolio value change includes", substring = true).fetchSemanticsNodes().isEmpty())
                }
            }
        }
    }
}
