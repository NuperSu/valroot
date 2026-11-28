package io.valroot.core.futures.imports

import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.imports.ExportReport
import io.valroot.core.exchange.imports.ImportCell
import io.valroot.core.exchange.imports.ImportOffset
import io.valroot.core.exchange.imports.ImportTime
import io.valroot.core.exchange.imports.ImportValues
import io.valroot.core.futures.FuturesProduct
import io.valroot.core.futures.FuturesRecord
import io.valroot.core.futures.FuturesSide
import io.valroot.core.model.ExactDecimal
import io.valroot.core.storage.sha256
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * One export row being read into futures records: its cells by header name, its time zone, whether its workbook counts
 * days from 1904, and [rowKey], the identity of a row without an exchange ID (its report, a digest of its cells and how
 * many identical rows came before it).
 */
internal class FuturesCells(
    val report: ExportReport,
    private val cells: List<String>,
    private val offset: ImportOffset?,
    val rowKey: String,
    private val date1904: Boolean = false,
    private val seen: MutableMap<String, Int> = mutableMapOf(),
) {
    /**
     * How many rows read before this one in the same file gave the identity [key]; each call counts this row, so a
     * reader calls it once per identity.
     */
    fun occurrenceOf(key: String): Int = (seen[key] ?: 0).also { seen[key] = it + 1 }

    val venue: ExchangeKind get() = report.exchange

    fun has(name: String) = name in report.header

    fun text(name: String): String = cells.getOrNull(report.header.indexOf(name))?.trim().orEmpty()

    /** The first of [names] the report has. */
    fun first(vararg names: String): String = names.firstOrNull(::has) ?: names.first()

    /**
     * A number cell, tolerating thousands separators and a unit after it (`1,250.5 USDT`); null when blank or a dash.
     * Text that is no number fails.
     */
    fun decimal(name: String): ExactDecimal? {
        val text = text(name).replace(",", "")
        if (text.isEmpty() || text == "-" || text == "--") return null
        val number = LEADING_NUMBER.find(text)?.value ?: throw IllegalArgumentException("\"$text\" in $name is not a number")
        return ImportValues.decimal(number, name)
    }

    /**
     * The time of [name]: at the column's own offset, else the row's. A cell that is a plain day number is an Excel
     * serial date. Null when the cell is blank or no offset is known.
     */
    fun time(name: String): Long? {
        val text = text(name)
        if (text.isEmpty() || text == "--") return null
        val zone = ImportTime.columnOffset(name) ?: offset ?: return null
        return ImportTime.millis(ImportCell(text, serialDate = SERIAL.matches(text)), zone, date1904)
    }

    /** The row as `{"header": "cell"}`, the evidence a futures record keeps. */
    val raw: String
        get() = JsonObject(report.header.mapIndexed { i, name -> name to JsonPrimitive(cells.getOrNull(i).orEmpty()) }.toMap()).toString()

    private companion object {
        val LEADING_NUMBER = Regex("""^[+-]?(\d+(\.\d*)?|\.\d+)([eE][+-]?\d{1,3})?""")
        val SERIAL = Regex("""\d{5}(\.\d+)?""")
    }
}

/**
 * Futures records from export rows: Binance futures statement rows, Bybit derivatives reports and Unified log rows, and
 * MEXC futures reports. Rows are read from their cells alone, so rows saved by earlier imports can be read again.
 */
internal object FuturesImports {
    /**
     * The version of how futures rows are read into records. Change it whenever a change gives saved rows other keys
     * or values, so rows earlier imports read are read again ([io.valroot.core.exchange.imports.ExchangeImportService]).
     */
    const val READING = "1"

    private val readers: Map<String, (FuturesCells) -> List<FuturesRecord>> =
        BinanceFuturesRows.readers + BybitFuturesRows.readers + MexcFuturesRows.readers

    /** Whether rows of [reportId] can become futures records. */
    fun reads(reportId: String): Boolean = reportId in readers

    /**
     * The records of each of [rows] (the cells of rows of [report], in file order) at [offset], or the file name's
     * offset; [date1904] when the workbook counts days from 1904. A row nothing can be read from, or whose time is not
     * known, gives no records.
     */
    fun read(
        report: ExportReport,
        rows: List<List<String>>,
        offset: ImportOffset?,
        fileName: String? = null,
        date1904: Boolean = false,
    ): List<List<FuturesRecord>> {
        val reader = readers[report.id] ?: return rows.map { emptyList() }
        val zone = offset ?: fileName?.let(ImportTime::nameOffset)
        val digests = mutableMapOf<String, Int>()
        val seen = mutableMapOf<String, Int>()
        return rows.map { cells ->
            val digest = sha256(cells.joinToString("\u0001") { it.trim() }).take(24)
            val occurrence = digests[digest] ?: 0
            digests[digest] = occurrence + 1
            try {
                reader(FuturesCells(report, cells, zone, "row:${report.id}:$digest:$occurrence", date1904, seen))
            } catch (_: IllegalArgumentException) {
                emptyList()
            }
        }
    }

    /** Linear contracts settle in a dollar coin; the rest are inverse, settled in their base coin. */
    fun product(settlement: String): String = if (settlement.uppercase() in DOLLARS) FuturesProduct.LINEAR else FuturesProduct.INVERSE

    /** The side a direction names (`Open Long`, `Close Short`, `long`); null for plain buys and sells. */
    fun side(direction: String): FuturesSide? =
        when {
            direction.contains("long", ignoreCase = true) -> FuturesSide.LONG
            direction.contains("short", ignoreCase = true) -> FuturesSide.SHORT
            else -> null
        }

    /** A decimal written without trailing zeros, so the same amount gives the same key whatever its precision. */
    fun plain(value: ExactDecimal?): String = value?.toString()?.let { if ('.' in it) it.trimEnd('0').trimEnd('.') else it }.orEmpty()

    val ZERO = ExactDecimal.parse("0")

    fun negate(value: ExactDecimal) = ZERO - value

    private val DOLLARS = setOf("USDT", "USDC", "USD", "BUSD", "FDUSD", "USDE")
}
