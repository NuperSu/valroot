package io.valroot.core.exchange.hyperliquid

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.exchange.ExchangeAssets
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.ExchangePooledPeriod
import io.valroot.core.exchange.ExchangeRow
import io.valroot.core.exchange.ExchangeSnapshot
import io.valroot.core.exchange.ExchangeStreamState
import io.valroot.core.ledger.ActivityRepository
import io.valroot.core.ledger.ActivityStatus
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
import kotlin.test.assertTrue

class HyperliquidFundingHistoryTest {
    private val kind = ExchangeKind.HYPERLIQUID
    private val account = AccountId("hypercore")
    private val address = "0x0000000000000000000000000000000000000001"
    private val usdc = ExchangeAssets.asset("usd-coin")
    private val now = 300_000L

    @Test
    fun fundingSettlesAtEachPaymentAndKeepsTheDailyLedgerTotal() {
        withFunding("-5") { db, app ->
            val activity = dailyFunding(db).single()
            assertEquals(90_000, activity.occurredAtEpochMillis)
            assertValues(app, "1000", "997", "997", "992", "992")
            ActivityRepository(db).save(activity.copy(status = ActivityStatus.REVERSED))
            assertValues(app, "1000", "1000", "1000", "1000", "1000")
        }
    }

    @Test
    fun aNetZeroDayStillHasIntradaySettlements() {
        withFunding("3") { db, app ->
            assertTrue(dailyFunding(db).isEmpty())
            assertValues(app, "1000", "997", "997", "1000", "1000")
        }
    }

    private fun dailyFunding(db: BundledSqliteDatabase) =
        ActivityRepository(db).currentPage().filter { HyperliquidPerpActivity.of(it.id) == HyperliquidPerpActivity.FUNDING }

    private fun assertValues(
        app: PortfolioApplication,
        vararg expected: String,
    ) {
        val actual = app.analytics.historySeries(listOf(1_999, 2_000, 60_000, 90_000, now))
        assertEquals(expected.size, actual.size)
        expected.zip(actual).forEach { (value, point) ->
            val amount = requireNotNull(point.valuations.single { it.asset == usdc }.value)
            assertEquals(0, amount.compareTo(ExactDecimal.parse(value)), "Value at ${point.atMillis} ms")
        }
    }

    private fun withFunding(
        secondPayment: String,
        block: (BundledSqliteDatabase, PortfolioApplication) -> Unit,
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
            val deposit = """{"time":500,"delta":{"type":"deposit","usdc":"1000"}}"""
            app.exchanges.savePage(
                kind,
                account,
                address,
                listOf(
                    ExchangeRow(HyperliquidDecoder.LEDGER, "deposit", 500, deposit, ""),
                    funding(2_000, "-3"),
                    funding(90_000, secondPayment),
                ),
                HyperliquidDecoder.VERSION,
                ExchangeStreamState(HyperliquidPerps.FUNDING, 2_000, now, true, 0),
                emptyMap(),
            )
            app.exchanges.applyHistory(
                kind,
                account,
                address,
                ExchangeSnapshot(now, emptyList(), reconcilable = false, pooledPeriods = listOf(ExchangePooledPeriod(0))),
            )
            app.prices.recordManual(
                PriceObservation("usdc", Price(usdc, AssetId("USD"), ExactDecimal.parse("1")), null, 0, 0, true),
            )
            block(db, app)
        }
    }

    private fun funding(
        at: Long,
        amount: String,
    ) = ExchangeRow(
        HyperliquidPerps.FUNDING,
        "funding:ETH:$at",
        at,
        """{"time":$at,"delta":{"coin":"ETH","usdc":"$amount"}}""",
        "",
    )
}
