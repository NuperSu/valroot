package io.valroot.ui

import io.valroot.core.application.AssetValuation
import io.valroot.core.application.HistoryPoint
import io.valroot.core.market.PriceStatus
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal

/** History range chips by the period they select: days back, or -1 for an hour, -2 for the year to date, 0 for all. */
internal val HISTORY_RANGE_LABELS = mapOf(-1 to "1H", 1 to "1D", 7 to "1W", 30 to "1M", 90 to "3M", -2 to "YTD", 365 to "1Y", 0 to "ALL")

internal const val REPORTED_CURRENT_POINT_NOTE = "Reported current balance · separate from recorded history"

/** Explains estimated or omitted Hyperliquid perpetual unrealized P&L represented in the sampled history. */
internal fun historicalPerpPnlNote(points: List<HistoryPoint>): String? {
    val estimated = points.any { it.historicalPerpPnlEstimated }
    val incomplete = points.any { it.historicalPerpPnlIncomplete }
    if (!estimated && !incomplete) return null
    return buildList {
        if (estimated) add("Hyperliquid historical unrealized P&L is estimated using perpetual candle closes.")
        if (incomplete) add("Some Hyperliquid historical unrealized P&L is missing because fill or price history is incomplete.")
    }.joinToString(" ")
}

/** A priced balance difference makes the current sample a different quantity basis from recorded history. */
internal fun hasReportedCurrentPoint(points: List<HistoryPoint>): Boolean {
    val point = points.lastOrNull() ?: return false
    val differingAssets = point.reportedBalanceDifferences.map { it.asset }.toSet()
    return (point.valuations.asSequence() + point.recordedValuations.asSequence())
        .any { it.asset in differingAssets && it.value != null && it.priceStatus == PriceStatus.FRESH }
}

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

/** The requested sampling span and the first gaps in its saved values or price coverage. */
internal fun portfolioCoverageDates(points: List<HistoryPoint>): List<String> {
    if (points.isEmpty()) return listOf("No saved history for this range.")

    fun dates(
        first: Long,
        last: Long,
    ): String = if (first == last) dateTime(first) else "${dateTime(first)} to ${dateTime(last)}"

    val gaps = mutableListOf<Pair<Long, Long>>()
    var start: Long? = null
    var end = points.first().atMillis
    for (point in points) {
        if (historyTotal(point) == null || historyUnpriced(point) > 0) {
            if (start == null) start = point.atMillis
            end = point.atMillis
        } else {
            start?.let { gaps += it to end }
            start = null
        }
    }
    start?.let { gaps += it to end }
    return buildList {
        add("Chart covers ${dates(points.first().atMillis, points.last().atMillis)}.")
        if (gaps.isNotEmpty()) {
            add("Incomplete samples: ${gaps.take(3).joinToString(" · ") { (first, last) -> dates(first, last) }}")
            if (gaps.size > 3) add("${gaps.size - 3} more gaps in this range.")
        }
    }
}

/** Endpoint changes require complete perpetual P&L at both boundaries. */
internal fun historyComparisonDelta(points: List<HistoryPoint>): ExactDecimal? {
    if (points.size < 2) return null
    val first = points.first()
    val last = points.last()
    if (first.historicalPerpPnlIncomplete || last.historicalPerpPnlIncomplete) return null
    val from = historyTotal(first) ?: return null
    val to = historyTotal(last) ?: return null
    return to - from
}

internal fun portfolioValuePercent(points: List<HistoryPoint>): String {
    val delta = historyComparisonDelta(points) ?: return "—"
    val first = historyTotal(points.first()) ?: return "—"
    if (first.coefficient.sign <= 0) return "—"
    val change =
        (
            io.valroot.core.model.Rational
                .fromDecimal(delta) /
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
    val text = ratio.displayAmount()
    // A rise is signed like the changes on Main; one that rounds to zero is not.
    val signed = if (ratio > io.valroot.core.model.Rational.ZERO && text.trimStart('0', '.').isNotEmpty()) "+$text" else text
    return "Price change · $period · $signed%"
}

/** The colour of a "Price change · … · X%" label: green for a rise, red for a fall, neutral when flat or unknown. */
internal fun changeToneOf(label: String): io.valroot.ui.model.ModelChangeTone {
    val value = label.substringAfterLast(" · ").removeSuffix("%").toDoubleOrNull()
    return when {
        value == null || value == 0.0 -> io.valroot.ui.model.ModelChangeTone.NEUTRAL
        value > 0 -> io.valroot.ui.model.ModelChangeTone.POSITIVE
        else -> io.valroot.ui.model.ModelChangeTone.NEGATIVE
    }
}

internal fun portfolioValueDelta(
    points: List<HistoryPoint>,
    currency: AssetId,
): String = historyComparisonDelta(points)?.let { money(it, currency) } ?: "—"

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
    if (excess.coefficient.sign == 0) {
        return if (hasReportedCurrentPoint(points)) "Current reported value is shown separately from recorded history." else null
    }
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
    return "Includes $amount from ${names.joinedNames()} balances that recorded activity does not account for." +
        if (hasReportedCurrentPoint(points)) " Current reported value is shown separately from recorded history." else ""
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
