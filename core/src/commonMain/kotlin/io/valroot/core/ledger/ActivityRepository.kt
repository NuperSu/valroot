package io.valroot.core.ledger

import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.EventId
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.SourceRecordId
import io.valroot.core.storage.SqliteDatabase
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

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
        val rows =
            db.query(
                "SELECT a.* FROM (SELECT DISTINCT id FROM ledger_activities WHERE id > ? ORDER BY id LIMIT ?) page " +
                    "CROSS JOIN ledger_activities a ON a.id=page.id AND " +
                    "a.revision=(SELECT MAX(b.revision) FROM ledger_activities b WHERE b.id=page.id) ORDER BY page.id",
                listOf(afterId?.value ?: "", limit.toString()),
            )
        return decodeCurrent(rows, pageOnly = true)
    }

    /** Batch an already ordered page of IDs, such as IDs sorted by pending status and time in the journal. */
    internal fun currentByIds(ids: List<ActivityId>): List<Activity> {
        if (ids.isEmpty()) return emptyList()
        val rows =
            db.query(
                "SELECT a.* FROM json_each(?) page CROSS JOIN ledger_activities a ON a.id=page.value AND " +
                    "a.revision=(SELECT MAX(b.revision) FROM ledger_activities b WHERE b.id=page.value) ORDER BY page.key",
                listOf(JsonArray(ids.map { JsonPrimitive(it.value) }).toString()),
            )
        require(rows.size == ids.size) { "An activity in the page is missing" }
        return decodeCurrent(rows, pageOnly = true)
    }

    fun currentById(id: ActivityId): Activity? =
        db
            .query("SELECT * FROM ledger_activities WHERE id=? ORDER BY revision DESC LIMIT 1", listOf(id.value))
            .singleOrNull()
            ?.let(::decodeRow)

    internal fun confirmedIdsInRange(
        from: String,
        until: String,
    ): List<ActivityId> =
        db
            .query(
                "SELECT a.id FROM ledger_activities a WHERE a.id>=? AND a.id<? AND a.status='CONFIRMED' " +
                    "AND a.revision=(SELECT MAX(b.revision) FROM ledger_activities b WHERE b.id=a.id)",
                listOf(from, until),
            ).map { ActivityId(it.single()!!) }

    /**
     * The latest revision of every activity, in ID order, as [currentById] reads each. One statement selects the
     * revisions, then each child table is read in one pass and kept only for those revisions. Reading every row once
     * costs less than a lookup per activity, since earlier revisions are a small share of the rows.
     */
    fun current(): List<Activity> {
        val rows =
            db.query(
                "SELECT a.* FROM ledger_activities a WHERE a.revision=(SELECT MAX(b.revision) FROM ledger_activities b WHERE b.id=a.id) ORDER BY a.id",
            )
        return decodeCurrent(rows, pageOnly = false)
    }

    private fun decodeCurrent(
        rows: List<List<String?>>,
        pageOnly: Boolean,
    ): List<Activity> {
        if (rows.isEmpty()) return emptyList()
        val latest = rows.associate { it[0]!! to it[1]!! }
        // The page pins exact (ID, revision) pairs. JSON keeps the child reads at one bind even for a 500-row page.
        val page =
            if (pageOnly) {
                JsonArray(latest.map { (id, revision) -> JsonArray(listOf(JsonPrimitive(id), JsonPrimitive(revision))) }).toString()
            } else {
                null
            }

        fun children(
            table: String,
            fields: String,
            order: String,
        ): Sequence<List<String?>> =
            if (page == null) {
                db
                    .query("SELECT activity_id, revision, $fields FROM $table ORDER BY activity_id, $order")
                    .asSequence()
                    .filter { latest[it[0]!!] == it[1] }
            } else {
                db
                    .query(
                        "SELECT activity_id, revision, $fields FROM json_each(?) page CROSS JOIN $table " +
                            "ON activity_id=json_extract(page.value, '$[0]') AND revision=json_extract(page.value, '$[1]') " +
                            "ORDER BY activity_id, $order",
                        listOf(page),
                    ).asSequence()
            }

        val movements =
            children(
                "ledger_movements",
                "event_id, account_id, asset_id, units, role, counterparty",
                "revision, position",
            ).groupBy { it[0]!! }
        val sources = children("ledger_sources", "source_id", "source_id").groupBy { it[0]!! }
        val fees = children("ledger_unallocated_fees", "position, asset_id, units, reason", "revision, position").groupBy { it[0]!! }
        val candidates =
            children("ledger_fee_candidates", "fee_position, account_id", "revision, fee_position, account_id")
                .groupBy({ it[0]!! to it[2]!! }, { AccountId(it[3]!!) })
        return rows.map { row ->
            val id = row[0]!!
            decode(
                row,
                movements[id].orEmpty().map { it.drop(2) },
                sources[id].orEmpty().map { it[2]!! },
                fees[id].orEmpty().map { fee ->
                    UnallocatedFee(
                        AtomicAmount(AssetId(fee[3]!!), ExactInteger.parse(fee[4]!!)),
                        FeeAllocationReason.valueOf(fee[5]!!),
                        candidates[id to fee[2]!!].orEmpty().toSet(),
                    )
                },
            )
        }
    }
}
