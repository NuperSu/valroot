package io.valroot.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import io.valroot.ui.model.COIN_RANGES
import io.valroot.ui.model.ModelCoinDetail
import io.valroot.ui.model.ModelCoinDetailActions
import io.valroot.ui.model.ModelCoinDetailState
import io.valroot.ui.model.ModelCoinTab
import io.valroot.ui.model.ModelPage
import io.valroot.ui.model.ModelShell
import io.valroot.ui.model.ModelShellState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** At 320 dp the header title uses the room its controls leave, and every coin chart range can be chosen. */
@OptIn(ExperimentalTestApi::class)
class NarrowModelLayoutTest {
    @Test fun aLongTitleUsesTheRoomBetweenTheHeaderControls() =
        runDesktopComposeUiTest(width = 320, height = 640) {
            setContent {
                ModelShell(ModelShellState(ModelPage.PORTFOLIO, "Long portfolio name", showBack = true), {}, {}, {}, {}) { _, _ -> }
            }
            val title = onNodeWithText("Long portfolio name", substring = true).getBoundsInRoot()
            val back = onNodeWithTag("model-back").getBoundsInRoot()
            val refresh = onNodeWithTag("model-refresh").getBoundsInRoot()
            assertTrue(title.right - title.left > 150.dp, "title width ${title.right - title.left}")
            assertTrue(title.left >= back.right && title.right <= refresh.left)
        }

    @Test fun everyRangeCanBeChosenOnANarrowScreen() =
        runDesktopComposeUiTest(width = 320, height = 900) {
            val chosen = mutableListOf<String>()
            setContent {
                Column(Modifier.size(320.dp, 900.dp)) {
                    ModelCoinDetail(state(), ModelCoinDetailActions({}, {}, { chosen += it }, {}))
                }
            }
            for (range in COIN_RANGES) {
                onNodeWithText(range).performScrollTo().assertIsDisplayed().performClick()
            }
            assertEquals(COIN_RANGES, chosen)
        }

    private fun state() =
        ModelCoinDetailState(
            ticker = "BTC",
            mark = "B",
            logoColor = Color.Gray,
            portfolio = "All portfolios",
            metrics = emptyList(),
            breakdownExpanded = false,
            tab = ModelCoinTab.GENERAL,
            price = "$1",
            change = "Price change · 1D · —",
            priceSource = "Manual quote",
            selectedRange = "1D",
            chartPoints = emptyList(),
            chartTopLabel = "—",
            chartBottomLabel = "—",
            transactionMetrics = emptyList(),
            transactions = emptyList(),
            alerts = emptyList(),
            orderSource = "",
            orderRows = emptyList(),
        )
}
