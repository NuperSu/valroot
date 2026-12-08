package io.valroot.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.application.AccountOverview
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.bitcoin.BITCOIN_MAINNET
import io.valroot.core.evm.EVM_FAMILY
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.model.AccountId
import io.valroot.core.model.NetworkId
import io.valroot.core.model.OwnerId
import io.valroot.core.model.TrackingTargetId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.TargetIdentity
import io.valroot.core.ownership.TargetRole
import io.valroot.core.ownership.TrackingTarget
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class ConnectionActionsTest {
    @Test fun missingAlchemyKeyOpensProviderAccess() {
        BundledSqliteDatabase(":memory:").use { db ->
            TestHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.demo.seed()
                app.evm.setConsent(true)
                val account =
                    app
                        .snapshot()
                        .ownership.accounts
                        .single()
                        .id
                app.accounts.saveTarget(
                    TrackingTarget(
                        TrackingTargetId("evm-source"),
                        account,
                        TargetIdentity(EVM_FAMILY, "address", "0x0000000000000000000000000000000000000001"),
                        TargetRole.LEAF,
                        "Ethereum",
                    ),
                )
                runDesktopComposeUiTest(width = 800, height = 1000) {
                    setContent { ValrootApp(app, host) }
                    openConnections()
                    val recovery = "connection-recover-${account.value}"
                    waitUntil(timeoutMillis = 10_000) { onAllNodes(hasTestTag(recovery)).fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag(recovery).performClick()
                    onNodeWithTag("settings-alchemy-key").assertIsDisplayed()
                }
            }
        }
    }

    @Test fun missingExchangeKeyOffersRecoveryAndHidesRefresh() {
        BundledSqliteDatabase(":memory:").use { db ->
            TestHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.demo.seed()
                val account =
                    app
                        .snapshot()
                        .ownership.accounts
                        .single()
                        .id
                app.accounts.saveTarget(
                    TrackingTarget(
                        TrackingTargetId("missing-key-source"),
                        account,
                        TargetIdentity(ExchangeKind.BYBIT.network, "uid", "12345"),
                        TargetRole.LEAF,
                        "Bybit",
                    ),
                )
                var requested = 0
                val trackingHost =
                    object : PlatformActions by host {
                        override fun refreshAccount(
                            account: AccountId,
                            onResult: (String) -> Unit,
                        ) {
                            requested++
                            onResult("Checked")
                        }
                    }
                runDesktopComposeUiTest(width = 360, height = 800) {
                    setContent {
                        ValrootTheme(AppearanceTheme.DARK) {
                            AccountsWorkspace(app, trackingHost, app.snapshot(), null, 0, SyncStatus(), {}, {}, {}, {}, {}, compact = true)
                        }
                    }
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodes(hasTestTag("connection-recover-${account.value}")).fetchSemanticsNodes().isNotEmpty()
                    }
                    onNodeWithText("Needs its Bybit API key again.").assertIsDisplayed()
                    onNodeWithTag("connection-sync-${account.value}").assertDoesNotExist()
                    onNodeWithTag("connection-recover-${account.value}").performClick()
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodesWithText("Enter API key").fetchSemanticsNodes().isNotEmpty()
                    }
                    assertEquals(0, requested)
                }
            }
        }
    }

    @Test fun providersFollowConnectionSources() {
        val account = Account(AccountId("account"), OwnerId("owner"), "Connection", AccountKind.WALLET)

        fun overview(network: NetworkId? = null) =
            AccountOverview(
                account,
                listOfNotNull(network).map { source ->
                    TrackingTarget(
                        TrackingTargetId("source"),
                        account.id,
                        TargetIdentity(source, "address", "public"),
                        TargetRole.LEAF,
                        "Source",
                    )
                },
                0,
                emptyList(),
                emptyList(),
                null,
                false,
            )
        assertEquals(emptyList(), accountProviderLabels(overview(), "https://bitcoin.example"))
        assertEquals(listOf("Alchemy"), accountProviderLabels(overview(EVM_FAMILY), "https://bitcoin.example"))
        assertEquals(listOf("Binance"), accountProviderLabels(overview(ExchangeKind.BINANCE.network), "https://bitcoin.example"))
        assertEquals(listOf("https://bitcoin.example"), accountProviderLabels(overview(BITCOIN_MAINNET), "https://bitcoin.example"))
    }

    @Test fun syncConnectionPassesItsAccountToHost() {
        BundledSqliteDatabase(":memory:").use { db ->
            TestHost().use { delegate ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.demo.seed()
                val account =
                    app
                        .snapshot()
                        .ownership.accounts
                        .single()
                        .id
                app.accounts.saveTarget(
                    TrackingTarget(
                        TrackingTargetId("source"),
                        account,
                        TargetIdentity(BITCOIN_MAINNET, "address", "1BoatSLRHtKNngkdXEeobR76b53LETtpyT"),
                        TargetRole.LEAF,
                        "Bitcoin",
                    ),
                )
                var requested: AccountId? = null
                var finish: ((String) -> Unit)? = null
                val host =
                    object : PlatformActions by delegate {
                        override fun refreshAccount(
                            account: AccountId,
                            onResult: (String) -> Unit,
                        ) {
                            requested = account
                            finish = onResult
                        }
                    }
                runDesktopComposeUiTest(width = 600, height = 800) {
                    setContent {
                        ValrootTheme(AppearanceTheme.DARK) {
                            AccountsWorkspace(app, host, app.snapshot(), null, 0, SyncStatus(), {}, {}, {}, {}, {}, compact = true)
                        }
                    }
                    waitUntil(timeoutMillis = 10_000) {
                        onAllNodes(
                            androidx.compose.ui.test
                                .hasTestTag("connection-sync-${account.value}"),
                        ).fetchSemanticsNodes().isNotEmpty()
                    }
                    onNodeWithTag("connection-sync-${account.value}").performClick()
                    assertEquals(account, requested)
                    assertEquals(0, delegate.refreshRequests)
                    // The row shows that it is syncing, then the result and its sync button again.
                    onNodeWithTag("connection-syncing-${account.value}").assertExists()
                    runOnUiThread { finish!!("Checked for new activity; none found.") }
                    waitForIdle()
                    onNodeWithTag(
                        "connection-result-${account.value}",
                        useUnmergedTree = true,
                    ).assertTextEquals("Checked for new activity; none found.")
                    onNodeWithTag("connection-sync-${account.value}").assertExists()
                }
            }
        }
    }
}
