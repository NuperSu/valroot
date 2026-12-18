package io.valroot.ui

import io.valroot.core.application.DailyPerformancePoint
import io.valroot.core.model.ExactDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

class AnalysisCalendarTest {
    @Test
    fun aDailyPercentageNeverTreatsDepositsAsPerformance() {
        val deposit = DailyPerformancePoint(10, 20, number("100"), number("150"), number("50"), number("0"), number("0"))
        val noFlows = DailyPerformancePoint(20, 30, number("150"), number("140"), number("0.00"), number("0"), number("-10"))
        assertNull(calendarPercent(deposit))
        assertNull(calendarPercent(noFlows.copy(gain = null)))
        assertNull(calendarPercent(noFlows.copy(contributions = null)))
        assertEquals(-10.0 / 150, requireNotNull(calendarPercent(noFlows)), 1e-13)
    }

    @Test
    fun leapFebruaryAndUtcExclusiveOpeningBoundaries() {
        val last = Instant.parse("2024-02-29T23:59:59.999Z").toEpochMilliseconds()
        val times = monthBoundaries(2024 * 12 + 1, last)
        assertEquals(30, times.size)
        assertEquals(Instant.parse("2024-01-31T23:59:59.999Z").toEpochMilliseconds(), times.first())
        assertEquals(last, times.last())
    }

    private fun number(value: String) = ExactDecimal.parse(value)
}
