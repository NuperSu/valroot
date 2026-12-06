package io.valroot.core.exchange.hyperliquid

import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.Rational

/** Linear first-DEX positions. Cash results, fees and funding are accounted for separately. */
internal object HyperliquidPositionHistory {
    private val ZERO = ExactDecimal.parse("0")

    data class Position(
        val size: ExactDecimal,
        val entry: Rational?,
    ) {
        fun pnl(price: ExactDecimal): Rational? = entry?.let { (Rational.fromDecimal(price) - it) * Rational.fromDecimal(size) }
    }

    /** Samples after all fills; unknown entries also retain evidence of missing position history. */
    fun positions(
        fills: List<HyperliquidFill>,
        times: List<Long>,
        gap: LongRange? = null,
    ): Map<Long, Map<String, Position>> {
        val groups =
            fills
                .filter { !it.spot && ':' !in it.coin }
                .distinctBy { it.key }
                .groupBy { it.atMillis }
                .entries
                .sortedBy { it.key }
        val current = mutableMapOf<String, Position>()
        // Each market has its own opening: another market's earlier fill proves nothing about it.
        val markets = groups.asSequence().flatMap { it.value.asSequence() }.groupBy { it.coin }
        for ((coin, market) in markets) {
            val (first, ordered) = order(market.takeWhile { it.atMillis == market.first().atMillis }, ZERO)
            val start = first.first().startPosition
            if (!ordered || start?.coefficient?.sign != 0 || !first.first().valid()) {
                current[coin] = Position(start ?: ZERO, null)
            }
        }
        var gapStarted = false

        fun invalidateGap() {
            for (coin in markets.keys) {
                current[coin] = Position(current[coin]?.size ?: ZERO, null)
            }
            gapStarted = true
        }
        val result = mutableMapOf<Long, Map<String, Position>>()
        var next = 0
        for (time in times.distinct().sorted()) {
            while (next < groups.size && groups[next].key <= time) {
                if (gap != null && !gapStarted && groups[next].key >= gap.first) invalidateGap()
                for ((coin, group) in groups[next].value.groupBy { it.coin }) {
                    val prior = current[coin]
                    val ordered = order(group, prior?.size ?: ZERO)
                    var position = prior
                    for (fill in ordered.first) position = apply(position, fill)
                    val inGap = gap != null && groups[next].key in gap
                    if (!ordered.second || inGap) position = position?.copy(entry = null)
                    val last = ordered.first.last()
                    val flat = position?.size?.coefficient?.sign == 0 && last.startPosition != null && last.valid()
                    if (position == null || (flat && ordered.second && !inGap)) {
                        current.remove(coin)
                    } else {
                        current[coin] = position
                    }
                }
                next++
            }
            if (gap != null && !gapStarted && time >= gap.first) invalidateGap()
            result[time] = current.toMap()
        }
        return result
    }

    private fun apply(
        previous: Position?,
        fill: HyperliquidFill,
    ): Position {
        val start = fill.startPosition ?: previous?.size ?: ZERO
        val continuous = fill.startPosition != null && start.compareTo(previous?.size ?: ZERO) == 0
        val oldEntry = if (continuous) previous?.entry else null
        val delta = if (fill.buy) fill.sz else ExactDecimal(-fill.sz.coefficient, fill.sz.scale)
        val end = start + delta
        val entry =
            when {
                !fill.valid() -> null
                fill.startPosition == null -> null
                end.coefficient.sign == 0 -> null
                start.coefficient.sign == 0 || start.coefficient.sign != end.coefficient.sign -> Rational.fromDecimal(fill.px)
                start.coefficient.sign != delta.coefficient.sign -> oldEntry
                oldEntry == null -> null
                else -> (oldEntry * absolute(start) + Rational.fromDecimal(fill.px) * absolute(delta)) / absolute(end)
            }
        return Position(end, entry)
    }

    private fun HyperliquidFill.valid(): Boolean = sz.coefficient.sign > 0 && px.coefficient.sign > 0 && (side == "B" || side == "A")

    private fun absolute(value: ExactDecimal): Rational =
        Rational.fromDecimal(if (value.coefficient.sign < 0) ExactDecimal(-value.coefficient, value.scale) else value)

    /** Position links establish execution order; a bounded search rejects ambiguous sequences. */
    private fun order(
        group: List<HyperliquidFill>,
        before: ExactDecimal,
    ): Pair<List<HyperliquidFill>, Boolean> {
        if (group.size == 1) return group to true
        val candidates = group.sortedWith(compareBy({ it.tid.padStart(24, '0') }, { it.key }))
        if (candidates.any { it.startPosition == null } || candidates.size > 64) return candidates to false

        fun search(anchor: ExactDecimal?): Pair<List<HyperliquidFill>, Boolean>? {
            var steps = 0
            var matches = 0
            var first: List<HyperliquidFill>? = null
            val path = mutableListOf<HyperliquidFill>()
            val used = BooleanArray(candidates.size)

            fun visit(size: ExactDecimal?) {
                if (++steps > 10_000 || matches > 1) return
                if (path.size == candidates.size) {
                    matches++
                    if (first == null) first = path.toList()
                    return
                }
                for (i in candidates.indices) {
                    val fill = candidates[i]
                    if (used[i] || (size != null && fill.startPosition!!.compareTo(size) != 0)) continue
                    used[i] = true
                    path += fill
                    visit(if (fill.buy) fill.startPosition!! + fill.sz else fill.startPosition!! - fill.sz)
                    path.removeAt(path.lastIndex)
                    used[i] = false
                    if (steps > 10_000 || matches > 1) break
                }
            }
            visit(anchor)
            return first?.let { it to (matches == 1 && steps <= 10_000) }
        }
        return search(before) ?: search(null) ?: (candidates to false)
    }
}
