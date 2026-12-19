package io.valroot.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.application.LandingPage
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.model.AssetId
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class AmountPrivacyTest {
    @Test fun eyeButtonReplacesAmountsWithAsterisksAndKeepsPercentages() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.demo.seed()
                app.settings.setLandingPage(LandingPage.PORTFOLIO)
                runDesktopComposeUiTest(width = 600, height = 1400) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("balance-visibility").fetchSemanticsNodes().isNotEmpty() }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("$", substring = true).fetchSemanticsNodes().isNotEmpty() }
                    assertTrue(onAllNodesWithText(HIDDEN_AMOUNT).fetchSemanticsNodes().isEmpty())
                    onNodeWithTag("balance-visibility").performClick()
                    waitUntil(timeoutMillis = 10_000) { app.settings.general().hideAmounts }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(HIDDEN_AMOUNT).fetchSemanticsNodes().size >= 2 }
                    onNodeWithText("$65,000.00", substring = true).assertDoesNotExist()
                    val dollars =
                        onAllNodesWithText("$", substring = true)
                            .fetchSemanticsNodes()
                            .mapNotNull {
                                it.config
                                    .getOrNull(SemanticsProperties.Text)
                                    ?.joinToString()
                            }
                    assertTrue(dollars.all { it.startsWith("Unit price") || it.contains("·") || it.contains("<$") }, dollars.toString())
                    onNodeWithText("Explain value change").performScrollTo().performClick()
                    waitUntil(
                        timeoutMillis = 10_000,
                    ) { onAllNodesWithText("Chart covers", substring = true).fetchSemanticsNodes().isNotEmpty() }
                    val explanation =
                        onAllNodes(hasAnyAncestor(hasTestTag("portfolio-value-explanation")), useUnmergedTree = true)
                            .fetchSemanticsNodes()
                            .flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                            .map { it.text }
                    assertTrue(explanation.any { it.contains(HIDDEN_AMOUNT) }, explanation.toString())
                    assertTrue(explanation.none { it.contains("$") }, explanation.toString())
                    assertTrue(explanation.any { it.startsWith("Value change · ") }, explanation.toString())
                    onNodeWithText("Explain value change").performScrollTo().performClick()
                    onNodeWithTag("balance-visibility").performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10_000) { !app.settings.general().hideAmounts }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(HIDDEN_AMOUNT).fetchSemanticsNodes().isEmpty() }
                }
            }
        }
    }

    @Test fun unpricedPortfolioShowsTheHoldingWithoutAToggle() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.demo.seed()
                app.assets.setCurrency(AssetId("EUR"))
                app.settings.setLandingPage(LandingPage.PORTFOLIO)
                runDesktopComposeUiTest(width = 600, height = 1400) {
                    setContent { ValrootStartup(animate = false) { ValrootApp(app, host) } }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("coin-BTC").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithText("No holdings yet").assertDoesNotExist()
                    onNodeWithTag("holdings-unpriced-toggle").assertDoesNotExist()
                    onNodeWithText("Unpriced").assertExists()
                }
            }
        }
    }

    @Test fun fullTransactionHistoryHidesQuantities() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.demo.seed()
                app.settings.setHideAmounts(true)
                runDesktopComposeUiTest(width = 600, height = 1400) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { hasSettingsNavigation() }
                    openSettings()
                    openSettingsRow("settings-data")
                    openSettingsRow("settings-history")
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(HIDDEN_AMOUNT).fetchSemanticsNodes().isNotEmpty() }
                    val quantity = Regex("""[+-]?\d[\d,.]* [A-Z]{2,}""")
                    val texts =
                        onAllNodes(isRoot())
                            .fetchSemanticsNodes()
                            .flatMap { root ->
                                generateSequence(listOf(root)) { it.flatMap { node -> node.children }.ifEmpty { null } }.flatten()
                            }.flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }
                            .map { it.text }
                    assertTrue(texts.none { quantity.matches(it) }, texts.toString())
                }
            }
        }
    }
}
