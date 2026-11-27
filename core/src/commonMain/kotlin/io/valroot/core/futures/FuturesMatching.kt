package io.valroot.core.futures

import io.valroot.core.futures.imports.BybitFuturesRows

/**
 * Matches equal cash records within one ledger. Small groups use the fewest changes consistent with the evidence.
 * A match based on compatibility is provisional. Large ambiguous groups keep every stored record provisionally.
 */
internal object FuturesMatching {
    const val EXACT_LIMIT = 16

    /** One representative per counted change and whether the evidence determines the count. */
    class Changes(
        val records: List<FuturesCash>,
        val certain: Boolean,
    )

    /** The changes among [records]; [reports] gives the reports holding a record, [identified] whether it has an ID. */
    fun changes(
        records: List<FuturesCash>,
        reports: (FuturesCash) -> Set<String>,
        identified: (FuturesCash) -> Boolean,
    ): Changes {
        val ids = records.map(identified)
        if (ids.all { it }) return Changes(records, certain = true)

        val held = records.map { record -> reports(record).ifEmpty { setOf("|${record.origin}") } }
        if (held.first().any { report -> held.all { report in it } }) return Changes(records, certain = true)
        if (records.size > EXACT_LIMIT) return Changes(records, certain = false)

        val quantities = records.map(BybitFuturesRows::tradeQuantity)

        fun different(
            i: Int,
            j: Int,
        ): Boolean {
            val a = records[i].instrument
            val b = records[j].instrument
            val aq = quantities[i]
            val bq = quantities[j]
            return (ids[i] && ids[j]) ||
                held[i].any { it in held[j] } ||
                (a.isNotBlank() && b.isNotBlank() && a != b) ||
                (aq != null && bq != null && aq != bq)
        }
        val apart = List(records.size) { i -> records.indices.filter { j -> j != i && different(i, j) }.toSet() }
        val change = fewest(apart)
        val representatives =
            records.indices
                .groupBy { change[it] }
                .values
                .map { members -> records[members.firstOrNull { ids[it] } ?: members.first()] }
        return Changes(representatives, certain = representatives.size == records.size)
    }

    /** The change of each record in a split into as few changes as possible, none holding two records [apart]. */
    private fun fewest(apart: List<Set<Int>>): IntArray {
        val order = apart.indices.sortedByDescending { apart[it].size }
        for (count in 1..apart.size) {
            val change = IntArray(apart.size) { -1 }

            fun place(position: Int): Boolean {
                if (position == order.size) return true
                val record = order[position]
                // A record starts at most one new change, so equal splits are tried once.
                val used = (0 until position).maxOfOrNull { change[order[it]] } ?: -1
                for (candidate in 0..minOf(used + 1, count - 1)) {
                    if (apart[record].none { change[it] == candidate }) {
                        change[record] = candidate
                        if (place(position + 1)) return true
                        change[record] = -1
                    }
                }
                return false
            }
            if (place(0)) return change
        }
        return IntArray(apart.size) { it }
    }
}
