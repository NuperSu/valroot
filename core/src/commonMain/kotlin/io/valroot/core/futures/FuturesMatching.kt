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

    /**
     * Counts [records] using their [reports], whether they are [identified], and [traits]: facts such as a trade's
     * quantity or an exact amount, null where a record does not state one. Records whose contract or any trait differ
     * are different changes.
     */
    fun changes(
        records: List<FuturesCash>,
        reports: (FuturesCash) -> Set<String>,
        identified: (FuturesCash) -> Boolean,
        traits: List<(FuturesCash) -> String?> = emptyList(),
    ): Changes {
        val ids = records.map(identified)
        if (ids.all { it }) return Changes(records, certain = true)

        val held = records.map { record -> reports(record).ifEmpty { setOf("|${record.origin}") } }
        if (held.first().any { report -> held.all { report in it } }) return Changes(records, certain = true)
        val facts = records.map { record -> listOf(record.instrument.ifBlank { null }) + traits.map { it(record) } }
        if (records.size > EXACT_LIMIT) return greedy(records, held, ids, facts)

        fun different(
            i: Int,
            j: Int,
        ): Boolean = (ids[i] && ids[j]) || held[i].any { it in held[j] } || !compatible(facts[i], facts[j])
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
        facts: List<List<String?>>,
    ): Changes {
        val groups = mutableListOf<GreedyGroup>()
        var checks = MAX_GREEDY_CHECKS
        // Identified rows seed groups before content-only rows are considered.
        val order = records.indices.sortedByDescending { ids[it] }
        for ((position, index) in order.withIndex()) {
            if (checks == 0) return Changes(groups.map { it.record } + order.drop(position).map(records::get), certain = false)
            val record = records[index]
            val known = facts[index]
            val reports = held[index]
            val id = ids[index]
            val match =
                groups
                    .asSequence()
                    .take(checks)
                    .firstOrNull {
                        checks--
                        it.accepts(id, known, reports)
                    }
            if (match == null) {
                groups += GreedyGroup(record, id, known.toMutableList(), reports.toMutableSet())
            } else {
                known.forEachIndexed { i, fact -> match.facts[i] = match.facts[i] ?: fact }
                match.reports += reports
            }
        }
        // With no merges and a full search, every pair of records was checked and found to be distinct.
        return Changes(groups.map { it.record }, certain = checks > 0 && groups.size == records.size)
    }

    private class GreedyGroup(
        val record: FuturesCash,
        val identified: Boolean,
        val facts: MutableList<String?>,
        val reports: MutableSet<String>,
    ) {
        fun accepts(
            hasId: Boolean,
            known: List<String?>,
            evidence: Set<String>,
        ): Boolean = (!identified || !hasId) && compatible(facts, known) && evidence.none { it in reports }
    }

    /** Whether two records' facts agree wherever both state one. */
    private fun compatible(
        a: List<String?>,
        b: List<String?>,
    ) = a.indices.all { a[it] == null || b[it] == null || a[it] == b[it] }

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
