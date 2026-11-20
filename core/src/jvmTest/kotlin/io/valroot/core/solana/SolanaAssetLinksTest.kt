package io.valroot.core.solana

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.market.AssetDefinition
import io.valroot.core.market.AssetIdentity
import io.valroot.core.market.AssetKind
import io.valroot.core.market.AssetLinkRepository
import io.valroot.core.market.AssetMetadata
import io.valroot.core.market.CoingeckoCatalog
import io.valroot.core.market.MarketFeedRepository
import io.valroot.core.model.AssetId
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class SolanaAssetLinksTest {
    @Test
    fun nativeLinksLocallyAndTokensRequireExactUniqueMint() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 1000L }
            val mint = "AbcDefMint"
            val exact = AssetId("solana:mainnet/token:$mint")
            val wrongCase = AssetId("solana:mainnet/token:${mint.lowercase()}")
            val ambiguous = AssetId("solana:mainnet/token:AmbiguousMint")
            listOf(SolanaIds.NATIVE, exact, wrongCase, ambiguous).forEach { asset ->
                app.assets.register(
                    AssetDefinition(asset, AssetIdentity(AssetKind.TOKEN, SolanaIds.NETWORK_ID, asset.value)),
                    AssetMetadata("TEST", "Test", 9, 0),
                )
            }
            val links = AssetLinkRepository(db)
            assertEquals(1, app.solanaAssetLinks.linkAssets())
            assertEquals("solana", links.coinOf(SolanaIds.NATIVE))
            val coins = """[
                {"id":"exact","platforms":{"solana":"$mint"}},
                {"id":"first","platforms":{"solana":"AmbiguousMint"}},
                {"id":"second","platforms":{"solana":"AmbiguousMint"}}
            ]"""
            MarketFeedRepository(db).saveCatalog(CoingeckoCatalog(emptyList(), CoingeckoCatalog.parseContracts(coins, emptyList())), 1000)
            assertEquals(1, app.solanaAssetLinks.linkAssets())
            assertEquals("exact", links.coinOf(exact))
            assertNull(links.coinOf(wrongCase))
            assertNull(links.coinOf(ambiguous))
            links.link(exact, "chosen")
            assertEquals(0, app.solanaAssetLinks.linkAssets())
            assertEquals("chosen", links.coinOf(exact))
        }
    }
}
