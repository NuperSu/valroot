package io.valroot.core.ledger

import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.EventId
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.SourceRecordId
import io.valroot.core.storage.SqliteDatabase

/** Append-only activity revisions retain decoder outcomes and manual edits separately. */
class ActivityRepository(
    private val db: SqliteDatabase,
) {
    fun save(activity: Activity) = db.transaction { saveInTransaction(activity) }

    fun saveInTransaction(activity: Activity) {
        val previous = history(activity.id)
        if (previous.lastOrNull() != activity) {
            require(previous.isEmpty() || previous.last().manual == activity.manual) { "Manual/source origin cannot change" }
            val revision = previous.size.toString()
            db.execute(
                "INSERT INTO ledger_activities VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                listOf(
                    activity.id.value,
                    revision,
                    activity.occurredAtEpochMillis.toString(),
                    activity.orderingKey,
                    activity.kind.name,
                    activity.status.name,
                    activity.decoderVersion,
                    if (activity.manual) "1" else "0",
                ),
            )
            activity.movements.forEachIndexed { index, movement ->
                db.execute(
                    "INSERT INTO ledger_movements VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    listOf(
                        activity.id.value,
                        revision,
                        index.toString(),
                        movement.id.value,
                        movement.accountId.value,
                        movement.amount.assetId.value,
                        movement.amount.atomicUnits.toString(),
                        movement.role.name,
                        movement.counterparty,
                    ),
                )
            }
            activity.unallocatedFees.forEachIndexed { position, fee ->
                db.execute(
                    "INSERT INTO ledger_unallocated_fees VALUES (?, ?, ?, ?, ?, ?)",
                    listOf(
                        activity.id.value,
                        revision,
                        position.toString(),
                        fee.amount.assetId.value,
                        fee.amount.atomicUnits.toString(),
                        fee.reason.name,
                    ),
                )
                fee.candidateAccounts.sortedBy { it.value }.forEach { account ->
                    db.execute(
                        "INSERT INTO ledger_fee_candidates VALUES (?, ?, ?, ?)",
                        listOf(activity.id.value, revision, position.toString(), account.value),
                    )
                }
            }
            activity.sources.forEach {
                db.execute("INSERT INTO ledger_sources VALUES (?, ?, ?)", listOf(activity.id.value, revision, it.value))
            }
        }
    }

    fun history(id: ActivityId): List<Activity> =
        db.query("SELECT * FROM ledger_activities WHERE id=? ORDER BY CAST(revision AS INTEGER)", listOf(id.value)).map { row ->
            decodeRow(row)
        }

    private fun decodeRow(row: List<String?>): Activity {
        val id = ActivityId(row[0]!!)
        val revision = row[1]!!
        return decode(
            row,
            db.query(
                "SELECT event_id, account_id, asset_id, units, role, counterparty FROM ledger_movements WHERE activity_id=? AND revision=? ORDER BY position",
                listOf(id.value, revision),
            ),
            db.query("SELECT source_id FROM ledger_sources WHERE activity_id=? AND revision=?", listOf(id.value, revision)).map { it[0]!! },
            db
                .query(
                    "SELECT position, asset_id, units, reason FROM ledger_unallocated_fees WHERE activity_id=? AND revision=? ORDER BY position",
                    listOf(id.value, revision),
                ).map { fee ->
                    UnallocatedFee(
                        AtomicAmount(AssetId(fee[1]!!), ExactInteger.parse(fee[2]!!)),
                        FeeAllocationReason.valueOf(fee[3]!!),
                        db
                            .query(
                                "SELECT account_id FROM ledger_fee_candidates WHERE activity_id=? AND revision=? AND fee_position=? ORDER BY account_id",
                                listOf(id.value, revision, fee[0]),
                            ).map { AccountId(it.single()!!) }
                            .toSet(),
                    )
                },
        )
    }

    /** An activity row with its movements (event, account, asset, units, role, counterparty), sources and fees. */
    private fun decode(
        row: List<String?>,
        movements: List<List<String?>>,
        sources: List<String>,
        fees: List<UnallocatedFee>,
    ) = Activity(
        ActivityId(row[0]!!),
        row[2]!!.toLong(),
        row[3]!!,
        ActivityKind.valueOf(row[4]!!),
        ActivityStatus.valueOf(row[5]!!),
        movements.map {
            Movement(
                EventId(it[0]!!),
                AccountId(it[1]!!),
                AtomicAmount(AssetId(it[2]!!), ExactInteger.parse(it[3]!!)),
                MovementRole.valueOf(it[4]!!),
                it[5],
            )
        },
        sources.map(::SourceRecordId).toSet(),
        row[6],
        row[7] == "1",
        fees,
    )

    /** Keyset pagination over latest revisions; callers must retain global reconciliation semantics. */
    fun currentPage(
        afterId: ActivityId? = null,
        limit: Int = 128,
    ): List<Activity> {
        require(limit in 1..500)
        val ids =
            db.query(
                "SELECT DISTINCT id FROM ledger_activities WHERE id > ? ORDER BY id LIMIT ?",
                listOf(afterId?.value ?: "", limit.toString()),
            )
        return ids.map { row -> requireNotNull(currentById(ActivityId(requireNotNull(row.single())))) }
    }

    fun currentById(id: ActivityId): Activity? =
        db
            .query("SELECT * FROM ledger_activities WHERE id=? ORDER BY revision DESC LIMIT 1", listOf(id.value))
            .singleOrNull()
            ?.let(::decodeRow)

    /**
     * The latest revision of every activity, in ID order, as [currentById] reads each. One statement selects the
     * revisions; movements, sources and fees are then read for a few hundred activities at a time and matched to exactly
     * those revisions, which are never rewritten.
     */
    fun current(): List<Activity> {
        val rows =
            db.query(
                "SELECT a.* FROM ledger_activities a WHERE a.revision=(SELECT MAX(b.revision) FROM ledger_activities b WHERE b.id=a.id) ORDER BY a.id",
            )
        return rows.chunked(CURRENT_CHUNK).flatMap { chunk ->
            val ids = chunk.map { it[0]!! }
            val placeholders = ids.joinToString(",") { "?" }

            fun children(sql: String) = db.query(sql, ids).groupBy { it[0]!! to it[1]!! }
            val movements =
                children(
                    "SELECT activity_id, revision, event_id, account_id, asset_id, units, role, counterparty FROM ledger_movements " +
                        "WHERE activity_id IN ($placeholders) ORDER BY activity_id, revision, position",
                )
            val sources = children("SELECT activity_id, revision, source_id FROM ledger_sources WHERE activity_id IN ($placeholders)")
            val fees =
                children(
                    "SELECT activity_id, revision, position, asset_id, units, reason FROM ledger_unallocated_fees " +
                        "WHERE activity_id IN ($placeholders) ORDER BY activity_id, revision, position",
                )
            val candidates =
                db
                    .query(
                        "SELECT activity_id, revision, fee_position, account_id FROM ledger_fee_candidates " +
                            "WHERE activity_id IN ($placeholders) ORDER BY activity_id, revision, fee_position, account_id",
                        ids,
                    ).groupBy({ Triple(it[0]!!, it[1]!!, it[2]!!) }, { AccountId(it[3]!!) })
            chunk.map { row ->
                val key = row[0]!! to row[1]!!
                decode(
                    row,
                    movements[key].orEmpty().map { it.drop(2) },
                    sources[key].orEmpty().map { it[2]!! },
                    fees[key].orEmpty().map { fee ->
                        UnallocatedFee(
                            AtomicAmount(AssetId(fee[3]!!), ExactInteger.parse(fee[4]!!)),
                            FeeAllocationReason.valueOf(fee[5]!!),
                            candidates[Triple(key.first, key.second, fee[2]!!)].orEmpty().toSet(),
                        )
                    },
                )
            }
        }
    }
}

/** Activities whose movements, sources and fees are read together, well under SQLite's bound-parameter limit. */
private const val CURRENT_CHUNK = 400
