package io.valroot.ui

import io.valroot.core.market.MarketListing
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MarketHeatmapTest {
    @Test
    fun capsDetermineAreaAndCoverTheEntireCanvas() {
        val coins = heatmapCoins(listOf(listing("big", "70"), listing("smaller", "25"), listing("tiny", "5")), keys, null)
        for (ratio in listOf(0.8, 1.0, 3.0)) {
            val areas = heatmapLayout(coins, ratio)
            areas.zip(listOf(.70, .25, .05)).forEach { (box, share) ->
                assertEquals(share, box.width * box.height, 1e-12)
                assertTrue(box.left >= 0 && box.top >= 0)
                assertTrue(box.left + box.width <= 1 + 1e-12 && box.top + box.height <= 1 + 1e-12)
            }
            assertEquals(1.0, areas.sumOf { it.width * it.height }, 1e-12)
        }
    }

    @Test
    fun filterUsesCanonicalIdentityAndPreservesUnknownChange() {
        val coins =
            heatmapCoins(listOf(listing("big", "70"), listing("tiny", "0"), listing("smaller", "25")), keys, setOf(AssetId("small")))
        assertEquals(listOf(AssetId("small")), coins.map { it.key })
        assertNull(HeatmapWindow.WEEK.change(coins.single().listing))
        assertEquals(3.0, HeatmapWindow.DAY.change(coins.single().listing))
    }

    @Test
    fun chainAliasUsesLinkedCoinIdentityForHoldingsAndFavorites() {
        val chainAsset = AssetId("eip155:1/erc20:token")
        assertEquals(AssetId("big"), heatmapKey(chainAsset, mapOf(chainAsset to "big"), keys))
        assertEquals(chainAsset, heatmapKey(chainAsset, mapOf(chainAsset to "not-in-feed"), keys))
    }

    private fun listing(
        id: String,
        cap: String,
    ) = MarketListing(id, id, id, null, ExactDecimal.parse("1"), ExactDecimal.parse(cap), -1.0, 3.0, null, emptyList())

    private val keys = mapOf("big" to AssetId("big"), "smaller" to AssetId("small"), "tiny" to AssetId("tiny"))
}
