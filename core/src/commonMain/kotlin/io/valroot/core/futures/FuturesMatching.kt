package io.valroot.core.futures

/**
 * How many changes a group of equal cash records of one ledger holds (same account, venue, kind, asset, amount and
 * second). Two records are surely different changes when both have exchange IDs, when one report holds both (they are
 * two of its rows), or when they name different contracts; otherwise they may be one change that two reports list. The
 * records are split into as few changes as these facts allow, each change holding no two surely different records.
 *
 * The fewest changes is found exactly for groups of up to [EXACT_LIMIT] records; larger groups are split greedily,
 * which may count a copy as a change of its own, and are reported as estimates.
 */
internal object FuturesMatching {
    const val EXACT_LIMIT = 16

    /** One record per change (one with an exchange ID when the change has one), and whether the split is exact. */
    class Changes(
        val records: List<FuturesCash>,
        val exact: Boolean,
    )

    /** The changes among [records]; [reports] gives the reports holding a record, [identified] whether it has an ID. */
    fun changes(
        records: List<FuturesCash>,
        reports: (FuturesCash) -> Set<String>,
        identified: (FuturesCash) -> Boolean,
    ): Changes {
        val held = records.map { record -> reports(record).ifEmpty { setOf("|${record.origin}") } }
        val ids = records.map(identified)

        fun different(
            i: Int,
            j: Int,
        ): Boolean {
            val a = records[i].instrument
            val b = records[j].instrument
            return (ids[i] && ids[j]) || held[i].any { it in held[j] } || (a.isNotBlank() && b.isNotBlank() && a != b)
        }
        val apart = List(records.size) { i -> records.indices.filter { j -> j != i && different(i, j) }.toSet() }
        val exact = records.size <= EXACT_LIMIT
        val change = if (exact) fewest(apart) else greedy(apart)
        return Changes(
            records.indices
                .groupBy { change[it] }
                .values
                .map { members -> records[members.firstOrNull { ids[it] } ?: members.first()] },
            exact,
        )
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

    /** A split found by placing each record, most constrained first, in the first change that takes it. */
    private fun greedy(apart: List<Set<Int>>): IntArray {
        val change = IntArray(apart.size) { -1 }
        apart.indices.sortedByDescending { apart[it].size }.forEach { record ->
            change[record] = generateSequence(0) { it + 1 }.first { candidate -> apart[record].none { change[it] == candidate } }
        }
        return change
    }
}
