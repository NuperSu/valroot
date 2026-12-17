package io.valroot.ui

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test

@OptIn(ExperimentalTestApi::class)
class SettingsSearchKeyboardTest {
    @Test
    fun keyboardCanOpenSearchTypeImmediatelyAndEnterTheOnlyMatchingSection() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                runDesktopComposeUiTest(width = 411, height = 914) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-menu").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("model-menu").performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("settings-search").fetchSemanticsNodes().isNotEmpty() }
                    val search = onNodeWithTag("settings-search").performScrollTo()
                    search.performSemanticsAction(SemanticsActions.RequestFocus)
                    search.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
                    val field = onNodeWithTag("settings-search-query").assertIsFocused()
                    field.performTextInput("Full Transaction History")
                    onNodeWithTag("settings-match-data").assertExists()
                    field.performKeyInput { pressKey(Key.Enter) }
                    field.assertDoesNotExist()
                    onNodeWithTag("settings-history").assertExists()
                }
            }
        }
    }
}
