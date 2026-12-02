package io.valroot.core.exchange

import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.ledger.Movement
import io.valroot.core.ledger.MovementRole
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.EventId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.SourceRecordId
import io.valroot.core.sortedByKeys

/**
 * Collects the activities of one exchange decode. Each activity's ID is `<exchange>:<uid>:<key>`; a record that moves
 * a coin without an asset is held back and its coin reported, and an amount finer than the asset's decimals fails
 * that record with a note. [totals] and [changes] keep what was recorded per coin, for balance adjustments.
 */
internal class ExchangeLedgerBuilder(
    private val kind: ExchangeKind,
    private val account: AccountId,
    private val uid: String,
    private val assets: Map<String, AssetId>,
    private val decimalsOf: (AssetId) -> Int,
    private val version: String,
) {
    val activities = mutableListOf<Activity>()
    val transfers = mutableMapOf<ActivityId, ExchangeTransfer>()
    val unresolved = mutableSetOf<String>()
    val failures = mutableListOf<String>()
    val totals = mutableMapOf<String, ExactDecimal>()

    /** What became of each imported record, by key (see [ImportedEvents]). */
    val imports = mutableMapOf<String, ImportOutcome>()
    val importedKinds = mutableMapOf<ActivityId, io.valroot.core.exchange.imports.MatchKind>()
    val earnCredits = mutableSetOf<ActivityId>()

    /** Every recorded change: coin, time, ordering key and amount. */
    val changes = mutableListOf<Change>()

    data class Change(
        val coin: String,
        val atMillis: Long,
        val order: String,
        val amount: ExactDecimal,
    )

    fun result() = ExchangeDecoded(activities.sortedBy { it.orderingKey }, transfers, unresolved, failures, imports)

    /** Applies exchange ordering evidence to activities and their running-balance changes together. */
    fun applySequences(sequences: Map<ActivityId, String>) {
        val orders = mutableMapOf<String, String>()
        activities.forEachIndexed { index, activity ->
            val sequence = sequences[activity.id] ?: return@forEachIndexed
            val prefix = orderingPrefix(activity.occurredAtEpochMillis)
            val order = "$prefix$sequence:${activity.orderingKey.removePrefix(prefix)}"
            orders[activity.orderingKey] = order
            activities[index] = activity.copy(orderingKey = order)
        }
        changes.forEachIndexed { index, change ->
            orders[change.order]?.let { changes[index] = change.copy(order = it) }
        }
    }

    /** The asset of an exchange [coin] symbol, or null while the coin has none. */
    fun assetOf(coin: String): AssetId? = assets[coin]

    /** [amount] of [coin] in its asset's atomic units, or null when the coin has no asset or the amount is finer. */
    fun atomicOf(
        coin: String,
        amount: ExactDecimal,
    ): io.valroot.core.model.ExactInteger? {
        val asset = assets[coin] ?: return null
        return runCatching { AtomicAmount.fromDecimal(asset, amount, decimalsOf(asset)).atomicUnits }.getOrNull()
    }

    /** Adds [source] to the activity [id] already built, as further evidence for the same event. */
    fun addSource(
        id: ActivityId,
        source: SourceRecordId,
    ) {
        val index = activities.indexOfFirst { it.id == id }
        if (index >= 0) activities[index] = activities[index].let { it.copy(sources = it.sources + source) }
    }

    /** Builds one activity from [block]'s movements; returns null when it moved nothing or could not be built. */
    fun build(
        key: String,
        atMillis: Long,
        sources: Set<SourceRecordId>,
        block: ExchangeMovements.() -> ActivityKind?,
    ): ActivityId? {
        val movements = ExchangeMovements()
        val chosen = movements.block()
        val missing = movements.items.map { it.first }.filter { it !in assets }
        if (missing.isNotEmpty()) {
            unresolved += missing
            return null
        }
        val id = ActivityId("${kind.id}:$uid:$key")
        val built =
            try {
                movements.items.filter { it.second.coefficient.sign != 0 }.mapIndexed { index, (coin, amount, role) ->
                    Movement(
                        EventId("${id.value}:$index"),
                        account,
                        assets.getValue(coin).let { AtomicAmount.fromDecimal(it, amount, decimalsOf(it)) },
                        role,
                    )
                }
            } catch (_: IllegalArgumentException) {
                failures += "An amount in ${kind.label} record $key is finer than its coin's decimals"
                return null
            }
        if (built.isEmpty()) return null
        val order = orderingPrefix(atMillis) + key
        movements.items.forEach { (coin, amount, _) ->
            totals[coin] = (totals[coin] ?: ZERO) + amount
            if (amount.coefficient.sign != 0) changes += Change(coin, atMillis, order, amount)
        }
        val legs = built.filter { it.role == MovementRole.TRADE_LEG }
        val activityKind =
            chosen ?: when {
                legs.any { it.amount.atomicUnits.sign < 0 } &&
                    legs.any { it.amount.atomicUnits.sign > 0 } &&
                    legs.map { it.amount.assetId }.distinct().size > 1 -> ActivityKind.TRADE
                else -> ActivityKind.OTHER
            }
        val final =
            if (activityKind == ActivityKind.TRADE || legs.isEmpty()) {
                built
            } else {
                built.map { if (it.role == MovementRole.TRADE_LEG) it.copy(role = MovementRole.TRANSFER) else it }
            }
        activities += Activity(id, atMillis, order, activityKind, ActivityStatus.CONFIRMED, final, sources, version)
        return id
    }

    /**
     * Fills what the records do not explain, for exchanges without a balance log: an inflow 1 ms before any moment a
     * coin's running balance would fall below zero, then the rest of the difference to the exchange's [totals]. A
     * positive rest is recorded at [openingAt] when given (coins nothing explains were most likely held before the
     * records start); otherwise, and when negative, after the [latest] record. Both are marked with the [source]
     * holding the balances. At moments in [netAt], only the net change can establish a shortfall. Without [reconcile],
     * only the gaps are filled.
     */
    fun settleByRunningBalance(
        totals: Map<String, ExactDecimal>,
        source: SourceRecordId,
        balancesAt: Long,
        latest: Long?,
        openingAt: Long? = null,
        reconcile: Boolean = true,
        netAt: Set<Long> = emptySet(),
    ) {
        val byCoin = changes.groupBy { it.coin }
        (byCoin.keys + totals.keys).sorted().forEach { coin ->
            var running = ZERO
            val gaps = mutableListOf<Pair<Long, ExactDecimal>>()
            byCoin[coin]
                .orEmpty()
                .groupBy { if (it.atMillis in netAt) orderingPrefix(it.atMillis) else it.order }
                .sortedByKeys()
                .values
                .forEach { group ->
                    running += group.fold(ZERO) { sum, change -> sum + change.amount }
                    if (running.coefficient.sign < 0) {
                        gaps += (group.first().atMillis - 1) to ExactDecimal(-running.coefficient, running.scale)
                        running = ZERO
                    }
                }
            // Records of one moment can each need a fill: they are one inflow at that moment, under one ID.
            gaps.groupBy { it.first }.forEach { (at, amounts) ->
                build("gap:$coin:$at", at, setOf(source)) {
                    add(coin, amounts.map { it.second }.reduce { a, b -> a + b }, MovementRole.TRANSFER)
                    null
                }
            }
            val rest = (totals[coin] ?: ZERO) - running
            if (reconcile && rest.coefficient.sign != 0 && coin !in unresolved) {
                val earliest = byCoin[coin]?.minOf { it.atMillis }
                val at =
                    if (openingAt != null && rest.coefficient.sign > 0) {
                        minOf(openingAt, earliest ?: openingAt) - 1
                    } else {
                        (latest ?: balancesAt) + 1
                    }
                build("balance:$coin", at, setOf(source)) {
                    add(coin, rest, MovementRole.TRANSFER)
                    null
                }
            }
        }
    }

    private fun orderingPrefix(atMillis: Long) = "${kind.id}:${atMillis.toString().padStart(20, '0')}:"

    private companion object {
        val ZERO = ExactDecimal.parse("0")
    }
}

/** Movements of one activity under construction, as coin, signed amount and role. */
internal class ExchangeMovements {
    val items = mutableListOf<Triple<String, ExactDecimal, MovementRole>>()

    fun add(
        coin: String,
        amount: ExactDecimal,
        role: MovementRole,
    ) {
        items += Triple(coin, amount, role)
    }

    /** A paid fee (positive) is a fee movement; a rebate (negative fee) is a reward. */
    fun fee(
        coin: String,
        fee: ExactDecimal,
    ) {
        when {
            fee.coefficient.sign > 0 -> add(coin, ExactDecimal(-fee.coefficient, fee.scale), MovementRole.FEE)
            fee.coefficient.sign < 0 -> add(coin, ExactDecimal(-fee.coefficient, fee.scale), MovementRole.REWARD)
        }
    }
}
