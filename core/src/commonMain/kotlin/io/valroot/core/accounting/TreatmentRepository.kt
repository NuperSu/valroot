package io.valroot.core.accounting

import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.EventId
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.Rational
import io.valroot.core.storage.SqliteDatabase

/** Durable user accounting decisions are independent of decoded activity revisions. */
class TreatmentRepository(
    private val db: SqliteDatabase,
) {
    init {
        db.transaction {
            db.execute(
                "CREATE TABLE IF NOT EXISTS accounting_treatments (activity_id TEXT NOT NULL, position INTEGER NOT NULL, kind TEXT NOT NULL, movement TEXT NOT NULL, other_movement TEXT, numerator TEXT, denominator TEXT, flag INTEGER NOT NULL, quote_asset TEXT, PRIMARY KEY(activity_id, position))",
            )
        }
    }

    fun save(
        activity: ActivityId,
        treatments: List<Treatment>,
    ) = db.transaction { saveInTransaction(activity, treatments) }

    internal fun saveInTransaction(
        activity: ActivityId,
        treatments: List<Treatment>,
    ) {
        db.execute("DELETE FROM accounting_treatments WHERE activity_id=?", listOf(activity.value))
        treatments.forEachIndexed { index, item ->
            val kind: String
            val movement: EventId
            val other: EventId?
            val value: QuoteValue?
            val flag: Boolean
            when (item) {
                is Treatment.Acquire -> {
                    kind = "ACQUIRE"
                    movement = item.movement
                    other = null
                    value = item.cost
                    flag = item.opening
                }
                is Treatment.Dispose -> {
                    kind = "DISPOSE"
                    movement = item.movement
                    other = null
                    value = item.proceeds
                    flag = item.fee
                }
                is Treatment.InternalTransfer -> {
                    kind = "TRANSFER"
                    movement = item.outgoing
                    other = item.incoming
                    value = null
                    flag =
                        false
                }
            }
            db.execute(
                "INSERT INTO accounting_treatments (activity_id, position, kind, movement, other_movement, numerator, denominator, flag, quote_asset) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                listOf(
                    activity.value,
                    index.toString(),
                    kind,
                    movement.value,
                    other?.value,
                    value?.amount?.numerator?.toString(),
                    value?.amount?.denominator?.toString(),
                    if (flag) "1" else "0",
                    value?.asset?.value,
                ),
            )
        }
    }

    fun load(activity: ActivityId): List<Treatment> =
        db
            .query(
                "SELECT kind, movement, other_movement, numerator, denominator, flag, quote_asset FROM accounting_treatments WHERE activity_id=? ORDER BY position",
                listOf(activity.value),
            ).map(::treatment)

    /** Loads saved treatments for the replay scope. An unreadable row fails only its activity's result. */
    fun loadAll(activities: Set<ActivityId>): Map<ActivityId, Result<List<Treatment>>> =
        activities
            .toList()
            .chunked(400)
            .flatMap { chunk ->
                db.query(
                    "SELECT kind, movement, other_movement, numerator, denominator, flag, quote_asset, activity_id " +
                        "FROM accounting_treatments WHERE activity_id IN (${chunk.joinToString(
                            ",",
                        ) { "?" }}) ORDER BY activity_id, position",
                    chunk.map { it.value },
                )
            }.groupBy { ActivityId(it[7]!!) }
            .mapValues { (_, rows) -> runCatching { rows.map(::treatment) } }

    private fun treatment(row: List<String?>): Treatment {
        val value =
            row[3]?.let {
                QuoteValue(
                    AssetId(
                        requireNotNull(row[6]) { "Treatment amount has no quote asset" },
                    ),
                    Rational(ExactInteger.parse(it), ExactInteger.parse(requireNotNull(row[4]))),
                )
            }
        // Every unreadable row fails with IllegalArgumentException, which marks only its activity as needing review.
        val movement = EventId(requireNotNull(row[1]) { "Treatment without a movement" })
        return when (row[0]) {
            "ACQUIRE" -> Treatment.Acquire(movement, value, row[5] == "1")
            "DISPOSE" -> Treatment.Dispose(movement, value, row[5] == "1")
            "TRANSFER" -> Treatment.InternalTransfer(movement, EventId(requireNotNull(row[2]) { "Transfer without a destination" }))
            else -> throw IllegalArgumentException("Unknown accounting treatment")
        }
    }
}
