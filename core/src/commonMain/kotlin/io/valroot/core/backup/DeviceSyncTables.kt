package io.valroot.core.backup

import io.valroot.core.storage.SqliteDatabase

/** Table-specific reconciliation for ownership, imports, refresh state and provider data. */
internal class DeviceSyncTables(
    private val db: SqliteDatabase,
    private val choices: DeviceSyncChoices,
    private val hasAncestor: Boolean,
) {
    val affectedExchangeSources = mutableMapOf<String, MutableSet<String>>()

    fun merge() {
        applyRecords("exchange_rows", "Exchange source record", fieldsToCompare = setOf("at", "payload"))
        applyRecords("futures_records", "Futures source record")
        manual.forEach { (table, label) -> applyRecords(table, label) }
        mergeHistory("Transaction correction", listOf("overlay_revisions", "overlay_amounts"), listOf("activity_id"))
        mergeHistory("Accounting classification rule", listOf("classification_rules"), listOf("id"))
        mergeHistory("Duplicate decision", listOf("duplicate_decisions"), listOf("first_id", "second_id"))
        mergeHistory("Transfer link", listOf("link_decisions"), listOf("first_id", "second_id"))
        applyRecords("application_settings", "Preference", settingsFilter)
        applyRecords("price_alerts", "Price alert", fieldsToCompare = alertFields)
        newest.forEach { (table, condition) -> union(table, condition) }
        immutable.forEach { table -> union(table) }
        mergeDeviceSyncBitcoinGraph(db)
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
            val merged =
                when {
                    localValue == remoteValue -> local
                    hasAncestor && remoteValue == priorValue -> local
                    hasAncestor && localValue == priorValue -> remote
                    !hasAncestor && local == null -> remote
                    !hasAncestor && remote == null -> local
                    hasAncestor && table == "application_settings" && key.single() == "market_favorites" ->
                        mergeFavorites(spec, key.single()!!, local, remote, before)
                    table in labeledRecords && local != null && remote != null && before != null ->
                        mergeLabeledRecord(table, key, description, spec, local, remote, before)
                    choices.preferPeer(
                        "$table:$key",
                        rowDescription(description, spec, local ?: remote.orEmpty()),
                        localValue.orEmpty(),
                        remoteValue.orEmpty(),
                        deviceSyncRowPreview(db, "main", table, spec.all, local),
                        deviceSyncRowPreview(db, "peer", table, spec.all, remote),
                    ) -> remote
                    else -> local
                }
            if (table == "exchange_rows" && local != remote) {
                val sources = affectedExchangeSources.getOrPut(key.first()!!) { mutableSetOf() }
                val sourceIndex = spec.all.indexOf("source")
                local?.get(sourceIndex)?.let(sources::add)
                remote?.get(sourceIndex)?.let(sources::add)
            }
            if (merged == null && local != null) db.execute("DELETE FROM main.$table WHERE $where", key)
            if (merged != null && merged != local) db.execute(upsert, merged)
        }
        if (table == "price_alerts") mergeAlertRuntime(spec, names)
    }

    /** A display name is independent; assertions about account hierarchy or target identity stay together. */
    private fun mergeLabeledRecord(
        table: String,
        key: List<String?>,
        description: String,
        spec: Columns,
        local: List<String?>,
        remote: List<String?>,
        before: List<String?>,
    ): List<String?> {
        val label = spec.all.indexOf("label")
        val other = spec.all.indices.filter { it != label && spec.all[it] !in spec.key }
        return local.toMutableList().also { result ->
            listOf("Name" to listOf(label), labeledRecords.getValue(table) to other).forEach { (section, indexes) ->
                val here = indexes.map(local::get)
                val there = indexes.map(remote::get)
                val prior = indexes.map(before::get)
                val usePeer =
                    when {
                        here == there || there == prior -> false
                        here == prior -> true
                        else -> {
                            val fields = indexes.map(spec.all::get)
                            choices.preferPeer(
                                "$table:$key:$section",
                                "${rowDescription(description, spec, local)} · $section",
                                here,
                                there,
                                deviceSyncRowPreview(db, "main", table, fields, here),
                                deviceSyncRowPreview(db, "peer", table, fields, there),
                            )
                        }
                    }
                if (usePeer) indexes.forEach { result[it] = remote[it] }
            }
        }
    }

    /** A missing favorite setting is the empty set; reconcile each asset's membership against the ancestor. */
    private fun mergeFavorites(
        spec: Columns,
        key: String,
        local: List<String?>?,
        remote: List<String?>?,
        before: List<String?>?,
    ): List<String?>? {
        val valueIndex = spec.all.indexOf("value")

        fun assets(row: List<String?>?) =
            row
                ?.get(valueIndex)
                ?.lineSequence()
                ?.filter(String::isNotBlank)
                ?.toSet()
                .orEmpty()

        val previous = assets(before)
        val here = assets(local)
        val there = assets(remote)
        val combined = (previous intersect here intersect there) + (here - previous) + (there - previous)
        return combined.takeIf { it.isNotEmpty() }?.let {
            val value = combined.sorted().joinToString("\n")
            spec.all.map { column -> if (column == "key") key else value }
        }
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
                    else ->
                        choices.preferPeer(
                            "$head:$key",
                            description,
                            compared(local),
                            compared(peer),
                            deviceSyncHistoryPreview(db, "main", head, columns(head).all, local),
                            deviceSyncHistoryPreview(db, "peer", head, columns(head).all, peer),
                        )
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
        val labeledRecords = mapOf("accounts" to "Ownership", "portfolios" to "Currency", "targets" to "Connection")
        val settingsFilter =
            "p.key IN ('currency','secondary_currency','market_favorites','cost_basis_method','zero_basis_rewards','sample_data') " +
                "OR p.key GLOB 'archive_root:*' OR p.key GLOB 'archived_target:*'"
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
    }
}
