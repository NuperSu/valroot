package io.valroot.core.application

import io.valroot.core.bitcoin.BITCOIN_MAINNET
import io.valroot.core.bitcoin.bitcoinMainnetAddress
import io.valroot.core.exchange.hyperliquid.HyperliquidFundingHistory
import io.valroot.core.exchange.hyperliquid.HyperliquidHistoricalValuation
import io.valroot.core.holdings.BalanceCoverage
import io.valroot.core.holdings.BalanceKey
import io.valroot.core.holdings.BalanceView
import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.market.PriceResult
import io.valroot.core.market.PriceStatus
import io.valroot.core.model.AccountId
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.PortfolioId
import io.valroot.core.ownership.TargetRole
import io.valroot.core.storage.sha256
import kotlin.math.pow

/** Portfolio values over time: history series, analytics, money-weighted return, insights and account overviews. */
class AnalyticsService internal constructor(
    private val context: AppContext,
) : AppService(context) {
    fun history(
        atMillis: Long,
        portfolio: PortfolioId? = null,
    ): List<AssetValuation> =
        db.readTransaction {
            val selected = app.assets.scopedAccounts(ownership.load(), portfolio)
            val knownAt = now()
            val history = historicalBalances(listOf(atMillis)) { it.account in selected }.single()
            val balance = displayBalance(history, knownAt).scoped { it.account in selected }
            app.assets.valuations(
                balance,
                app.assets.portfolioCurrency(portfolio),
                knownAt,
            )
        }

    /**
     * Whether a sample at [at] is the present one, judged by the current-price rule (a quote at most two hours old) like
     * the snapshot. Earlier samples, even minutes ago, use the historical rule (a quote at most a day old): a past point
     * carries an asset's last saved price forward instead of dropping the asset when prices were saved hours apart.
     */
    private fun isCurrent(
        at: Long,
        knownAt: Long,
    ) = at >= knownAt - CURRENT_SAMPLE_SLACK_MILLIS

    /** Present balances use the saved chain observations; earlier samples use confirmed activity. */
    private fun displayBalance(
        view: BalanceView,
        knownAt: Long,
    ): BalanceView = if (isCurrent(view.atMillis, knownAt)) context.withReportedHoldings(view) else view

    /** A hidden asset cannot account for a change in the displayed portfolio value. */
    private fun visibleDifferences(view: BalanceView): Set<BalanceKey> {
        val differences = view.reportedBalanceDifferences
        val hidden = app.assets.hiddenAmong(differences.map { it.asset }.toSet())
        return differences.filterNot { it.asset in hidden }.toSet()
    }

    /** Evaluation instant shared by financial projections and their presentation. */
    fun evaluationTimeMillis(): Long = now()

    /** Saved per-unit observations; missing points stay missing and carry no holdings or returns. */
    fun priceSeries(
        asset: AssetId,
        quote: AssetId,
        times: List<Long>,
    ): List<MarketPricePoint> {
        val knownAt = now()
        val results = market.lookupSeries(asset, quote, times, knownAt, { at -> app.prices.policy(current = isCurrent(at, knownAt)) })
        return times.zip(results) { at, result -> MarketPricePoint(at, result.status, result.observation) }
    }

    fun historySeries(
        times: List<Long>,
        portfolio: PortfolioId? = null,
    ): List<HistoryPoint> = consistentRead { historySeries(times, portfolio, displayReported = true) { true } }

    private fun historySeries(
        times: List<Long>,
        portfolio: PortfolioId?,
        displayReported: Boolean,
        included: (BalanceKey) -> Boolean,
    ): List<HistoryPoint> {
        val selected = app.assets.scopedAccounts(ownership.load(), portfolio)
        val quote = app.assets.portfolioCurrency(portfolio)
        val knownAt = now()
        val inScope: (BalanceKey) -> Boolean = { it.account in selected && included(it) }
        val perps =
            if (displayReported) {
                HyperliquidHistoricalValuation(context).samples(times, selected) { isCurrent(it, knownAt) }
            } else {
                emptyMap()
            }
        val balances =
            historicalBalances(times, if (displayReported) selected else emptySet(), inScope).map { ledgerBalance ->
                val balance = perps[ledgerBalance.atMillis]?.apply(ledgerBalance) ?: ledgerBalance
                val view = if (displayReported) displayBalance(balance, knownAt) else balance
                view.scoped(inScope) to balance
            }
        // Prices and metadata for every instant are read once per asset instead of once per asset and instant. Hidden
        // assets stay out of values, and assets without any saved price have none at any instant, so neither is looked up.
        val instants = balances.map { it.first.atMillis }
        val assets = balances.flatMap { (balance, _) -> balance.quantities.keys.map { it.asset } }.toSet()
        val hidden = app.assets.hiddenAmong(assets)
        val solanaGaps = if (assets.any { it.value.startsWith("solana:mainnet/") }) solanaCoverage.read() else emptyMap()
        val priced = market.basesWithPrices(assets - hidden - quote, quote)
        val prices =
            priced.associateWith { asset ->
                instants
                    .zip(
                        market.lookupSeries(asset, quote, instants, knownAt, { at ->
                            app.prices.policy(current = isCurrent(at, knownAt))
                        }),
                    ).toMap()
            }
        val metadata = market.metadataHistories(assets - hidden)
        return balances.map { (balance, recorded) ->
            val at = balance.atMillis

            fun valuations(view: BalanceView) =
                app.assets.valuations(
                    view,
                    quote,
                    knownAt,
                    app.prices.policy(current = isCurrent(at, knownAt)),
                    priceAt = { asset -> prices[asset]?.get(at) ?: PriceResult(PriceStatus.MISSING, null) },
                    metadataAt = { asset -> metadata[asset]?.firstOrNull { it.effectiveAtMillis <= at } },
                    solanaGaps = solanaGaps,
                    hiddenAssets = hidden,
                )
            val differences = visibleDifferences(balance)
            val differing = differences.map { it.asset }.toSet()
            HistoryPoint(
                at,
                valuations(balance),
                differences,
                if (differing.isEmpty()) {
                    emptyList()
                } else {
                    valuations(recorded.scoped { it.account in selected && included(it) && it.asset in differing })
                },
                historicalPerpPnlEstimated = perps[at]?.estimated == true,
                historicalPerpPnlIncomplete = perps[at]?.incomplete == true,
            )
        }
    }

    private fun historicalBalances(
        times: List<Long>,
        fundingScope: Set<AccountId> = emptySet(),
        included: (BalanceKey) -> Boolean,
    ): List<BalanceView> =
        context.boundedLedger.withActivities { pages, _, effective ->
            val funding =
                if (fundingScope.isNotEmpty()) {
                    HyperliquidFundingHistory(context).adjustments(times, fundingScope) { effective(it)?.activity }
                } else {
                    emptySequence()
                }
            holdings.historicalSeries(pages.flatten().map { it.activity }, times, BalanceCoverage.UNKNOWN, funding, included)
        }

    /** Earliest confirmed activity in the selected account scope, for historical chart bounds. */
    fun firstHistoryActivity(portfolio: PortfolioId? = null): Long? = consistentRead { firstHistoryActivityInRead(portfolio) }

    private fun firstHistoryActivityInRead(portfolio: PortfolioId?): Long? {
        val selected = app.assets.scopedAccounts(ownership.load(), portfolio)
        return context.boundedLedger.withActivities { pages, _, _ ->
            pages
                .flatten()
                .map { it.activity }
                .filter {
                    it.status == io.valroot.core.ledger.ActivityStatus.CONFIRMED &&
                        it.movements.any { movement -> movement.accountId in selected }
                }.minOfOrNull { it.occurredAtEpochMillis }
        }
    }

    fun report(
        atMillis: Long,
        portfolio: PortfolioId? = null,
    ): AnalyticsSnapshot = consistentRead { reportInRead(atMillis, portfolio) }

    private fun reportInRead(
        atMillis: Long,
        portfolio: PortfolioId?,
    ): AnalyticsSnapshot {
        app.assets.ensureDefaults()
        val catalog = ownership.load()
        val selected = app.assets.scopedAccounts(catalog, portfolio)
        val quote = app.assets.portfolioCurrency(portfolio)
        val knownAt = now()
        val entries = ledger().activities.map { it.activity }
        val history = holdings.historical(entries, atMillis, BalanceCoverage.UNKNOWN)
        val scoped = displayBalance(history, knownAt).scoped { it.account in selected }
        val accounts =
            catalog.accounts
                .filter { it.id in selected }
                .map { account ->
                    val view = scoped.scoped { it.account == account.id }
                    AccountAnalytics(account.id, account.label, app.assets.valuations(view, quote, knownAt))
                }.filter { it.valuations.isNotEmpty() }
        val rows =
            entries
                .filter { it.status == io.valroot.core.ledger.ActivityStatus.CONFIRMED && it.occurredAtEpochMillis <= atMillis }
                .flatMap { activity -> activity.movements.filter { it.accountId in selected }.map { activity to it } }
        val categories =
            rows
                .groupBy { it.first.kind to it.second.amount.assetId }
                .map { (key, group) ->
                    val incoming =
                        group.filter { it.second.amount.atomicUnits.sign > 0 }.fold(io.valroot.core.model.ExactInteger.ZERO) { sum, row ->
                            sum +
                                row.second.amount.atomicUnits
                        }
                    val outgoing =
                        group.filter { it.second.amount.atomicUnits.sign < 0 }.fold(io.valroot.core.model.ExactInteger.ZERO) { sum, row ->
                            sum -
                                row.second.amount.atomicUnits
                        }
                    CategoryAnalytics(key.first, key.second, incoming, outgoing, group.map { it.first.id }.distinct().size)
                }.sortedWith(compareBy({ it.kind.name }, { it.asset.value }))
        return AnalyticsSnapshot(
            atMillis,
            quote,
            app.assets.valuations(scoped, quote, knownAt),
            accounts,
            categories,
            BalanceCoverage.UNKNOWN,
            visibleDifferences(scoped),
        )
    }

    /** Confirmed activities in (start, end] with a movement in [accounts], oldest first. */
    private fun activitiesBetween(
        accounts: Set<AccountId>,
        startMillis: Long,
        endMillis: Long,
    ): List<Activity> =
        ledger()
            .activities
            .map { it.activity }
            .filter {
                it.status == io.valroot.core.ledger.ActivityStatus.CONFIRMED &&
                    it.occurredAtEpochMillis > startMillis &&
                    it.occurredAtEpochMillis <= endMillis &&
                    it.movements.any { movement -> movement.accountId in accounts }
            }.sortedBy { it.occurredAtEpochMillis }

    /** Both sides of each accepted transfer link whose two movements are in [activities] and in [accounts]. */
    private fun internalTransferSides(
        activities: List<Activity>,
        accounts: Set<AccountId>,
        measured: (io.valroot.core.ledger.Movement) -> Boolean,
    ): Set<Pair<io.valroot.core.model.ActivityId, io.valroot.core.model.EventId>> {
        val byId = activities.associateBy { it.id }

        fun movement(
            activity: io.valroot.core.model.ActivityId,
            event: io.valroot.core.model.EventId,
        ) = byId[activity]?.movements?.firstOrNull { it.id == event }
        return ledger()
            .transferLinks
            .filter { link ->
                val out = movement(link.outgoingActivity, link.outgoingEvent)
                val into = movement(link.incomingActivity, link.incomingEvent)
                out != null && into != null && out.accountId in accounts && into.accountId in accounts && measured(out) && measured(into)
            }.flatMap { listOf(it.outgoingActivity to it.outgoingEvent, it.incomingActivity to it.incomingEvent) }
            .toSet()
    }

    /** The value of [amount] in [quote] at [atMillis] from a fresh saved price, or null without one. */
    private fun valueAt(
        amount: AtomicAmount,
        quote: AssetId,
        atMillis: Long,
        knownAt: Long,
    ): ExactDecimal? {
        val decimals = market.metadataAt(amount.assetId, atMillis)?.decimals ?: return null
        // A currency held on an exchange is worth one of the same currency, as in holdings.
        if (amount.assetId == quote ||
            io.valroot.core.exchange.ExchangeAssets
                .currencyOf(amount.assetId) == quote
        ) {
            return amount.decimal(decimals)
        }
        val result = market.lookup(amount.assetId, quote, atMillis, knownAt, app.prices.policy(current = isCurrent(atMillis, knownAt)))
        return if (result.status == PriceStatus.FRESH) result.value(amount, decimals) else null
    }

    private fun reportedReturnGaps(
        accounts: Set<AccountId>,
        startMillis: Long,
        endMillis: Long,
        knownAt: Long,
    ): Set<BalanceKey> {
        val observed =
            REPORTED_BALANCE_PROVIDERS
                .flatMap { provider ->
                    holdings.latestReported(provider, startMillis).values + holdings.reportedBetween(provider, startMillis, endMillis)
                }.filter { it.account in accounts }
        if (observed.isEmpty()) return emptySet()
        // Also check the amount shown at the current end point, in case the latest observation is behind the ledger.
        val current =
            if (isCurrent(endMillis, knownAt)) {
                observed
                    .groupBy { BalanceKey(it.account, it.asset) }
                    .values
                    .map { group -> group.maxBy { it.atMillis }.copy(atMillis = endMillis) }
            } else {
                emptyList()
            }
        val differences = holdings.reportedDifferences(ledger().activities.map { it.activity }, observed + current)
        val hidden = app.assets.hiddenAmong(differences.map { it.asset }.toSet())
        return differences.filterNot { it.asset in hidden }.toSet()
    }

    /**
     * Money-weighted return of [portfolio] from [startMillis] to [endMillis]. See [MoneyWeightedReturn] for what counts as
     * a contribution. An asset without a fresh price at any point the return needs (its holding at the start or end, or
     * one of its contributions or withdrawals) is left out of every part, as coins without a price are left out of
     * totals; leaving out only the unpriced points would turn its value into a false gain or loss.
     */
    fun moneyWeightedReturn(
        portfolio: PortfolioId?,
        startMillis: Long,
        endMillis: Long,
    ): MoneyWeightedReturn = consistentRead { moneyWeightedReturnInRead(portfolio, startMillis, endMillis) }

    private fun moneyWeightedReturnInRead(
        portfolio: PortfolioId?,
        startMillis: Long,
        endMillis: Long,
    ): MoneyWeightedReturn {
        require(endMillis > startMillis)
        app.assets.ensureDefaults()
        val quote = app.assets.portfolioCurrency(portfolio)
        val selected = app.assets.scopedAccounts(ownership.load(), portfolio)
        val knownAt = now()
        val zero = ExactDecimal.parse("0")

        /** Each held asset's value at the point, null when it has no fresh price. */
        fun holdings(point: HistoryPoint): Map<AssetId, ExactDecimal?> =
            point.valuations
                .filter { it.amount.atomicUnits.sign != 0 }
                .groupBy { it.asset }
                .mapValues { (_, values) ->
                    if (values.any { it.value == null || it.priceStatus != PriceStatus.FRESH }) {
                        null
                    } else {
                        values.fold(zero) { sum, valuation -> sum + valuation.value!! }
                    }
                }
        val coverage = solanaCoverage.read()
        val reportedGaps = reportedReturnGaps(selected, startMillis, endMillis, knownAt)
        val incomplete = reportedGaps.map { it.asset }.toMutableSet()

        fun measured(key: BalanceKey): Boolean {
            val verified = key !in reportedGaps && coverage[key.account].orEmpty().none { it.excludes(key.asset, endMillis) }
            if (!verified) incomplete += key.asset
            return verified
        }

        fun measuredMovement(movement: io.valroot.core.ledger.Movement): Boolean =
            measured(BalanceKey(movement.accountId, movement.amount.assetId))
        val (startPoint, endPoint) =
            historySeries(
                listOf(startMillis, endMillis),
                portfolio,
                displayReported = false,
                included = ::measured,
            )
        val start = holdings(startPoint)
        val end = holdings(endPoint)

        // Transfer movements that leave or enter the scope are flows; transfers between scoped accounts cancel out,
        // within one activity or across the two sides of a transfer link inside the period. Trades are not flows,
        // including on-chain swaps, whose legs are recorded as transfers of a trade activity.
        data class Flow(
            val asset: AssetId,
            val at: Long,
            val value: ExactDecimal?,
            val incoming: Boolean,
        )
        val period = activitiesBetween(selected, startMillis, endMillis)
        val internal = internalTransferSides(period, selected, ::measuredMovement)

        fun tradeLeg(
            activity: io.valroot.core.ledger.Activity,
            movement: io.valroot.core.ledger.Movement,
        ) = movement.role == io.valroot.core.ledger.MovementRole.TRADE_LEG ||
            (activity.kind == io.valroot.core.ledger.ActivityKind.TRADE && movement.role == io.valroot.core.ledger.MovementRole.TRANSFER)

        /** Each asset's net amount among [movements], valued at the activity's time. */
        fun netFlows(
            activity: io.valroot.core.ledger.Activity,
            movements: List<io.valroot.core.ledger.Movement>,
        ) = movements.groupBy { it.amount.assetId }.mapNotNull { (asset, group) ->
            val net = group.fold(io.valroot.core.model.ExactInteger.ZERO) { sum, movement -> sum + movement.amount.atomicUnits }
            if (net.sign == 0) return@mapNotNull null
            val magnitude = AtomicAmount(asset, if (net.sign < 0) -net else net)
            Flow(asset, activity.occurredAtEpochMillis, valueAt(magnitude, quote, activity.occurredAtEpochMillis, knownAt), net.sign > 0)
        }
        val flows =
            period.flatMap { activity ->
                netFlows(
                    activity,
                    activity.movements.filter {
                        it.accountId in selected &&
                            measuredMovement(it) &&
                            it.role == io.valroot.core.ledger.MovementRole.TRANSFER &&
                            !tradeLeg(activity, it) &&
                            (activity.id to it.id) !in internal
                    },
                )
            }
        val trades =
            period.mapNotNull { activity ->
                activity.movements
                    .filter { it.accountId in selected && tradeLeg(activity, it) }
                    .takeIf { it.isNotEmpty() }
                    ?.let { activity to it }
            }
        // Hidden assets (unknown tokens, NFTs) are out of the start and end values, so they are left out of the flows
        // too: receiving one is not a contribution and holding it is not a loss. They are not counted as unpriced.
        val hidden =
            app.assets.hiddenAmong(
                (flows.map { it.asset } + trades.flatMap { (_, legs) -> legs.map { it.amount.assetId } }).toSet(),
            )
        val leftOut =
            (
                hidden + start.filterValues { it == null }.keys + end.filterValues { it == null }.keys +
                    flows.filter { it.value == null }.map { it.asset }
            ).toMutableSet()
        // A trade between a measured coin and a left-out one moves value across the boundary of what is measured: the
        // measured side counts as leaving (bought the left-out coin) or entering (sold it). A measured side without a
        // price then is left out too, which can reach further trades, so this repeats until nothing changes.
        var boundary: List<Flow>
        while (true) {
            boundary =
                trades.flatMap { (activity, legs) ->
                    val included = legs.filter { it.amount.assetId !in leftOut && measuredMovement(it) }
                    if (included.isEmpty() || included.size == legs.size) {
                        emptyList()
                    } else {
                        netFlows(activity, included)
                    }
                }
            val unpriced = boundary.filter { it.value == null }.map { it.asset }
            if (unpriced.isEmpty()) break
            leftOut += unpriced
        }
        val counted = flows.filter { it.asset !in leftOut } + boundary
        val startValue = start.filterKeys { it !in leftOut }.values.fold(zero) { sum, value -> sum + value!! }
        val endValue = end.filterKeys { it !in leftOut }.values.fold(zero) { sum, value -> sum + value!! }
        val contributions = counted.filter { it.incoming }.fold(zero) { sum, flow -> sum + flow.value!! }
        val withdrawals = counted.filter { !it.incoming }.fold(zero) { sum, flow -> sum + flow.value!! }
        // Measurable when at least one asset has every price it needs, or when there is nothing at all (no investment).
        val assets =
            start.keys + end.keys + flows.map { it.asset } +
                trades.flatMap { (_, legs) -> legs.filter(::measuredMovement).map { it.amount.assetId } } - hidden
        val priced = assets.isEmpty() || assets.any { it !in leftOut }
        val measuredValues = priced && (assets.isNotEmpty() || incomplete.isEmpty())
        val gain = if (measuredValues) endValue - startValue - contributions + withdrawals else null
        val year = 365.25 * 86_400_000.0
        val span = (endMillis - startMillis) / year
        val annualized = span >= 365.0 / 365.25
        // A short range without transfers has a directly measurable change, including a complete loss.
        val directPeriodRate =
            if (!annualized && counted.isEmpty() && startValue > zero && endValue >= zero) {
                gain?.let { (it.toString().toDouble() / startValue.toString().toDouble()).takeIf(Double::isFinite) }
            } else {
                null
            }
        val unit = if (annualized) year else (endMillis - startMillis).toDouble()
        val (rate, status) =
            if (!priced) {
                null to ReturnStatus.MISSING_PRICES
            } else if (directPeriodRate != null) {
                null to ReturnStatus.OK
            } else {
                // Investor view: money put in is negative, money taken out and the final value are positive. Flows at
                // the same instant are summed exactly first, so money in and out at once cancels.
                val net = linkedMapOf<Long, ExactDecimal>()
                net[startMillis] = zero - startValue
                counted.forEach { flow ->
                    net[flow.at] = (net[flow.at] ?: zero) + (if (flow.incoming) zero - flow.value!! else flow.value!!)
                }
                net[endMillis] = (net[endMillis] ?: zero) + endValue
                InternalRate.solve(
                    net
                        .map { (at, amount) ->
                            DatedFlow((at - startMillis) / unit, amount.toString().toDouble())
                        }.filter { it.amount != 0.0 },
                )
            }
        return MoneyWeightedReturn(
            startMillis,
            endMillis,
            quote,
            startValue.takeIf { measuredValues },
            endValue.takeIf { measuredValues },
            contributions.takeIf { measuredValues },
            withdrawals.takeIf { measuredValues },
            gain,
            directPeriodRate ?: if (annualized) rate?.let { (1 + it).pow(span) - 1 } else rate,
            rate?.takeIf { annualized },
            status,
            (leftOut - hidden).size,
            counted.size,
            incomplete.size,
        )
    }

    /** Trades, fees and account use of [portfolio] from [startMillis] to [endMillis], from confirmed activities. */
    fun insights(
        portfolio: PortfolioId?,
        startMillis: Long,
        endMillis: Long,
    ): ActivityInsights = consistentRead { insightsInRead(portfolio, startMillis, endMillis) }

    private fun insightsInRead(
        portfolio: PortfolioId?,
        startMillis: Long,
        endMillis: Long,
    ): ActivityInsights {
        app.assets.ensureDefaults()
        val catalog = ownership.load()
        val selected = app.assets.scopedAccounts(catalog, portfolio)
        val quote = app.assets.portfolioCurrency(portfolio)
        val knownAt = now()
        val activities = activitiesBetween(selected, startMillis, endMillis)
        val trades = activities.filter { it.kind == io.valroot.core.ledger.ActivityKind.TRADE }
        val tradedAssets =
            trades
                .flatMap { trade ->
                    trade.movements.filter { it.accountId in selected && it.role == io.valroot.core.ledger.MovementRole.TRADE_LEG }
                }.map { it.amount.assetId }
                .toSet()
        // Each fee is counted once, in its own asset, and valued at the time it was paid.
        val fees =
            activities
                .flatMap { activity ->
                    activity.movements
                        .filter {
                            it.accountId in selected &&
                                it.role == io.valroot.core.ledger.MovementRole.FEE &&
                                it.amount.atomicUnits.sign < 0
                        }.map { activity.occurredAtEpochMillis to it }
                }.groupBy { it.second.amount.assetId }
                .map { (asset, paid) ->
                    var value: ExactDecimal? = ExactDecimal.parse("0")
                    var unpriced = 0
                    paid.forEach { (at, movement) ->
                        val amount = AtomicAmount(asset, -movement.amount.atomicUnits)
                        val worth = valueAt(amount, quote, at, knownAt)
                        if (worth == null) unpriced++ else value = value?.plus(worth)
                    }
                    FeeTotal(
                        asset,
                        paid.fold(io.valroot.core.model.ExactInteger.ZERO) { sum, (_, movement) -> sum - movement.amount.atomicUnits },
                        market.metadataAt(asset, knownAt)?.decimals,
                        value.takeIf { unpriced == 0 },
                        unpriced,
                    )
                }.sortedBy { it.asset.value }
        val accounts =
            catalog.accounts
                .filter { it.id in selected }
                .map { account ->
                    AccountUse(
                        account.id,
                        account.label,
                        activities.count { a ->
                            a.movements.any { it.accountId == account.id }
                        },
                    )
                }.filter { it.activities > 0 }
                .sortedByDescending { it.activities }
        return ActivityInsights(trades.size, tradedAssets.size, fees, accounts)
    }

    fun accountOverview(portfolio: PortfolioId? = null): List<AccountOverview> {
        val at = now()
        return context.consistentRead(at) { accountOverviewInRead(portfolio, at) }
    }

    private fun accountOverviewInRead(
        portfolio: PortfolioId?,
        knownAt: Long,
    ): List<AccountOverview> {
        app.assets.ensureDefaults()
        val catalog = ownership.load()
        val unarchived = catalog.copy(accounts = catalog.accounts.map { it.copy(tags = it.tags - "valroot:archived") })
        val membership = catalog.portfolios.associate { it.id to app.assets.scopedAccounts(unarchived, it.id) }
        val balance = displayBalance(historicalBalances(listOf(knownAt)) { true }.single(), knownAt)
        val projection = AccountHistoryProjection(db)
        val endpoints = app.bitcoin.providerEndpoints()
        val quote = app.assets.portfolioCurrency(portfolio)
        val accountHoldings = holdingsByAccount(balance, catalog.accounts.map { it.id }.toSet(), quote, knownAt)
        val evmSynced =
            app.evm
                .chainStates()
                .groupBy { it.address }
                .mapValues { (_, states) -> states.mapNotNull { it.lastSuccessMillis }.maxOrNull() }
        return catalog.accounts.map { account ->
            val targets = catalog.targets.filter { it.accountId == account.id && it.identity.networkId == BITCOIN_MAINNET }
            val active =
                targets
                    .filter { it.enabled && it.role == TargetRole.LEAF && it.identity.kind == "address" }
                    .map { bitcoinMainnetAddress(it.identity.canonicalKey) }
                    .toSet()
            val accepted = projection.latest(account.id)
            val discovered =
                targets.filter { it.enabled && it.role == TargetRole.WALLET }.all { wallet ->
                    targets.any { it.enabled && it.walletId == wallet.id }
                }
            AccountOverview(
                account,
                catalog.targets.filter { it.accountId == account.id && (it.identity.networkId != BITCOIN_MAINNET || it.walletId == null) },
                targets.count { it.walletId != null },
                catalog.portfolios.filter { account.id in membership.getValue(it.id) }.map { it.label },
                accountHoldings[account.id].orEmpty(),
                accepted,
                discovered &&
                    active.isNotEmpty() &&
                    accepted?.addresses == active &&
                    accepted.providerSourceId == "esplora:" + sha256(app.sources.endpoint()),
                accepted?.let { endpoints[it.providerSourceId] },
                lastSync(account.id, catalog.targets.filter { it.accountId == account.id && it.enabled }, accepted, evmSynced),
                attention(account.id, catalog.targets.filter { it.accountId == account.id && it.enabled }),
            )
        }
    }

    /** Partition once. At a single instant the same asset uses the same metadata and price in every account. */
    private fun holdingsByAccount(
        balance: BalanceView,
        accounts: Set<AccountId>,
        quote: AssetId,
        knownAt: Long,
    ): Map<AccountId, List<AssetValuation>> {
        val byAccount = mutableMapOf<AccountId, MutableMap<BalanceKey, ExactInteger>>()
        val assets = mutableSetOf<AssetId>()
        balance.quantities.forEach { (key, units) ->
            if (key.account in accounts) {
                byAccount.getOrPut(key.account) { mutableMapOf() }[key] = units
                assets += key.asset
            }
        }
        val hidden = app.assets.hiddenAmong(assets)
        val visible = assets - hidden
        val metadata =
            market.metadataHistories(visible).mapValues { (_, history) ->
                history.firstOrNull { it.effectiveAtMillis <= balance.atMillis }
            }
        val priced = market.basesWithPrices(visible, quote)
        val policy = app.prices.policy(current = isCurrent(balance.atMillis, knownAt))
        val prices = mutableMapOf<AssetId, PriceResult>()
        val gaps = if (assets.any { it.value.startsWith("solana:mainnet/") }) solanaCoverage.read() else emptyMap()
        return byAccount.mapValues { (_, quantities) ->
            app.assets.valuations(
                BalanceView(quantities, balance.coverage, balance.atMillis),
                quote,
                knownAt,
                policy,
                priceAt = { asset ->
                    prices.getOrPut(asset) {
                        if (asset in priced) {
                            market.lookup(asset, quote, balance.atMillis, knownAt, policy)
                        } else {
                            PriceResult(PriceStatus.MISSING, null)
                        }
                    }
                },
                metadataAt = metadata::get,
                solanaGaps = if (quantities.keys.any { it.asset.value.startsWith("solana:mainnet/") }) gaps else emptyMap(),
                hiddenAssets = hidden,
            )
        }
    }

    /**
     * What keeps an account's sync from running, for the account's own row: an exchange account without its API key (one
     * known only from export files needs none), an exchange's last sync error, or EVM history without an Alchemy key.
     */
    private fun attention(
        account: AccountId,
        targets: List<io.valroot.core.ownership.TrackingTarget>,
    ): String? {
        val exchange =
            io.valroot.core.exchange.ExchangeKind.entries
                .firstOrNull { kind -> targets.any { it.identity.networkId == kind.network } }
        if (exchange != null) {
            val fileOnly =
                app.exchanges.streams(account).isEmpty() &&
                    app.exchanges.rowKeys(account, io.valroot.core.exchange.ImportedEvents.STREAM).isNotEmpty()
            if (!fileOnly && !app.exchanges.hasKey(exchange, account)) return "Needs its ${exchange.label} API key again."
            app.exchanges
                .status(account)
                .error
                ?.let { return it }
        }
        if (targets.any { it.identity.networkId.value == "eip155" } && app.evm.consent() && app.evm.alchemyApiKey() == null) {
            return "Needs an Alchemy API key (Settings › Provider access) to read its history."
        }
        return null
    }

    @OptIn(kotlin.time.ExperimentalTime::class)
    private fun lastSync(
        account: AccountId,
        targets: List<io.valroot.core.ownership.TrackingTarget>,
        accepted: AccountHistoryAcceptance?,
        evmSynced: Map<String, Long?>,
    ): Long? {
        val bitcoin =
            accepted?.observedAt?.let {
                runCatching {
                    kotlin.time.Instant
                        .parse(it)
                        .toEpochMilliseconds()
                }.getOrNull()
            }
        val chains =
            targets
                .filter { it.identity.kind == "address" }
                .mapNotNull { target ->
                    when (target.identity.networkId) {
                        io.valroot.core.evm.EVM_FAMILY -> evmSynced[target.identity.canonicalKey]
                        io.valroot.core.solana.SolanaIds.NETWORK_ID -> app.solana.state(target.identity.canonicalKey).lastSuccessMillis
                        else -> null
                    }
                }
        val exchange = exchangeSync.status(account).takeIf { it.error == null }?.checkedAtMillis
        // A check that found nothing new saves no snapshot, so the account's last completed check counts as well.
        val checked = app.bitcoin.lastCheckedMillis(account)
        return (listOfNotNull(bitcoin, checked, exchange) + chains).maxOrNull()
    }

    internal companion object {
        /** A chart takes "now" just before it queries, so its last sample counts as the present one within this slack. */
        const val CURRENT_SAMPLE_SLACK_MILLIS = 60_000L
    }
}
