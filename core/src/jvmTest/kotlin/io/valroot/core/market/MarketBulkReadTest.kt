package io.valroot.core.market

import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.Price
import io.valroot.core.model.ProviderId
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals

/** Bulk reads used when valuing many assets give the same answers as the per-asset queries. */
class MarketBulkReadTest {
    private val usd = AssetId("usd")
    private val priced = AssetId("priced")
    private val unpriced = AssetId("unpriced")
    private val manualOnly = AssetId("manual-only")
    private val gecko = ProviderId("coingecko")

    @Test fun bulkMetadataAndPricedAssetsMatchPerAssetReads() {
        BundledSqliteDatabase(":memory:").use { db ->
            val market = MarketRepository(db)
            market.registerAsset(AssetDefinition(usd, AssetIdentity(AssetKind.FIAT, null, "usd")), AssetMetadata("USD", "Dollar", 2, 0))
            listOf(priced, unpriced, manualOnly).forEach { asset ->
                market.registerAsset(
                    AssetDefinition(asset, AssetIdentity(AssetKind.CUSTOM, null, asset.value)),
                    AssetMetadata(asset.value.uppercase(), asset.value, 8, 0),
                )
            }
            // A later metadata version, so histories hold more than one row.
            market.putMetadata(priced, AssetMetadata("PRC", "Priced", 6, 500))
            market.recordPrice(PriceObservation("p1", Price(priced, usd, ExactDecimal.parse("2.5")), gecko, 100, 100, false))
            market.recordPrice(PriceObservation("m1", Price(manualOnly, usd, ExactDecimal.parse("7")), null, 300, 300, true))
            val assets = listOf(priced, unpriced, manualOnly, AssetId("never-registered"))

            assertEquals(
                assets.associateWith { market.metadataHistory(it) }.filterValues { it.isNotEmpty() },
                market.metadataHistories(assets),
            )
            assertEquals(setOf(priced, manualOnly), market.basesWithPrices(assets, usd))
            assertEquals(emptySet(), market.basesWithPrices(assets, priced))
            // Visibility by validity and knowledge time is unchanged.
            assertEquals(listOf(manualOnly, priced), market.savedPricedAssets(usd, 1_000, 1_000))
            assertEquals(listOf(priced), market.savedPricedAssets(usd, 200, 1_000))
            assertEquals(emptyList(), market.savedPricedAssets(usd, 1_000, 50))
        }
    }
}
