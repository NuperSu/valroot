package io.valroot.core.accounting

import io.valroot.core.model.Rational

internal interface LotPool {
    val lots: List<Lot>

    fun add(lot: Lot)

    fun firstOrNull(): Lot?

    /** Replaces the first lot with its proportional remainder, or removes it if fully consumed. */
    fun consumeFirst(remainder: Lot?)
}

/** Put transferred slices back at their original acquisition rank, not at the date they arrived. */
internal class ChronologicalLotPool(
    private val age: Comparator<Lot>,
    private val newestFirst: Boolean,
) : LotPool {
    private val entries = ArrayDeque<Lot>()
    override val lots: List<Lot> get() = entries

    override fun add(lot: Lot) {
        val index = entries.binarySearch(lot, age)
        entries.add(if (index < 0) -index - 1 else index, lot)
    }

    override fun firstOrNull() = if (newestFirst) entries.lastOrNull() else entries.firstOrNull()

    override fun consumeFirst(remainder: Lot?) {
        if (newestFirst) {
            if (remainder == null) entries.removeLast() else entries[entries.lastIndex] = remainder
        } else {
            if (remainder == null) entries.removeFirst() else entries[0] = remainder
        }
    }
}

/** A binary heap keeps HIFO inserts and whole-lot disposals logarithmic without resorting an account's inventory. */
internal class HighestCostLotPool(
    private val age: Comparator<Lot>,
) : LotPool {
    private data class Entry(
        val lot: Lot,
        val unitBasis: Rational?,
    )

    private val heap = mutableListOf<Entry>()
    override val lots: List<Lot> get() = heap.map { it.lot }

    private fun compare(
        a: Entry,
        b: Entry,
    ): Int {
        val first = a.unitBasis
        val second = b.unitBasis
        val cost =
            when {
                first == null && second == null -> 0
                first == null -> -1 // Unknown cannot be assumed lower than any known acquisition cost.
                second == null -> 1
                else -> second.compareTo(first)
            }
        return if (cost == 0) age.compare(a.lot, b.lot) else cost
    }

    override fun add(lot: Lot) {
        val entry = Entry(lot, lot.basis?.div(Rational.units(lot.quantity)))
        var index = heap.size
        heap.add(entry)
        while (index > 0) {
            val parent = (index - 1) / 2
            if (compare(heap[parent], entry) <= 0) break
            heap[index] = heap[parent]
            index = parent
        }
        heap[index] = entry
    }

    override fun firstOrNull() = heap.firstOrNull()?.lot

    override fun consumeFirst(remainder: Lot?) {
        if (remainder != null) {
            // The remainder has exactly the same unit basis and rank; no heap adjustment is needed.
            heap[0] = heap[0].copy(lot = remainder)
            return
        }
        val last = heap.removeAt(heap.lastIndex)
        if (heap.isEmpty()) return
        var index = 0
        while (index < heap.size / 2) {
            val left = index * 2 + 1
            val right = left + 1
            val child = if (right < heap.size && compare(heap[right], heap[left]) < 0) right else left
            if (compare(last, heap[child]) <= 0) break
            heap[index] = heap[child]
            index = child
        }
        heap[index] = last
    }
}
