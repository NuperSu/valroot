package io.valroot.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.model.AssetId
import io.valroot.core.model.Rational
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.ui.model.ModelChangeTone
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class NavigationPolishTest {
    /** An amount shown as $0.00 is neither a gain nor a loss: no sign and no colour. */
    @Test fun amountsThatRoundToZeroAreNeutral() {
        val usd = AssetId("USD")
        assertEquals("$0.00", signedMoney(Rational.of("3") / Rational.of("1000"), usd))
        assertEquals(ModelChangeTone.NEUTRAL, tone(Rational.of("-4") / Rational.of("1000")))
        assertEquals(ModelChangeTone.NEGATIVE, tone(Rational.of("-1") / Rational.of("100")))
        assertEquals("+$0.01", signedMoney(Rational.of("1") / Rational.of("100"), usd))
    }

    /** Settings keeps the tab of the page it was opened from; closing an import opened from Add returns to Add. */
    @Test fun settingsKeepsItsTabAndAnImportReturnsToAdd() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.demo.seed()
                runDesktopComposeUiTest(width = 420, height = 900) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-INSIGHTS").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("model-INSIGHTS").performClick()
                    onNodeWithTag("model-menu").performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("General").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("model-INSIGHTS").assertIsSelected()
                    onNodeWithTag("model-back").performClick()
                    onNodeWithTag("model-PORTFOLIO").performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("add-transaction").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("add-transaction").performClick()
                    onNodeWithTag("choose-csv").performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Import CSV file").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithText("Close").performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("choose-csv").fetchSemanticsNodes().isNotEmpty() }
                }
            }
        }
    }
}
