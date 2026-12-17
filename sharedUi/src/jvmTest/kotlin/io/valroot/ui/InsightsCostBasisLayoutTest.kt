package io.valroot.ui

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import io.valroot.ui.model.ModelCostBasisSummary
import io.valroot.ui.model.ModelStat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class InsightsCostBasisLayoutTest {
    @Test
    fun adjacentCardsMatchHeightWithoutStretchingStackedCards() {
        val stats =
            listOf(
                ModelStat("Total gains", "+$6,050.00"),
                ModelStat("Unrealized", "+$4,250.00", "+4.56%"),
                ModelStat("Realized", "+$1,800.00"),
                ModelStat("Cost basis", "$93,250.00"),
            )
        for ((width, scale, columns) in listOf(Triple(1024, 1f, 4), Triple(768, 1.5f, 2), Triple(390, 1.5f, 1))) {
            runDesktopComposeUiTest(width = width, height = 900) {
                setContent {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                        ModelCostBasisSummary(stats, wide = width >= 850)
                    }
                }
                val bounds =
                    stats.indices.map { index ->
                        onNodeWithTag("cost-basis-stat-$index").assertIsDisplayed().getBoundsInRoot()
                    }
                for (row in bounds.chunked(columns)) {
                    for (card in row.drop(1)) {
                        assertEquals(row.first().top, card.top, "$width @ $scale: cards are not on the same row")
                        assertEquals(row.first().bottom, card.bottom, "$width @ $scale: row bottoms don't align")
                    }
                }
                if (columns < 4) {
                    assertTrue(bounds[columns].top > bounds[0].bottom, "$width @ $scale: cards did not reflow")
                    assertTrue(
                        bounds[1].bottom - bounds[1].top > bounds.last().bottom - bounds.last().top,
                        "$width @ $scale: a different row was stretched despite having no detail",
                    )
                }
                for (stat in stats) {
                    onNodeWithText(stat.label).assertIsDisplayed()
                    onNodeWithText(stat.value).assertIsDisplayed()
                    stat.detail?.let { onNodeWithText(it).assertIsDisplayed() }
                }
            }
        }
    }
}
