package io.valroot.core.exchange.bybit

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.SourceRefreshOptions
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.RequestBudget
import io.valroot.core.exchange.imports.AccountChoice
import io.valroot.core.exchange.imports.ExportCsv
import io.valroot.core.exchange.imports.ImportBudget
import io.valroot.core.exchange.imports.ImportChoices
import io.valroot.core.exchange.imports.ImportTable
import io.valroot.core.futures.FuturesCashKind
import io.valroot.core.futures.FuturesClosedPosition
import io.valroot.core.futures.FuturesCoverageState
import io.valroot.core.futures.FuturesRecordKind
import io.valroot.core.futures.FuturesSide
import io.valroot.core.futures.FuturesSource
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

/** Bybit futures from a read-only key alone, and joined with an imported file without counting anything twice. */
class BybitFuturesTest {
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L
    private val account = AccountId("bybit")
    private val uid = "1001"
    private val tradeAt = now - 2 * day
    private var clock = now

    private inner class Fake {
        val requests = mutableListOf<BybitRequest>()
        val log = mutableListOf<String>()
        val positions = mutableMapOf<String, String>()
        val orders = mutableMapOf<String, String>()
        val executions = mutableListOf<String>()
        val closed = mutableListOf<String>()
        val orderHistory = mutableListOf<String>()
        var refusePositions = false
        var failExecutions = false

        /** A category whose order history always fails. */
        var failOrders: String? = null

        /** Order history requests starting before this time fail. */
        var failOrdersBefore: Long? = null
        var pageSize = 100

        /** A page cursor whose request fails once, as a dropped connection does. */
        var failCursor: String? = null

        private fun ok(result: String) = """{"retCode":0,"retMsg":"OK","result":$result}"""

        private fun paged(
            items: List<String>,
            q: Map<String, String>,
        ): String {
            val start = q["cursor"]?.toInt() ?: 0
            if (q["cursor"] != null && q["cursor"] == failCursor) {
                failCursor = null
                throw IllegalStateException("connection reset")
            }
            val next = if (start + pageSize < items.size) "${start + pageSize}" else ""
            return ok("""{"list":[${items.drop(start).take(pageSize).joinToString(",")}],"nextPageCursor":"$next"}""")
        }

        private fun list(items: List<String>) = ok("""{"list":[${items.joinToString(",")}],"nextPageCursor":""}""")

        private fun time(
            row: String,
            field: String,
        ) = Regex("\"$field\":\"(\\d+)\"").find(row)!!.groupValues[1].toLong()

        private fun inWindow(
            rows: List<String>,
            field: String,
            q: Map<String, String>,
        ) = rows.filter { row ->
            val at = Regex("\"$field\":\"(\\d+)\"").find(row)!!.groupValues[1].toLong()
            at in q.getValue("startTime").toLong()..q.getValue("endTime").toLong() && "\"category\":\"${q["category"]}\"" in row
        }

        fun get(request: BybitRequest): String {
            requests += request
            val q = request.query.toMap()
            val scope = "${q["category"]}:${q["settleCoin"].orEmpty()}"
            return when (request.path) {
                "/v5/user/query-api" -> ok("""{"readOnly":1,"ips":[],"uta":1,"userID":1001,"expiredAt":""}""")
                "/v5/account/wallet-balance" -> ok("""{"list":[{"coin":[]}]}""")
                "/v5/asset/transfer/query-account-coins-balance" -> ok("""{"balance":[]}""")
                "/v5/asset/asset-overview" -> ok("""{"list":[]}""")
                "/v5/account/transaction-log" -> {
                    val from = q.getValue("startTime").toLong()
                    val to = q.getValue("endTime").toLong()
                    list(log.filter { Regex("\"transactionTime\":\"(\\d+)\"").find(it)!!.groupValues[1].toLong() in from..to })
                }
                "/v5/asset/fundinghistory" ->
                    if (q.getValue("createTimeFrom").toLong() * 1000 < now - 3 * 365 * day) {
                        """{"retCode":10001,"retMsg":"Can't query earlier than 3 years","result":{}}"""
                    } else {
                        list(emptyList())
                    }
                "/v5/asset/deposit/query-record", "/v5/asset/withdraw/query-record" -> ok("""{"rows":[],"nextPageCursor":""}""")
                "/v5/asset/exchange/query-convert-history" -> ok("""{"list":[]}""")
                "/v5/asset/coin/query-info" -> ok("""{"rows":[]}""")
                "/v5/position/list" ->
                    if (refusePositions) {
                        """{"retCode":10001,"retMsg":"params error","result":{}}"""
                    } else {
                        list(listOfNotNull(positions[scope]))
                    }
                "/v5/order/realtime" -> list(listOfNotNull(orders[scope]))
                "/v5/execution/list" ->
                    if (failExecutions) throw IllegalStateException("connection reset") else paged(inWindow(executions, "execTime", q), q)
                "/v5/position/closed-pnl" -> list(inWindow(closed, "updatedTime", q))
                "/v5/order/history" ->
                    if (q["category"] == failOrders || q.getValue("startTime").toLong() < (failOrdersBefore ?: Long.MIN_VALUE)) {
                        throw IllegalStateException("connection reset")
                    } else {
                        // Bybit lists cancelled orders without fills for a day.
                        paged(
                            inWindow(
                                orderHistory.filterNot { "\"Cancelled\"" in it && time(it, "updatedTime") < clock - day },
                                "updatedTime",
                                q,
                            ),
                            q,
                        )
                    }
                else -> error("Unexpected ${request.path}")
            }
        }
    }

    private fun fake() =
        Fake().apply {
            log +=
                """{"id":"1","type":"TRADE","category":"linear","symbol":"BTCUSDT","currency":"USDT","change":"9.94","cashFlow":"10",""" +
                """"funding":"0","fee":"0.06","cashBalance":"1009.94","tradeId":"t1","orderId":"o1","transactionTime":"$tradeAt",""" +
                """"qty":"0.1","side":"Sell","tradePrice":"100000"}"""
            log +=
                """{"id":"2","type":"SETTLEMENT","category":"linear","symbol":"BTCUSDT","currency":"USDT","change":"-0.5",""" +
                """"cashFlow":"0","funding":"-0.5","fee":"0","cashBalance":"1009.44","tradeId":"","orderId":"",""" +
                """"transactionTime":"${tradeAt + 6 * 3_600_000L}",""" +
                """"qty":"0.1","side":"None","tradePrice":""}"""
            positions["linear:USDT"] =
                """{"symbol":"ETHUSDT","side":"Buy","size":"2","avgPrice":"3000","markPrice":"3100","positionValue":"6200",""" +
                """"unrealisedPnl":"200","leverage":"5","liqPrice":"2500","positionIM":"1240","positionIdx":0}"""
            positions["inverse:"] =
                """{"symbol":"BTCUSD","side":"Sell","size":"100","avgPrice":"90000","markPrice":"91000","positionValue":"0.0011",""" +
                """"unrealisedPnl":"-0.00001","leverage":"2","liqPrice":"","positionIM":"0.0005","positionIdx":0}"""
            orders["linear:USDT"] =
                """{"orderId":"o9","symbol":"ETHUSDT","side":"Sell","orderType":"Limit","price":"3500","qty":"1","cumExecQty":"0",""" +
                """"orderStatus":"New","createdTime":"${now - day}","updatedTime":"${now - day}"}"""
            executions +=
                """{"symbol":"BTCUSDT","category":"linear","orderId":"o1","side":"Sell","execPrice":"100000","execQty":"0.1",""" +
                """"execFee":"0.06",""" +
                """"feeCurrency":"USDT","execId":"t1","execTime":"$tradeAt","execType":"Trade","execPnl":"10"}"""
            closed +=
                """{"symbol":"BTCUSDT","category":"linear","orderId":"o1","side":"Sell","qty":"0.1","closedSize":"0.1",""" +
                """"avgEntryPrice":"99900",""" +
                """"avgExitPrice":"100000","closedPnl":"9.94","openFee":"0.06","closeFee":"0.06","createdTime":"$tradeAt","updatedTime":"$tradeAt"}"""
        }

    private fun setUp(db: BundledSqliteDatabase = BundledSqliteDatabase(":memory:")): PortfolioApplication {
        val app = PortfolioApplication(db) { clock }
        app.accounts.saveOwner(Owner(OwnerId("owner"), "Owner"))
        app.accounts.saveAccountAndTarget(
            Account(account, OwnerId("owner"), "Bybit", AccountKind.ACCOUNT),
            TrackingTarget(
                TrackingTargetId("bybit"),
                account,
                TargetIdentity(ExchangeKind.BYBIT.network, "uid", uid),
                TargetRole.LEAF,
                "Bybit",
            ),
        )
        app.exchanges.setKey(ExchangeKind.BYBIT, account, "KEYKEYKEYKEY", "SECRETSECRETSECRET")
        return app
    }

    private fun refresh(
        app: PortfolioApplication,
        fake: Fake,
    ) = BybitConnector { _, request -> fake.get(request) }.refresh(app, SourceRefreshOptions())

    @Test
    fun aReadOnlyKeyGivesPositionsOrdersTheLedgerAndHistoryWhereTheAccountTraded() {
        val app = setUp()
        val fake = fake()
        refresh(app, fake)
        refresh(app, fake)

        val snapshot =
            app.futures
                .snapshots(listOf(account))
                .single()
                .snapshot!!
        assertEquals(
            listOf("ETHUSDT" to FuturesSide.LONG, "BTCUSD" to FuturesSide.SHORT),
            snapshot.positions.map { it.instrument to it.side },
        )
        assertEquals("USDT", snapshot.positions.first().asset)
        assertEquals("BTC", snapshot.positions.last().asset)
        assertEquals(listOf("o9"), snapshot.orders.map { it.orderId })

        val pnl = app.futures.pnl(listOf(account)).single()
        assertEquals(ExactDecimal.parse("10"), pnl.components[FuturesCashKind.REALIZED])
        assertEquals(ExactDecimal.parse("-0.06"), pnl.components[FuturesCashKind.FEE])
        assertEquals(ExactDecimal.parse("-0.5"), pnl.components[FuturesCashKind.FUNDING])
        assertEquals(ExactDecimal.parse("9.44"), pnl.net)

        assertEquals(1, app.futures.count(listOf(account), FuturesRecordKind.FILL), "the log's trade and its execution are one fill")
        val closed =
            app.futures
                .records(listOf(account), FuturesRecordKind.CLOSED)
                .single()
                .second as FuturesClosedPosition
        assertEquals(FuturesSide.LONG, closed.side)
        assertEquals(ExactDecimal.parse("0.12"), closed.fee)
        // Only the one window in which the account traded linear contracts is read, per history stream.
        assertEquals(1, fake.requests.count { it.path == "/v5/execution/list" })
        assertTrue(fake.requests.none { it.path == "/v5/execution/list" && it.query.toMap()["category"] == "inverse" })
        val coverage =
            app.futures
                .coverage(listOf(account))
                .map { it.second }
                .associateBy { it.stream }
        assertEquals(FuturesCoverageState.RETENTION, coverage.getValue(BybitFuturesSync.LEDGER).state)
        assertEquals(FuturesCoverageState.RETENTION, coverage.getValue(BybitFutures.History.EXECUTIONS.stream("linear")).state)

        val fills =
            ImportTable(
                "Bybit-fills.csv",
                "hash",
                null,
                null,
                ExportCsv.read(
                    "Contracts,Order No,Transaction Time(UTC+0),Leverage,Direction,Order Type,Filled Type,Filled Qty,Filled Price," +
                        "Order Price," +
                        "Trading Fee Rate,Fees Paid,Transaction ID,Symbol Type\n" +
                        "BTCUSDT,o1,2027-01-13 08:00:00,10,Sell,Market,Trade,0.1,100000,0,0.0006,0.06,t1,USDT Perpetual\n",
                    ImportBudget(),
                ),
            )
        val preview =
            app.exchangeImports.preview(
                listOf(fills),
                ImportChoices(accounts = mapOf("bybit:?" to AccountChoice.Existing(account))),
            )
        val batch = app.exchangeImports.commit(preview).id
        assertEquals(1, app.futures.count(listOf(account), FuturesRecordKind.FILL), "the imported fill is the API's")
        assertEquals(listOf("api", FuturesSource.file(batch)), app.futures.sources(account, FuturesRecordKind.FILL, "trade:t1"))
        assertEquals(
            ExactDecimal.parse("9.44"),
            app.futures
                .pnl(listOf(account))
                .single()
                .net,
        )
    }

    @Test
    fun aRefusedPositionsReadKeepsTheLastPositionsAndAnEmptyAnswerClearsThem() {
        val app = setUp()
        val fake = fake()
        refresh(app, fake)
        fake.refusePositions = true
        refresh(app, fake)
        val kept = app.futures.snapshots(listOf(account)).single()
        assertEquals(2, kept.snapshot!!.positions.size)
        assertTrue(kept.error!!.startsWith("Positions could not be read: params error"), kept.error)

        fake.refusePositions = false
        fake.positions.clear()
        fake.orders.clear()
        refresh(app, fake)
        val cleared = app.futures.snapshots(listOf(account)).single()
        assertTrue(cleared.snapshot!!.positions.isEmpty() && cleared.snapshot.orders.isEmpty() && cleared.error == null)
    }

    private fun execution(
        id: String,
        type: String,
    ) = """{"symbol":"BTCUSDT","category":"linear","orderId":"o1","side":"Sell","execPrice":"100000","execQty":"0.1",""" +
        """"execFee":"0","feeCurrency":"USDT","execId":"$id","execTime":"$tradeAt","execType":"$type","execPnl":"0"}"""

    @Test
    fun aPageOfFundingExecutionsIsNotTheLastPage() {
        val app = setUp()
        val fake =
            fake().apply {
                pageSize = 1
                executions.add(0, execution("f1", "Funding"))
                executions += execution("t2", "Trade")
            }
        refresh(app, fake)
        assertEquals(listOf("api"), app.futures.sources(account, FuturesRecordKind.FILL, "trade:t2"))
        assertEquals(emptyList(), app.futures.sources(account, FuturesRecordKind.FILL, "trade:f1"))
    }

    @Test
    fun recentOrderHistoryIsReadWithoutLoggedTradesAndAnInterruptedWindowResumesAtItsNextPage() {
        val app = setUp()
        val fake =
            fake().apply {
                pageSize = 1
                orderHistory +=
                    (1..3).map {
                        """{"orderId":"c$it","category":"inverse","symbol":"BTCUSD","side":"Buy","orderType":"Limit","price":"80000",""" +
                            """"qty":"100","cumExecQty":"0","orderStatus":"Cancelled","createdTime":"${now - day + it}",""" +
                            """"updatedTime":"${now - day + it}"}"""
                    }
                failCursor = "2"
            }
        refresh(app, fake)
        assertEquals(2, app.futures.count(listOf(account), FuturesRecordKind.ORDER), "the third page failed")

        fake.requests.clear()
        refresh(app, fake)
        assertEquals(3, app.futures.count(listOf(account), FuturesRecordKind.ORDER))
        val inverse = fake.requests.filter { it.path == "/v5/order/history" && it.query.toMap()["category"] == "inverse" }
        assertEquals("2", inverse.first().query.toMap()["cursor"], "the window resumes at its next page")
        assertTrue(
            inverse.all {
                it.query
                    .toMap()
                    .getValue("endTime")
                    .toLong() > now - 7 * day
            },
        )
        assertTrue(fake.requests.none { it.path == "/v5/execution/list" && it.query.toMap()["category"] == "inverse" })
    }

    @Test
    fun recentOrdersAreReadBeforeOlderHistoryCanSpendTheBudget() {
        val app = setUp()
        val fake = fake()
        refresh(app, fake)
        val paths = fake.requests.map { it.path }
        assertTrue(paths.indexOf("/v5/order/history") in 0 until paths.indexOf("/v5/account/transaction-log"), paths.toString())
        val recent =
            app.futures
                .coverage(listOf(account))
                .map { it.second }
                .filter { it.stream.startsWith(BybitRecentOrders.WEEK_STREAM) || it.stream.startsWith(BybitRecentOrders.DAY_STREAM) }
        assertEquals(4, recent.size)
        assertTrue(recent.all { it.state == FuturesCoverageState.COMPLETE && it.fromMillis in setOf(now - 7 * day, now - day) }, "$recent")
    }

    @Test
    fun aFailedHistoryReadStaysInItsCoverage() {
        val app = setUp()
        val fake = fake().apply { failExecutions = true }
        refresh(app, fake)
        refresh(app, fake)
        val fills =
            app.futures
                .coverage(listOf(account))
                .map { it.second }
                .single { it.stream == BybitFutures.History.EXECUTIONS.stream("linear") }
        assertEquals(FuturesCoverageState.GAP, fills.state)
        assertEquals("connection reset", fills.note)
    }

    @Test
    fun aWindowWhoseEndMovesWithEachRefreshIsReadToItsEndWithoutReadingAPageTwice() {
        val app = setUp()
        val from = now - 7 * day
        // Items keep arriving while the window is read with one request per refresh.
        val times = (1..12).map { from + it * 1000L }
        val requested = mutableListOf<Triple<Long, Long, String?>>()
        val read = mutableListOf<Long>()
        var to = from + 3000
        var finished: Int? = null
        var refreshes = 0
        while (finished == null && refreshes < 60) {
            refreshes++
            to += 2000
            val budget = RequestBudget<Unit>(1) { "" }
            finished =
                BybitConnector.pagedWindow(app, account, "test", from, to, budget) { start, end, cursor ->
                    budget.send(Unit)
                    requested += Triple(start, end, cursor)
                    val inside = times.filter { it in start until end }
                    val index = cursor?.toInt() ?: 0
                    inside.getOrNull(index)?.let { read += it }
                    (if (index < inside.size) 1 else 0) to (index + 1).takeIf { it < inside.size }?.toString()
                }
        }
        assertTrue(finished != null, "the window was never read to its end")
        assertTrue(refreshes > 10)
        assertEquals(times, read.sorted(), "every item once")
        assertEquals(requested.distinct(), requested, "no page requested twice")
        assertEquals("", app.exchanges.cursors(account)[BybitConnector.WINDOW_CURSOR + "test"])
    }

    private fun order(
        id: String,
        category: String,
        at: Long,
        status: String = "Cancelled",
    ) = """{"orderId":"$id","category":"$category","symbol":"BTCUSD","side":"Buy","orderType":"Limit","price":"80000",""" +
        """"qty":"100","cumExecQty":"0","orderStatus":"$status","createdTime":"$at","updatedTime":"$at"}"""

    @Test
    fun aCancellationDuringABacklogLongerThanADayIsReadBeforeItExpires() {
        val app = setUp()
        val hour = 3_600_000L
        val fake =
            fake().apply {
                pageSize = 1
                orderHistory += (1..200).map { order("b$it", "inverse", now - 3 * day + it, status = "Filled") }
            }
        refresh(app, fake)
        clock = now + 12 * hour
        fake.orderHistory += order("late", "inverse", clock - hour)
        refresh(app, fake)
        repeat(6) {
            clock += 12 * hour
            refresh(app, fake)
        }
        assertTrue(app.futures.sources(account, FuturesRecordKind.ORDER, "order:late").isNotEmpty(), "the cancellation was read in time")
        assertEquals(201, app.futures.count(listOf(account), FuturesRecordKind.ORDER))
        // Cancellations were read as they came; the backlog's oldest days count as unread, as it ended after Bybit's week.
        assertEquals(FuturesCoverageState.COMPLETE, recentCoverage(app, BybitRecentOrders.DAY_STREAM + "inverse").state)
    }

    private fun recentCoverage(
        app: PortfolioApplication,
        stream: String,
    ) = app.futures
        .coverage(listOf(account))
        .map { it.second }
        .single { it.stream == stream }

    @Test
    fun aCategoryWhoseOrdersFailLeavesTheOtherToBeRead() {
        val app = setUp()
        val fake =
            fake().apply {
                orderHistory += order("i1", "inverse", now - day)
                failOrders = "linear"
            }
        val outcome = refresh(app, fake)
        assertTrue(outcome.notes.any { "still being read" in it }, outcome.notes.toString())
        assertEquals(listOf("order:i1"), app.futures.records(listOf(account), FuturesRecordKind.ORDER).map { it.second.key })
        assertEquals(FuturesCoverageState.GAP, recentCoverage(app, BybitRecentOrders.WEEK_STREAM + "linear").state)
        assertEquals(FuturesCoverageState.COMPLETE, recentCoverage(app, BybitRecentOrders.WEEK_STREAM + "inverse").state)
    }

    @Test
    fun aFailedNewWindowDefersTheReplayAndEverySavedWindowForThatCategory() {
        val app = setUp()
        val minute = 60_000L
        val stream = BybitRecentOrders.WEEK_STREAM + "inverse"
        val windows = (1L..5L).map { (now - it * minute) to (now - (it - 1) * minute) }
        app.exchanges.saveCursor(account, "$stream:through", now.toString())
        app.exchanges.saveCursor(account, "$stream:windows", BybitRecentOrders.format(windows))
        app.exchanges.saveCursor(account, "$stream:replays", BybitRecentOrders.format(listOf((now - 2 * minute) to now)))
        clock += minute
        val fake = fake().apply { failOrders = "inverse" }
        refresh(app, fake)

        assertEquals(1, orderRequests(fake, "inverse").size)
        assertTrue(orderRequests(fake, "linear").isNotEmpty())
        assertEquals(FuturesCoverageState.GAP, recentCoverage(app, stream).state)
        val pending = BybitRecentOrders.intervals(app.exchanges.cursors(account)["$stream:windows"])
        assertTrue(windows.all { it in pending })

        fake.failOrders = null
        refresh(app, fake)
        assertTrue(BybitRecentOrders.intervals(app.exchanges.cursors(account)["$stream:windows"]).isEmpty())
    }

    @Test
    fun aLongBacklogInOneCategoryLeavesTheOtherItsShareAndIsReadOnceAcrossRefreshes() {
        val app = setUp()
        // The backlog is in inverse contracts, which the log shows no trades of, so only recent orders read them.
        val fake =
            fake().apply {
                pageSize = 1
                orderHistory += (1..100).map { order("i$it", "inverse", now - day + it, status = "Filled") }
                orderHistory += order("l1", "linear", now - day)
            }
        refresh(app, fake)
        assertTrue(app.futures.sources(account, FuturesRecordKind.ORDER, "order:l1").isNotEmpty(), "linear orders get their share")
        assertTrue(app.futures.count(listOf(account), FuturesRecordKind.ORDER) < 101)
        repeat(3) {
            clock += 60_000
            refresh(app, fake)
        }
        assertEquals(101, app.futures.count(listOf(account), FuturesRecordKind.ORDER))
        val inverse = fake.requests.filter { it.path == "/v5/order/history" && it.query.toMap()["category"] == "inverse" }
        assertEquals(inverse.distinct(), inverse, "no page is read twice while time moves on")
    }

    @Test
    fun recentOrderCoverageNamesWhatAPauseLeftUnread() {
        val app = setUp()
        val fake = fake()
        refresh(app, fake)

        clock = now + 2 * day
        refresh(app, fake)
        assertEquals(FuturesCoverageState.COMPLETE, recentCoverage(app, BybitRecentOrders.WEEK_STREAM + "linear").state)
        val cancelled = recentCoverage(app, BybitRecentOrders.DAY_STREAM + "linear")
        assertEquals(FuturesCoverageState.GAP, cancelled.state)
        assertTrue(cancelled.note.startsWith("not read from 2027-01-15 08:00 UTC to 2027-01-16 08:00 UTC"), cancelled.note)

        clock = now + 11 * day
        refresh(app, fake)
        val week = recentCoverage(app, BybitRecentOrders.WEEK_STREAM + "linear")
        assertEquals(FuturesCoverageState.GAP, week.state)
        assertTrue(week.note.startsWith("not read from 2027-01-17 08:00 UTC to 2027-01-19 08:00 UTC"), week.note)
        assertEquals(now - 7 * day, week.fromMillis)
        assertEquals(clock, week.toMillis)
    }

    @Test
    fun aWindowEntryMarkedReadResumesAfterItsEndWithoutSendingTheMarker() {
        val app = setUp()
        val from = now - 7 * day
        app.exchanges.saveCursor(account, BybitConnector.WINDOW_CURSOR + "test", "$from|${from + 5000}|#done")
        val requested = mutableListOf<Triple<Long, Long, String?>>()
        val budget = RequestBudget<Unit>(5) { "" }
        BybitConnector.pagedWindow(app, account, "test", from, from + 10_000, budget) { start, end, cursor ->
            budget.send(Unit)
            requested += Triple(start, end, cursor)
            0 to null
        }
        assertEquals(listOf<Triple<Long, Long, String?>>(Triple(from + 5000, from + 10_000, null)), requested)
    }

    @Test
    fun moreLastDayPagesThanARefreshReadsAreReadOnceAsTimeMovesOn() {
        val app = setUp()
        val hour = 3_600_000L
        val fake =
            fake().apply {
                pageSize = 1
                orderHistory += (1..100).map { order("c$it", "inverse", now - 20 * hour + it * 60_000L) }
            }
        refresh(app, fake)
        assertTrue(app.futures.count(listOf(account), FuturesRecordKind.ORDER) < 100)
        repeat(3) {
            clock += hour
            refresh(app, fake)
        }
        assertEquals(100, app.futures.count(listOf(account), FuturesRecordKind.ORDER))
        val inverse = fake.requests.filter { it.path == "/v5/order/history" && it.query.toMap()["category"] == "inverse" }
        assertEquals(inverse.distinct(), inverse, "no page is read twice")
    }

    @Test
    fun aFailedOlderWindowLeavesTheLatestDayItReadInCoverage() {
        val app = setUp()
        val fake = fake()
        refresh(app, fake)
        clock = now + 2 * day
        fake.failOrdersBefore = clock - day
        refresh(app, fake)

        val cancelled = recentCoverage(app, BybitRecentOrders.DAY_STREAM + "linear")
        assertEquals(FuturesCoverageState.GAP, cancelled.state)
        assertEquals(clock, cancelled.toMillis, "the last day was read")
        assertTrue("not read from 2027-01-15 08:00 UTC to 2027-01-16 08:00 UTC" in cancelled.note, cancelled.note)
        assertTrue("the last read failed: connection reset" in cancelled.note, cancelled.note)
        val week = recentCoverage(app, BybitRecentOrders.WEEK_STREAM + "linear")
        assertTrue("still to read from 2027-01-15 08:00 UTC to 2027-01-16 08:00 UTC" in week.note, week.note)
    }

    private fun orderRequests(
        fake: Fake,
        category: String,
    ) = fake.requests.filter { it.path == "/v5/order/history" && it.query.toMap()["category"] == category }

    @Test
    fun savedPagesProgressWhenRefreshesComeOftenOverADenseUnchangedHour() {
        val app = setUp()
        val fake =
            fake().apply {
                pageSize = 1
                orderHistory += (1..100).map { order("d$it", "inverse", now - 1_800_000L + it * 1000L, status = "Filled") }
            }
        repeat(3) {
            refresh(app, fake)
            clock += 60_000
        }
        val inverse = orderRequests(fake, "inverse")
        assertTrue(inverse.any { it.query.toMap()["cursor"] == "60" }, "page 61 is reached")
        assertEquals(100, app.futures.count(listOf(account), FuturesRecordKind.ORDER))
        assertEquals(inverse.distinct(), inverse, "no page is read twice")
    }

    @Test
    fun savedPagesProgressEvenWhenEachRefreshHasMoreNewPagesThanItsBudget() {
        val app = setUp()
        val fake = fake().apply { pageSize = 1 }
        fake.orderHistory += (1..100).map { order("old$it", "inverse", now - 120_000L + it, status = "Filled") }
        refresh(app, fake)

        repeat(2) { step ->
            val since = clock
            clock += 60_000
            fake.orderHistory += (1..80).map { order("new-$step-$it", "inverse", since + it, status = "Filled") }
            fake.requests.clear()
            refresh(app, fake)
            val inverse = orderRequests(fake, "inverse").map { it.query.toMap() }
            assertTrue(inverse.first()["endTime"] == "$clock", "new orders receive the first pass")
            assertTrue(inverse.any { it["endTime"] == "$now" && it["cursor"] != null }, "the saved window makes progress")
        }
        assertTrue(app.futures.sources(account, FuturesRecordKind.ORDER, "order:old100").isNotEmpty())
    }

    @Test
    fun replayFetchesALateListedOrderBeforeAnExistingPageCursor() {
        val app = setUp()
        val fake =
            fake().apply {
                pageSize = 1
                orderHistory += (1..80).map { order("old$it", "inverse", now - 1_800_000L + it, status = "Filled") }
            }
        refresh(app, fake)

        clock += 3_540_000L
        fake.orderHistory.add(0, order("late", "inverse", now - 600_000L))
        refresh(app, fake)
        assertTrue(app.futures.sources(account, FuturesRecordKind.ORDER, "order:late").isNotEmpty())
    }

    @Test
    fun aNewReplayKeepsTheEarlierWaitingIntervalWhileTheActiveReplayRetries() {
        val app = setUp()
        val minute = 60_000L
        val stream = BybitRecentOrders.WEEK_STREAM + "inverse"
        val active = (now - 100 * minute) to (now - 90 * minute)
        val waiting = (now - 90 * minute) to (now - 70 * minute)
        app.exchanges.saveCursor(account, "$stream:through", now.toString())
        app.exchanges.saveCursor(account, "$stream:windows", BybitRecentOrders.format(listOf((now - 60 * minute) to now)))
        app.exchanges.saveCursor(account, "$stream:replays", BybitRecentOrders.format(listOf(active, waiting)))
        clock += minute
        val fake = fake().apply { failOrdersBefore = waiting.first }
        refresh(app, fake)

        val saved = BybitRecentOrders.intervals(app.exchanges.cursors(account)["$stream:replays"])
        assertEquals(listOf(active, waiting.first to now), saved)
        assertEquals(2, orderRequests(fake, "inverse").size, "the replay failure leaves the saved forward window queued")
    }

    @Test
    fun anInterruptedQueueSaveLosesNoPeriod() {
        val db = BundledSqliteDatabase(":memory:")
        val app = setUp(db)
        val fake = fake()
        refresh(app, fake)
        clock = now + 2 * day
        db.execute(
            "CREATE TRIGGER fail_windows BEFORE INSERT ON exchange_cursors WHEN NEW.key LIKE '%:windows' " +
                "BEGIN SELECT RAISE(ABORT, 'disk full'); END",
        )
        refresh(app, fake)
        db.execute("DROP TRIGGER fail_windows")
        fake.requests.clear()
        refresh(app, fake)

        assertTrue(
            orderRequests(fake, "linear").any { it.query.toMap()["startTime"] == "${now - BybitRecentOrders.OVERLAP_MILLIS}" },
            "the retry reads from where the last saved queue ended",
        )
        assertEquals(FuturesCoverageState.COMPLETE, recentCoverage(app, BybitRecentOrders.WEEK_STREAM + "linear").state)
    }

    @Test
    fun aFirstWindowThatExpiresUnreadStaysAGapInCoverage() {
        val app = setUp()
        val fake = fake().apply { failOrdersBefore = now - day }
        refresh(app, fake)
        fake.failOrdersBefore = null
        clock = now + 8 * day
        refresh(app, fake)

        val week = recentCoverage(app, BybitRecentOrders.WEEK_STREAM + "linear")
        assertEquals(FuturesCoverageState.GAP, week.state)
        assertTrue("2027-01-08 08:00 UTC to 2027-01-14 08:00 UTC" in week.note, week.note)
    }

    @Test
    fun repeatedAndCyclicCursorsKeepTheWindowIncompleteAcrossRefreshes() {
        for (cycle in listOf(listOf("same", "same"), listOf("a", "b", "a"))) {
            val app = setUp()
            var index = 0
            val budget = RequestBudget<Unit>(10) { "" }
            val result =
                BybitConnector.pagedWindow(app, account, "cycle", now - day, now, budget) { _, _, _ ->
                    budget.send(Unit)
                    1 to cycle[index++]
                }
            assertEquals(null, result)
            val saved = BybitConnector.openWindows(app.exchanges.cursors(account)[BybitConnector.WINDOW_CURSOR + "cycle"])
            assertEquals(now - day, saved.getValue(now - day).done)
            val resume = RequestBudget<Unit>(2) { "" }
            assertEquals(
                null,
                BybitConnector.pagedWindow(app, account, "cycle", now - day, now, resume) { _, _, _ ->
                    resume.send(Unit)
                    1 to cycle.first()
                },
            )
        }
    }

    @Test
    fun malformedOrUnfinishedSnapshotsKeepLastGoodPositions() {
        val app = setUp()
        val fake = fake()
        refresh(app, fake)
        val original =
            app.futures
                .snapshots(listOf(account))
                .single()
                .snapshot
        for (payload in listOf(
            """{"retCode":0,"result":{}}""",
            """{"retCode":0,"result":{"list":{},"nextPageCursor":""}}""",
            """{"retCode":0,"result":{"list":[],"nextPageCursor":"stalled"}}""",
        )) {
            val budget = RequestBudget<BybitRequest>(50) { payload }
            val sync = BybitFuturesSync(app, account, budget, now + 1)
            if ("stalled" in payload) sync.snapshot() else kotlin.test.assertFailsWith<BybitException> { sync.snapshot() }
            val saved = app.futures.snapshots(listOf(account)).single()
            assertEquals(original, saved.snapshot)
            assertTrue(saved.error != null)
        }
    }

    @Test
    fun snapshotPageLimitKeepsLastGoodPositions() {
        val app = setUp()
        val fake = fake()
        refresh(app, fake)
        val original =
            app.futures
                .snapshots(listOf(account))
                .single()
                .snapshot
        var page = 0
        val budget =
            RequestBudget<BybitRequest>(50) {
                page++
                """{"retCode":0,"result":{"list":[],"nextPageCursor":"page-$page"}}"""
            }
        BybitFuturesSync(app, account, budget, now + 1).snapshot()
        val saved = app.futures.snapshots(listOf(account)).single()
        assertEquals(original, saved.snapshot)
        assertTrue(saved.error!!.contains("pagination limit"))
        assertEquals(BybitFuturesSync.MAX_PAGES, page)
    }

    @Test
    fun reviewStalledCursor() {
        val app = setUp()
        val budget = RequestBudget<Unit>(4) { "" }
        val finished =
            BybitConnector.pagedWindow(app, account, "review", now - day, now, budget) { _, _, _ ->
                budget.send(Unit)
                1 to "still-here"
            }
        assertEquals(null, finished)
    }
}
