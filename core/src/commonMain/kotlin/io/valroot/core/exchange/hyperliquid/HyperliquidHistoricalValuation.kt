package io.valroot.core.exchange.hyperliquid

import io.valroot.core.application.AppContext
import io.valroot.core.exchange.ExchangeAssets
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.StreamEndReason
import io.valroot.core.futures.FuturesProduct
import io.valroot.core.futures.FuturesSource
import io.valroot.core.holdings.BalanceKey
import io.valroot.core.holdings.BalanceView
import io.valroot.core.model.AccountId
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.Rational

/** Estimates first-DEX unrealized P&L for pooled HyperCore accounts, whose settled cash is already in the ledger. */
internal class HyperliquidHistoricalValuation(
    private val context: AppContext,
) {
    internal data class Sample(
        val changes: Map<BalanceKey, ExactInteger>,
        val estimated: Boolean,
        val incomplete: Boolean,
    ) {
        fun apply(view: BalanceView): BalanceView {
            if (changes.isEmpty()) return view
            val quantities = view.quantities.toMutableMap()
            changes.forEach { (key, units) -> quantities[key] = (quantities[key] ?: ExactInteger.ZERO) + units }
            return view.copy(quantities = quantities)
        }
    }

    private data class AccountSample(
        val at: Long,
        val key: BalanceKey,
        val units: ExactInteger?,
        val estimated: Boolean = false,
    )

    fun samples(
        times: List<Long>,
        selected: Set<AccountId>,
        current: (Long) -> Boolean,
    ): Map<Long, Sample> {
        if (times.isEmpty()) return emptyMap()
        val targets =
            context.app.exchanges
                .targets(ExchangeKind.HYPERLIQUID)
                .filter { it.first in selected }
        if (targets.isEmpty()) return emptyMap()
        val kind = ExchangeKind.HYPERLIQUID
        val coin = context.exchangeCoins.coins(kind.id)[HyperliquidDecoder.USDC]?.first
        val asset =
            if (coin.isNullOrEmpty() || coin.startsWith(":")) {
                ExchangeAssets.unlisted(kind.id, HyperliquidDecoder.USDC)
            } else {
                ExchangeAssets.asset(coin)
            }
        if (asset in context.app.assets.hiddenAmong(setOf(asset))) return emptyMap()
        val decimals = context.market.metadataAt(asset, Long.MAX_VALUE)?.decimals ?: return emptyMap()
        return targets
            .flatMap { (account, address) -> accountSamples(BalanceKey(account, asset), address, decimals, times, current) }
            .groupBy { it.at }
            .mapValues { (_, samples) ->
                Sample(
                    samples.mapNotNull { sample -> sample.units?.takeIf { it.sign != 0 }?.let { sample.key to it } }.toMap(),
                    samples.any { it.estimated },
                    samples.any { it.units == null },
                )
            }
    }

    private fun accountSamples(
        key: BalanceKey,
        address: String,
        decimals: Int,
        times: List<Long>,
        current: (Long) -> Boolean,
    ): List<AccountSample> {
        val account = key.account
        val snapshot = context.exchangeSync.snapshot(account)?.first ?: return emptyList()
        val periods = HyperliquidPooled.periodsIn(snapshot).orEmpty()
        if (periods.isEmpty()) return emptyList()
        val rows = context.exchangeSync.rows(account)
        val bounds = HyperliquidPooled.resolvedPeriods(rows, address, periods)
        val fills =
            rows
                .filter { it.stream == HyperliquidDecoder.PERP_FILLS }
                .map { Hyperliquid.parseFills("[${it.payload}]").single() }
                .filter { !it.spot && ':' !in it.coin }
        val futures =
            context.futures
                .snapshots(listOf(account))
                .firstOrNull { it.source == FuturesSource.API }
                ?.snapshot
        val actual = futures?.positions.orEmpty().filter { it.product == FuturesProduct.perpDex("") }
        val earliestEvidence = fills.minOfOrNull { it.atMillis }
        val openWithoutFills = actual.any { position -> fills.none { it.coin == position.instrument } }
        val historyTimes = times.filterNot(current)
        val positions = HyperliquidPositionHistory.positions(fills, historyTimes)
        val instruments = positions.values.flatMap { it.keys }.toSet()
        val prices = HyperliquidPerpPrices(context.db).prices(instruments, historyTimes)
        val stream = context.exchangeSync.streams(account)[HyperliquidDecoder.FILLS]
        val gap = context.exchangeSync.streamEnds(account)[HyperliquidDecoder.FILLS]?.takeIf { it.reason == StreamEndReason.GAP }
        val report =
            if (times.any(current)) context.holdings.latestReported(Hyperliquid.BALANCE_PROVIDER, times.max())[key] else null

        return times.distinct().mapNotNull { at ->
            if (bounds.none { (from, until) -> at >= from && (until == null || at < until) }) return@mapNotNull null
            if (current(at)) {
                // Compare the current reported balance against its ledger plus the exact P&L reported in the same sync.
                if (report == null || futures?.complete != true || report.atMillis != futures.takenAtMillis || report.atMillis > at) {
                    return@mapNotNull null
                }
                if (actual.any { it.unrealized == null }) return@mapNotNull null
                val amount = actual.fold(Rational.ZERO) { sum, position -> sum + Rational.fromDecimal(requireNotNull(position.unrealized)) }
                return@mapNotNull AccountSample(at, key, amount.atomicUnits(decimals))
            }
            val open = positions[at].orEmpty()
            if (openWithoutFills ||
                (gap != null && at in gap.fromMillis..gap.toMillis) ||
                (
                    earliestEvidence != null &&
                        at < earliestEvidence &&
                        fills.any {
                            it.atMillis == earliestEvidence && it.startPosition?.coefficient?.sign != 0
                        }
                )
            ) {
                return@mapNotNull AccountSample(at, key, null)
            }
            if (open.isEmpty()) return@mapNotNull null
            if (stream == null || stream.toMillis < at) return@mapNotNull AccountSample(at, key, null)
            var total = Rational.ZERO
            for ((instrument, position) in open) {
                val price = prices[instrument]?.get(at) ?: return@mapNotNull AccountSample(at, key, null)
                total += position.pnl(price) ?: return@mapNotNull AccountSample(at, key, null)
            }
            AccountSample(at, key, total.atomicUnits(decimals), estimated = true)
        }
    }
}
