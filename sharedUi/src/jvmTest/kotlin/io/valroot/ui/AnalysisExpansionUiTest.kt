package io.valroot.ui

import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.application.NavigationDestination
import io.valroot.core.application.NavigationPreferences
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.storage.BundledSqliteDatabase
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class AnalysisExpansionUiTest {
    @Test
    fun escapeClosesHistoryBeforeReturningToMore() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.settings.setNavigation(
                    NavigationPreferences(listOf(NavigationDestination.PORTFOLIO, NavigationDestination.MARKETS)),
                )
                app.demo.seed()
                runDesktopComposeUiTest(width = 390, height = 844) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { hasSettingsNavigation() }
                    openSettings()
                    openSettingsRow("more-analysis")
                    onNodeWithTag("analysis-open-time-machine").performScrollTo().performClick()
                    onNodeWithTag("time-machine-date").performScrollTo().performClick()
                    onNodeWithTag("time-machine-date-input").performScrollTo().performClick().assertIsFocused().performKeyInput {
                        pressKey(Key.Escape)
                    }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("analysis-range").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("time-machine").assertDoesNotExist()
                    onNodeWithTag("model-back").performClick()
                    onNodeWithTag("more-analysis").assertExists()
                }
            }
        }
    }

    @Test
    fun opensAnalysisOnPhoneAndDesktopAndNavigatesToAndFromRealTimeMachine() {
        for ((w, h) in listOf(390 to 844, 1440 to 900)) {
            BundledSqliteDatabase(":memory:").use { db ->
                ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                    val app = PortfolioApplication(db) { 1_800_000_000_000L }
                    app.settings.updateOnboarding(OnboardingAction.Skip)
                    app.demo.seed()
                    val captures = File("build/expansion-previews").apply { mkdirs() }
                    runDesktopComposeUiTest(width = w, height = h) {
                        fun capture(name: String) {
                            ImageIO.write(
                                onAllNodes(isRoot()).onLast().captureToImage().toAwtImage(),
                                "png",
                                File(captures, "$name-${w}x$h.png"),
                            )
                        }
                        setContent { ValrootApp(app, host) }
                        waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-INSIGHTS").fetchSemanticsNodes().isNotEmpty() }
                        onNodeWithTag("model-INSIGHTS").performClick()
                        waitUntil(
                            timeoutMillis = 10_000,
                        ) { onAllNodesWithTag("analysis-investment-performance").fetchSemanticsNodes().isNotEmpty() }
                        onNodeWithTag("analysis-investment-performance").performScrollTo().assertIsDisplayed()
                        capture("analysis")
                        onNodeWithTag("analysis-bitcoin-benchmark").performScrollTo()
                        capture("bitcoin")
                        onNodeWithTag("analysis-open-time-machine").performScrollTo().performClick()
                        waitUntil(
                            timeoutMillis = 10_000,
                        ) { onAllNodesWithTag("time-machine-tab-holdings").fetchSemanticsNodes().isNotEmpty() }
                        onNodeWithText("Time Machine").assertIsDisplayed()
                        capture("time-machine")
                        onNodeWithTag("time-machine-present").performScrollTo().performClick()
                        onNodeWithTag("analysis-range").assertExists()
                        onNodeWithTag("analysis-calendar").performScrollTo().performClick()
                        waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("View in Time Machine").fetchSemanticsNodes().isNotEmpty() }
                        onNodeWithTag("analysis-calendar-body").performScrollTo()
                        capture("calendar")
                    }
                }
            }
        }
    }
}
