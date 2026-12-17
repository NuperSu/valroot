package io.valroot.ui

import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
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
import kotlin.test.assertTrue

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

    /** Connections list what needs the user first and fold manual accounts that hold nothing. */
    @Test fun connectionsPutAttentionFirstAndFoldEmptyManualAccounts() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.demo.seed()
                val owner =
                    app
                        .snapshot()
                        .ownership.owners
                        .first()
                        .id
                app.accounts.saveAccount(
                    io.valroot.core.ownership.Account(
                        io.valroot.core.model
                            .AccountId("aaa-empty"),
                        owner,
                        "Empty notes",
                        io.valroot.core.ownership.AccountKind.ACCOUNT,
                    ),
                )
                app.accounts.saveAccountAndTarget(
                    io.valroot.core.ownership.Account(
                        io.valroot.core.model
                            .AccountId("zzz-bybit"),
                        owner,
                        "Bybit",
                        io.valroot.core.ownership.AccountKind.ACCOUNT,
                    ),
                    io.valroot.core.ownership.TrackingTarget(
                        io.valroot.core.model
                            .TrackingTargetId("zzz-bybit-uid"),
                        io.valroot.core.model
                            .AccountId("zzz-bybit"),
                        io.valroot.core.ownership
                            .TargetIdentity(io.valroot.core.exchange.ExchangeKind.BYBIT.network, "uid", "1"),
                        io.valroot.core.ownership.TargetRole.LEAF,
                        "Bybit",
                    ),
                )
                runDesktopComposeUiTest(width = 420, height = 1400) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { hasSettingsNavigation() }
                    openSettings()
                    onNodeWithTag("settings-connections").performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("connection-zzz-bybit").fetchSemanticsNodes().isNotEmpty() }
                    val row =
                        androidx.compose.ui.test.SemanticsMatcher("connection row") { node ->
                            node.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.TestTag)?.let {
                                it.startsWith("connection-") && !it.startsWith("connection-sync") && it != "connection-attention"
                            } == true
                        }
                    val first =
                        onAllNodes(row)
                            .fetchSemanticsNodes()
                            .first()
                            .config[androidx.compose.ui.semantics.SemanticsProperties.TestTag]
                    assertEquals("connection-zzz-bybit", first)
                    onNodeWithText("Needs its Bybit API key again.").assertExists()
                    assertTrue(onAllNodesWithTag("connection-aaa-empty").fetchSemanticsNodes().isEmpty())
                    onNodeWithTag("connections-empty-toggle").performScrollTo().performClick()
                    onNodeWithTag("connection-aaa-empty").assertExists()
                }
            }
        }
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
                    waitUntil(timeoutMillis = 10_000) { hasSettingsNavigation() }
                    openInsights()
                    openSettings()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("settings-general").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("model-MORE").assertIsSelected()
                    onNodeWithTag("model-back").performClick()
                    onNodeWithTag("model-PORTFOLIO").performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("add-transaction").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("add-transaction").performClick()
                    onNodeWithTag("choose-csv").performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Import CSV file").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithText("Back").performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("choose-csv").fetchSemanticsNodes().isNotEmpty() }
                }
            }
        }
    }

    @Test
    fun desktopRailLeavesCoinForAccountsAndActivity() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.demo.seed()
                runDesktopComposeUiTest(width = 1440, height = 900) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-PORTFOLIO").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("model-PORTFOLIO").performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("coin-BTC").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("coin-BTC").performScrollTo().performClick()
                    onNodeWithTag("model-back").assertIsDisplayed()
                    onNodeWithTag("model-ACCOUNTS").performClick()
                    onNodeWithTag("model-ACCOUNTS").assertIsSelected()
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodesWithTag("accounts-import-history").fetchSemanticsNodes().isNotEmpty()
                    }
                    onNodeWithTag("model-ACTIVITY").performClick()
                    onNodeWithTag("model-ACTIVITY").assertIsSelected()
                    onNodeWithTag("activity-search").assertIsDisplayed()
                    onNodeWithTag("activity-filters-toggle").performClick()
                    onNodeWithTag("activity-kind-filter").assertIsDisplayed()
                }
            }
        }
    }
}
