package io.valroot.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class LayoutUiTest {
    @Test
    fun assetDisplayChoiceIsSavedFromPortfolio() {
        BundledSqliteDatabase(":memory:").use { db ->
            TestHost().use { host ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                app.demo.seed()
                runDesktopComposeUiTest(width = 1000, height = 900) {
                    setContent { ValrootApp(app, host) }
                    openAdvancedTools()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Markets").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("model-PORTFOLIO").performClick()
                    val holdingsView = onNodeWithContentDescription("Change holdings view")
                    holdingsView.performScrollTo().performClick()
                    onNodeWithText("Hide empty holdings").performClick()
                    waitForIdle()
                    waitUntil(
                        conditionDescription = "hide empty preference persisted",
                        timeoutMillis = 10_000,
                    ) { !app.settings.assetList().hideEmpty }
                    assertEquals(false, PortfolioApplication(db) { System.currentTimeMillis() }.settings.assetList().hideEmpty)
                    holdingsView.performScrollTo().performClick()
                    onNodeWithText("Hide holdings under", substring = true).performClick()
                    waitForIdle()
                    // Small holdings are hidden by default, so the click shows them, and that choice is kept.
                    waitUntil(
                        conditionDescription = "show small preference persisted",
                        timeoutMillis = 10_000,
                    ) { !app.settings.assetList().hideSmall }
                    assertEquals(false, PortfolioApplication(db) { System.currentTimeMillis() }.settings.assetList().hideSmall)
                }
            }
        }
    }

    @Test
    fun phoneNavigationFitsTheViewport() {
        BundledSqliteDatabase(":memory:").use { db ->
            TestHost().use { host ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.demo.seed()
                runDesktopComposeUiTest(width = 360, height = 800) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodesWithText("Opening your portfolio").fetchSemanticsNodes().isEmpty() &&
                            onAllNodesWithText("Markets").fetchSemanticsNodes().isNotEmpty()
                    }
                    openAdvancedTools()
                    onNodeWithTag("model-MAIN").performClick()
                    onNodeWithText("Saved prices").performScrollTo().assertIsDisplayed()
                    onNodeWithTag("model-PORTFOLIO").performClick()
                    onNodeWithTag("portfolio-history").performScrollTo().performClick()
                    onNodeWithText("Search activity").assertIsDisplayed()
                    val searchBounds = onNodeWithText("Search activity").fetchSemanticsNode().boundsInRoot
                    assertTrue(searchBounds.left >= 0f && searchBounds.right <= 360f && searchBounds.bottom <= 800f)
                    openAdvancedTools()
                    onNodeWithTag("more-ACCOUNTS").performClick()
                    onNodeWithTag("page-content").performScrollToNode(hasText("Watch-only accounts"))
                    onNodeWithText("Watch-only accounts").assertIsDisplayed()
                    val image = onRoot().captureToImage()
                    assertEquals(360, image.width)
                    assertEquals(800, image.height)
                }
            }
        }
    }

    @Test
    fun narrowPhoneNavigationWorksWithLargeText() {
        BundledSqliteDatabase(":memory:").use { db ->
            TestHost().use { host ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.demo.seed()
                runDesktopComposeUiTest(width = 320, height = 800) {
                    setContent {
                        val density = LocalDensity.current
                        CompositionLocalProvider(LocalDensity provides Density(density.density, 1.5f)) {
                            ValrootApp(app, host)
                        }
                    }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Opening your portfolio").fetchSemanticsNodes().isEmpty() }
                    openAdvancedTools()
                    onNodeWithTag("workspace-menu").performClick()
                    onAllNodesWithText("Advanced tools").onLast().performClick()
                    onNodeWithTag("more-ACTIVITY").performClick()
                    onNodeWithText("Search activity").assertIsDisplayed()
                    onNodeWithTag("workspace-menu").performClick()
                    onAllNodesWithText("Advanced tools").onLast().performClick()
                    onNodeWithTag("more-ACCOUNTS").performClick()
                    onNodeWithTag("page-content").performScrollToNode(hasText("Watch-only accounts"))
                    onNodeWithText("Watch-only accounts").assertIsDisplayed()
                }
            }
        }
    }

    @Test
    fun shortLandscapeWindowKeepsEveryNavigationDestinationReachable() {
        BundledSqliteDatabase(":memory:").use { db ->
            TestHost().use { host ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                runDesktopComposeUiTest(width = 800, height = 360) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { hasSettingsNavigation() }
                    // Short desktop windows use a scrollable icon rail; Settings is below the fold.
                    for (page in listOf("PORTFOLIO", "MAIN", "INSIGHTS", "ACTIVITY", "ACCOUNTS", "FAVORITES", "ALERTS", "SETTINGS")) {
                        onNodeWithTag("model-$page").performScrollTo().assertIsDisplayed()
                    }
                    onNodeWithTag("model-SETTINGS").performClick().assertIsSelected()
                    onNodeWithTag("model-content").performScrollToNode(hasTestTag("appearance-light"))
                    onNodeWithTag("appearance-light").assertIsDisplayed()
                    onNodeWithTag("model-PORTFOLIO")
                        .performScrollTo()
                        .performClick()
                        .assertIsSelected()
                    onNodeWithTag("portfolio-empty").performScrollTo().assertIsDisplayed()
                }
            }
        }
    }

    @Test
    fun compactAddAndAppearancePreferencesRemainReachable() {
        BundledSqliteDatabase(":memory:").use { db ->
            TestHost().use { host ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.demo.seed()
                runDesktopComposeUiTest(width = 360, height = 800) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Markets").fetchSemanticsNodes().isNotEmpty() }
                    openAdvancedTools()
                    onNodeWithTag("model-MAIN").assertIsDisplayed()
                    onNodeWithTag("model-PORTFOLIO").performClick()
                    onNodeWithTag("add-transaction").performClick()
                    onNodeWithText("Add to your portfolio").assertIsDisplayed()
                    onNodeWithTag("choose-wallet").performScrollTo().assertIsDisplayed()
                    onNodeWithTag("choose-exchange").performScrollTo().assertIsDisplayed()
                    onNodeWithTag("choose-manual").performScrollTo().assertIsDisplayed()
                    onNodeWithText("Back").performClick()
                    onNodeWithTag("model-PORTFOLIO").performClick()
                    onNodeWithTag("portfolio-history").performScrollTo().assertIsDisplayed()
                    openAdvancedTools()
                    onNodeWithTag("more-SETTINGS").performClick()
                    for (key in listOf("light", "dark", "system")) {
                        val tag = "appearance-$key"
                        onNodeWithTag("model-content").performScrollToNode(hasTestTag(tag))
                        onNodeWithTag(tag).performScrollTo().assertIsDisplayed().performClick()
                        waitUntil(timeoutMillis = 10_000) {
                            app.settings.theme() == key && onAllNodes(hasTestTag(tag) and isSelected()).fetchSemanticsNodes().isNotEmpty()
                        }
                        onNodeWithTag("model-content").performScrollToNode(hasTestTag(tag))
                        onNodeWithTag(tag).performScrollTo().assertIsSelected()
                    }
                    onNodeWithTag("model-MAIN").performClick()
                    onNodeWithText("Saved prices").performScrollTo().assertIsDisplayed()
                }
            }
        }
    }
}
