package io.valroot.core.accounting

import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.OwnerId
import io.valroot.core.model.Rational

data class QuoteValue(
    val asset: AssetId,
    val amount: Rational,
)

/** Valuations are total quote amounts; null means unknown, never zero. */
sealed interface AccountingAction {
    val activityId: ActivityId
    val at: Long
    val order: String

    data class Acquisition(
        override val activityId: ActivityId,
        override val at: Long,
        override val order: String,
        val account: AccountId,
        val asset: AssetId,
        val quantity: ExactInteger,
        val totalCost: QuoteValue?,
        val opening: Boolean = false,
    ) : AccountingAction

    data class Disposal(
        override val activityId: ActivityId,
        override val at: Long,
        override val order: String,
        val account: AccountId,
        val asset: AssetId,
        val quantity: ExactInteger,
        val proceeds: QuoteValue?,
        val fee: Boolean = false,
    ) : AccountingAction

    data class Transfer(
        override val activityId: ActivityId,
        override val at: Long,
        override val order: String,
        val from: AccountId,
        val to: AccountId,
        /** What arrives: the incoming asset and its units. */
        val asset: AssetId,
        val quantity: ExactInteger,
        /**
         * What leaves, when it is a different asset of the same coin (an exchange balance withdrawn as a token): the
         * same amount in that asset's units, so the two quantities differ only by a power of ten.
         */
        val fromAsset: AssetId = asset,
        val fromQuantity: ExactInteger = quantity,
    ) : AccountingAction
}

/**
 * The power of ten that turns [from] units into [to] units of the same amount: positive when [to] has more decimals.
 * Null when the two are not the same amount at any power of ten.
 */
internal fun decimalShift(
    from: ExactInteger,
    to: ExactInteger,
): Int? {
    if (from.sign <= 0 || to.sign <= 0) return null
    val a = from.toString()
    val b = to.toString()
    return when {
        a.length <= b.length && from.timesPowerOfTen(b.length - a.length) == to -> b.length - a.length
        b.length < a.length && to.timesPowerOfTen(a.length - b.length) == from -> b.length - a.length
        else -> null
    }
}

/** [units] at a power of ten, rounding down when [shift] removes digits. */
internal fun shiftUnits(
    units: ExactInteger,
    shift: Int,
): ExactInteger =
    if (shift >= 0) {
        units.timesPowerOfTen(shift)
    } else {
        ExactInteger.parse(units.toString().dropLast(-shift).ifEmpty { "0" })
    }

data class Lot(
    val id: String,
    val owner: OwnerId,
    val account: AccountId,
    val asset: AssetId,
    val acquiredAt: Long,
    val order: String,
    val quantity: ExactInteger,
    val basis: Rational?,
    val opening: Boolean,
    val acquisitionActivityId: ActivityId? = null,
    /** May differ from [asset] after an exchange-to-chain transfer of the same coin. */
    val acquisitionAsset: AssetId? = null,
)

data class Consumption(
    val lotId: String?,
    val quantity: ExactInteger,
    val basis: Rational?,
    val acquisitionActivityId: ActivityId? = null,
    val acquisitionAsset: AssetId? = null,
)

data class DisposalReport(
    val activityId: ActivityId,
    val account: AccountId,
    val asset: AssetId,
    val quantity: ExactInteger,
    val proceeds: Rational?,
    val basis: Rational?,
    val gain: Rational?,
    val fee: Boolean,
    val consumed: List<Consumption>,
)

data class LotValuation(
    val lot: Lot,
    val value: Rational?,
    val unrealizedGain: Rational?,
)

data class AccountingReport(
    val quoteAsset: AssetId,
    val lots: List<Lot>,
    val disposals: List<DisposalReport>,
    val valuations: List<LotValuation>,
    val method: CostBasisMethod = CostBasisMethod.FIFO,
)

/** How a disposal or transfer picks the cost of the coins that leave. */
enum class CostBasisMethod(
    internal val settingKey: String,
) {
    /** The oldest lots go first, each with its own cost. */
    FIFO("fifo"),

    /** The most recently acquired lots go first. Transfers retain their original acquisition order. */
    LIFO("lifo"),

    /** The highest exact unit cost goes first, oldest on ties. Unknown basis is consumed before known lots. */
    HIFO("hifo"),

    /**
     * Every coin of one asset in one account costs the same: coins leaving carry the pool's average unit cost,
     * so a lot of unknown cost makes the whole pool's cost unknown until it empties. Lots still leave
     * oldest first, which keeps their dates and acquisitions for display; the report's open lots carry the average too.
     */
    AVERAGE("average"),
}

/**
 * Lots are scoped by owner, account and asset, and [CostBasisMethod] decides their cost when coins leave. Transfer
 * preserves original lot age and basis.
 */
object FifoAccounting {
    private data class TakenLot(
        val lot: Lot?,
        val quantity: ExactInteger,
        val basis: Rational?,
    )

    /** Replay order by time, then the action's ordering key. */
    val timeOrder: Comparator<AccountingAction> = compareBy({ it.at }, { it.order }, { it.activityId.value })

    /**
     * Replay order where [chainKeys] fix the relative order of their activities: every action is placed by time, and
     * the slots taken by keyed actions are refilled in key order. Actions without a key keep their time order.
     */
    fun chainOrder(
        actions: List<AccountingAction>,
        chainKeys: Map<ActivityId, String>,
    ): Comparator<AccountingAction> {
        val timeline = actions.sortedWith(timeOrder)
        val keyed =
            timeline
                .filter { it.activityId in chainKeys }
                .sortedWith(compareBy({ chainKeys.getValue(it.activityId) }, { it.order }, { it.activityId.value }))
                .iterator()
        val ranks =
            timeline
                .map { if (it.activityId in chainKeys) keyed.next() else it }
                .withIndex()
                .associate { (rank, action) -> replayKey(action) to rank }
        return compareBy { ranks[replayKey(it)] ?: Int.MAX_VALUE }
    }

    private fun replayKey(action: AccountingAction) = "${action.activityId.value}:${action.order}"

    fun calculate(
        actions: List<AccountingAction>,
        owners: Map<AccountId, OwnerId>,
        quoteAsset: AssetId,
        unitPrices: Map<AssetId, QuoteValue?> = emptyMap(),
        replayOrder: Comparator<AccountingAction> = timeOrder,
        method: CostBasisMethod = CostBasisMethod.FIFO,
        checkCancelled: () -> Unit = {},
    ): AccountingReport {
        require(
            unitPrices.values.filterNotNull().all {
                it.asset == quoteAsset && it.amount >= Rational.ZERO
            },
        ) { "Invalid price quote asset or value" }
        actions.forEach { action ->
            val value =
                when (action) {
                    is AccountingAction.Acquisition -> action.totalCost
                    is AccountingAction.Disposal -> action.proceeds
                    is AccountingAction.Transfer -> null
                }
            require(value == null || value.asset == quoteAsset) { "Accounting quote assets must match" }
        }
        val disposals = mutableListOf<DisposalReport>()
        val seen = mutableSetOf<String>()
        val lotRanks = mutableMapOf<String, Int>()
        val lotOrder = compareBy<Lot>({ lotRanks.getValue(it.id) }, { it.id })

        // Every disposal or transfer reads only its own account and asset pool.
        val pools = mutableMapOf<Pair<AccountId, AssetId>, LotPool>()
        val averages = mutableMapOf<Pair<AccountId, AssetId>, AverageCostPool>()

        fun open(lot: Lot) {
            val pool =
                pools.getOrPut(lot.account to lot.asset) {
                    if (method == CostBasisMethod.HIFO) {
                        HighestCostLotPool(lotOrder)
                    } else {
                        ChronologicalLotPool(lotOrder, newestFirst = method == CostBasisMethod.LIFO)
                    }
                }
            pool.add(lot)
            if (method == CostBasisMethod.AVERAGE) {
                averages.getOrPut(lot.account to lot.asset) { AverageCostPool() }.add(lot.quantity, lot.basis)
            }
        }

        fun take(
            account: AccountId,
            asset: AssetId,
            amount: ExactInteger,
        ): List<TakenLot> {
            var remaining = amount
            val chunks = mutableListOf<TakenLot>()
            val pool = pools[account to asset]
            val total = averages[account to asset]
            val unitCost = total?.unitCost()

            while (pool != null && remaining.sign > 0) {
                val lot = pool.firstOrNull() ?: break
                if (chunks.size % 128 == 127) checkCancelled()
                val qty = if (lot.quantity <= remaining) lot.quantity else remaining
                val basis =
                    if (method == CostBasisMethod.AVERAGE) {
                        unitCost?.times(Rational.units(qty))
                    } else {
                        lot.basis?.times(Rational.units(qty) / Rational.units(lot.quantity))
                    }
                val left = lot.quantity - qty
                // A partly used lot keeps its ID, rank and proportional unit cost, so it stays first in its pool.
                pool.consumeFirst(
                    if (left.sign > 0) {
                        lot.copy(
                            quantity = left,
                            basis =
                                if (method == CostBasisMethod.AVERAGE) {
                                    null
                                } else if (lot.basis != null && basis != null) {
                                    lot.basis - basis
                                } else {
                                    null
                                },
                        )
                    } else {
                        null
                    },
                )
                chunks += TakenLot(lot, qty, basis)
                remaining -= qty
            }
            total?.remove(amount - remaining)
            if (remaining.sign > 0) chunks += TakenLot(null, remaining, null)
            return chunks
        }
        checkCancelled()
        actions.sortedWith(replayOrder).forEachIndexed { rank, action ->
            if (rank % 128 == 0) checkCancelled()
            require(action.order.isNotBlank())
            val key = "${action.activityId.value}:${action.order}"
            require(seen.add(key)) { "Duplicate accounting action" }
            when (action) {
                is AccountingAction.Acquisition -> {
                    require(action.quantity.sign > 0 && (action.totalCost == null || action.totalCost.amount >= Rational.ZERO))
                    val owner = requireNotNull(owners[action.account]) { "Missing owner" }
                    lotRanks[key] = rank
                    open(
                        Lot(
                            key,
                            owner,
                            action.account,
                            action.asset,
                            action.at,
                            action.order,
                            action.quantity,
                            action.totalCost?.amount,
                            action.opening,
                            action.activityId,
                            action.asset,
                        ),
                    )
                }
                is AccountingAction.Disposal -> {
                    require(action.quantity.sign > 0 && (action.proceeds == null || action.proceeds.amount >= Rational.ZERO))
                    require(owners.containsKey(action.account))
                    val averageBasis = averages[action.account to action.asset]?.basisFor(action.quantity)
                    val taken = take(action.account, action.asset, action.quantity)
                    val consumed =
                        taken.map { (lot, qty, basis) ->
                            Consumption(lot?.id, qty, basis, lot?.acquisitionActivityId, lot?.acquisitionAsset)
                        }
                    val basis =
                        when {
                            method == CostBasisMethod.AVERAGE -> averageBasis
                            consumed.any { it.basis == null } -> null
                            else -> consumed.fold(Rational.ZERO) { sum, item -> sum + requireNotNull(item.basis) }
                        }
                    disposals +=
                        DisposalReport(
                            action.activityId,
                            action.account,
                            action.asset,
                            action.quantity,
                            action.proceeds?.amount,
                            basis,
                            if (basis !=
                                null &&
                                action.proceeds != null
                            ) {
                                action.proceeds.amount - basis
                            } else {
                                null
                            },
                            action.fee,
                            consumed,
                        )
                }
                is AccountingAction.Transfer -> {
                    require(action.quantity.sign > 0 && action.from != action.to)
                    val owner = requireNotNull(owners[action.from])
                    require(owners[action.to] == owner) { "Transfer requires same owner" }
                    require(action.fromAsset != action.asset || action.fromQuantity == action.quantity) {
                        "A transfer of one asset requires equal atomic quantities"
                    }
                    val shift = requireNotNull(decimalShift(action.fromQuantity, action.quantity)) { "Transfer amounts differ" }
                    // Floor the cumulative conversion, not each part. A sub-atomic part passes its basis to the next
                    // part, and the final positive source part must reach the exact incoming amount.
                    var taken = ExactInteger.ZERO
                    var given = ExactInteger.ZERO
                    var carried: Rational? = Rational.ZERO
                    take(action.from, action.fromAsset, action.fromQuantity).forEachIndexed { index, (lot, qty, sentBasis) ->
                        if (index % 128 == 127) checkCancelled()
                        taken += qty
                        val received = shiftUnits(taken, shift) - given
                        given += received
                        val basis = carried?.let { c -> sentBasis?.let { it + c } }
                        if (received.sign == 0) {
                            carried = basis
                            return@forEachIndexed
                        }
                        carried = Rational.ZERO
                        val partId = "$key:$index"
                        lotRanks[partId] = lot?.let { lotRanks.getValue(it.id) } ?: rank
                        open(
                            Lot(
                                partId,
                                owner,
                                action.to,
                                action.asset,
                                lot?.acquiredAt ?: action.at,
                                lot?.order ?: action.order,
                                received,
                                basis,
                                lot?.opening ?: false,
                                lot?.acquisitionActivityId,
                                lot?.acquisitionAsset,
                            ),
                        )
                    }
                    check(given == action.quantity && carried == Rational.ZERO) { "Transfer allocation is incomplete" }
                }
            }
        }
        val ordered =
            pools
                .flatMap { (key, inventory) ->
                    val pool = inventory.lots
                    if (method == CostBasisMethod.AVERAGE && pool.isNotEmpty()) {
                        val unitCost = averages.getValue(key).unitCost()
                        pool.map { it.copy(basis = unitCost?.times(Rational.units(it.quantity))) }
                    } else {
                        pool
                    }
                }.sortedWith(lotOrder)
        return AccountingReport(
            quoteAsset,
            ordered,
            disposals,
            ordered.map { lot ->
                val value = unitPrices[lot.asset]?.amount?.times(Rational.units(lot.quantity))
                LotValuation(lot, value, if (value != null && lot.basis != null) value - lot.basis else null)
            },
            method,
        )
    }
}
