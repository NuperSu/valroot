package io.valroot.ui

import io.valroot.core.application.AssetValuation
import io.valroot.core.application.HistoryPoint
import io.valroot.core.market.PriceStatus
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal

/** History range chips by the period they select: days back, or -1 for an hour, -2 for the year to date, 0 for all. */
internal val HISTORY_RANGE_LABELS = mapOf(-1 to "1H", 1 to "1D", 7 to "1W", 30 to "1M", 90 to "3M", -2 to "YTD", 365 to "1Y", 0 to "ALL")

internal fun historyBoundariesDiffer(points: List<HistoryPoint>): Boolean =
    points.firstOrNull()?.reportedBalanceDifferences?.isNotEmpty() == true ||
        points.lastOrNull()?.reportedBalanceDifferences?.isNotEmpty() == true

/** The value change across [points], from the first to the last valuation as the chart draws it, and its percentage. */
internal fun portfolioValueChange(
    points: List<HistoryPoint>,
    currency: AssetId,
    period: String,
    amountsHidden: Boolean = false,
): String {
    val delta = portfolioValueDelta(points, currency)
    val percent = portfolioValuePercent(points)
    return "Value change · $period · " +
        if (delta == "—") "—" else delta.hiddenIf(amountsHidden) + if (percent == "—") "" else " ($percent)"
}

internal fun portfolioValuePercent(points: List<HistoryPoint>): String {
    val first = points.firstOrNull()?.let(::historyTotal) ?: return "—"
    val last = points.lastOrNull()?.let(::historyTotal) ?: return "—"
    if (points.size < 2 || first.coefficient.sign <= 0) return "—"
    val change =
        (
            io.valroot.core.model.Rational
                .fromDecimal(last - first) /
                io.valroot.core.model.Rational
                    .fromDecimal(first)
        ) *
            io.valroot.core.model.Rational
                .of("100")
    return "${change.displayAmount()}%"
}

internal fun unitPriceChange(
    first: io.valroot.core.model.ExactDecimal?,
    last: io.valroot.core.model.ExactDecimal?,
    period: String,
): String {
    if (first == null || last == null || first.coefficient.sign <= 0) return "Price change · $period · —"
    val ratio =
        (
            io.valroot.core.model.Rational
                .fromDecimal(last - first) /
                io.valroot.core.model.Rational
                    .fromDecimal(first)
        ) *
            io.valroot.core.model.Rational
                .of("100")
    return "Price change · $period · ${ratio.displayAmount()}%"
}

internal fun portfolioValueDelta(
    points: List<HistoryPoint>,
    currency: AssetId,
): String {
    val first = points.firstOrNull()?.let(::historyTotal) ?: return "—"
    val last = points.lastOrNull()?.let(::historyTotal) ?: return "—"
    return if (points.size >= 2) money(last - first, currency) else "—"
}

/**
 * What the change across [points] owes to balances a provider reports and recorded activity does not add up to, named
 * by asset, or null when the first and last points agree with recorded activity or the difference has no price.
 */
internal fun reportedChangeNote(
    points: List<HistoryPoint>,
    currency: AssetId,
    amountsHidden: Boolean,
): String? {
    if (points.size < 2 || !historyBoundariesDiffer(points)) return null
    val first = points.first()
    val last = points.last()
    val excess = reportedExcess(last) - reportedExcess(first)
    if (excess.coefficient.sign == 0) return null
    val names =
        listOf(first, last)
            .flatMap { point ->
                point.reportedBalanceDifferences.map { key ->
                    point.valuations
                        .find { it.asset == key.asset }
                        ?.metadata
                        ?.symbol ?: key.asset.value
                }
            }.distinct()
    val amount =
        signedMoney(
            io.valroot.core.model.Rational
                .fromDecimal(excess),
            currency,
        ).hiddenIf(amountsHidden)
    return "Includes $amount from ${names.joinedNames()} balances that recorded activity does not account for."
}

/** The value [point]'s reported balances add beyond the quantities recorded activity adds up to. */
private fun reportedExcess(point: HistoryPoint): ExactDecimal {
    val assets = point.reportedBalanceDifferences.map { it.asset }.toSet()

    fun total(valuations: List<AssetValuation>) =
        valuations
            .filter { it.asset in assets && it.value != null && it.priceStatus == PriceStatus.FRESH }
            .fold(ExactDecimal.parse("0")) { sum, it -> sum + requireNotNull(it.value) }
    return total(point.valuations) - total(point.recordedValuations)
}

private fun List<String>.joinedNames(): String =
    when (size) {
        0 -> ""
        1 -> single()
        else -> dropLast(1).joinToString(", ") + " and " + last()
    }
