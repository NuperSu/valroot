package io.valroot.ui

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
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
                    // No money amount remains on the Portfolio page; market prices next to quantities stay public.
                    val dollars =
                        onAllNodesWithText("$", substring = true)
                            .fetchSemanticsNodes()
                            .mapNotNull {
                                it.config
                                    .getOrNull(SemanticsProperties.Text)
                                    ?.joinToString()
                            }
                    assertTrue(dollars.all { it.contains("·") || it.contains("<$") }, dollars.toString())
                    onNodeWithText("✧  What's going on?").performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Portfolio value").fetchSemanticsNodes().isNotEmpty() }
                    val explanation =
                        onAllNodesWithText("Value changes include", substring = true)
                            .fetchSemanticsNodes()
                            .single()
                            .config
                            .getOrNull(SemanticsProperties.Text)
                            ?.joinToString()
                            .orEmpty()
                    assertTrue(explanation.contains(HIDDEN_AMOUNT), explanation)
                    assertTrue(!explanation.contains("$"), explanation)
                    assertTrue(!explanation.contains("Native movements include"), explanation)
                    onNodeWithText("Close").performClick()
                    onNodeWithTag("balance-visibility").performClick()
                    waitUntil(timeoutMillis = 10_000) { !app.settings.general().hideAmounts }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithText(HIDDEN_AMOUNT).fetchSemanticsNodes().isEmpty() }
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
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-menu").fetchSemanticsNodes().isNotEmpty() }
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
