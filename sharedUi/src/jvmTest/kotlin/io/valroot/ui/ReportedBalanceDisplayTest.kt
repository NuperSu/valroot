package io.valroot.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.evm.EVM_FAMILY
import io.valroot.core.evm.EvmAssets
import io.valroot.core.evm.EvmDecoder
import io.valroot.core.evm.EvmTransaction
import io.valroot.core.evm.HyperEvm
import io.valroot.core.market.PriceObservation
import io.valroot.core.model.AccountId
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.OwnerId
import io.valroot.core.model.Price
import io.valroot.core.model.TrackingTargetId
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.ownership.TargetIdentity
import io.valroot.core.ownership.TargetRole
import io.valroot.core.ownership.TrackingTarget
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * A HyperEVM address with one recorded deposit of 10 HYPE, a coverage note and an RPC balance of 12 HYPE: its reported
 * and recorded quantities differ.
 */
internal fun stageHyperEvmDifference(
    app: PortfolioApplication,
    now: Long,
) {
    val wallet = "0x" + "7".repeat(40)
    val account = AccountId("hyperevm")
    app.accounts.saveOwner(Owner(OwnerId("owner-evm"), "Me"))
    app.accounts.saveAccountAndTarget(
        Account(account, OwnerId("owner-evm"), "HyperEVM wallet", AccountKind.WALLET),
        TrackingTarget(TrackingTargetId("hyperevm"), account, TargetIdentity(EVM_FAMILY, "address", wallet), TargetRole.LEAF, "HyperEVM"),
    )
    app.evm.setConsent(true)
    app.evm.addChains(wallet, listOf(HyperEvm.CHAIN))
    app.evm.recordCoverage(wallet, HyperEvm.CHAIN, "Contract-made HYPE payments may be missing")
    val deposit =
        EvmTransaction(
            "0x" + "a".repeat(64),
            100,
            0,
            now - 86_400_000L,
            "0x" + "2".repeat(40),
            wallet,
            ExactInteger.parse("10000000000000000000"),
            ExactInteger.ZERO,
            true,
        )
    app.evm.applyChainHistory(
        account,
        wallet,
        HyperEvm.CHAIN,
        EvmDecoder.group(HyperEvm.CHAIN, listOf(deposit), emptyList(), emptyList()),
        null,
    )
    app.evm.recordReportedBalances(account, wallet, HyperEvm.CHAIN, now, ExactInteger.parse("12000000000000000000"), emptyList())
}

@OptIn(ExperimentalTestApi::class)
class ReportedBalanceDisplayTest {
    @Test fun aReportedDifferenceKeepsThePortfolioChangeAndSaysWhatItAdds() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val now = 1_800_000_000_000L
                val app = PortfolioApplication(db) { now }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                app.demo.seed()
                stageHyperEvmDifference(app, now)
                val hype = EvmAssets.native(HyperEvm.CHAIN)
                listOf(now - 86_400_000L, now).forEach { at ->
                    app.prices.recordManual(
                        PriceObservation("hype-$at", Price(hype, AssetId("USD"), ExactDecimal.parse("20")), null, at, at, true),
                    )
                }
                runDesktopComposeUiTest(width = 1440, height = 2400) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-PORTFOLIO").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("model-PORTFOLIO").performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("coin-BTC").fetchSemanticsNodes().isNotEmpty() }
                    waitForIdle()
                    // The period change stays, with what HYPE's reported 12 against its recorded 10 add at $20…
                    val note =
                        onNodeWithTag("portfolio-change-note")
                            .fetchSemanticsNode()
                            .config[androidx.compose.ui.semantics.SemanticsProperties.Text]
                            .joinToString()
                    assertTrue(
                        note.startsWith(
                            "Includes +$40.00 from ",
                        ) &&
                            " balances that recorded activity does not account for." in note &&
                            note.endsWith(" Current reported value is shown separately from recorded history."),
                        note,
                    )
                    assertTrue(
                        onAllNodes(hasAnyAncestor(hasTestTag("portfolio-value-change")) and hasText("+$", substring = true))
                            .fetchSemanticsNodes()
                            .isNotEmpty(),
                    )
                    assertTrue(
                        onAllNodesWithContentDescription("values shown in separate segments", substring = true)
                            .fetchSemanticsNodes()
                            .isNotEmpty(),
                    )
                    // …while BTC's row shows its unrealized gain, not its value change over the period.
                    assertTrue(onAllNodesWithText("$73,500.00").fetchSemanticsNodes().isEmpty())
                }
            }
        }
    }
}
