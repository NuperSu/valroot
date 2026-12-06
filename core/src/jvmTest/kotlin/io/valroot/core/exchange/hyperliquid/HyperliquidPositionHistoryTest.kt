package io.valroot.core.exchange.hyperliquid

import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.Rational
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HyperliquidPositionHistoryTest {
    private fun decimal(value: String) = ExactDecimal.parse(value)

    private fun fill(
        id: String,
        time: Long,
        start: String?,
        size: String,
        price: String,
        buy: Boolean = true,
        coin: String = "BTC",
    ) = HyperliquidFill(
        coin,
        id,
        if (buy) "B" else "A",
        decimal(price),
        decimal(size),
        decimal("99"),
        "USDC",
        time,
        "",
        "",
        start?.let(::decimal),
    )

    @Test
    fun weightedEntryReductionsAndReversalsRemainExact() {
        val samples =
            HyperliquidPositionHistory.positions(
                listOf(
                    fill("1", 1, "0", "1", "100"),
                    fill("2", 2, "1", "2", "101"),
                    fill("3", 3, "3", "1", "200", false),
                    fill("4", 4, "2", "3", "150", false),
                    fill("5", 5, "-1", "1", "140"),
                ),
                listOf(0, 1, 2, 3, 4, 5),
            )
        assertTrue(samples.getValue(0).isEmpty())
        val weighted = Rational.of("302") / Rational.of("3")
        assertEquals(weighted, samples.getValue(2).getValue("BTC").entry)
        assertEquals(weighted, samples.getValue(3).getValue("BTC").entry)
        val short = samples.getValue(4).getValue("BTC")
        assertEquals(0, short.size.compareTo(decimal("-1")))
        assertEquals(Rational.of("150"), short.entry)
        assertEquals(Rational.of("10"), short.pnl(decimal("140")))
        assertTrue(samples.getValue(5).isEmpty())
    }

    @Test
    fun missingOpeningAndDiscontinuityKeepEntryUnknownUntilReversal() {
        val samples =
            HyperliquidPositionHistory.positions(
                listOf(
                    fill("1", 1, "5", "1", "100"),
                    fill("2", 2, "6", "2", "101"),
                    fill("3", 3, "8", "9", "90", false),
                    fill("4", 4, "-3", "1", "80", false),
                    fill("5", 5, "-4", "5", "70"),
                ),
                (1L..5L).toList(),
            )
        assertNull(samples.getValue(1).getValue("BTC").entry)
        assertNull(samples.getValue(2).getValue("BTC").entry)
        assertEquals(Rational.of("90"), samples.getValue(3).getValue("BTC").entry)
        assertNull(samples.getValue(4).getValue("BTC").entry)
        assertEquals(Rational.of("70"), samples.getValue(5).getValue("BTC").entry)
    }

    @Test
    fun positionEvidenceOrdersSameMillisecondAndFiltersOtherMarkets() {
        val fills =
            listOf(
                fill("1", 1, "1", "1", "200"),
                fill("2", 1, "0", "1", "100"),
                fill("3", 1, "0", "1", "100", coin = "xyz:BTC"),
                fill("4", 1, "0", "1", "100", coin = "BTC/USDC"),
            )
        val positions = HyperliquidPositionHistory.positions(fills, listOf(1)).getValue(1)
        assertEquals(setOf("BTC"), positions.keys)
        assertEquals(Rational.of("150"), positions.getValue("BTC").entry)
    }

    @Test
    fun ambiguousSameTimeOrderAndMissingStartAreUnknown() {
        val samples =
            HyperliquidPositionHistory.positions(
                listOf(
                    fill("1", 1, "0", "1", "100"),
                    fill("2", 1, "1", "1", "110", false),
                    fill("3", 1, "0", "1", "120"),
                    fill("4", 2, null, "1", "130"),
                ),
                listOf(1, 2),
            )
        assertNull(samples.getValue(1).getValue("BTC").entry)
        assertNull(samples.getValue(2).getValue("BTC").entry)
    }

    @Test
    fun eachInstrumentHasItsOwnMissingOpening() {
        val samples =
            HyperliquidPositionHistory.positions(
                listOf(fill("1", 1, "0", "1", "100"), fill("2", 100, "5", "1", "100", coin = "ETH")),
                listOf(50),
            )
        assertNull(samples.getValue(50).getValue("ETH").entry)
    }

    @Test
    fun gapInvalidatesPositionsUntilZeroOrReversalAfterItsEnd() {
        val samples =
            HyperliquidPositionHistory.positions(
                listOf(
                    fill("1", 1, "0", "1", "100"),
                    fill("2", 20, "0", "1", "110"),
                    fill("3", 60, "1", "2", "90", false),
                    fill("4", 70, "-1", "1", "90"),
                ),
                listOf(10, 30, 55, 60, 70),
                0L..50L,
            )
        assertNull(samples.getValue(10).getValue("BTC").entry)
        assertNull(samples.getValue(30).getValue("BTC").entry)
        assertNull(samples.getValue(55).getValue("BTC").entry)
        assertEquals(Rational.of("90"), samples.getValue(60).getValue("BTC").entry)
        assertTrue(samples.getValue(70).isEmpty())
    }
}
