package io.valroot.core.backup

import io.valroot.core.storage.SqliteDatabase

/** Table-specific reconciliation for ownership, imports, refresh state and provider data. */
internal class DeviceSyncTables(
    private val db: SqliteDatabase,
    private val choices: DeviceSyncChoices,
    private val hasAncestor: Boolean,
) {
    fun merge() {
        manual.forEach { (table, label) -> applyRecords(table, label) }
        mergeHistory("Transaction correction", listOf("overlay_revisions", "overlay_amounts"), listOf("activity_id"))
        mergeHistory("Accounting classification rule", listOf("classification_rules"), listOf("id"))
        mergeHistory("Duplicate decision", listOf("duplicate_decisions"), listOf("first_id", "second_id"))
        mergeHistory("Transfer link", listOf("link_decisions"), listOf("first_id", "second_id"))
        applyRecords("application_settings", "Preference", settingsFilter)
        applyRecords("price_alerts", "Price alert", fieldsToCompare = alertFields)
        newest.forEach { (table, condition) -> union(table, condition) }
        immutable.forEach { table -> union(table) }
        mergeBitcoinGraph()
        // Resume Solana from the merged accepted stream rows, rather than from an interrupted scan's private work.
        db.execute("DELETE FROM main.solana_scan_state")
        db.execute("DELETE FROM main.solana_replay_checkpoints")
        db.execute("DELETE FROM main.holdings_projection_state")
    }

    private fun columns(table: String): Columns {
        val info = db.query("PRAGMA main.table_info($table)")
        require(info.isNotEmpty())
        return Columns(info.map { it[1]!! }, info.filter { it[5] != "0" }.sortedBy { it[5]!!.toInt() }.map { it[1]!! })
    }

    private fun union(
        table: String,
        condition: String? = null,
    ) {
        val spec = columns(table)
        val names = spec.all.joinToString(",")
        val update = spec.all.filterNot { it in spec.key }.joinToString(",") { "$it=excluded.$it" }
        val merge = if (condition == null || update.isEmpty()) "DO NOTHING" else "DO UPDATE SET $update WHERE $condition"
        val conflict = if (spec.key.isEmpty()) "" else "(${spec.key.joinToString(",")})"
        db.execute("INSERT INTO main.$table ($names) SELECT $names FROM peer.$table WHERE 1 ON CONFLICT $conflict $merge")
    }

    /** Graph snapshot IDs and validity intervals belong to one accepted graph, not a global identity. */
    private fun mergeBitcoinGraph() {
        val local = db.query("SELECT MAX(observed_at) FROM main.bitcoin_graph_snapshots").single().single()
        val remote = db.query("SELECT MAX(observed_at) FROM peer.bitcoin_graph_snapshots").single().single()
        if (remote == null || local != null && local >= remote) return
        bitcoinGraph.asReversed().forEach { db.execute("DELETE FROM main.$it") }
        bitcoinGraph.forEach { db.execute("INSERT INTO main.$it SELECT * FROM peer.$it") }
    }

    private fun applyRecords(
        table: String,
        description: String,
        filter: String = "1",
        fieldsToCompare: Set<String>? = null,
    ) {
        val spec = columns(table)
        val projection = spec.all.filter { fieldsToCompare == null || it in fieldsToCompare }
        val projectionIndexes = projection.map(spec.all::indexOf)
        val names = spec.all.joinToString(",")
        val keys = spec.key.joinToString(",")
        val matches = spec.key.joinToString(" AND ") { "p.$it IS m.$it" }
        val changed = projection.joinToString(" OR ") { "p.$it IS NOT m.$it" }
        val keysFromPeer =
            "SELECT ${spec.key.joinToString(",") { "p.$it" }} FROM peer.$table p LEFT JOIN main.$table m ON $matches " +
                "WHERE ($filter) AND (m.rowid IS NULL OR $changed)"
        val deleted =
            if (hasAncestor) {
                val peerMatch = spec.key.joinToString(" AND ") { "p.$it IS a.$it" }
                " UNION SELECT ${spec.key.joinToString(",") { "a.$it" }} FROM ancestor.$table a " +
                    "LEFT JOIN peer.$table p ON $peerMatch WHERE (${filter.replace("p.", "a.")}) AND p.rowid IS NULL"
            } else {
                ""
            }
        val where = spec.key.joinToString(" AND ") { "$it IS ?" }
        val update = spec.all.filterNot { it in spec.key }.joinToString(",") { "$it=excluded.$it" }
        val onConflict = if (update.isEmpty()) "DO NOTHING" else "DO UPDATE SET $update"
        val upsert = "INSERT INTO main.$table ($names) VALUES (${spec.all.joinToString(",") { "?" }}) ON CONFLICT ($keys) $onConflict"
        db.query(keysFromPeer + deleted).forEach { key ->
            fun row(schema: String) = db.query("SELECT $names FROM $schema.$table WHERE $where", key).singleOrNull()

            fun relevant(row: List<String?>?) = row?.let { values -> projectionIndexes.map(values::get) }
            val local = row("main")
            val remote = row("peer")
            val before = if (hasAncestor) row("ancestor") else null
            val localValue = relevant(local)
            val remoteValue = relevant(remote)
            val priorValue = relevant(before)
            val usePeer =
                when {
                    localValue == remoteValue -> false
                    hasAncestor && remoteValue == priorValue -> false
                    hasAncestor && localValue == priorValue -> true
                    !hasAncestor && local == null -> true
                    !hasAncestor && remote == null -> false
                    else ->
                        choices.preferPeer(
                            "$table:$key",
                            rowDescription(description, spec, local ?: remote.orEmpty()),
                            localValue.orEmpty(),
                            remoteValue.orEmpty(),
                        )
                }
            if (usePeer && remote == null) db.execute("DELETE FROM main.$table WHERE $where", key)
            if (usePeer && remote != null) db.execute(upsert, remote)
        }
        if (table == "price_alerts") mergeAlertRuntime(spec, names)
    }

    /** A revision and its dependent fields are one reviewable record. */
    private fun mergeHistory(
        description: String,
        tables: List<String>,
        identity: List<String>,
    ) {
        val names = identity.joinToString(",")
        val predicate = identity.joinToString(" AND ") { "$it IS ?" }
        val head = tables.first()
        val schemaNames = if (hasAncestor) listOf("main", "peer", "ancestor") else listOf("main", "peer")
        val candidates = schemaNames.joinToString(" UNION ") { "SELECT $names FROM $it.$head" }
        db.query(candidates).forEach { key ->
            fun rows(schema: String) =
                tables.map { table ->
                    val order = columns(table).key.joinToString(",")
                    db.query("SELECT * FROM $schema.$table WHERE $predicate ORDER BY $order", key)
                }

            fun compared(rows: List<List<List<String?>>>) = rows.flatMap { table -> listOf(table.size.toString()) + table.flatten() }
            val local = rows("main")
            val peer = rows("peer")
            val before = if (hasAncestor) rows("ancestor") else tables.map { emptyList<List<String?>>() }
            val takePeer =
                when {
                    local == peer -> false
                    peer == before -> false
                    local == before -> true
                    else -> choices.preferPeer("$head:$key", description, compared(local), compared(peer))
                }
            if (takePeer) {
                tables.asReversed().forEach { db.execute("DELETE FROM main.$it WHERE $predicate", key) }
                tables.forEach { table ->
                    db.execute("INSERT INTO main.$table SELECT * FROM peer.$table WHERE $predicate", key)
                }
            }
        }
    }

    private fun mergeAlertRuntime(
        spec: Columns,
        names: String,
    ) {
        val state = spec.all.filterNot { it in alertFields }
        val exactConfig = alertFields.joinToString(" AND ") { "m.$it IS p.$it" }
        val assignments = state.joinToString(",") { "$it=excluded.$it" }
        db.execute(
            "INSERT INTO main.price_alerts ($names) SELECT ${spec.all.joinToString(",") { "p.$it" }} " +
                "FROM peer.price_alerts p JOIN main.price_alerts m ON $exactConfig WHERE 1 " +
                "ON CONFLICT(id) DO UPDATE SET $assignments " +
                "WHERE COALESCE(excluded.last_observed,0)>COALESCE(price_alerts.last_observed,0)",
        )
    }

    private fun rowDescription(
        description: String,
        spec: Columns,
        row: List<String?>,
    ): String {
        val index = listOf("label", "symbol", "key").firstNotNullOfOrNull { field -> spec.all.indexOf(field).takeIf { it >= 0 } }
        val detail = index?.let { row.getOrNull(it) }?.take(60)?.filterNot(Char::isISOControl)
        return if (detail.isNullOrBlank()) description else "$description · $detail"
    }

    private data class Columns(
        val all: List<String>,
        val key: List<String>,
    )

    private companion object {
        val manual =
            linkedMapOf(
                "owners" to "Owner",
                "accounts" to "Account",
                "portfolios" to "Portfolio",
                "portfolio_accounts" to "Portfolio account",
                "portfolio_owners" to "Portfolio owner",
                "ownership_tags" to "Ownership tag",
                "targets" to "Wallet or connection",
                "asset_coin_links" to "Coin link",
                "asset_visibility" to "Holding visibility",
                "accounting_treatments" to "Accounting treatment",
                "exchange_coin_map" to "Exchange asset mapping",
                "csv_imports" to "CSV import",
                "csv_import_rows" to "CSV import record",
                "exchange_import_batches" to "Exchange import",
                "exchange_import_sources" to "Exchange import source",
                "exchange_import_decisions" to "Exchange import decision",
                "exchange_import_events" to "Imported exchange record",
                "ledger_live_transactions" to "Imported Ledger Live transaction",
            )
        val alertFields = setOf("id", "coin_id", "symbol", "currency", "condition", "threshold", "enabled", "created_at")
        val settingsFilter =
            "p.key IN ('currency','secondary_currency','market_favorites','cost_basis_method','zero_basis_rewards','sample_data')"
        val newest =
            linkedMapOf(
                "market_metadata" to "length(excluded.name)>length(market_metadata.name) AND excluded.decimals=market_metadata.decimals",
                "solana_transactions" to
                    "excluded.quality>solana_transactions.quality OR (excluded.quality=solana_transactions.quality " +
                    "AND excluded.checksum>solana_transactions.checksum)",
                "solana_rewards" to
                    "(excluded.state='RECORDED' AND solana_rewards.state<>'RECORDED') OR " +
                    "(excluded.state=solana_rewards.state AND COALESCE(excluded.time,0)>COALESCE(solana_rewards.time,0))",
                "solana_streams" to "COALESCE(excluded.scanned_through,-1)>COALESCE(solana_streams.scanned_through,-1)",
                "solana_mints" to "excluded.checked_at>solana_mints.checked_at",
                "evm_chains" to "COALESCE(excluded.last_success,0)>COALESCE(evm_chains.last_success,0)",
                "exchange_accounts" to "COALESCE(excluded.checked_at,0)>COALESCE(exchange_accounts.checked_at,0)",
                "futures_snapshots" to "COALESCE(excluded.taken_at,0)>COALESCE(futures_snapshots.taken_at,0)",
                "exchange_rows" to "excluded.at>exchange_rows.at",
                "futures_records" to "excluded.at>futures_records.at",
                "exchange_snapshots" to
                    "CAST(json_extract(excluded.payload,'$.at') AS INTEGER)>" +
                    "CAST(json_extract(exchange_snapshots.payload,'$.at') AS INTEGER)",
            )
        val immutable =
            listOf(
                "market_assets",
                "market_provider_mappings",
                "solana_wallets",
                "solana_wallet_transactions",
                "solana_block_times",
                "solana_epoch_schedule",
                "solana_snapshot_targets",
                "solana_snapshots",
                "solana_valuation_gaps",
                "evm_recovered",
                "exchange_sync",
                "exchange_transfers",
                "futures_evidence",
                "balance_observations",
                "futures_coverage",
                "notification_history",
            )
        val bitcoinGraph =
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
                "bitcoin_graph_revisions",
                "bitcoin_graph_revision_inputs",
                "bitcoin_graph_revision_outputs",
                "bitcoin_graph_delta_scopes",
                "bitcoin_graph_delta_snapshots",
                "bitcoin_graph_facts",
                "bitcoin_graph_membership",
            )
    }
}
