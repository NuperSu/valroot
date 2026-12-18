package io.valroot.core.application

import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.Rational

/** One consistent recorded-ledger projection for return and its two distinct BTC comparisons. */
data class PortfolioPerformance(
    val returns: MoneyWeightedReturn,
    val bitcoin: BitcoinBenchmark,
    /** Complete only: accumulate timestamped signed external flows over a bucket as (start, end]. */
    val externalFlows: List<ValuedCashFlow>? = null,
)

enum class BitcoinBenchmarkStatus {
    OK,
    NO_INVESTMENT,
    INCOMPLETE_PORTFOLIO,
    MISSING_BTC_PRICE,
    WITHDRAWAL_EXCEEDS_VALUE,
    NEGATIVE_EQUITY,
    BTC_DISPLAY_CURRENCY,
    NON_FINITE_RETURN,
}

data class BitcoinBenchmarkPoint(
    val atMillis: Long,
    val actualValue: ExactDecimal?,
    val matchedValue: ExactDecimal?,
    /** Market-only BTC price divided by the selected range's opening BTC price, when both quotes exist. */
    val marketIndex: Double?,
)

data class BitcoinBenchmark(
    val currency: AssetId,
    /** BTC unit-price change in [currency]; this never uses portfolio cash flows. */
    val marketPriceReturn: Double?,
    val marketStatus: BitcoinBenchmarkStatus,
    val matchedStatus: BitcoinBenchmarkStatus,
    val actualEndValue: ExactDecimal?,
    val matchedEndValue: ExactDecimal?,
    /** Actual minus matched ending value, in [currency]. */
    val difference: ExactDecimal?,
    /** Actual minus matched divided by matched. Undefined when the benchmark has no ending value to compare against. */
    val differenceRatio: Double?,
    val points: List<BitcoinBenchmarkPoint>,
)

/** Portfolio perspective: money entering this measured portfolio is positive. */
data class ValuedCashFlow(
    val atMillis: Long,
    val amount: ExactDecimal,
)

internal data class PerformanceProjection(
    val returns: MoneyWeightedReturn,
    val flows: List<ValuedCashFlow>,
    val values: Map<Long, ExactDecimal?>,
)

data class DailyPerformancePoint(
    val startMillis: Long,
    val endMillis: Long,
    val openingValue: ExactDecimal?,
    val closingValue: ExactDecimal?,
    val contributions: ExactDecimal?,
    val withdrawals: ExactDecimal?,
    /** Change in recorded equity less external net contributions. Null means unmeasured, not flat. */
    val gain: ExactDecimal?,
) {
    val netContribution: ExactDecimal?
        get() = contributions?.let { incoming -> withdrawals?.let { incoming - it } }
}

data class DailyPerformance(
    val currency: AssetId,
    /** Whether the recorded scope was whole; individual buckets may still lack an endpoint price. */
    val complete: Boolean,
    val points: List<DailyPerformancePoint>,
)

/** The price- and coverage-aware ledger stage shared by return, the BTC comparison and the calendar. */
internal data class RecordedPerformance(
    val startMillis: Long,
    val endMillis: Long,
    val currency: AssetId,
    val opening: ExactDecimal?,
    val closing: ExactDecimal?,
    val flows: List<ValuedCashFlow>,
    val values: Map<Long, ExactDecimal?>,
    val missingPrices: Boolean,
    val leftOutAssets: Int,
    val incompleteHistoryAssets: Int,
    val boundaryFlowCount: Int,
    val incompleteExchangeAccounts: Int,
    val unmeasuredFuturesAccounts: Int,
) {
    val complete: Boolean get() =
        opening != null &&
            closing != null &&
            leftOutAssets == 0 &&
            incompleteHistoryAssets == 0 &&
            boundaryFlowCount == 0 &&
            incompleteExchangeAccounts == 0 &&
            unmeasuredFuturesAccounts == 0

    fun returnSummary(): MoneyWeightedReturn {
        val rates =
            when {
                missingPrices -> PeriodRates(null, null, ReturnStatus.MISSING_PRICES)
                opening == null || closing == null -> PeriodRates(null, null, ReturnStatus.INCOMPLETE_HISTORY)
                else -> periodRates(startMillis, endMillis, opening, closing, flows)
            }
        val contributions = flows.filter { it.amount > zero }.fold(zero) { sum, flow -> sum + flow.amount }
        val withdrawals = flows.filter { it.amount < zero }.fold(zero) { sum, flow -> sum - flow.amount }
        val gain = if (opening != null && closing != null) closing - opening - contributions + withdrawals else null
        return MoneyWeightedReturn(
            startMillis,
            endMillis,
            currency,
            opening,
            closing,
            contributions.takeIf { gain != null },
            withdrawals.takeIf { gain != null },
            gain,
            rates.period,
            rates.annual,
            rates.status,
            leftOutAssets,
            flows.size,
            incompleteHistoryAssets,
            boundaryFlowCount,
            incompleteExchangeAccounts,
            unmeasuredFuturesAccounts,
        )
    }

    fun dailyBuckets(boundaries: List<Long>): DailyPerformance {
        val chronological = flows.sortedBy { it.atMillis }
        var cursor = 0
        val points =
            boundaries.zipWithNext { start, end ->
                var incoming = zero
                var outgoing = zero
                while (cursor < chronological.size && chronological[cursor].atMillis <= end) {
                    val flow = chronological[cursor++]
                    if (flow.atMillis <= start) continue
                    if (flow.amount.coefficient.sign > 0) incoming += flow.amount else outgoing -= flow.amount
                }
                val from = values[start].takeIf { complete }
                val to = values[end].takeIf { complete }
                DailyPerformancePoint(
                    start,
                    end,
                    from,
                    to,
                    incoming.takeIf { complete },
                    outgoing.takeIf { complete },
                    if (from != null && to != null) to - from - incoming + outgoing else null,
                )
            }
        return DailyPerformance(currency, complete, points)
    }
}

private val one = Rational.of("1")
private val zero = ExactDecimal.ZERO
private const val BENCHMARK_VALUE_SCALE = 16

/**
 * Starts with recorded opening equity bought as BTC, invests the same external contributions, and sells BTC only
 * to match external withdrawals. Same-timestamp flows settle together. No leverage, venue fees, or slippage are
 * fabricated; actual fees and rewards stay in actual recorded equity. BTC quantities are rational until display.
 */
internal fun bitcoinBenchmark(
    performance: PerformanceProjection,
    prices: Map<Long, ExactDecimal?>,
    btcDisplayCurrency: Boolean,
): BitcoinBenchmark {
    val returns = performance.returns
    val start = returns.startMillis
    val end = returns.endMillis
    val startPrice = prices[start]
    val endPrice = prices[end]
    val marketRate =
        if (!btcDisplayCurrency && startPrice != null && endPrice != null) {
            (Rational.fromDecimal(endPrice) / Rational.fromDecimal(startPrice) - one).finiteDouble()
        } else {
            null
        }
    val marketStatus =
        when {
            btcDisplayCurrency -> BitcoinBenchmarkStatus.BTC_DISPLAY_CURRENCY
            startPrice == null || endPrice == null -> BitcoinBenchmarkStatus.MISSING_BTC_PRICE
            marketRate == null -> BitcoinBenchmarkStatus.NON_FINITE_RETURN
            else -> BitcoinBenchmarkStatus.OK
        }

    val opening = returns.startValue
    val actual = returns.endValue.takeIf { returns.complete }
    var status =
        when {
            !returns.complete || opening == null || actual == null -> BitcoinBenchmarkStatus.INCOMPLETE_PORTFOLIO
            opening < zero || actual < zero -> BitcoinBenchmarkStatus.NEGATIVE_EQUITY
            opening.coefficient.sign == 0 && returns.contributions?.coefficient?.sign != 1 -> BitcoinBenchmarkStatus.NO_INVESTMENT
            else -> BitcoinBenchmarkStatus.OK
        }
    val net =
        performance.flows
            .groupBy { it.atMillis }
            .mapValues { (_, flows) -> flows.fold(zero) { sum, flow -> sum + flow.amount } }
    var btc = Rational.ZERO
    var matched: Rational? = null
    val points =
        buildList {
            for (at in (performance.values.keys + net.keys + start + end).sorted()) {
                val price = prices[at]
                if (status == BitcoinBenchmarkStatus.OK) {
                    val cash = if (at == start) requireNotNull(opening) else net[at] ?: zero
                    if (cash.coefficient.sign != 0) {
                        if (price == null) {
                            status = BitcoinBenchmarkStatus.MISSING_BTC_PRICE
                        } else {
                            val after = btc + Rational.fromDecimal(cash) / Rational.fromDecimal(price)
                            if (after < Rational.ZERO) {
                                status = BitcoinBenchmarkStatus.WITHDRAWAL_EXCEEDS_VALUE
                            } else {
                                btc = after
                            }
                        }
                    }
                }
                if (at in performance.values) {
                    val value =
                        when {
                            status != BitcoinBenchmarkStatus.OK -> null
                            btc == Rational.ZERO -> Rational.ZERO
                            price != null -> btc * Rational.fromDecimal(price)
                            else -> null
                        }
                    if (at == end) {
                        matched = value
                        if (status == BitcoinBenchmarkStatus.OK && value == null) status = BitcoinBenchmarkStatus.MISSING_BTC_PRICE
                    }
                    val marketIndex =
                        if (!btcDisplayCurrency && price != null && startPrice != null) {
                            (Rational.fromDecimal(price) / Rational.fromDecimal(startPrice)).finiteDouble()
                        } else {
                            null
                        }
                    add(
                        BitcoinBenchmarkPoint(
                            at,
                            performance.values[at].takeIf { returns.complete },
                            value?.truncatedDecimal(BENCHMARK_VALUE_SCALE),
                            marketIndex,
                        ),
                    )
                }
            }
        }
    val matchedAtEnd = matched
    val matchedValue = matchedAtEnd?.truncatedDecimal(BENCHMARK_VALUE_SCALE)
    val exactDifference = if (actual != null && matchedAtEnd != null) Rational.fromDecimal(actual) - matchedAtEnd else null
    return BitcoinBenchmark(
        returns.currency,
        marketRate,
        marketStatus,
        status,
        actual,
        matchedValue,
        exactDifference?.truncatedDecimal(BENCHMARK_VALUE_SCALE),
        if (exactDifference != null &&
            matchedAtEnd != null &&
            matchedAtEnd > Rational.ZERO
        ) {
            (exactDifference / matchedAtEnd).finiteDouble()
        } else {
            null
        },
        points,
    )
}

/** Ratios are formed before conversion, so even values larger than Double's range can yield a valid rate. */
internal fun Rational.finiteDouble(): Double? = truncatedDecimal(340).toString().toDoubleOrNull()?.takeIf(Double::isFinite)

internal fun ExactDecimal.ratioTo(other: ExactDecimal): Double? = (Rational.fromDecimal(this) / Rational.fromDecimal(other)).finiteDouble()
