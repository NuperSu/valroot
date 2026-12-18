package io.valroot.core.application

import io.valroot.core.holdings.BalanceKey
import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.ledger.MovementRole
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactInteger
import io.valroot.core.reconcile.EffectiveLedger

/** Timestamp checkpoints are exact, and include only effective confirmed movements. */
internal class HistoricalLedgerIndex(
    val source: EffectiveLedger,
) {
    private val effectiveById = source.activities.associate { it.activity.id to it.activity }
    private val confirmed =
        effectiveById.values
            .filter { it.status == ActivityStatus.CONFIRMED }
            .sortedWith(compareBy({ it.occurredAtEpochMillis }, { it.orderingKey }, { it.id.value }))
    private val byAccount = mutableMapOf<AccountId, MutableList<Activity>>()
    private val books = mutableMapOf<AccountId, MutableMap<AssetId, Book>>()

    init {
        for (activity in confirmed) {
            val accounts = mutableSetOf<AccountId>()
            for (movement in activity.movements) {
                if (accounts.add(movement.accountId)) byAccount.getOrPut(movement.accountId) { mutableListOf() }.add(activity)
                books
                    .getOrPut(movement.accountId) { mutableMapOf() }
                    .getOrPut(movement.amount.assetId) { Book() }
                    .add(TimedUnits(activity.occurredAtEpochMillis, movement.amount.atomicUnits, movement.role))
            }
        }
    }

    internal data class Totals(
        val quantity: ExactInteger = ExactInteger.ZERO,
        val fees: ExactInteger = ExactInteger.ZERO,
        val rewards: ExactInteger = ExactInteger.ZERO,
    ) {
        operator fun plus(delta: TimedUnits) =
            Totals(
                quantity + delta.units,
                if (delta.role == MovementRole.FEE) fees - delta.units else fees,
                if (delta.role == MovementRole.REWARD) rewards + delta.units else rewards,
            )
    }

    internal data class TimedUnits(
        val at: Long,
        val units: ExactInteger,
        val role: MovementRole,
    )

    private class Book {
        private val changes = mutableListOf<TimedUnits>()
        private val checkpoints = mutableListOf(Totals())
        private var running = checkpoints.single()

        fun add(delta: TimedUnits) {
            changes.add(delta)
            running += delta
            if (changes.size % STRIDE == 0) checkpoints.add(running)
        }

        fun at(timestamp: Long): Totals? {
            val end = upperBound(changes.size, timestamp) { changes[it].at }
            if (end == 0) return null
            val checkpoint = end / STRIDE
            var result = checkpoints[checkpoint]
            for (i in checkpoint * STRIDE until end) result += changes[i]
            return result
        }
    }

    fun effective(id: ActivityId): Activity? = effectiveById[id]

    fun accountsWithEventsAt(
        at: Long,
        selected: Set<AccountId>,
    ): Set<AccountId> =
        selected.filterTo(mutableSetOf()) { account ->
            byAccount[account]?.firstOrNull()?.occurredAtEpochMillis?.let { it <= at } == true
        }

    fun firstActivityAt(selected: Set<AccountId>): Long? =
        selected.mapNotNull { byAccount[it]?.firstOrNull()?.occurredAtEpochMillis }.minOrNull()

    fun balancesAt(
        at: Long,
        selected: Set<AccountId>,
    ): Map<BalanceKey, Totals> =
        buildMap {
            for (account in selected) {
                for ((asset, book) in books[account].orEmpty()) {
                    book.at(at)?.let { put(BalanceKey(account, asset), it) }
                }
            }
        }

    fun quantityAt(
        key: BalanceKey,
        at: Long,
    ): ExactInteger = books[key.account]?.get(key.asset)?.at(at)?.quantity ?: ExactInteger.ZERO

    fun activityAt(
        at: Long,
        selected: Set<AccountId>,
        account: AccountId?,
        asset: AssetId?,
    ): Sequence<HistoricalActivity> {
        if (account != null && account !in selected) return emptySequence()
        val rows = if (account == null) confirmed else byAccount[account].orEmpty()
        val end = upperBound(rows.size, at) { rows[it].occurredAtEpochMillis }
        return (end - 1 downTo 0).asSequence().mapNotNull { index ->
            val activity = rows[index]
            val movements =
                activity.movements.filter {
                    it.accountId in selected &&
                        (account == null || it.accountId == account) &&
                        (asset == null || it.amount.assetId == asset)
                }
            if (movements.isEmpty()) null else HistoricalActivity(activity.occurredAtEpochMillis, activity.kind, movements)
        }
    }

    private companion object {
        const val STRIDE = 64

        fun upperBound(
            size: Int,
            at: Long,
            timeAt: (Int) -> Long,
        ): Int {
            var low = 0
            var high = size
            while (low < high) {
                val mid = low + (high - low) / 2
                if (timeAt(mid) <= at) low = mid + 1 else high = mid
            }
            return low
        }
    }
}
