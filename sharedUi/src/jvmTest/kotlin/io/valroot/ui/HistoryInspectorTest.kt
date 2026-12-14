package io.valroot.ui

import io.valroot.core.application.AssetValuation
import io.valroot.core.application.HistoryPoint
import io.valroot.core.market.PriceStatus
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class HistoryInspectorTest {
    @Test
    fun totalsLeaveOutUnpricedHoldingsAndAreUnavailableOnlyWhenNoneIsPriced() {
        val btc = AssetId("BTC")
        val zero = AssetValuation(btc, AtomicAmount(btc, ExactInteger.ZERO), null, PriceStatus.MISSING, null, null)
        val active = zero.copy(amount = AtomicAmount(btc, ExactInteger.parse("1")))
        val priced = active.copy(priceStatus = PriceStatus.FRESH, value = ExactDecimal.parse("4"))
        assertEquals(ExactDecimal.parse("0"), historyTotal(HistoryPoint(0, listOf(zero))))
        assertEquals(ExactDecimal.parse("4"), historyTotal(HistoryPoint(0, listOf(zero, priced))))
        assertNull(historyTotal(HistoryPoint(0, listOf(zero, active))))
        assertNull(historyTotal(HistoryPoint(0, listOf(zero, priced.copy(priceStatus = PriceStatus.STALE)))))
        val eth = AssetId("ETH")
        val unpricedEth = active.copy(asset = eth, amount = AtomicAmount(eth, ExactInteger.parse("1")))
        val partial = HistoryPoint(0, listOf(priced, unpricedEth))
        assertEquals(ExactDecimal.parse("4"), historyTotal(partial))
        assertEquals(1, historyUnpriced(partial))
    }

    @Test
    fun missingAndStalePricesLeaveHistoryTotalUnavailable() {
        val asset = AssetId("BTC")

        fun valuation(
            value: String?,
            status: PriceStatus = if (value == null) PriceStatus.MISSING else PriceStatus.FRESH,
        ) = AssetValuation(
            asset,
            AtomicAmount(asset, ExactInteger.parse("1")),
            null,
            status,
            value?.let(ExactDecimal::parse),
            null,
        )
        assertEquals(ExactDecimal.parse("12.345"), historyTotal(HistoryPoint(0L, listOf(valuation("12.345")))))
        assertNull(historyTotal(HistoryPoint(3_600_000L, listOf(valuation(null)))))
        assertNull(historyTotal(HistoryPoint(7_200_000L, listOf(valuation("14", PriceStatus.STALE)))))
        assertNull(historyTotal(HistoryPoint(0L, emptyList())))
    }
}
