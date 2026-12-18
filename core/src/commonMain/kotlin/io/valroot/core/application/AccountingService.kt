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
import io.valroot.core.ledger.Movement
import io.valroot.core.model.AccountId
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
    private data class OwnedTransfer(
        val withdrawal: Activity,
        val receipt: Activity,
        val outgoing: Movement,
        val incoming: Movement,
    ) {
        fun crosses(cutoff: Long): Boolean = (withdrawal.occurredAtEpochMillis <= cutoff) != (receipt.occurredAtEpochMillis <= cutoff)

        fun accountingMove(
            action: AccountingAction,
            cutoff: Long,
            transit: AccountId,
        ): AccountingAction.Transfer {
            val sentAt = withdrawal.occurredAtEpochMillis
            val receivedAt = receipt.occurredAtEpochMillis
            val notReceived = receivedAt > cutoff
            val receivedFirst = receivedAt < sentAt
            return AccountingAction.Transfer(
                action.activityId,
                minOf(sentAt, receivedAt),
                if (receivedFirst && action.activityId != receipt.id) receipt.orderingKey + ":transfer" else action.order,
                outgoing.accountId,
                if (notReceived) transit else incoming.accountId,
                if (notReceived) outgoing.amount.assetId else incoming.amount.assetId,
                if (notReceived) -outgoing.amount.atomicUnits else incoming.amount.atomicUnits,
                outgoing.amount.assetId,
                -outgoing.amount.atomicUnits,
            )
        }
    }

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
        val transfersCrossingCutoff = mutableListOf<ActivityId>()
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
        val journal = ledger()
        val confirmedLedger =
            journal.activities.filter {
                it.activity.status == ActivityStatus.CONFIRMED &&
                    it.activity.occurredAtEpochMillis <= priceAt &&
                    it.activity.movements.any { movement -> movement.accountId in replayAccounts }
            }
        val confirmedIds = confirmedLedger.map { it.activity.id }.toSet()
        // Corrected historical reporting can use a currently confirmed link, not prices or economic events dated later.
        val peerIds =
            if (historicalAt != null) {
                journal.transferLinks
                    .mapNotNull { link ->
                        when {
                            link.outgoingActivity in confirmedIds && link.incomingActivity !in confirmedIds -> link.incomingActivity
                            link.incomingActivity in confirmedIds && link.outgoingActivity !in confirmedIds -> link.outgoingActivity
                            else -> null
                        }
                    }.toSet()
            } else {
                emptySet()
            }
        val peers =
            if (peerIds.isEmpty()) {
                emptyList()
            } else {
                journal.activities.filter {
                    it.activity.id in peerIds &&
                        it.activity.status == ActivityStatus.CONFIRMED &&
                        it.activity.occurredAtEpochMillis > priceAt &&
                        it.activity.occurredAtEpochMillis <= knownAt &&
                        it.activity.movements.any { movement -> movement.accountId in replayAccounts }
                }
            }
        val savedTreatments = treatments.loadAll(confirmedIds + peers.map { it.activity.id })
        var transitId = AccountId("valroot:accounting-transit")
        while (transitId in owners) transitId = AccountId(transitId.value + "-")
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
        val priced by lazy { app.prices.basesWithPrices(ledgerAssets, quote) }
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

        fun defaults(
            activity: Activity,
            worth: (Movement) -> QuoteValue?,
        ): List<Treatment> =
            DefaultTreatments.forActivity(
                activity,
                quote,
                {
                    it == quote ||
                        io.valroot.core.exchange.ExchangeAssets
                            .currencyOf(it) != null
                },
                { first, second -> owners[first] != null && owners[first] == owners[second] },
                worth,
            )

        // Saved treatments, or the defaults for an unclassified activity (wallet or exchange).
        fun classified(activity: Activity): List<Treatment> =
            classifications.getOrPut(activity.id) {
                savedTreatments[activity.id]?.getOrThrow().orEmpty().ifEmpty {
                    automatic.add(activity.id)
                    // Arrivals and departures without a recorded amount take their market value at the time.
                    if (activity.movements.any { it.role !in RECORDED_VALUE_ROLES }) estimated.add(activity.id)
                    defaults(activity) { movement ->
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
                val byId = (confirmed + peers).associateBy { it.activity.id }
                val ownedTransfers =
                    journal.transferLinks.mapNotNull { link ->
                        val withdrawal = byId[link.outgoingActivity]?.activity ?: return@mapNotNull null
                        val receipt = byId[link.incomingActivity]?.activity ?: return@mapNotNull null
                        if (withdrawal.id !in confirmedIds && receipt.id !in confirmedIds) return@mapNotNull null
                        val out = withdrawal.movements.firstOrNull { it.id == link.outgoingEvent } ?: return@mapNotNull null
                        val into = receipt.movements.firstOrNull { it.id == link.incomingEvent } ?: return@mapNotNull null
                        if (out.accountId in ownerAccounts && into.accountId in ownerAccounts && out.accountId != into.accountId) {
                            OwnedTransfer(withdrawal, receipt, out, into)
                        } else {
                            null
                        }
                    }

                // Match a later peer's treatment shape only. Do not price it or include it in historical diagnostics.
                val readableTreatments = mutableMapOf<ActivityId, List<Treatment>>()

                fun readable(activity: Activity): List<Treatment> =
                    readableTreatments.getOrPut(activity.id) {
                        try {
                            val values =
                                if (activity.id in confirmedIds) {
                                    classified(activity)
                                } else {
                                    savedTreatments[activity.id]?.getOrThrow().orEmpty().ifEmpty { defaults(activity) { null } }
                                }
                            LedgerAccounting.actions(activity, values)
                            values
                        } catch (_: IllegalArgumentException) {
                            emptyList()
                        }
                    }

                val linked =
                    ownedTransfers.filter { move ->
                        readable(move.withdrawal).any { it is Treatment.Dispose && it.movement == move.outgoing.id } &&
                            readable(move.receipt).any { it is Treatment.Acquire && it.movement == move.incoming.id }
                    }
                val linkedOut = linked.associateBy { it.withdrawal.id to it.outgoing.id }
                val linkedIn = linked.associateBy { it.receipt.id to it.incoming.id }
                val crossing = ownedTransfers.filter { it.crosses(priceAt) }
                val unresolvedCrossing = crossing.toSet() - linked.toSet()
                val continuity = mutableMapOf<AssetId, MutableSet<AssetId>>()
                for (move in linked + unresolvedCrossing) {
                    val from = move.outgoing.amount.assetId
                    val to = move.incoming.amount.assetId
                    if (from != to) {
                        continuity.getOrPut(from) { mutableSetOf() }.add(to)
                        continuity.getOrPut(to) { mutableSetOf() }.add(from)
                    }
                    if (move in unresolvedCrossing) {
                        // A contradictory or unreadable peer cannot convert the visible leg into a purchase or sale.
                        incompleteAssets.add(from)
                        incompleteAssets.add(to)
                    }
                }
                val relevantAssets = connectedAssets(continuity, selectedAssets)
                crossing
                    .filter { it.outgoing.accountId in selected || it.incoming.accountId in selected }
                    .mapTo(transfersCrossingCutoff) {
                        if (it.withdrawal.occurredAtEpochMillis <= priceAt) it.withdrawal.id else it.receipt.id
                    }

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
                                        when (treatment) {
                                            is Treatment.Dispose -> {
                                                val link = linkedOut[activity.id to treatment.movement]
                                                listOf(link?.accountingMove(action, priceAt, transitId) ?: action)
                                            }
                                            is Treatment.Acquire -> {
                                                val link = linkedIn[activity.id to treatment.movement]
                                                when {
                                                    link == null -> listOf(action)
                                                    link.withdrawal.occurredAtEpochMillis <= priceAt -> emptyList()
                                                    // The recipient received its own coins before the withdrawal posted.
                                                    else -> listOf(link.accountingMove(action, priceAt, transitId))
                                                }
                                            }
                                            is Treatment.InternalTransfer -> listOf(action)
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
                                            action.from in ownerAccounts &&
                                                (action.to in ownerAccounts || action.to == transitId) &&
                                                action.from != action.to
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
                val replayOwners =
                    if (crossing.any { it.receipt.occurredAtEpochMillis > priceAt }) owners + (transitId to owner) else owners
                val calculate: (() -> Unit) -> AccountingReport = { checkCancelled ->
                    FifoAccounting.calculate(
                        usableActions,
                        replayOwners,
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
                transfersCrossingCutoff.distinct(),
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
