package io.valroot.ui

import io.valroot.core.accounting.Treatment
import io.valroot.core.application.ActivityFilter
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.ledger.MovementRole
import io.valroot.core.market.PriceStatus
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.Rational
import io.valroot.core.reconcile.EffectiveActivity
import io.valroot.ui.model.ModelMetric
import io.valroot.ui.model.ModelTransactionCard

internal data class TransactionTimeline(
    val entries: List<EffectiveActivity>,
    val cards: List<ModelTransactionCard>,
    val metrics: List<ModelMetric>,
    val total: Int,
)

/**
 * The transactions of a coin: the filter's asset and its [ActivityFilter.sameCoin] assets, such as Bitcoin held on-chain
 * and on exchanges. Each card shows the coin asset its transaction moved. Quantity-weighted gross execution prices
 * exclude fees and unconfirmed/reversed records.
 */
internal fun transactionTimeline(
    app: PortfolioApplication,
    data: PortfolioSnapshot,
    filter: ActivityFilter,
    type: String,
): TransactionTimeline {
    val coin = setOf(requireNotNull(filter.asset)) + filter.sameCoin
    val accounts = app.transactions.accounts(filter.portfolio)
    val all = app.transactions.entries(filter).filter { entry -> type == "All" || transactionKind(entry, coin, accounts) == type }
    val page = all.drop(filter.offset).take(filter.limit)
    val catalog = (data.valuations + data.marketCoins.map { it.detailValuation() }).associateBy { it.asset }

    fun decimals(id: AssetId) = catalog[id]?.metadata?.decimals ?: if (id.value in listOf("USD", "EUR", "GBP")) 2 else null

    fun units(
        value: ExactInteger,
        id: AssetId,
    ): String = decimals(id)?.let { "${quantity(value, it)} ${catalog[id]?.metadata?.symbol ?: id.value}" } ?: "$value atomic ${id.value}"

    fun historicPrice(
        id: AssetId,
        atMillis: Long,
    ): Rational? =
        // A currency held on an exchange (fiat:USD) is worth one of the same currency, as in valuations.
        if (id == data.currency ||
            io.valroot.core.exchange.ExchangeAssets
                .currencyOf(id) == data.currency
        ) {
            Rational.fromDecimal(ExactDecimal.parse("1"))
        } else {
            app.analytics
                .priceSeries(id, data.currency, listOf(atMillis))
                .single()
                .takeIf { it.priceStatus == PriceStatus.FRESH }
                ?.price
                ?.price
                ?.value
                ?.let(Rational::fromDecimal)
        }

    fun magnitude(
        units: ExactInteger,
        id: AssetId,
    ): Rational? = decimals(id)?.let { Rational.fromDecimal(ExactDecimal(if (units.sign < 0) -units else units, it)) }

    /**
     * What a trade leg [leg] of the coin cost ([buy]) or brought, in the display currency: its accounting treatment's
     * total, or else the trade's other legs valued at the trade's time, as an exchange trade paid in USDT has. That needs
     * [leg] to be the only leg going its way: a conversion of several assets into one (Binance dust) does not say which
     * part each brought, so it has no price here.
     */
    fun consideration(
        entry: EffectiveActivity,
        leg: io.valroot.core.ledger.Movement,
        buy: Boolean,
    ): Rational? {
        val treatments = app.accounting.treatments(entry.activity.id)
        val total =
            if (buy) {
                treatments.filterIsInstance<Treatment.Acquire>().find { it.movement == leg.id }?.cost
            } else {
                treatments.filterIsInstance<Treatment.Dispose>().find { it.movement == leg.id }?.proceeds
            }
        if (total != null) return total.amount.takeIf { total.asset == data.currency }
        val legs = entry.activity.movements.filter { it.role == MovementRole.TRADE_LEG && it.accountId == leg.accountId }
        val (side, paid) = legs.partition { (it.amount.atomicUnits.sign > 0) == buy }
        if (paid.isEmpty() || side != listOf(leg) || paid.any { it.amount.assetId in coin }) return null
        return paid.fold(Rational.ZERO as Rational?) { sum, m ->
            val quantity = magnitude(m.amount.atomicUnits, m.amount.assetId)
            val price = historicPrice(m.amount.assetId, entry.activity.occurredAtEpochMillis)
            if (sum == null || quantity == null || price == null) null else sum + quantity * price
        }
    }

    fun average(buy: Boolean): String {
        var sum = Rational.ZERO
        var quantity = Rational.ZERO
        var eligible = 0
        var count = 0
        for (entry in all.filter { it.activity.kind == ActivityKind.TRADE && it.activity.status == ActivityStatus.CONFIRMED }) {
            val movements =
                entry.activity.movements.filter {
                    it.amount.assetId in coin &&
                        it.accountId in accounts &&
                        it.role == MovementRole.TRADE_LEG &&
                        (it.amount.atomicUnits.sign > 0) == buy
                }
            for (m in movements) {
                count++
                val value = if (entry.unresolvedMovementIds.isEmpty()) consideration(entry, m, buy) else null
                val amount = magnitude(m.amount.atomicUnits, m.amount.assetId)
                if (value != null && amount != null) {
                    sum += value
                    quantity += amount
                    eligible++
                }
            }
        }
        val trades = if (buy) "buy" else "sell"
        return when {
            count == 0 -> "No ${trades}s"
            quantity == Rational.ZERO -> "No priced ${trades}s"
            eligible < count -> (sum / quantity).asMoney(data.currency) + " · from $eligible of $count ${trades}s"
            else -> (sum / quantity).asMoney(data.currency)
        }
    }
    val accountNames = data.ownership.accounts.associate { it.id to it.label }
    val cards =
        page.map { entry ->
            val activity = entry.activity
            val asset = movedCoinAsset(entry, coin, accounts) ?: requireNotNull(filter.asset)
            val relevant =
                activity.movements.filter {
                    it.amount.assetId == asset && it.accountId in accounts && it.role != MovementRole.FEE
                }
            val selected = relevant.ifEmpty { activity.movements.filter { it.amount.assetId == asset && it.accountId in accounts } }
            val net = selected.fold(ExactInteger.ZERO) { total, m -> total + m.amount.atomicUnits }
            val quantity =
                if (net.sign ==
                    0
                ) {
                    selected.filter { it.amount.atomicUnits.sign > 0 }.fold(ExactInteger.ZERO) { total, m -> total + m.amount.atomicUnits }
                } else if (net.sign <
                    0
                ) {
                    -net
                } else {
                    net
                }

            fun party(positive: Boolean): String {
                val candidates =
                    activity.movements
                        .filter {
                            it.amount.assetId == asset &&
                                (it.role != MovementRole.FEE || relevant.isEmpty()) &&
                                (it.amount.atomicUnits.sign > 0) == positive
                        }.map { accountNames[it.accountId] ?: it.accountId.value }
                        .distinct()
                return candidates.joinToString().ifEmpty {
                    activity.movements
                        .mapNotNull { it.counterparty }
                        .distinct()
                        .joinToString()
                        .ifEmpty { "—" }
                }
            }
            val fees = activity.movements.filter { it.accountId in accounts && it.role == MovementRole.FEE }
            val fee =
                fees
                    .joinToString(" + ") {
                        units(
                            if (it.amount.atomicUnits.sign <
                                0
                            ) {
                                -it.amount.atomicUnits
                            } else {
                                it.amount.atomicUnits
                            },
                            it.amount.assetId,
                        )
                    }.ifEmpty { if (activity.unallocatedFees.isEmpty()) "—" else "Unallocated · details" }

            fun worth(price: ExactDecimal?): String =
                if (price == null ||
                    decimals(asset) == null ||
                    activity.status != ActivityStatus.CONFIRMED ||
                    entry.unresolvedMovementIds.isNotEmpty()
                ) {
                    "—"
                } else {
                    money(ExactDecimal(quantity, requireNotNull(decimals(asset))) * price, data.currency)
                }
            val now =
                if (asset == data.currency) {
                    ExactDecimal.parse("1")
                } else {
                    catalog[asset]
                        ?.takeIf { it.priceStatus == PriceStatus.FRESH }
                        ?.price
                        ?.price
                        ?.value
                }
            val historic =
                if (asset == data.currency) {
                    ExactDecimal.parse("1")
                } else {
                    app
                        .analytics
                        .priceSeries(asset, data.currency, listOf(activity.occurredAtEpochMillis))
                        .single()
                        .takeIf {
                            it.priceStatus ==
                                PriceStatus.FRESH
                        }?.price
                        ?.price
                        ?.value
                }
            val executionEvidence =
                app.transactions.draft(activity.id)?.takeIf {
                    it.quote == data.currency && entry.activity.movements == entry.original.movements
                }
            val execution =
                when {
                    executionEvidence?.asset == asset -> executionEvidence.unitPrice
                    relevant.isEmpty() && executionEvidence?.feeAsset == asset -> executionEvidence.feeUnitPrice
                    else -> null
                }

            // The other side of a trade where no account of it is named: what was paid for the coin, or received for it.
            val traded = activity.movements.any { it.role == MovementRole.TRADE_LEG && it.amount.assetId in coin }

            fun counterLegs(positive: Boolean): String? =
                activity.movements
                    .takeIf { traded }
                    .orEmpty()
                    .filter {
                        it.role == MovementRole.TRADE_LEG &&
                            it.amount.assetId !in coin &&
                            it.accountId in accounts &&
                            (it.amount.atomicUnits.sign > 0) == positive
                    }.joinToString(" + ") {
                        units(if (it.amount.atomicUnits.sign < 0) -it.amount.atomicUnits else it.amount.atomicUnits, it.amount.assetId)
                    }.ifEmpty { null }
            val paid = counterLegs(false)
            val received = counterLegs(true)
            ModelTransactionCard(
                activity.id.value,
                activityName(activity) ?: transactionKind(entry, coin, accounts),
                dateTime(activity.occurredAtEpochMillis) +
                    (if (activity.status == ActivityStatus.CONFIRMED) "" else " · ${activity.status.name.lowercase()}") +
                    if (activity.manual) " · Manual" else "",
                party(false).let { if (it == "—") paid ?: it else it },
                party(true).let { if (it == "—") received ?: it else it },
                units(quantity, asset),
                fee,
                worth(now),
                worth(
                    execution ?: historic,
                ),
                account =
                    selected
                        .map { accountNames[it.accountId] ?: "Unnamed account" }
                        .distinct()
                        .joinToString()
                        .ifEmpty { "—" },
                consideration =
                    listOfNotNull(
                        paid?.let { "Paid $it" },
                        received?.let { "Received $it" },
                    ).joinToString(" · ").ifEmpty { null },
            )
        }
    return TransactionTimeline(
        page,
        cards,
        listOf(
            ModelMetric("Avg. Buy Price", average(true)),
            ModelMetric("Avg. Sell Price", average(false)),
            ModelMetric("Transactions", all.size.toString()),
        ),
        all.size,
    )
}

/** A name for activities whose kind says too little: a pooled HyperCore account's perp results and funding. */
internal fun activityName(activity: io.valroot.core.ledger.Activity): String? =
    when (
        io.valroot.core.exchange.hyperliquid.HyperliquidPerpActivity
            .of(activity.id)
    ) {
        io.valroot.core.exchange.hyperliquid.HyperliquidPerpActivity.RESULT -> "Perp result"
        io.valroot.core.exchange.hyperliquid.HyperliquidPerpActivity.FUNDING -> "Perp funding"
        null -> null
    }

/** The asset of [coin] a transaction moved in [accounts], preferring a leg that is not a fee; null if none. */
private fun movedCoinAsset(
    entry: EffectiveActivity,
    coin: Set<AssetId>,
    accounts: Set<io.valroot.core.model.AccountId>,
): AssetId? {
    val moved = entry.activity.movements.filter { it.amount.assetId in coin && it.accountId in accounts }
    return (moved.firstOrNull { it.role != MovementRole.FEE } ?: moved.firstOrNull())?.amount?.assetId
}

/** What a transaction was for the assets of one coin ([coin]): buy, sell, deposit and so on, or a fee. */
internal fun transactionKind(
    entry: EffectiveActivity,
    coin: Set<AssetId>,
    accounts: Set<io.valroot.core.model.AccountId>,
): String {
    val a = entry.activity
    val legs = a.movements.filter { it.accountId in accounts && it.amount.assetId in coin && it.role != MovementRole.FEE }
    if (legs.isEmpty()) return "Fee"
    // Balance corrections derived from the provider's balance, not transactions it listed.
    if (a.id.value.startsWith("evm-adjust:") || (a.id.value.startsWith("evm-rebase:") && a.kind != ActivityKind.REWARD)) return "Adjustment"
    return when (a.kind) {
        ActivityKind.TRADE ->
            if (legs
                    .first()
                    .amount.atomicUnits.sign > 0
            ) {
                "Buy"
            } else {
                "Sell"
            }
        ActivityKind.DEPOSIT -> "Deposit"
        ActivityKind.PAYMENT -> "Withdrawal"
        ActivityKind.REWARD -> "Reward"
        ActivityKind.TRANSFER -> "Transfer"
        ActivityKind.OTHER -> "Other"
    }
}
