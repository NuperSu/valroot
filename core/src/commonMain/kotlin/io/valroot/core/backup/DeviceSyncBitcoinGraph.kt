package io.valroot.core.backup

import io.valroot.core.storage.SqliteDatabase
import kotlin.time.Instant

/** Snapshot numbers are installation-local; accepted histories are selected independently per scope. */
internal fun mergeDeviceSyncBitcoinGraph(db: SqliteDatabase) {
    val scopes = db.query("SELECT scope_key, MAX(id), observed_at FROM peer.bitcoin_graph_snapshots GROUP BY scope_key")
    val selected =
        scopes.mapNotNull { (scope, _, observed) ->
            val local =
                db
                    .query(
                        "SELECT observed_at FROM main.bitcoin_graph_snapshots WHERE scope_key=? ORDER BY id DESC LIMIT 1",
                        listOf(scope),
                    ).singleOrNull()
                    ?.single()
                    ?.let(Instant::parse)
            scope!!.takeIf { local == null || Instant.parse(observed!!) > local }?.let { it to local }
        }
    if (selected.isEmpty()) return
    db.execute("CREATE TEMP TABLE device_sync_graph_ids (old_id INTEGER PRIMARY KEY,new_id INTEGER NOT NULL)")
    try {
        var next =
            db
                .query("SELECT COALESCE(MAX(id),0) FROM main.bitcoin_graph_snapshots")
                .single()
                .single()!!
                .toLong()
        val starts =
            selected.associate { (scope, local) ->
                val peer = db.query("SELECT id, observed_at FROM peer.bitcoin_graph_snapshots WHERE scope_key=? ORDER BY id", listOf(scope))
                val newer = peer.dropWhile { (_, observed) -> local != null && Instant.parse(observed!!) <= local }
                val first = newer.first()[0]!! to (next + 1).toString()
                newer.forEach { (id, _) ->
                    db.execute("INSERT INTO device_sync_graph_ids VALUES (?,?)", listOf(id, (++next).toString()))
                }
                scope to first
            }
        val tables =
            listOf(
                "bitcoin_graph_snapshots",
                "bitcoin_graph_scope",
                "bitcoin_graph_transactions",
                "bitcoin_graph_conflicts",
                "bitcoin_graph_inputs",
                "bitcoin_graph_outputs",
                "bitcoin_graph_owned_outputs",
                "bitcoin_graph_replacements",
                "bitcoin_graph_missing_parents",
                "bitcoin_graph_utxo_diffs",
                "bitcoin_graph_delta_snapshots",
            )
        tables.forEach { table ->
            val columns = db.query("PRAGMA main.table_info($table)").map { it[1]!! }
            val id = if (table == "bitcoin_graph_snapshots") "id" else "snapshot_id"
            val projection = columns.joinToString(",") { if (it == id) "m.new_id" else "p.$it" }
            db.execute("INSERT INTO main.$table SELECT $projection FROM peer.$table p JOIN device_sync_graph_ids m ON m.old_id=p.$id")
        }
        listOf("bitcoin_graph_revisions", "bitcoin_graph_revision_inputs", "bitcoin_graph_revision_outputs").forEach { table ->
            db.execute("INSERT OR IGNORE INTO main.$table SELECT * FROM peer.$table")
        }
        val localRecoveryTime =
            db
                .query(
                    "SELECT observed_at FROM main.bitcoin_graph_snapshots WHERE id=(SELECT CAST(value AS INTEGER) " +
                        "FROM main.application_settings WHERE key='bitcoin_graph_baseline:all')",
                ).singleOrNull()
                ?.single()
                ?.let(Instant::parse)
        val peerBaseline =
            db
                .query(
                    "SELECT COALESCE(MAX(CAST(value AS INTEGER)),0) FROM peer.application_settings WHERE key='bitcoin_graph_baseline:all'",
                ).single()
                .single()!!
                .toLong()
        starts.forEach { (scope, start) ->
            val (firstPeer, firstLocal) = start
            val scoped =
                db
                    .query(
                        "SELECT value FROM peer.application_settings WHERE key=?",
                        listOf("bitcoin_graph_baseline:scope:$scope"),
                    ).singleOrNull()
                    ?.single()
                    ?.toLong() ?: 0L
            val cutoff = maxOf(peerBaseline, scoped)
            val mapped =
                db
                    .query(
                        "SELECT m.new_id,s.observed_at FROM device_sync_graph_ids m JOIN peer.bitcoin_graph_snapshots s ON s.id=m.old_id " +
                            "WHERE s.scope_key=? AND m.old_id>=? ORDER BY m.new_id",
                        listOf(scope, cutoff.toString()),
                    ).firstOrNull { (_, observed) -> localRecoveryTime == null || Instant.parse(observed!!) >= localRecoveryTime }
                    ?.first() ?: (next + 1).toString()
            db.execute(
                "INSERT OR REPLACE INTO main.application_settings(key,value) VALUES (?,?)",
                listOf("bitcoin_graph_baseline:scope:$scope", mapped),
            )
            db.execute(
                "INSERT OR IGNORE INTO main.bitcoin_graph_delta_scopes SELECT * FROM peer.bitcoin_graph_delta_scopes WHERE scope_key=?",
                listOf(scope),
            )
            listOf("bitcoin_graph_membership", "bitcoin_graph_facts").forEach { table ->
                db.execute("UPDATE main.$table SET valid_to=? WHERE scope_key=? AND valid_to IS NULL", listOf(firstLocal, scope))
                val columns = db.query("PRAGMA main.table_info($table)").map { it[1]!! }
                val projection =
                    columns.joinToString(",") { column ->
                        when (column) {
                            "valid_from" -> "COALESCE((SELECT new_id FROM device_sync_graph_ids WHERE old_id=p.valid_from),?)"
                            "valid_to" -> "(SELECT new_id FROM device_sync_graph_ids WHERE old_id=p.valid_to)"
                            else -> "p.$column"
                        }
                    }
                db.execute(
                    "INSERT INTO main.$table SELECT $projection FROM peer.$table p WHERE scope_key=? AND (valid_to IS NULL OR valid_to>?)",
                    listOf(firstLocal, scope, firstPeer),
                )
            }
        }
    } finally {
        db.execute("DROP TABLE device_sync_graph_ids")
    }
}
