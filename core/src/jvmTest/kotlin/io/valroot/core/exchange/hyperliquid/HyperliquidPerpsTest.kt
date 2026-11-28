package io.valroot.core.exchange.hyperliquid

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.SourceRefreshOptions
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.hyperliquid.Hyperliquid.text
import io.valroot.core.futures.FuturesCash
import io.valroot.core.futures.FuturesCashKind
import io.valroot.core.futures.FuturesCoverageState
import io.valroot.core.futures.FuturesFill
import io.valroot.core.futures.FuturesOrder
import io.valroot.core.futures.FuturesRecordKind
import io.valroot.core.futures.FuturesSide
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Hyperliquid perps read from the public info API alone: positions, fills, funding and orders. */
class HyperliquidPerpsTest {
    private val now = 1_800_000_000_000L
    private val account = AccountId("hl")
    private val address = "0x00000000000000000000000000000000000000a1"

    private class Info {
        val requests = mutableListOf<String>()
        var positions = listOf<String>()
        var openOrders = "[]"
        var historicalOrders = "[]"
        val fills = mutableListOf<Pair<Long, String>>()
        val funding = mutableListOf<Pair<Long, String>>()
        val failing = mutableSetOf<String>()

        /** Whether fill reads from the very start (the backfill's first read) fail. */
        var failFromStart = false

        fun fill(
            coin: String,
            tid: Long,
            time: Long,
            dir: String = "Open Long",
            closedPnl: String = "0",
            fee: String = "0.5",
        ) {
            val hash = "0x" + tid.toString(16).padStart(64, '0')
            fills += time to
                """{"coin":"$coin","px":"100","sz":"2","side":"B","time":$time,"startPosition":"0","dir":"$dir",""" +
                """"closedPnl":"$closedPnl","hash":"$hash","oid":${tid + 1000},"crossed":true,"fee":"$fee","tid":$tid,"feeToken":"USDC"}"""
        }

        fun payment(
            coin: String,
            time: Long,
            usdc: String,
        ) {
            funding += time to
                """{"time":$time,"hash":"0x0","delta":{"type":"funding","coin":"$coin","usdc":"$usdc","szi":"2","fundingRate":"0.0000125","nSamples":null}}"""
        }

        val bodies = mutableListOf<String>()

        /** Where each funding read of the last refresh started. */
        fun fundingStarts() = bodies.map(Hyperliquid::row).filter { it.text("type") == "userFunding" }.map { it.text("startTime").toLong() }

        fun post(request: HyperliquidRequest): String {
            requests += request.type
            bodies += request.body
            if (request.type in failing) throw HyperliquidException(429, "Hyperliquid is busy")
            val body = Hyperliquid.row(request.body)

            fun long(key: String) = body[key]!!.toString().toLong()
            if (failFromStart && request.type == "userFillsByTime" && long("startTime") == 0L) {
                throw HyperliquidException(429, "Hyperliquid is busy")
            }

            fun page(items: List<Pair<Long, String>>) =
                "[" +
                    items
                        .sortedBy { it.first }
                        .filter {
                            it.first in long(
                                "startTime",
                            )..long("endTime")
                        }.take(500)
                        .joinToString(",") { it.second } +
                    "]"
            return when (request.type) {
                "userAbstraction" -> "\"disabled\""
                "clearinghouseState" ->
                    """{"marginSummary":{"accountValue":"1250.5"},"assetPositions":[${positions.joinToString(",")}]}"""
                "spotMeta" -> """{"tokens":[],"universe":[]}"""
                "spotClearinghouseState" -> """{"balances":[]}"""
                "userFillsByTime" -> page(fills)
                "userNonFundingLedgerUpdates" -> "[]"
                "userFunding" -> page(funding)
                "frontendOpenOrders" -> openOrders
                "historicalOrders" -> historicalOrders
                else -> error("Unexpected ${request.type}")
            }
        }
    }

    private fun position(
        coin: String,
        szi: String,
    ) = """{"type":"oneWay","position":{"coin":"$coin","szi":"$szi","entryPx":"100","positionValue":"210","unrealizedPnl":"10",""" +
        """"leverage":{"type":"cross","value":5},"liquidationPx":"80.5","marginUsed":"42"}}"""

    private fun order(
        oid: Long,
        coin: String = "BTC",
    ) = """{"coin":"$coin","side":"B","limitPx":"95","sz":"1","oid":$oid,"timestamp":${now - 1000},"origSz":"3","orderType":"Limit"}"""

    private fun setUp(): PortfolioApplication {
        val app = PortfolioApplication(BundledSqliteDatabase(":memory:")) { now }
        app.accounts.saveOwner(Owner(OwnerId("owner"), "Owner"))
        app.accounts.saveAccountAndTarget(
            Account(account, OwnerId("owner"), "Hyperliquid", AccountKind.ACCOUNT),
            TrackingTarget(
                TrackingTargetId("hl"),
                account,
                TargetIdentity(ExchangeKind.HYPERLIQUID.network, "uid", address),
                TargetRole.LEAF,
                "HL",
            ),
        )
        return app
    }

    private fun refresh(
        app: PortfolioApplication,
        info: Info,
        limit: Int = HyperliquidConnector.MAX_REQUESTS,
    ) = HyperliquidConnector(limit) { _, request -> info.post(request) }.refresh(app, SourceRefreshOptions())

    private fun <T> records(
        app: PortfolioApplication,
        kind: FuturesRecordKind,
    ) = app.futures.records(listOf(account), kind).map {
        @Suppress("UNCHECKED_CAST")
        it.second as T
    }

    @Test
    fun positionsAndWorkingOrdersAreSavedAndAnEmptyAnswerClearsThem() {
        val app = setUp()
        val info =
            Info().apply {
                positions = listOf(position("BTC", "2.0"), position("ETH", "-1.5"), position("SOL", "0.0"))
                openOrders = "[${order(7)},${order(8, coin = "@107")}]"
            }
        refresh(app, info)

        val saved = app.futures.snapshots(listOf(account)).single()
        val snapshot = saved.snapshot!!
        assertEquals(ExactDecimal.parse("1250.5"), snapshot.equity["USDC"])
        assertEquals(listOf("BTC" to FuturesSide.LONG, "ETH" to FuturesSide.SHORT), snapshot.positions.map { it.instrument to it.side })
        assertEquals(ExactDecimal.parse("1.5"), snapshot.positions[1].size)
        assertEquals("5x cross", snapshot.positions[0].leverage)
        assertEquals(listOf("7"), snapshot.orders.map { it.orderId }, "spot orders are not futures orders")
        assertEquals(ExactDecimal.parse("2"), snapshot.orders.single().filled)

        info.positions = emptyList()
        info.openOrders = "[]"
        refresh(app, info)
        val cleared =
            app.futures
                .snapshots(listOf(account))
                .single()
                .snapshot!!
        assertTrue(cleared.positions.isEmpty() && cleared.orders.isEmpty())
    }

    @Test
    fun perpFillsAndFundingAreKeptAsTheAccountsRecordsAlsoWhenReadBeforeTheyWere() {
        val app = setUp()
        val info =
            Info().apply {
                fill("BTC", 1, now - 5000, dir = "Close Long", closedPnl = "25.5")
                fill("@107", 3, now - 3000)
                payment("BTC", now - 3600_000, "-1.25")
            }
        refresh(app, info)

        fun rows() =
            app.exchanges
                .savedRows(account)
                .filter { it.stream == HyperliquidDecoder.PERP_FILLS || it.stream == HyperliquidPerps.FUNDING }
                .map { it.stream to it.key }
                .toSet()
        val kept = setOf(HyperliquidDecoder.PERP_FILLS to "BTC:1:B", HyperliquidPerps.FUNDING to "funding:BTC:${now - 3600_000}")
        assertEquals(kept, rows())

        // An account read before these records were kept reads its perp fills and funding again, once.
        kept.forEach { (stream, key) -> app.exchanges.deleteRowInTransaction(account, stream, key) }
        app.exchanges.clearCursor(account, HyperliquidPerpSync.ROWS)
        info.bodies.clear()
        refresh(app, info)
        assertEquals(kept, rows())
        assertTrue(0L in info.fundingStarts(), "funding is read again from the start")
        info.bodies.clear()
        refresh(app, info)
        assertTrue(info.fundingStarts().none { it == 0L }, "only once")
    }

    @Test
    fun perpFillsBecomeFillsWithTheirResultsWhileSpotFillsDoNot() {
        val app = setUp()
        val info =
            Info().apply {
                fill("BTC", 1, now - 5000)
                fill("BTC", 2, now - 4000, dir = "Close Long", closedPnl = "25.5", fee = "-0.1")
                fill("@107", 3, now - 3000)
                payment("BTC", now - 3600_000, "-1.25")
            }
        refresh(app, info)

        val fills = records<FuturesFill>(app, FuturesRecordKind.FILL)
        assertEquals(listOf("BTC:2:B", "BTC:1:B"), fills.map { it.key })
        assertEquals("1002", fills.first().orderId)
        val cash = records<FuturesCash>(app, FuturesRecordKind.CASH).associate { it.key to (it.cashKind to it.amount) }
        assertEquals(FuturesCashKind.REALIZED to ExactDecimal.parse("25.5"), cash["BTC:2:B:pnl"])
        assertEquals(FuturesCashKind.REBATE to ExactDecimal.parse("0.1"), cash["BTC:2:B:fee"])
        assertEquals(FuturesCashKind.FEE to ExactDecimal.parse("-0.5"), cash["BTC:1:B:fee"])
        assertEquals(FuturesCashKind.FUNDING to ExactDecimal.parse("-1.25"), cash["funding:BTC:${now - 3600_000}"])
        assertNull(cash["BTC:1:B:pnl"], "a fill that closes nothing has no result")

        val pnl = app.futures.pnl(listOf(account)).single()
        assertEquals(ExactDecimal.parse("23.85"), pnl.net)

        refresh(app, info)
        assertEquals(2, app.futures.count(listOf(account), FuturesRecordKind.FILL), "reading again adds nothing")
    }

    @Test
    fun orderHistoryAtHyperliquidsLimitIsMarkedAsRetention() {
        val app = setUp()
        val info =
            Info().apply {
                historicalOrders =
                    (1..Hyperliquid.ORDER_RETENTION).joinToString(",", "[", "]") {
                        """{"order":${order(it.toLong())},"status":"filled","statusTimestamp":${now - it}}"""
                    }
            }
        refresh(app, info)

        assertEquals(Hyperliquid.ORDER_RETENTION, app.futures.count(listOf(account), FuturesRecordKind.ORDER))
        val orders =
            app.futures
                .coverage(listOf(account))
                .map { it.second }
                .single { it.stream == HyperliquidPerpSync.ORDERS }
        assertEquals(FuturesCoverageState.RETENTION, orders.state)
        assertEquals(
            "filled",
            records<FuturesOrder>(app, FuturesRecordKind.ORDER).first().status,
        )
    }

    @Test
    fun anOrderListedOnceForEachStatusKeepsItsFinalStatus() {
        val app = setUp()
        val info =
            Info().apply {
                historicalOrders =
                    listOf(
                        """{"order":${order(1)},"status":"canceled","statusTimestamp":${now - 10}}""",
                        """{"order":${order(2)},"status":"open","statusTimestamp":${now - 20}}""",
                        """{"order":${order(2)},"status":"filled","statusTimestamp":${now - 20}}""",
                        """{"order":${order(1)},"status":"open","statusTimestamp":${now - 30}}""",
                        """{"order":${order(3)},"status":"open","statusTimestamp":${now - 40}}""",
                    ).joinToString(",", "[", "]")
            }
        refresh(app, info)

        val statuses = records<FuturesOrder>(app, FuturesRecordKind.ORDER).associate { it.orderId to it.status }
        assertEquals(mapOf("1" to "canceled", "2" to "filled", "3" to "open"), statuses)
    }

    @Test
    fun anOrderHistoryFullOfSpotOrdersAndStatusChangesIsMarkedAsRetention() {
        val app = setUp()
        val info =
            Info().apply {
                historicalOrders =
                    (1..Hyperliquid.ORDER_RETENTION).joinToString(",", "[", "]") {
                        val order = if (it % 2 == 0) order((it / 4).toLong()) else order(it.toLong(), coin = "@107")
                        """{"order":$order,"status":"${if (it % 4 == 0) "filled" else "open"}","statusTimestamp":${now - it}}"""
                    }
            }
        refresh(app, info)

        val orders =
            app.futures
                .coverage(listOf(account))
                .map { it.second }
                .single { it.stream == HyperliquidPerpSync.ORDERS }
        assertEquals(FuturesCoverageState.RETENTION, orders.state)
    }

    @Test
    fun failedOrderAndFundingReadsKeepPositionsAndShowTheFailure() {
        val app = setUp()
        val info =
            Info().apply {
                positions = listOf(position("BTC", "1"))
                openOrders = "[${order(7)}]"
            }
        refresh(app, info)
        info.failing += setOf("frontendOpenOrders", "userFunding")
        info.positions = listOf(position("BTC", "3"))
        refresh(app, info)

        val saved = app.futures.snapshots(listOf(account)).single()
        assertEquals(
            ExactDecimal.parse("3"),
            saved.snapshot!!
                .positions
                .single()
                .size,
        )
        assertEquals(listOf("7"), saved.snapshot.orders.map { it.orderId }, "the last working orders stay")
        assertTrue(saved.error!!.startsWith("Working orders could not be read"))
        val funding =
            app.futures
                .coverage(listOf(account))
                .map { it.second }
                .single { it.stream == HyperliquidPerps.FUNDING }
        assertEquals(FuturesCoverageState.GAP, funding.state)
    }

    @Test
    fun perpFillsReadBeforePerpsWereKeptAreReadOnceAcrossRefreshes() {
        val app = setUp()
        val info = Info()
        (1..1200).forEach { info.fill("BTC", it.toLong(), now - 5_000_000 + it * 1000L) }
        // The fills stream had already read these before perps were kept.
        app.exchanges.saveCursor(account, "hyperliquid:${HyperliquidDecoder.FILLS}:through", (now - 600_000).toString())

        refresh(app, info, limit = 11)
        val partial = app.futures.count(listOf(account), FuturesRecordKind.FILL)
        assertTrue(partial < 1200, "the budget stops the backfill")
        repeat(5) { refresh(app, info, limit = 12) }

        assertEquals(1200, app.futures.count(listOf(account), FuturesRecordKind.FILL))
        assertTrue(HyperliquidPerpSync.BACKFILL_TO !in app.exchanges.cursors(account))
        val fills =
            app.futures
                .coverage(listOf(account))
                .map { it.second }
                .single { it.stream == HyperliquidDecoder.FILLS }
        assertEquals(FuturesCoverageState.COMPLETE, fills.state)
    }

    @Test
    fun aFailedBackfillStaysInTheFillsCoverageUntilALaterRefreshReadsIt() {
        val app = setUp()
        val info = Info().apply { failFromStart = true }
        info.fill("BTC", 1, now - 5_000_000)
        app.exchanges.saveCursor(account, "hyperliquid:${HyperliquidDecoder.FILLS}:through", (now - 600_000).toString())

        fun fills() =
            app.futures
                .coverage(listOf(account))
                .map { it.second }
                .single { it.stream == HyperliquidDecoder.FILLS }
        refresh(app, info)
        assertEquals(FuturesCoverageState.GAP, fills().state)
        assertTrue(fills().note.startsWith("Earlier perp fills could not be read"), fills().note)

        info.failFromStart = false
        refresh(app, info)
        assertEquals(FuturesCoverageState.COMPLETE, fills().state)
        assertEquals(1, app.futures.count(listOf(account), FuturesRecordKind.FILL))
    }
}
