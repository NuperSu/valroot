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

    @Test fun sameTimestampRevisionsAndReversionsAreResolvedByEveryLookupAndSurviveBackup() {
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
            assertEquals("4", db.query("SELECT COUNT(*) FROM market_prices").single().single())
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

    @Test fun olderBackupWithoutRevisionColumnRestoresAndAcceptsCorrections() {
        BundledSqliteDatabase(":memory:").use { db ->
            Store(db)
            val market = MarketRepository(db)
            register(market)
            market.recordPrice(point("10"))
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
            }
            // Opening an existing database also supplies the default to its saved observations.
            assertLookups(MarketRepository(db), "10")
        }
    }

    private fun assertLookups(
        market: MarketRepository,
        value: String,
    ) {
        assertEquals(null, market.lookup(btc, usd, 10, 19, policy).observation)
        val expected = market.lookup(btc, usd, 10, 20, policy)
        val actual = requireNotNull(expected.observation).price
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
