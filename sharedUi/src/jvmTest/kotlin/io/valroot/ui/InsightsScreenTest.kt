package io.valroot.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import io.valroot.core.application.LandingPage
import io.valroot.core.application.MoneyWeightedReturn
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.ReturnStatus
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.ui.model.sharePercent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class InsightsScreenTest {
    @Test fun everySectionHasDataAndDecisionsIsGone() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.demo.seed()
                app.settings.setLandingPage(LandingPage.INSIGHTS)
                runDesktopComposeUiTest(width = 600, height = 3200) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("insights-performance").fetchSemanticsNodes().isNotEmpty() }
                    // The return either shows a rate or says why it cannot; it never stays "Calculating…".
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("Calculating…").fetchSemanticsNodes().isEmpty() }
                    for (tag in listOf(
                        "insights-history",
                        "insights-diversity",
                        "insights-gains",
                        "insights-location",
                        "insights-fees",
                        "insights-worth",
                    )) {
                        onNodeWithTag(tag).performScrollTo()
                    }
                    // Every example holding has a price, so no account value leaves one out.
                    assertTrue(onAllNodesWithTag("insights-location-note").fetchSemanticsNodes().isEmpty())
                    assertTrue(onAllNodesWithText("Decisions").fetchSemanticsNodes().isEmpty())
                    // The example has no trades in this period, so there is no trade card to show.
                    assertTrue(onAllNodesWithTag("insights-trades").fetchSemanticsNodes().isEmpty())
                    assertTrue(onAllNodesWithText("Unavailable").fetchSemanticsNodes().isEmpty())
                    onNodeWithTag("insights-range-1Y").performScrollTo().performClick()
                    waitUntil(
                        timeoutMillis = 10_000,
                    ) { onAllNodesWithText("MONEY-WEIGHTED RETURN · 1Y").fetchSemanticsNodes().isNotEmpty() }
                }
            }
        }
    }

    @Test fun pricedAssetsShowPerformanceAndAShortCoverageNote() {
        val result =
            MoneyWeightedReturn(
                startMillis = 0L,
                endMillis = 86_400_000L,
                currency = AssetId("USD"),
                startValue = ExactDecimal.parse("100"),
                endValue = ExactDecimal.parse("105"),
                contributions = ExactDecimal.parse("0"),
                withdrawals = ExactDecimal.parse("0"),
                gain = ExactDecimal.parse("5"),
                periodReturn = 0.05,
                annualReturn = null,
                status = ReturnStatus.OK,
                leftOutAssets = 2,
            )
        val state = returnState(result, hidden = false)

        assertTrue(state.available)
        assertEquals("+5.00%", state.periodReturn)
        assertEquals("The return leaves out 2 assets that lack a saved price at some point in this period.", state.status)
        assertEquals("+$5.00", state.rows.single { it.label == "Investment gain" }.value)
    }

    /** A sold-out holding stays in Gains Reporting with its gain, or — when the gain is unknown; only a known zero leaves. */
    @Test fun soldOutHoldingsLeaveGainsReportingOnlyAtAKnownZero() {
        val btc = io.valroot.core.bitcoin.BITCOIN_ASSET
        val usd = AssetId("USD")
        val account =
            io.valroot.core.model
                .AccountId("manual")

        fun realized(
            buyPrice: String?,
            sellPrice: String,
        ): String? =
            BundledSqliteDatabase(":memory:").use { db ->
                val app = PortfolioApplication(db) { 10_000L }
                app.snapshot()
                app.accounts.saveOwner(
                    io.valroot.core.ownership
                        .Owner(
                            io.valroot.core.model
                                .OwnerId("owner"),
                            "Owner",
                        ),
                )
                app.accounts.saveAccount(
                    io.valroot.core.ownership.Account(
                        account,
                        io.valroot.core.model
                            .OwnerId("owner"),
                        "Local account",
                        io.valroot.core.ownership.AccountKind.ACCOUNT,
                    ),
                )

                fun draft(
                    id: String,
                    type: io.valroot.core.application.TransactionType,
                    time: Long,
                    price: String?,
                ) = io.valroot.core.application.TransactionDraft(
                    io.valroot.core.model
                        .ActivityId(id),
                    type,
                    btc,
                    account,
                    ExactDecimal.parse("1"),
                    time,
                    usd,
                    price?.let(ExactDecimal::parse),
                )
                app.transactions.saveTransaction(
                    if (buyPrice == null) {
                        draft("in", io.valroot.core.application.TransactionType.DEPOSIT, 1000, null)
                    } else {
                        draft("in", io.valroot.core.application.TransactionType.BUY, 1000, buyPrice)
                    },
                )
                app.transactions.saveTransaction(draft("out", io.valroot.core.application.TransactionType.SELL, 2000, sellPrice))
                insightsState(app.snapshot(), emptyList(), "1M", emptyList(), "All", null, app.accounting.report(), false, null, false)
                    .gains
                    .singleOrNull { it.id == btc.value }
                    ?.realized
            }
        assertEquals("+$50.00", realized("100", "150"))
        assertEquals("—", realized(null, "150"))
        assertEquals(null, realized("100", "100"))
    }

    /** Bitcoin on chain and on an exchange is one coin in Diversity and Gains, with its quantities and values added up. */
    @Test fun aCoinHeldThroughSeveralAssetsIsOneEntry() {
        val btc = io.valroot.core.bitcoin.BITCOIN_ASSET
        val usd = AssetId("USD")
        val account =
            io.valroot.core.model
                .AccountId("manual")
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 10_000L }
            app.snapshot()
            val owner =
                io.valroot.core.model
                    .OwnerId("owner")
            app.accounts.saveOwner(
                io.valroot.core.ownership
                    .Owner(owner, "Owner"),
            )
            app.accounts.saveAccount(
                io.valroot.core.ownership
                    .Account(account, owner, "Local account", io.valroot.core.ownership.AccountKind.ACCOUNT),
            )
            val exchangeBtc =
                app.market.coinAsset(
                    io.valroot.core.market
                        .CoinChoice("bitcoin", "BTC", "Bitcoin"),
                )
            listOf(btc to "1", exchangeBtc to "2").forEachIndexed { index, (asset, amount) ->
                app.transactions.saveTransaction(
                    io.valroot.core.application.TransactionDraft(
                        io.valroot.core.model
                            .ActivityId("buy-$index"),
                        io.valroot.core.application.TransactionType.BUY,
                        asset,
                        account,
                        ExactDecimal.parse(amount),
                        1000L + index,
                        usd,
                        ExactDecimal.parse("100"),
                    ),
                )
                app.prices.recordManual(
                    io.valroot.core.market.PriceObservation(
                        "price-$index",
                        io.valroot.core.model
                            .Price(asset, usd, ExactDecimal.parse("150")),
                        null,
                        9000L,
                        9000L,
                        true,
                    ),
                )
            }
            val state =
                insightsState(
                    app.snapshot(),
                    emptyList(),
                    "1M",
                    emptyList(),
                    "All",
                    null,
                    app.accounting.report(),
                    false,
                    null,
                    false,
                    coins = app.market.coinLinks(),
                )
            assertEquals(listOf("BTC" to "$450.00"), state.diversity.map { it.label to it.value })
            // The dollars paid have a row of their own.
            val row = state.gains.single { it.asset == "BTC" }
            assertEquals("3", row.owned)
            assertEquals("+$150.00", row.unrealized)
        }
    }

    /** Asset Worth follows the coin through every asset it was held as at each moment, and leaves a gap where one lacks a price. */
    @Test fun assetWorthFollowsTheCoinAcrossItsAssetsOverTime() {
        val btc = io.valroot.core.bitcoin.BITCOIN_ASSET
        val exchangeBtc = AssetId("coin:bitcoin")
        val usd = AssetId("USD")
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 10_000L }
            app.snapshot()
            val owner =
                io.valroot.core.model
                    .OwnerId("owner")
            val account =
                io.valroot.core.model
                    .AccountId("manual")
            app.accounts.saveOwner(
                io.valroot.core.ownership
                    .Owner(owner, "Owner"),
            )
            app.accounts.saveAccount(
                io.valroot.core.ownership
                    .Account(account, owner, "Local account", io.valroot.core.ownership.AccountKind.ACCOUNT),
            )
            app.transactions.saveTransaction(
                io.valroot.core.application.TransactionDraft(
                    io.valroot.core.model
                        .ActivityId("in"),
                    io.valroot.core.application.TransactionType.DEPOSIT,
                    btc,
                    account,
                    ExactDecimal.parse("1"),
                    1000L,
                    usd,
                ),
            )
            app.prices.recordManual(
                io.valroot.core.market.PriceObservation(
                    "now",
                    io.valroot.core.model
                        .Price(btc, usd, ExactDecimal.parse("100")),
                    null,
                    9000L,
                    9000L,
                    true,
                ),
            )

            fun held(
                asset: AssetId,
                value: String?,
            ) = io.valroot.core.application.AssetValuation(
                asset,
                io.valroot.core.model
                    .AtomicAmount(
                        asset,
                        io.valroot.core.model.ExactInteger
                            .parse("1"),
                    ),
                null,
                if (value == null) io.valroot.core.market.PriceStatus.MISSING else io.valroot.core.market.PriceStatus.FRESH,
                value?.let(ExactDecimal::parse),
                null,
            )
            val chart =
                listOf(
                    io.valroot.core.application
                        .HistoryPoint(1000L, listOf(held(exchangeBtc, "100"))),
                    io.valroot.core.application
                        .HistoryPoint(2000L, listOf(held(exchangeBtc, null), held(btc, "50"))),
                    io.valroot.core.application
                        .HistoryPoint(3000L, listOf(held(btc, "100"))),
                )
            val state =
                insightsState(
                    app.snapshot(),
                    chart,
                    "1M",
                    emptyList(),
                    "All",
                    null,
                    null,
                    false,
                    btc.value,
                    false,
                    coins = mapOf(btc to "bitcoin", exchangeBtc to "bitcoin"),
                )
            assertEquals(listOf(100.0, null, 100.0), state.worth?.values)
        }
    }

    /** Tapping a donut slice names it in the centre with its share; tapping it again returns to the largest. */
    @Test fun tappingADiversitySliceChoosesIt() {
        val slices =
            listOf(
                io.valroot.ui.model
                    .ModelSlice("btc", "BTC", .6f, "$60", androidx.compose.ui.graphics.Color.Red, "Bitcoin"),
                io.valroot.ui.model
                    .ModelSlice("eth", "ETH", .4f, "$40", androidx.compose.ui.graphics.Color.Blue, "Ethereum"),
            )
        // Slices run clockwise from the top: the left of the ring is ETH, the right BTC.
        assertEquals(
            "eth",
            io.valroot.ui.model
                .sliceAt(slices, 180f)
                ?.id,
        )
        assertEquals(
            "btc",
            io.valroot.ui.model
                .sliceAt(slices, 0f)
                ?.id,
        )
        runDesktopComposeUiTest(width = 400, height = 1400) {
            setContent {
                androidx.compose.foundation.layout.Column {
                    io.valroot.ui.model.ModelInsights(
                        io.valroot.ui.model
                            .ModelInsightsState(diversity = slices),
                        false,
                    ) {}
                }
            }

            // Full names appear only in the centre; the legend shows symbols.
            fun centre() =
                listOf("Bitcoin", "Ethereum").filter { name ->
                    onAllNodesWithText(name, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
                }
            assertEquals(listOf("Bitcoin"), centre())

            fun tapLeftOfRing() =
                onNodeWithTag("diversity-donut").performTouchInput {
                    val pad = 12.dp.toPx()
                    val radius = .8f * (width - 2 * pad) / 2
                    click(
                        androidx.compose.ui.geometry
                            .Offset(width / 2f - radius, height / 2f),
                    )
                }
            tapLeftOfRing()
            assertEquals(listOf("Ethereum"), centre())
            tapLeftOfRing()
            assertEquals(listOf("Bitcoin"), centre())
        }
    }

    @Test fun sparseInsightsKeepsRecoveryAndReportingActionsWithoutDecorativeDonuts() {
        val actions = mutableListOf<io.valroot.ui.model.ModelInsightsAction>()
        val slice =
            io.valroot.ui.model
                .ModelSlice("btc", "BTC", 1f, "$100", androidx.compose.ui.graphics.Color.Red)
        runDesktopComposeUiTest(width = 600, height = 2400) {
            setContent {
                androidx.compose.foundation.layout.Column {
                    io.valroot.ui.model.ModelInsights(
                        io.valroot.ui.model.ModelInsightsState(
                            performance =
                                io.valroot.ui.model.ModelReturnState(
                                    status = "Not enough history",
                                    recovery = "Review history",
                                ),
                            diversity = listOf(slice),
                            location = listOf(slice),
                        ),
                        true,
                    ) { actions += it }
                }
            }
            assertTrue(onAllNodesWithTag("diversity-donut").fetchSemanticsNodes().isEmpty())
            assertTrue(onAllNodesWithTag("location-donut").fetchSemanticsNodes().isEmpty())
            assertTrue(onAllNodesWithText("Value at start").fetchSemanticsNodes().isEmpty())
            onAllNodesWithText("Review history")[0].performClick()
            onAllNodesWithText("Cost basis records, classification and export")[0].performClick()
            assertEquals(
                listOf(io.valroot.ui.model.ModelInsightsAction.OpenPortfolio, io.valroot.ui.model.ModelInsightsAction.OpenAccounting),
                actions,
            )
            assertTrue(onAllNodesWithText("No fees recorded in this period").fetchSemanticsNodes().isNotEmpty())
        }
    }

    @Test fun sharesRoundToTheNearestTenthOfAPercent() {
        assertEquals("20.0%", sharePercent(0.19999f))
        assertEquals("12.3%", sharePercent(0.1234f))
        assertEquals("<0.1%", sharePercent(0.0004f))
        assertEquals("0.0%", sharePercent(0f))
    }

    @Test fun aFailedReturnIsUnavailableRatherThanCalculating() {
        assertEquals("Calculating…", returnState(null, hidden = false).status)
        assertEquals("The return could not be calculated for this period.", returnState(null, hidden = false, failed = true).status)
    }

    @Test fun historyWithoutTwoMomentsSaysSoInsteadOfCalculating() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 1_800_000_000_000L }
            val state =
                insightsState(app.snapshot(), emptyList(), "1H", emptyList(), "All", null, null, false, null, false, shortHistory = true)
            assertEquals("There is not enough history in this period to calculate a return.", state.performance.status)
        }
    }

    @Test fun chartsStillLoadingSayHistoryIsUpdatingNotUnavailable() {
        for (loading in listOf(true, false)) {
            runDesktopComposeUiTest(width = 400, height = 2000) {
                setContent {
                    androidx.compose.foundation.layout.Column {
                        io.valroot.ui.model
                            .ModelInsights(
                                io.valroot.ui.model
                                    .ModelInsightsState(loading = loading),
                                false,
                            ) {}
                    }
                }
                val updating = onAllNodesWithText("Updating history…").fetchSemanticsNodes().size
                val unavailable = onAllNodesWithText("History unavailable").fetchSemanticsNodes().size
                kotlin.test.assertEquals(if (loading) 2 to 0 else 0 to 1, updating to unavailable)
            }
        }
    }
}
