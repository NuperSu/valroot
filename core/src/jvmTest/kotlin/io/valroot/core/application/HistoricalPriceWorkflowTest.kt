package io.valroot.core.application

import io.valroot.core.accounting.QuoteValue
import io.valroot.core.accounting.Treatment
import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.ledger.Movement
import io.valroot.core.ledger.MovementRole
import io.valroot.core.market.CoingeckoProviderException
import io.valroot.core.market.CoingeckoProviderFailure
import io.valroot.core.market.CoingeckoTransport
import io.valroot.core.market.PriceObservation
import io.valroot.core.market.PriceStatus
import io.valroot.core.market.SAVED_PRICES
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.EventId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.OwnerId
import io.valroot.core.model.Price
import io.valroot.core.model.Rational
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.storage.BundledSqliteDatabase
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HistoricalPriceWorkflowTest {
    @Test fun applicationUsesMostRecentProviderPriceForCurrentAndHistory() {
        BundledSqliteDatabase(":memory:").use { db ->
            val clock = 1_710_000_000_000L
            val app = PortfolioApplication(db) { clock }
            app.demo.seed()
            app.prices.useProvider(btc, usd)
            val market =
                io.valroot.core.market
                    .MarketRepository(db)
            market.recordPrice(
                PriceObservation(
                    "kraken-old",
                    Price(btc, usd, ExactDecimal.parse("40000")),
                    io.valroot.core.model
                        .ProviderId("kraken"),
                    clock - 3_600_000,
                    clock,
                ),
            )
            market.recordPrice(
                PriceObservation(
                    "gecko-new",
                    Price(btc, usd, ExactDecimal.parse("41000")),
                    io.valroot.core.model
                        .ProviderId("coingecko"),
                    clock - 1_800_000,
                    clock,
                ),
            )
            assertEquals(
                "coingecko:bitcoin:btc:USD:${clock - 1_800_000}",
                app
                    .snapshot()
                    .valuations
                    .single()
                    .price
                    ?.id,
            )
            assertEquals(
                "coingecko:bitcoin:btc:USD:${clock - 1_800_000}",
                app
                    .analytics
                    .historySeries(listOf(clock))
                    .single()
                    .valuations
                    .single()
                    .price
                    ?.id,
            )
        }
    }

    /**
     * A chart sample earlier today keeps an asset whose last price was saved hours before it; dropping the asset made the
     * day's line fall and jump back between price refreshes. Only the present sample needs a two-hour-old quote.
     */
    @Test fun earlierSamplesTodayCarryTheLastPriceWhileThePresentOneNeedsARecentQuote() {
        BundledSqliteDatabase(":memory:").use { db ->
            val saved = 1_710_000_000_000L
            var clock = saved
            val app = PortfolioApplication(db) { clock }
            app.demo.seed()
            clock = saved + 10 * 3_600_000L
            val earlier = saved + 3 * 3_600_000L
            val points = app.analytics.historySeries(listOf(earlier, clock))
            assertEquals(PriceStatus.FRESH, points[0].valuations.single().priceStatus)
            assertEquals(points[0].valuations, app.analytics.history(earlier))
            assertEquals(points[1].valuations, app.analytics.history(clock))
            assertEquals(PriceStatus.STALE, points[1].valuations.single().priceStatus)
            assertEquals(
                PriceStatus.STALE,
                app
                    .snapshot()
                    .valuations
                    .single()
                    .priceStatus,
            )
        }
    }

    @Test fun currentValuationRequiresRecentQuoteWhileHistoricalDailyPricesRemainUsable() {
        BundledSqliteDatabase(":memory:").use { db ->
            var clock = 1_710_000_000_000L
            val app = PortfolioApplication(db) { clock }
            app.demo.seed()
            assertEquals(
                PriceStatus.FRESH,
                app
                    .snapshot()
                    .valuations
                    .single()
                    .priceStatus,
            )
            clock += 2 * 3_600_000L + 1
            assertEquals(
                PriceStatus.STALE,
                app
                    .snapshot()
                    .valuations
                    .single()
                    .priceStatus,
            )
            // The same quote at the same instant has one status on every view.
            assertEquals(
                PriceStatus.STALE,
                app.analytics
                    .history(clock)
                    .single()
                    .priceStatus,
            )
            assertEquals(
                PriceStatus.STALE,
                app
                    .analytics
                    .historySeries(listOf(clock))
                    .single()
                    .valuations
                    .single()
                    .priceStatus,
            )
            assertTrue(
                app
                    .accounting
                    .report()
                    .report.valuations
                    .all { it.value == null },
            )
        }
    }

    @Test fun rangeImportStoresIntradayPricesExactlyAndRejectsInvalidOrCancelledBatches() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { now }
            app.prices.setSourceConsent(true)
            val payload = """{"prices":[[$day,42000.125],[${day + 3_600_000},4.25e4]]}"""
            val count =
                app.prices.fetchHistory({ url ->
                    assertEquals("https://api.coingecko.com/api/v3/coins/bitcoin/market_chart?vs_currency=usd&days=90", url)
                    payload
                }, btc, usd, 90)
            assertEquals(2, count)
            val stored = db.query("SELECT valid_at,value FROM $SAVED_PRICES ORDER BY valid_at")
            assertEquals(listOf(day.toString(), "42000.125"), stored[0])
            assertEquals(listOf((day + 3_600_000).toString(), "42500"), stored[1])
            val owner = OwnerId("owner")
            val account = AccountId("account")
            app.accounts.saveOwner(Owner(owner, "Owner"))
            app.accounts.saveAccount(Account(account, owner, "Account", AccountKind.ACCOUNT))
            app.transactions.saveManualActivity(
                Activity(
                    ActivityId("deposit"),
                    day - 1,
                    "deposit",
                    ActivityKind.DEPOSIT,
                    ActivityStatus.CONFIRMED,
                    listOf(
                        Movement(EventId("deposit"), account, AtomicAmount(btc, ExactInteger.parse("100000000")), MovementRole.TRANSFER),
                    ),
                    emptySet(),
                    null,
                    true,
                ),
            )
            val history = app.analytics.historySeries(listOf(day, day + 3_600_000))
            assertEquals(ExactDecimal.parse("42000.12500000000"), history[0].valuations.single().value)
            assertEquals(ExactDecimal.parse("42500.00000000"), history[1].valuations.single().value)
            assertFailsWith<CoingeckoProviderException> {
                app.prices.fetchHistory({ """{"prices":[[$day,5],[$day,6]]}""" }, btc, usd, 90)
            }
            var checks = 0
            assertFailsWith<CoingeckoProviderException> {
                app.prices.fetchHistory({ payload }, btc, usd, 90) {
                    if (++checks == 3) throw CoingeckoProviderException(CoingeckoProviderFailure.CANCELLED)
                }
            }
            assertEquals(stored, db.query("SELECT valid_at,value FROM $SAVED_PRICES ORDER BY valid_at"))
        }
    }

    @Test fun anyCoinWithACoinGeckoIdFetchesItsHistory() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { now }
            app.prices.setSourceConsent(true)
            app.assets.ensureDefaults()
            val eth =
                io.valroot.core.model
                    .AssetId("coingecko:ethereum")
            io.valroot.core.market.MarketRepository(db).registerAsset(
                io.valroot.core.market.AssetDefinition(
                    eth,
                    io.valroot.core.market.AssetIdentity(
                        io.valroot.core.market.AssetKind.NATIVE,
                        io.valroot.core.model
                            .NetworkId("ethereum"),
                        "ethereum",
                    ),
                ),
                io.valroot.core.market
                    .AssetMetadata("ETH", "Ethereum", 18, 0),
            )
            var requested = ""
            val count =
                app.prices.fetchHistory(
                    { url ->
                        requested = url
                        """{"prices":[[$day,3000.5]]}"""
                    },
                    io.valroot.core.model
                        .AssetId("coingecko:ethereum"),
                    usd,
                    30,
                )
            assertEquals(1, count)
            assertEquals("https://api.coingecko.com/api/v3/coins/ethereum/market_chart?vs_currency=usd&days=30", requested)
            assertFailsWith<IllegalArgumentException> {
                app.prices.fetchHistory(
                    { error("no request") },
                    io.valroot.core.model
                        .AssetId("eip155:1/erc20:0xunknown"),
                    usd,
                    30,
                )
            }
        }
    }

    private val day = 1_709_164_800_000L
    private val now = day + 43_200_000L
    private val btc = AssetId("bitcoin:btc")
    private val usd = AssetId("USD")
    private val response = """{"market_data":{"current_price":{"usd":42000.123456789,"eur":39000,"gbp":33000}}}"""

    @Test fun consentAndInputValidationPrecedeNetworkRequests() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { now }
            var requests = 0
            val transport =
                CoingeckoTransport {
                    requests++
                    response
                }
            assertFalse(app.prices.sourceConsent())
            app.sources.setConsent(true)
            assertFailsWith<IllegalArgumentException> { app.prices.fetchHistorical(transport, btc, usd, day) }
            app.prices.setSourceConsent(true)
            app.sources.setConsent(false)
            assertFailsWith<IllegalArgumentException> { app.prices.fetchHistorical(transport, btc, usd, day + 1) }
            assertFailsWith<IllegalArgumentException> { app.prices.fetchHistorical(transport, btc, usd, day + 86_400_000L) }
            assertFailsWith<IllegalArgumentException> { app.prices.fetchHistorical(transport, AssetId("unmapped"), usd, day) }
            assertFailsWith<IllegalArgumentException> { app.prices.fetchHistorical(transport, btc, usd, day - 366L * 86_400_000L) }
            assertEquals(0, requests)
            val result = app.prices.fetchHistorical(transport, btc, AssetId("EUR"), day)
            assertEquals(ExactDecimal.parse("39000"), result.observation!!.price.value)
            assertEquals(1, requests)
        }
    }

    @Test fun savedProviderQuoteValuesHoldingsAndOpenLotsOfflineAndManualOverridesWin() {
        val file = Files.createTempFile("valroot-historical-price", ".sqlite")
        val recentNow = day + 3_600_000L
        try {
            BundledSqliteDatabase(file.toString()).use { db ->
                val app = PortfolioApplication(db) { recentNow }
                val owner = OwnerId("owner")
                val account = AccountId("account")
                val event = EventId("buy")
                app.accounts.saveOwner(Owner(owner, "Owner"))
                app.accounts.saveAccount(Account(account, owner, "Account", AccountKind.ACCOUNT))
                app.transactions.saveManualActivity(
                    Activity(
                        ActivityId("buy"),
                        day - 1,
                        "purchase",
                        ActivityKind.OTHER,
                        ActivityStatus.CONFIRMED,
                        listOf(Movement(event, account, AtomicAmount(btc, ExactInteger.parse("100000000")), MovementRole.TRANSFER)),
                        emptySet(),
                        null,
                        true,
                    ),
                )
                app.accounting.saveTreatments(ActivityId("buy"), listOf(Treatment.Acquire(event, QuoteValue(usd, Rational.of("40000")))))
                app.prices.setSourceConsent(true)
                val result =
                    app.prices.fetchHistorical({ url ->
                        assertEquals("https://api.coingecko.com/api/v3/coins/bitcoin/history?date=29-02-2024&localization=false", url)
                        response
                    }, btc, usd, day)
                assertEquals(PriceStatus.FRESH, result.status)
                assertEquals(
                    ExactDecimal.parse("42000.12345678900000000"),
                    app
                        .snapshot()
                        .valuations
                        .single()
                        .value,
                )
                val valuation =
                    app
                        .accounting
                        .report()
                        .report.valuations
                        .single()
                assertEquals(Rational.fromDecimal(ExactDecimal.parse("42000.123456789")), valuation.value)
                assertEquals(Rational.fromDecimal(ExactDecimal.parse("2000.123456789")), valuation.unrealizedGain)
                app.prices.setSourceConsent(false)
            }
            BundledSqliteDatabase(file.toString()).use { db ->
                val app = PortfolioApplication(db) { recentNow }
                assertFalse(app.prices.sourceConsent())
                assertEquals(
                    ExactDecimal.parse("42000.12345678900000000"),
                    app
                        .snapshot()
                        .valuations
                        .single()
                        .value,
                )
                assertTrue(
                    app
                        .snapshot()
                        .valuations
                        .single()
                        .price!!
                        .providerId != null,
                )
                app.prices.recordManual(
                    PriceObservation("manual", Price(btc, usd, ExactDecimal.parse("43000")), null, day, recentNow, true),
                )
                assertEquals(
                    ExactDecimal.parse("43000.00000000"),
                    app
                        .snapshot()
                        .valuations
                        .single()
                        .value,
                )
            }
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test fun erasureAndConsentReplacementCancelInFlightObservations() {
        for (wipe in listOf(false, true)) {
            BundledSqliteDatabase(":memory:").use { db ->
                val app = PortfolioApplication(db) { now }
                app.prices.setSourceConsent(true)
                val failure =
                    assertFailsWith<CoingeckoProviderException> {
                        app.prices.fetchHistorical({
                            if (wipe) app.backup.wipe() else app.prices.setSourceConsent(false)
                            app.prices.setSourceConsent(true)
                            response
                        }, btc, usd, day)
                    }
                assertEquals(CoingeckoProviderFailure.CANCELLED, failure.failure)
                assertEquals("0", db.query("SELECT COUNT(*) FROM $SAVED_PRICES").single().single())
                if (wipe) assertEquals("0", db.query("SELECT COUNT(*) FROM market_assets").single().single())
            }
        }
    }

    @Test fun hostInvalidationCancelsAtCommitAndObservedTimeIsResponseCompletion() {
        BundledSqliteDatabase(":memory:").use { db ->
            var clock = now
            val app = PortfolioApplication(db) { clock }
            app.prices.setSourceConsent(true)
            var generation = 0
            val captured = generation
            assertFailsWith<CoingeckoProviderException> {
                app.prices.fetchHistorical({
                    generation++
                    response
                }, btc, usd, day, authorize = {
                    if (generation != captured) throw CoingeckoProviderException(CoingeckoProviderFailure.CANCELLED)
                })
            }
            assertEquals("0", db.query("SELECT COUNT(*) FROM $SAVED_PRICES").single().single())
            val first =
                app.prices.fetchHistorical({
                    clock += 1000
                    response
                }, btc, usd, day)
            assertEquals(now + 1000, first.observation!!.observedAtMillis)
            val second = app.prices.fetchHistorical({ response }, btc, usd, day)
            // The same day's price again is the same saved point, observed at the first fetch.
            assertEquals(first.observation.price, second.observation!!.price)
            assertEquals(listOf(listOf("1", (now + 1000).toString())), db.query("SELECT COUNT(*), MAX(observed_at) FROM $SAVED_PRICES"))
        }
    }

    @Test fun missingInvalidAndRateLimitedResultsDoNotRecordPrices() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { now }
            app.prices.setSourceConsent(true)
            assertEquals(PriceStatus.MISSING, app.prices.fetchHistorical({ "{}" }, btc, usd, day).status)
            assertEquals(
                CoingeckoProviderFailure.INVALID_RESPONSE,
                assertFailsWith<CoingeckoProviderException> {
                    app.prices.fetchHistorical({ "not JSON" }, btc, usd, day)
                }.failure,
            )
            assertEquals(
                CoingeckoProviderFailure.RATE_LIMITED,
                assertFailsWith<CoingeckoProviderException> {
                    app.prices.fetchHistorical({ throw CoingeckoProviderException(CoingeckoProviderFailure.RATE_LIMITED) }, btc, usd, day)
                }.failure,
            )
            assertEquals("0", db.query("SELECT COUNT(*) FROM $SAVED_PRICES").single().single())
        }
    }
}
