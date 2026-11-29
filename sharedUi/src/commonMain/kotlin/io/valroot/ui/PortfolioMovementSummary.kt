package io.valroot.ui

import io.valroot.core.application.AnalyticsSnapshot
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.market.AssetMetadata
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactInteger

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
            "$title: ${parts.joinToString(", ")}"
        }
    return if (lines.isEmpty()) "No deposits or payments in this period." else lines.joinToString("\n")
}
