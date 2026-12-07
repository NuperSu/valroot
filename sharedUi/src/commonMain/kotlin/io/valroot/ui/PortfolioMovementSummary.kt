package io.valroot.ui

import io.valroot.core.application.AnalyticsSnapshot
import io.valroot.core.application.HistoryPoint
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.market.AssetMetadata
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.Rational

/**
 * Deposits and payments recorded between [before] and [after], per asset in its own units: what moved in and out of the
 * portfolio, as opposed to price changes. NFTs are counted, and tokens without a known symbol and decimals are counted
 * apart instead of being shown in raw units.
 */
internal fun portfolioMovementSummary(
    before: AnalyticsSnapshot,
    after: AnalyticsSnapshot,
    metadata: (AssetId) -> AssetMetadata?,
): String {
    val lines =
        listOf(ActivityKind.DEPOSIT to "Deposits", ActivityKind.PAYMENT to "Payments").mapNotNull { (kind, title) ->
            val moved =
                after.categories.filter { it.kind == kind }.mapNotNull { row ->
                    val previous = before.categories.find { it.kind == kind && it.asset == row.asset }
                    val net =
                        (row.incoming - (previous?.incoming ?: ExactInteger.ZERO)) -
                            (row.outgoing - (previous?.outgoing ?: ExactInteger.ZERO))
                    if (net.sign == 0) null else row.asset to net
                }
            if (moved.isEmpty()) return@mapNotNull null
            val nfts = moved.filter { isEvmNft(it.first) }
            val known = moved.filter { !isEvmNft(it.first) }.mapNotNull { (asset, net) -> metadata(asset)?.let { Triple(it, net, asset) } }
            val unknown = moved.size - nfts.size - known.size
            val parts =
                known.sortedBy { it.first.symbol }.map { (meta, net) ->
                    "${if (net.sign > 0) "+" else ""}${quantity(net, meta.decimals)} ${meta.symbol}"
                } +
                    listOfNotNull(
                        nfts.takeIf { it.isNotEmpty() }?.let { "${it.size} NFT${if (it.size == 1) "" else "s"}" },
                        unknown.takeIf { it > 0 }?.let { "$it other token${if (it == 1) "" else "s"}" },
                    )
            "$title · ${parts.joinToString(", ")}"
        }
    return if (lines.isEmpty()) "No deposits or payments in this period." else lines.joinToString("\n")
}

/**
 * How the prices of the largest holdings at the end of [points] moved across them, for example
 * "Prices: BTC −45.69%, stETH −44.03%": the part of a value change that is not money moved in or out. Null when no
 * holding has a price at both ends.
 */
internal fun portfolioPriceSummary(
    points: List<HistoryPoint>,
    limit: Int = 4,
): String? {
    val first = points.firstOrNull() ?: return null
    val last = points.lastOrNull()?.takeIf { points.size >= 2 } ?: return null
    val moves =
        last.valuations
            .filter { it.value != null && it.price != null }
            .sortedByDescending { it.value }
            .mapNotNull { end ->
                val start =
                    first.valuations
                        .find { it.asset == end.asset }
                        ?.price
                        ?.price
                        ?.value ?: return@mapNotNull null
                val symbol = end.metadata?.symbol ?: return@mapNotNull null
                if (start.coefficient.sign <= 0) return@mapNotNull null
                val ratio = Rational.fromDecimal(end.price!!.price.value - start) / Rational.fromDecimal(start) * Rational.of("100")
                val text = ratio.displayAmount()
                symbol to (if (ratio > Rational.ZERO && text.trimStart('0', '.').isNotEmpty()) "+$text" else text)
            }.distinctBy { it.first }
            .take(limit)
    return moves.takeIf { it.isNotEmpty() }?.joinToString(", ", prefix = "Prices: ") { (symbol, change) -> "$symbol $change%" }
}
