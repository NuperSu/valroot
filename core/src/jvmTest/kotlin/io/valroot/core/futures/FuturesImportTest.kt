package io.valroot.core.futures

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.imports.AccountChoice
import io.valroot.core.exchange.imports.ExportCsv
import io.valroot.core.exchange.imports.ImportBudget
import io.valroot.core.exchange.imports.ImportChoices
import io.valroot.core.exchange.imports.ImportOffset
import io.valroot.core.exchange.imports.ImportStatus
import io.valroot.core.exchange.imports.ImportTable
import io.valroot.core.futures.imports.DeferredFutures
import io.valroot.core.model.AccountId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.OwnerId
import io.valroot.core.model.TrackingTargetId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.ownership.TargetIdentity
import io.valroot.core.ownership.TargetRole
import io.valroot.core.ownership.TrackingTarget
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Futures history from export files alone, with no API key: Binance, Bybit and MEXC. */
class FuturesImportTest {
    private val now = 1_800_000_000_000L
    private val binance = AccountId("binance")
    private val bybit = AccountId("bybit")
    private val mexc = AccountId("mexc")
    private val binanceUid = "123456"
    private val mexcUid = "778899"
    private val db = BundledSqliteDatabase(":memory:")
    private val app =
        PortfolioApplication(db) { now }.also { app ->
            app.accounts.saveOwner(Owner(OwnerId("owner"), "Owner"))
            listOf(
                Triple(binance, ExchangeKind.BINANCE, binanceUid),
                Triple(bybit, ExchangeKind.BYBIT, "555"),
                Triple(mexc, ExchangeKind.MEXC, mexcUid),
            ).forEach { (account, kind, uid) ->
                app.accounts.saveAccountAndTarget(
                    Account(account, OwnerId("owner"), kind.label, AccountKind.ACCOUNT),
                    TrackingTarget(
                        TrackingTargetId(account.value),
                        account,
                        TargetIdentity(kind.network, "uid", uid),
                        TargetRole.LEAF,
                        kind.label,
                    ),
                )
            }
        }

    /** 2026-01-04 10:00:00 UTC. */
    private val jan4 = 1_767_520_800_000L
    private val hour = 3_600_000L

    private fun table(
        name: String,
        csv: String,
    ) = ImportTable(name, "hash-$name-${csv.hashCode()}", null, null, ExportCsv.read(csv.trimIndent() + "\n", ImportBudget()))

    private fun import(
        vararg tables: ImportTable,
        choices: ImportChoices = ImportChoices(),
    ): String {
        val preview = app.exchangeImports.preview(tables.toList(), choices)
        assertTrue(preview.canCommit, preview.blockers.toString())
        return app.exchangeImports.commit(preview).id
    }

    private fun cash(account: AccountId) =
        app.futures
            .records(listOf(account), FuturesRecordKind.CASH)
            .map { it.second as FuturesCash }
            .sortedBy { it.atMillis }

    private val statement =
        table(
            "Binance-Transaction-History-202610201950(UTC+4)_a1.zip",
            """
            User ID,Time,Account,Operation,Coin,Change,Remark
            $binanceUid,2026-01-04 14:00:00,USD-M Futures,Transfer Between Spot and UM Futures,USDT,500,
            $binanceUid,2026-01-04 15:00:00,USD-M Futures,Realized Profit and Loss,USDT,42,
            $binanceUid,2026-01-04 16:00:00,USD-M Futures,Funding Fee,USDT,-1.5,
            $binanceUid,2026-01-04 16:00:00,USD-M Futures,Fee,USDT,-0.8,
            $binanceUid,2026-01-04 17:00:00,COIN-M Futures,Realized Profit and Loss,BTC,0.001,
            $binanceUid,2026-01-04 18:00:00,Cross Margin,Margin Loan,USDT,100,
            """,
        )

    @Test
    fun binanceFuturesStatementRowsBecomeTheLedgerAndUndoRemovesOnlyTheirBatch() {
        val preview = app.exchangeImports.preview(listOf(statement))
        assertEquals(mapOf(ImportStatus.FUTURES to 5, ImportStatus.DEFERRED to 1), preview.counts)
        val first = import(statement)

        val records = cash(binance)
        assertEquals(
            listOf(
                FuturesCashKind.TRANSFER,
                FuturesCashKind.REALIZED,
                FuturesCashKind.FEE,
                FuturesCashKind.FUNDING,
                FuturesCashKind.REALIZED,
            ),
            records.sortedWith(compareBy({ it.atMillis }, { it.cashKind.name })).map { it.cashKind },
        )
        assertEquals(jan4, records.first().atMillis, "the file name's UTC+4 dates the rows")
        assertEquals(FuturesProduct.INVERSE, records.last().product)
        val (btc, usdt) = app.futures.pnl(listOf(binance))
        assertEquals(ExactDecimal.parse("0.001"), btc.net)
        assertEquals(ExactDecimal.parse("39.7"), usdt.net)
        assertEquals(ExactDecimal.parse("500"), usdt.components[FuturesCashKind.TRANSFER])

        val second = import(statement)
        assertEquals(5, cash(binance).size, "the same file adds nothing")
        app.exchangeImports.undo(first)
        assertEquals(5, cash(binance).size, "the second import still holds every record")
        app.exchangeImports.undo(second)
        assertTrue(cash(binance).isEmpty())
        assertTrue(app.futures.coverage(listOf(binance)).isEmpty())
    }

    private val bybitLog =
        table(
            "Bybit-derivatives.csv",
            """
            Time,Currency,Contract,Type,Direction,Quantity,Position,Filled Price,Funding,Fee Paid,Cash Flow,Change,Wallet Balance,Fee Rate,Trade ID,Order ID
            2026-01-04 10:00:00,USDT,BTCUSDT,TRADE,Sell,0.1,0,100000,0,0.06,10,9.94,1009.94,0.0006,t1,o1
            2026-01-04 16:00:00,USDT,BTCUSDT,SETTLEMENT,--,0,0.1,100000,0.5,0,0,-0.5,1009.44,,,
            """,
        )
    private val bybitFills =
        table(
            "Bybit-fills.csv",
            """
            Contracts,Order No,Transaction Time(UTC+0),Leverage,Direction,Order Type,Filled Type,Filled Qty,Filled Price,Order Price,Trading Fee Rate,Fees Paid,Transaction ID,Symbol Type
            BTCUSDT,o1,2026-01-04 10:00:00,10,Sell,Market,Trade,0.1,100000,0,0.0006,0.06,t1,USDT Perpetual
            """,
        )
    private val toBybit = mapOf("bybit:?" to AccountChoice.Existing(bybit))

    @Test
    fun bybitLogNeedsItsTimeZoneAndItsFillsMatchTheTradeHistoryById() {
        val unzoned = app.exchangeImports.preview(listOf(bybitLog, bybitFills), ImportChoices(accounts = toBybit))
        assertTrue(unzoned.blockers.any { it.startsWith("Choose the time zone of Bybit-derivatives.csv") }, unzoned.blockers.toString())

        import(bybitLog, bybitFills, choices = ImportChoices(accounts = toBybit, offset = ImportOffset.UTC))

        val fill =
            app.futures
                .records(listOf(bybit), FuturesRecordKind.FILL)
                .single()
                .second as FuturesFill
        assertEquals("trade:t1", fill.key)
        assertEquals(jan4, fill.atMillis)
        val pnl = app.futures.pnl(listOf(bybit)).single()
        assertEquals(ExactDecimal.parse("10"), pnl.components[FuturesCashKind.REALIZED])
        assertEquals(ExactDecimal.parse("-0.5"), pnl.components[FuturesCashKind.FUNDING])
        assertEquals(ExactDecimal.parse("9.44"), pnl.net)
    }

    @Test
    fun mexcFuturesReportsAreReadAtTheZoneTheirHeadersState() {
        import(
            table(
                "capital.csv",
                """
                UID,Time(UTC+04:00),Futures Trading Pair,Crypto,Fund Type,Fund Flow Type,Amount
                $mexcUid,2026-01-04 14:00:00,BTC_USDT,USDT,Closing PNL,Income,25
                $mexcUid,2026-01-04 15:00:00,BTC_USDT,USDT,Funding Fee,Expense,0.4
                $mexcUid,2026-01-04 15:00:00,BTC_USDT,USDT,Trading Fee,Expense,0.1
                """,
            ),
            table(
                "positions.csv",
                """
                UID,Futures,Open Time(UTC+04:00),Close Time,Margin Mode,Avg Entry Price,Avg Close Price,Direction,Closing Qty (Cont.),Fee,Realized PNL,Status
                $mexcUid,BTC_USDT,2026-01-03 14:00:00,2026-01-04 14:00:00,Cross,100000,100250,Long,10,0.1,25,Closed
                """,
            ),
        )

        assertEquals(listOf(jan4, jan4 + hour, jan4 + hour), cash(mexc).map { it.atMillis })
        assertEquals(
            ExactDecimal.parse("24.5"),
            app.futures
                .pnl(listOf(mexc))
                .single()
                .net,
        )
        val closed =
            app.futures
                .records(listOf(mexc), FuturesRecordKind.CLOSED)
                .single()
                .second as FuturesClosedPosition
        assertEquals(jan4, closed.atMillis, "the close time is read at the open time's zone")
        assertEquals(FuturesSide.LONG, closed.side)
        assertEquals("USDT", closed.asset)
    }

    @Test
    fun futuresRowsOfEarlierImportsAreReadAgainWhenTheirTimeIsKnown() {
        val binanceBatch = import(statement)
        val bybitBatch = import(bybitLog, bybitFills, choices = ImportChoices(accounts = toBybit, offset = ImportOffset.UTC))
        // As an earlier version left them: futures rows deferred, and Bybit's log saved without its time zone.
        listOf(binanceBatch, bybitBatch).forEach { app.futures.unlink(FuturesSource.file(it)) }
        db.execute("UPDATE exchange_import_sources SET status='DEFERRED' WHERE status='FUTURES'")
        db.execute(
            "UPDATE exchange_import_sources SET time_offset=NULL WHERE batch=? AND file_name=?",
            listOf(bybitBatch, "Bybit-derivatives.csv"),
        )

        val accounts = listOf(binance, bybit)
        assertEquals(DeferredFutures(read = 6, waiting = 3), app.exchangeImports.deferredFutures(accounts))
        assertEquals(DeferredFutures(read = 6, waiting = 3), app.exchangeImports.rereadFutures())

        assertEquals(5, cash(binance).size)
        assertEquals(1, app.futures.count(listOf(bybit), FuturesRecordKind.FILL), "the fills report states its zone")
        assertTrue(cash(bybit).isEmpty(), "the log without a zone waits")
        assertEquals(DeferredFutures(read = 0, waiting = 3), app.exchangeImports.rereadFutures())
        val statuses =
            app.exchangeImports
                .sources(binanceBatch)
                .groupingBy { it.status }
                .eachCount()
        assertEquals(mapOf(ImportStatus.FUTURES to 5, ImportStatus.DEFERRED to 1), statuses)
    }
}
