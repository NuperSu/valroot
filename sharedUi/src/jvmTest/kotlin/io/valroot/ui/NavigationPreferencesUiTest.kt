package io.valroot.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import io.valroot.core.application.LandingPage
import io.valroot.core.application.NavigationDestination.ACTIVITY
import io.valroot.core.application.NavigationDestination.ALERTS
import io.valroot.core.application.NavigationDestination.ANALYSIS
import io.valroot.core.application.NavigationDestination.FAVORITES
import io.valroot.core.application.NavigationDestination.PORTFOLIO
import io.valroot.core.application.NavigationPreferences
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.model.AssetId
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class NavigationPreferencesUiTest {
    @Test
    fun mobileAnalysisAndActivityRemainReachableAndEditsPersist() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.demo.seed()
                app.market.setFavorites(setOf(AssetId("bitcoin:btc")))
                val changed = NavigationPreferences(listOf(ACTIVITY, PORTFOLIO, ANALYSIS, FAVORITES))
                runDesktopComposeUiTest(width = 390, height = 844) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { hasSettingsNavigation() }
                    val defaults = listOf("model-PORTFOLIO", "model-MAIN", "model-INSIGHTS", "model-MORE")
                    val positions =
                        defaults.map {
                            onNodeWithTag(it)
                                .assertIsDisplayed()
                                .fetchSemanticsNode()
                                .boundsInRoot.left
                        }
                    assertEquals(positions.sorted(), positions)
                    onNodeWithTag("model-ACTIVITY").assertDoesNotExist()
                    onNodeWithTag("model-INSIGHTS").performClick().assertIsSelected()
                    onNodeWithText("Insights").assertDoesNotExist()

                    openSettings()
                    openSettingsRow("more-activity")
                    onNodeWithTag("activity-search").assertIsDisplayed()
                    onNodeWithTag("model-MORE").assertIsSelected()
                    onNodeWithTag("model-back").performClick()
                    openSettingsRow("settings-navigation")

                    openSettingsRow("navigation-hide-markets")
                    openSettingsRow("navigation-show-activity")
                    repeat(2) { openSettingsRow("navigation-up-activity") }
                    openSettingsRow("navigation-show-favorites")
                    waitUntil(timeoutMillis = 10_000) { app.settings.navigation() == changed }
                    onNodeWithTag("model-MAIN").assertDoesNotExist()
                    val activity = onNodeWithTag("model-ACTIVITY").fetchSemanticsNode().boundsInRoot.left
                    val portfolio = onNodeWithTag("model-PORTFOLIO").fetchSemanticsNode().boundsInRoot.left
                    assertTrue(activity < portfolio)
                    openSettingsRow("settings-landing")
                    onNodeWithTag("settings-landing-favorites").performClick()
                    waitUntil(timeoutMillis = 10_000) { app.settings.general().landing == LandingPage.FAVORITES }
                }
                runDesktopComposeUiTest(width = 390, height = 844) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodesWithTag("market-favorites-filter-toggle").fetchSemanticsNodes().isNotEmpty()
                    }
                    onNodeWithTag("model-FAVORITES").assertIsSelected()
                    onNodeWithTag("market-views").assertDoesNotExist()
                    openSettings()
                    openSettingsRow("more-markets")
                    onNodeWithTag("model-MORE").assertIsSelected()
                    onNodeWithTag("market-views").assertIsDisplayed()
                    onNodeWithTag("model-back").performClick()
                    openSettingsRow("settings-navigation")
                    openSettingsRow("navigation-reset")
                    waitUntil(timeoutMillis = 10_000) { app.settings.navigation() == NavigationPreferences() }
                    onNodeWithTag("model-MAIN").assertIsDisplayed()
                    onNodeWithTag("model-FAVORITES").assertDoesNotExist()
                    assertEquals(LandingPage.FAVORITES, app.settings.general().landing)
                }
            }
        }
    }

    @Test
    fun fiveLargeTextTabsAndAlertsStayVisibleOnACompactScreen() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.settings.setNavigation(NavigationPreferences(listOf(PORTFOLIO, ANALYSIS, ACTIVITY, ALERTS)))
                runDesktopComposeUiTest(width = 320, height = 700) {
                    setContent {
                        val density = LocalDensity.current
                        CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) { ValrootApp(app, host) }
                    }
                    waitUntil(timeoutMillis = 10_000) { hasSettingsNavigation() }
                    for (tag in listOf("PORTFOLIO", "INSIGHTS", "ACTIVITY", "ALERTS", "MORE")) {
                        val bounds = onNodeWithTag("model-$tag").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                        assertTrue(bounds.left >= 0f && bounds.right <= 320f && bounds.top >= 0f && bounds.bottom <= 700f)
                    }
                    onNodeWithTag("model-ALERTS").performClick().assertIsSelected()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("notify-daily").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("notify-daily").performScrollTo().assertIsDisplayed()
                }
            }
        }
    }
}
