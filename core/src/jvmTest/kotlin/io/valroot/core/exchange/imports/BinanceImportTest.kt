package io.valroot.core.exchange.imports

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.exchange.ExchangeBalance
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.ExchangeRow
import io.valroot.core.exchange.ExchangeSnapshot
import io.valroot.core.exchange.ImportedEvents
import io.valroot.core.exchange.binance.BinanceDecoder
import io.valroot.core.ledger.ActivityStatus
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
import io.valroot.core.storage.SqliteDatabase
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class BinanceImportTest {
    private val uid = "123456"
    private val account = AccountId("binance")
    private val now = 1_800_000_000_000L

    /** 2026-01-01 12:00:00 at UTC+4, the time zone in Binance's file names. */
    private val noonUtc4 = 1_767_254_400_000L

    private fun setUp(db: SqliteDatabase): PortfolioApplication {
        val app = PortfolioApplication(db) { now }
        app.snapshot()
        app.accounts.saveOwner(Owner(OwnerId("owner"), "Owner"))
        app.accounts.saveAccountAndTarget(
            Account(account, OwnerId("owner"), "Binance", AccountKind.ACCOUNT),
            TrackingTarget(
                TrackingTargetId("binance"),
                account,
                TargetIdentity(ExchangeKind.BINANCE.network, "uid", uid),
                TargetRole.LEAF,
                "Binance",
            ),
        )
        return app
    }

    private fun apiTrade(
        id: Int,
        at: Long,
    ) = ExchangeRow(
        BinanceDecoder.TRADES,
        "BTCUSDT:$id",
        at,
        """{"symbol":"BTCUSDT","id":$id,"orderId":"9","qty":"0.1","quoteQty":"1000","commission":"0.0001","commissionAsset":"BTC",""" +
            """"isBuyer":true,"time":$at}""",
        "",
    )

    /** Saves API trades and refreshes the account's history as a refresh would, with BTC and USDT balances. */
    private fun api(
        app: PortfolioApplication,
        vararg trades: ExchangeRow,
        usdt: String? = null,
    ) {
        app.exchanges.saveRows(ExchangeKind.BINANCE, account, uid, trades.toList(), BinanceDecoder.VERSION)
        val btc =
            trades.size
                .toBigDecimal()
                .multiply("0.0999".toBigDecimal())
                .toPlainString()
        app.exchanges.applyHistory(
            ExchangeKind.BINANCE,
            account,
            uid,
            ExchangeSnapshot(
                now,
                listOf(ExchangeBalance("", "BTC", ExactDecimal.parse(btc))) +
                    listOfNotNull(usdt?.let { ExchangeBalance("", "USDT", ExactDecimal.parse(it)) }),
                pairs = mapOf("BTCUSDT" to ("BTC" to "USDT")),
            ),
        )
    }

    /** Files without a user ID go to the account the user chooses. */
    private val chosen = ImportChoices(accounts = mapOf("binance:?" to AccountChoice.Existing(account)))

    private val tradeFile = "Binance-Spot-Trade-History-202610201952(UTC+4)_412182df.zip"

    private fun table(
        name: String,
        csv: String,
    ) = ImportTable(name, "hash-$name", null, null, ExportCsv.read(csv, ImportBudget()))

    private fun fills(vararg rows: String) =
        table(
            tradeFile,
            "Order No,Time,Pair,Side,Price,Executed,Amount,Fee,AOR Conversion Pair,AOR Conversion Rate\n" + rows.joinToString("\n") + "\n",
        )

    private val fill = "9,2026-01-01 12:00:00,BTCUSDT,BUY,10000,0.1BTC,1000USDT,0.0001BTC,,"
    private val earlierFill = "8,2025-12-01 12:00:00,BTCUSDT,BUY,10000,0.1BTC,1000USDT,0.0001BTC,,"

    /** Trades and imported events; the decoder's gap and balance fills, which follow the balances, are left out. */
    private fun activities(app: PortfolioApplication) =
        app
            .snapshot(
                io.valroot.core.application
                    .ActivityFilter(account = account, limit = 500),
            ).activities
            .map { it.activity }
            .filter { it.status == ActivityStatus.CONFIRMED && ":gap:" !in it.id.value && ":balance:" !in it.id.value }

    private fun holdings(app: PortfolioApplication) =
        app.snapshot().valuations.associate {
            it.asset.value to
                it.amount.atomicUnits.toString()
        }

    @Test fun apiThenFileAndFileThenApiGiveTheSameHistory() {
        val first =
            BundledSqliteDatabase(":memory:").use { db ->
                val app = setUp(db)
                api(app, apiTrade(1, noonUtc4), apiTrade(2, noonUtc4 + 300))
                val preview = app.exchangeImports.preview(listOf(fills(fill, fill, earlierFill)), chosen)
                assertEquals(mapOf(ImportStatus.MATCHED to 2, ImportStatus.NEW to 1), preview.counts)
                assertTrue(preview.canCommit, preview.blockers.toString())
                val receipt = app.exchangeImports.commit(preview)
                assertEquals(listOf(ImportedFile(tradeFile, "hash-$tradeFile")), receipt.files)
                // Reimporting, even under another name, adds nothing.
                val again = app.exchangeImports.preview(listOf(fills(earlierFill, fill, fill).copy(file = "renamed(UTC+4).csv")), chosen)
                assertEquals(mapOf(ImportStatus.ALREADY_IMPORTED to 3), again.counts)
                activities(app).map { it.id.value }.sorted() to holdings(app)
            }
        val second =
            BundledSqliteDatabase(":memory:").use { db ->
                val app = setUp(db)
                val preview = app.exchangeImports.preview(listOf(fills(fill, fill, earlierFill)), chosen)
                assertEquals(mapOf(ImportStatus.NEW to 3), preview.counts)
                app.exchangeImports.commit(preview)
                api(app, apiTrade(1, noonUtc4), apiTrade(2, noonUtc4 + 300))
                activities(app).map { it.id.value }.sorted() to holdings(app)
            }
        assertEquals(first, second)
        // Two API trades and one imported earlier fill.
        assertEquals(3, first.first.size)
        assertEquals(2, first.first.count { it.startsWith("binance:$uid:trade:") })
    }

    /** Runs [before] once, ahead of the next write transaction it is armed for. */
    private class BeforeWrite(
        private val inner: BundledSqliteDatabase,
    ) : SqliteDatabase by inner {
        var before: (() -> Unit)? = null

        override fun <T> transaction(block: () -> T): T {
            before?.also { before = null }?.invoke()
            return inner.transaction(block)
        }

        override fun <T> readTransaction(block: () -> T): T = inner.readTransaction(block)
    }

    @Test fun anImportFromAnotherConnectionDuringARefreshIsKept() {
        val file = Files.createTempFile("valroot-exchange-race", ".sqlite")
        try {
            BundledSqliteDatabase(file.toString()).use { db ->
                val wrapped = BeforeWrite(db)
                val app = setUp(wrapped)
                api(app, apiTrade(1, noonUtc4))
                BundledSqliteDatabase(file.toString()).use { other ->
                    val importing = PortfolioApplication(other) { now }
                    val preview = importing.exchangeImports.preview(listOf(fills(earlierFill)), chosen)
                    assertEquals(mapOf(ImportStatus.NEW to 1), preview.counts)
                    // The import commits after the refresh started and before it writes.
                    wrapped.before = { importing.exchangeImports.commit(preview) }
                    app.exchanges.applyHistory(
                        ExchangeKind.BINANCE,
                        account,
                        uid,
                        ExchangeSnapshot(
                            now,
                            listOf(ExchangeBalance("", "BTC", ExactDecimal.parse("0.1998"))),
                            pairs = mapOf("BTCUSDT" to ("BTC" to "USDT")),
                        ),
                    )
                    assertEquals(null, wrapped.before)
                    assertEquals(2, activities(importing).size)
                }
                assertEquals(2, activities(app).size)
            }
        } finally {
            listOf("", "-wal", "-shm").forEach { Files.deleteIfExists(Path.of("$file$it")) }
        }
    }

    @Test fun moreIdenticalFillsThanTheApiHasWaitForADecision() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            api(app, apiTrade(1, noonUtc4), apiTrade(2, noonUtc4 + 300))
            val preview = app.exchangeImports.preview(listOf(fills(fill, fill, fill)), chosen)
            assertEquals(mapOf(ImportStatus.AMBIGUOUS to 3), preview.counts)
            val group = preview.groups.single()
            assertEquals(3, group.records)
            assertEquals(2, group.candidates)
            assertTrue(!preview.canCommit)
            assertFailsWith<IllegalArgumentException> { app.exchangeImports.commit(preview) }
            val decided =
                app.exchangeImports.preview(
                    listOf(fills(fill, fill, fill)),
                    chosen.copy(
                        decisions =
                            mapOf(
                                group.key to GroupDecision.SAME,
                            ),
                    ),
                )
            assertEquals(mapOf(ImportStatus.MATCHED to 2, ImportStatus.NEW to 1), decided.counts)
            app.exchangeImports.commit(decided)
            assertEquals(3, activities(app).size)
        }
    }

    @Test fun undoKeepsWhatTheApiSupports() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            api(app, apiTrade(1, noonUtc4))
            val receipt = app.exchangeImports.commit(app.exchangeImports.preview(listOf(fills(fill, earlierFill)), chosen))
            assertEquals(2, activities(app).size)
            val undone = app.exchangeImports.undo(receipt.id)
            assertTrue(undone.undoneAtMillis != null)
            assertEquals(listOf("binance:$uid:trade:BTCUSDT:1"), activities(app).map { it.id.value })
            assertEquals(2, app.exchangeImports.sources(receipt.id).size)
            assertFailsWith<IllegalArgumentException> { app.exchangeImports.undo(receipt.id) }
        }
    }

    @Test fun stalePreviewRollsBackChangedMatchingOutcome() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val preview = app.exchangeImports.preview(listOf(fills(fill)), chosen)
            assertEquals(mapOf(ImportStatus.NEW to 1), preview.counts)
            api(app, apiTrade(1, noonUtc4))
            assertFailsWith<ImportFileException> { app.exchangeImports.commit(preview) }
            assertTrue(app.exchangeImports.receipts().isEmpty())
            assertEquals(1, activities(app).size)
        }
    }

    @Test fun undoWorksForArchivedAccountsAndRemovesBatchDecisions() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val preview =
                app.exchangeImports.preview(
                    listOf(fills(fill)),
                    chosen.copy(decisions = mapOf("review" to GroupDecision.DISTINCT)),
                )
            val receipt = app.exchangeImports.commit(preview)
            app.accounts.archiveAccount(account)
            assertTrue(app.exchangeImports.undo(receipt.id).undoneAtMillis != null)
            assertTrue(app.exchanges.savedRows(account).none { it.stream == io.valroot.core.exchange.ImportedEvents.DECISIONS })
        }
    }

    @Test fun undoRestoresOlderActiveGroupDecision() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val files = listOf(fills(fill))
            val first =
                app.exchangeImports.commit(
                    app.exchangeImports.preview(
                        files,
                        chosen.copy(
                            decisions =
                                mapOf(
                                    "review" to GroupDecision.SAME,
                                ),
                        ),
                    ),
                )
            val second =
                app.exchangeImports.commit(
                    app.exchangeImports.preview(
                        files,
                        chosen.copy(
                            decisions =
                                mapOf(
                                    "review" to GroupDecision.DISTINCT,
                                ),
                        ),
                    ),
                )
            app.exchangeImports.undo(second.id)
            assertEquals(
                GroupDecision.SAME.name,
                app.exchanges
                    .savedRows(account)
                    .single { it.stream == io.valroot.core.exchange.ImportedEvents.DECISIONS }
                    .payload,
            )
            app.exchangeImports.undo(first.id)
            assertTrue(app.exchanges.savedRows(account).none { it.stream == io.valroot.core.exchange.ImportedEvents.DECISIONS })
        }
    }

    private val statementFile = "Binance-Transaction-History-202610201950(UTC+4)_2044b610.zip"

    @Test fun theStatementSettlesAgainstDetailedRecordsAndRecordsFuturesTransfers() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            // 2500 deposited, 1000 spent on the trade, 500 to futures and 300 back.
            api(app, apiTrade(1, noonUtc4), usdt = "1300")
            val statement =
                table(
                    statementFile,
                    """
                    User ID,Time,Account,Operation,Coin,Change,Remark
                    $uid,2026-01-01 12:00:00,Spot,Buy,BTC,0.1,
                    $uid,2026-01-01 12:00:00,Spot,Sell,USDT,-1000,
                    $uid,2026-01-01 12:00:00,Spot,Fee,BTC,-0.0001,
                    $uid,2025-11-01 10:00:00,Spot,Deposit,USDT,2500,
                    $uid,2026-01-02 10:00:00,Spot,Transfer Between Spot and Funding,USDT,-100,
                    $uid,2026-01-02 10:00:00,Funding,Transfer Between Spot and Funding,USDT,100,
                    $uid,2026-01-03 10:00:00,Spot,Transfer Between Spot and UM Futures,USDT,-500,
                    $uid,2026-01-03 10:00:00,USD-M Futures,Transfer Between Spot and UM Futures,USDT,500,
                    $uid,2026-01-04 10:00:00,USD-M Futures,Realized Profit and Loss,USDT,42,
                    $uid,2026-01-05 10:00:00,Spot,Transfer Between Spot and UM Futures,USDT,300,
                    $uid,2026-01-06 10:00:00,Spot,Asset - Transfer,USDT,1,
                    """.trimIndent() + "\n",
                )
            val deposits =
                table(
                    "Binance-Deposit-History-202610201950(UTC+4)_5be6f678.zip",
                    "Time,Coin,Network,Amount,Address,TXID,Status\n2025-11-01 09:59:30,USDT,BSC,2500,0xabc,0xdead,Completed\n",
                )
            val unread = app.exchangeImports.preview(listOf(statement, deposits), chosen)
            assertTrue("Confirm that 1 row(s) are left out" in unread.blockers, unread.blockers.toString())
            val preview = app.exchangeImports.preview(listOf(statement, deposits), chosen.copy(acknowledgeExclusions = true))
            assertTrue(preview.canCommit, preview.blockers.toString())
            assertEquals(
                mapOf(
                    // The statement's trade group and deposit settle against the API trade and the deposit history.
                    ImportStatus.MATCHED to 2,
                    // The deposit history's deposit, and the two futures transfers.
                    ImportStatus.NEW to 3,
                    ImportStatus.INTERNAL to 2,
                    // The futures wallet's transfer and result, kept as futures records.
                    ImportStatus.FUTURES to 2,
                    ImportStatus.UNRESOLVED to 1,
                ),
                preview.counts,
            )
            val flow = preview.futuresFlows.single()
            assertEquals(ExactDecimal.parse("500") to ExactDecimal.parse("300"), flow.toFutures to flow.fromFutures)
            assertEquals(ExactDecimal.parse("200"), flow.net)
            val receipt = app.exchangeImports.commit(preview)
            val savedStatementRows = app.exchangeImports.sources(receipt.id).filter { it.file == statementFile }
            assertEquals(
                statement.rows.drop(1).map {
                    it.cells.map { cell ->
                        cell.text
                    }
                },
                savedStatementRows.sortedBy { it.rows.single() }.map { it.cells },
            )
            assertEquals(flow, app.exchangeImports.futuresFlows(account).single())
            // The API trade, the deposit and the two futures transfers; the statement adds no second trade.
            assertEquals(4, activities(app).size)
            assertEquals(1, activities(app).count { it.kind == io.valroot.core.ledger.ActivityKind.TRADE })
        }
    }

    /** Binance's statement can record fills a second after their own time; they settle against those fills, not as new trades. */
    @Test fun statementRowsASecondAfterTheirFillsAreTheSameTrades() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val trades =
                fills(
                    "7,2026-01-01 12:00:00,BTCUSDT,BUY,10000,0.1BTC,1000USDT,0.0001BTC,,",
                    // Two fills of one sale at :49, recorded together by the statement at :50.
                    "8,2026-01-01 13:00:49,BTCUSDT,SELL,10000,0.05BTC,500USDT,0.5USDT,,",
                    "9,2026-01-01 13:00:49,BTCUSDT,SELL,10000,0.03BTC,300USDT,0.3USDT,,",
                )
            val statement =
                table(
                    statementFile,
                    """
                    User ID,Time,Account,Operation,Coin,Change,Remark
                    $uid,2026-01-01 12:00:00,Spot,Buy,BTC,0.1,
                    $uid,2026-01-01 12:00:00,Spot,Sell,USDT,-1000,
                    $uid,2026-01-01 12:00:00,Spot,Fee,BTC,-0.0001,
                    $uid,2026-01-01 13:00:50,Spot,Sell,BTC,-0.08,
                    $uid,2026-01-01 13:00:50,Spot,Buy,USDT,800,
                    $uid,2026-01-01 13:00:50,Spot,Fee,USDT,-0.8,
                    """.trimIndent() + "\n",
                )
            val preview = app.exchangeImports.preview(listOf(trades, statement), chosen)
            assertTrue(preview.canCommit, preview.blockers.toString())
            app.exchangeImports.commit(preview)
            // The buy and the two sale fills; the statement adds no trade of its own.
            assertEquals(3, activities(app).count { it.kind == io.valroot.core.ledger.ActivityKind.TRADE })
            assertTrue(activities(app).none { "binance.statement" in it.id.value }, activities(app).map { it.id.value }.toString())
        }
    }

    /** A statement rounds amounts to the places it prints; a fee finer than that still settles against its fill. */
    @Test fun statementRoundingWithinItsPrecisionIsNotAConflict() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val trades = fills("8,2026-01-01 13:00:49,BTCUSDT,SELL,10000,0.05BTC,500USDT,0.0027351146USDT,,")

            fun statement(fee: String) =
                table(
                    statementFile,
                    """
                    User ID,Time,Account,Operation,Coin,Change,Remark
                    $uid,2026-01-01 13:00:49,Spot,Sell,BTC,-0.05,
                    $uid,2026-01-01 13:00:49,Spot,Buy,USDT,500,
                    $uid,2026-01-01 13:00:49,Spot,Fee,USDT,$fee,
                    """.trimIndent() + "\n",
                )
            val rounded = app.exchangeImports.preview(listOf(trades, statement("-0.00273511")), chosen)
            assertEquals(null, rounded.counts[ImportStatus.CONFLICT], rounded.counts.toString())
            // A difference beyond the printed precision is still a conflict.
            val different = app.exchangeImports.preview(listOf(trades, statement("-0.00283511")), chosen)
            // The statement rows of one second are one grouped record.
            assertEquals(1, different.counts[ImportStatus.CONFLICT], different.counts.toString())
        }
    }

    /** Earn income that returns with a redemption is a reward; the principal moving back and forth moves nothing. */
    @Test fun earnRedemptionsBeyondTheSubscriptionsAreIncome() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val statement =
                table(
                    statementFile,
                    """
                    User ID,Time,Account,Operation,Coin,Change,Remark
                    $uid,2026-01-01 10:00:00,Spot,Deposit,USDT,100,
                    $uid,2026-01-02 10:00:00,Spot,Simple Earn Flexible Subscription,USDT,-100,
                    $uid,2026-01-03 10:00:00,Spot,Simple Earn Flexible Redemption,USDT,40,
                    $uid,2026-01-04 10:00:00,Spot,Simple Earn Flexible Redemption,USDT,61.5,
                    $uid,2026-01-05 10:00:00,Spot,Simple Earn Flexible Subscription,USDT,-10,
                    $uid,2026-01-05 10:00:00,Spot,Simple Earn Flexible Redemption,USDT,10,
                    $uid,2026-01-06 10:00:00,Spot,Simple Earn Locked Subscription,USDT,-20,
                    $uid,2026-02-06 10:00:00,Spot,Simple Earn Flexible Redemption,USDT,20,
                    """.trimIndent() + "\n",
                )
            val preview = app.exchangeImports.preview(listOf(statement), chosen)
            assertTrue(preview.canCommit, preview.blockers.toString())
            app.exchangeImports.commit(preview)
            val rewards = activities(app).filter { it.kind == io.valroot.core.ledger.ActivityKind.REWARD }
            // Only the 1.5 the second redemption returned beyond the 100 subscribed; the same-second pair is principal, and
            // so is a locked subscription redeemed from Flexible after it matured.
            val amounts = rewards.flatMap { r -> r.movements.map { it.amount.atomicUnits.toString() } }
            assertEquals(listOf("1500000000000000000000000000000"), amounts)
            assertEquals("101500000000000000000000000000000", holdings(app)["coin:tether"])
        }
    }

    /** Two equal trades a second apart that only the statement records are two trades; one is never the other's evidence. */
    @Test fun equalStatementOnlyTradesASecondApartStayTwoTrades() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val statement =
                table(
                    statementFile,
                    """
                    User ID,Time,Account,Operation,Coin,Change,Remark
                    $uid,2026-01-01 12:00:00,Spot,Buy,BTC,0.1,
                    $uid,2026-01-01 12:00:00,Spot,Sell,USDT,-1000,
                    $uid,2026-01-01 12:00:01,Spot,Buy,BTC,0.1,
                    $uid,2026-01-01 12:00:01,Spot,Sell,USDT,-1000,
                    """.trimIndent() + "\n",
                )
            val preview = app.exchangeImports.preview(listOf(statement), chosen)
            assertTrue(preview.canCommit, preview.blockers.toString())
            app.exchangeImports.commit(preview)
            assertEquals(2, activities(app).count { it.kind == io.valroot.core.ledger.ActivityKind.TRADE })
        }
    }

    /** A whole-number statement amount is not a rounding of a different fill: selling 1 BTC is not selling 2. */
    @Test fun aWholeNumberStatementAmountDoesNotMatchADifferentFill() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val trades = fills("8,2026-01-01 13:00:49,BTCUSDT,SELL,10000,2BTC,20000USDT,0USDT,,")
            val statement =
                table(
                    statementFile,
                    """
                    User ID,Time,Account,Operation,Coin,Change,Remark
                    $uid,2026-01-01 13:00:49,Spot,Sell,BTC,-1,
                    $uid,2026-01-01 13:00:49,Spot,Buy,USDT,20000,
                    """.trimIndent() + "\n",
                )
            val preview = app.exchangeImports.preview(listOf(trades, statement), chosen)
            assertEquals(1, preview.counts[ImportStatus.CONFLICT], preview.counts.toString())
        }
    }

    /** Earn income comes from the account's whole statement history, however it was split into files and imports. */
    @Test fun earnIncomeAcrossSplitAndRepeatedStatementsIsCountedOnce() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val header = "User ID,Time,Account,Operation,Coin,Change,Remark\n"
            val subscription = "$uid,2026-01-02 10:00:00,Spot,Simple Earn Flexible Subscription,USDT,-100,\n"
            val redemption = "$uid,2026-01-03 10:00:00,Spot,Simple Earn Flexible Redemption,USDT,101,\n"

            fun statement(
                name: String,
                vararg lines: String,
            ) = table(name, header + lines.joinToString(""))

            fun income() =
                activities(app)
                    .filter { it.kind == io.valroot.core.ledger.ActivityKind.REWARD }
                    .flatMap { r -> r.movements.map { it.amount.atomicUnits.toString() } }
            val split =
                app.exchangeImports.preview(
                    listOf(
                        statement("Binance-Transaction-History-1(UTC+4).csv", subscription),
                        statement("Binance-Transaction-History-2(UTC+4).csv", redemption),
                    ),
                    chosen,
                )
            app.exchangeImports.commit(split)
            assertEquals(listOf("1000000000000000000000000000000"), income())
            val combined = app.exchangeImports.preview(listOf(statement(statementFile, subscription, redemption)), chosen)
            app.exchangeImports.commit(combined)
            assertEquals(listOf("1000000000000000000000000000000"), income())
        }
    }

    @Test fun timesWithoutAZoneNeedAChoiceAndAccountsCanComeFromExports() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { now }
            app.snapshot()
            val noZone =
                table("trades.csv", "Order No,Time,Pair,Side,Price,Executed,Amount,Fee,AOR Conversion Pair,AOR Conversion Rate\n$fill\n")
            val preview = app.exchangeImports.preview(listOf(noZone))
            assertTrue(preview.tables.single().needsOffset)
            assertEquals(listOf("Choose the time zone of trades.csv"), preview.blockers)
            val zoned = app.exchangeImports.preview(listOf(noZone), ImportChoices(offset = ImportOffset(240)))
            val assignment = zoned.assignments.single()
            assertEquals(null, assignment.account)
            assertTrue(zoned.blockers.single().startsWith("Choose the Binance account"))
            val chosen =
                app.exchangeImports.preview(
                    listOf(noZone),
                    ImportChoices(
                        offset = ImportOffset(240),
                        accounts = mapOf(assignment.key to AccountChoice.New("Binance (exports)", uid)),
                    ),
                )
            assertTrue(chosen.canCommit, chosen.blockers.toString())
            val receipt = app.exchangeImports.commit(chosen)
            val created = receipt.accounts.single()
            assertEquals(listOf(created to uid), app.exchanges.targets(ExchangeKind.BINANCE))
            assertEquals(
                noonUtc4,
                activities(app).let { _ ->
                    app
                        .snapshot()
                        .activities
                        .single()
                        .activity.occurredAtEpochMillis
                },
            )
            // An account known only from exports gets no balance fills and no key reminder.
            assertEquals(1, app.snapshot().activities.size)
        }
    }

    @Test fun binanceDecoderCoinsSkipsDecisionRowsAndIncludesImportedCoins() {
        val imported =
            """{"report":"binance.trades","family":"SPOT","role":"PRIMARY","kind":"TRADE","status":"COMPLETED","at":$noonUtc4,""" +
                """"legs":[["DOGE","100","TRADE_LEG"],["USDT","-10","TRADE_LEG"]],"wallet":null,"namespace":null,"id":null,"details":{}}"""
        val rows =
            listOf(
                ExchangeRow(ImportedEvents.STREAM, "imp-1", noonUtc4, imported, "src-1"),
                ExchangeRow(ImportedEvents.DECISIONS, "grp-1", 0L, "KEEP_BOTH", "src-2"),
            )
        assertEquals(setOf("DOGE", "USDT"), BinanceDecoder.coins(rows, emptyMap()))
    }
}
