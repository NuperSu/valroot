package io.valroot.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import io.valroot.core.application.ActivityFilter
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.TransactionDraft
import io.valroot.core.application.TransactionType
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.OwnerId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.storage.BundledSqliteDatabase
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class PhaseThreeTransactionsTest {
    private val btc = io.valroot.core.bitcoin.BITCOIN_ASSET
    private val usd = AssetId("USD")
    private val account = AccountId("manual")

    private fun setup(app: PortfolioApplication) {
        app.snapshot()
        app.accounts.saveOwner(Owner(OwnerId("owner"), "Owner"))
        app.accounts.saveAccount(Account(account, OwnerId("owner"), "Local account", AccountKind.ACCOUNT))
    }

    private fun trade(
        id: String,
        amount: String,
        price: String,
        type: TransactionType = TransactionType.BUY,
        time: Long = 1000L,
    ) = TransactionDraft(ActivityId(id), type, btc, account, ExactDecimal.parse(amount), time, usd, ExactDecimal.parse(price))

    /** A coin's transactions cover all its assets: Bitcoin on-chain and the shared exchange asset. */
    @Test fun aCoinsTimelineCoversEachOfItsAssets() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 10000L }
            setup(app)
            // Any second asset of the coin; the shared exchange asset of a coin is one.
            val exchangeBtc =
                app.market.coinAsset(
                    io.valroot.core.market
                        .CoinChoice("wrapped-bitcoin", "WBTC", "Wrapped Bitcoin"),
                )
            app.transactions.saveTransaction(trade("onchain", "1", "100"))
            app.transactions.saveTransaction(trade("exchange", "3", "200", time = 2000).copy(asset = exchangeBtc))
            val onlyOnChain = transactionTimeline(app, app.snapshot(), ActivityFilter(asset = btc), "All")
            assertEquals("1", onlyOnChain.metrics[2].value)
            val coin = transactionTimeline(app, app.snapshot(), ActivityFilter(asset = btc, sameCoin = setOf(exchangeBtc)), "All")
            assertEquals("2", coin.metrics[2].value)
            assertEquals("$175.00", coin.metrics[0].value, "weighted across both assets")
            assertEquals(listOf("Buy", "Buy"), coin.cards.map { it.kind })
            assertEquals(
                2,
                transactionTimeline(app, app.snapshot(), ActivityFilter(asset = btc, sameCoin = setOf(exchangeBtc)), "Buy").total,
            )
        }
    }

    /** An imported trade has no accounting treatment: its other leg, valued at the trade's time, is what it cost. */
    @Test fun importedTradesPaidInAnotherAssetCountInTheAverages() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 10_000_000L }
            setup(app)
            val usdt = AssetId("fixture:usdt")
            app.assets.register(
                io.valroot.core.market
                    .AssetDefinition(
                        usdt,
                        io.valroot.core.market
                            .AssetIdentity(io.valroot.core.market.AssetKind.CUSTOM, null, "USDT"),
                    ),
                io.valroot.core.market
                    .AssetMetadata("USDT", "Tether", 6, 0),
            )
            app.prices.recordManual(
                io.valroot.core.market.PriceObservation(
                    "usdt",
                    io.valroot.core.model
                        .Price(usdt, usd, ExactDecimal.parse("0.5")),
                    null,
                    1000,
                    1000,
                    true,
                ),
            )

            fun imported(
                id: String,
                legs: List<Pair<AssetId, String>>,
            ) {
                io.valroot.core.storage.Store(db).ingest(
                    io.valroot.core.storage.RawObservation(
                        id,
                        "fixture",
                        id,
                        "fixture",
                        "exchange",
                        "2024-01-01T00:00:00Z",
                        id,
                        "1",
                        io.valroot.core.storage
                            .sha256(id),
                        "fixture",
                    ),
                )
                io.valroot.core.ledger.ActivityRepository(db).save(
                    io.valroot.core.ledger.Activity(
                        ActivityId(id),
                        2000,
                        id,
                        io.valroot.core.ledger.ActivityKind.TRADE,
                        io.valroot.core.ledger.ActivityStatus.CONFIRMED,
                        legs.map { (asset, units) ->
                            io.valroot.core.ledger.Movement(
                                io.valroot.core.model
                                    .EventId("$id-${asset.value}"),
                                account,
                                io.valroot.core.model
                                    .AtomicAmount(
                                        asset,
                                        io.valroot.core.model.ExactInteger
                                            .parse(units),
                                    ),
                                io.valroot.core.ledger.MovementRole.TRADE_LEG,
                            )
                        },
                        setOf(
                            io.valroot.core.model
                                .SourceRecordId(id),
                        ),
                        "fixture",
                    ),
                )
            }
            // 1 BTC bought for 200 USDT ($100); 0.5 BTC sold for 150 USDT ($75).
            imported("buy", listOf(btc to "100000000", usdt to "-200000000"))
            imported("sell", listOf(btc to "-50000000", usdt to "150000000"))
            app.reload()
            val timeline = transactionTimeline(app, app.snapshot(), ActivityFilter(asset = btc), "All")
            assertEquals("$100.00", timeline.metrics[0].value)
            assertEquals("$150.00", timeline.metrics[1].value)

            // Exchange dollars (fiat:USD) are worth one dollar each without a saved price.
            val exchangeUsd =
                io.valroot.core.exchange.ExchangeAssets
                    .currency("USD")
            app.assets.register(
                io.valroot.core.exchange.ExchangeAssets
                    .currencyDefinition("USD"),
                io.valroot.core.market
                    .AssetMetadata("USD", "US dollar", 8, 0),
            )
            imported("dollars", listOf(btc to "100000000", exchangeUsd to "-30000000000"))
            app.reload()
            val withDollars = transactionTimeline(app, app.snapshot(), ActivityFilter(asset = btc), "All")
            assertEquals("$200.00", withDollars.metrics[0].value, "(100 + 300) / 2")

            // One conversion of BTC and USDT into a third asset does not say which part each brought.
            val third = AssetId("fixture:bnb")
            app.assets.register(
                io.valroot.core.market
                    .AssetDefinition(
                        third,
                        io.valroot.core.market
                            .AssetIdentity(io.valroot.core.market.AssetKind.CUSTOM, null, "BNB"),
                    ),
                io.valroot.core.market
                    .AssetMetadata("BNB", "BNB", 8, 0),
            )
            app.prices.recordManual(
                io.valroot.core.market.PriceObservation(
                    "bnb",
                    io.valroot.core.model
                        .Price(third, usd, ExactDecimal.parse("10")),
                    null,
                    1000,
                    1000,
                    true,
                ),
            )
            imported("dust", listOf(btc to "-10000000", usdt to "-1000000", third to "30000000"))
            app.reload()
            val withDust = transactionTimeline(app, app.snapshot(), ActivityFilter(asset = btc), "All")
            assertEquals("$150.00 · from 1 of 2 sells", withDust.metrics[1].value)
        }
    }

    @Test fun timelineUsesWeightedGrossExecutionsAndExportsAllMatchingPages() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 10000L }
            setup(app)
            app.transactions.saveTransaction(
                trade("buy1", "1", "100").copy(feeAsset = usd, feeQuantity = ExactDecimal.parse("2"), notes = "searchable"),
            )
            app.transactions.saveTransaction(trade("buy2", "3", "200", time = 2000))
            app.transactions.saveTransaction(trade("sell", "0.5", "300", TransactionType.SELL, 3000))
            val filter = ActivityFilter(asset = btc, limit = 1)
            val timeline = transactionTimeline(app, app.snapshot(), filter, "All")
            assertEquals("$175.00", timeline.metrics[0].value)
            assertEquals("$300.00", timeline.metrics[1].value)
            assertEquals(3, timeline.total)
            assertEquals(1, timeline.cards.size)
            // A sale names what it received.
            assertEquals("150 USD", timeline.cards.single().to)
            assertEquals("Local account", timeline.cards.single().account)
            assertEquals("Received 150 USD", timeline.cards.single().consideration)
            assertEquals("$150.00", timeline.cards.single().worthThen)
            assertEquals("—", timeline.cards.single().worthNow)
            val quoteTimeline = transactionTimeline(app, app.snapshot(), filter.copy(asset = usd), "All")
            assertEquals("$150.00", quoteTimeline.cards.single().worthNow)
            assertEquals("$150.00", quoteTimeline.cards.single().worthThen)
            val buys = transactionTimeline(app, app.snapshot(), filter, "Buy")
            assertEquals(2, buys.total)
            val ids =
                app
                    .transactions
                    .entries(filter)
                    .filter {
                        it.activity.id.value
                            .startsWith("buy")
                    }.map { it.activity.id }
                    .toSet()
            val csv = app.csv.export(filter, ids)
            assertTrue(csv.contains("buy1") && csv.contains("buy2") && !csv.contains("sell"))
            val search = transactionTimeline(app, app.snapshot(), filter.copy(search = "searchable"), "All")
            assertEquals(1, search.total)
            assertEquals("2 USD", search.cards.single().fee)
            val feeAsset = AssetId("fixture:fee")
            app.assets.register(
                io.valroot.core.market.AssetDefinition(
                    feeAsset,
                    io.valroot.core.market
                        .AssetIdentity(io.valroot.core.market.AssetKind.CUSTOM, null, "FEE"),
                ),
                io.valroot.core.market
                    .AssetMetadata("FEE", "Fee fixture", 18, 0),
            )
            app.transactions.saveTransaction(
                trade(
                    "third-asset-fee",
                    "0.1",
                    "100",
                ).copy(feeAsset = feeAsset, feeQuantity = ExactDecimal.parse("0.01"), feeUnitPrice = ExactDecimal.parse("20")),
            )
            val feeTimeline = transactionTimeline(app, app.snapshot(), filter.copy(asset = feeAsset), "Fee")
            assertEquals("Local account", feeTimeline.cards.single().from)
            assertEquals("—", feeTimeline.cards.single().to)
            assertEquals("$0.20", feeTimeline.cards.single().worthThen)
        }
    }

    @Test fun formSavesLinkedTradeAfterReviewOnPhoneAndDesktopSizes() {
        for ((width, height, fontScale) in listOf(
            Triple(360, 800, 1f),
            Triple(390, 844, 1f),
            Triple(1440, 900, 1f),
            Triple(390, 844, 1.5f),
        )) {
            BundledSqliteDatabase(":memory:").use { db ->
                ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                    val app = PortfolioApplication(db) { 10000L }
                    setup(app)
                    // A deposit exposes the registered coin in the asset picker without a fake market feed.
                    app.transactions.saveTransaction(
                        TransactionDraft(ActivityId("opening"), TransactionType.DEPOSIT, btc, account, ExactDecimal.parse("1"), 0, usd),
                    )
                    val data = app.snapshot()
                    var saved = 0
                    runDesktopComposeUiTest(width = width, height = height) {
                        setContent {
                            val density = LocalDensity.current
                            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                                ValrootTheme(AppearanceTheme.DARK) {
                                    TransactionEntry(app, host, data, true, btc, null, {}, {}, {}, {}, { saved++ }, {})
                                }
                            }
                        }
                        onNodeWithTag("preview-save-transaction").assertIsNotEnabled()
                        onNodeWithTag("transaction-price").performScrollTo().performTextReplacement("200")
                        onNodeWithText("Amount (Buy)").performScrollTo().performTextInput("1.25")
                        onNodeWithTag("transaction-details").performScrollTo().performClick()
                        onNodeWithText("Notes").performScrollTo().performTextInput("UI buy $width")
                        onNodeWithTag("preview-save-transaction").performClick()
                        onNodeWithTag("transaction-review-title").assertIsDisplayed()
                        val output = File("build/phase3-transaction-previews").apply { mkdirs() }
                        ImageIO.write(
                            onAllNodes(isRoot()).onLast().captureToImage().toAwtImage(),
                            "png",
                            File(output, "${width}x$height-$fontScale-trade-review.png"),
                        )
                        onNodeWithTag("transaction-confirm").performClick()
                        waitUntil(timeoutMillis = 10000) { saved == 1 }
                        onNodeWithTag("transaction-confirm").performClick()
                        waitUntil(timeoutMillis = 10000) { saved == 2 }
                        val entry = app.transactions.entries(ActivityFilter(search = "UI buy $width")).single()
                        assertEquals(listOf("125000000", "-25000"), entry.activity.movements.map { it.amount.atomicUnits.toString() })
                        assertEquals(2, app.accounting.treatments(entry.activity.id).size)
                    }
                }
            }
        }
    }

    /** A buy starts at the market price of its date, a missing price says what to do, and the total rounds to the cent. */
    @Test fun aBuyStartsAtTheMarketPriceAndRoundsItsTotalToTheCent() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { 10000L }
                setup(app)
                app.transactions.saveTransaction(
                    TransactionDraft(ActivityId("opening"), TransactionType.DEPOSIT, btc, account, ExactDecimal.parse("1"), 0, usd),
                )
                app.prices.recordManual(
                    io.valroot.core.market.PriceObservation(
                        "btc-then",
                        io.valroot.core.model
                            .Price(btc, usd, ExactDecimal.parse("40000.004")),
                        null,
                        9000L,
                        9000L,
                        true,
                    ),
                )
                val data = app.snapshot()
                var saved = 0
                runDesktopComposeUiTest(width = 390, height = 844) {
                    setContent { TransactionEntry(app, host, data, true, btc, null, {}, {}, {}, {}, { saved++ }, {}) }
                    waitUntil(timeoutMillis = 10000) {
                        onAllNodesWithText("Price per BTC in USD · market price then").fetchSemanticsNodes().isNotEmpty()
                    }
                    onNodeWithTag("transaction-price").assertTextContains("40000.00")
                    // 0.12345678 × 40000 = 4938.2712, paid as $4,938.27; a comma reads as the decimal point.
                    onNodeWithText("Amount (Buy)").performScrollTo().performTextInput("0,12345678")
                    onNodeWithTag("transaction-price").performScrollTo().performTextReplacement("")
                    onNodeWithText("Enter the price per BTC. If you don't know it, record the coins as a Deposit instead.")
                        .performScrollTo()
                        .assertIsDisplayed()
                    onNodeWithTag("transaction-price").performScrollTo().performTextReplacement("40000")
                    onNodeWithTag("preview-save-transaction").performClick()
                    onNodeWithText("-4938.27 USD · Local account").assertIsDisplayed()
                    onNodeWithTag("transaction-confirm").performClick()
                    waitUntil(timeoutMillis = 10000) { saved == 1 }
                }
                val entry = app.transactions.entries(ActivityFilter(kind = io.valroot.core.ledger.ActivityKind.TRADE)).single()
                assertEquals(listOf("12345678", "-493827"), entry.activity.movements.map { it.amount.atomicUnits.toString() })
            }
        }
    }

    @Test fun productionCoinJourneySavesEditsAndReversesWithRetainedIds() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.settings.updateOnboarding(io.valroot.core.onboarding.OnboardingAction.Skip)
                app.demo.seed()
                runDesktopComposeUiTest(width = 390, height = 844) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10000) { onAllNodesWithTag("model-PORTFOLIO").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("model-PORTFOLIO").performClick()
                    waitUntil(timeoutMillis = 10000) { onAllNodesWithTag("coin-BTC").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("coin-BTC").performScrollTo().performClick()
                    onNodeWithTag("detail-Transactions").performScrollTo().performClick()
                    onNodeWithTag("detail-add-transaction").performScrollTo().performClick()
                    onNodeWithTag("transaction-price").performScrollTo().performTextReplacement("100")
                    onNodeWithText("Amount (Buy)").performScrollTo().performTextInput("0.25")
                    onNodeWithTag("transaction-details").performScrollTo().performClick()
                    onNodeWithText("Notes").performScrollTo().performTextInput("Production journey")
                    onNodeWithTag("preview-save-transaction").performClick()
                    onNodeWithTag("transaction-confirm").performClick()
                    waitUntil(timeoutMillis = 10000) { onAllNodesWithTag("preview-save-transaction").fetchSemanticsNodes().isEmpty() }
                    waitUntil(timeoutMillis = 10000) { app.transactions.entries(ActivityFilter(search = "Production journey")).size == 1 }
                    val id =
                        app
                            .transactions
                            .entries(ActivityFilter(search = "Production journey"))
                            .single()
                            .activity.id
                    waitUntil(
                        timeoutMillis = 10000,
                    ) { onAllNodesWithTag("transaction-card-${id.value}").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("transaction-card-${id.value}").performScrollTo()
                    val output = File("build/phase3-transaction-previews").apply { mkdirs() }
                    ImageIO.write(
                        onAllNodes(isRoot()).onLast().captureToImage().toAwtImage(),
                        "png",
                        File(output, "390x844-1.0-saved-trade-card.png"),
                    )
                    onNodeWithTag("transaction-card-${id.value}").performClick()
                    waitUntil(timeoutMillis = 10000) { onAllNodesWithTag("edit-manual-transaction").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("edit-manual-transaction").performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10000) { onAllNodesWithTag("preview-save-transaction").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("transaction-details").performScrollTo().performClick()
                    onNodeWithText("Notes").performScrollTo().performTextReplacement("Production journey reviewed")
                    onNodeWithTag("preview-save-transaction").performClick()
                    onNodeWithTag("transaction-confirm").performClick()
                    waitUntil(timeoutMillis = 10000) { onAllNodesWithTag("preview-save-transaction").fetchSemanticsNodes().isEmpty() }
                    assertEquals("Production journey reviewed", app.transactions.draft(id)?.notes)
                    onNodeWithTag("transaction-card-${id.value}").performScrollTo().performClick()
                    onNodeWithText("Reverse manual transaction").performScrollTo().performClick()
                    onNodeWithText("Confirm reversal").performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10000) {
                        app.accounting
                            .effectiveActivity(id)
                            ?.activity
                            ?.status ==
                            io.valroot.core.ledger.ActivityStatus.REVERSED
                    }
                    assertEquals(id, app.transactions.draft(id)?.id)
                }
            }
        }
    }

    @Test fun reviewAndDraftSurviveRecreationWithoutPrematureSubmission() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { 10000L }
                setup(app)
                app.transactions.saveTransaction(
                    TransactionDraft(ActivityId("opening"), TransactionType.DEPOSIT, btc, account, ExactDecimal.parse("1"), 0, usd),
                )
                val data = app.snapshot()
                val visible = mutableStateOf(true)
                var registry = SaveableStateRegistry(null) { true }
                runDesktopComposeUiTest(width = 390, height = 844) {
                    setContent {
                        if (visible.value) {
                            CompositionLocalProvider(LocalSaveableStateRegistry provides registry) {
                                ValrootTheme(
                                    AppearanceTheme.DARK,
                                ) { TransactionEntry(app, host, data, true, btc, null, {}, {}, {}, {}, {}, {}) }
                            }
                        }
                    }
                    onNodeWithTag("transaction-price").performScrollTo().performTextReplacement("100")
                    onNodeWithText("Amount (Buy)").performScrollTo().performTextInput("2")
                    onNodeWithTag("preview-save-transaction").performClick()
                    var state = emptyMap<String, List<Any?>>()
                    runOnIdle {
                        state = registry.performSave()
                        visible.value = false
                    }
                    runOnIdle {
                        registry = SaveableStateRegistry(state) { true }
                        visible.value = true
                    }
                    waitUntil(timeoutMillis = 10000) { onAllNodesWithTag("transaction-confirm").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("transaction-review-title").assertIsDisplayed()
                    assertEquals(1, app.snapshot().activityTotal)
                    onNodeWithText("Edit draft").performClick()
                    onNodeWithText("2").performScrollTo().assertIsDisplayed()
                }
            }
        }
    }
}
