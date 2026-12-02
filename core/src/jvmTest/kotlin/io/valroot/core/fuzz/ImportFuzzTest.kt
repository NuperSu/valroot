package io.valroot.core.fuzz

import io.valroot.core.application.CsvFeeDefault
import io.valroot.core.application.CsvImport
import io.valroot.core.application.CsvImportOptions
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.exchange.imports.ExportFileReader
import io.valroot.core.exchange.imports.ExportReports
import io.valroot.core.exchange.imports.ImportBudget
import io.valroot.core.exchange.imports.ImportCell
import io.valroot.core.exchange.imports.ImportChoices
import io.valroot.core.exchange.imports.ImportLimits
import io.valroot.core.exchange.imports.ImportOffset
import io.valroot.core.exchange.imports.ImportRow
import io.valroot.core.exchange.imports.ImportTable
import io.valroot.core.imports.LedgerLive
import io.valroot.core.model.AccountId
import io.valroot.core.model.AssetId
import io.valroot.core.model.OwnerId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.storage.BundledSqliteDatabase
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import kotlin.test.Test

/**
 * Files the user picks are untrusted: a damaged or hostile export, CSV or Ledger Live file must be read or refused
 * with a message ([IllegalArgumentException]), never crash or hang the app.
 */
class ImportFuzzTest {
    private val readable: (Throwable) -> Boolean = { it is IllegalArgumentException }

    /** Values tried for a column the preview refuses: date forms, amounts, coins, pairs and kinds of row. */
    private val candidates =
        listOf(
            "2026-01-15 10:30:00",
            "2026-01-15 10:30",
            "2026-01-15T10:30:00.000Z",
            "26-01-15 10:30:00",
            "15/01/2026 10:30:00",
            "2026/01/15 10:30:00",
            "1768473000000",
            "1768473000",
            "1.5",
            "-1.5",
            "0.1BTC",
            "150USDT",
            "1",
            "0",
            "BTC",
            "USDT",
            "BTCUSDT",
            "BTC/USDT",
            "BTC_USDT",
            "BTC-USDT",
            "BUY",
            "SELL",
            "Buy",
            "Sell",
            "Deposit",
            "Withdraw",
            "Trade",
            "TRADE",
            "Transfer",
            "Completed",
            "Success",
            "SUCCESS",
            "Filled",
            "FILLED",
            "Open",
            "Close",
            "Long",
            "Short",
            "Spot",
            "Funding",
            "Unified Trading",
            "Market",
            "Limit",
            "Yes",
            "No",
            "123456",
            "ETH",
            "0xabc",
            "x",
        )

    /**
     * Rows of [header] that the preview of a supported report reads without an error where possible: each column starts
     * with its own placeholder, and a column the error message names is given the first candidate that it accepts.
     */
    private fun seedTable(
        app: PortfolioApplication,
        index: Int,
        header: List<String>,
    ): ImportTable {
        val values = header.indices.map { "v$it" }.toMutableList()

        fun table() =
            ImportTable(
                "report-$index.csv",
                "hash-$index",
                null,
                null,
                listOf(ImportRow(1, header.map { ImportCell(it) })) +
                    (2..4).map { number -> ImportRow(number, values.map { ImportCell(it) }) },
            )

        fun error() =
            app.exchangeImports
                .preview(listOf(table()), ImportChoices(offset = ImportOffset(0)))
                .tables
                .single()
                .error

        fun names(
            message: String,
            value: String,
        ) = "\"$value\"" in message || " $value " in message
        repeat(header.size * 2) {
            val message = error() ?: return table()
            val column = values.indices.firstOrNull { names(message, values[it]) } ?: return table()
            values[column] = candidates.firstOrNull { candidate ->
                values[column] = candidate
                error()?.let { !names(it, candidate) } ?: true
            } ?: "x"
        }
        return table()
    }

    private fun withApp(block: (PortfolioApplication) -> Unit) =
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 1_800_000_000_000L }
            app.snapshot()
            block(app)
        }

    private fun seedTables(app: PortfolioApplication) =
        ExportReports.all.mapIndexed { index, report -> seedTable(app, index, report.header) }

    private fun csv(table: ImportTable) =
        table.rows.joinToString("\r\n") { row -> row.cells.joinToString(",") { "\"" + it.text.replace("\"", "\"\"") + "\"" } }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            entries.forEach { (name, content) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(content)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun xlsx(): ByteArray {
        val ns = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        val workbook =
            """<?xml version="1.0"?><workbook xmlns="$ns" """ +
                """xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">""" +
                """<workbookPr date1904="0"/><sheets><sheet name="Trades" sheetId="1" r:id="rId1"/></sheets></workbook>"""
        val rels =
            """<?xml version="1.0"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""" +
                """<Relationship Id="rId1" Type="worksheet" Target="worksheets/sheet1.xml"/></Relationships>"""
        val strings = """<?xml version="1.0"?><sst xmlns="$ns"><si><t>Time</t></si><si><t>Pair</t></si><si><t>BTCUSDT</t></si></sst>"""
        val styles =
            """<?xml version="1.0"?><styleSheet xmlns="$ns"><numFmts>""" +
                """<numFmt numFmtId="164" formatCode="yyyy\-mm\-dd hh:mm:ss"/></numFmts>""" +
                """<cellXfs><xf numFmtId="0"/><xf numFmtId="164"/></cellXfs></styleSheet>"""
        val sheet =
            """<?xml version="1.0"?><worksheet xmlns="$ns"><sheetData>""" +
                """<row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c>""" +
                """<c r="C1" t="inlineStr"><is><t>Amount</t></is></c></row>""" +
                """<row r="2"><c r="A2" s="1"><v>46023.5</v></c><c r="B2" t="s"><v>2</v></c><c r="C2"><f>1+1</f><v>2</v></c></row>""" +
                "</sheetData></worksheet>"
        return zip(
            "[Content_Types].xml" to "<Types/>".toByteArray(),
            "xl/workbook.xml" to workbook.toByteArray(),
            "xl/_rels/workbook.xml.rels" to rels.toByteArray(),
            "xl/sharedStrings.xml" to strings.toByteArray(),
            "xl/styles.xml" to styles.toByteArray(),
            "xl/worksheets/sheet1.xml" to sheet.toByteArray(),
        )
    }

    @Test fun exportFilesAreReadOrRefusedWithAMessage() {
        val csvSeeds = mutableListOf<ByteArray>()
        withApp { app -> seedTables(app).filterIndexed { index, _ -> index % 4 == 0 }.forEach { csvSeeds += csv(it).toByteArray() } }
        val seeds = csvSeeds + listOf(xlsx(), zip("a.csv" to csvSeeds[0], "b.xlsx" to xlsx()))
        val limits = ImportLimits(maxFileBytes = 1024 * 1024, maxExpandedBytes = 8L * 1024 * 1024, maxRows = 5_000, maxCells = 50_000)
        Fuzzer.run(
            "export files",
            seeds,
            1_500,
            Fuzzer::mutateBytes,
            { bytes -> bytes.take(300).toByteArray().decodeToString() },
            readable,
        ) { bytes -> ExportFileReader.read("export.csv", bytes.inputStream(), ImportBudget(limits)) }
    }

    /** Mutates one cell, row or flag of a table. */
    private fun mutateTable(
        table: ImportTable,
        random: Random,
    ): ImportTable {
        if (table.rows.size < 2) return table
        val rows = table.rows.toMutableList()
        val at = 1 + random.nextInt(rows.size - 1)
        val row = rows[at]
        when (random.nextInt(6)) {
            0 -> rows.removeAt(at)
            1 -> rows.add(at, row.copy(number = row.number))
            2 -> rows[at] = row.copy(cells = row.cells.dropLast(1 + random.nextInt(maxOf(1, row.cells.size))))
            3 -> rows[at] = row.copy(cells = row.cells + ImportCell(Fuzzer.interesting.random(random)))
            else -> {
                if (row.cells.isEmpty()) return table
                val cells = row.cells.toMutableList()
                val column = random.nextInt(cells.size)
                cells[column] =
                    ImportCell(
                        if (random.nextBoolean()) Fuzzer.interesting.random(random) else Fuzzer.mutateText(cells[column].text, random),
                        formula = random.nextInt(10) == 0,
                        serialDate = random.nextInt(10) == 0,
                    )
                rows[at] = row.copy(cells = cells)
            }
        }
        return table.copy(rows = rows, date1904 = if (random.nextInt(20) == 0) !table.date1904 else table.date1904)
    }

    @Test fun exportReportsArePreviewedWithoutFailing() {
        withApp { app ->
            val seeds = seedTables(app)
            val clean =
                seeds.count {
                    app.exchangeImports
                        .preview(listOf(it), ImportChoices(offset = ImportOffset(0)))
                        .tables
                        .single()
                        .error ==
                        null
                }
            println("export preview seeds: $clean of ${seeds.size} read without an error")
            Fuzzer.run(
                "export preview",
                seeds,
                1_500,
                ::mutateTable,
                { table -> table.rows.joinToString(" | ") { row -> row.cells.joinToString(",") { it.text } }.take(600) },
                { false },
            ) { table -> app.exchangeImports.preview(listOf(table), ImportChoices(offset = ImportOffset(0))) }
        }
    }

    @Test fun csvFilesAreReadOrRefusedWithAMessage() {
        val seeds =
            listOf(
                "date,type,asset,quantity,price,currency,fee,fee_currency,notes,reference\n" +
                    "2026-01-15,buy,BTC,1,40000,USD,0.001,BTC,first,A1\n2026-01-16 10:30,sell,BTC,0.5,42000,USD,5,USD,\"a, b\",A2\n",
                "Date;Type;Asset;Quantity\r\n2026-01-15T10:00:00Z;deposit;ETH;1,5\r\n",
            )
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 1_800_000_000_000L }
            app.accounts.saveOwner(Owner(OwnerId("owner"), "Owner"))
            app.accounts.saveAccount(Account(AccountId("main"), OwnerId("owner"), "Main", AccountKind.ACCOUNT))
            val options = CsvImportOptions(AccountId("main"), AssetId("USD"), CsvFeeDefault.CURRENCY, { CsvImport.utcMillis(it) })
            // Reading a file and finding its columns runs where only a refusal is caught, so nothing else may escape.
            Fuzzer.run("csv read", seeds, 1_500, Fuzzer::mutateText, { it.take(400) }, readable) { text ->
                CsvImport.read(text).firstOrNull()?.let(CsvImport::detect)
            }
            Fuzzer.run("csv preview", seeds, 800, Fuzzer::mutateText, { it.take(400) }, readable) { text ->
                app.csv.preview("file.csv", text, options)
            }
        }
    }

    @Test fun ledgerLiveFilesAreDetectedAndReadOrRefused() {
        val header = LedgerLive.HEADER.joinToString(",")
        val seeds =
            listOf(
                "$header\n" +
                    "2026-01-01T00:00:00.000Z,confirmed,ETH,OUT,1.5,0.01,0x${"a".repeat(64)},Ethereum 1,xpub1,USD,3000,3100\n" +
                    "2026-01-02T00:00:00.000Z,confirmed,BTC,IN,0.1,0,${"b".repeat(64)},Bitcoin 1,xpub2,USD,4000,4200\n",
            )
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 1_800_000_000_000L }
            app.snapshot()
            // Detection runs on the screen's thread when a file is picked: it must never throw.
            Fuzzer.run("ledger live detect", seeds, 1_000, Fuzzer::mutateText, { it.take(400) }, { false }) { text ->
                LedgerLive.detect(text)
            }
            Fuzzer.run("ledger live preview", seeds, 1_000, Fuzzer::mutateText, { it.take(400) }, readable) { text ->
                app.ledgerLive.preview("ledger.csv", text)
            }
        }
    }
}
