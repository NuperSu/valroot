package io.valroot.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteractionsProvider
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.exchange.ExchangeBalance
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.hyperliquid.HyperliquidMode
import io.valroot.core.exchange.imports.FuturesFlow
import io.valroot.core.model.ExactDecimal
import kotlin.test.Test
import kotlin.test.assertTrue

/** Futures transfers and Hyperliquid collateral never show amounts while amounts are hidden. */
@OptIn(ExperimentalTestApi::class)
class FuturesAmountPrivacyTest {
    private val flows =
        listOf(
            FuturesFlow(ExchangeKind.HYPERLIQUID, "USDC", ExactDecimal.parse("1234.5"), ExactDecimal.parse("234.5")),
            FuturesFlow(ExchangeKind.BYBIT, "USDT", ExactDecimal.parse("777"), ExactDecimal.parse("0")),
        )
    private val state =
        HyperliquidSpotState(
            HyperliquidMode.UNIFIED,
            listOf(ExchangeBalance("pooled", "USDC", ExactDecimal.parse("4321.25"))),
            emptyList(),
            flows.take(1),
        )

    private fun SemanticsNodeInteractionsProvider.texts(): List<String> =
        onAllNodes(isRoot())
            .fetchSemanticsNodes()
            .flatMap { root -> generateSequence(listOf(root)) { level -> level.flatMap { it.children }.ifEmpty { null } }.flatten() }
            .flatMap { node -> node.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.Text) { emptyList() } }
            .map { it.text }

    @Test fun futuresFlowsAndPooledCollateralAreMaskedWhenAmountsAreHidden() {
        for (hidden in listOf(false, true)) {
            runDesktopComposeUiTest(width = 600, height = 800) {
                setContent {
                    CompositionLocalProvider(LocalAmountsHidden provides hidden) {
                        Column {
                            HyperliquidSpotSummary(ExchangeKind.HYPERLIQUID, state)
                            FuturesSummary(flows)
                        }
                    }
                }
                val shown = texts().joinToString("\n")
                for (amount in listOf("1234.5", "234.5", "1000", "4321.25", "777")) {
                    assertTrue((amount in shown) != hidden, "$amount with hidden=$hidden in:\n$shown")
                }
                if (hidden) assertTrue(onAllNodesWithText(HIDDEN_AMOUNT, substring = true).fetchSemanticsNodes().isNotEmpty())
            }
        }
    }
}
