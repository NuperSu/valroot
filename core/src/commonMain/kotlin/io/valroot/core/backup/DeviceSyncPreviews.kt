package io.valroot.core.backup

import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import io.valroot.core.storage.SqliteDatabase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Instant

internal fun deviceSyncLedgerPreview(
    db: SqliteDatabase,
    schema: String,
    fields: List<String?>,
    movements: List<List<String?>>,
): List<Pair<String, String>> =
    buildList {
        fields[0]?.let { add("Date" to it.syncDate()) }
        fields[2]?.let { add("Type" to it.syncWords()) }
        fields[3]?.let { add("Status" to it.syncWords()) }
        movements.take(8).forEachIndexed { index, row ->
            val suffix = if (movements.size == 1) "" else " ${index + 1}"
            row[2]?.let { add("Account$suffix" to syncLabel(db, schema, "accounts", it)) }
            add("Amount$suffix" to syncAmount(db, schema, row[3], row[4]))
            row[5]?.let { add("Role$suffix" to it.syncWords()) }
        }
        if (movements.size > 8) add("Additional movements" to (movements.size - 8).toString())
    }

internal fun deviceSyncRowPreview(
    db: SqliteDatabase,
    schema: String,
    table: String,
    columns: List<String>,
    values: List<String?>?,
): List<Pair<String, String>> {
    values ?: return emptyList()
    val row = columns.zip(values).toMap()
    val fields =
        row.mapNotNull { (column, value) ->
            val label = previewLabels[column] ?: return@mapNotNull null
            if (column == "value" && table != "application_settings") return@mapNotNull null
            label to
                when {
                    value == null -> "None"
                    column in setOf("account_id", "account", "parent_id") -> syncLabel(db, schema, "accounts", value)
                    column == "owner_id" -> syncLabel(db, schema, "owners", value)
                    column == "portfolio_id" -> syncLabel(db, schema, "portfolios", value)
                    column in setOf("asset_id", "from_asset", "to_asset", "match_asset") -> syncAsset(db, schema, value).first
                    column in setOf("enabled", "shown") -> if (value == "1") "Yes" else "No"
                    column in setOf("created_at", "imported_at", "at") -> value.syncDate()
                    column in setOf("kind", "role", "match_kind", "result", "condition", "key") -> value.syncWords()
                    else -> value.syncPreviewText()
                }
        }
    if (table != "exchange_rows" && table != "futures_records") return fields
    val sourceDetails =
        row["payload"]?.takeIf { it.length <= 32_768 }?.let { payload ->
            runCatching { Json.parseToJsonElement(payload) as? JsonObject }.getOrNull()
        }
    return fields +
        listOfNotNull(
            (sourceDetails?.get("status") as? JsonPrimitive)?.content?.let { "Status" to it.syncWords() },
            (sourceDetails?.get("amount") as? JsonPrimitive)?.content?.let { "Amount" to it.syncPreviewText() },
        )
}

internal fun deviceSyncHistoryPreview(
    db: SqliteDatabase,
    schema: String,
    table: String,
    columns: List<String>,
    rows: List<List<List<String?>>>,
): List<Pair<String, String>> {
    val latest = rows.first().lastOrNull() ?: return listOf("Record" to "Removed")
    val preview = deviceSyncRowPreview(db, schema, table, columns, latest)
    if (table != "overlay_revisions") return preview
    val (activity, revision) = latest
    val activityInfo =
        db
            .query(
                "SELECT occurred, kind FROM $schema.ledger_activities WHERE id=? ORDER BY revision DESC LIMIT 1",
                listOf(activity),
            ).singleOrNull()
    val amounts = rows.getOrNull(1).orEmpty().filter { it[1] == revision }
    return buildList {
        activityInfo?.get(0)?.let { add("Date" to it.syncDate()) }
        activityInfo?.get(1)?.let { add("Original type" to it.syncWords()) }
        addAll(preview)
        amounts.take(8).forEachIndexed { index, amount ->
            add("Amount ${index + 1}" to syncAmount(db, schema, amount[3], amount[4]))
        }
        if (amounts.size > 8) add("Additional movements" to (amounts.size - 8).toString())
    }
}

private fun syncLabel(
    db: SqliteDatabase,
    schema: String,
    table: String,
    id: String,
): String = (db.query("SELECT label FROM $schema.$table WHERE id=?", listOf(id)).singleOrNull()?.single() ?: id).syncPreviewText()

private fun syncAsset(
    db: SqliteDatabase,
    schema: String,
    id: String,
): Pair<String, Int?> {
    val meta =
        db
            .query(
                "SELECT symbol, decimals FROM $schema.market_metadata WHERE asset_id=? ORDER BY effective_at DESC LIMIT 1",
                listOf(id),
            ).singleOrNull()
    return (meta?.get(0) ?: id).syncPreviewText() to meta?.get(1)?.toIntOrNull()
}

private fun syncAmount(
    db: SqliteDatabase,
    schema: String,
    asset: String?,
    units: String?,
): String {
    if (asset == null || units == null) return "Unknown"
    val (symbol, decimals) = syncAsset(db, schema, asset)
    val quantity =
        units.takeIf { it.length <= 128 }?.let { value ->
            decimals?.takeIf { it in 0..64 }?.let { scale ->
                runCatching { ExactDecimal(ExactInteger.parse(value), scale).toString() }.getOrNull()
            }
        }
    return if (quantity == null) "${units.syncPreviewText()} atomic units of $symbol" else "$quantity $symbol"
}

private fun String.syncWords() = lowercase().replace('_', ' ').replaceFirstChar(Char::uppercaseChar).syncPreviewText()

private fun String.syncDate() = toLongOrNull()?.let(Instant::fromEpochMilliseconds)?.toString() ?: syncPreviewText()

private fun String.syncPreviewText(): String =
    filterNot { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }
        .let { if (it.length <= 96) it else it.take(95) + "…" }

private val previewLabels =
    mapOf(
        "account" to "Account",
        "account_id" to "Account",
        "asset_id" to "Asset",
        "at" to "Date",
        "coin_id" to "Coin",
        "condition" to "Condition",
        "created_at" to "Created",
        "currency" to "Currency",
        "enabled" to "Enabled",
        "exchange" to "Exchange",
        "file_name" to "File",
        "imported_at" to "Imported",
        "key" to "Setting",
        "kind" to "Type",
        "label" to "Name",
        "match_asset" to "Asset condition",
        "match_kind" to "Type condition",
        "network" to "Network",
        "note" to "Note",
        "owner_id" to "Owner",
        "parent_id" to "Parent account",
        "portfolio_id" to "Portfolio",
        "priority" to "Priority",
        "result" to "Classification",
        "role" to "Role",
        "shown" to "Shown",
        "stream" to "History",
        "symbol" to "Symbol",
        "tag" to "Tag",
        "threshold" to "Threshold",
        "value" to "Value",
    )
