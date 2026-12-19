package io.valroot.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.ledger.Movement
import io.valroot.core.ledger.MovementRole
import io.valroot.core.market.AssetDefinition
import io.valroot.core.market.AssetIdentity
import io.valroot.core.market.AssetKind
import io.valroot.core.market.AssetMetadata
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.EventId
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.OwnerId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.ui.model.ModelPortfolioHoldings
import kotlin.test.Test
import kotlin.test.assertTrue

/** Noise stays out of the way: unlisted exchange tokens and scam tokens are hidden, sold-out coins fold. */
@OptIn(ExperimentalTestApi::class)
class NoiseCollapseTest {
    private fun holding(
        app: PortfolioApplication,
        asset: AssetId,
        definition: AssetDefinition,
        metadata: AssetMetadata,
    ) {
        app.assets.register(definition, metadata)
        app.transactions.saveManualActivity(
            Activity(
                ActivityId("in-${asset.value}"),
                1_700_000_000_000L,
                "in-${asset.value}",
                ActivityKind.DEPOSIT,
                ActivityStatus.CONFIRMED,
                listOf(
                    Movement(
                        EventId("in-${asset.value}"),
                        AccountId("main"),
                        AtomicAmount(asset, ExactInteger.parse("5000")),
                        MovementRole.TRANSFER,
                    ),
                ),
                emptySet(),
                null,
                true,
            ),
        )
    }

    @Test fun unlistedExchangeTokensAndScamTokensStayHiddenAndScamsFoldIntoOneGroup() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.accounts.saveOwner(Owner(OwnerId("owner"), "Personal"))
                app.accounts.saveAccount(Account(AccountId("main"), OwnerId("owner"), "Main", AccountKind.ACCOUNT))
                val unlisted = AssetId("unlisted:hyperliquid:PUMPDROP")
                holding(
                    app,
                    unlisted,
                    AssetDefinition(unlisted, AssetIdentity(AssetKind.CUSTOM, null, unlisted.value)),
                    AssetMetadata("PUMPDROP", "PUMPDROP", 2, 0),
                )
                val contract = "0x00000000000000000000000000000000000000aa"
                val scam =
                    io.valroot.core.evm.EvmAssets
                        .token(1, contract)
                holding(
                    app,
                    scam,
                    AssetDefinition(
                        scam,
                        AssetIdentity(
                            AssetKind.TOKEN,
                            io.valroot.core.evm
                                .evmNetwork(1),
                            contract,
                        ),
                    ),
                    AssetMetadata("Visit usdc-gift.io", "Claim usdc-gift.io", 2, 0),
                )
                // A Solana token no CoinGecko coin is linked to, such as an airdrop, starts hidden too.
                val airdrop = AssetId("solana:mainnet/token:PumpDrop1111111111111111111111111111111111")
                holding(
                    app,
                    airdrop,
                    AssetDefinition(
                        airdrop,
                        AssetIdentity(
                            AssetKind.TOKEN,
                            io.valroot.core.model
                                .NetworkId("solana:mainnet"),
                            "PumpDrop",
                        ),
                    ),
                    AssetMetadata("PUMPDROP", "PUMPDROP", 2, 0),
                )
                val data = app.snapshot()
                assertTrue(data.hiddenAssets.map { it.asset }.containsAll(listOf(unlisted, scam, airdrop)))
                assertTrue(data.valuations.none { it.asset == airdrop })
                assertTrue(data.valuations.none { it.asset == unlisted || it.asset == scam })
                runDesktopComposeUiTest(width = 600, height = 1000) {
                    setContent { HiddenAssetsDialog(app, host, data, {}, close = {}) }
                    onNodeWithText("1 likely scam token").assertIsDisplayed()
                    assertTrue(onAllNodesWithText("Likely scam token").fetchSemanticsNodes().isEmpty())
                    onNodeWithTag("hidden-scams").performClick()
                    onNodeWithText("Likely scam token").assertIsDisplayed()
                    assertTrue(onAllNodesWithText("PUMPDROP").fetchSemanticsNodes().size == 2)
                }
            }
        }
    }

    @Test fun soldOutCoinsFoldBehindAToggle() {
        val rows =
            listOf(
                io.valroot.ui.model
                    .ModelGainRow("btc", "BTC", "0.1", "—", "+$5.00"),
                io.valroot.ui.model
                    .ModelGainRow("op", "SOLDCOIN", "0", "-$9.00", "$0.00", closed = true),
            )
        runDesktopComposeUiTest(width = 400, height = 1600) {
            setContent {
                androidx.compose.foundation.layout.Column {
                    io.valroot.ui.model
                        .ModelInsights(
                            io.valroot.ui.model
                                .ModelInsightsState(gains = rows),
                            false,
                        ) {}
                }
            }
            onNodeWithText("BTC").assertIsDisplayed()
            assertTrue(onAllNodesWithText("SOLDCOIN").fetchSemanticsNodes().isEmpty())
            onNodeWithTag("gains-closed-toggle").performClick()
            onNodeWithText("SOLDCOIN").assertExists()
        }
    }

    /** Small holdings fold behind their own toggle, and rows sharing a symbol say where each is held. */
    @Test fun smallHoldingsFoldAndRepeatedSymbolsNameTheirPlace() {
        val rows =
            listOf(
                io.valroot.ui.model
                    .ModelGainRow("btc", "BTC", "0.1", "+$1.00", "+$5.00"),
                io.valroot.ui.model
                    .ModelGainRow("usdc-base", "USDC", "10", "$0.00", "$0.00", place = "Base"),
                io.valroot.ui.model
                    .ModelGainRow("usdc-op", "USDC", "0.0001", "$0.00", "$0.00", place = "OP Mainnet", small = true),
            )
        runDesktopComposeUiTest(width = 400, height = 1600) {
            setContent {
                androidx.compose.foundation.layout.Column {
                    io.valroot.ui.model
                        .ModelInsights(
                            io.valroot.ui.model
                                .ModelInsightsState(gains = rows),
                            false,
                        ) {}
                }
            }
            onNodeWithText("Base").assertIsDisplayed()
            assertTrue(onAllNodesWithText("OP Mainnet").fetchSemanticsNodes().isEmpty())
            onNodeWithTag("gains-small-toggle").performClick()
            onNodeWithText("OP Mainnet").assertExists()
        }
    }

    /** With small holdings hidden, holdings without a price fold behind a toggle under the list. */
    @Test fun unpricedHoldingsFoldBehindAToggle() {
        var toggled = 0
        runDesktopComposeUiTest(width = 400, height = 1200) {
            setContent {
                androidx.compose.foundation.layout.Column {
                    ModelPortfolioHoldings(
                        io.valroot.ui.model
                            .ModelPortfolioHoldingsState(emptyList(), "Name"),
                        {},
                        {},
                        {},
                        unpricedCount = 1,
                        onUnpriced = { toggled++ },
                    )
                }
            }
            onNodeWithText("No holdings yet").assertDoesNotExist()
            onNodeWithText("Show 1 holding without a current price").performClick()
            assertTrue(toggled == 1)
        }
    }
}
