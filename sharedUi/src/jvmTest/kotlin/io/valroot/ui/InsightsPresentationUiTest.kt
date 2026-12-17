package io.valroot.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import io.valroot.ui.model.ModelFeeRow
import io.valroot.ui.model.ModelGainRow
import io.valroot.ui.model.ModelInsights
import io.valroot.ui.model.ModelInsightsAction
import io.valroot.ui.model.ModelInsightsState
import io.valroot.ui.model.ModelMetric
import io.valroot.ui.model.ModelSlice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class InsightsPresentationUiTest {
    @Test
    fun narrowGainsReflowTheirLabelsAndKeepTheAssetAction() {
        val actions = mutableListOf<ModelInsightsAction>()
        val row = ModelGainRow("btc", "BTC", "1.50000000", "+$1,800.00", "−$4,250.00")

        runDesktopComposeUiTest(width = 390, height = 844) {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 1.5f)) {
                    ValrootTheme(AppearanceTheme.DARK) {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            ModelInsights(ModelInsightsState(gains = listOf(row)), false) { actions += it }
                        }
                    }
                }
            }
            val realized = onNodeWithText("Realized", useUnmergedTree = true)
            val unrealized = onNodeWithText("Unrealized", useUnmergedTree = true)
            unrealized.performScrollTo().assertIsDisplayed()
            assertTrue(realized.getBoundsInRoot().top < unrealized.getBoundsInRoot().top)
            onNodeWithText(row.owned, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
            onNodeWithText(row.realized, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
            onNodeWithText(row.unrealized, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
            onNodeWithText("BTC").performScrollTo().performClick()
            assertEquals<ModelInsightsAction>(ModelInsightsAction.OpenAsset("btc"), actions.single())
        }
    }

    @Test
    fun limitationsStayVisibleAndAdvancedFiguresOpenOnlyOnRequest() {
        val actions = mutableListOf<ModelInsightsAction>()
        val state =
            ModelInsightsState(
                diversity = listOf(ModelSlice("btc", "BTC", 1f, "$200", Color.Red)),
                location = listOf(ModelSlice("wallet", "Wallet", 1f, "$200", Color.Blue)),
                locationNote = "1 holding without a price is not in these account values.",
                accountUse = listOf(ModelMetric("Example account activity", "17 activities")),
                fees = listOf(ModelFeeRow("0.1 BTC", "$100"), ModelFeeRow("0.7 ETH", "$79")),
                feesTotal = "$179",
                trades = "0",
                gainsMethod = "FIFO",
                gainsNote = "Some transactions need a classification; affected figures show —.",
            )

        runDesktopComposeUiTest(width = 1150, height = 950) {
            setContent {
                ValrootTheme(AppearanceTheme.LIGHT) {
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        ModelInsights(state, true) { actions += it }
                    }
                }
            }
            val allocation = onNodeWithTag("insights-diversity").getBoundsInRoot()
            val location = onNodeWithTag("insights-location").getBoundsInRoot()
            assertTrue(allocation.right < location.left)
            onNodeWithTag("insights-location-note").assertIsDisplayed()
            onNodeWithText(checkNotNull(state.gainsNote)).performScrollTo().assertIsDisplayed()
            onNodeWithText("Example account activity").assertDoesNotExist()
            onNodeWithTag("insights-account-activity-toggle").performScrollTo().performClick()
            onNodeWithText("Example account activity").performScrollTo().assertIsDisplayed()
            onNodeWithTag("insights-account-activity-toggle").performClick()
            onNodeWithText("Example account activity").assertDoesNotExist()
            onNodeWithTag("insights-gain-definitions").performScrollTo().performClick()
            onNodeWithText("Cost basis method: FIFO.").performScrollTo().assertIsDisplayed()
            onNodeWithTag("insights-accounting-action").performScrollTo().performClick()
            assertEquals<ModelInsightsAction>(ModelInsightsAction.OpenAccounting, actions.single())
            onNodeWithText("$179").performScrollTo().assertIsDisplayed()
            onNodeWithText("0.1 BTC · $100").assertDoesNotExist()
            onNodeWithTag("insights-fee-breakdown-toggle").performScrollTo().performClick()
            onNodeWithText("0.1 BTC · $100").performScrollTo().assertIsDisplayed()
            onNodeWithTag("insights-trades").assertDoesNotExist()
        }
    }
}
