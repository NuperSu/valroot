package io.valroot.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class SidebarSettingsTest {
    /** On a wide window Settings has its own sidebar entry, marked while Settings is open instead of the page behind it. */
    @Test fun theSidebarMarksSettingsWhileItIsOpen() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.demo.seed()
                runDesktopComposeUiTest(width = 1400, height = 900) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-SETTINGS").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("model-PORTFOLIO").performClick()
                    onNodeWithTag("model-PORTFOLIO").assertIsSelected()
                    onNodeWithTag("model-SETTINGS").performClick()
                    waitForIdle()
                    onNodeWithTag("model-SETTINGS").assertIsSelected()
                    onNodeWithTag("model-PORTFOLIO").assertIsNotSelected()
                }
            }
        }
    }
}
