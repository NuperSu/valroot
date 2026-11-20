package io.valroot.ui

import io.valroot.core.application.HistoryPoint
import io.valroot.core.model.AssetId

internal const val REPORTED_BALANCE_HISTORY_NOTE =
    "Current value uses reported balances; earlier values use recorded activity. Value change is unavailable while these quantities differ."

internal fun historyBoundariesDiffer(points: List<HistoryPoint>): Boolean =
    points.firstOrNull()?.reportedBalanceDifferences?.isNotEmpty() == true ||
        points.lastOrNull()?.reportedBalanceDifferences?.isNotEmpty() == true

/** Change compares endpoint valuations with matching reported and recorded quantities. */
internal fun portfolioValueChange(
    points: List<HistoryPoint>,
    currency: AssetId,
    period: String,
): String {
    val first = points.firstOrNull()?.let(::historyTotal)
    val last = points.lastOrNull()?.let(::historyTotal)
    return "Value change · $period · " +
        if (!historyBoundariesDiffer(points) && points.size >= 2 && first != null && last != null) money(last - first, currency) else "—"
}

internal fun portfolioValuePercent(points: List<HistoryPoint>): String {
    if (historyBoundariesDiffer(points)) return "—"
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
    if (historyBoundariesDiffer(points)) return "—"
    val first = points.firstOrNull()?.let(::historyTotal) ?: return "—"
    val last = points.lastOrNull()?.let(::historyTotal) ?: return "—"
    return if (points.size >= 2) money(last - first, currency) else "—"
}
