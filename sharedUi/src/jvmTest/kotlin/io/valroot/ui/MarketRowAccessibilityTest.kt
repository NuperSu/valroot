package io.valroot.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import io.valroot.ui.model.ModelCoinIdentity
import io.valroot.ui.model.ModelMain
import io.valroot.ui.model.ModelMainAction
import io.valroot.ui.model.ModelMainState
import io.valroot.ui.model.ModelMarketCoin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class MarketRowAccessibilityTest {
    @Test fun savedQuoteReflowsBelowReadableIdentityAtLargeText() {
        val identity = ModelCoinIdentity("BTC", "Bitcoin", Color(0xFFF7931A), "₿")
        val price = "$65,000.00"
        val status = "Fresh"
        for (width in listOf(320, 390)) {
            val received = mutableListOf<ModelMainAction>()
            runDesktopComposeUiTest(width = width, height = 844) {
                setContent {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.5f)) {
                        ValrootTheme(AppearanceTheme.DARK) {
                            Box(Modifier.padding(horizontal = 16.dp)) {
                                ModelMain(
                                    ModelMainState(
                                        topCoins = listOf(ModelMarketCoin(identity, price, "—", priceStatus = status)),
                                        topCoinsTitle = "Saved prices",
                                        compactTopCoins = true,
                                        showLiveSections = false,
                                        canToggleFavorites = true,
                                    ),
                                    wide = false,
                                ) { received.add(it) }
                            }
                        }
                    }
                }
                for (text in listOf(identity.ticker, identity.name, price, status)) {
                    val layouts = mutableListOf<TextLayoutResult>()
                    onNodeWithText(text, useUnmergedTree = true)
                        .assertIsDisplayed()
                        .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
                    val layout = layouts.single()
                    assertTrue(
                        !layout.hasVisualOverflow,
                        "Clipped text: $text, layout ${layout.size}, paragraph ${layout.multiParagraph.width} × ${layout.multiParagraph.height}",
                    )
                    if (text == identity.ticker) assertEquals(1, layout.lineCount)
                }
                val nameBounds = onNodeWithText(identity.name, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                val priceBounds = onNodeWithText(price, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                assertTrue(priceBounds.top >= nameBounds.bottom, "Price should not compete for the name's width")
                onNodeWithTag("market-top-BTC").performClick()
                onNodeWithTag("favorite-BTC")
                    .assertContentDescriptionEquals("Favorite Bitcoin")
                    .assertWidthIsAtLeast(48.dp)
                    .assertHeightIsAtLeast(48.dp)
                    .performClick()
                runOnIdle {
                    assertEquals(listOf(ModelMainAction.OpenCoin(identity), ModelMainAction.ToggleFavorite(identity)), received)
                }
            }
        }
    }
}
