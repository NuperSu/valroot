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

/** Assets linked to one coin share one saved price history, and it survives a backup. */
class ProviderPriceStoreTest {
    private val usd = AssetId("usd")
    private val base = AssetId("usdc-base")
    private val arbitrum = AssetId("usdc-arbitrum")
    private val provider = ProviderId("coingecko")
    private val policy = PricePolicy(listOf(provider), 100)

    @Test fun linkedAssetsShareOneSeriesAndKeepTheirEarlierPrices() {
        BundledSqliteDatabase(":memory:").use { db ->
            Store(db)
            val market = MarketRepository(db)
            listOf(usd, base, arbitrum).forEach { register(market, it) }
            // Before the link, Base USDC has its own price at 10.
            market.recordChangedProviderPrices(listOf(point(base, 10, "0.99")))

            market.shareProviderSeries(provider, usd, "coingecko:usd-coin", listOf(base, arbitrum))
            market.recordChangedProviderPrices(listOf(point(base, 20, "1.01"), point(arbitrum, 20, "1.01")))

            assertEquals(listOf(listOf("1")), db.query("SELECT COUNT(*) FROM price_series"))
            assertEquals(listOf(listOf("2")), db.query("SELECT COUNT(*) FROM price_points"))
            for (asset in listOf(base, arbitrum)) {
                assertEquals("0.99", price(market, asset, 15))
                assertEquals("1.01", price(market, asset, 25))
            }
            assertEquals("coingecko:coingecko:usd-coin:usd:20", market.lookup(base, usd, 25, 25, policy).observation!!.id)

            val body = PortableBackup.discover(db).export(db)
            BundledSqliteDatabase(":memory:").use { restored ->
                Store(restored)
                MarketRepository(restored)
                PortableBackup.discover(restored).restoreToStaging(restored, body)
                val repository = MarketRepository(restored)
                assertEquals("1.01", price(repository, arbitrum, 25))
                assertEquals("0.99", price(repository, base, 15))
            }

            // Linking Base USDC to another coin leaves the shared history to Arbitrum USDC.
            market.shareProviderSeries(provider, usd, "coingecko:bridged-usdc", listOf(base))
            assertEquals(null, market.lookup(base, usd, 25, 25, policy).observation)
            assertEquals("1.01", price(market, arbitrum, 25))
        }
    }

    private fun price(
        market: MarketRepository,
        asset: AssetId,
        at: Long,
    ) = market
        .lookup(asset, usd, at, at, policy)
        .observation
        ?.price
        ?.value
        ?.toString()

    private fun point(
        asset: AssetId,
        at: Long,
        value: String,
    ) = PriceObservation("$asset:$at", Price(asset, usd, ExactDecimal.parse(value)), provider, at, at)

    private fun register(
        market: MarketRepository,
        asset: AssetId,
    ) = market.registerAsset(
        AssetDefinition(asset, AssetIdentity(if (asset == usd) AssetKind.FIAT else AssetKind.CUSTOM, null, asset.value)),
        AssetMetadata(asset.value.uppercase(), asset.value, 6, 0),
    )
}
