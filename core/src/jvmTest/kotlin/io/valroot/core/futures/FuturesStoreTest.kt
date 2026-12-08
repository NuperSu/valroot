package io.valroot.core.futures

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.model.AccountId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.core.storage.SqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FuturesStoreTest {
    private val account = AccountId("exchange-bybit")
    private val other = AccountId("exchange-mexc")

    private fun app(db: BundledSqliteDatabase = BundledSqliteDatabase(":memory:")) = PortfolioApplication(db) { T0 }

    @Test
    fun cursorPagesPreserveTimestampAndKeyTiesAcrossAccountsInBothDirections() {
        val db = BundledSqliteDatabase(":memory:")
        val plans = mutableListOf<String>()
        val observed =
            object : SqliteDatabase by db {
                override fun query(
                    sql: String,
                    arguments: List<String?>,
                ): List<List<String?>> {
                    if (sql.startsWith("SELECT account, payload FROM futures_records")) {
                        plans += db.query("EXPLAIN QUERY PLAN $sql", arguments).map { it.last().orEmpty() }
                    }
                    return db.query(sql, arguments)
                }
            }
        val repository = FuturesRepository(observed)
        val accounts = listOf(account, other, AccountId("third"))
        db.transaction {
            accounts.forEach { owner ->
                repository.save(
                    owner,
                    "file:test",
                    (0 until 205).map { index ->
                        fill("key-${index.toString().padStart(3, '0')}").copy(atMillis = (index / 4).toLong())
                    },
                )
            }
        }
        listOf(false, true).forEach { oldestFirst ->
            val expected = repository.records(accounts, FuturesRecordKind.FILL, oldestFirst = oldestFirst)
            val actual = mutableListOf<Pair<AccountId, FuturesRecord>>()
            var after: FuturesRecordCursor? = null
            do {
                val page =
                    repository.records(
                        accounts,
                        FuturesRecordKind.FILL,
                        limit = 17,
                        oldestFirst = oldestFirst,
                        after = after,
                    )
                actual += page
                after = page.lastOrNull()?.let { (owner, record) -> FuturesRecordCursor(record.atMillis, record.key, owner) }
            } while (page.size == 17)
            assertEquals(expected, actual)
            assertEquals(615, actual.size)
        }
        assertTrue(plans.isNotEmpty())
        assertTrue(plans.none { it.contains("TEMP B-TREE") }, plans.joinToString("\n"))
        db.close()
    }

    private fun fill(
        key: String,
        price: String = "100",
        raw: String = "{}",
    ) = FuturesFill(
        ExchangeKind.BYBIT,
        FuturesProduct.LINEAR,
        "BTCUSDT",
        key,
        T0,
        "Buy",
        FuturesSide.LONG,
        ExactDecimal.parse(price),
        ExactDecimal.parse("0.5"),
        fee = ExactDecimal.parse("-0.1"),
        feeAsset = "USDT",
        orderId = "o1",
        raw = raw,
    )

    private fun cash(
        key: String,
        kind: FuturesCashKind,
        amount: String,
        ledger: Boolean = true,
        asset: String = "USDT",
        at: Long = T0,
        origin: String = "api",
        instrument: String = "BTCUSDT",
    ) = FuturesCash(
        ExchangeKind.BYBIT,
        FuturesProduct.LINEAR,
        instrument,
        key,
        at,
        kind,
        asset,
        ExactDecimal.parse(amount),
        ledger,
        kind.name,
        "{}",
        origin,
    )

    @Test
    fun aChangeTwoReportsDescribeCountsOnceAndRepeatsWithinOneReportAllCount() {
        val app = app()
        app.futures.save(
            account,
            FuturesSource.file("b1"),
            listOf(
                cash("row:capital:0", FuturesCashKind.FUNDING, "-0.4", origin = "mexc.futures.capital"),
                cash("row:capital:1", FuturesCashKind.FUNDING, "-0.4", origin = "mexc.futures.capital"),
                cash("row:statement:0", FuturesCashKind.FUNDING, "-0.4", at = T0 + 500, origin = "mexc.statement"),
            ),
        )
        val pnl = app.futures.pnl(listOf(account)).single()
        assertEquals(ExactDecimal.parse("-0.8"), pnl.net)
        assertEquals(1, pnl.uncounted)
    }

    @Test
    fun oneChangeWrittenAtTwoPrecisionsCountsOnce() {
        val app = app()
        app.futures.save(account, FuturesSource.API, listOf(cash("log:api", FuturesCashKind.FUNDING, "2.0", origin = "bybit.api.log")))
        app.futures.save(
            account,
            FuturesSource.file("b1"),
            listOf(cash("log:file", FuturesCashKind.FUNDING, "2.00", origin = "bybit.derivatives.0")),
        )
        assertEquals(
            0,
            ExactDecimal.parse("2").compareTo(
                app.futures
                    .pnl(listOf(account))
                    .single()
                    .net,
            ),
        )
    }

    @Test
    fun equalChangesOfDifferentContractsBothCountAndAStatementWithoutContractsMatchesThem() {
        val app = app()
        app.futures.save(
            account,
            FuturesSource.file("b1"),
            listOf(
                cash("row:btc", FuturesCashKind.FUNDING, "2", origin = "mexc.futures.capital"),
                cash("row:eth", FuturesCashKind.FUNDING, "2", origin = "mexc.futures.capital", instrument = "ETHUSDT"),
                cash("row:statement:0", FuturesCashKind.FUNDING, "2", origin = "mexc.statement", instrument = ""),
                cash("row:statement:1", FuturesCashKind.FUNDING, "2", origin = "mexc.statement", instrument = ""),
            ),
        )
        val pnl = app.futures.pnl(listOf(account)).single()
        assertEquals(0, ExactDecimal.parse("4").compareTo(pnl.net))
        assertEquals(2, pnl.uncounted)

        app.futures.save(
            account,
            FuturesSource.file("b1"),
            listOf(cash("row:statement:2", FuturesCashKind.FUNDING, "2", origin = "mexc.statement", instrument = "")),
        )
        assertEquals(
            0,
            ExactDecimal.parse("6").compareTo(
                app.futures
                    .pnl(listOf(account))
                    .single()
                    .net,
            ),
            "the statement lists more",
        )
    }

    @Test
    fun equalChangesWithTheirOwnIdsOrFromUnrelatedReportsAllCount() {
        val app = app()
        app.futures.save(
            account,
            FuturesSource.API,
            listOf(
                cash("trade:1:funding", FuturesCashKind.FUNDING, "2", origin = "bybit.api.log"),
                cash("other", FuturesCashKind.FUNDING, "2", origin = "elsewhere"),
            ),
        )
        app.futures.save(
            account,
            FuturesSource.file("b1"),
            listOf(
                cash("trade:2:funding", FuturesCashKind.FUNDING, "2", origin = "bybit.derivatives.0"),
                cash("row:x", FuturesCashKind.FUNDING, "2", origin = "binance.statement"),
            ),
        )
        val pnl = app.futures.pnl(listOf(account)).single()
        assertEquals(0, ExactDecimal.parse("8").compareTo(pnl.net))
        assertEquals(0, pnl.uncounted)
    }

    @Test
    fun aRecordKnownByContentIsACopyOfOneAnotherReportGivesAnIdButNotOfOneFromItsOwnReport() {
        val app = app()
        app.futures.save(
            account,
            FuturesSource.file("b1"),
            listOf(
                cash("trade:t1:pnl", FuturesCashKind.REALIZED, "9", origin = "bybit.derivatives.0"),
                cash("log:a:pnl", FuturesCashKind.REALIZED, "9", origin = "bybit.unified"),
                cash("log:b:pnl", FuturesCashKind.REALIZED, "9", origin = "bybit.unified"),
                cash("trade:t2:pnl", FuturesCashKind.REALIZED, "9", origin = "bybit.unified"),
            ),
        )
        val pnl = app.futures.pnl(listOf(account)).single()
        // t1 and t2 are two trades; one of the Unified log's entries without an ID is t1, the other a third change.
        assertEquals(0, ExactDecimal.parse("27").compareTo(pnl.net))
        assertEquals(1, pnl.uncounted)
    }

    @Test
    fun twoRowsOfOneReportStayTwoChangesWhenTheApiConfirmsOneInEitherOrder() {
        val file =
            listOf(
                cash("trade:t1:pnl", FuturesCashKind.REALIZED, "10", origin = "bybit.derivatives.0"),
                cash("log:x:pnl", FuturesCashKind.REALIZED, "10", origin = "bybit.derivatives.0"),
            )
        val api = listOf(cash("trade:t1:pnl", FuturesCashKind.REALIZED, "10", origin = "bybit.api.log"))
        listOf(
            listOf(FuturesSource.file("b1") to file, FuturesSource.API to api),
            listOf(
                FuturesSource.API to api,
                FuturesSource.file("b1") to file,
            ),
        ).forEach { order ->
            val app = app()
            order.forEach { (source, records) -> app.futures.save(account, source, records) }
            assertEquals(
                0,
                ExactDecimal.parse("20").compareTo(
                    app.futures
                        .pnl(listOf(account))
                        .single()
                        .net,
                ),
                "$order",
            )
        }
    }

    @Test
    fun oneTradeInThreeReportsCountsOnceWhateverTheOrder() {
        val saves =
            listOf(
                FuturesSource.file("b1") to listOf(cash("trade:t1:pnl", FuturesCashKind.REALIZED, "10", origin = "bybit.derivatives.0")),
                FuturesSource.file("b2") to listOf(cash("log:a:pnl", FuturesCashKind.REALIZED, "10", origin = "bybit.unified")),
                FuturesSource.API to listOf(cash("log:b:pnl", FuturesCashKind.REALIZED, "10", origin = "bybit.api.log")),
            )
        listOf(listOf(0, 1, 2), listOf(1, 2, 0), listOf(2, 0, 1), listOf(2, 1, 0)).forEach { order ->
            val app = app()
            order.forEach {
                val (source, records) = saves[it]
                app.futures.save(account, source, records)
            }
            assertEquals(
                0,
                ExactDecimal.parse("10").compareTo(
                    app.futures
                        .pnl(listOf(account))
                        .single()
                        .net,
                ),
                "$order",
            )
        }
    }

    @Test
    fun twoRowsWithoutIdsOfOneReportStayTwoChangesWhenTheApiConfirmsOne() {
        val app = app()
        app.futures.save(
            account,
            FuturesSource.file("b1"),
            listOf(
                cash("log:x:pnl", FuturesCashKind.REALIZED, "10", origin = "bybit.derivatives.0"),
                cash("log:y:pnl", FuturesCashKind.REALIZED, "10", origin = "bybit.derivatives.0"),
            ),
        )
        app.futures.save(account, FuturesSource.API, listOf(cash("log:x:pnl", FuturesCashKind.REALIZED, "10", origin = "bybit.api.log")))
        assertEquals(
            0,
            ExactDecimal.parse("20").compareTo(
                app.futures
                    .pnl(listOf(account))
                    .single()
                    .net,
            ),
        )
    }

    @Test
    fun rowsThatSomeReportListsApartStayApartAcrossOverlappingReports() {
        val app = app()

        fun row(
            key: String,
            origin: String,
        ) = cash("log:$key:pnl", FuturesCashKind.REALIZED, "10", origin = origin)
        app.futures.save(account, FuturesSource.file("b1"), listOf(row("a", "bybit.derivatives.0"), row("b", "bybit.derivatives.0")))
        app.futures.save(account, FuturesSource.file("b2"), listOf(row("b", "bybit.unified"), row("c", "bybit.unified")))
        app.futures.save(account, FuturesSource.API, listOf(row("a", "bybit.api.log"), row("c", "bybit.api.log")))
        assertEquals(
            0,
            ExactDecimal.parse("30").compareTo(
                app.futures
                    .pnl(listOf(account))
                    .single()
                    .net,
            ),
        )
    }

    @Test
    fun copiesAreMatchedToTradeIdsAsTheReportsAllowNotFirstComeFirstServed() {
        val app = app()
        app.futures.save(
            account,
            FuturesSource.file("b1"),
            listOf(cash("trade:t1:pnl", FuturesCashKind.REALIZED, "10", origin = "bybit.derivatives.0")),
        )
        app.futures.save(
            account,
            FuturesSource.file("b2"),
            listOf(
                cash("trade:t2:pnl", FuturesCashKind.REALIZED, "10", origin = "bybit.unified"),
                cash("log:y:pnl", FuturesCashKind.REALIZED, "10", origin = "bybit.unified"),
            ),
        )
        // x could be t1 or t2, y only t1 (its report lists t2 beside it): x is t2 and y is t1.
        app.futures.save(account, FuturesSource.API, listOf(cash("log:x:pnl", FuturesCashKind.REALIZED, "10", origin = "bybit.api.log")))
        val pnl = app.futures.pnl(listOf(account)).single()
        assertEquals(0, ExactDecimal.parse("20").compareTo(pnl.net))
        assertEquals(2, pnl.uncounted)
        assertEquals(1, pnl.estimated)
    }

    @Test
    fun differentBybitTradeQuantitiesKeepOtherwiseEqualCashChangesApart() {
        val api = cash("trade:t1:pnl", FuturesCashKind.REALIZED, "10", origin = "bybit.api.log")
        val file = cash("log:TRADE:BTCUSDT:USDT:1:2:10:10:0:0:pnl", FuturesCashKind.REALIZED, "10", origin = "bybit.unified")
        val earlierEvidence =
            listOf(
                api.copy(raw = """{"type":"TRADE","qty":"-1.00"}"""),
                api.copy(key = "log:TRADE:BTCUSDT:USDT:1:1:10:10:0:0:pnl"),
            )
        earlierEvidence.forEach { first ->
            val app = app()
            app.futures.save(account, FuturesSource.API, listOf(first))
            app.futures.save(account, FuturesSource.file("b1"), listOf(file.copy(raw = """{"Type":"TRADE","Quantity":"2"}""")))
            val pnl = app.futures.pnl(listOf(account)).single()
            assertEquals(0, ExactDecimal.parse("20").compareTo(pnl.net))
            assertEquals(0, pnl.estimated)
        }
    }

    @Test
    fun aSharedTradeIdConfirmsACopyWithoutAnEstimate() {
        val app = app()
        val trade = cash("trade:t1:pnl", FuturesCashKind.REALIZED, "10", origin = "bybit.derivatives.0")
        app.futures.save(account, FuturesSource.file("b1"), listOf(trade))
        app.futures.save(account, FuturesSource.API, listOf(trade.copy(origin = "bybit.api.log")))

        val pnl = app.futures.pnl(listOf(account)).single()
        assertEquals(0, ExactDecimal.parse("10").compareTo(pnl.net))
        assertEquals(0, pnl.estimated)
    }

    @Test
    fun oneReportsRowsAndIdentifiedChangesHaveExactCountsEvenInLargeGroups() {
        val rows = List(1000) { cash("row:r$it", FuturesCashKind.FUNDING, "1", origin = "mexc.futures.capital") }
        val oneReport = FuturesMatching.changes(rows, { setOf("capital") }, { false })
        val distinctIds = FuturesMatching.changes(rows, { error("Identified rows need no report lookup") }, { true })
        assertEquals(rows, oneReport.records)
        assertTrue(oneReport.certain)
        assertEquals(rows, distinctIds.records)
        assertTrue(distinctIds.certain)
    }

    @Test
    fun aLargeGroupProvenDistinctByContractIsNotAnEstimate() {
        val rows =
            List(FuturesMatching.EXACT_LIMIT + 1) {
                cash("row:r$it", FuturesCashKind.FUNDING, "1", instrument = "contract-$it")
            }
        val matched = FuturesMatching.changes(rows, reports = { setOf(it.key) }, identified = { false })
        assertEquals(rows, matched.records)
        assertTrue(matched.certain)
    }

    @Test
    fun aLargeAmbiguousGroupMatchesItsLikelyCopyAndIsMarkedAsAnEstimate() {
        val app = app()
        val limit = FuturesMatching.EXACT_LIMIT
        app.futures.save(
            account,
            FuturesSource.file("b1"),
            (0 until limit).map { cash("row:r$it", FuturesCashKind.FUNDING, "1", origin = "mexc.futures.capital") },
        )
        app.futures.save(
            account,
            FuturesSource.file("b2"),
            listOf(cash("row:statement", FuturesCashKind.FUNDING, "1", origin = "mexc.statement")),
        )
        val pnl = app.futures.pnl(listOf(account)).single()
        assertEquals(0, ExactDecimal.parse("$limit").compareTo(pnl.net))
        assertEquals(1, pnl.possibleCopies)
        assertEquals(1, pnl.estimated)
    }

    @Test
    fun undoingAnImportShowsTheRecordAsTheRemainingSourceSaidIt() {
        val app = app()
        app.futures.save(account, FuturesSource.file("b1"), listOf(fill("exec-1", price = "1", raw = "first")))
        app.futures.save(account, FuturesSource.file("b2"), listOf(fill("exec-1", price = "3", raw = "second")))
        assertEquals(
            "second",
            app.futures
                .records(listOf(account), FuturesRecordKind.FILL)
                .single()
                .second.raw,
        )

        app.futures.unlink(FuturesSource.file("b2"))
        val kept =
            app.futures
                .records(listOf(account), FuturesRecordKind.FILL)
                .single()
                .second as FuturesFill
        assertEquals("first", kept.raw)
        assertEquals(0, ExactDecimal.parse("1").compareTo(kept.price!!))

        app.futures.save(account, FuturesSource.API, listOf(fill("exec-1", price = "2", raw = "api")))
        app.exchanges.forgetHistory(account)
        assertEquals(
            "first",
            app.futures
                .records(listOf(account), FuturesRecordKind.FILL)
                .single()
                .second.raw,
        )
    }

    @Test
    fun evidenceSavedBeforeSourcesKeptTheirOwnValuesStaysReadable() {
        val db = BundledSqliteDatabase(":memory:")
        db.execute(
            "CREATE TABLE futures_evidence (account TEXT NOT NULL, kind TEXT NOT NULL, key TEXT NOT NULL, " +
                "source TEXT NOT NULL, PRIMARY KEY(account, kind, key, source))",
        )
        val app = app(db)
        app.futures.save(account, FuturesSource.file("b1"), listOf(fill("exec-1", raw = "first")))
        db.execute("UPDATE futures_evidence SET payload=NULL")
        app.futures.save(account, FuturesSource.file("b2"), listOf(fill("exec-1", raw = "second")))

        app.futures.unlink(FuturesSource.file("b2"))
        assertEquals(
            "second",
            app.futures
                .records(listOf(account), FuturesRecordKind.FILL)
                .single()
                .second.raw,
        )
        app.futures.unlink(FuturesSource.file("b1"))
        assertEquals(0, app.futures.count(listOf(account), FuturesRecordKind.FILL))
    }

    @Test
    fun apiAndFileEvidenceForOneIdGiveOneRecordAndUndoKeepsIt() {
        val app = app()
        app.futures.save(account, FuturesSource.file("b1"), listOf(fill("exec-1", raw = "cells")))
        app.futures.save(account, FuturesSource.API, listOf(fill("exec-1", raw = "api")))
        app.futures.save(account, FuturesSource.file("b2"), listOf(fill("exec-1", raw = "cells again")))

        val records = app.futures.records(listOf(account), FuturesRecordKind.FILL)
        assertEquals(1, records.size)
        assertEquals("api", records.single().second.raw, "a file never replaces what an API read saved")
        assertEquals(listOf("api", "file:b1", "file:b2"), app.futures.sources(account, FuturesRecordKind.FILL, "exec-1"))

        app.futures.unlink(FuturesSource.file("b1"))
        assertEquals(1, app.futures.count(listOf(account), FuturesRecordKind.FILL))
        assertEquals(listOf("api", "file:b2"), app.futures.sources(account, FuturesRecordKind.FILL, "exec-1"))
    }

    @Test
    fun undoRemovesOnlyWhatTheBatchAloneHeld() {
        val app = app()
        app.futures.save(account, FuturesSource.file("b1"), listOf(fill("a"), fill("b")))
        app.futures.save(account, FuturesSource.file("b2"), listOf(fill("b")))
        app.futures.saveCoverage(account, FuturesCoverage("fills", FuturesSource.file("b1"), T0, T0, FuturesCoverageState.COMPLETE))

        app.futures.unlink(FuturesSource.file("b1"))

        assertEquals(listOf("b"), app.futures.records(listOf(account), FuturesRecordKind.FILL).map { it.second.key })
        assertTrue(app.futures.coverage(listOf(account)).isEmpty())
    }

    @Test
    fun equalRecordsWithDistinctKeysAreBothKept() {
        val app = app()
        app.futures.save(account, FuturesSource.file("b1"), listOf(fill("digest:0"), fill("digest:1")))
        app.futures.save(account, FuturesSource.file("b1"), listOf(fill("digest:0"), fill("digest:1")))
        assertEquals(2, app.futures.count(listOf(account), FuturesRecordKind.FILL))
    }

    @Test
    fun forgettingApiHistoryKeepsImportedRecords() {
        val app = app()
        app.futures.save(account, FuturesSource.API, listOf(fill("api-only"), fill("both")))
        app.futures.save(account, FuturesSource.file("b1"), listOf(fill("both")))
        app.futures.saveSnapshot(account, FuturesSource.API, snapshot())

        app.exchanges.forgetHistory(account)

        assertEquals(listOf("both"), app.futures.records(listOf(account), FuturesRecordKind.FILL).map { it.second.key })
        assertTrue(app.futures.snapshots(listOf(account)).isEmpty())
    }

    @Test
    fun aFailedReadKeepsTheLastSnapshot() {
        val app = app()
        app.futures.saveSnapshot(account, FuturesSource.API, snapshot())
        app.futures.saveSnapshotFailure(account, FuturesSource.API, T0 + 1, "Bybit refused the request")

        val saved = app.futures.snapshots(listOf(account)).single()
        assertEquals(
            "BTCUSDT",
            saved.snapshot!!
                .positions
                .single()
                .instrument,
        )
        assertEquals(ExactDecimal.parse("1000.5"), saved.snapshot.equity["USDT"])
        assertEquals("Bybit refused the request", saved.error)

        app.futures.saveSnapshot(account, FuturesSource.API, snapshot(empty = true))
        val cleared = app.futures.snapshots(listOf(account)).single()
        assertTrue(cleared.snapshot!!.positions.isEmpty())
        assertNull(cleared.error)
    }

    @Test
    fun pnlCountsOnlyLedgerRecordsAndKeepsTransfersOutOfNet() {
        val app = app()
        app.futures.save(
            account,
            FuturesSource.API,
            listOf(
                cash("r", FuturesCashKind.REALIZED, "50"),
                cash("f", FuturesCashKind.FUNDING, "-2.5"),
                cash("fee", FuturesCashKind.FEE, "-1"),
                cash("t", FuturesCashKind.TRANSFER, "500"),
                cash("closed", FuturesCashKind.REALIZED, "50", ledger = false),
                cash("old", FuturesCashKind.REALIZED, "7", at = T0 - 10 * DAY),
                cash("btc", FuturesCashKind.REALIZED, "0.01", asset = "BTC"),
            ),
        )
        app.futures.save(other, FuturesSource.API, listOf(cash("m", FuturesCashKind.REALIZED, "1000")))

        val pnl = app.futures.pnl(listOf(account), fromMillis = T0 - DAY)
        assertEquals(listOf("BTC", "USDT"), pnl.map { it.asset })
        val usdt = pnl.last()
        assertEquals(ExactDecimal.parse("46.5"), usdt.net)
        assertEquals(ExactDecimal.parse("500"), usdt.components[FuturesCashKind.TRANSFER])
        assertNull(usdt.components[FuturesCashKind.REBATE], "a kind without records is absent, not zero")
        assertEquals(1, usdt.uncounted)
        assertEquals(0, usdt.possibleCopies)
    }

    @Test
    fun backupsKeepFuturesRecordsAndOlderBackupsWithoutThemRestore() {
        val source = app()
        source.futures.save(account, FuturesSource.file("b1"), listOf(fill("exec-1")))
        source.futures.saveSnapshot(account, FuturesSource.API, snapshot())
        val password = "correct horse".toCharArray()

        val staging = BundledSqliteDatabase(":memory:")
        source.backup.restoreToStaging(staging, source.backup.export(password), password)
        val restored = app(staging)
        assertEquals(listOf("exec-1"), restored.futures.records(listOf(account), FuturesRecordKind.FILL).map { it.second.key })
        assertEquals(1, restored.futures.snapshots(listOf(account)).size)

        val olderDb = BundledSqliteDatabase(":memory:")
        val older = app(olderDb)
        listOf("futures_records", "futures_evidence", "futures_snapshots", "futures_coverage").forEach { olderDb.execute("DROP TABLE $it") }
        val archive = older.backup.export(password)
        val fresh = BundledSqliteDatabase(":memory:")
        source.backup.restoreToStaging(fresh, archive, password)
        assertEquals(0, app(fresh).futures.count(listOf(account), FuturesRecordKind.FILL))
    }

    private fun snapshot(empty: Boolean = false) =
        FuturesSnapshot(
            ExchangeKind.BYBIT,
            T0,
            complete = true,
            equity = mapOf("USDT" to ExactDecimal.parse("1000.5")),
            positions =
                if (empty) {
                    emptyList()
                } else {
                    listOf(
                        FuturesPosition(
                            FuturesProduct.LINEAR,
                            "BTCUSDT",
                            FuturesSide.LONG,
                            ExactDecimal.parse("0.5"),
                            ExactDecimal.parse("100"),
                            ExactDecimal.parse("110"),
                            ExactDecimal.parse("55"),
                            ExactDecimal.parse("5"),
                            "10",
                            null,
                            null,
                            "USDT",
                        ),
                    )
                },
            orders = emptyList(),
        )

    private companion object {
        const val T0 = 1_800_000_000_000L
        const val DAY = 86_400_000L
    }
}
