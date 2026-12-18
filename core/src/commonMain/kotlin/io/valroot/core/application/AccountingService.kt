package io.valroot.core.application

import io.valroot.core.accounting.AccountingAction
import io.valroot.core.accounting.AccountingReport
import io.valroot.core.accounting.DisposalReport
import io.valroot.core.accounting.FifoAccounting
import io.valroot.core.accounting.HistoricalQuoteRates
import io.valroot.core.accounting.LedgerAccounting
import io.valroot.core.accounting.QuoteValue
import io.valroot.core.accounting.Treatment
import io.valroot.core.exchange.hyperliquid.HyperliquidDecoder
import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.PortfolioId
import io.valroot.core.model.Rational
import io.valroot.core.reconcile.EffectiveActivity
import io.valroot.core.reconcile.Reconciliation
import io.valroot.core.reconcile.ReconciliationCandidate
import io.valroot.core.reconcile.TransferLink
import io.valroot.core.reconcile.TransferLinkConflict
import kotlin.time.Instant

/** Cost basis and gains: accounting treatments, the accounting report, transfer links and reconciliation. */
class AccountingService internal constructor(
    private val context: AppContext,
) : AppService(context) {
    fun saveTreatments(
        activityId: ActivityId,
        values: List<Treatment>,
    ) {
        val activity =
            ledger().activities.firstOrNull { it.activity.id == activityId }?.activity
                ?: throw IllegalArgumentException("Unknown activity")
        LedgerAccounting.actions(activity, values)
        treatments.save(activityId, values)
    }

    /** Resolve an effective activity only when it intersects the current portfolio scope. */
    fun effectiveActivity(
        activityId: ActivityId,
        portfolio: PortfolioId? = null,
    ): EffectiveActivity? = effectiveActivities(setOf(activityId), portfolio)[activityId]

    /** Resolve selected IDs in one scoped read, independent of activity pagination. */
    fun effectiveActivities(
        activityIds: Set<ActivityId>,
        portfolio: PortfolioId? = null,
    ): Map<ActivityId, EffectiveActivity> {
        if (activityIds.isEmpty()) return emptyMap()
        return db.readTransaction {
            val selected = app.assets.scopedAccounts(ownership.load(), portfolio)
            context.boundedLedger.withActivities { _, _, resolve ->
                activityIds
                    .mapNotNull { id ->
                        resolve(id)
                            ?.takeIf { entry -> entry.activity.movements.any { it.accountId in selected } }
                            ?.let { id to it }
                    }.toMap()
            }
        }
    }

    /** Resolves the acquisitions referenced by visible disposal rows from a scoped report. */
    fun consumedAcquisitions(
        disposals: List<DisposalReport>,
        portfolio: PortfolioId? = null,
    ): Map<ActivityId, EffectiveActivity> {
        if (disposals.isEmpty()) return emptyMap()
        return db.readTransaction {
            val catalog = ownership.load()
            val selected = app.assets.scopedAccounts(catalog, portfolio)
            val owners = catalog.accounts.associate { it.id to it.ownerId }
            val origins =
                disposals
                    .filter { it.account in selected }
                    .flatMap { disposal ->
                        val owner = owners[disposal.account] ?: return@flatMap emptyList()
                        disposal.consumed.mapNotNull { part ->
                            part.acquisitionActivityId?.let { it to (owner to (part.acquisitionAsset ?: disposal.asset)) }
                        }
                    }.groupBy({ it.first }, { it.second })
            context.boundedLedger.withActivities { _, _, resolve ->
                origins
                    .mapNotNull { (id, ownerAssets) ->
                        resolve(id)
                            ?.takeIf { entry ->
                                entry.activity.movements.any { movement ->
                                    movement.amount.atomicUnits.sign > 0 &&
                                        owners[movement.accountId]?.let { (it to movement.amount.assetId) in ownerAssets } == true
                                }
                            }?.let { id to it }
                    }.toMap()
            }
        }
    }

    /** Reward acquisitions become known zero-cost lots in the report currency; other treatments are unchanged. */
    private fun withZeroBasisRewards(
        activity: Activity,
        saved: List<io.valroot.core.accounting.Treatment>,
        quote: AssetId,
    ): List<io.valroot.core.accounting.Treatment> {
        val rewards =
            activity.movements
                .filter { it.role == io.valroot.core.ledger.MovementRole.REWARD }
                .map { it.id }
                .toSet()
        return saved.map { treatment ->
            if (treatment is io.valroot.core.accounting.Treatment.Acquire && treatment.movement in rewards) {
                treatment.copy(cost = QuoteValue(quote, Rational.ZERO), opening = false)
            } else {
                treatment
            }
        }
    }

    fun report(portfolio: PortfolioId? = null): AccountingView = prepareReport(portfolio).invoke {}

    /** Captures one consistent ledger and price snapshot. The returned calculation does not access the database. */
    fun prepareReport(portfolio: PortfolioId? = null): (() -> Unit) -> AccountingView = consistentRead { prepareReportInRead(portfolio) }

    internal fun prepareHistoricalReport(
        atMillis: Long,
        portfolio: PortfolioId?,
        knownAt: Long,
    ): (() -> Unit) -> AccountingView {
        app.assets.ensureDefaults()
        return db.readTransaction { prepareReportInRead(portfolio, atMillis, knownAt) }
    }

    private fun prepareReportInRead(
        portfolio: PortfolioId?,
        historicalAt: Long? = null,
        knownAt: Long = now(),
    ): (() -> Unit) -> AccountingView {
        app.assets.ensureDefaults()
        val catalog = ownership.load()
        val selected = app.assets.scopedAccounts(catalog, portfolio)
        val missing = mutableListOf<ActivityId>()
        val invalid = mutableListOf<ActivityId>()
        val orderingUncertain = mutableListOf<ActivityId>()
        val currencyMismatch = mutableListOf<ActivityId>()
        val quote = app.assets.portfolioCurrency(portfolio)
        val general = app.settings.general()
        val zeroBasisRewards = general.zeroBasisRewards
        val estimated = mutableListOf<ActivityId>()
        val owners = catalog.accounts.associate { it.id to it.ownerId }
        val automatic = mutableListOf<ActivityId>()
        val classifications = mutableMapOf<ActivityId, List<Treatment>>()
        // Prices saved up to now count, including historical prices downloaded after the activity.
        val priceAt = historicalAt ?: knownAt
        val selectedOwners =
            catalog.accounts
                .filter { it.id in selected }
                .map { it.ownerId }
                .toSet()
        val replayAccounts =
            catalog.accounts
                .filter { it.ownerId in selectedOwners }
                .map { it.id }
                .toSet()
        val confirmedLedger =
            ledger().activities.filter {
                it.activity.status == io.valroot.core.ledger.ActivityStatus.CONFIRMED &&
                    it.activity.occurredAtEpochMillis <= priceAt &&
                    it.activity.movements.any { movement -> movement.accountId in replayAccounts }
            }
        val savedTreatments = treatments.loadAll(confirmedLedger.map { it.activity.id }.toSet())
        val treatmentRates by lazy {
            val resolver = HistoricalQuoteRates(market, knownAt, app.prices.policy(current = false))
            confirmedLedger
                .flatMap { entry ->
                    savedTreatments[entry.activity.id]
                        ?.getOrNull()
                        .orEmpty()
                        .mapNotNull { treatment ->
                            when (treatment) {
                                is Treatment.Acquire -> treatment.cost
                                is Treatment.Dispose -> treatment.proceeds
                                is Treatment.InternalTransfer -> null
                            }?.takeIf { value -> value.asset != quote && value.amount > Rational.ZERO }
                                ?.let { value -> value.asset to entry.activity.occurredAtEpochMillis }
                        }
                }.groupBy({ it.first }, { it.second })
                .mapValues { (asset, times) -> resolver.resolve(asset, quote, times) }
        }

        fun inReportCurrency(
            action: AccountingAction,
            value: QuoteValue?,
        ): QuoteValue? {
            if (value == null) return null
            require(value.amount >= Rational.ZERO) { "Accounting values cannot be negative" }
            if (value.asset == quote) return value
            if (value.amount == Rational.ZERO) return QuoteValue(quote, Rational.ZERO)
            val rate = treatmentRates[value.asset]?.get(action.at)
            if (rate == null) {
                currencyMismatch.add(action.activityId)
                return null
            }
            return QuoteValue(quote, value.amount * rate)
        }

        // Unclassified activities take their movements' market values at the time; each asset's instants resolve at once.
        // Keep every movement of a replayed activity so classification can value cross-owner legs.
        // Metadata and saved-price availability are read in batches for this replay scope.
        val ledgerAssets =
            confirmedLedger.flatMap { entry -> entry.activity.movements.map { it.amount.assetId } }.toSet()
        val metadata by lazy { market.metadataHistories(ledgerAssets) }
        val priced by lazy { market.basesWithPrices(ledgerAssets, quote) }
        val historicalPrices by lazy {
            confirmedLedger
                .map { it.activity }
                .filter { it.id !in savedTreatments }
                .flatMap { activity -> activity.movements.map { it.amount.assetId to activity.occurredAtEpochMillis } }
                .groupBy({ it.first }, { it.second })
                .mapValues { (asset, times) ->
                    app.assets.unitPrices(asset, quote, times, false, knownAt, metadata[asset].orEmpty(), asset in priced)
                }
        }

        // Saved treatments, or the defaults for an unclassified activity (wallet or exchange).
        fun classified(activity: Activity): List<Treatment> =
            classifications.getOrPut(activity.id) {
                savedTreatments[activity.id]?.getOrThrow().orEmpty().ifEmpty {
                    automatic.add(activity.id)
                    // Arrivals and departures without a recorded amount take their market value at the time.
                    if (activity.movements.any { it.role !in RECORDED_VALUE_ROLES }) estimated.add(activity.id)
                    DefaultTreatments.forActivity(
                        activity,
                        quote,
                        {
                            it == quote ||
                                io.valroot.core.exchange.ExchangeAssets
                                    .currencyOf(it) != null
                        },
                        { first, second -> owners[first] != null && owners[first] == owners[second] },
                    ) { movement ->
                        val asset = movement.amount.assetId
                        val at = activity.occurredAtEpochMillis
                        val resolved = historicalPrices[asset]
                        val unit =
                            if (resolved != null && at in resolved) {
                                resolved[at]
                            } else {
                                app.assets.unitPrice(asset, quote, at, current = false, knownAtMillis = knownAt)
                            }
                        unit?.let {
                            QuoteValue(
                                quote,
                                it.amount * Rational.units(movement.amount.atomicUnits.let { if (it.sign < 0) -it else it }),
                            )
                        }
                    }
                }
            }
        // Replay each owner's full inventory before selecting accounts, preserving transferred lot age and basis.
        val replay =
            selectedOwners.map { owner ->
                val ownerAccounts =
                    catalog.accounts
                        .filter { it.ownerId == owner }
                        .map { it.id }
                        .toSet()

                fun ownerAssets(activity: Activity) = activity.movements.filter { it.accountId in ownerAccounts }.map { it.amount.assetId }

                val actions = mutableListOf<io.valroot.core.accounting.AccountingAction>()
                val confirmed = confirmedLedger.filter { entry -> entry.activity.movements.any { it.accountId in ownerAccounts } }
                val selectedAssets =
                    confirmed
                        .flatMap { entry ->
                            entry.activity.movements
                                .filter { it.accountId in selected && it.accountId in ownerAccounts }
                                .map { it.amount.assetId }
                        }.toSet()

                val incompleteAssets = mutableSetOf<AssetId>()
                // An accepted transfer link between two of this owner's accounts moves lots instead of disposing and
                // re-acquiring them, when the outgoing side is a disposal and the incoming side an acquisition.
                val byId = confirmed.associateBy { it.activity.id }

                // An activity whose saved treatments cannot be read joins no link; the loop below marks it for review.
                fun readable(activity: Activity): List<Treatment> =
                    try {
                        classified(activity)
                    } catch (_: IllegalArgumentException) {
                        emptyList()
                    }
                val linked =
                    ledger().transferLinks.filter { link ->
                        val out = byId[link.outgoingActivity]?.activity?.movements?.firstOrNull { it.id == link.outgoingEvent }
                        val into = byId[link.incomingActivity]?.activity?.movements?.firstOrNull { it.id == link.incomingEvent }
                        out != null &&
                            into != null &&
                            out.accountId in ownerAccounts &&
                            into.accountId in ownerAccounts &&
                            out.accountId != into.accountId &&
                            readable(byId.getValue(link.outgoingActivity).activity).any {
                                it is Treatment.Dispose && it.movement == link.outgoingEvent
                            } &&
                            readable(byId.getValue(link.incomingActivity).activity).any {
                                it is Treatment.Acquire && it.movement == link.incomingEvent
                            }
                    }
                val linkedOut = linked.associateBy { it.outgoingActivity to it.outgoingEvent }
                val linkedIn = linked.map { it.incomingActivity to it.incomingEvent }.toSet()
                val continuity = mutableMapOf<AssetId, MutableSet<AssetId>>()
                for (link in linked) {
                    val from =
                        byId
                            .getValue(link.outgoingActivity)
                            .activity.movements
                            .first { it.id == link.outgoingEvent }
                            .amount.assetId
                    val to =
                        byId
                            .getValue(link.incomingActivity)
                            .activity.movements
                            .first { it.id == link.incomingEvent }
                            .amount.assetId
                    if (from != to) {
                        continuity.getOrPut(from) { mutableSetOf() }.add(to)
                        continuity.getOrPut(to) { mutableSetOf() }.add(from)
                    }
                }
                val relevantAssets = connectedAssets(continuity, selectedAssets)

                // Both representations participate in one inventory when lots move between them.
                fun affectsSelection(activity: Activity) = ownerAssets(activity).any { it in relevantAssets }

                confirmed.forEach { entry ->
                    val activity = entry.activity
                    try {
                        val saved =
                            classified(activity)
                                .let { if (zeroBasisRewards) withZeroBasisRewards(activity, it, quote) else it }
                        if (saved.isEmpty()) {
                            if (affectsSelection(activity)) missing.add(activity.id)
                            incompleteAssets.addAll(ownerAssets(activity))
                        } else {
                            val computed =
                                LedgerAccounting
                                    .actions(activity, saved)
                                    .flatMapIndexed { index, action ->
                                        val treatment = saved[index]
                                        val link = (treatment as? Treatment.Dispose)?.let { linkedOut[activity.id to it.movement] }
                                        when {
                                            link != null -> {
                                                val out = activity.movements.first { it.id == link.outgoingEvent }
                                                val receipt = byId.getValue(link.incomingActivity).activity
                                                val into = receipt.movements.first { it.id == link.incomingEvent }
                                                // The lots move at the earlier side, so a receipt recorded before its
                                                // withdrawal (an exchange's completion time is after the block) holds
                                                // them before anything spends them in the receiving account.
                                                val receiptFirst = receipt.occurredAtEpochMillis < activity.occurredAtEpochMillis
                                                listOf(
                                                    io.valroot.core.accounting.AccountingAction.Transfer(
                                                        activity.id,
                                                        minOf(activity.occurredAtEpochMillis, receipt.occurredAtEpochMillis),
                                                        if (receiptFirst) receipt.orderingKey + ":transfer" else action.order,
                                                        out.accountId,
                                                        into.accountId,
                                                        into.amount.assetId,
                                                        into.amount.atomicUnits,
                                                        out.amount.assetId,
                                                        -out.amount.atomicUnits,
                                                    ),
                                                )
                                            }
                                            treatment is Treatment.Acquire && (activity.id to treatment.movement) in linkedIn -> emptyList()
                                            else -> listOf(action)
                                        }
                                    }.filter { action ->
                                        when (action) {
                                            is io.valroot.core.accounting.AccountingAction.Acquisition -> action.account in ownerAccounts
                                            is io.valroot.core.accounting.AccountingAction.Disposal -> action.account in ownerAccounts
                                            is io.valroot.core.accounting.AccountingAction.Transfer ->
                                                action.from in ownerAccounts || action.to in ownerAccounts
                                        }
                                    }
                            require(
                                computed.all { action ->
                                    when (action) {
                                        is io.valroot.core.accounting.AccountingAction.Transfer ->
                                            action.from in ownerAccounts && action.to in ownerAccounts && action.from != action.to
                                        else -> true
                                    }
                                },
                            ) { "Internal transfer requires distinct accounts with the same owner" }
                            // Revalue recorded foreign totals at their event dates; gaps never invalidate quantities.
                            actions.addAll(
                                computed.map { action ->
                                    when (action) {
                                        is AccountingAction.Acquisition ->
                                            action.copy(
                                                totalCost = inReportCurrency(action, action.totalCost),
                                            )
                                        is AccountingAction.Disposal -> action.copy(proceeds = inReportCurrency(action, action.proceeds))
                                        is AccountingAction.Transfer -> action
                                    }
                                },
                            )
                        }
                    } catch (_: IllegalArgumentException) {
                        if (affectsSelection(activity)) invalid.add(activity.id)
                        incompleteAssets.addAll(ownerAssets(activity))
                    }
                }
                val bitcoin = confirmed.filter { !it.original.manual && it.original.decoderVersion?.startsWith("bitcoin-") == true }
                val bitcoinAssets = bitcoin.flatMap { ownerAssets(it.activity) }.toSet()
                val mixed =
                    confirmed.filter { entry ->
                        entry !in bitcoin &&
                            entry.activity.movements.any { it.accountId in ownerAccounts && it.amount.assetId in bitcoinAssets }
                    }
                val unverified = bitcoin.filter { !it.original.orderingKey.startsWith("bitcoin-chain:") }
                val uncertain = (unverified + if (mixed.isNotEmpty()) bitcoin + mixed else emptyList()).distinct()
                val provisionalFills = confirmed.filter { HyperliquidDecoder.hasUncertainOrder(it.original) }
                val ownerOrderingUncertain =
                    (uncertain + provisionalFills)
                        .distinct()
                        .filter { entry ->
                            affectsSelection(entry.activity)
                        }.map { it.activity.id }
                // Chain positions establish relative order only among Bitcoin activities; every other action keeps
                // its time order. Mixed sources use the timestamp fallback and remain uncertain until cross-source
                // order is explicit.
                val replayOrder =
                    if (bitcoin.isNotEmpty() && unverified.isEmpty() && mixed.isEmpty()) {
                        FifoAccounting.chainOrder(actions, bitcoin.associate { it.activity.id to it.original.orderingKey })
                    } else {
                        FifoAccounting.timeOrder
                    }
                val unitPrices =
                    confirmed
                        .flatMap { entry -> ownerAssets(entry.activity) }
                        .toSet()
                        .associateWith { asset ->
                            app.assets.unitPrices(
                                asset,
                                quote,
                                listOf(priceAt),
                                historicalAt == null,
                                knownAt,
                                metadata[asset].orEmpty(),
                                asset in priced,
                            )[priceAt]
                        }
                val unavailable = connectedAssets(continuity, incompleteAssets)
                val usableActions =
                    actions.filter { action ->
                        val asset =
                            when (action) {
                                is AccountingAction.Acquisition -> action.asset
                                is AccountingAction.Disposal -> action.asset
                                is AccountingAction.Transfer -> action.asset
                            }
                        asset !in unavailable
                    }
                // Provisional order still produces figures; orderingUncertain records the affected activities.
                orderingUncertain.addAll(ownerOrderingUncertain)
                val calculate: (() -> Unit) -> AccountingReport = { checkCancelled ->
                    FifoAccounting.calculate(
                        usableActions,
                        owners,
                        quote,
                        unitPrices = unitPrices,
                        replayOrder = replayOrder,
                        method = general.costBasisMethod,
                        checkCancelled = checkCancelled,
                    )
                }
                calculate
            }
        return { checkCancelled ->
            val reports = replay.map { calculate -> calculate(checkCancelled) }
            AccountingView(
                AccountingReport(
                    quote,
                    reports.flatMap { it.lots }.filter { it.account in selected },
                    reports.flatMap { it.disposals }.filter { it.account in selected },
                    reports.flatMap { it.valuations }.filter { it.lot.account in selected },
                    general.costBasisMethod,
                ),
                missing.distinct(),
                invalid.distinct(),
                orderingUncertain.distinct(),
                currencyMismatch.distinct(),
                estimated.distinct(),
                automatic.distinct(),
            )
        }
    }

    fun transferLinks(): List<TransferLink> = ledger().transferLinks

    fun transferLinkConflicts(): List<TransferLinkConflict> = ledger().transferLinkConflicts

    /**
     * A short description for review lists: the activity's UTC date and each movement as account, signed amount and
     * symbol, for example "2026-01-20 · Exchange −0.1 BTC". Null for an unknown activity.
     */
    fun activitySummary(id: ActivityId): String? {
        val activity = ledger().activities.firstOrNull { it.activity.id == id }?.activity ?: return null
        val labels = ownership.load().accounts.associate { it.id to it.label }
        val date =
            kotlin.time.Instant
                .fromEpochMilliseconds(activity.occurredAtEpochMillis)
                .toString()
                .take(10)
        val movements =
            activity.movements.joinToString(", ") { movement ->
                val metadata = market.metadataAt(movement.amount.assetId, activity.occurredAtEpochMillis)
                val units = movement.amount.atomicUnits
                val amount =
                    metadata?.let {
                        val text = ExactDecimal(units, it.decimals).toString()
                        if ('.' in text) text.trimEnd('0').trimEnd('.') else text
                    } ?: units.toString()
                val signed = if (units.sign < 0) "−" + amount.removePrefix("-") else "+$amount"
                "${labels[movement.accountId] ?: movement.accountId.value} $signed ${metadata?.symbol ?: movement.amount.assetId.value}"
            }
        return "$date · $movements"
    }

    fun reconciliationCandidates(windowMillis: Long): List<ReconciliationCandidate> {
        val exchange = exchangeSync.transfers()
        // Reviewed pairs, and pairs already linked automatically through a shared transaction, need no review.
        val reviewedPairs =
            overlays.decisions().map { it.first to it.second }.toSet() +
                ledger().transferLinks.flatMap {
                    listOf(it.outgoingActivity to it.incomingActivity, it.incomingActivity to it.outgoingActivity)
                }
        val pending =
            Reconciliation
                .suggest(ledger().activities.map { it.activity }, windowMillis, amountScale()) { activity ->
                    transactionOf(activity, exchange)
                }.filterNot { (it.first to it.second) in reviewedPairs }
        val counts = pending.flatMap { listOf(it.first, it.second) }.groupingBy { it }.eachCount()
        return pending.map {
            it.copy(ambiguous = it.matchedMovements > 1 || counts.getValue(it.first) > 1 || counts.getValue(it.second) > 1)
        }
    }

    fun treatments(activityId: ActivityId): List<Treatment> =
        try {
            treatments.load(activityId)
        } catch (_: IllegalArgumentException) {
            emptyList()
        }

    private companion object {
        /** An unusable leg must not leave active lots behind on the other side of an equivalent-asset move. */
        fun connectedAssets(
            neighbors: Map<AssetId, Set<AssetId>>,
            seeds: Set<AssetId>,
        ): Set<AssetId> {
            if (neighbors.isEmpty() || seeds.isEmpty()) return seeds
            val visited = seeds.toMutableSet()
            val pending = ArrayDeque(seeds)
            while (pending.isNotEmpty()) {
                neighbors[pending.removeFirst()].orEmpty().forEach { next ->
                    if (visited.add(next)) pending.addLast(next)
                }
            }
            return visited
        }

        /** Roles whose default value comes from the record itself (trade legs, fees, rewards), not an estimate. */
        val RECORDED_VALUE_ROLES =
            setOf(
                io.valroot.core.ledger.MovementRole.TRADE_LEG,
                io.valroot.core.ledger.MovementRole.FEE,
                io.valroot.core.ledger.MovementRole.REWARD,
            )
    }
}
