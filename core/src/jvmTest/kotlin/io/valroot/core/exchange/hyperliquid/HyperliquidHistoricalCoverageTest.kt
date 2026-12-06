package io.valroot.core.exchange.hyperliquid

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.exchange.ExchangeAssets
import io.valroot.core.exchange.ExchangeBalance
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.ExchangePooledPeriod
import io.valroot.core.exchange.ExchangeRow
import io.valroot.core.exchange.ExchangeSnapshot
import io.valroot.core.exchange.ExchangeStreamState
import io.valroot.core.exchange.StreamEnd
import io.valroot.core.exchange.StreamEndReason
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

class HyperliquidHistoricalCoverageTest {
    private val kind = ExchangeKind.HYPERLIQUID
    private val account = AccountId("hypercore")
    private val address = "0x0000000000000000000000000000000000000001"
    private val usdc = ExchangeAssets.asset("usd-coin")
    private val now = 300_000L

    private fun fill(
        coin: String,
        at: Long,
        start: String,
    ) = ExchangeRow(
        HyperliquidDecoder.PERP_FILLS,
        "$coin:$at:B",
        at,
        """{"coin":"$coin","tid":$at,"side":"B","time":$at,"px":"100","sz":"2","startPosition":"$start","fee":"0","feeToken":"USDC"}""",
        "",
    )

    private fun fixture(
        rows: List<ExchangeRow>,
        assertions: (PortfolioApplication) -> Unit,
    ) {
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
            val deposit =
                ExchangeRow(
                    HyperliquidDecoder.LEDGER,
                    "deposit",
                    500,
                    """{"time":500,"delta":{"type":"deposit","usdc":"1000"}}""",
                    "",
                )
            app.exchanges.savePage(
                kind,
                account,
                address,
                listOf(deposit) + rows,
                HyperliquidDecoder.VERSION,
                ExchangeStreamState(HyperliquidDecoder.FILLS, 1000, now, true, 0),
                emptyMap(),
            )
            app.exchanges.applyHistory(
                kind,
                account,
                address,
                ExchangeSnapshot(
                    now,
                    listOf(ExchangeBalance(HyperliquidDecoder.WALLET_POOLED, "USDC", ExactDecimal.parse("1000"))),
                    reconcilable = false,
                    pooledPeriods = listOf(ExchangePooledPeriod(0)),
                ),
            )
            app.prices.recordManual(PriceObservation("usdc", Price(usdc, AssetId("USD"), ExactDecimal.parse("1")), null, 0, 0, true))
            val store = CandleStore(db)
            val mark = ExactDecimal.parse("110")
            store.save(
                store.series(HyperliquidPerpPrices.SOURCE, "BTC", "USDC", 60_000),
                listOf(MarketCandle(0, 60_000, mark, mark, mark, mark)),
            )
            assertions(app)
        }
    }

    @Test fun missingOpeningOfSecondInstrumentIsIncomplete() =
        fixture(listOf(fill("BTC", 1000, "0"), fill("ETH", 100000, "5"))) { app ->
            val point = app.analytics.historySeries(listOf(60_000)).single()
            assertFalse(point.historicalPerpPnlEstimated)
            assertTrue(point.historicalPerpPnlIncomplete)
            assertEquals(
                0,
                point.valuations
                    .single { it.asset == usdc }
                    .value!!
                    .compareTo(ExactDecimal.parse("1000")),
            )
        }

    @Test fun gapDoesNotReplayStalePositionAfterItsEnd() =
        fixture(listOf(fill("BTC", 1000, "0"))) { app ->
            app.exchanges.saveStreamEnd(
                account,
                StreamEnd(HyperliquidDecoder.FILLS, StreamEndReason.GAP, 0, "Missing fills", 0, 50_000, Long.MAX_VALUE, 1),
            )
            val (gap, after) = app.analytics.historySeries(listOf(50_000, 60_000))
            assertTrue(gap.historicalPerpPnlIncomplete)
            assertTrue(after.historicalPerpPnlIncomplete)
            assertFalse(after.historicalPerpPnlEstimated)
        }

    @Test fun uncoveredTailIsIncompleteEvenWhenReplayIsFlat() =
        fixture(emptyList()) { app ->
            app.exchanges.saveCursor(account, HyperliquidPerpSync.ROWS, "1")
            app.exchanges.savePage(
                kind,
                account,
                address,
                emptyList(),
                HyperliquidDecoder.VERSION,
                ExchangeStreamState(HyperliquidDecoder.FILLS, 1000, 50_000, true, 0),
                emptyMap(),
            )
            val point = app.analytics.historySeries(listOf(60_000)).single()
            assertTrue(point.historicalPerpPnlIncomplete)
        }

    @Test fun missingRawBackfillIsIncompleteEvenWhenReplayIsFlat() =
        fixture(emptyList()) { app ->
            val point = app.analytics.historySeries(listOf(60_000)).single()
            assertTrue(point.historicalPerpPnlIncomplete)
        }

    @Test fun pendingRawBackfillDoesNotTreatRetainedFillsAsComplete() =
        fixture(listOf(fill("BTC", 1000, "0"))) { app ->
            app.exchanges.saveCursor(account, HyperliquidPerpSync.BACKFILL_TO, "100000")
            val point = app.analytics.historySeries(listOf(60_000)).single()
            assertTrue(point.historicalPerpPnlIncomplete)
            assertFalse(point.historicalPerpPnlEstimated)
        }

    @Test fun completedEmptyRawHistoryCanBeFlat() =
        fixture(emptyList()) { app ->
            app.exchanges.saveCursor(account, HyperliquidPerpSync.ROWS, "1")
            val point = app.analytics.historySeries(listOf(60_000)).single()
            assertFalse(point.historicalPerpPnlIncomplete)
            assertFalse(point.historicalPerpPnlEstimated)
        }
}
