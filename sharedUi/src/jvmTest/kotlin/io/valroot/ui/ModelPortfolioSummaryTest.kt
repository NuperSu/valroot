package io.valroot.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.valroot.core.application.ActivityFilter
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.model.AccountId
import io.valroot.core.model.OwnerId
import io.valroot.core.model.PortfolioId
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.ownership.Portfolio
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.ui.model.ModelPortfolioSummary
import io.valroot.ui.model.ModelPortfolioSummaryState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ModelPortfolioSummaryTest {
    @Test
    fun emptyPortfolioCardUsesOnlyActiveNongroupAccountsInTheSelectedScope() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 1_800_000_000_000L }
            val owner = OwnerId("owner")
            val group = Account(AccountId("group"), owner, "Group", AccountKind.GROUP)
            val child = Account(AccountId("child"), owner, "Child", AccountKind.ACCOUNT, group.id)
            val outside = Account(AccountId("outside"), owner, "Outside", AccountKind.ACCOUNT)
            val portfolio = PortfolioId("selected")
            app.accounts.saveOwner(Owner(owner, "Owner"))
            app.accounts.saveAccount(group)
            app.accounts.saveAccount(child)
            app.accounts.saveAccount(outside)
            app.accounts.savePortfolio(Portfolio(portfolio, "Selected", "USD", accountIds = setOf(group.id)))
            val filter = ActivityFilter(portfolio = portfolio)

            assertEquals(true, app.snapshot(filter).hasActiveAccounts)
            app.accounts.archiveAccount(child.id)
            assertEquals(false, app.snapshot(filter).hasActiveAccounts)
            assertEquals(true, app.snapshot().hasActiveAccounts)
            app.accounts.archiveAccount(outside.id)
            assertEquals(false, app.snapshot().hasActiveAccounts)
        }
    }

    @Test
    fun compactPortfolioKeepsCaretAndEveryRangeVisibleAtLargeText() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.demo.seed()
                runDesktopComposeUiTest(width = 390, height = 930) {
                    setContent {
                        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                            ValrootApp(app, host)
                        }
                    }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-PORTFOLIO").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("model-PORTFOLIO").performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("portfolio-history").fetchSemanticsNodes().isNotEmpty() }

                    val label = onNodeWithText("All portfolios", useUnmergedTree = true).getBoundsInRoot()
                    val caret = onNodeWithTag("portfolio-selector-caret", useUnmergedTree = true).getBoundsInRoot()
                    assertTrue(caret.left >= label.right && caret.top >= label.top && caret.bottom <= label.bottom)
                    onNodeWithTag("portfolio-history").assertIsDisplayed()

                    for (range in HISTORY_RANGE_LABELS.values) {
                        val chip = onNodeWithText(range).assertIsDisplayed()
                        val visible = chip.getBoundsInRoot()
                        val full = chip.getUnclippedBoundsInRoot()
                        assertTrue(visible.right - visible.left >= full.right - full.left - 0.5.dp, "$range is clipped")
                    }
                    onNodeWithText("ALL").performClick().assertIsSelected()
                }
            }
        }
    }

    @Test
    fun unsupportedRangesAreDisabled() {
        val selected = mutableListOf<String>()
        runDesktopComposeUiTest(width = 600, height = 900) {
            setContent {
                ModelPortfolioSummary(
                    state =
                        ModelPortfolioSummaryState(
                            balance = "—",
                            currency = "USD",
                            change = "—",
                            percentChange = "—",
                            selectedRange = "1D",
                            chartPoints = emptyList(),
                            enabledRanges = setOf("1D"),
                            chartTopLabel = "—",
                            chartBottomLabel = "—",
                        ),
                    wide = false,
                    short = false,
                    onRangeSelected = { selected += it },
                )
            }
            onNodeWithText("1H").assertIsNotEnabled()
            onNodeWithText("1D").performClick()
            runOnIdle { assertEquals(listOf("1D"), selected) }
        }
    }

    @Test
    fun rangeControlsDeliverTheirSelectionToTheHost() {
        var selected by mutableStateOf("1D")
        val selections = mutableListOf<String>()
        runDesktopComposeUiTest(width = 600, height = 900) {
            setContent {
                ModelPortfolioSummary(
                    state =
                        ModelPortfolioSummaryState(
                            balance = "123.45",
                            currency = "EUR",
                            change = "—",
                            percentChange = "—",
                            selectedRange = selected,
                            chartPoints = listOf(0.2f, 0.8f),
                            chartTopLabel = "High",
                            chartBottomLabel = "Low",
                        ),
                    wide = false,
                    short = false,
                    onRangeSelected = {
                        selections += it
                        selected = it
                    },
                )
            }
            onNodeWithText("123.45").assertIsDisplayed()
            onNodeWithText("EUR").assertIsDisplayed()
            for (range in listOf("1H", "1D", "1W", "1M", "YTD", "1Y", "ALL")) {
                onNodeWithText(range).performClick()
            }
            runOnIdle {
                assertEquals(listOf("1H", "1D", "1W", "1M", "YTD", "1Y", "ALL"), selections)
                assertEquals("ALL", selected)
            }
        }
    }
}
