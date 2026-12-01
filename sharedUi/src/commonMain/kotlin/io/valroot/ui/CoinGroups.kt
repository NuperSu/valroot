package io.valroot.ui

import io.valroot.core.application.AssetValuation
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal

/**
 * The key that puts assets of one coin together: the CoinGecko coin an asset is linked to ([links], from
 * `app.market.coinLinks()`), so HYPE on HyperCore and on HyperEVM, or ETH on every network, are one coin. An asset
 * linked to no coin is a coin of its own.
 */
internal fun coinKey(
    asset: AssetId,
    links: Map<AssetId, String>,
): String = links[asset]?.let { "coin $it" } ?: "asset ${asset.value}"

/** The held assets of one coin, named after the most valuable of them. */
internal class CoinGroup(
    val members: List<AssetValuation>,
) {
    init {
        require(members.isNotEmpty())
    }

    /** The member that names the coin: the most valuable, else the first. */
    val primary: AssetValuation = members.maxByOrNull { it.value ?: ExactDecimal.parse("0") } ?: members.first()

    /** The coin's identifier in lists and charts: its primary asset's ID. */
    val id: String get() = primary.asset.value
    val symbol: String get() = primary.metadata?.symbol ?: primary.asset.value
    val assets: Set<AssetId> = members.map { it.asset }.toSet()

    /** The members' summed value, or null when none has one. */
    val value: ExactDecimal? = members.mapNotNull { it.value }.reduceOrNull { sum, next -> sum + next }

    /** The summed quantity in whole units, or null when a member's precision is unknown. */
    val quantity: ExactDecimal? =
        members
            .map { member -> member.metadata?.let { ExactDecimal(member.amount.atomicUnits, it.decimals) } }
            .takeIf { quantities -> quantities.none { it == null } }
            ?.filterNotNull()
            ?.reduceOrNull { sum, next -> sum + next }
}

/** [valuations] grouped by coin ([coinKey]), in the order each coin first appears. */
internal fun coinGroups(
    valuations: List<AssetValuation>,
    links: Map<AssetId, String>,
): List<CoinGroup> = valuations.groupBy { coinKey(it.asset, links) }.values.map(::CoinGroup)

/** Each coin's share of the priced holdings (positive amounts with a positive value), largest first. */
internal fun coinAllocation(
    valuations: List<AssetValuation>,
    links: Map<AssetId, String>,
): List<Pair<CoinGroup, Double>> {
    val priced = valuations.filter { it.amount.atomicUnits.sign > 0 && it.value != null && it.value!!.coefficient.sign > 0 }
    val groups = coinGroups(priced, links).associateWith { it.value!!.toString().toDouble() }
    val total = groups.values.sum()
    if (total <= 0) return emptyList()
    return groups.entries.sortedByDescending { it.value }.map { it.key to it.value / total }
}
