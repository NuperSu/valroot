package io.valroot.ui

import io.valroot.core.application.AssetListPreference
import io.valroot.core.application.AssetSort
import io.valroot.core.application.AssetValuation
import io.valroot.core.market.PriceStatus
import io.valroot.core.model.AssetId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AssetListTest {
    @Test
    fun equalMissingCountsAreNotEqualCoverage() {
        fun row(
            id: String,
            priced: Boolean,
            units: String = "1",
        ) = AssetValuation(
            AssetId(id),
            AtomicAmount(AssetId(id), ExactInteger.parse(units)),
            null,
            if (priced) PriceStatus.FRESH else PriceStatus.MISSING,
            ExactDecimal.parse("10").takeIf { priced },
            null,
        )
        val first = listOf(row("asset-a", true), row("asset-b", false))
        val different = listOf(row("asset-a", false), row("asset-b", true))
        assertFalse(comparableQuoteCoverage(first, different))
        assertFalse(comparableQuoteCoverage(first, listOf(row("asset-a", true, "2"), row("asset-b", false))))
        assertTrue(comparableQuoteCoverage(first, first.reversed() + row("zero", false, "0")))
    }

    @Test
    fun priceSummaryExcludesZeroQuantitiesFromWarningsAndPartialTotals() {
        fun asset(
            id: String,
            amount: String,
            value: String?,
            status: PriceStatus,
        ) = AssetValuation(
            AssetId(id),
            AtomicAmount(AssetId(id), ExactInteger.parse(amount)),
            null,
            status,
            value?.let(ExactDecimal::parse),
            null,
        )
        val zeroMissing = asset("zero-missing", "0", null, PriceStatus.MISSING)
        val zeroStale = asset("zero-stale", "0", "0", PriceStatus.STALE)
        val missing = asset("missing", "1", null, PriceStatus.MISSING)
        val priced = asset("priced", "1", "12.5", PriceStatus.FRESH)
        val stale = asset("stale", "1", "2.5", PriceStatus.STALE)
        assertEquals(PricingSummary(null, 0, 0), pricingSummary(emptyList()))
        assertEquals(PricingSummary(ExactDecimal.parse("0"), 0, 0), pricingSummary(listOf(zeroMissing, zeroStale)))
        assertEquals(PricingSummary(null, 1, 0), pricingSummary(listOf(zeroStale, missing)))
        assertEquals(PricingSummary(ExactDecimal.parse("15.0"), 1, 1), pricingSummary(listOf(zeroMissing, missing, priced, stale)))
    }

    @Test
    fun hidingSmallKeepsUnknownStaleNegativeAndBoundaryPositions() {
        fun asset(
            id: String,
            value: String?,
            status: PriceStatus,
            amount: String = "1",
        ) = AssetValuation(
            AssetId(id),
            AtomicAmount(AssetId(id), ExactInteger.parse(amount)),
            null,
            status,
            value?.let(ExactDecimal::parse),
            null,
        )
        val input =
            listOf(
                asset("small", "0.999999999", PriceStatus.FRESH),
                asset("boundary", "1", PriceStatus.FRESH),
                asset("stale", "0.1", PriceStatus.STALE),
                asset("missing", null, PriceStatus.MISSING),
                asset("negative", "-0.1", PriceStatus.FRESH, "-1"),
                asset("zero", "0", PriceStatus.FRESH, "0"),
            )
        assertEquals(
            setOf("boundary", "stale", "missing", "negative", "zero"),
            displayedAssets(input, AssetListPreference(hideEmpty = false, hideSmall = true)).map { it.asset.value }.toSet(),
        )
        assertEquals(6, input.size)
    }

    @Test
    fun hidingEmptyPreservesNegativeAndUnpricedPositions() {
        fun asset(
            id: String,
            units: String,
            value: String?,
        ) = AssetValuation(
            AssetId(id),
            AtomicAmount(AssetId(id), ExactInteger.parse(units)),
            null,
            if (value == null) PriceStatus.MISSING else PriceStatus.FRESH,
            value?.let(ExactDecimal::parse),
            null,
        )
        val input =
            listOf(asset("zero", "0", "0"), asset("negative", "-2", "-10"), asset("unknown", "1", null), asset("positive", "2", "100"))
        val visible = displayedAssets(input, AssetListPreference())
        assertEquals(listOf("positive", "negative", "unknown"), visible.map { it.asset.value })
        assertEquals(4, input.size)
        assertEquals(
            listOf("negative", "positive", "unknown", "zero"),
            displayedAssets(input, AssetListPreference(AssetSort.NAME, hideEmpty = false)).map {
                it.asset.value
            },
        )
    }
}
