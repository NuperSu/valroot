package io.valroot.core.exchange.hyperliquid

import io.valroot.core.application.ActivityFilter
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.SourceRefreshOptions
import io.valroot.core.exchange.ExchangeAssets
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.ExchangeRow
import io.valroot.core.exchange.HistoryCoverage
import io.valroot.core.exchange.StreamEndReason
import io.valroot.core.exchange.imports.FuturesFlow
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.MovementRole
import io.valroot.core.market.CoingeckoCatalog
import io.valroot.core.market.MarketFeedRepository
import io.valroot.core.model.AccountId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.OwnerId
import io.valroot.core.model.TrackingTargetId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.ownership.TargetIdentity
import io.valroot.core.ownership.TargetRole
import io.valroot.core.ownership.TrackingTarget
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.core.sync.JobState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A Hyperliquid account replayed by a fake info API that pages answers the way Hyperliquid does: oldest first, capped. */
class HyperliquidConnectorTest {
    private val now = 1_800_000_000_000L
    private val account = AccountId("hl")
    private val address = "0x00000000000000000000000000000000000000a1"
    private val other = "0x00000000000000000000000000000000000000b2"
    private val usdcId = "0x6d1e7cde53ba9467b783cb7c530ce054"
    private val hypeId = "0x0d01dc56dcaaca66ad901c959b4011ec"

    private inner class FakeInfo {
        val requests = mutableListOf<HyperliquidRequest>()
        var abstraction = "disabled"
        var perpValue = "0.0"
        var unrealizedPnl = listOf<String>()
        var role = "user"
        val balances = mutableListOf<String>()
        val fills = mutableListOf<Pair<Long, String>>()
        val ledger = mutableListOf<Pair<Long, String>>()
        var ledgerPage = 500

        /** The most recent fills Hyperliquid still lists. */
        var fillRetention = Int.MAX_VALUE

        fun fill(
            coin: String,
            tid: Long,
            side: String,
            px: String,
            sz: String,
            fee: String,
            feeToken: String,
            time: Long,
            oid: Long = tid,
            start: String = "0",
            direction: String = "Buy",
        ) {
            fills +=
                time to
                """{"coin":"$coin","px":"$px","sz":"$sz","side":"$side","time":$time,"startPosition":"$start","dir":"$direction","closedPnl":"0",
                |"hash":"0x${tid.toString(16).padStart(64, '0')}","oid":$oid,"crossed":true,"fee":"$fee","tid":$tid,"feeToken":"$feeToken"}
                """.trimMargin().replace("\n", "")
        }

        fun entry(
            time: Long,
            delta: String,
            hash: String = "0x" + time.toString(16).padStart(64, '0'),
        ) {
            ledger += time to """{"time":$time,"hash":"$hash","delta":$delta}"""
        }

        fun post(request: HyperliquidRequest): String {
            requests += request
            val body = Hyperliquid.row(request.body)

            fun long(key: String) = body[key]!!.toString().toLong()
            return when (request.type) {
                "userRole" -> """{"role":"$role"}"""
                "userAbstraction" -> "\"$abstraction\""
                "clearinghouseState" ->
                    """{"marginSummary":{"accountValue":"$perpValue"},"withdrawable":"$perpValue","assetPositions":""" +
                        unrealizedPnl.joinToString(
                            ",",
                            "[",
                            "]",
                        ) { """{"type":"oneWay","position":{"coin":"BTC","unrealizedPnl":"$it"}}""" } +
                        "}"
                "spotMeta" ->
                    """{"tokens":[
                    |{"name":"USDC","szDecimals":8,"weiDecimals":8,"index":0,"tokenId":"$usdcId","isCanonical":true,"evmContract":null},
                    |{"name":"PURR","szDecimals":0,"weiDecimals":5,"index":1,"tokenId":"0xc1fb593aeffbeb02f85e0308e9956a90","isCanonical":true},
                    |{"name":"HYPE","szDecimals":2,"weiDecimals":8,"index":150,"tokenId":"$hypeId","isCanonical":false,"evmContract":null}],
                    |"universe":[{"name":"PURR/USDC","tokens":[1,0],"index":0},{"name":"@107","tokens":[150,0],"index":107}]}
                    """.trimMargin()
                "spotClearinghouseState" -> """{"balances":[${balances.joinToString(",")}]}"""
                "userFillsByTime" -> {
                    val kept = fills.sortedBy { it.first }.takeLast(fillRetention)
                    page(kept, long("startTime"), long("endTime"), Hyperliquid.FILL_PAGE)
                }
                "userNonFundingLedgerUpdates" -> page(ledger.sortedBy { it.first }, long("startTime"), long("endTime"), ledgerPage)
                "userFunding", "frontendOpenOrders", "historicalOrders" -> "[]"
                else -> error("Unexpected ${request.type}")
            }
        }

        private fun page(
            items: List<Pair<Long, String>>,
            from: Long,
            to: Long,
            limit: Int,
        ) = "[" + items.filter { it.first in from..to }.take(limit).joinToString(",") { it.second } + "]"
    }

    private fun balance(
        coin: String,
        token: Int,
        total: String,
        pooled: Boolean = false,
    ) =
        """{"coin":"$coin","token":$token,"total":"$total","hold":"0.0","entryNtl":"0.0"${if (pooled) ""","ltv":"0.0","supplied":"0.0"""" else ""}}"""

    private fun setUp(db: BundledSqliteDatabase): PortfolioApplication {
        val app = PortfolioApplication(db) { now }
        app.snapshot()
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
        val coins =
            """[{"id":"usd-coin","platforms":{"hyperliquid":"$usdcId"}},""" +
                """{"id":"hyperliquid","platforms":{"hyperliquid":"$hypeId"}}]"""
        MarketFeedRepository(db).saveCatalog(CoingeckoCatalog(emptyList(), CoingeckoCatalog.parseContracts(coins, emptyList())), now)
        return app
    }

    private fun units(decimal: String): ExactInteger {
        val negative = decimal.startsWith("-")
        val digits = decimal.removePrefix("-")
        val value =
            ExactInteger
                .parse(digits.replace(".", "").trimStart('0').ifEmpty { "0" })
                .timesPowerOfTen(ExchangeAssets.DECIMALS - digits.substringAfter('.', "").length)
        return if (negative) -value else value
    }

    private fun balances(app: PortfolioApplication) =
        app
            .snapshot()
            .balances.quantities
            .filterKeys { it.account == account }
            .filterValues { it.sign != 0 }
            .mapKeys { it.key.asset.value }

    private fun activities(app: PortfolioApplication) =
        generateSequence(0) { it + 500 }
            .map { offset -> app.snapshot(ActivityFilter(account = account, offset = offset, limit = 500)).activities.map { it.activity } }
            .takeWhile { it.isNotEmpty() }
            .flatten()
            .toList()

    private fun tradesByOrder(app: PortfolioApplication) =
        activities(app).filter { it.kind == ActivityKind.TRADE }.sortedBy { it.orderingKey }

    private fun hypeTradeIdsByOrder(app: PortfolioApplication) =
        tradesByOrder(app).map {
            it.id.value
                .substringAfter(":fill:@107:")
                .substringBefore(':')
        }

    private fun uncertainOrder(app: PortfolioApplication) = app.accounting.report().orderingUncertain

    private fun refresh(
        app: PortfolioApplication,
        info: FakeInfo,
        limit: Int = HyperliquidConnector.MAX_REQUESTS,
    ) = HyperliquidConnector(limit) { _, request -> info.post(request) }.refresh(app, SourceRefreshOptions())

    @Test fun dustConversionsWithReusedTradeIdsAreRecoveredWithoutReplacingSavedTrades() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val old = now - 100_000_000L
            val recent = old + 10_000
            val info =
                FakeInfo().apply {
                    abstraction = "unifiedAccount"
                    fill("@107", 0, "A", "20", "0.001", "0", "USDC", old, direction = "Spot Dust Conversion")
                    fill("@107", 0, "A", "20", "0.002", "0", "USDC", old, direction = "Spot Dust Conversion")
                    fill("@107", 0, "A", "20", "0.003", "0", "USDC", recent, direction = "Spot Dust Conversion")
                }
            val ordinary =
                FakeInfo().apply { fill("@107", 1, "B", "20", "0.006", "0", "USDC", old - 1) }.fills.single()
            val stream = HyperliquidDecoder.FILLS
            app.exchanges.saveRows(
                ExchangeKind.HYPERLIQUID,
                account,
                address,
                listOf(
                    ExchangeRow(stream, "@107:1:B", ordinary.first, ordinary.second, ""),
                    ExchangeRow(stream, "@107:0:A", recent, info.fills.last().second, ""),
                ),
                HyperliquidDecoder.VERSION,
            )
            app.exchanges.saveCursor(account, "hyperliquid:fills:through", (now + 1).toString())
            val interrupted =
                HyperliquidConnector { _, request ->
                    check(request.type != "userFillsByTime") { "History is unavailable" }
                    info.post(request)
                }.refresh(app, SourceRefreshOptions())
            assertEquals(listOf(JobState.FAILED), interrupted.jobs)
            assertEquals(setOf("@107:1:B", "@107:0:A"), app.exchanges.rowKeys(account, stream))

            assertEquals(listOf(JobState.COMPLETED), refresh(app, info).jobs)
            val keys = app.exchanges.rowKeys(account, stream)
            assertEquals(4, keys.size)
            assertEquals(2, keys.count { it.startsWith("@107:0:A:dust:$old:") })
            assertTrue("@107:1:B" in keys)
            assertTrue("@107:0:A" in keys)
            assertEquals(4, tradesByOrder(app).size)
            val quantity =
                tradesByOrder(app)
                    .flatMap { it.movements }
                    .filter { it.amount.assetId == ExchangeAssets.asset("hyperliquid") }
                    .fold(ExactInteger.ZERO) { sum, move -> sum + move.amount.atomicUnits }
            assertEquals(ExactInteger.ZERO, quantity)

            info.requests.clear()
            assertEquals(listOf(JobState.COMPLETED), refresh(app, info).jobs)
            assertEquals(keys, app.exchanges.rowKeys(account, stream))
            val read = info.requests.single { it.type == "userFillsByTime" }
            assertTrue(Hyperliquid.row(read.body)["startTime"].toString().toLong() > recent)
        }
    }

    /** A standard-mode account: spot trades, spot transfers and spot↔perp transfers, with perp-only records ignored. */
    private fun standardAccount() =
        FakeInfo().apply {
            val t = now - 10_000_000L
            entry(t, """{"type":"accountClassTransfer","usdc":"1000.0","toPerp":false}""")
            entry(
                t + 1,
                """{"type":"send","user":"$address","destination":"$address","sourceDex":"spot","destinationDex":"","token":"USDC",
                |"amount":"100.0","usdcValue":"100.0","fee":"0.0","nativeTokenFee":"0.0","nonce":1,"feeToken":""}
                """.trimMargin(),
            )
            entry(t + 2, """{"type":"deposit","usdc":"5000.0"}""")
            entry(
                t + 3,
                """{"type":"spotTransfer","token":"HYPE","amount":"2.0","usdcValue":"40.0","user":"$other","destination":"$address",
                |"fee":"0.0","nativeTokenFee":"0.0","nonce":2,"feeToken":""}
                """.trimMargin(),
            )
            entry(t + 3, """{"type":"gossipPriorityGasAuction","token":"HYPE","amount":"0.1"}""", "0xfee")
            entry(
                t + 4,
                """{"type":"send","user":"$other","destination":"$address","sourceDex":"spot","destinationDex":"","token":"USDC",
                |"amount":"50.0","usdcValue":"50.0","fee":"0.0","nativeTokenFee":"0.0","nonce":3,"feeToken":""}
                """.trimMargin(),
            )
            // One order filled in two parts, buying HYPE with the fee in HYPE.
            fill("@107", 1, "B", "20", "1.5", "0.001", "HYPE", t + 5, oid = 9)
            fill("@107", 2, "B", "20.5", "0.5", "0.0005", "HYPE", t + 6, oid = 9)
            // A maker sale of PURR, never received here, with a rebate in USDC.
            fill("PURR/USDC", 3, "A", "0.2", "100", "-0.001", "USDC", t + 7)
            // A perpetual fill is not spot activity.
            fill("BTC", 4, "B", "60000", "0.1", "1.0", "USDC", t + 8)
            balances += balance("USDC", 0, "879.751")
            balances += balance("HYPE", 150, "3.8985")
        }

    @Test
    fun spotTradesTransfersAndFuturesFlowsOfAStandardAccount() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val info = standardAccount()
            assertEquals(listOf(JobState.COMPLETED), refresh(app, info).jobs)
            assertNull(app.exchanges.status(account).error)
            // HYPE and USDC are matched by token ID; PURR, which CoinGecko does not list on HyperCore, has no price.
            assertEquals(mapOf("coin:usd-coin" to units("879.751"), "coin:hyperliquid" to units("3.8985")), balances(app))
            val all = activities(app)
            val trades = all.filter { it.kind == ActivityKind.TRADE }
            assertEquals(3, trades.size)
            val first = trades.single { it.id.value.endsWith(":fill:@107:1:B") }
            assertEquals(
                setOf(
                    "coin:hyperliquid" to units("1.5"),
                    "coin:usd-coin" to units("-30.0"),
                    "coin:hyperliquid" to units("-0.001"),
                ),
                first.movements.map { it.amount.assetId.value to it.amount.atomicUnits }.toSet(),
            )
            val sale = trades.single { it.id.value.endsWith(":fill:PURR/USDC:3:A") }
            assertTrue(sale.movements.any { it.role == MovementRole.REWARD && it.amount.atomicUnits == units("0.001") })
            assertTrue(sale.movements.any { it.amount.assetId.value == "unlisted:hyperliquid:PURR" })
            // PURR sold before it arrived: a gap 1 ms before the sale, not an adjustment.
            assertTrue(all.any { it.id.value == "hyperliquid:$address:gap:PURR:${now - 10_000_000L + 6}" })
            assertFalse(all.any { ":balance:" in it.id.value })
            // Perp-side records (bridge deposit, a send into perps from someone else) and perp fills move nothing in spot.
            assertEquals(4, all.count { ":ledger:" in it.id.value })
            assertFalse(all.any { ":fill:BTC:" in it.id.value })
            assertEquals(
                listOf(FuturesFlow(ExchangeKind.HYPERLIQUID, "USDC", ExactDecimal.parse("100.0"), ExactDecimal.parse("1000.0"))),
                app.exchangeImports.futuresFlows(account),
            )
            assertEquals(HistoryCoverage.COMPLETE, app.exchanges.coverage(account).coverage)

            // A second refresh reads the overlap again and changes nothing.
            val before = activities(app)
            refresh(app, info)
            assertEquals(before, activities(app))
        }
    }

    @Test
    fun balancesNotExplainedInStandardModeAreAdjusted() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val info = standardAccount()
            info.balances[1] = balance("HYPE", 150, "4.8985")
            refresh(app, info)
            assertEquals(units("4.8985"), balances(app)["coin:hyperliquid"])
            assertTrue(activities(app).any { it.id.value == "hyperliquid:$address:balance:HYPE" })
        }
    }

    @Test
    fun pooledCollateralAndUnknownModesAreNeverAdjusted() {
        listOf("unifiedAccount", "portfolioMargin", "default", "dexAbstraction").forEach { mode ->
            BundledSqliteDatabase(":memory:").use { db ->
                val app = setUp(db)
                val info = standardAccount()
                info.abstraction = mode
                info.balances.clear()
                info.balances += balance("USDC", 0, "250000.0", pooled = true)
                info.balances += balance("HYPE", 150, "12.0", pooled = mode == "portfolioMargin")
                info.unrealizedPnl = listOf("-40.5", "10.25")
                refresh(app, info)
                val all = activities(app)
                // History is never adjusted; current holdings are what Hyperliquid reports, plus open positions' profit
                // or loss, because the collateral already sits in the pooled USDC.
                assertFalse(all.any { ":balance:" in it.id.value }, mode)
                assertEquals(
                    units("3.8985"),
                    all
                        .flatMap { it.movements }
                        .filter { it.amount.assetId.value == "coin:hyperliquid" }
                        .fold(ExactInteger.ZERO) { sum, movement -> sum + movement.amount.atomicUnits },
                    mode,
                )
                assertEquals(units("12.0"), balances(app)["coin:hyperliquid"], mode)
                assertEquals(units("249969.75"), balances(app)["coin:usd-coin"], mode)
                assertEquals(
                    if (mode == "default" ||
                        mode == "dexAbstraction"
                    ) {
                        "UNKNOWN"
                    } else if (mode == "unifiedAccount") {
                        "UNIFIED"
                    } else {
                        "PORTFOLIO_MARGIN"
                    },
                    app.exchanges.cursors(account)[HyperliquidConnector.MODE_CURSOR],
                )
            }
        }
    }

    @Test
    fun firstPooledSnapshotClearsHistoricalCoinsAbsentFromReportedBalances() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val info = standardAccount()
            info.abstraction = "unifiedAccount"
            info.balances.clear()
            assertEquals(listOf(JobState.COMPLETED), refresh(app, info).jobs)

            // Retained history has HYPE even when the current account holds none.
            val history = activities(app)
            assertEquals(
                units("3.8985"),
                history
                    .flatMap { it.movements }
                    .filter { it.amount.assetId.value == "coin:hyperliquid" }
                    .fold(ExactInteger.ZERO) { sum, movement -> sum + movement.amount.atomicUnits },
            )
            assertFalse(history.any { ":balance:" in it.id.value })
            assertTrue(balances(app).isEmpty())
            assertTrue(
                app.snapshot().balances.reportedBalanceDifferences.any {
                    it.account == account && it.asset.value == "coin:hyperliquid"
                },
            )
            refresh(app, info)
            assertTrue(balances(app).isEmpty())
            assertEquals(history, activities(app))
        }
    }

    @Test
    fun defaultModeIsStandardOnlyWithSeparatePerpBalances() {
        assertEquals(HyperliquidMode.STANDARD, Hyperliquid.mode("default", ExactDecimal.parse("10.5")))
        assertEquals(HyperliquidMode.UNKNOWN, Hyperliquid.mode("default", ExactDecimal.parse("0.0")))
        assertEquals(HyperliquidMode.STANDARD, Hyperliquid.mode("disabled", null))
        assertEquals(HyperliquidMode.UNKNOWN, Hyperliquid.mode("somethingNew", null))
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val info = standardAccount()
            info.abstraction = "default"
            info.perpValue = "42.0"
            info.balances[1] = balance("HYPE", 150, "4.8985")
            refresh(app, info)
            assertEquals("STANDARD", app.exchanges.cursors(account)[HyperliquidConnector.MODE_CURSOR])
            assertTrue(activities(app).any { it.id.value == "hyperliquid:$address:balance:HYPE" })
            // Perps are kept apart in standard mode, so their whole account value is added to the spot USDC.
            val spotUsdc = Hyperliquid.parseSpotBalances(info.post(Hyperliquid.spotState(address))).single { it.coin == "USDC" }.total
            assertEquals(units((spotUsdc + ExactDecimal.parse("42.0")).toString()), balances(app)["coin:usd-coin"])
        }
    }

    @Test
    fun sameMomentRecordsAcrossPagesAreSavedOnceAndAnInterruptedReadResumes() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val info = FakeInfo()
            val t = now - 5_000_000L

            fun incoming(
                time: Long,
                nonce: Int,
                hash: String = "0x" + nonce.toString(16).padStart(64, '0'),
            ) = info.entry(
                time,
                """{"type":"spotTransfer","token":"HYPE","amount":"1.0","usdcValue":"20","user":"$other","destination":"$address",
                    |"fee":"0.0","nativeTokenFee":"0.0","nonce":$nonce,"feeToken":""}
                """.trimMargin(),
                hash,
            )
            repeat(300) { incoming(t + it, it) }
            // 400 transfers in one moment straddle the first page's end; two of them are identical.
            repeat(400) { incoming(t + 1000, 1000 + it) }
            incoming(t + 1000, 1000, "0x" + 1000.toString(16).padStart(64, '0'))
            repeat(500) { incoming(t + 2000 + it, 2000 + it) }
            info.balances += balance("HYPE", 150, "1201.0")
            // Six requests: mode, metadata, balances, fills and two ledger pages; the rest waits for the next refresh.
            val first = refresh(app, info, limit = 6)
            assertTrue(first.notes.any { "still being read" in it })
            assertEquals(HistoryCoverage.READING, app.exchanges.coverage(account).coverage)
            // Unread pages are not inferred: no adjustment towards the reported balance while history is partly read.
            assertTrue(activities(app).none { ":balance:" in it.id.value || ":gap:" in it.id.value })
            refresh(app, info)
            assertEquals(1201, app.exchanges.rowKeys(account, HyperliquidDecoder.LEDGER).size)
            assertEquals(units("1201.0"), balances(app)["coin:hyperliquid"])
            assertEquals(
                emptyList(),
                activities(app)
                    .filter {
                        it.status == io.valroot.core.ledger.ActivityStatus.CONFIRMED &&
                            (":balance:" in it.id.value || ":gap:" in it.id.value)
                    }.map { it.id.value },
            )
            assertEquals(HistoryCoverage.COMPLETE, app.exchanges.coverage(account).coverage)
        }
    }

    @Test
    fun aMomentLongerThanAPageAndFillsHyperliquidNoLongerKeepAreGaps() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val info = FakeInfo()
            val t = now - 5_000_000L
            repeat(600) {
                info.entry(
                    t,
                    """{"type":"spotTransfer","token":"HYPE","amount":"1.0","usdcValue":"20","user":"$other","destination":"$address",
                        |"fee":"0.0","nativeTokenFee":"0.0","nonce":$it,"feeToken":""}
                    """.trimMargin(),
                )
            }
            repeat(
                Hyperliquid.FILL_RETENTION + 100,
            ) { info.fill("ETH", it.toLong() + 10, "B", "3000", "0.01", "0.01", "USDC", t + 10 + it) }
            info.fillRetention = Hyperliquid.FILL_RETENTION
            info.balances += balance("HYPE", 150, "600.0")
            refresh(app, info)
            val ends = app.exchanges.streamEnds(account)
            assertEquals(StreamEndReason.GAP, ends.getValue(HyperliquidDecoder.LEDGER).reason)
            assertEquals(StreamEndReason.GAP, ends.getValue(HyperliquidDecoder.FILLS).reason)
            assertEquals(t + 110, ends.getValue(HyperliquidDecoder.FILLS).toMillis)
            assertEquals(HistoryCoverage.INCOMPLETE, app.exchanges.coverage(account).coverage)
            assertEquals(null, app.exchanges.coverage(account).nextRetryMillis)
            // Known gaps leave history as read: the 100 HYPE the records miss is not inferred.
            assertTrue(activities(app).none { ":balance:" in it.id.value || ":gap:" in it.id.value })
        }
    }

    @Test
    fun fillsOfOneMomentFollowTheirPositionChainNotTheirTradeIds() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val info = FakeInfo()
            val t = now - 1_000_000L
            // Executed as 30, 10 (fee in HYPE), 20; trade IDs alone would order them 10, 20, 30.
            info.fill("@107", 30, "B", "20", "1", "0", "HYPE", t, start = "0")
            info.fill("@107", 10, "B", "20", "2", "0.002", "HYPE", t, start = "1")
            info.fill("@107", 20, "A", "20", "1", "0", "USDC", t, start = "2.998")
            info.entry(t - 1, """{"type":"accountClassTransfer","usdc":"100.0","toPerp":false}""")
            info.balances += balance("USDC", 0, "60.0")
            info.balances += balance("HYPE", 150, "1.998")
            refresh(app, info)
            val order =
                activities(app)
                    .filter { it.kind == ActivityKind.TRADE }
                    .sortedBy { it.orderingKey }
                    .map {
                        it.id.value
                            .substringAfter(":fill:@107:")
                            .substringBefore(':')
                    }
            assertEquals(listOf("30", "10", "20"), order)
        }
    }

    @Test
    fun aBuyAndASaleBackToTheSamePositionAreNotReplayedBackwards() {
        val t = now - 1_000_000L

        fun fill(
            tid: Long,
            side: String,
            sz: String,
            fee: String,
            feeToken: String,
            start: String,
        ) = Hyperliquid
            .parseFills(
                """[{"coin":"@107","px":"20","sz":"$sz","side":"$side","time":$t,"startPosition":"$start","hash":"0x1","oid":1,""" +
                    """"fee":"$fee","tid":$tid,"feeToken":"$feeToken"}]""",
            ).single()
        val pairs = mapOf("@107" to ("HYPE" to "USDC"))

        fun order(fills: List<HyperliquidFill>) =
            HyperliquidDecoder
                .executionOrder(
                    fills,
                    pairs,
                ).entries
                .sortedBy { it.value }
                .map { it.key.substringAfter(":").substringBefore(':') }
        // 0 → 1 → 0: the sale's smaller trade ID must not put it first.
        assertEquals(listOf("9", "5"), order(listOf(fill(9, "B", "1", "0", "HYPE", "0"), fill(5, "A", "1", "0", "USDC", "1"))))
        // A fee in USDC does not move the HYPE position: 0 → 1 → 0.5 → 1.5, not 0 → 1 then the fill starting at 0.5.
        assertEquals(
            listOf("1", "3", "2"),
            order(
                listOf(
                    fill(1, "B", "1", "0.5", "USDC", "0"),
                    fill(2, "B", "1", "0", "USDC", "0.5"),
                    fill(3, "A", "0.5", "0", "USDC", "1"),
                ),
            ),
        )
    }

    @Test
    fun aFirstObservedRoundTripUsesTheNonzeroOpeningPosition() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val info = FakeInfo()
            val t = now - 1_000_000L
            info.fill("@107", 90, "A", "20", "1", "0", "USDC", t, start = "1")
            info.fill("@107", 10, "B", "20", "1", "0", "USDC", t, start = "0")
            info.balances += balance("HYPE", 150, "1")
            refresh(app, info)

            assertEquals(listOf("90", "10"), hypeTradeIdsByOrder(app))
            assertTrue(uncertainOrder(app).isEmpty())
        }
    }

    @Test
    fun anInterveningWithdrawalChangesTheOpeningPositionOfTheNextRoundTrip() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val info = FakeInfo()
            val t = now - 1_000_000L
            info.entry(t - 3, """{"type":"accountClassTransfer","usdc":"40","toPerp":false}""")
            info.fill("@107", 1, "B", "20", "1", "0", "USDC", t - 2, start = "0")
            info.entry(t - 1, """{"type":"spotTransfer","user":"$address","destination":"$other","token":"HYPE","amount":"1"}""")
            info.fill("@107", 90, "B", "20", "1", "0", "USDC", t, start = "0")
            info.fill("@107", 10, "A", "20", "1", "0", "USDC", t, start = "1")
            info.balances += balance("USDC", 0, "20")
            refresh(app, info)

            assertEquals(listOf("1", "90", "10"), hypeTradeIdsByOrder(app))
            assertTrue(activities(app).none { ":gap:" in it.id.value })
        }
    }

    @Test
    fun anUnverifiedRoundTripRemainsProvisionalWithoutInferringAnIntramomentInflow() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val info = FakeInfo()
            val t = now - 1_000_000L
            info.fill("@107", 90, "B", "20", "1", "0", "USDC", t, start = "0")
            info.fill("@107", 10, "A", "20", "1", "0", "USDC", t, start = "1")
            // The snapshot cannot establish either opening position from the recorded movements.
            info.balances += balance("HYPE", 150, "2")
            refresh(app, info)

            assertEquals(2, tradesByOrder(app).size)
            assertEquals(tradesByOrder(app).map { it.id }.toSet(), uncertainOrder(app).toSet())
            assertTrue(activities(app).none { ":gap:USDC:" in it.id.value })
        }
    }

    @Test
    fun gapsOfOneMomentAreOneInflow() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val info = FakeInfo()
            val t = now - 1_000_000L
            // Two sales of PURR in one millisecond, neither explained by earlier records.
            info.fill("PURR/USDC", 3, "A", "0.2", "100", "0", "USDC", t)
            info.fill("PURR/USDC", 5, "A", "0.2", "100", "0", "USDC", t)
            info.balances += balance("USDC", 0, "40.0")
            refresh(app, info)
            val gaps = activities(app).filter { ":gap:PURR:" in it.id.value }
            assertEquals(1, gaps.size)
            assertEquals(
                units("200").toString(),
                gaps
                    .single()
                    .movements
                    .single()
                    .amount.atomicUnits
                    .toString(),
            )
            assertEquals(null, balances(app)["unlisted:hyperliquid:PURR"])
        }
    }

    @Test
    fun aCompleteHistoryUnderTheFillLimitIsNotAGap() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setUp(db)
            val info = FakeInfo()
            val t = now - 50_000_000L
            // Pages of 2,000 are cut at their last moment, so each boundary fill is read twice but counted once.
            repeat(9_996) { info.fill("ETH", it.toLong() + 10, "B", "3000", "0.01", "0.01", "USDC", t + it * 3L) }
            refresh(app, info)
            assertNull(app.exchanges.streamEnds(account)[HyperliquidDecoder.FILLS])
            assertTrue(info.requests.count { it.type == "userFillsByTime" } > 5)
        }
    }

    @Test
    fun onlyAccountsAndSubaccountsCanBeConnected() {
        val info = FakeInfo()
        val check = { HyperliquidProvider.checkAddress(address.uppercase().replace("0X", "0x")) { info.post(it) } }
        assertEquals(address, check().uid)
        info.role = "subAccount"
        assertEquals(address, check().uid)
        listOf("agent", "vault", "missing").forEach { role ->
            info.role = role
            assertFailsWith<IllegalArgumentException>(role) { check() }
        }
        assertFailsWith<IllegalArgumentException> { HyperliquidProvider.checkAddress("0x1234") { info.post(it) } }
        assertTrue(ExchangeKind.HYPERLIQUID.validIdentity(address))
        assertFalse(ExchangeKind.HYPERLIQUID.validIdentity(address.uppercase()))
    }

    @Test
    fun requestsOutsideTheAllowlistCannotBeBuilt() {
        assertFailsWith<IllegalArgumentException> { HyperliquidRequest("order", "{\"type\":\"order\"}") }
        assertFailsWith<IllegalArgumentException> { Hyperliquid.fills(address, 10, 5) }
        assertTrue(Hyperliquid.fills(address, 0, 5).body.contains("\"aggregateByTime\":false"))
    }
}
