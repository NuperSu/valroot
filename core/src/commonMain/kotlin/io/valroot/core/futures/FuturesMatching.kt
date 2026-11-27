package io.valroot.core.futures

/**
 * Matches equal cash records within one ledger. Small groups use the fewest changes consistent with the evidence.
 * Large groups use a bounded greedy estimate. Matches based on compatibility are provisional.
 */
internal object FuturesMatching {
    const val EXACT_LIMIT = 16
    private const val MAX_GREEDY_CHECKS = 65_536

    /** One representative per counted change and whether the evidence determines the count. */
    class Changes(
        val records: List<FuturesCash>,
        val certain: Boolean,
    )

    /** Counts [records] using their [reports], whether they are [identified], and any comparable trade [quantity]. */
    fun changes(
        records: List<FuturesCash>,
        reports: (FuturesCash) -> Set<String>,
        identified: (FuturesCash) -> Boolean,
        quantity: (FuturesCash) -> String? = { null },
    ): Changes {
        val ids = records.map(identified)
        if (ids.all { it }) return Changes(records, certain = true)

        val held = records.map { record -> reports(record).ifEmpty { setOf("|${record.origin}") } }
        if (held.first().any { report -> held.all { report in it } }) return Changes(records, certain = true)
        val quantities = records.map(quantity)
        if (records.size > EXACT_LIMIT) return greedy(records, held, ids, quantities)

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

    /** First-fit groups keep only the constraints needed to accept another row. */
    private fun greedy(
        records: List<FuturesCash>,
        held: List<Set<String>>,
        ids: List<Boolean>,
        quantities: List<String?>,
    ): Changes {
        val groups = mutableListOf<GreedyGroup>()
        var checks = MAX_GREEDY_CHECKS
        // Identified rows seed groups before content-only rows are considered.
        val order = records.indices.sortedByDescending { ids[it] }
        for ((position, index) in order.withIndex()) {
            if (checks == 0) return Changes(groups.map { it.record } + order.drop(position).map(records::get), certain = false)
            val record = records[index]
            val instrument = record.instrument.ifBlank { null }
            val quantity = quantities[index]
            val reports = held[index]
            val id = ids[index]
            val match =
                groups
                    .asSequence()
                    .take(checks)
                    .firstOrNull {
                        checks--
                        it.accepts(id, instrument, quantity, reports)
                    }
            if (match == null) {
                groups += GreedyGroup(record, id, instrument, quantity, reports.toMutableSet())
            } else {
                match.instrument = match.instrument ?: instrument
                match.quantity = match.quantity ?: quantity
                match.reports += reports
            }
        }
        // With no merges and a full search, every pair of records was checked and found to be distinct.
        return Changes(groups.map { it.record }, certain = checks > 0 && groups.size == records.size)
    }

    private class GreedyGroup(
        val record: FuturesCash,
        val identified: Boolean,
        var instrument: String?,
        var quantity: String?,
        val reports: MutableSet<String>,
    ) {
        fun accepts(
            hasId: Boolean,
            contract: String?,
            size: String?,
            evidence: Set<String>,
        ): Boolean =
            (!identified || !hasId) &&
                (instrument == null || contract == null || instrument == contract) &&
                (quantity == null || size == null || quantity == size) &&
                evidence.none { it in reports }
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
