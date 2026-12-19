package io.valroot.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.application.AssetValuation
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.market.AssetLinkRepository
import io.valroot.core.market.AssetMetadata
import io.valroot.core.market.PriceObservation
import io.valroot.core.market.PriceStatus
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.Price
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class PriceUiTest {
    @Test
    fun assetDetailCanSwitchFromManualToProviderPrices() {
        BundledSqliteDatabase(":memory:").use { db ->
            TestHost().use { host ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                app.demo.seed()
                runDesktopComposeUiTest(width = 360, height = 800) {
                    setContent { ValrootApp(app, host) }
                    onNodeWithTag("model-PORTFOLIO").performClick()
                    onNodeWithTag("coin-BTC").performScrollTo().performClick()
                    onNodeWithTag("use-provider-prices").performScrollTo().performClick()
                    onNodeWithText("Use provider prices").performClick()
                    waitUntil(timeoutMillis = 10_000) {
                        app
                            .snapshot()
                            .valuations
                            .single()
                            .price == null
                    }
                    assertEquals(
                        null,
                        app
                            .snapshot()
                            .valuations
                            .single()
                            .price,
                    )
                    assertEquals("4", db.query("SELECT COUNT(*) FROM market_prices WHERE manual=1").single().single())
                }
            }
        }
    }

    @Test
    fun portfolioTotalWarnsWhenCurrentPriceIsStale() {
        BundledSqliteDatabase(":memory:").use { db ->
            TestHost().use { host ->
                var clock = System.currentTimeMillis()
                val app = PortfolioApplication(db) { clock }
                app.demo.seed()
                clock += 3 * 3_600_000L
                runDesktopComposeUiTest(width = 360, height = 800) {
                    setContent { ValrootStartup(animate = false) { ValrootApp(app, host) } }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-PORTFOLIO").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("model-PORTFOLIO").performClick()
                    waitUntil(
                        timeoutMillis = 10_000,
                    ) { onAllNodesWithText("1 asset uses stale prices", substring = true).fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithText("1 asset uses stale prices", substring = true).performScrollTo().assertIsDisplayed()
                    onNodeWithTag("coin-BTC").performScrollTo().performClick()
                    onNodeWithText("Valuation quote · saved override", substring = true).performScrollTo().assertIsDisplayed()
                }
            }
        }
    }

    @Test
    fun automaticPricesRequireConsentAndScheduleRefresh() {
        BundledSqliteDatabase(":memory:").use { db ->
            TestHost().use { host ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                val data = app.snapshot()
                runDesktopComposeUiTest(width = 360, height = 800) {
                    setContent { WorkflowDialog("price", data, app, host, {}, { _, operation -> operation() }, {}, { _, _ -> }) }
                    onNodeWithText("Enter a price yourself").assertDoesNotExist()
                    onNodeWithText("Save this price").assertDoesNotExist()
                    assertEquals(false, app.prices.automaticConsent())
                    onNodeWithTag("automatic-price-consent").performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10_000) { app.prices.automaticConsent() }
                    // Kraken prices are their own choice: wallet refresh keeps its Auto-sync setting.
                    assertEquals(false, host.automaticPrices)
                    onNodeWithTag("refresh-prices-now").performScrollTo().performClick()
                    onAllNodesWithText("Price refresh queued.").onFirst().assertIsDisplayed()
                    onNodeWithTag("refresh-prices-now").assertIsNotEnabled()
                    host.priceRefreshStatus.value = PriceRefreshPhase.RUNNING
                    onNodeWithText("Refreshing prices…").assertIsDisplayed()
                    host.priceRefreshStatus.value = PriceRefreshPhase.IDLE
                    onNodeWithTag("automatic-price-consent").performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10_000) { !app.prices.automaticConsent() }
                }
            }
        }
    }

    @Test
    fun autoSyncPreservesProviderChoices() {
        BundledSqliteDatabase(":memory:").use { db ->
            TestHost().use { host ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                app.prices.setAutomaticConsent(false)
                app.market.setConsent(true)

                applyAutomaticRefresh(app, host, true)
                assertEquals(true, app.settings.automaticRefresh())
                assertFalse(app.prices.automaticConsent())
                assertTrue(app.market.consent())

                app.prices.setAutomaticConsent(true)
                app.market.setConsent(false)
                applyAutomaticRefresh(app, host, false)
                assertEquals(false, app.settings.automaticRefresh())
                assertTrue(app.prices.automaticConsent())
                assertFalse(app.market.consent())

                applyAutomaticRefresh(app, host, true)
                assertTrue(app.prices.automaticConsent())
                assertFalse(app.market.consent())
            }
        }
    }

    @Test
    fun priceHistoryUsesCoinMappingAndItsOwnConsent() {
        BundledSqliteDatabase(":memory:").use { db ->
            TestHost().use { host ->
                val now = 1_800_000_000_000L
                val app = PortfolioApplication(db) { now }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.market.setConsent(true)
                val eth = AssetId("eip155:1/native")
                val base = AssetId("eip155:8453/native")
                AssetLinkRepository(db).link(eth, "ethereum")
                AssetLinkRepository(db).link(base, "ethereum")
                val manual = PriceObservation("manual-eth", Price(eth, AssetId("USD"), ExactDecimal.parse("3000")), null, now, now, true)
                val held =
                    AssetValuation(
                        eth,
                        AtomicAmount(eth, ExactInteger.parse("1000000000000000000")),
                        AssetMetadata("ETH", "Ethereum", 18, now),
                        PriceStatus.FRESH,
                        manual.price.value,
                        manual,
                    )
                val baseHolding = held.copy(asset = base, amount = held.amount.copy(assetId = base))
                val data = app.snapshot().copy(valuations = listOf(held, baseHolding))
                runDesktopComposeUiTest(width = 800, height = 900) {
                    setContent {
                        WorkflowDialog("price", data, app, host, {}, { _, operation -> operation() }, {}, { _, _ -> })
                    }
                    onNodeWithTag("fetch-historical-price").performScrollTo().assertIsNotEnabled()
                    onNodeWithTag("market-data-consent").performScrollTo().performClick()
                    assertFalse(app.market.consent())
                    assertFalse(app.prices.sourceConsent())
                    onNodeWithText("Allow on-demand CoinGecko history").performScrollTo().assertIsDisplayed()
                    onNodeWithTag("price-source-consent").performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10_000) {
                        onNode(hasText("Fetch price history") and isEnabled()).isDisplayed()
                    }
                    onAllNodesWithText("Bitcoin").onFirst().performScrollTo().performClick()
                    onNodeWithText("Ethereum · Mainnet").assertIsDisplayed()
                    onNodeWithText("Ethereum · Base").performClick()
                    onNodeWithTag("fetch-historical-price").performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10_000) { host.priceRequests == 1 }
                    onNodeWithText("Saved price history.").performScrollTo().assertIsDisplayed()
                }
                assertTrue(app.prices.sourceConsent())
                assertFalse(app.market.consent())
                assertEquals(1, host.priceRequests)
                assertEquals(base, host.historyAsset)
            }
        }
    }
}
