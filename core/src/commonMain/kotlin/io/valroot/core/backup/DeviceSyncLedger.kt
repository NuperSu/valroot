package io.valroot.core.backup

import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.model.NetworkId
import io.valroot.core.solana.SolanaIds
import io.valroot.core.storage.SqliteDatabase
import io.valroot.core.storage.sha256

/** Unions provider evidence and revision histories without treating device-local revision numbers as identities. */
internal fun mergeDeviceSyncLedger(
    db: SqliteDatabase,
    choices: DeviceSyncChoices,
): List<DeferredProviderActivity> {
    val deferred = mutableListOf<DeferredProviderActivity>()
    val rawIds = mergeDeviceSyncRaw(db, choices)
    val ancestorAttached = db.query("PRAGMA database_list").any { it[1] == "ancestor" }
    val replayPrefixes =
        db
            .query(
                "SELECT network, canonical_key FROM targets WHERE kind='uid' AND EXISTS " +
                    "(SELECT 1 FROM exchange_rows r WHERE r.account=targets.account_id)",
            ).mapNotNull { row -> ExchangeKind.ofNetwork(NetworkId(row[0]!!))?.let { "${it.id}:${row[1]}:" } }
    db.execute("CREATE TEMP TABLE sync_ledger_changed (id TEXT PRIMARY KEY)")
    try {
        for ((table, column) in listOf(
            "ledger_activities" to "id",
            "ledger_movements" to "activity_id",
            "ledger_sources" to "activity_id",
            "ledger_unallocated_fees" to "activity_id",
            "ledger_fee_candidates" to "activity_id",
        )) {
            db.execute(
                "INSERT OR IGNORE INTO sync_ledger_changed SELECT $column FROM " +
                    "(SELECT * FROM peer.$table EXCEPT SELECT * FROM main.$table)",
            )
            db.execute(
                "INSERT OR IGNORE INTO sync_ledger_changed SELECT $column FROM " +
                    "(SELECT * FROM main.$table EXCEPT SELECT * FROM peer.$table)",
            )
        }
        var after = ""
        while (true) {
            val ids = db.query("SELECT id FROM sync_ledger_changed WHERE id>? ORDER BY id LIMIT 128", listOf(after))
            if (ids.isEmpty()) break
            for (row in ids) {
                val id = row.single()!!
                val incoming =
                    readSyncActivities(db, "peer", id).map { activity ->
                        activity.copy(
                            sources =
                                activity.sources
                                    .map { rawIds[it] ?: it }
                                    .distinct()
                                    .sorted(),
                        )
                    }
                if (incoming.isEmpty()) continue
                val existing = readSyncActivities(db, "main", id)
                if (existing.isEmpty()) {
                    incoming.forEach { activity -> writeSyncActivity(db, id, activity.revision.toInt(), activity) }
                    continue
                }
                val localCurrent = existing.last()
                val peerCurrent = incoming.last()
                val sameCurrent = localCurrent.sameOutcome(peerCurrent)
                val localPrefix = existing.size <= incoming.size && existing.indices.all { existing[it].sameOutcome(incoming[it]) }
                val peerPrefix = incoming.size <= existing.size && incoming.indices.all { incoming[it].sameOutcome(existing[it]) }
                val ancestor = if (ancestorAttached) readSyncActivities(db, "ancestor", id).lastOrNull() else null
                val localUnchanged = ancestor?.sameOutcome(localCurrent) == true
                val peerUnchanged = ancestor?.sameOutcome(peerCurrent) == true
                val signature = SolanaIds.signatureOf(id)
                val solanaReplayed =
                    signature != null &&
                        db
                            .query(
                                "SELECT 1 FROM targets t JOIN solana_wallet_transactions w ON w.wallet=t.canonical_key " +
                                    "JOIN solana_transactions s ON s.signature=w.signature WHERE t.network=? AND t.kind='address' " +
                                    "AND w.signature=? AND t.canonical_key=? AND s.version IS NULL LIMIT 1",
                                listOf(SolanaIds.NETWORK_ID.value, signature, id.substringAfterLast(':')),
                            ).isNotEmpty()
                val replayed =
                    localCurrent.fields.last() == "0" &&
                        peerCurrent.fields.last() == "0" &&
                        (replayPrefixes.any { id.startsWith(it) } || solanaReplayed)
                val conflicting = !sameCurrent && !localUnchanged && !peerUnchanged && !localPrefix && !peerPrefix
                val preferPeer =
                    conflicting &&
                        !replayed &&
                        choices.preferPeer(
                            "ledger:$id",
                            "Activity ${sha256(id).take(12)} has different edits or provider outcomes",
                            localCurrent.conflictContent(),
                            peerCurrent.conflictContent(),
                            deviceSyncLedgerPreview(db, "main", localCurrent.fields, localCurrent.movements),
                            deviceSyncLedgerPreview(db, "peer", peerCurrent.fields, peerCurrent.movements),
                        )
                val selected =
                    when {
                        sameCurrent -> localCurrent
                        localUnchanged -> peerCurrent
                        peerUnchanged -> localCurrent
                        localPrefix -> peerCurrent
                        peerPrefix -> localCurrent
                        preferPeer -> peerCurrent
                        else -> localCurrent
                    }
                // Existing revision numbers remain valid for local references. New branch outcomes get fresh revisions.
                val history = existing.toMutableList()
                for (activity in incoming) {
                    val index = history.indexOfFirst { it.sameOutcome(activity) }
                    if (index >= 0) {
                        val merged = history[index].copy(sources = (history[index].sources + activity.sources).distinct().sorted())
                        merged.sources.forEach { source ->
                            db.execute("INSERT OR IGNORE INTO ledger_sources VALUES (?, ?, ?)", listOf(id, history[index].revision, source))
                        }
                        history[index] = merged
                    } else {
                        val next = history.maxOf { it.revision.toInt() } + 1
                        val appended = activity.copy(revision = next.toString())
                        writeSyncActivity(db, id, next, appended)
                        history += appended
                    }
                }
                val outcome = history.first { it.sameOutcome(selected) }
                if (!history.last().sameOutcome(outcome)) {
                    writeSyncActivity(db, id, history.maxOf { it.revision.toInt() } + 1, outcome)
                }
                if (conflicting && replayed) {
                    deferred +=
                        DeferredProviderActivity(id) {
                            if (choices.preferPeer(
                                    "ledger:$id",
                                    "Activity ${sha256(id).take(12)} has different provider outcomes",
                                    localCurrent.conflictContent(),
                                    peerCurrent.conflictContent(),
                                    deviceSyncLedgerPreview(db, "main", localCurrent.fields, localCurrent.movements),
                                    deviceSyncLedgerPreview(db, "peer", peerCurrent.fields, peerCurrent.movements),
                                )
                            ) {
                                writeSyncActivity(db, id, history.maxOf { it.revision.toInt() } + 2, peerCurrent)
                            }
                        }
                }
            }
            after = ids.last().single()!!
        }
    } finally {
        db.execute("DROP TABLE sync_ledger_changed")
    }
    return deferred
}

private data class SyncActivity(
    val revision: String,
    val fields: List<String?>,
    val movements: List<List<String?>>,
    val sources: List<String>,
    val fees: List<List<String?>>,
    val candidates: List<List<String?>>,
) {
    fun conflictContent(): List<String?> =
        buildList {
            addAll(fields)
            for (rows in listOf(movements, fees, candidates)) {
                add(rows.size.toString())
                for (row in rows) {
                    add(row.size.toString())
                    addAll(row)
                }
            }
        }

    fun sameOutcome(other: SyncActivity): Boolean =
        fields == other.fields && movements == other.movements && fees == other.fees && candidates == other.candidates
}

private fun readSyncActivities(
    db: SqliteDatabase,
    schema: String,
    id: String,
): List<SyncActivity> {
    fun children(
        table: String,
        order: String,
    ): Map<Pair<String?, String?>, List<List<String?>>> =
        db
            .query("SELECT * FROM $schema.$table WHERE activity_id=? ORDER BY revision, $order", listOf(id))
            .groupBy({ it[0] to it[1] }, { it.drop(2) })
    val movements = children("ledger_movements", "position")
    val sources = children("ledger_sources", "source_id")
    val fees = children("ledger_unallocated_fees", "position")
    val candidates = children("ledger_fee_candidates", "fee_position, account_id")
    return db.query("SELECT * FROM $schema.ledger_activities WHERE id=? ORDER BY revision", listOf(id)).map { row ->
        val key = row[0] to row[1]
        SyncActivity(
            row[1]!!,
            row.drop(2),
            movements[key].orEmpty(),
            sources[key].orEmpty().map { it.single()!! },
            fees[key].orEmpty(),
            candidates[key].orEmpty(),
        )
    }
}

private fun writeSyncActivity(
    db: SqliteDatabase,
    id: String,
    revision: Int,
    activity: SyncActivity,
) {
    val key = listOf(id, revision.toString())
    db.execute("INSERT INTO ledger_activities VALUES (?, ?, ?, ?, ?, ?, ?, ?)", key + activity.fields)

    fun insert(
        table: String,
        rows: List<List<String?>>,
    ) {
        rows.forEach { row ->
            val values = key + row
            db.execute("INSERT INTO $table VALUES (${values.joinToString { "?" }})", values)
        }
    }
    insert("ledger_movements", activity.movements)
    insert("ledger_sources", activity.sources.map { listOf(it) })
    insert("ledger_unallocated_fees", activity.fees)
    insert("ledger_fee_candidates", activity.candidates)
}
