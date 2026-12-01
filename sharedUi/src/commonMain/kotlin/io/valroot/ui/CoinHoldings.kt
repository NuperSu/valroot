package io.valroot.ui

import io.valroot.core.application.AssetValuation
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.evm.EvmAssets
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.holdings.BalanceKey
import io.valroot.core.market.EvmPlatform
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import io.valroot.core.ownership.TrackingTarget

/** One held asset of a coin, as the coin page's per-chain breakdown shows it. */
internal data class CoinChainLine(
    val chain: String,
    val quantity: String,
    val value: String,
)

/**
 * The held assets of one coin summed across chains. [quantity] and [value] are null when any part cannot be summed (no
 * decimals or no price), so the page shows a dash rather than a partial total.
 */
internal data class CoinTotals(
    val quantity: ExactDecimal?,
    val value: ExactDecimal?,
    val chains: List<CoinChainLine>,
)

internal fun isEvmNft(asset: AssetId): Boolean = asset.value.contains("/nft:")

/**
 * What a coin page counts as held: the [selected] asset and the assets [linked] to the same coin, such as ETH on Base
 * next to ETH on Ethereum. A coin opened from the market lists is held only through its linked assets.
 */
internal fun coinHoldings(
    valuations: List<AssetValuation>,
    selected: AssetId,
    linked: Set<AssetId>,
): List<AssetValuation> = valuations.filter { it.asset == selected || it.asset in linked }

/** An EVM token contract (not the native coin and not an NFT). */
internal fun isEvmToken(asset: AssetId): Boolean = EvmAssets.chainOf(asset) != null && !isEvmNft(asset) && !asset.value.endsWith("/native")

/** Where an EVM asset is, by its network's name, or null for an asset that is not on an EVM chain. */
internal fun assetPlace(asset: AssetId): String? =
    EvmAssets.chainOf(asset)?.let { chain ->
        io.valroot.core.evm.Alchemy.NETWORKS
            .firstOrNull { it.chainId == chain }
            ?.name ?: "Chain $chain"
    }

/**
 * Where an asset is held, for a coin page's breakdown: an EVM asset's chain, Bitcoin or Solana on their own networks,
 * and an exchange balance by its exchanges ([exchangePlaces]); "Other" for anything else.
 */
internal fun assetChainName(
    asset: AssetId,
    choices: List<EvmPlatform>,
    exchanges: Map<AssetId, String> = emptyMap(),
): String = EvmAssets.chainOf(asset)?.let { evmChainName(choices, it) } ?: otherPlace(asset, exchanges) ?: "Other"

/** Where a holding is, for rows that share a symbol: its EVM network, the Bitcoin or Solana network, or its exchanges. */
internal fun holdingPlace(
    asset: AssetId,
    exchanges: Map<AssetId, String> = emptyMap(),
): String? = assetPlace(asset) ?: otherPlace(asset, exchanges)

/**
 * The exchanges holding each exchange balance (`coin:` assets) in [snapshot], named from the holding accounts' exchange
 * targets: "Hyperliquid" for HyperCore balances of an EVM wallet, "Bybit, MEXC" for a coin on both. An asset that an
 * account without an exchange target also holds is left out, so it reads as "Exchanges".
 */
internal fun exchangePlaces(snapshot: PortfolioSnapshot): Map<AssetId, String> =
    exchangePlaces(snapshot.ownership.targets, snapshot.balances.quantities)

internal fun exchangePlaces(
    targets: List<TrackingTarget>,
    quantities: Map<BalanceKey, ExactInteger>,
): Map<AssetId, String> {
    val exchangesOf =
        targets
            .filter { it.enabled }
            .mapNotNull { target ->
                ExchangeKind.entries.firstOrNull { it.network == target.identity.networkId }?.let {
                    target.accountId to
                        it.label
                }
            }.groupBy({ it.first }, { it.second })
    return quantities.entries
        .filter { (key, units) -> key.asset.value.startsWith("coin:") && units.sign != 0 }
        .groupBy({ it.key.asset }, { exchangesOf[it.key.account] })
        .filterValues { names -> names.none { it == null } }
        .mapValues { (_, names) ->
            names
                .flatMap { it.orEmpty() }
                .distinct()
                .sorted()
                .joinToString(", ")
        }
}

private fun otherPlace(
    asset: AssetId,
    exchanges: Map<AssetId, String>,
): String? =
    when {
        asset.value.startsWith("bitcoin:") -> "Bitcoin network"
        asset.value.startsWith("solana:") -> "Solana"
        asset.value.startsWith("coin:") -> exchanges[asset] ?: "Exchanges"
        else -> null
    }

/** Sums the held assets of one coin. [holdings] are the held assets that are the same coin, in the snapshot currency. */
internal fun coinTotals(
    holdings: List<AssetValuation>,
    currency: AssetId,
    choices: List<EvmPlatform>,
    exchanges: Map<AssetId, String> = emptyMap(),
): CoinTotals {
    val quantities = holdings.map { holding -> holding.metadata?.let { ExactDecimal(holding.amount.atomicUnits, it.decimals) } }
    val values = holdings.map { it.value }
    return CoinTotals(
        quantity = sumOrNull(quantities),
        value = sumOrNull(values),
        // Places holding none of the coin are left out, unless none holds any.
        chains =
            holdings.filter { it.amount.atomicUnits.sign != 0 }.ifEmpty { holdings }.map { holding ->
                CoinChainLine(
                    chain = assetChainName(holding.asset, choices, exchanges),
                    quantity = holdingQuantity(holding),
                    value = holding.value?.let { money(it, currency) } ?: "—",
                )
            },
    )
}

/** A held asset's quantity rounded as in lists ([quantity]) with its symbol, or the raw atomic units when its metadata is missing. */
internal fun holdingQuantity(holding: AssetValuation): String =
    holding.metadata?.let { "${quantity(holding.amount.atomicUnits, it.decimals)} ${it.symbol}" }
        ?: "${holding.amount.atomicUnits} atomic units"

private fun sumOrNull(values: List<ExactDecimal?>): ExactDecimal? =
    if (values.isEmpty() || values.any { it == null }) null else values.filterNotNull().reduce { total, next -> total + next }
