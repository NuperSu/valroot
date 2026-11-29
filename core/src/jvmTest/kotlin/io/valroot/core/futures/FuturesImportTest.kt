package io.valroot.core.futures

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.ExchangeRow
import io.valroot.core.exchange.bybit.BybitDecoder
import io.valroot.core.exchange.bybit.BybitFutures
import io.valroot.core.exchange.imports.AccountChoice
import io.valroot.core.exchange.imports.ExportCsv
import io.valroot.core.exchange.imports.ImportBudget
import io.valroot.core.exchange.imports.ImportChoices
import io.valroot.core.exchange.imports.ImportOffset
import io.valroot.core.exchange.imports.ImportStatus
import io.valroot.core.exchange.imports.ImportTable
import io.valroot.core.futures.imports.DeferredFutures
import io.valroot.core.futures.imports.FuturesImports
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
    fun bybitLogEntriesWithoutTradeIdsStayApartAndMatchTheApiLog() {
        val header =
            "Time,Currency,Contract,Type,Direction,Quantity,Position,Filled Price,Funding,Fee Paid,Cash Flow,Change," +
                "Wallet Balance,Fee Rate,Trade ID,Order ID"
        import(
            table(
                "Bybit-derivatives-log.csv",
                """
                $header
                2026-01-04 16:00:00,USDT,BTCUSDT,SETTLEMENT,--,0.1,0.1,100000,0.5,0,0,-0.5,1009.44,,,
                2026-01-04 16:00:00,USDT,ETHUSDT,SETTLEMENT,--,0.1,0.1,3000,0.5,0,0,-0.5,1008.94,,,
                2026-01-04 16:00:00,USDT,BTCUSDT,SETTLEMENT,--,0.1,0.1,100000,0.5,0,0,-0.5,1008.44,,,
                2026-01-04 17:00:00,USDT,BTCUSDT,TRADE,Sell,0.1,0,100000,0,0.06,10,9.94,1018.38,0.0006,--,
                2026-01-04 17:00:00,USDT,BTCUSDT,TRADE,Sell,0.1,0,100000,0,0.04,9.98,9.94,1028.32,0.0004,--,
                """,
            ),
            choices = ImportChoices(accounts = toBybit, offset = ImportOffset.UTC),
        )
        val pnl = app.futures.pnl(listOf(bybit)).single()
        assertEquals(0, ExactDecimal.parse("-1.5").compareTo(pnl.components.getValue(FuturesCashKind.FUNDING)))
        assertEquals(0, ExactDecimal.parse("19.98").compareTo(pnl.components.getValue(FuturesCashKind.REALIZED)))
        assertEquals(0, ExactDecimal.parse("-0.1").compareTo(pnl.components.getValue(FuturesCashKind.FEE)))
        assertEquals(2, app.futures.count(listOf(bybit), FuturesRecordKind.FILL))

        fun api(
            id: Int,
            type: String,
            symbol: String,
            hours: Int,
            cash: String,
            fee: String,
            funding: String,
            change: String,
        ) = ExchangeRow(
            BybitDecoder.LOG,
            "$id",
            jan4 + hours * hour,
            """{"id":"$id","type":"$type","category":"linear","symbol":"$symbol","currency":"USDT","change":"$change",""" +
                """"cashFlow":"$cash","funding":"$funding","fee":"$fee","tradeId":"","orderId":"","qty":"0.1",""" +
                """"transactionTime":"${jan4 + hours * hour}","side":"Sell","tradePrice":""}""",
            "",
        )
        val apiKeys =
            BybitFutures
                .logRecords(
                    listOf(
                        api(5, "TRADE", "BTCUSDT", 7, "9.98", "0.04", "0", "9.94"),
                        api(1, "SETTLEMENT", "BTCUSDT", 6, "0", "0", "-0.5", "-0.5"),
                        api(2, "SETTLEMENT", "ETHUSDT", 6, "0", "0", "-0.5", "-0.5"),
                        api(3, "SETTLEMENT", "BTCUSDT", 6, "0", "0", "-0.5", "-0.5"),
                        api(4, "TRADE", "BTCUSDT", 7, "10", "0.06", "0", "9.94"),
                    ),
                ).map { it.kind to it.key }
                .toSet()
        val fileKeys =
            FuturesRecordKind.entries
                .flatMap { kind -> app.futures.records(listOf(bybit), kind).map { kind to it.second.key } }
                .toSet()
        assertEquals(fileKeys, apiKeys, "the API's log gives the file's keys, whatever its funding sign")
    }

    @Test
    fun equalBybitLogEntriesInDifferentCurrenciesStayApart() {
        fun api(
            id: String,
            currency: String,
        ) = ExchangeRow(
            BybitDecoder.LOG,
            id,
            jan4,
            """{"id":"$id","type":"TRANSFER_IN","category":"linear","symbol":"","currency":"$currency","change":"100",""" +
                """"cashFlow":"0","funding":"0","fee":"0","tradeId":"","orderId":"","qty":"0","transactionTime":"$jan4"}""",
            "",
        )
        app.futures.save(bybit, FuturesSource.API, BybitFutures.logRecords(listOf(api("1", "USDT"), api("2", "USDC"))))
        import(
            table(
                "Bybit-derivatives-usdc.csv",
                """
                Time,Currency,Contract,Type,Direction,Quantity,Position,Filled Price,Funding,Fee Paid,Cash Flow,Change,Wallet Balance,Fee Rate,Trade ID,Order ID
                2026-01-04 10:00:00,USDC,--,TRANSFER_IN,--,0,0,0,0,0,0,100,100,,,
                """,
            ),
            choices = ImportChoices(accounts = toBybit, offset = ImportOffset.UTC),
        )
        assertEquals(listOf("USDC", "USDT"), cash(bybit).map { it.asset }.sorted())
        val usdc = cash(bybit).single { it.asset == "USDC" }
        assertEquals(2, app.futures.sources(bybit, FuturesRecordKind.CASH, usdc.key).size, "the file's row is the API's USDC entry")
    }

    @Test
    fun serialDatesOfA1904WorkbookCountFromThatDayZeroAndAgainWhenReadLater() {
        val sheet =
            table(
                "capital.xlsx",
                """
                UID,Time(UTC+04:00),Futures Trading Pair,Crypto,Fund Type,Fund Flow Type,Amount
                $mexcUid,44564.5,BTC_USDT,USDT,Closing PNL,Income,25
                """,
            )
        val workbook =
            sheet.copy(
                date1904 = true,
                rows =
                    sheet.rows.map { row ->
                        row.copy(
                            cells =
                                row.cells.map {
                                    if (it.text ==
                                        "44564.5"
                                    ) {
                                        it.copy(serialDate = true)
                                    } else {
                                        it
                                    }
                                },
                        )
                    },
            )
        val batch = import(workbook)
        // Day 44564 of a 1904 workbook is 2026-01-04; noon at UTC+4 is 08:00 UTC.
        val at = jan4 - 2 * hour
        assertEquals(listOf(at), cash(mexc).map { it.atMillis })

        app.futures.unlink(FuturesSource.file(batch))
        db.execute("UPDATE exchange_import_sources SET status='DEFERRED' WHERE status='FUTURES'")
        app.exchangeImports.rereadFutures()
        assertEquals(listOf(at), cash(mexc).map { it.atMillis })
    }

    @Test
    fun aTradeInTheDerivativesLogAndTheUnifiedLogCountsOnce() {
        import(bybitLog, choices = ImportChoices(accounts = toBybit, offset = ImportOffset.UTC))
        import(
            table(
                "Bybit-unified.csv",
                """
                Uid,Currency,Contract,Type,Direction,Quantity,Position,Filled Price,Funding,Fee Paid,Cash Flow,Change,Wallet Balance,Action,Time(UTC)
                555,USDT,BTCUSDT,TRADE,SELL,0.1,0,100000,0,0.06,10,9.94,1009.94,Close,2026-01-04 10:00:00
                """,
            ),
        )
        assertEquals(2, app.futures.count(listOf(bybit), FuturesRecordKind.FILL), "both reports' fills stay visible")
        val pnl = app.futures.pnl(listOf(bybit)).single()
        assertEquals(0, ExactDecimal.parse("9.44").compareTo(pnl.net))
        assertEquals(2, pnl.uncounted)
    }

    @Test
    fun theUnifiedExportsNegativeFeesArePaidFeesAndItsTradesMatchTheApiLog() {
        import(
            table(
                "Bybit-unified-fees.csv",
                """
                Uid,Currency,Contract,Type,Direction,Quantity,Position,Filled Price,Funding,Fee Paid,Cash Flow,Change,Wallet Balance,Action,Time(UTC)
                555,USDT,BTCUSDT,TRADE,BUY,0.002,0.002,100000,0,-0.11,0,-0.11,1000,Open,2026-01-04 10:00:00
                555,USDT,BTCUSDT,TRADE,SELL,0.002,0,101000,0,-0.111,2,1.889,1001.889,Close,2026-01-04 11:00:00
                """,
            ),
            choices = ImportChoices(accounts = toBybit),
        )

        fun check(copies: Int) {
            val pnl = app.futures.pnl(listOf(bybit)).single()
            assertEquals(0, ExactDecimal.parse("1.779").compareTo(pnl.net), "the net is the sum of the log's changes")
            assertEquals(0, ExactDecimal.parse("-0.221").compareTo(pnl.components.getValue(FuturesCashKind.FEE)))
            assertEquals(null, pnl.components[FuturesCashKind.REBATE], "a paid fee is not a rebate")
            assertEquals(copies, pnl.possibleCopies)
        }
        check(copies = 0)

        fun api(
            id: String,
            hours: Int,
            cash: String,
            fee: String,
            change: String,
        ) = ExchangeRow(
            BybitDecoder.LOG,
            id,
            jan4 + hours * hour + 250,
            """{"id":"$id","type":"TRADE","category":"linear","symbol":"BTCUSDT","currency":"USDT","change":"$change",""" +
                """"cashFlow":"$cash","funding":"0","fee":"$fee","tradeId":"$id","orderId":"","qty":"0.002",""" +
                """"transactionTime":"${jan4 + hours * hour + 250}","side":"Buy","tradePrice":"100000"}""",
            "",
        )
        app.futures.save(
            bybit,
            FuturesSource.API,
            BybitFutures.logRecords(listOf(api("a1", 0, "0", "0.11", "-0.11"), api("a2", 1, "2", "0.111", "1.889"))),
        )
        check(copies = 3)
    }

    @Test
    fun unifiedDerivativeRowsWithBlankChangeReachFuturesImportWithoutAcceptingBlankWalletChanges() {
        val unified =
            table(
                "Bybit-unified-blank-change.csv",
                """
                Uid,Currency,Contract,Type,Direction,Quantity,Position,Filled Price,Funding,Fee Paid,Cash Flow,Change,Wallet Balance,Action,Time(UTC)
                555,USDT,BTCUSDT,TRADE,BUY,0.1,0.1,100000,0,-1,0,,99,Open,2026-01-04 16:00:00
                """,
            )
        val preview = app.exchangeImports.preview(listOf(unified), ImportChoices(accounts = toBybit))
        assertEquals(mapOf(ImportStatus.FUTURES to 1), preview.counts)
        assertTrue(preview.canCommit, preview.blockers.toString())

        app.exchangeImports.commit(preview)
        val fee = cash(bybit).single()
        assertEquals(FuturesCashKind.FEE, fee.cashKind)
        assertEquals(ExactDecimal.parse("-1"), fee.amount)

        val invalidWalletRow =
            table(
                "Bybit-unified-invalid-wallet-change.csv",
                """
                Uid,Currency,Contract,Type,Direction,Quantity,Position,Filled Price,Funding,Fee Paid,Cash Flow,Change,Wallet Balance,Action,Time(UTC)
                555,USDT,,TRADE,BUY,1,0,1,0,0,0,,100,,2026-01-04 17:00:00
                """,
            )
        val invalidPreview = app.exchangeImports.preview(listOf(invalidWalletRow), ImportChoices(accounts = toBybit))
        assertTrue(!invalidPreview.canCommit, "A wallet row with a blank change and nonblank balance must be rejected")
    }

    @Test
    fun theOlderDerivativesLogsTypesAndInverseRowsWithoutACurrencyAreRead() {
        import(
            table(
                "Bybit-derivatives-2020.csv",
                """
                Time,Currency,Contract,Type,Direction,Quantity,Position,Filled Price,Funding,Fee Paid,Cash Flow,Change,Wallet Balance,Fee Rate,Trade ID,Order ID
                2026-01-04 10:00:00,,BTCUSD,trade,Close Short,100,0,90000,0,0.00000868,0.00116136,0.00115268,0.01,0.00075,t9,o9
                2026-01-04 12:00:00,USDT,,feeRefund,,,,,0,0,0.5,0.5,10,,,
                2026-01-04 13:00:00,USDT,,transferIn,,,,,0,0,100,100,110,,,
                2026-01-04 14:00:00,USDT,,bonusClaimed,,,,,0,0,20,20,130,,,
                2026-01-04 15:00:00,BTC,,withdraw,,,,,0,0,-0.001,-0.001,0,,,
                """,
            ),
            choices = ImportChoices(accounts = toBybit, offset = ImportOffset.UTC),
        )
        val pnl = app.futures.pnl(listOf(bybit)).associateBy { it.asset }
        assertEquals(setOf("BTC", "USDT"), pnl.keys)
        val btc = pnl.getValue("BTC")
        assertEquals(0, ExactDecimal.parse("0.00115268").compareTo(btc.net))
        assertEquals(0, ExactDecimal.parse("-0.001").compareTo(btc.components.getValue(FuturesCashKind.TRANSFER)))
        val usdt = pnl.getValue("USDT")
        assertEquals(0, ExactDecimal.parse("20.5").compareTo(usdt.components.getValue(FuturesCashKind.REBATE)))
        assertEquals(0, ExactDecimal.parse("100").compareTo(usdt.components.getValue(FuturesCashKind.TRANSFER)))
        assertEquals(null, usdt.components[FuturesCashKind.OTHER])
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
    fun mexcsStatementMatchesItsFundsLogAtTheEightPlacesItRoundsTo() {
        import(
            table(
                "Futures-Futures Capital Flow.csv",
                """
                UID,Time(UTC+04:00),Futures Trading Pair,Crypto,Fund Type,Fund Flow Type,Amount
                $mexcUid,2026-01-04 14:00:00,BTCUSDT,USDT,CLOSE_POSITION,Inflow,16.470432467532467532
                $mexcUid,2026-01-04 14:00:00,BTCUSDT,MX,FEE,Outflow,0.2187735758284472
                $mexcUid,2026-01-04 15:00:00,BTCUSDT,USDT,FUNDING,Inflow,0.123456785
                """,
            ),
            table(
                "Futures-Futures Statement.csv",
                """
                UID,Creation Time(UTC+04:00),Crypto,Transaction Type,Direction,Quantity
                $mexcUid,2026-01-04 14:00:00,USDT,Closing PNL,Inflow,16.47043247
                $mexcUid,2026-01-04 14:00:00,MX,Trading Fee,Outflow,0.21877358
                $mexcUid,2026-01-04 15:00:00,USDT,Funding Fee,Inflow,0.12345679
                """,
            ),
        )
        val pnl = app.futures.pnl(listOf(mexc)).associateBy { it.asset }
        val usdt = pnl.getValue("USDT")
        assertEquals(0, ExactDecimal.parse("16.470432467532467532").compareTo(usdt.components.getValue(FuturesCashKind.REALIZED)))
        assertEquals(0, ExactDecimal.parse("0.123456785").compareTo(usdt.components.getValue(FuturesCashKind.FUNDING)))
        assertEquals(null, usdt.components[FuturesCashKind.OTHER], "a closed position's result is a realized result")
        assertEquals(2, usdt.possibleCopies)
        assertEquals(0, ExactDecimal.parse("-0.2187735758284472").compareTo(pnl.getValue("MX").net), "the fee counts once")
    }

    private val capitalHeader = "UID,Time(UTC+04:00),Futures Trading Pair,Crypto,Fund Type,Fund Flow Type,Amount"

    @Test
    fun unequalMexcFundsLogRowsOfSeparateImportsStayApartWhereTheyRoundAlike() {
        import(table("capital-1.csv", "$capitalHeader\n$mexcUid,2026-01-04 15:00:00,BTCUSDT,USDT,FUNDING,Inflow,0.123456781"))
        import(table("capital-2.csv", "$capitalHeader\n$mexcUid,2026-01-04 15:00:00,BTCUSDT,USDT,FUNDING,Inflow,0.123456782"))

        val pnl = app.futures.pnl(listOf(mexc)).single()
        assertEquals(0, ExactDecimal.parse("0.246913563").compareTo(pnl.net))
        assertEquals(0, pnl.possibleCopies)
    }

    @Test
    fun aMexcStatementPaddedWithZerosCountsAtItsFundsLogAmount() {
        import(
            table("capital.csv", "$capitalHeader\n$mexcUid,2026-01-04 15:00:00,BTCUSDT,USDT,FUNDING,Inflow,0.123456785"),
            table(
                "statement.csv",
                "UID,Creation Time(UTC+04:00),Crypto,Transaction Type,Direction,Quantity\n" +
                    "$mexcUid,2026-01-04 15:00:00,USDT,Funding Fee,Inflow,0.12345679000",
            ),
        )
        val pnl = app.futures.pnl(listOf(mexc)).single()
        assertEquals("0.123456785", pnl.net.toString())
        assertEquals(1, pnl.possibleCopies)
    }

    @Test
    fun bybitLogFeesWithoutAChangeOrFittingBothSignsReadAsTheirReportWritesThem() {
        import(
            table(
                "Bybit-unified-signs.csv",
                """
                Uid,Currency,Contract,Type,Direction,Quantity,Position,Filled Price,Funding,Fee Paid,Cash Flow,Change,Wallet Balance,Action,Time(UTC)
                555,USDT,ETHUSDT,TRADE,BUY,0.1,0.1,3000,1,-1,0,0,999,Open,2026-01-04 11:00:00
                """,
            ),
            choices = ImportChoices(accounts = toBybit),
        )
        import(
            table(
                "Bybit-derivatives-signs.csv",
                """
                Time,Currency,Contract,Type,Direction,Quantity,Position,Filled Price,Funding,Fee Paid,Cash Flow,Change,Wallet Balance,Fee Rate,Trade ID,Order ID
                2026-01-04 12:00:00,USDT,SOLUSDT,TRADE,Buy,1,1,100,0,0.5,0,,998.5,0.0005,t7,o7
                2026-01-04 16:00:00,USDT,SOLUSDT,SETTLEMENT,--,1,1,100,0.2,0,0,,998.7,,,
                """,
            ),
            choices = ImportChoices(accounts = toBybit, offset = ImportOffset.UTC),
        )
        val unifiedWithoutChange =
            io.valroot.core.futures.imports.BybitFuturesRows
                .logRecords(
                    io.valroot.core.futures.imports.BybitLogLine(
                        "TRADE",
                        FuturesProduct.LINEAR,
                        "BTCUSDT",
                        "USDT",
                        jan4,
                        ExactDecimal.parse("0.1"),
                        null,
                        ExactDecimal.parse("0"),
                        ExactDecimal.parse("-1"),
                        ExactDecimal.parse("0"),
                        "",
                        "",
                        "Buy",
                        null,
                        null,
                        0,
                        "",
                        "bybit.unified",
                    ),
                ).filterIsInstance<FuturesCash>()
                .single()
        assertEquals(FuturesCashKind.FEE, unifiedWithoutChange.cashKind, "without a change, the Unified log's negative fee is paid")
        assertEquals(0, ExactDecimal.parse("-1").compareTo(unifiedWithoutChange.amount))

        val pnl = app.futures.pnl(listOf(bybit)).single()
        assertEquals(0, ExactDecimal.parse("-1.5").compareTo(pnl.components.getValue(FuturesCashKind.FEE)), "paid fees, not rebates")
        assertEquals(null, pnl.components[FuturesCashKind.REBATE])
        assertEquals(
            0,
            ExactDecimal.parse("0.8").compareTo(pnl.components.getValue(FuturesCashKind.FUNDING)),
            "the Unified log's funding as written, the derivatives log's negated",
        )
    }

    @Test
    fun bybitBonusTransfersAreTransfersAndBonusesAndFeeRefundsAreRebates() {
        fun api(
            id: Int,
            type: String,
            change: String,
        ) = ExchangeRow(
            BybitDecoder.LOG,
            "$id",
            jan4 + id * hour,
            """{"id":"$id","type":"$type","category":"linear","symbol":"","currency":"USDT","change":"$change",""" +
                """"cashFlow":"$change","funding":"0","fee":"0","tradeId":"","orderId":"","qty":"0","transactionTime":"${jan4 + id * hour}"}""",
            "",
        )
        val rows =
            listOf(
                api(1, "BONUS_TRANSFER_IN", "3"),
                api(2, "BONUS_TRANSFER_OUT", "-1"),
                api(3, "BONUS", "5"),
                api(4, "BONUS_RECOLLECT", "-2"),
                api(5, "FEE_REFUND", "0.5"),
            )
        app.futures.save(bybit, FuturesSource.API, BybitFutures.logRecords(rows))

        val pnl = app.futures.pnl(listOf(bybit)).single()
        assertEquals(0, ExactDecimal.parse("2").compareTo(pnl.components.getValue(FuturesCashKind.TRANSFER)))
        assertEquals(0, ExactDecimal.parse("3.5").compareTo(pnl.components.getValue(FuturesCashKind.REBATE)))
        assertEquals(0, ExactDecimal.parse("3.5").compareTo(pnl.net), "bonus transfers leave the net unchanged")
    }

    @Test
    fun rereadingAnImportReplacesRecordsSavedUnderAnEarlierReadingsKeys() {
        import(
            table(
                "Bybit-derivatives-transfer.csv",
                """
                Time,Currency,Contract,Type,Direction,Quantity,Position,Filled Price,Funding,Fee Paid,Cash Flow,Change,Wallet Balance,Fee Rate,Trade ID,Order ID
                2026-01-04 10:00:00,USDT,BTCUSDT,TRADE,Sell,0.1,0,100000,0,0.06,10,9.94,1009.94,0.0006,t1,o1
                2026-01-04 13:00:00,USDT,,transferIn,,,,,0,0,100,100,1109.94,,,
                """,
            ),
            choices = ImportChoices(accounts = toBybit, offset = ImportOffset.UTC),
        )
        app.futures.save(
            bybit,
            FuturesSource.API,
            cash(bybit).filter { it.key == "trade:t1:pnl" }.map { it.copy(origin = "bybit.api.log") },
        )
        // The saved state of an earlier reading, which named the type without its word break.
        listOf("futures_records", "futures_evidence").forEach { table ->
            db.execute(
                "UPDATE $table SET key=replace(key, 'TRANSFER_IN', 'TRANSFERIN'), payload=replace(payload, 'TRANSFER_IN', 'TRANSFERIN')",
            )
        }

        repeat(2) { app.exchangeImports.rereadFutures() }

        val transfers = cash(bybit).filter { it.cashKind == FuturesCashKind.TRANSFER }
        assertEquals(listOf("TRANSFER_IN"), transfers.map { it.key.split(':')[1] })
        assertEquals(2, app.futures.sources(bybit, FuturesRecordKind.CASH, "trade:t1:pnl").size, "the API's evidence stays")
        assertEquals(
            0,
            ExactDecimal.parse("9.94").compareTo(
                app.futures
                    .pnl(listOf(bybit))
                    .single()
                    .net,
            ),
        )
    }

    @Test
    fun rowsAnEarlierReadingReadAreReadAgainOnceAndRowsNotReadYetWaitToBeAdded() {
        val logHeader =
            "Time,Currency,Contract,Type,Direction,Quantity,Position,Filled Price,Funding,Fee Paid,Cash Flow,Change,Wallet Balance," +
                "Fee Rate,Trade ID,Order ID"
        import(
            table("Bybit-transfers.csv", "$logHeader\n2026-01-04 13:00:00,USDT,,transferIn,,,,,0,0,100,100,100,,,"),
            choices = ImportChoices(accounts = toBybit, offset = ImportOffset.UTC),
        )
        val waiting =
            import(
                table("Bybit-funding.csv", "$logHeader\n2026-01-04 16:00:00,USDT,BTCUSDT,SETTLEMENT,--,0,0.1,100000,0.5,0,0,-0.5,99.5,,,"),
                choices = ImportChoices(accounts = toBybit, offset = ImportOffset.UTC),
            )

        // An earlier reading's saved state: a key without the type's word break, a row it could not read, and no
        // record of the reading.
        fun earlierReading() =
            listOf("futures_records", "futures_evidence").forEach { table ->
                val old = "replace(%s, 'TRANSFER_IN', 'TRANSFERIN')"
                db.execute("UPDATE $table SET key=${old.format("key")}, payload=${old.format("payload")}")
            }
        earlierReading()
        db.execute("DELETE FROM application_settings WHERE key='futures_reading'")
        app.futures.unlink(FuturesSource.file(waiting))
        db.execute("UPDATE exchange_import_sources SET status='DEFERRED' WHERE batch=?", listOf(waiting))

        fun keys() = db.query("SELECT key FROM futures_records WHERE kind='CASH'").map { it.single()!!.split(':')[1] }
        app.exchangeImports.updateFuturesReading()
        assertEquals(listOf("TRANSFER_IN"), keys())
        assertEquals(DeferredFutures(read = 1, waiting = 0), app.exchangeImports.deferredFutures(listOf(bybit)), "still to be added")

        earlierReading()
        app.exchangeImports.updateFuturesReading()
        assertEquals(listOf("TRANSFERIN"), keys(), "the current reading's rows are not read again")

        // A backup restored from before the reading changed holds no reading version.
        db.execute("DELETE FROM application_settings WHERE key='futures_reading'")
        app.exchangeImports.updateFuturesReading()
        assertEquals(listOf("TRANSFER_IN"), keys())
    }

    @Test
    fun aFirstImportRecordsThatTheCurrentReadingReadItsRows() {
        import(bybitLog, choices = ImportChoices(accounts = toBybit, offset = ImportOffset.UTC))
        assertEquals(listOf(listOf(FuturesImports.READING)), db.query("SELECT value FROM application_settings WHERE key='futures_reading'"))
    }

    @Test
    fun aDatabaseWithoutFuturesRowsIsLeftUnchanged() {
        val settings = db.query("SELECT key FROM application_settings")
        app.exchangeImports.updateFuturesReading()
        assertEquals(settings, db.query("SELECT key FROM application_settings"), "an empty staging database stays empty")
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
