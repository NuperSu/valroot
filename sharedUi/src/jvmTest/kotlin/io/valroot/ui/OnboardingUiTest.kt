package io.valroot.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class OnboardingUiTest {
    @Test
    fun firstLaunchOpensBackupWithoutPickingFilesOrContactingProviders() {
        BundledSqliteDatabase(":memory:").use { db ->
            TestHost().use { host ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                runDesktopComposeUiTest(width = 390, height = 800) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodesWithTag("onboarding-restore").fetchSemanticsNodes().isNotEmpty()
                    }
                    onNodeWithTag("onboarding-restore").performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Restore a backup").fetchSemanticsNodes().isNotEmpty() }
                    assertTrue(app.settings.onboarding()!!.skipped)
                    assertTrue(
                        app
                            .snapshot()
                            .ownership.accounts
                            .isEmpty(),
                    )
                    assertEquals(0, host.refreshRequests)
                    assertEquals(0, host.priceRequests)
                }
            }
        }
    }

    @Test
    fun firstLaunchOffersWalletExchangeAndImportsBeforeAnyNetworkRequest() {
        BundledSqliteDatabase(":memory:").use { db ->
            TestHost().use { host ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                runDesktopComposeUiTest(width = 390, height = 800) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodesWithTag("onboarding-add").fetchSemanticsNodes().isNotEmpty()
                    }
                    onNodeWithTag("onboarding-add").performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("choose-wallet").fetchSemanticsNodes().isNotEmpty() }
                    listOf("choose-wallet", "choose-exchange", "choose-exchange-import", "choose-csv", "choose-manual").forEach {
                        onNodeWithTag(it).assertExists()
                    }
                    onNodeWithTag("choose-wallet").performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("connect-kind-bitcoin").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("workflow-screen").assertExists()
                    onNodeWithTag("connect-kind-evm").assertExists()
                    onNodeWithTag("connect-kind-solana").assertExists()
                    onNodeWithText("Back").performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("choose-wallet").fetchSemanticsNodes().isNotEmpty() }
                    assertTrue(app.settings.onboarding()!!.skipped)
                    assertTrue(
                        app
                            .snapshot()
                            .ownership.accounts
                            .isEmpty(),
                    )
                    assertEquals(0, host.refreshRequests)
                    assertEquals(0, host.priceRequests)
                }
            }
        }
    }

    @Test
    fun firstLaunchCanExploreOfflineInOneAction() {
        BundledSqliteDatabase(":memory:").use { db ->
            TestHost().use { host ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                runDesktopComposeUiTest(width = 390, height = 800) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodesWithTag("onboarding-explore").fetchSemanticsNodes().isNotEmpty()
                    }
                    onNodeWithTag("onboarding-explore").performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("portfolio-empty-add").fetchSemanticsNodes().isNotEmpty() }
                    assertTrue(app.settings.onboarding()!!.skipped)
                    assertTrue(
                        app
                            .snapshot()
                            .ownership.accounts
                            .isEmpty(),
                    )
                    assertEquals(0, host.refreshRequests)
                    assertEquals(0, host.priceRequests)
                }
            }
        }
    }

    @Test
    fun erasingLocalDataReturnsToFreshOnboardingWithoutHostRevision() {
        BundledSqliteDatabase(":memory:").use { db ->
            TestHost().use { host ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                host.eraseData = { app.backup.wipe() }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.demo.seed()
                runDesktopComposeUiTest(width = 1000, height = 900) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodesWithText("Markets").fetchSemanticsNodes().isNotEmpty()
                    }
                    openRedesignSettings()
                    openSettingsRow("settings-data")
                    openSettingsRow("settings-erase")
                    onNodeWithText("Type ERASE to confirm").performTextInput("ERASE")
                    onNodeWithText("Erase this device’s data").performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodesWithText("Set up your space").fetchSemanticsNodes().isNotEmpty()
                    }
                    assertEquals(0L, host.dataRevision.value)
                    assertEquals(
                        io.valroot.core.onboarding
                            .OnboardingState(),
                        app.settings.onboarding(),
                    )
                    assertTrue(
                        app
                            .snapshot()
                            .ownership.accounts
                            .isEmpty(),
                    )
                    assertTrue(!app.snapshot().sampleData)
                }
            }
        }
    }

    @Test
    fun freshInstallCanCompleteWithoutAccountsOrNetworkRequests() {
        BundledSqliteDatabase(":memory:").use { db ->
            TestHost().use { host ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                runDesktopComposeUiTest(width = 420, height = 900) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodesWithText("Set up your space").fetchSemanticsNodes().isNotEmpty()
                    }
                    for (title in listOf("Explore supported sources", "Ready at your pace")) {
                        onNodeWithText("Continue").performScrollTo().performClick()
                        waitUntil(timeoutMillis = 10_000) {
                            onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty()
                        }
                    }
                    onNodeWithTag("onboarding-finish").performScrollTo().performClick()
                    // "Open my portfolio" opens Portfolio, where the + button adds the first source.
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodesWithTag("add-transaction").fetchSemanticsNodes().isNotEmpty()
                    }
                    // An empty portfolio says what goes into it and offers the first source.
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("portfolio-empty-add").fetchSemanticsNodes().isNotEmpty() }
                    assertTrue(app.settings.onboarding()!!.completed)
                    assertTrue(
                        app
                            .snapshot()
                            .ownership.accounts
                            .isEmpty(),
                    )
                    assertEquals(0, host.refreshRequests)
                    assertEquals(0, host.priceRequests)
                    assertTrue(!app.snapshot().sampleData)
                }
            }
        }
    }

    @Test
    fun freshInstallCanSkipOfflineAndResumeSavedSetupFromSettings() {
        BundledSqliteDatabase(":memory:").use { db ->
            TestHost().use { host ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                runDesktopComposeUiTest(width = 1000, height = 900) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodesWithText("Set up your space").fetchSemanticsNodes().isNotEmpty()
                    }
                    onNodeWithText("Continue").performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodesWithText("Explore supported sources").fetchSemanticsNodes().isNotEmpty()
                    }
                    onNodeWithText("Skip setup for now").performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodesWithText("Markets").fetchSemanticsNodes().isNotEmpty()
                    }
                    openRedesignSettings()
                    openSettingsRow("settings-support")
                    openSettingsRow("settings-resume-setup")
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodesWithText("Explore supported sources").fetchSemanticsNodes().isNotEmpty()
                    }
                    assertEquals(0, host.refreshRequests)
                    assertEquals(0, host.priceRequests)
                    assertTrue(
                        app
                            .snapshot()
                            .ownership.accounts
                            .isEmpty(),
                    )
                    assertTrue(!app.snapshot().sampleData)
                }
            }
        }
    }
}

/** Accept both forms of navigation through the real app entry point. */
@OptIn(ExperimentalTestApi::class)
internal fun androidx.compose.ui.test.ComposeUiTest.openRedesignSettings() {
    val tag =
        listOf("model-SETTINGS", "model-MORE", "model-menu")
            .first { onAllNodesWithTag(it).fetchSemanticsNodes().isNotEmpty() }
    onNodeWithTag(tag).performClick()
}
