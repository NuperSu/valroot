package io.valroot.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertTrue

/** Exchange entry points in the app as shipped: Add › Connect Exchange Account and Settings › Import exchange exports. */
@OptIn(ExperimentalTestApi::class)
class ExchangeImportEntryTest {
    @Test fun settingsOpensTheExchangeImport() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                runDesktopComposeUiTest(width = 390, height = 844) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-menu").fetchSemanticsNodes().isNotEmpty() }
                    openSettings()
                    openSettingsRow("settings-data")
                    openSettingsRow("settings-exchange-import")
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("exchange-import-files").fetchSemanticsNodes().isNotEmpty() }
                }
            }
        }
    }

    @Test fun addOpensExchangeExportsAndReturnsToTheChooser() {
        BundledSqliteDatabase(":memory:").use { db ->
            TestHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                runDesktopComposeUiTest(width = 560, height = 900) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-PORTFOLIO").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("model-PORTFOLIO").performClick()
                    onNodeWithTag("add-transaction").performClick()
                    onNodeWithTag("choose-exchange-import").performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("exchange-import-files").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithText("Close").performClick()
                    onNodeWithTag("choose-exchange-import").assertIsEnabled()
                }
            }
        }
    }

    @Test fun walletChooserUsesEvmForHyperliquid() {
        runDesktopComposeUiTest(width = 800, height = 1400) {
            setContent {
                WalletKindDialog({}, {}, {}, onExchange = {}, onSolana = {})
            }
            onNodeWithTag("connect-kind-evm").assertIsEnabled()
            assertTrue(onAllNodesWithTag("connect-kind-hyperliquid").fetchSemanticsNodes().isEmpty())
            // Exchange accounts have their own choice, so Connect Wallet does not repeat them.
            assertTrue(onAllNodesWithTag("connect-kind-bybit").fetchSemanticsNodes().isEmpty())
        }
    }

    @Test fun addConnectsAnExchangeAccountFromItsOwnChoices() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                runDesktopComposeUiTest(width = 390, height = 844) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-PORTFOLIO").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("model-PORTFOLIO").performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("add-transaction").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("add-transaction").performClick()
                    onNodeWithTag("choose-exchange").performScrollTo().assertIsEnabled().performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("connect-kind-bybit").fetchSemanticsNodes().isNotEmpty() }
                    assertTrue(onAllNodesWithTag("connect-kind-bitcoin").fetchSemanticsNodes().isEmpty())
                    assertTrue(onAllNodesWithTag("connect-kind-hyperliquid").fetchSemanticsNodes().isEmpty())
                    onNodeWithTag("connect-kind-bybit").performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("bybit-connect-confirm").fetchSemanticsNodes().isNotEmpty() }
                }
            }
        }
    }
}
