package io.valroot.core.exchange.hyperliquid

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.exchange.ExchangeAssets
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.ExchangePooledPeriod
import io.valroot.core.exchange.ExchangeRow
import io.valroot.core.exchange.ExchangeSnapshot
import io.valroot.core.exchange.ExchangeStreamState
import io.valroot.core.futures.FuturesSource
import io.valroot.core.market.CandleStore
import io.valroot.core.market.MarketCandle
import io.valroot.core.market.PriceObservation
import io.valroot.core.model.AccountId
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.OwnerId
import io.valroot.core.model.Price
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
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HyperliquidHistoricalValuationTest {
    private val kind = ExchangeKind.HYPERLIQUID
    private val account = AccountId("hypercore")
    private val address = "0x0000000000000000000000000000000000000001"
    private val now = 300_000L

    @Test fun historicalMarksAndSameSnapshotPnlDoNotCountSettledCashOrReportedPnlTwice() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { now }
            app.snapshot()
            val owner = OwnerId("owner")
            app.accounts.saveOwner(Owner(owner, "Owner"))
            app.accounts.saveAccountAndTarget(
                Account(account, owner, "HyperCore", AccountKind.ACCOUNT),
                TrackingTarget(
                    TrackingTargetId("exchange"),
                    account,
                    TargetIdentity(kind.network, "uid", address),
                    TargetRole.LEAF,
                    "HyperCore",
                ),
            )
            app.exchanges.chooseCoin(kind.id, "USDC", "usd-coin")
            val deposit = """{"time":500,"delta":{"type":"deposit","usdc":"1000"}}"""
            val fill =
                """{"coin":"ETH","tid":1,"side":"B","time":1000,"px":"100","sz":"2",
                |"startPosition":"0","fee":"1","feeToken":"USDC"}
                """.trimMargin()
            val funding = """{"time":1500,"delta":{"coin":"ETH","usdc":"-3"}}"""
            app.exchanges.savePage(
                kind,
                account,
                address,
                listOf(
                    ExchangeRow(HyperliquidDecoder.LEDGER, "deposit", 500, deposit, ""),
                    ExchangeRow(HyperliquidDecoder.PERP_FILLS, "ETH:1:B", 1000, fill, ""),
                    ExchangeRow(HyperliquidPerps.FUNDING, "funding:ETH:1500", 1500, funding, ""),
                ),
                HyperliquidDecoder.VERSION,
                ExchangeStreamState(HyperliquidDecoder.FILLS, 1000, now, true, 0),
                emptyMap(),
            )
            app.exchanges.applyHistory(
                kind,
                account,
                address,
                ExchangeSnapshot(now, emptyList(), reconcilable = false, pooledPeriods = listOf(ExchangePooledPeriod(0))),
            )
            val usdc = ExchangeAssets.asset("usd-coin")
            app.prices.recordManual(
                PriceObservation("usdc", Price(usdc, AssetId("USD"), ExactDecimal.parse("1")), null, 0, 0, true),
            )
            val store = CandleStore(db)
            val price = ExactDecimal.parse("110")
            store.save(
                store.series(HyperliquidPerpPrices.SOURCE, "ETH", "USDC", 60_000),
                listOf(MarketCandle(0, 60_000, price, price, price, price)),
            )
            val perpState =
                """{"marginSummary":{"accountValue":"0"},"assetPositions":[
                |{"position":{"coin":"ETH","szi":"2","entryPx":"100","unrealizedPnl":"-10"}}]}
                """.trimMargin()
            app.futures.saveSnapshot(account, FuturesSource.API, HyperliquidPerps.snapshot(perpState, now, emptyList()))
            app.exchanges.recordReportedBalances(
                kind,
                account,
                now,
                mapOf("USDC" to ExactDecimal.parse("986")),
                Hyperliquid.BALANCE_PROVIDER,
            )

            val (estimated, missing, present) = app.analytics.historySeries(listOf(60_000, 120_000, now))

            fun value(point: io.valroot.core.application.HistoryPoint) = requireNotNull(point.valuations.single { it.asset == usdc }.value)
            assertEquals(0, value(estimated).compareTo(ExactDecimal.parse("1016")))
            assertTrue(estimated.historicalPerpPnlEstimated)
            assertFalse(estimated.historicalPerpPnlIncomplete)
            assertEquals(0, value(missing).compareTo(ExactDecimal.parse("996")))
            assertTrue(missing.historicalPerpPnlIncomplete)
            assertEquals(0, value(present).compareTo(ExactDecimal.parse("986")))
            assertTrue(present.reportedBalanceDifferences.isEmpty())
        }
    }
}
