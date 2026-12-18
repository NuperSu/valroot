package io.valroot.core.application

import io.valroot.core.exchange.HistoryCoverage
import io.valroot.core.exchange.hyperliquid.HyperliquidFundingHistory
import io.valroot.core.exchange.hyperliquid.HyperliquidHistoricalValuation
import io.valroot.core.holdings.BalanceCoverage
import io.valroot.core.holdings.BalanceKey
import io.valroot.core.holdings.BalanceView
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.Movement
import io.valroot.core.market.AssetMetadata
import io.valroot.core.market.PriceResult
import io.valroot.core.market.PriceStatus
import io.valroot.core.model.AccountId
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.PortfolioId
import io.valroot.core.ownership.AccountKind

enum class HistoricalGap {
    NO_CONFIRMED_ACTIVITY,
    BEFORE_EXCHANGE_HISTORY,
    EXCHANGE_HISTORY_INCOMPLETE,
    SOLANA_HISTORY_INCOMPLETE,
    REPORTED_BALANCE_UNEXPLAINED,
    UNSUPPORTED_FUTURES,
}

data class HistoricalAccount(
    val id: AccountId,
    val label: String,
    val holdings: List<AssetValuation>,
    val gaps: Set<HistoricalGap>,
)

/** Recorded units, not converted at today's price. Rewards include non-staking rewards. */
data class HistoricalIncome(
    val key: BalanceKey,
    val netFees: ExactInteger,
    val netRewards: ExactInteger,
)

data class TimeMachineSnapshot(
    val atMillis: Long,
    val currency: AssetId,
    val accounts: List<HistoricalAccount>,
    val holdings: List<AssetValuation>,
    val recordedQuantities: Map<BalanceKey, ExactInteger>,
    val metadata: Map<AssetId, AssetMetadata>,
    val income: List<HistoricalIncome>,
    val hiddenHoldings: Int,
    val earliestActivityMillis: Long?,
    val historicalPerpPnlEstimated: Boolean,
    val historicalPerpPnlIncomplete: Boolean,
)

data class HistoricalActivity(
    val atMillis: Long,
    val kind: ActivityKind,
    val movements: List<Movement>,
)

data class HistoricalActivityPage(
    val items: List<HistoricalActivity>,
    val hasMore: Boolean,
)

/** Corrected economic history, not a claim about what was known at the selected date. */
class TimeMachineService internal constructor(
    private val context: AppContext,
) : AppService(context) {
    // The underlying EffectiveLedger is reused only while all of its revision-stamped inputs agree.
    private var indexed: HistoricalLedgerIndex? = null

    private fun history(): HistoricalLedgerIndex {
        val effective = ledger()
        return indexed?.takeIf { it.source === effective }
            ?: HistoricalLedgerIndex(effective).also { indexed = it }
    }

    /**
     * Reconstructs the selected instant, never substituting the current provider-reported balances. Late downloads of
     * quotes dated at or before the selected instant are useful. A later-dated quote is not.
     */
    fun snapshot(
        atMillis: Long,
        portfolio: PortfolioId? = null,
    ): TimeMachineSnapshot {
        app.assets.ensureDefaults()
        val knownAt = now()
        require(atMillis <= knownAt) { "Historical instant cannot be in the future" }
        return db.readTransaction { snapshotInRead(atMillis, knownAt, portfolio) }
    }

    private fun snapshotInRead(
        at: Long,
        knownAt: Long,
        portfolio: PortfolioId?,
    ): TimeMachineSnapshot {
        val catalog = ownership.load()
        val selected = app.assets.scopedAccounts(catalog, portfolio)
        val quote = app.assets.portfolioCurrency(portfolio)
        val ledger = history()
        val accountsWithEvents = ledger.accountsWithEventsAt(at, selected)
        val totals = ledger.balancesAt(at, selected)
        val recorded = totals.mapValues { it.value.quantity }.toMutableMap()
        // HyperCore has timestamped funding inputs, unlike newer/single-balance exchange snapshots.
        HyperliquidFundingHistory(context).adjustments(listOf(at), selected, ledger::effective).forEach { adjustment ->
            if (adjustment.atMillis <= at) {
                recorded[adjustment.key] = (recorded[adjustment.key] ?: ExactInteger.ZERO) + adjustment.units
            }
        }
        val settled = BalanceView(recorded, BalanceCoverage.UNKNOWN, at)
        val perp = HyperliquidHistoricalValuation(context).samples(listOf(at), selected) { false }[at]
        val valued = perp?.apply(settled) ?: settled
        val allAssets = (valued.quantities.keys + totals.keys).mapTo(mutableSetOf()) { it.asset }
        val hidden = app.assets.hiddenAmong(allAssets)
        val visible = allAssets - hidden
        val metadata =
            market
                .metadataHistories(allAssets)
                .mapNotNull { (asset, versions) -> versions.firstOrNull { it.effectiveAtMillis <= at }?.let { asset to it } }
                .toMap()
        val policy = app.prices.policy(current = false)
        val savedPrices =
            app.prices
                .basesWithPrices(visible - quote, quote)
                .associateWith { asset -> app.prices.lookup(asset, quote, at, knownAt, policy) }
        val solanaGaps = solanaCoverage.read().filterKeys { it in selected }

        fun valuations(quantities: Map<BalanceKey, ExactInteger>): List<AssetValuation> =
            app.assets.valuations(
                valued.copy(quantities = quantities),
                quote,
                knownAt,
                policy,
                priceAt = { asset -> savedPrices[asset] ?: PriceResult(PriceStatus.MISSING, null) },
                metadataAt = metadata::get,
                solanaGaps = solanaGaps,
                hiddenAssets = hidden,
            )

        val recordedOpen = recorded.filterValues { it.sign != 0 }
        val positions = valued.quantities.filterValues { it.sign != 0 }
        val byAccount = positions.entries.groupBy { it.key.account }
        val exchangeNetworks =
            io.valroot.core.exchange.ExchangeKind.entries
                .map { it.network }
                .toSet()
        val exchangeAccounts =
            catalog.targets
                .filter { it.identity.networkId in exchangeNetworks && it.accountId in selected }
                .mapTo(mutableSetOf()) { it.accountId }
        val pooledAccounts = app.exchanges.targets(io.valroot.core.exchange.ExchangeKind.HYPERLIQUID).mapTo(mutableSetOf()) { it.first }
        val futuresAccounts =
            buildSet {
                (selected - pooledAccounts).chunked(200).forEach { batch ->
                    futuresRepository.coverage(batch).forEach { add(it.first) }
                }
            }
        val unexplained =
            REPORTED_BALANCE_PROVIDERS
                .flatMap { holdings.latestReported(it, at).values }
                .filter {
                    it.account in selected &&
                        it.asset !in hidden &&
                        ledger.quantityAt(BalanceKey(it.account, it.asset), it.atMillis) != it.quantity
                }.mapTo(mutableSetOf()) { it.account }
        val accountSnapshots =
            catalog.accounts
                .filter { it.id in selected && (it.kind != AccountKind.GROUP || it.id in byAccount || it.id in accountsWithEvents) }
                .map { account ->
                    val id = account.id
                    HistoricalAccount(
                        id,
                        account.label,
                        valuations(byAccount[id].orEmpty().associate { it.key to it.value }),
                        buildSet {
                            if (id !in accountsWithEvents) add(HistoricalGap.NO_CONFIRMED_ACTIVITY)
                            if (id in exchangeAccounts) {
                                val coverage = app.exchanges.coverage(id)
                                if (coverage.historyFromMillis?.let { at < it } == true) add(HistoricalGap.BEFORE_EXCHANGE_HISTORY)
                                if (coverage.coverage != HistoryCoverage.COMPLETE) add(HistoricalGap.EXCHANGE_HISTORY_INCOMPLETE)
                            }
                            if (solanaGaps[id].orEmpty().any { it.fromMillis == null || it.fromMillis <= at }) {
                                add(HistoricalGap.SOLANA_HISTORY_INCOMPLETE)
                            }
                            if (id in unexplained) add(HistoricalGap.REPORTED_BALANCE_UNEXPLAINED)
                            if (id in futuresAccounts) add(HistoricalGap.UNSUPPORTED_FUTURES)
                        },
                    )
                }.sortedWith(compareBy({ it.holdings.isEmpty() }, { it.label.lowercase() }, { it.id.value }))
        return TimeMachineSnapshot(
            at,
            quote,
            accountSnapshots,
            valuations(positions),
            recordedOpen,
            metadata,
            totals
                .mapNotNull { (key, value) ->
                    if (value.fees.sign == 0 && value.rewards.sign == 0) null else HistoricalIncome(key, value.fees, value.rewards)
                }.sortedWith(compareBy({ it.key.asset.value }, { it.key.account.value })),
            positions.keys
                .map { it.asset }
                .toSet()
                .count { it in hidden },
            ledger.firstActivityAt(selected)?.takeIf { it <= knownAt },
            perp?.estimated == true,
            perp?.incomplete == true,
        )
    }

    /** Only the selected scope's movements are exposed, including on multi-account transfers. */
    fun activity(
        atMillis: Long,
        portfolio: PortfolioId? = null,
        account: AccountId? = null,
        asset: AssetId? = null,
        offset: Int = 0,
        limit: Int = 15,
    ): HistoricalActivityPage {
        require(atMillis <= now() && offset >= 0 && limit in 1..100)
        return db.readTransaction {
            val selected = app.assets.scopedAccounts(ownership.load(), portfolio)
            val rows =
                history()
                    .activityAt(atMillis, selected, account, asset)
                    .drop(offset)
                    .take(limit + 1)
                    .toList()
            HistoricalActivityPage(rows.take(limit), rows.size > limit)
        }
    }

    /** Captures saved historical inputs now; the returned computation can run off the database worker. */
    fun prepareAccounting(
        atMillis: Long,
        portfolio: PortfolioId? = null,
    ): (() -> Unit) -> AccountingView {
        val knownAt = now()
        require(atMillis <= knownAt) { "Historical instant cannot be in the future" }
        return app.accounting.prepareHistoricalReport(atMillis, portfolio, knownAt)
    }
}
