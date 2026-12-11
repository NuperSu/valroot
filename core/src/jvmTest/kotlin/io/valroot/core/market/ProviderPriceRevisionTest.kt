package io.valroot.core.market

import io.valroot.core.backup.PortableBackup
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.Price
import io.valroot.core.model.ProviderId
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.core.storage.Store
import kotlin.test.Test
import kotlin.test.assertEquals

class ProviderPriceRevisionTest {
    private val btc = AssetId("btc")
    private val usd = AssetId("usd")
    private val provider = ProviderId("provider")
    private val policy = PricePolicy(listOf(provider), 100)

    @Test fun aChangedPriceAtASavedTimeReplacesItInEveryLookupAndSurvivesBackup() {
        BundledSqliteDatabase(":memory:").use { db ->
            Store(db)
            val market = MarketRepository(db)
            register(market)
            market.recordPrice(point("10"))
            for (value in listOf("20", "30", "10")) {
                market.recordChangedProviderPrices(listOf(point(value)))
                market.recordChangedProviderPrices(listOf(point(value)))
                assertLookups(market, value)
            }
            assertEquals("1", db.query("SELECT COUNT(*) FROM $SAVED_PRICES").single().single())
            val body = PortableBackup.discover(db).export(db)
            BundledSqliteDatabase(":memory:").use { restored ->
                Store(restored)
                MarketRepository(restored)
                PortableBackup.discover(restored).restoreToStaging(restored, body)
                val repository = MarketRepository(restored)
                assertLookups(repository, "10")
                repository.recordChangedProviderPrices(listOf(point("40")))
                assertLookups(repository, "40")
            }
        }
    }

    /** Older databases and backups keep provider prices in `market_prices`; opening moves them to the compact store. */
    @Test fun olderBackupWithProviderRowsAndNoRevisionColumnRestoresAndAcceptsCorrections() {
        BundledSqliteDatabase(":memory:").use { db ->
            Store(db)
            val market = MarketRepository(db)
            register(market)
            // Two corrections at one time, as older versions saved them: the later observation is kept.
            for ((id, value, observed) in listOf(Triple("old", "5", "15"), Triple("point", "10", "20"))) {
                db.execute(
                    "INSERT INTO market_prices (id, base_asset, quote_asset, value, provider, valid_at, observed_at, manual) " +
                        "VALUES (?, 'btc', 'usd', ?, 'provider', 10, ?, 0)",
                    listOf(id, value, observed),
                )
            }
            db.execute("DROP INDEX market_prices_revision")
            db.execute("ALTER TABLE market_prices DROP COLUMN revision")
            val body = PortableBackup.discover(db).export(db)
            BundledSqliteDatabase(":memory:").use { restored ->
                Store(restored)
                MarketRepository(restored)
                PortableBackup.discover(restored).restoreToStaging(restored, body)
                val repository = MarketRepository(restored)
                assertLookups(repository, "10")
                repository.recordChangedProviderPrices(listOf(point("20")))
                assertLookups(repository, "20")
                assertEquals("0", restored.query("SELECT COUNT(*) FROM market_prices").single().single())
            }
            // Opening an existing database also supplies the default and moves its provider rows.
            assertLookups(MarketRepository(db), "10")
            assertEquals("0", db.query("SELECT COUNT(*) FROM market_prices").single().single())
        }
    }

    @Test fun equalPricesAdvanceConfirmationWithoutChangingVisibilityOrReportingChanges() {
        BundledSqliteDatabase(":memory:").use { db ->
            Store(db)
            val market = MarketRepository(db)
            register(market)
            val store = ProviderPriceStore(db)
            assertEquals(true, store.record(point("10").copy(observedAtMillis = 100)))
            assertEquals(false, store.record(point("10").copy(observedAtMillis = 300)))
            assertEquals(false, store.record(point("20").copy(observedAtMillis = 200)))
            assertEquals(
                "10",
                market
                    .lookup(btc, usd, 10, 300, policy)
                    .observation
                    ?.price
                    ?.value
                    .toString(),
            )
            assertEquals(100, market.lookup(btc, usd, 10, 100, policy).observation?.observedAtMillis)
            val writes = db.query("SELECT total_changes()").single().single()
            market.recordChangedProviderPrices(listOf(point("10").copy(observedAtMillis = 300)))
            assertEquals(writes, db.query("SELECT total_changes()").single().single())
            assertEquals(true, store.record(point("30").copy(observedAtMillis = 400)))
            assertEquals(
                "30",
                market
                    .lookup(btc, usd, 10, 400, policy)
                    .observation
                    ?.price
                    ?.value
                    .toString(),
            )
        }
    }

    @Test fun confirmationWatermarksSurviveBackupAndOlderCompactBackupsRemainRestorable() {
        for (older in listOf(false, true)) {
            BundledSqliteDatabase(":memory:").use { db ->
                Store(db)
                val market = MarketRepository(db)
                register(market)
                market.recordChangedProviderPrices(listOf(point("10").copy(observedAtMillis = 100)))
                market.recordChangedProviderPrices(listOf(point("10").copy(observedAtMillis = 300)))
                if (older) db.execute("ALTER TABLE price_points DROP COLUMN confirmed_at")
                val body = PortableBackup.discover(db).export(db)
                BundledSqliteDatabase(":memory:").use { restored ->
                    Store(restored)
                    MarketRepository(restored)
                    PortableBackup.discover(restored).restoreToStaging(restored, body)
                    val repository = MarketRepository(restored)
                    assertEquals(
                        "10",
                        repository
                            .lookup(btc, usd, 10, 100, policy)
                            .observation
                            ?.price
                            ?.value
                            .toString(),
                    )
                    repository.recordChangedProviderPrices(listOf(point("20").copy(observedAtMillis = 200)))
                    assertEquals(
                        if (older) "20" else "10",
                        repository
                            .lookup(btc, usd, 10, 300, policy)
                            .observation
                            ?.price
                            ?.value
                            .toString(),
                    )
                }
            }
        }
    }

    private fun assertLookups(
        market: MarketRepository,
        value: String,
    ) {
        assertEquals(null, market.lookup(btc, usd, 10, 19, policy).observation)
        val expected = market.lookup(btc, usd, 10, 20, policy)
        val actual = requireNotNull(expected.observation).price
        assertEquals(20, expected.observation.observedAtMillis)
        assertEquals(value, actual.value.toString())
        for (rows in listOf(0L, 1_000_000L)) {
            assertEquals(listOf(expected), market.lookupSeries(btc, usd, listOf(10), 20, { policy }, rowsPerInstant = rows))
            assertEquals(
                listOf(expected),
                market.lookupSeries(btc, usd, listOf(10), 20, { policy }, windowMillis = 0, rowsPerInstant = rows),
            )
        }
    }

    private fun point(value: String) = PriceObservation("point", Price(btc, usd, ExactDecimal.parse(value)), provider, 10, 20)

    private fun register(market: MarketRepository) {
        market.registerAsset(AssetDefinition(btc, AssetIdentity(AssetKind.CUSTOM, null, "btc")), AssetMetadata("BTC", "Bitcoin", 8, 0))
        market.registerAsset(AssetDefinition(usd, AssetIdentity(AssetKind.FIAT, null, "usd")), AssetMetadata("USD", "Dollar", 2, 0))
    }
}
