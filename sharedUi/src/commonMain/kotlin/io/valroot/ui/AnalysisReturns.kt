package io.valroot.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.valroot.core.application.BitcoinBenchmarkStatus
import io.valroot.core.application.HistoryPoint
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.PortfolioPerformance
import io.valroot.core.application.ReturnStatus
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.PortfolioId
import io.valroot.core.model.Rational
import io.valroot.ui.model.ModelMetric

@Composable
internal fun AnalysisReturns(
    app: PortfolioApplication,
    host: PlatformActions,
    portfolio: PortfolioId?,
    currency: AssetId,
    revision: Long,
    chart: List<HistoryPoint>,
    chartLoading: Boolean,
    chartError: Boolean,
    amountsHidden: Boolean,
) {
    if (chartLoading) {
        Text("Loading saved portfolio history…", color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    if (chartError) {
        Text("The history for this range could not be read.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    if (chart.size < 2 || chart.first().atMillis >= chart.last().atMillis) {
        Text("Investment returns need two different dates in recorded history.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val times = remember(chart) { chart.map { it.atMillis } }
    var comparison by remember(app, portfolio, currency, times, revision) { mutableStateOf<PortfolioPerformance?>(null) }
    var failed by remember(app, portfolio, currency, times, revision) { mutableStateOf(false) }
    LaunchedEffect(app, host, portfolio, currency, times, revision) {
        comparison =
            host
                .loadOrNull {
                    app.analytics.performanceComparison(portfolio, times.first(), times.last(), times)
                }?.takeIf { it.returns.currency == currency }
        failed = comparison == null
    }
    val result = comparison
    if (result == null) {
        Text(
            if (failed) "Investment performance could not be calculated." else "Calculating investment performance…",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    val returns = result.returns

    fun amount(
        value: ExactDecimal?,
        signed: Boolean = false,
    ): String =
        (value?.let { if (signed) signedMoney(Rational.fromDecimal(it), currency) else money(it, currency) } ?: "—")
            .hiddenIf(amountsHidden)

    fun percent(rate: Double?): String = percentChange(rate?.times(100)).hiddenIf(amountsHidden)
    val coverage =
        buildList {
            if (returns.leftOutAssets >
                0
            ) {
                add("${returns.leftOutAssets} asset(s) omitted because a quote or event classification is missing.")
            }
            if (returns.incompleteHistoryAssets > 0) add("${returns.incompleteHistoryAssets} asset(s) with incomplete recorded history.")
            if (returns.incompleteExchangeAccounts > 0) {
                add("${returns.incompleteExchangeAccounts} linked exchange account(s) lack complete history.")
            }
            if (returns.unmeasuredFuturesAccounts > 0) {
                add("Futures equity is not fully measured for ${returns.unmeasuredFuturesAccounts} account(s).")
            }
            if (returns.boundaryFlowCount > 0) {
                add("Trades between measured and omitted assets were treated as cash flows.")
            }
            returnStatusText(returns.status)?.let(::add)
        }.joinToString(" ").ifEmpty { null }
    AnalysisMetrics(
        "Investment performance",
        buildList {
            if (returns.gain != null) {
                add(
                    ModelMetric(
                        if (returns.complete) "Profit / loss after flows" else "Measured profit / loss",
                        amount(returns.gain, true),
                    ),
                )
            }
            if (returns.periodReturn != null) {
                val label = if (returns.complete) "Money-weighted return" else "Measured money-weighted return"
                add(ModelMetric(label, percent(returns.periodReturn)))
            }
            if (returns.annualReturn != null) add(ModelMetric("Annualized XIRR", percent(returns.annualReturn)))
            if (returns.startValue != null) add(ModelMetric("Starting value", amount(returns.startValue)))
            if (returns.endValue != null) add(ModelMetric("Ending value", amount(returns.endValue)))
            if (returns.contributions != null) add(ModelMetric("Contributions", amount(returns.contributions)))
            if (returns.withdrawals != null) add(ModelMetric("Withdrawals", amount(returns.withdrawals)))
        },
        coverage,
        "analysis-investment-performance",
    ) {
        AnalysisMethodDisclosure()
    }
    val btc = result.bitcoin
    AnalysisMetrics(
        "Bitcoin benchmark",
        buildList {
            if (btc.marketPriceReturn != null) add(ModelMetric("BTC price change", percent(btc.marketPriceReturn)))
            if (btc.actualEndValue != null) add(ModelMetric("Portfolio ending value", amount(btc.actualEndValue)))
            if (btc.matchedEndValue != null) add(ModelMetric("If invested in Bitcoin", amount(btc.matchedEndValue)))
            if (btc.difference != null) add(ModelMetric("Portfolio minus benchmark", amount(btc.difference, true)))
            if (btc.differenceRatio != null) add(ModelMetric("Difference vs benchmark", percent(btc.differenceRatio)))
        },
        listOfNotNull(
            benchmarkStatusText(btc.marketStatus, true),
            benchmarkStatusText(btc.matchedStatus, false),
        ).distinct().joinToString(" ").ifEmpty { null },
        "analysis-bitcoin-benchmark",
    ) {
        if (!amountsHidden && btc.matchedStatus == BitcoinBenchmarkStatus.OK) {
            AnalysisComparisonChart(
                btc.points.map { it.atMillis },
                btc.points.map { it.actualValue },
                btc.points.map { it.matchedValue },
            )
        }
    }
}

internal fun returnStatusText(status: ReturnStatus): String? =
    when (status) {
        ReturnStatus.OK -> null
        ReturnStatus.NO_INVESTMENT -> "No invested capital during this range."
        ReturnStatus.MISSING_PRICES -> "Saved prices are too sparse to calculate performance."
        ReturnStatus.INCOMPLETE_HISTORY -> "Recorded activity is incomplete at one or more boundaries."
        ReturnStatus.NO_UNIQUE_RATE -> "The cash flows admit more than one return; no rate is shown."
        ReturnStatus.UNVERIFIED_RATE -> "A unique money-weighted return could not be established."
        ReturnStatus.NEGATIVE_EQUITY -> "Negative net equity prevents a meaningful money-weighted return."
        ReturnStatus.NO_CONVERGENCE -> "No money-weighted return could be calculated within the supported bounds."
    }

internal fun benchmarkStatusText(
    status: BitcoinBenchmarkStatus,
    marketPrice: Boolean,
): String? =
    when (status) {
        BitcoinBenchmarkStatus.OK -> null
        BitcoinBenchmarkStatus.NO_INVESTMENT -> "No invested capital for a cash-flow-matched comparison."
        BitcoinBenchmarkStatus.INCOMPLETE_PORTFOLIO -> "Cash-flow-matched comparison needs complete portfolio inputs."
        BitcoinBenchmarkStatus.MISSING_BTC_PRICE ->
            if (marketPrice) {
                "BTC price change needs saved prices at both endpoints."
            } else {
                "Benchmark needs saved BTC prices at the endpoints and cash-flow dates."
            }
        BitcoinBenchmarkStatus.WITHDRAWAL_EXCEEDS_VALUE -> "A withdrawal exceeded the simulated Bitcoin position; no borrowing is assumed."
        BitcoinBenchmarkStatus.BTC_DISPLAY_CURRENCY -> "BTC price change is not meaningful when measured in BTC."
        BitcoinBenchmarkStatus.NEGATIVE_EQUITY -> "Cash-flow-matched comparison does not assume borrowing to cover negative equity."
        BitcoinBenchmarkStatus.NON_FINITE_RETURN -> "The saved prices cannot be expressed as a finite Bitcoin return."
    }
