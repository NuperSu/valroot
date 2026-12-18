package io.valroot.core.application

import io.valroot.core.bitcoin.BITCOIN_ASSET
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.ExchangeStreamState
import io.valroot.core.futures.FuturesCash
import io.valroot.core.futures.FuturesCashKind
import io.valroot.core.futures.FuturesPosition
import io.valroot.core.futures.FuturesProduct
import io.valroot.core.futures.FuturesSide
import io.valroot.core.futures.FuturesSnapshot
import io.valroot.core.futures.FuturesSource
import io.valroot.core.market.PriceObservation
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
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
import kotlin.math.abs
import kotlin.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PortfolioPerformanceTest {
    private val day = 86_400_000L
    private val hour = 3_600_000L
    private val usd = AssetId("USD")
    private val wallet = AccountId("wallet-a")
    private val other = AccountId("wallet-b")
    private val now = 20 * day

    @Test fun annualXirrUsesUtcDatesAndNetsSameDayCashFlows() {
        val start = 23 * hour
        val end = 365 * day + hour
        val flowDay = 180L
        val result =
            periodRates(
                start,
                end,
                decimal("1000"),
                decimal("1250"),
                listOf(ValuedCashFlow(flowDay * day + hour, decimal("300")), ValuedCashFlow(flowDay * day + 23 * hour, decimal("-200"))),
            )
        val annual = assertNotNull(result.annual)
        assertEquals(ReturnStatus.OK, result.status)
        assertEquals(annual, assertNotNull(result.period), 1e-10)
        // ACT/365 at the UTC dates: not the (almost one day shorter) number of hours in this fixture.
        val residual = -1000 - 100 / (1 + annual).pow(180.0 / 365) + 1250 / (1 + annual)
        assertTrue(abs(residual) < 1e-7, "NPV residual = $residual")
        assertEquals(
            annual,
            assertNotNull(
                periodRates(start, end, decimal("1000"), decimal("1250"), listOf(ValuedCashFlow(flowDay * day, decimal("100")))).annual,
            ),
            1e-12,
        )
    }

    @Test fun aTwoYearInvestmentKeepsThePeriodGainSeparateFromAnnualXirr() {
        val result = periodRates(0, 730 * day, decimal("1000"), decimal("1210"), emptyList())
        assertEquals(0.21, assertNotNull(result.period), 1e-12)
        assertEquals(0.10, assertNotNull(result.annual), 1e-12)
        val unchanged = periodRates(0, 730 * day, decimal("1000"), decimal("1000"), emptyList())
        assertEquals(0.0, unchanged.annual)
    }

    @Test fun supportsLargeAndNearCompleteLossRatesWithoutArbitraryAmbiguousRoots() {
        for (price in listOf(1e-8, 1e12)) {
            val (rate, status) = InternalRate.solve(listOf(DatedFlow(0.0, -1.0), DatedFlow(1.0, price)))
            assertEquals(ReturnStatus.OK, status)
            assertEquals(price, 1 + assertNotNull(rate), maxOf(price * 1e-9, 1e-15))
        }
        // Roots in discount factor x are ~0.5 and ~1e-17. The second rate is beyond the finite search.
        val rates = InternalRate.solve(listOf(DatedFlow(0.0, -5e-18), DatedFlow(1.0, 0.5), DatedFlow(2.0, -1.0)))
        assertNull(rates.first)
        assertTrue(rates.second in setOf(ReturnStatus.NO_UNIQUE_RATE, ReturnStatus.UNVERIFIED_RATE))
    }

    @Test fun enormousExactAmountsAreScaledBeforeFloatingPointAndNegativeEquityIsExplicit() {
        val magnitude = "0".repeat(360)
        val result =
            periodRates(
                0,
                365 * day,
                decimal("10$magnitude"),
                decimal("13$magnitude"),
                listOf(ValuedCashFlow(100 * day, decimal("2$magnitude")), ValuedCashFlow(200 * day, decimal("-1$magnitude"))),
            )
        val rate = assertNotNull(result.annual)
        val residual = -10 - 2 / (1 + rate).pow(100.0 / 365) + 1 / (1 + rate).pow(200.0 / 365) + 13 / (1 + rate)
        assertTrue(abs(residual) < 1e-8)
        val debt = periodRates(0, day, decimal("100"), decimal("-5"), emptyList())
        assertEquals(ReturnStatus.NEGATIVE_EQUITY, debt.status)
        assertNull(debt.period)
    }

    @Test fun btcMatchesExternalCashAtItsTimeButDoesNotMatchInternalTransfersOrFees() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setup(db)
            app.transactions.saveTransaction(draft("opening", TransactionType.DEPOSIT, "1000", 9))
            app.transactions.saveTransaction(draft("contribution", TransactionType.DEPOSIT, "300", 12))
            app.transactions.saveTransaction(draft("between-wallets", TransactionType.TRANSFER, "100", 13).copy(destination = other))
            app.transactions.saveTransaction(
                draft("withdrawal", TransactionType.WITHDRAWAL, "450", 16).copy(feeAsset = usd, feeQuantity = decimal("10")),
            )
            for ((date, btcPrice) in listOf(10L to "100", 12L to "150", 16L to "250", 20L to "300")) {
                saveBitcoinPrice(app, date, btcPrice)
            }
            val result = app.analytics.performanceComparison(null, 10 * day, now, listOf(12 * day, 15 * day, 16 * day))
            val returns = result.returns
            val comparator = result.bitcoin
            assertTrue(returns.complete)
            assertDecimal("1000", returns.startValue)
            assertDecimal("300", returns.contributions)
            assertDecimal("450", returns.withdrawals)
            assertDecimal("840", returns.endValue)
            assertDecimal("-10", returns.gain)
            assertEquals(listOf(12 * day, 16 * day), result.externalFlows?.map { it.atMillis })
            assertEquals(BitcoinBenchmarkStatus.OK, comparator.matchedStatus)
            assertEquals(BitcoinBenchmarkStatus.OK, comparator.marketStatus)
            assertEquals(2.0, assertNotNull(comparator.marketPriceReturn), 1e-10)
            // 10 BTC bought at the start; add 2 BTC at 150; sell 1.8 BTC at 250; 10.2 BTC worth 3060 at the end.
            assertDecimal("3060", comparator.matchedEndValue)
            assertDecimal("-2220", comparator.difference)
            assertEquals(-2220.0 / 3060, assertNotNull(comparator.differenceRatio), 1e-12)
            val gap = comparator.points.single { it.atMillis == 15 * day }
            assertDecimal("1300", gap.actualValue)
            assertNull(gap.matchedValue)
            assertNull(gap.marketIndex)
            assertDecimal("2550", comparator.points.single { it.atMillis == 16 * day }.matchedValue)
        }
    }

    @Test fun missingRequiredBtcQuoteAndOverdrawingBenchmarkNeverInventAnEndingValue() {
        for (failure in listOf(BitcoinBenchmarkStatus.MISSING_BTC_PRICE, BitcoinBenchmarkStatus.WITHDRAWAL_EXCEEDS_VALUE)) {
            BundledSqliteDatabase(":memory:").use { db ->
                val app = setup(db)
                app.transactions.saveTransaction(draft("opening", TransactionType.DEPOSIT, "1000", 9))
                app.transactions.saveTransaction(draft("withdraw", TransactionType.WITHDRAWAL, "200", 15))
                saveBitcoinPrice(app, 10, "100")
                if (failure == BitcoinBenchmarkStatus.WITHDRAWAL_EXCEEDS_VALUE) saveBitcoinPrice(app, 15, "10")
                saveBitcoinPrice(app, 20, "200")
                val result = app.analytics.performanceComparison(null, 10 * day, now)
                assertTrue(result.returns.complete)
                assertDecimal("800", result.bitcoin.actualEndValue)
                assertEquals(BitcoinBenchmarkStatus.OK, result.bitcoin.marketStatus)
                assertEquals(failure, result.bitcoin.matchedStatus)
                assertNull(result.bitcoin.matchedEndValue)
                assertNull(result.bitcoin.difference)
                assertNull(
                    result.bitcoin.points
                        .last()
                        .matchedValue,
                )
            }
        }
    }

    @Test fun receivingCapitalAfterTheOpeningNeedsBtcAtTheContributionNotAtTheEmptyStart() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setup(db)
            app.transactions.saveTransaction(draft("contribution", TransactionType.DEPOSIT, "1000", 15))
            saveBitcoinPrice(app, 15, "100")
            saveBitcoinPrice(app, 20, "200")
            val result = app.analytics.performanceComparison(null, 10 * day, now)
            assertEquals(BitcoinBenchmarkStatus.OK, result.bitcoin.matchedStatus)
            assertEquals(BitcoinBenchmarkStatus.MISSING_BTC_PRICE, result.bitcoin.marketStatus)
            assertDecimal("2000", result.bitcoin.matchedEndValue)
            assertDecimal(
                "0",
                result.bitcoin.points
                    .first()
                    .matchedValue,
            )
            assertNull(result.bitcoin.marketPriceReturn)
        }
    }

    @Test fun btcDenominationDoesNotPretendBtcHasAnIndependentMarketReturnAgainstItself() {
        val opening = decimal("0.5")
        val actual = decimal("0.75")
        val returns =
            MoneyWeightedReturn(
                0,
                day,
                BITCOIN_ASSET,
                opening,
                actual,
                decimal("0"),
                decimal("0"),
                actual - opening,
                0.5,
                null,
                ReturnStatus.OK,
            )
        val benchmark =
            bitcoinBenchmark(
                PerformanceProjection(returns, emptyList(), mapOf(0L to opening, day to actual)),
                mapOf(0L to decimal("1"), day to decimal("1")),
                btcDisplayCurrency = true,
            )
        assertEquals(BitcoinBenchmarkStatus.BTC_DISPLAY_CURRENCY, benchmark.marketStatus)
        assertNull(benchmark.marketPriceReturn)
        assertEquals(BitcoinBenchmarkStatus.OK, benchmark.matchedStatus)
        assertDecimal("0.5", benchmark.matchedEndValue)
        assertDecimal("0.25", benchmark.difference)
        assertEquals(0.5, assertNotNull(benchmark.differenceRatio), 1e-12)
    }

    @Test fun calendarDoesNotNeedBtcPricesAndDoesNotPaintCashMovementsAsPerformance() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setup(db)
            app.transactions.saveTransaction(draft("opening", TransactionType.DEPOSIT, "100", 9))
            app.transactions.saveTransaction(draft("deposit", TransactionType.DEPOSIT, "50", 12))
            app.transactions.saveTransaction(draft("fee", TransactionType.FEE, "5", 13))
            app.transactions.saveTransaction(draft("withdrawal", TransactionType.WITHDRAWAL, "20", 15))
            val calendar = app.analytics.dailyPerformance(null, listOf(10L, 12L, 13L, 15L, 20L).map { it * day })
            assertTrue(calendar.complete)
            for ((point, gain) in calendar.points.zip(listOf("0", "-5", "0", "0"))) assertDecimal(gain, point.gain)
            for ((point, flow) in calendar.points.zip(listOf("50", "0", "-20", "0"))) assertDecimal(flow, point.netContribution)
            assertDecimal("100", calendar.points.first().openingValue)
            assertDecimal("150", calendar.points.first().closingValue)
            assertDecimal("50", calendar.points.first().contributions)
            assertDecimal("0", calendar.points.first().withdrawals)
            assertDecimal("20", calendar.points[2].withdrawals)
        }
    }

    @Test fun equalRecordedCollateralDoesNotVerifyUnmeasuredFundingOrDerivativeEquity() {
        for (funding in listOf(false, true)) {
            BundledSqliteDatabase(":memory:").use { db ->
                val app = setup(db)
                val venue = ExchangeKind.BYBIT
                app.transactions.saveTransaction(draft("opening", TransactionType.DEPOSIT, "1000", 9))
                val spotOnly = app.analytics.moneyWeightedReturn(null, 10 * day, now)
                assertTrue(spotOnly.complete)
                assertDecimal("1000", spotOnly.endValue)
                if (funding) {
                    app.futures.save(
                        wallet,
                        FuturesSource.API,
                        listOf(
                            FuturesCash(
                                venue,
                                FuturesProduct.LINEAR,
                                "BTCUSD",
                                "funding",
                                13 * day,
                                FuturesCashKind.FUNDING,
                                "USD",
                                decimal("50"),
                                true,
                                "Funding",
                                "{}",
                            ),
                        ),
                    )
                } else {
                    val position =
                        FuturesPosition(
                            FuturesProduct.LINEAR,
                            "BTCUSD",
                            FuturesSide.LONG,
                            decimal("1"),
                            decimal("100"),
                            decimal("130"),
                            null,
                            decimal("30"),
                            null,
                            null,
                            null,
                            "USD",
                        )
                    app.futures.saveSnapshot(
                        wallet,
                        FuturesSource.API,
                        FuturesSnapshot(venue, now, true, mapOf("USD" to decimal("1000")), listOf(position), emptyList()),
                    )
                }
                assertDecimal(
                    "1000",
                    app
                        .snapshot()
                        .valuations
                        .single()
                        .value,
                )
                val result = app.analytics.performanceComparison(null, 10 * day, now)
                assertEquals(1, result.returns.unmeasuredFuturesAccounts)
                assertTrue(!result.returns.complete)
                assertNull(result.returns.periodReturn)
                assertNull(result.externalFlows)
                assertEquals(BitcoinBenchmarkStatus.INCOMPLETE_PORTFOLIO, result.bitcoin.matchedStatus)
                val calendar = app.analytics.dailyPerformance(null, listOf(10 * day, 15 * day, now))
                assertTrue(!calendar.complete)
                assertTrue(calendar.points.all { it.gain == null })
            }
        }
    }

    @Test fun partialExchangeCoverageDisablesAFullComparisonUntilTheSavedStreamIsComplete() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = setup(db)
            val exchange = AccountId("linked-exchange")
            val kind = ExchangeKind.BYBIT
            app.accounts.saveAccountAndTarget(
                Account(exchange, OwnerId("owner"), "Linked exchange", AccountKind.ACCOUNT),
                TrackingTarget(
                    TrackingTargetId("exchange"),
                    exchange,
                    TargetIdentity(kind.network, "uid", "12345"),
                    TargetRole.LEAF,
                    "Linked exchange",
                ),
            )
            app.transactions.saveTransaction(draft("wallet-opening", TransactionType.DEPOSIT, "1000", 9))
            app.transactions.saveTransaction(draft("exchange-opening", TransactionType.DEPOSIT, "500", 9).copy(account = exchange))
            saveBitcoinPrice(app, 10, "100")
            saveBitcoinPrice(app, 20, "200")
            val stream = ExchangeStreamState("spot", 9 * day, now, false, 0)
            app.exchanges.saveStream(exchange, stream)
            val partial = app.analytics.performanceComparison(null, 10 * day, now)
            assertEquals(1, partial.returns.incompleteExchangeAccounts)
            assertTrue(!partial.returns.complete)
            assertDecimal("1000", partial.returns.endValue)
            assertNull(partial.externalFlows)
            assertNull(partial.bitcoin.matchedEndValue)

            app.exchanges.saveStream(exchange, stream.copy(complete = true))
            val complete = app.analytics.performanceComparison(null, 10 * day, now)
            assertTrue(complete.returns.complete)
            assertDecimal("1500", complete.returns.endValue)
            assertDecimal("3000", complete.bitcoin.matchedEndValue)
        }
    }

    private fun setup(db: BundledSqliteDatabase): PortfolioApplication {
        val app = PortfolioApplication(db) { now }
        app.snapshot()
        val owner = OwnerId("owner")
        app.accounts.saveOwner(Owner(owner, "Owner"))
        app.accounts.saveAccount(Account(wallet, owner, "First", AccountKind.WALLET))
        app.accounts.saveAccount(Account(other, owner, "Second", AccountKind.WALLET))
        return app
    }

    private fun draft(
        id: String,
        type: TransactionType,
        quantity: String,
        date: Long,
    ) = TransactionDraft(ActivityId(id), type, usd, wallet, decimal(quantity), date * day, usd)

    private fun saveBitcoinPrice(
        app: PortfolioApplication,
        date: Long,
        price: String,
    ) {
        app.prices.recordManual(
            PriceObservation("btc-$date", Price(BITCOIN_ASSET, usd, decimal(price)), null, date * day, date * day, true),
        )
    }

    private fun assertDecimal(
        expected: String,
        actual: ExactDecimal?,
    ) {
        assertEquals(0, decimal(expected).compareTo(assertNotNull(actual)), "expected $expected, got $actual")
    }

    private fun decimal(text: String) = ExactDecimal.parse(text)
}
