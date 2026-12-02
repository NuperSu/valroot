package io.valroot.core.exchange.imports

import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.ExchangeRow
import io.valroot.core.exchange.ImportedEvents
import io.valroot.core.exchange.binance.BinanceExports
import io.valroot.core.ledger.MovementRole
import io.valroot.core.model.AccountId
import io.valroot.core.model.parseBounded
import io.valroot.core.storage.SqliteDatabase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/** The original statement cells supply the principal for receipts that only saved the derived income. */
internal class BinanceEarnSources(
    private val db: SqliteDatabase,
) {
    fun annotate(
        account: AccountId,
        rows: List<ExchangeRow>,
    ): List<ExchangeRow> {
        val internalStatuses = setOf(ImportStatus.INTERNAL.name, ImportStatus.ALREADY_IMPORTED.name)
        val saved = rows.filter { it.stream == ImportedEvents.STREAM }.associateBy { it.key }
        val legacy =
            saved.values
                .filter { it.key.startsWith("${BinanceExports.STATEMENT.id}:") }
                .mapNotNull { row ->
                    val record = ImportedEvents.parse(row.payload)
                    record.takeIf { ImportedEvents.LEGACY_EARN_INCOME in it.details }?.let { row.key to it }
                }.toMap()
        val evidence =
            db.query(
                "SELECT s.record_key, s.cells, s.time_offset, s.date1904, s.batch, s.seq, s.status FROM exchange_import_sources s " +
                    "JOIN exchange_import_batches b ON b.id=s.batch WHERE s.account=? AND s.report=? AND b.undone_at IS NULL " +
                    "AND (s.status IN (?, ?) OR ?) ORDER BY b.imported_at, b.rowid, s.seq",
                listOf(account.value, BinanceExports.STATEMENT.id) + internalStatuses + if (legacy.isEmpty()) "0" else "1",
            )
        val restored = mutableMapOf<String, ExchangeRow>()
        evidence.forEach { row ->
            val (key, raw, offset, date1904, batch) = row
            if (key == null || raw == null || key in restored) return@forEach
            val old = legacy[key]
            if (old == null && (key in saved || row[6] !in internalStatuses)) return@forEach
            val cells = Json.parseBounded(raw).jsonArray.map { it.jsonPrimitive.content }
            val record = originalEarn(cells, old, offset, date1904 == "1") ?: return@forEach
            val source = saved[key]?.source ?: "$batch:${row[5]}"
            restored[key] = ExchangeRow(ImportedEvents.STREAM, key, record.atMillis, ImportedEvents.payload(record), source)
        }
        return rows.map { row ->
            if (row.stream == ImportedEvents.STREAM) restored[row.key] ?: row else row
        } + restored.filterKeys { it !in saved }.values
    }

    private fun originalEarn(
        cells: List<String>,
        old: ImportedEvents.Stored?,
        offset: String?,
        date1904: Boolean,
    ): ImportedRecord? {
        fun cell(name: String) = cells.getOrNull(BinanceExports.STATEMENT.header.indexOf(name)).orEmpty().trim()
        val wallet = cell("Account")
        val operation = cell("Operation")
        val coin = cell("Coin")
        if (operation !in BinanceExports.EARN_OPERATIONS || wallet !in BinanceExports.SUPPORTED_WALLETS || coin.isBlank()) return null
        if (old != null &&
            (wallet != old.wallet || operation != old.details["operation"] || coin != old.legs.singleOrNull()?.coin)
        ) {
            return null
        }
        return try {
            val change = ImportValues.decimal(cell("Change"), "a saved Binance Simple Earn row")
            val at =
                old?.atMillis ?: run {
                    val zone = ImportOffset(offset?.toIntOrNull() ?: return null)
                    val time = cell("Time")
                    val serial = time.substringBefore('.').length in 4..6 && time.toDoubleOrNull() != null
                    ImportTime.millis(ImportCell(time, serialDate = serial), zone, date1904)
                }
            val details = mapOf("operation" to operation, "statement" to "1")
            val remark = cell("Remark").takeIf { it.isNotEmpty() }?.let { mapOf("remark" to it) }.orEmpty()
            ImportedRecord(
                exchange = ExchangeKind.BINANCE,
                report = BinanceExports.STATEMENT.id,
                family = ProductFamily.SPOT,
                role = EvidenceRole.PRIMARY,
                kind = RecordKind.INTERNAL_TRANSFER,
                status = RecordStatus.COMPLETED,
                atMillis = at,
                legs = listOf(RecordLeg(coin, change, MovementRole.TRANSFER)),
                uid = cell("User ID").ifEmpty { null },
                wallet = wallet,
                details = old?.details ?: (details + remark),
                source = RecordSource("", "", null, null, 0),
                cells = cells,
            )
        } catch (_: IllegalArgumentException) {
            null
        }
    }
}
