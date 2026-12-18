package io.valroot.ui

import io.valroot.core.accounting.CostBasisMethod
import io.valroot.core.application.AccountingView
import io.valroot.core.application.HistoryPoint
import io.valroot.core.holdings.BalanceKey
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.Rational
import io.valroot.ui.model.ChartData
import io.valroot.ui.model.ModelChangeTone
import kotlin.math.roundToLong

/** The method's name as Settings and gains headings show it. */
internal val CostBasisMethod.label: String
    get() =
        when (this) {
            CostBasisMethod.FIFO -> "FIFO"
            CostBasisMethod.LIFO -> "LIFO"
            CostBasisMethod.HIFO -> "HIFO"
            CostBasisMethod.AVERAGE -> "Average cost"
        }

/** Chart tooltips work with floating-point values; amounts are rounded to cents only for display. */
internal fun Double.asMoney(currency: AssetId): String =
    money(ExactDecimal(ExactInteger.parse((this * 100).roundToLong().toString()), 2), currency)

internal fun Rational.asMoney(currency: AssetId): String = money(ExactDecimal.parse(displayAmount()), currency)

internal data class PortfolioHistoryCoverage(
    val available: Int,
    val total: Int,
    val partial: Int,
) {
    val compact: Boolean get() = available < total - available

    val note: String?
        get() {
            if (available == 0) return "No saved portfolio values in this range."
            if (available == 1) return "Only one chart point has a saved value."
            return listOfNotNull(
                "$available of $total chart points have a saved value.".takeIf { available < total },
                "Some chart points exclude holdings without fresh prices.".takeIf { partial > 0 },
            ).joinToString(" ").ifEmpty { null }
        }
}

internal fun portfolioHistoryCoverage(points: List<HistoryPoint>): PortfolioHistoryCoverage {
    val available = points.filter { historyTotal(it) != null }
    return PortfolioHistoryCoverage(available.size, points.size, available.count { historyUnpriced(it) > 0 })
}

/** The portfolio value series with its sample times, ready for the interactive chart. */
internal fun portfolioChartData(
    points: List<HistoryPoint>,
    currency: AssetId,
    hideValues: Boolean,
): ChartData? {
    if (points.size < 2) return null
    val span = points.last().atMillis - points.first().atMillis
    val hasReportedEndpoint = hasReportedCurrentPoint(points)
    val breaks =
        buildSet {
            points.zipWithNext().forEachIndexed { index, (previous, current) ->
                if (previous.historicalPerpPnlIncomplete != current.historicalPerpPnlIncomplete) {
                    add(index + 1)
                }
            }
            if (hasReportedEndpoint) add(points.lastIndex)
        }
    val exact = points.map(::historyTotal)
    return ChartData(
        exact.map { it?.toString()?.toDoubleOrNull()?.takeIf(Double::isFinite) },
        points.map { it.atMillis },
        { it.asMoney(currency) },
        { chartTime(it, span) },
        hideValues,
        breakBefore = breaks,
        pointNotes =
            buildMap {
                points.forEachIndexed { index, point ->
                    when {
                        point.historicalPerpPnlIncomplete -> put(index, "Historical perpetual P&L is incomplete")
                        point.historicalPerpPnlEstimated -> put(index, "Includes estimated perpetual P&L")
                    }
                }
                if (hasReportedEndpoint) put(points.lastIndex, REPORTED_CURRENT_POINT_NOTE)
            },
        exactValueAt =
            if (hideValues) {
                null
            } else {
                { index -> exact.getOrNull(index)?.let { money(it, currency) } }
            },
    )
}

/** A signed amount: "+$1,234.00" for gains, "-$12.00" for losses. */
internal fun signedMoney(
    value: Rational,
    currency: AssetId,
): String = (if (value > Rational.ZERO && !roundsToZero(value)) "+" else "") + value.asMoney(currency)

/** An amount shown as $0.00: under half a cent either way, so it reads as neither a gain nor a loss. */
private fun roundsToZero(value: Rational): Boolean {
    val halfCent = Rational.of("1") / Rational.of("200")
    return value < halfCent && value > Rational.ZERO - halfCent
}

internal fun tone(value: Rational?): ModelChangeTone =
    when {
        value == null || roundsToZero(value) -> ModelChangeTone.NEUTRAL
        value > Rational.ZERO -> ModelChangeTone.POSITIVE
        else -> ModelChangeTone.NEGATIVE
    }

/**
 * Portfolio-wide cost basis results. Each figure sums the lots and disposals whose value is known; [leftOut] counts priced
 * lots and disposals whose basis is unknown (no historical price when acquired). Missing classifications leave figures
 * unavailable. Open cost basis and unrealized gain leave out the [differing] holdings (account and coin) whose reported
 * balance disagrees with history, since their open lots do not describe what is held.
 */
internal data class PortfolioPerformance(
    val basis: Rational?,
    val unrealized: Rational?,
    val realized: Rational?,
    val leftOut: Int = 0,
    val differing: Int = 0,
) {
    val total: Rational? get() = if (unrealized == null || realized == null) null else unrealized + realized

    /** Unrealized gain as a percentage of the open cost basis. */
    val unrealizedPercent: String
        get() {
            if (basis == null || unrealized == null || basis <= Rational.ZERO) return "—"
            val percent = unrealized / basis * Rational.of("100")
            return (if (percent > Rational.ZERO) "+" else "") + percent.displayAmount() + "%"
        }
}

internal fun portfolioPerformance(
    view: AccountingView?,
    reportedDifferences: Set<BalanceKey> = emptySet(),
): PortfolioPerformance? {
    if (view == null) return null
    val uncertain = view.missingTreatments.isNotEmpty() || view.invalidTreatments.isNotEmpty()

    fun total(values: List<Rational?>): Rational? = if (uncertain) null else Rational.sum(values.filterNotNull())

    fun differs(lot: io.valroot.core.accounting.Lot) = BalanceKey(lot.account, lot.asset) in reportedDifferences
    val open = view.report.valuations.filterNot { differs(it.lot) }
    return PortfolioPerformance(
        total(
            view.report.lots
                .filterNot(::differs)
                .map { it.basis },
        ),
        total(open.map { it.unrealizedGain }),
        total(view.report.disposals.map { it.gain }),
        // Coins without any price are already left out of totals; only priced figures missing a basis are counted.
        open.count { it.value != null && it.unrealizedGain == null } +
            view.report.disposals.count { it.proceeds != null && it.gain == null },
        view.report.lots
            .filter(::differs)
            .map { BalanceKey(it.account, it.asset) }
            .distinct()
            .size,
    )
}

/** Exact accounting figures prepared together so portfolio rows do not rescan and refold the report while composing. */
internal data class PortfolioAccountingProjection(
    val performance: PortfolioPerformance?,
    val holdingGains: Map<AssetId, Triple<String, String, ModelChangeTone>>,
)

internal fun portfolioAccountingProjection(
    view: AccountingView?,
    valuations: List<io.valroot.core.application.AssetValuation>,
    reportedDifferences: Set<BalanceKey>,
    currency: AssetId,
): PortfolioAccountingProjection {
    val matchingView = view?.takeIf { it.report.quoteAsset == currency }
    val performance = portfolioPerformance(matchingView, reportedDifferences)
    val gains =
        if (matchingView == null) {
            emptyMap()
        } else {
            val lots = matchingView.report.lots.groupBy { it.asset }
            val valuedLots = matchingView.report.valuations.groupBy { it.lot.asset }
            val differingAssets = reportedDifferences.mapTo(mutableSetOf()) { it.asset }
            valuations.associate { asset ->
                val scoped =
                    matchingView.copy(
                        report =
                            matchingView.report.copy(
                                lots = lots[asset.asset].orEmpty(),
                                valuations = valuedLots[asset.asset].orEmpty(),
                                disposals = emptyList(),
                            ),
                    )
                asset.asset to holdingGain(scoped, asset, asset.asset in differingAssets)
            }
        }
    return PortfolioAccountingProjection(performance, gains)
}
