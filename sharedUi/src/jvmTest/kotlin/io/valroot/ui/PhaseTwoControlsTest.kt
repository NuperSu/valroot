package io.valroot.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.application.AssetSort
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class PhaseTwoControlsTest {
    @Test
    fun marketCoinUsesGlobalAccountingAndRestoresEarlierPortfolioScope() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.demo.seed()
                app.accounts.savePortfolio(
                    io.valroot.core.ownership
                        .Portfolio(
                            io.valroot.core.model
                                .PortfolioId("second"),
                            "Second test",
                            "USD",
                        ),
                )
                runDesktopComposeUiTest(width = 600, height = 900) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-PORTFOLIO").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("model-PORTFOLIO").performClick()
                    onNodeWithText("All portfolios").performClick()
                    // The menu can also start a new portfolio.
                    onNodeWithTag("portfolio-new").assertExists()
                    onNodeWithText("Second test").performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Second test").fetchSemanticsNodes().size == 1 }
                    onNodeWithTag("model-MAIN").performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("BTC").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithText("BTC").performScrollTo().performClick()
                    onNodeWithText("All portfolios").assertIsDisplayed()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("coin-accounting-ready").fetchSemanticsNodes().isNotEmpty() }
                    // Coin metrics are calculated asynchronously after accounting loads.
                    val costBasis = onAllNodesWithText("93,250.00", substring = true)
                    waitUntil(timeoutMillis = 10_000) { costBasis.fetchSemanticsNodes().isNotEmpty() }
                    costBasis[0].performScrollTo().assertIsDisplayed()
                    onNodeWithText("All portfolios").performScrollTo().assertIsDisplayed()
                    onNodeWithTag("model-PORTFOLIO").performClick()
                    onNodeWithText("Second test").assertIsDisplayed()
                }
            }
        }
    }

    @Test
    fun modeledCurrencySortFiltersAndExplanationUseRealWorkflows() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.demo.seed()
                runDesktopComposeUiTest(width = 390, height = 844) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-PORTFOLIO").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("model-PORTFOLIO").performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("coin-BTC").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithText("Explain value change").performScrollTo().performClick()
                    onNodeWithTag("portfolio-value-explanation").performScrollTo().assertIsDisplayed()
                    onNodeWithText("Explain value change").performScrollTo().performClick()
                    onNodeWithTag("portfolio-value-explanation").assertDoesNotExist()
                    onNodeWithTag("holdings-sort").performScrollTo().performClick()
                    onNodeWithText("Name").performClick()
                    waitUntil(timeoutMillis = 10_000) { app.settings.assetList().sort == AssetSort.NAME }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Sort: Name").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("holdings-view").performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Hide empty holdings").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithText("Hide empty holdings").performClick()
                    waitUntil(timeoutMillis = 10_000) { !app.settings.assetList().hideEmpty }
                    onNodeWithText("USD").performScrollTo().performClick()
                    onNodeWithTag("currency-EUR").assertExists()
                    onNodeWithTag("currency-BTC").performClick()
                    waitUntil(timeoutMillis = 10_000) { app.snapshot().currency == io.valroot.core.bitcoin.BITCOIN_ASSET }
                    assertEquals(
                        "1.50000000",
                        app
                            .snapshot()
                            .valuations
                            .single()
                            .value
                            .toString(),
                    )
                    assertEquals(0, host.priceRequests)
                    assertEquals(PriceRefreshPhase.IDLE, host.priceRefreshStatus.value)
                    assertTrue(!PortfolioApplication(db) { 1_800_000_000_000L }.settings.assetList().hideEmpty)
                }
            }
        }
    }
}
