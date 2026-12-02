package io.valroot.ui

import io.valroot.core.application.AssetValuation
import io.valroot.core.market.AssetMetadata
import io.valroot.core.market.PriceStatus
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Assets of one CoinGecko coin are one entry in Diversity, Gains and allocation; other assets stay apart. */
class CoinGroupsTest {
    private val hyperCore = AssetId("coin:hyperliquid")
    private val hyperEvm = AssetId("eip155:999/native")
    private val usdt = AssetId("eip155:1/erc20:0xdac17f958d2ee523a2206206994597c13d831ec7")
    private val lookalike = AssetId("eip155:1/erc20:0x00000000000000000000000000000000000000bb")
    private val links = mapOf(hyperCore to "hyperliquid", hyperEvm to "hyperliquid", usdt to "tether")

    private fun held(
        asset: AssetId,
        symbol: String,
        decimals: Int?,
        units: String,
        value: String?,
    ) = AssetValuation(
        asset,
        AtomicAmount(asset, ExactInteger.parse(units)),
        decimals?.let { AssetMetadata(symbol, symbol, it, 0) },
        if (value == null) PriceStatus.MISSING else PriceStatus.FRESH,
        value?.let(ExactDecimal::parse),
        null,
    )

    @Test fun oneCoinOnTwoVenuesIsOneEntryWithSummedQuantityAndValue() {
        // 2.767 HYPE on HyperCore (30 decimals) and 2.499 on HyperEVM (18 decimals) at $40.
        val core = held(hyperCore, "HYPE", 30, "2767" + "0".repeat(27), "110.68")
        val evm = held(hyperEvm, "HYPE", 18, "2499" + "0".repeat(15), "99.96")
        val group = coinGroups(listOf(core, evm), links).single()
        assertEquals(setOf(hyperCore, hyperEvm), group.assets)
        assertEquals(0, ExactDecimal.parse("5.266").compareTo(group.quantity!!))
        assertEquals(0, ExactDecimal.parse("210.64").compareTo(group.value!!))
        assertEquals(hyperCore.value, group.id)
        assertEquals("HYPE", group.symbol)
    }

    @Test fun aTokenLinkedToNoCoinIsItsOwnEntryEvenWithTheSameSymbol() {
        val real = held(usdt, "USDT", 6, "5000000", "5")
        val fake = held(lookalike, "USDT", 6, "9000000", null)
        val groups = coinGroups(listOf(real, fake), links)
        assertEquals(listOf(setOf(usdt), setOf(lookalike)), groups.map { it.assets })
    }

    @Test fun anUnknownPrecisionLeavesTheQuantityUnknownButKeepsTheValue() {
        val core = held(hyperCore, "HYPE", 30, "1" + "0".repeat(30), "40")
        val evm = held(hyperEvm, "HYPE", null, "1", "40")
        val group = coinGroups(listOf(core, evm), links).single()
        assertNull(group.quantity)
        assertEquals(0, ExactDecimal.parse("80").compareTo(group.value!!))
    }

    @Test fun allocationCountsOnlyPricedPositiveHoldingsAndAddsUpToOne() {
        val allocation =
            coinAllocation(
                listOf(
                    held(hyperCore, "HYPE", 30, "1" + "0".repeat(30), "30"),
                    held(hyperEvm, "HYPE", 18, "1" + "0".repeat(18), "30"),
                    held(usdt, "USDT", 6, "40000000", "40"),
                    // Unpriced, empty and negative holdings carry no share.
                    held(lookalike, "USDT", 6, "9000000", null),
                    held(AssetId("eip155:1/native"), "ETH", 18, "0", "0"),
                    held(AssetId("coin:bitcoin"), "BTC", 30, "-1", "-50"),
                ),
                links,
            )
        assertEquals(listOf(setOf(hyperCore, hyperEvm), setOf(usdt)), allocation.map { it.first.assets })
        assertEquals(listOf(0.6, 0.4), allocation.map { it.second })
    }
}
