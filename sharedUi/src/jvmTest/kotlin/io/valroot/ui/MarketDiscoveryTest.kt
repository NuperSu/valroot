package io.valroot.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.market.CandleRange
import io.valroot.core.market.CoingeckoProviderException
import io.valroot.core.market.CoingeckoProviderFailure
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.storage.BundledSqliteDatabase
import kotlinx.coroutines.flow.update
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class MarketDiscoveryTest {
    @Test fun aMarketQuoteOlderThanACurrentValueAllowsIsStale() {
        val observed = 1_800_000_000_000L
        assertEquals(io.valroot.core.market.PriceStatus.FRESH, quoteStatus(observed, observed + 7_200_000L))
        assertEquals(io.valroot.core.market.PriceStatus.STALE, quoteStatus(observed, observed + 7_200_001L))
    }

    private fun coin(
        id: String,
        symbol: String,
        rank: Int,
        price: String,
        change: Double,
    ) = """{"id":"$id","symbol":"$symbol","name":"${id.replaceFirstChar { it.uppercase() }}","market_cap_rank":$rank,
        "current_price":$price,"market_cap":${rank * 1000},"price_change_percentage_1h_in_currency":0.1,
        "price_change_percentage_24h_in_currency":$change,"price_change_percentage_7d_in_currency":${change * 2},
        "sparkline_in_7d":{"price":[1.0,2.0,1.5,3.0]}}"""

    private val markets =
        "[" +
            listOf(
                coin("bitcoin", "btc", 1, "75000", 1.5),
                coin("ethereum", "eth", 2, "3000.5", -2.25),
                coin("solana", "sol", 3, "150", 8.0),
                coin("dogecoin", "doge", 4, "0.0123456", -6.5),
            ).joinToString(",") + "]"

    private val trending =
        """{"coins":[{"item":{"id":"pepe","name":"Pepe","symbol":"PEPE","market_cap_rank":30,"price_btc":1.0e-10,
            "data":{"price_change_percentage_24h":{"usd":12.5}}}}]}"""

    private fun feeds(
        url: String,
        @Suppress("UNUSED_PARAMETER") key: String?,
    ) = if (url.contains("/coins/markets")) markets else trending

    /** Top Coins leaves out stablecoins: dollar-pegged ones by their price and week, others by name; a volatile $1 coin stays. */
    @Test fun stablecoinsStayOutOfTopCoins() {
        fun row(
            id: String,
            symbol: String,
            rank: Int,
            price: String,
            week: List<Double>,
        ) = """{"id":"$id","symbol":"$symbol","name":"$id","market_cap_rank":$rank,"current_price":$price,""" +
            """"price_change_percentage_24h_in_currency":0.1,"sparkline_in_7d":{"price":${week.joinToString(",", "[", "]")}}}"""
        val flat = List(168) { 1.0 + (it % 3) * 0.001 }
        val payload =
            listOf(
                row("bitcoin", "btc", 1, "75000", List(168) { 75000.0 + it }),
                row("tether", "usdt", 2, "1.0002", flat),
                row("euro-coin", "eurc", 3, "1.08", List(168) { 1.08 }),
                row("cheap-coin", "chp", 4, "1.01", List(168) { 0.8 + (it % 5) * 0.1 }),
            ).joinToString(",", "[", "]")
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { System.currentTimeMillis() }
            app.market.setConsent(true)
            app.market.refreshFeeds({ url, _ -> if (url.contains("/coins/markets")) payload else """{"coins":[]}""" })
            val state = marketMainState(app.market.overview(), emptyList(), emptySet(), System.currentTimeMillis())
            assertEquals(listOf("BTC", "CHP"), state.topCoins.map { it.identity.ticker })
        }
    }

    /** Search finds any catalog coin: a star links an unlisted coin for prices and favorites it; a listed coin opens at once. */
    @Test fun searchFindsCoinsToOpenOrStar() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                app.market.setConsent(true)
                app.market.refreshFeeds(::feeds)
                io.valroot.core.market.MarketFeedRepository(db).saveCatalog(
                    io.valroot.core.market.CoingeckoCatalog(
                        emptyList(),
                        emptyMap(),
                        emptyMap(),
                        mapOf("JITOSOL" to listOf("jito-staked-sol" to "Jito Staked SOL"), "SOL" to listOf("solana" to "Solana")),
                    ),
                    System.currentTimeMillis(),
                )
                val favorites = mutableListOf<AssetId>()
                val opened = mutableListOf<String>()
                runDesktopComposeUiTest(width = 420, height = 900) {
                    setContent {
                        var query by remember { mutableStateOf("") }
                        val overview = remember { app.market.overview() }
                        val snapshot = remember { app.snapshot() }
                        MarketCoinSearch(
                            app,
                            host,
                            overview,
                            snapshot,
                            emptySet(),
                            { favorites += it },
                            { opened += it.asset.value },
                            query,
                            { query = it },
                            true,
                            {},
                        )
                    }
                    onNodeWithTag("coin-search-field").performTextInput("jito")
                    waitUntil(
                        timeoutMillis = 10_000,
                    ) { onAllNodesWithTag("coin-result-jito-staked-sol").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithContentDescription("Add Jito Staked SOL to Favorites").performClick()
                    waitUntil(timeoutMillis = 10_000) { favorites.isNotEmpty() }
                    assertEquals(listOf(AssetId("coin:jito-staked-sol")), favorites)
                    assertEquals("jito-staked-sol", app.market.coinLinks()[AssetId("coin:jito-staked-sol")])
                    // Without a market entry here, opening says why.
                    onNodeWithTag("coin-result-jito-staked-sol").performClick()
                    waitUntil(
                        timeoutMillis = 10_000,
                    ) { onAllNodesWithText("Coin details are not available here.").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("coin-search-field").performTextReplacement("sol")
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("coin-result-solana").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("coin-result-solana").performClick()
                    runOnIdle { assertEquals(listOf("coingecko:solana"), opened) }
                }
            }
        }
    }

    @Test fun marketOnlyCoinCanOpenTheSharedAddChooser() {
        BundledSqliteDatabase(":memory:").use { db ->
            TestHost().use { host ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.market.setConsent(true)
                app.market.refreshFeeds(::feeds)
                runDesktopComposeUiTest(width = 1000, height = 900) {
                    setContent { ValrootApp(app, host) }
                    val coinTag = "market-top-coingecko:solana"
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag(coinTag).fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag(coinTag).performClick()
                    onNodeWithText("Add a source").performScrollTo().performClick()
                    onNodeWithTag("choose-wallet").assertIsDisplayed()
                    onNodeWithTag("choose-manual").assertIsDisplayed()
                }
            }
        }
    }

    /** Where pulling down refreshes there is no refresh button; Main's header has search, Portfolio's has add at its end. */
    @Test fun headerControlsFollowThePageAndTheHost() {
        for (pull in listOf(true, false)) {
            runDesktopComposeUiTest(width = 420, height = 800) {
                setContent {
                    io.valroot.ui.model.ModelShell(
                        io.valroot.ui.model
                            .ModelShellState(io.valroot.ui.model.ModelPage.MAIN, "Main", showRefresh = !pull),
                        {},
                        {},
                        {},
                        {},
                        onSearch = {},
                    ) { _, _ -> }
                }
                assertEquals(if (pull) 0 else 1, onAllNodesWithTag("model-refresh").fetchSemanticsNodes().size)
                onNodeWithTag("search-coins").assertIsDisplayed()
            }
        }
    }

    @Test fun formattingNamesSignsAndSmallPrices() {
        assertEquals("+1.50%", percentChange(1.5))
        assertEquals("-2.25%", percentChange(-2.25))
        assertEquals("0.00%", percentChange(0.001))
        assertEquals("—", percentChange(null))
        assertEquals("$0.01235", marketPrice(ExactDecimal.parse("0.0123456"), AssetId("USD")))
        assertEquals("€3,000.50", marketPrice(ExactDecimal.parse("3000.5"), AssetId("EUR")))
        assertEquals(listOf(0f, 1f), sparklinePoints(listOf(1.0, 2.0)))
        assertTrue(sparklinePoints(listOf(1.0)).isEmpty())
    }

    @Test fun mainShowsSavedPricesWhileMarketPermissionsAreRead() {
        val saved =
            listOf(
                io.valroot.core.application.MarketCoin(
                    AssetId("BTC"),
                    null,
                    io.valroot.core.market.PriceStatus.FRESH,
                    io.valroot.core.market.PriceObservation(
                        "p",
                        io.valroot.core.model
                            .Price(AssetId("BTC"), AssetId("USD"), ExactDecimal.parse("1")),
                        null,
                        0,
                        0,
                        true,
                    ),
                ),
            )
        val reading = marketMainState(null, saved, emptySet(), 0)
        assertEquals("Saved prices", reading.topCoinsTitle)
        assertEquals(
            "BTC",
            reading.topCoins
                .single()
                .identity.ticker,
        )
        assertTrue(reading.compactTopCoins)
        assertFalse(reading.showLiveSections)
    }

    @Test fun localSearchOpensHoldingsWithMarketDataOff() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                app.demo.seed()
                app.settings.updateOnboarding(OnboardingAction.Skip)
                runDesktopComposeUiTest(width = 420, height = 800) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("coin-search-field").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("coin-search-field").performClick().performTextInput("bitcoin")
                    onNodeWithText("On this device").assertIsDisplayed()
                    onNodeWithText("CoinGecko catalog").assertIsDisplayed()
                    onNodeWithTag("coin-local-bitcoin:btc").performClick()
                    onNodeWithTag("coin-unit-price").assertIsDisplayed()
                    onNodeWithTag("model-back").performClick()
                    onNodeWithTag("coin-local-bitcoin:btc").assertIsDisplayed()
                    onNodeWithTag("coin-search-clear").performClick()
                    onNodeWithTag("coin-local-bitcoin:btc").assertDoesNotExist()
                    assertFalse(app.market.consent())
                }
            }
        }
    }

    @Test fun moversAreRankedWithinTheNamedUniverse() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { System.currentTimeMillis() }
            app.market.setConsent(true)
            app.market.refreshFeeds(::feeds)
            val state = marketMainState(app.market.overview(), emptyList(), setOf(AssetId("coingecko:solana")), System.currentTimeMillis())
            assertEquals(listOf("SOL", "BTC"), state.gainers.map { it.identity.ticker })
            assertEquals(listOf("DOGE", "ETH"), state.losers.map { it.identity.ticker })
            assertEquals(MARKET_UNIVERSE, state.moversEyebrow)
            assertEquals(listOf("SOL"), state.favorites.map { it.identity.ticker })
            assertEquals(
                "bitcoin:btc",
                state.topCoins
                    .first()
                    .identity.id,
            )
            app.market.setConsent(false)
            val offline =
                marketMainState(app.market.overview(), emptyList(), setOf(AssetId("coingecko:solana")), System.currentTimeMillis())
            assertFalse(offline.showLiveSections)
            assertEquals(
                "SOL",
                offline.favorites
                    .single()
                    .identity.ticker,
            )
            assertEquals(state.favorites.single().price, offline.favorites.single().price)
            assertEquals("Saved quote", offline.favorites.single().priceStatus)
            assertTrue(
                offline.favorites
                    .single()
                    .change
                    .isBlank(),
            )
            assertEquals("$0.000007500", state.trending.single().price)
            assertTrue(state.status!!.endsWith("Data by CoinGecko"))
        }
    }

    @Test fun mainLoadsAfterConsentOpensMarketOnlyCoinsAndKeepsFavorites() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { delegate ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                var refreshes = 0
                val host =
                    object : PlatformActions by delegate {
                        override fun refreshMarkets(
                            maxAgeMillis: Long,
                            onResult: (String) -> Unit,
                        ) {
                            refreshes++
                            val message = marketRefreshMessage(app.market.refreshFeeds(::feeds, maxAgeMillis))
                            delegate.dataRevision.update { it + 1 }
                            onResult(message)
                        }
                    }
                runDesktopComposeUiTest(width = 600, height = 1400) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("market-load").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithText("Top Coins").assertDoesNotExist()
                    onNodeWithText("Trending").assertDoesNotExist()
                    onNodeWithText("Top Gainers").assertDoesNotExist()
                    onNodeWithText("Top Losers").assertDoesNotExist()
                    onNodeWithTag("market-load").performClick()
                    onNodeWithTag("market-consent-confirm").performClick()
                    waitUntil(
                        timeoutMillis = 10_000,
                    ) { onAllNodesWithTag("market-top-coingecko:ethereum").fetchSemanticsNodes().isNotEmpty() }
                    assertEquals(1, refreshes)
                    assertTrue(app.market.consent())
                    onNodeWithTag("market-load").assertDoesNotExist()
                    onNodeWithTag("market-ranking-gainers").performScrollTo().performClick().assertIsSelected()
                    onNodeWithText(MARKET_UNIVERSE).assertIsDisplayed()
                    onNodeWithTag("market-ranking-losers").performScrollTo().performClick().assertIsSelected()
                    onNodeWithText(MARKET_UNIVERSE).assertIsDisplayed()
                    onNodeWithTag("market-ranking-trending").performScrollTo().performClick().assertIsSelected()
                    onNodeWithTag("favorite-coingecko:pepe").performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10_000) { AssetId("coingecko:pepe") in app.market.favorites() }
                    onNodeWithTag("market-ranking-top").performScrollTo().performClick().assertIsSelected()
                    onNodeWithTag("model-content").performScrollToNode(hasTestTag("market-top-coingecko:ethereum"))
                    onNodeWithTag("market-top-coingecko:ethereum").performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("coin-market-source").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithText("Market Cap Rank").assertExists()
                    onNodeWithText("#2").assertExists()
                    onNodeWithTag("coin-detail-favorite").performClick()
                    val ethereum = AssetId("coingecko:ethereum")
                    waitUntil(timeoutMillis = 10_000) { ethereum in app.market.favorites() }
                    onNodeWithTag("model-back").performClick()
                    onNodeWithTag("market-view-favorites").performClick().assertIsSelected()
                    onNodeWithTag("market-favorites-${ethereum.value}").assertIsDisplayed()
                }
            }
        }
    }

    @Test fun favoritesFilterWorksWithSavedPricesAndDoesNotChangeSavedFavorites() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.market.setConsent(true)
                app.market.refreshFeeds(::feeds)
                app.market.setConsent(false)
                val favorites = setOf(AssetId("coingecko:ethereum"), AssetId("coingecko:solana"))
                app.market.setFavorites(favorites)

                runDesktopComposeUiTest(width = 360, height = 850) {
                    setContent { ValrootApp(app, host) }
                    val eth = "market-favorites-coingecko:ethereum"
                    val sol = "market-favorites-coingecko:solana"
                    waitUntil(
                        timeoutMillis = 10_000,
                    ) { onAllNodesWithTag("market-view-favorites").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("market-view-favorites").performClick().assertIsSelected()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag(eth).fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag(sol).assertExists()
                    onNodeWithTag("market-favorites-filter-toggle").performScrollTo().performClick()
                    val field = onNodeWithTag("market-favorites-filter").performScrollTo()
                    field.performTextInput("  EtH  ")
                    onNodeWithText("1 of 2 shown").assertExists()
                    onNodeWithTag(sol).assertDoesNotExist()

                    onNodeWithTag(eth).performScrollTo().performClick()
                    onNodeWithTag("coin-unit-price").assertExists()
                    onNodeWithTag("model-back").performClick()
                    field.assertExists()
                    onNodeWithText("1 of 2 shown").assertExists()
                    onNodeWithTag(eth).assertExists()
                    onNodeWithTag(sol).assertDoesNotExist()

                    field.performScrollTo().performTextReplacement("not-a-coin")
                    onNodeWithText("No favorites match this filter.").assertExists()
                    onNodeWithTag(eth).assertDoesNotExist()
                    onNodeWithTag("market-favorites-filter-clear").performClick()
                    onNodeWithTag(eth).assertExists()
                    onNodeWithTag(sol).assertExists()
                    field.performTextReplacement("solana")
                    onNodeWithTag(eth).assertDoesNotExist()
                    onNodeWithTag(sol).assertExists()
                    onNodeWithTag("market-favorites-filter-toggle").performClick()
                    field.assertDoesNotExist()
                    onNodeWithTag(eth).assertExists()
                    onNodeWithTag(sol).assertExists()
                    assertEquals(favorites, app.market.favorites())
                    assertFalse(app.market.consent())
                }
            }
        }
    }

    @Test fun rateLimitedAndOfflineStatesKeepTheLastListsVisible() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                var now = System.currentTimeMillis()
                val app = PortfolioApplication(db) { now }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.market.setConsent(true)
                app.market.refreshFeeds(::feeds)
                now += 120_000
                app.market.refreshFeeds({ _, _ -> throw CoingeckoProviderException(CoingeckoProviderFailure.RATE_LIMITED) })
                runDesktopComposeUiTest(width = 600, height = 1400) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodesWithText("CoinGecko is limiting requests", substring = true).fetchSemanticsNodes().isNotEmpty()
                    }
                    onNodeWithText("add a free API key in Settings", substring = true).assertExists()
                    onNodeWithTag("market-top-coingecko:ethereum").assertExists()
                    now += 61_000
                    app.market.refreshFeeds({ _, _ -> throw CoingeckoProviderException(CoingeckoProviderFailure.OFFLINE) })
                    host.dataRevision.update { it + 1 }
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodesWithText("Offline", substring = true).fetchSemanticsNodes().isNotEmpty()
                    }
                    onNodeWithTag("market-top-coingecko:ethereum").assertExists()
                }
            }
        }
    }

    @Test fun aMarketCoinOpensOnItsCachedWeekAndKeepsAnExplicitShortRangeOnFailure() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { delegate ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.market.setConsent(true)
                app.market.refreshFeeds(::feeds)
                val requests = mutableListOf<CandleRange>()
                val failure = "CoinGecko's request limit was reached. Try again in a minute."
                val host =
                    object : PlatformActions by delegate {
                        override fun fetchCandles(
                            coinId: String,
                            range: CandleRange,
                            onResult: (CandleResult) -> Unit,
                        ) {
                            requests += range
                            onResult(CandleResult.Unavailable(failure))
                        }
                    }
                runDesktopComposeUiTest(width = 360, height = 850) {
                    setContent { ValrootApp(app, host) }
                    val tile = "market-top-coingecko:ethereum"
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag(tile).fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag(tile).performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodes(hasText("1D") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
                    }
                    onNodeWithText("1W").performScrollTo().assertIsSelected()
                    onNodeWithTag("coin-chart").assertExists()
                    runOnIdle { assertTrue(requests.isEmpty()) }
                    val captures = System.getenv("VALROOT_RELEASE_CAPTURES")?.let(::File)
                    captures?.let { ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", File(it, "market-coin-week.png")) }
                    onNodeWithText("1D").performScrollTo().performClick().assertIsSelected()
                    onNodeWithText(failure).assertIsDisplayed()
                    onNodeWithTag("coin-chart").assertDoesNotExist()
                    runOnIdle { assertEquals(listOf(CandleRange.DAY), requests) }
                    captures?.let { ImageIO.write(onRoot().captureToImage().toAwtImage(), "png", File(it, "market-coin-limit.png")) }
                }
            }
        }
    }

    @Test fun emptyFeedWithConsentInvitesARefresh() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.market.setConsent(true)
                runDesktopComposeUiTest(width = 600, height = 1400) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodesWithText("No market data yet. Refresh to load it.").fetchSemanticsNodes().isNotEmpty()
                    }
                    onNodeWithText("Not loaded yet · Data by CoinGecko").assertExists()
                }
            }
        }
    }
}
