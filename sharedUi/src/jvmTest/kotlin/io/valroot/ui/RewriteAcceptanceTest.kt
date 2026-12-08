package io.valroot.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.model.AssetId
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.storage.BundledSqliteDatabase
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.util.concurrent.Executors
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class RewriteAcceptanceTest {
    @Test
    fun revisedPagesRemainReachableAcrossViewports() {
        for ((width, height, fontScale) in listOf(
            Triple(360, 800, 1f),
            Triple(390, 844, 1f),
            Triple(1440, 900, 1f),
            Triple(390, 844, 1.5f),
        )) {
            BundledSqliteDatabase(":memory:").use { db ->
                Host().use { host ->
                    val app = PortfolioApplication(db) { System.currentTimeMillis() }
                    app.settings.updateOnboarding(OnboardingAction.Skip)
                    app.demo.seed()
                    runDesktopComposeUiTest(width = width, height = height) {
                        setContent {
                            val density = LocalDensity.current
                            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) { ValrootApp(app, host) }
                        }

                        fun capture(page: String) {
                            val folder = File("build/phase1-production-previews").apply { mkdirs() }
                            ImageIO.write(
                                onAllNodes(isRoot()).onLast().captureToImage().toAwtImage(),
                                "png",
                                File(folder, "${width}x$height-$fontScale-$page.png"),
                            )
                        }
                        waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-MAIN").fetchSemanticsNodes().isNotEmpty() }
                        capture("main")
                        for (heading in listOf("Saved prices", "Favorites", "Load market data")) {
                            onNodeWithTag("model-content").performScrollToNode(hasText(heading))
                            capture("main-${heading.lowercase().replace(' ', '-')}")
                        }
                        onNodeWithTag("model-PORTFOLIO").performClick()
                        waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("coin-BTC").fetchSemanticsNodes().isNotEmpty() }
                        capture("portfolio")
                        onNodeWithTag("coin-BTC").performScrollTo().performClick()
                        waitUntil(
                            timeoutMillis = 10_000,
                        ) { onAllNodesWithTag("coin-price-history-ready").fetchSemanticsNodes().isNotEmpty() }
                        capture("coin-general")
                        for (tab in listOf("Transactions", "Alerts", "Order book")) {
                            onNodeWithTag("detail-$tab").performScrollTo().performClick()
                            capture("coin-${tab.lowercase().replace(' ', '-')}")
                        }
                        onNodeWithTag("model-back").performClick()
                        onNodeWithTag("add-transaction").performClick()
                        capture("add-method")
                        onNodeWithTag("choose-manual").performScrollTo().performClick()
                        capture("manual-buy")
                        onNodeWithText("Sell").performScrollTo().performClick()
                        capture("manual-sell")
                        onNodeWithContentDescription("Close").performClick()
                        onNodeWithTag("model-INSIGHTS").performClick()
                        capture("insights")
                        onNodeWithTag("model-content").performScrollToNode(hasText("Portfolio Performance"))
                        capture("insights-performance")
                        openConnections()
                        capture("accounts")
                        onNodeWithTag("model-back").performClick()
                        waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("settings-connections").fetchSemanticsNodes().isNotEmpty() }
                        capture("settings")
                    }
                }
            }
        }
    }

    @Test
    fun portfolioManualEntryValidatesAndPersistsExactQuantity() {
        BundledSqliteDatabase(":memory:").use { db ->
            Host().use { host ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.demo.seed()
                val before = app.snapshot().activityTotal
                runDesktopComposeUiTest(width = 390, height = 844) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-MAIN").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("model-PORTFOLIO").performClick()
                    onNodeWithTag("portfolio-history").performScrollTo().performClick()
                    onNodeWithTag("history-add").performClick()
                    onNodeWithTag("choose-manual").performScrollTo().performClick()
                    onNode(hasText("Deposit") and hasAnyAncestor(isDialog())).performScrollTo().performClick()
                    onNodeWithText("Amount (Deposit)").performScrollTo().performTextInput("0.000000001")
                    onNodeWithTag("preview-save-transaction").assertIsNotEnabled()
                    assertEquals(before, app.snapshot().activityTotal)
                    onNodeWithText("Amount (Deposit)").performTextReplacement("0.00000001")
                    onNodeWithTag("transaction-details").performScrollTo().performClick()
                    onNodeWithText("Notes").performScrollTo().performTextInput("Acceptance one satoshi")
                    onNodeWithTag("preview-save-transaction").performClick()
                    onNodeWithTag("transaction-confirm").performClick()
                    waitUntil(timeoutMillis = 10_000) { app.snapshot().activityTotal == before + 1 }
                    assertEquals(
                        1,
                        app
                            .snapshot(
                                io.valroot.core.application
                                    .ActivityFilter(search = "Acceptance one satoshi"),
                            ).activityTotal,
                    )
                }
            }
        }
    }

    @Test
    fun savedMarketCoinWithoutHoldingOpensDetailWithoutInventingOwnership() {
        BundledSqliteDatabase(":memory:").use { db ->
            Host().use { host ->
                val now = System.currentTimeMillis()
                val app = PortfolioApplication(db) { now }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.snapshot()
                app.prices.recordManual(
                    io.valroot.core.market.PriceObservation(
                        "market-only-btc",
                        io.valroot.core.model.Price(
                            AssetId("bitcoin:btc"),
                            AssetId("USD"),
                            io.valroot.core.model.ExactDecimal
                                .parse("64000"),
                        ),
                        null,
                        now,
                        now,
                        true,
                    ),
                )
                app.market.setFavorites(setOf(AssetId("bitcoin:btc")))
                assertTrue(app.snapshot().valuations.isEmpty())
                runDesktopComposeUiTest(width = 390, height = 844) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-MAIN").fetchSemanticsNodes().isNotEmpty() }
                    waitUntil(
                        timeoutMillis = 10_000,
                    ) { onAllNodesWithTag("market-favorites-bitcoin:btc").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("market-favorites-bitcoin:btc").performClick()
                    onNodeWithText("Market data only · no tracked holding").assertIsDisplayed()
                    onNodeWithText("Owned").assertDoesNotExist()
                    onNodeWithText("Total gains").assertDoesNotExist()
                    onNodeWithText("Market quote · saved override", substring = true).performScrollTo().assertIsDisplayed()
                    onNodeWithTag("detail-Transactions").performScrollTo().performClick()
                    onNodeWithTag("detail-Transactions").assertIsDisplayed()
                    assertTrue(
                        app
                            .snapshot()
                            .ownership.accounts
                            .isEmpty(),
                    )
                    assertEquals(0, app.snapshot().activityTotal)
                }
            }
        }
    }

    @Test
    fun firstManualEntryCreatesLocalAccountAndRecordsOneSatoshi() {
        BundledSqliteDatabase(":memory:").use { db ->
            Host().use { host ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                assertTrue(
                    app
                        .snapshot()
                        .ownership.accounts
                        .isEmpty(),
                )
                runDesktopComposeUiTest(width = 390, height = 844) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-MAIN").fetchSemanticsNodes().isNotEmpty() }
                    openSettings()
                    openSettingsRow("settings-data")
                    openSettingsRow("settings-history")
                    onNodeWithTag("activity-kind-filter").performScrollTo().performClick()
                    onNodeWithTag("kind-DEPOSIT").performClick()
                    onNodeWithTag("history-add").performClick()
                    onNodeWithTag("choose-manual").performScrollTo().performClick()
                    onNodeWithText("Deposit").performScrollTo().performClick()
                    onNodeWithText("New local account name").performScrollTo().performTextInput("Manual account")
                    onNodeWithText("Create local account").performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10_000) {
                        app
                            .snapshot()
                            .ownership.accounts.size == 1 &&
                            onAllNodesWithText("Amount (Deposit)").fetchSemanticsNodes().isNotEmpty()
                    }
                    val account =
                        app
                            .snapshot()
                            .ownership.accounts
                            .single()
                    assertEquals("Manual account", account.label)
                    assertTrue(
                        app
                            .snapshot()
                            .ownership.targets
                            .isEmpty(),
                    )
                    onNodeWithText("Amount (Deposit)").performScrollTo().performTextInput("0.00000001")
                    onNodeWithTag("transaction-details").performScrollTo().performClick()
                    onNodeWithText("Notes").performScrollTo().performTextInput("First satoshi")
                    onNodeWithTag("preview-save-transaction").performClick()
                    onNodeWithTag("transaction-confirm").performClick()
                    waitUntil(timeoutMillis = 10_000) { app.snapshot().activityTotal == 1 }
                    onNodeWithText("Type: Deposit").assertIsDisplayed()
                    val activity =
                        app
                            .snapshot()
                            .activities
                            .single()
                            .activity
                    assertEquals(io.valroot.core.ledger.ActivityKind.DEPOSIT, activity.kind)
                    assertTrue(activity.manual)
                    val movement = activity.movements.single()
                    assertEquals(account.id, movement.accountId)
                    assertEquals(AssetId("bitcoin:btc"), movement.amount.assetId)
                    assertEquals(
                        io.valroot.core.model.ExactInteger
                            .parse("1"),
                        movement.amount.atomicUnits,
                    )
                }
            }
        }
    }

    @Test
    fun aPortfolioSavedInEurosRefreshesInUsDollarsWithoutAskingForMoreConsent() {
        BundledSqliteDatabase(":memory:").use { db ->
            Host().use { host ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.demo.seed()
                app.accounts.savePortfolio(
                    io.valroot.core.ownership.Portfolio(
                        io.valroot.core.model
                            .PortfolioId("euro-acceptance"),
                        "Euro portfolio",
                        "EUR",
                    ),
                )
                app.prices.setAutomaticConsent(true)
                app.prices.setAutomaticPortfolioConsent(false)
                runDesktopComposeUiTest(width = 390, height = 844) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-PORTFOLIO").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("model-PORTFOLIO").performClick()
                    onNodeWithTag("model-refresh").performClick()
                    waitUntil(timeoutMillis = 10_000) { host.refreshCalls == 1 }
                    onNodeWithTag("automatic-portfolio-price-consent").assertDoesNotExist()
                    assertEquals(listOf(AssetId("USD")), app.prices.automaticCurrencies())
                }
            }
        }
    }

    @Test
    fun refreshRequiresConsentAndPreventsDuplicatesWhileKeepingSavedData() {
        BundledSqliteDatabase(":memory:").use { db ->
            Host().use { host ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.demo.seed()
                val before = app.snapshot().valuations
                runDesktopComposeUiTest(width = 390, height = 844) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-PORTFOLIO").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("model-PORTFOLIO").performClick()
                    onNodeWithTag("model-refresh").performClick()
                    onNodeWithTag("automatic-price-consent").assertExists()
                    assertEquals(0, host.refreshCalls)
                    onNodeWithTag("automatic-price-consent").performScrollTo().performClick()
                    waitUntil(timeoutMillis = 10_000) { app.prices.automaticConsent() }
                    onNodeWithText("Close").performScrollTo().performClick()
                    onNodeWithTag("model-refresh").performClick()
                    waitUntil(timeoutMillis = 10_000) { host.refreshCalls == 1 }
                    onNodeWithTag("model-refresh").assertIsNotEnabled()
                    runOnIdle { host.priceRefreshStatus.value = PriceRefreshPhase.RUNNING }
                    onNodeWithTag("model-refresh").assertIsNotEnabled()
                    assertEquals(1, host.refreshCalls)
                    runOnIdle { host.priceRefreshStatus.value = PriceRefreshPhase.IDLE }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-refresh").fetchSemanticsNodes().isNotEmpty() }
                    assertEquals(before, app.snapshot().valuations)
                }
            }
        }
    }

    private class Host :
        PlatformActions,
        AutoCloseable {
        override val dispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher()
        override val dataRevision = MutableStateFlow(0L)
        override val syncStatus = MutableStateFlow(SyncStatus())
        override val priceRefreshStatus = MutableStateFlow(PriceRefreshPhase.IDLE)
        override val hasLock = false

        // Like Android: background refresh can be limited to unmetered networks.
        override val wifiOnlyRefreshSupported = true

        var preferences = RefreshPreferences()
        var refreshCalls = 0

        override fun refreshPreferences() = preferences

        override fun updateRefreshPreferences(preferences: RefreshPreferences) {
            this.preferences = preferences
        }

        @Volatile var priceRequests = 0

        @Volatile var recoveryRequests = 0

        @Volatile var refreshRequests = 0

        @Volatile var exportedName: String? = null

        @Volatile var exported: ByteArray? = null

        override fun saveFile(
            name: String,
            bytes: ByteArray,
            onResult: (String) -> Unit,
        ) {
            exportedName = name
            exported = bytes
            onResult("Exported")
        }

        override fun saveBackup(
            password: String,
            onResult: (String) -> Unit,
        ) = onResult("Not used")

        override fun restoreBackup(
            selection: BackupSelection,
            password: String,
            onResult: (String) -> Unit,
        ) = onResult("Not used")

        override fun verifyAccountingOrder(onResult: (String) -> Unit) = onResult("Not used")

        override fun discoverWallet(
            walletId: io.valroot.core.model.TrackingTargetId,
            onResult: (String) -> Unit,
        ) = onResult("Not used")

        override fun fetchHistoricalPrice(
            asset: io.valroot.core.model.AssetId,
            quote: io.valroot.core.model.AssetId,
            dayUtcMillis: Long,
            apiKey: String,
            onResult: (String) -> Unit,
        ) {
            priceRequests++
            onResult("Daily historical price saved from CoinGecko.")
        }

        override fun fetchPriceHistory(
            asset: AssetId,
            quote: AssetId,
            days: Int,
            apiKey: String,
            onResult: (String) -> Unit,
        ) {
            priceRequests++
            onResult("Saved Bitcoin price history.")
        }

        override fun refreshAutomaticPrices(onResult: (String) -> Unit) {
            refreshCalls++
            priceRefreshStatus.value = PriceRefreshPhase.QUEUED
            onResult("Price refresh queued.")
        }

        override fun refresh(onResult: (String) -> Unit) {
            refreshRequests++
            onResult("Not used")
        }

        override fun recoverBitcoinHistory(onResult: (String) -> Unit) {
            recoveryRequests++
            onResult("Recovery started")
        }

        override fun setBackgroundRefresh(enabled: Boolean) = Unit

        override fun backgroundRefreshEnabled() = false

        override fun lock() = Unit

        override fun unlock(
            password: String,
            onResult: (UnlockResult) -> Unit,
        ) = onResult(UnlockResult(false))

        override fun setLockPassword(
            password: String,
            onResult: (String) -> Unit,
        ) = onResult("Not used")

        override fun removeLockPassword(onResult: (String) -> Unit) = onResult("Not used")

        override fun close() = dispatcher.close()
    }
}
