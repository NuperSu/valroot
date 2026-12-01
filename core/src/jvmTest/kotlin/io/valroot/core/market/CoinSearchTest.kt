package io.valroot.core.market

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.bitcoin.BITCOIN_ASSET
import io.valroot.core.model.AssetId
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Manual entry searches every coin in CoinGecko's cached catalog and records a chosen one as its shared coin asset. */
class CoinSearchTest {
    private val now = 1_800_000_000_000L

    private fun app(db: BundledSqliteDatabase): PortfolioApplication {
        val app = PortfolioApplication(db) { now }
        app.snapshot()
        val symbols =
            mapOf(
                "SOL" to listOf("solana" to "Solana", "solana-wormhole" to "Wormhole SOL"),
                "JTO" to listOf("jito-governance-token" to "Jito"),
                "JITOSOL" to listOf("jito-staked-sol" to "Jito Staked SOL"),
                "BTC" to listOf("bitcoin" to "Bitcoin"),
            )
        MarketFeedRepository(db).saveCatalog(CoingeckoCatalog(emptyList(), emptyMap(), emptyMap(), symbols), now)
        return app
    }

    @Test fun anExactSymbolComesFirstThenPrefixesThenOtherMatches() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = app(db)
            assertEquals(listOf("solana", "solana-wormhole", "jito-staked-sol"), app.market.searchCoins("sol").map { it.coinId })
            assertEquals(listOf("jito-governance-token", "jito-staked-sol"), app.market.searchCoins("jito").map { it.coinId })
            assertTrue(app.market.searchCoins("  ").isEmpty())
            assertTrue(app.market.searchCoins("nothing-like-this").isEmpty())
        }
    }

    /** A coin outside the cached lists is read on its own for its page; a rate limit pauses CoinGecko for a minute. */
    @Test fun oneCoinIsReadOnDemandAndARateLimitPauses() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = app(db)
            app.market.setConsent(true)
            val urls = mutableListOf<String>()
            val (listing, at) =
                requireNotNull(
                    app.market.coinListing({ url, _ ->
                        urls += url
                        """[{"id":"jito-staked-sol","symbol":"jitosol","name":"Jito Staked SOL","market_cap_rank":90,""" +
                            """"current_price":180.5,"price_change_percentage_24h_in_currency":2.5,""" +
                            """"sparkline_in_7d":{"price":[170.0,180.5]}}]"""
                    }, "jito-staked-sol"),
                )
            assertEquals(
                listOf(
                    "https://api.coingecko.com/api/v3/coins/markets?vs_currency=usd&ids=jito-staked-sol&sparkline=true" +
                        "&price_change_percentage=1h,24h,7d",
                ),
                urls,
            )
            assertEquals("180.5", listing.price.toString())
            assertEquals(90, listing.rank)
            assertEquals(now, at)
            assertEquals(null, app.market.coinListing({ _, _ -> "[]" }, "solana"))
            val limited =
                kotlin.runCatching {
                    app.market.coinListing({ _, _ -> throw CoingeckoProviderException(CoingeckoProviderFailure.RATE_LIMITED) }, "solana")
                }
            assertEquals(CoingeckoProviderFailure.RATE_LIMITED, (limited.exceptionOrNull() as CoingeckoProviderException).failure)
            // Paused: no request is made.
            val paused = kotlin.runCatching { app.market.coinListing({ _, _ -> error("requested during the pause") }, "solana") }
            assertEquals(CoingeckoProviderFailure.RATE_LIMITED, (paused.exceptionOrNull() as CoingeckoProviderException).failure)
        }
    }

    @Test fun aChosenCoinIsRegisteredOnceAndLinkedForPrices() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = app(db)
            val jito = app.market.searchCoins("jitosol").single()
            val asset = app.market.coinAsset(jito)
            assertEquals(AssetId("coin:jito-staked-sol"), asset)
            assertEquals(asset, app.market.coinAsset(jito))
            assertEquals("JITOSOL", MarketRepository(db).metadataAt(asset, Long.MAX_VALUE)?.symbol)
            assertEquals("jito-staked-sol", AssetLinkRepository(db).coinOf(asset))
            assertEquals(BITCOIN_ASSET, app.market.coinAsset(app.market.searchCoins("btc").single()))
            // The picker matches search results to assets already priced as the same coin.
            assertEquals("jito-staked-sol", app.market.coinLinks()[asset])
            assertEquals("bitcoin", app.market.coinLinks()[BITCOIN_ASSET])
        }
    }
}
