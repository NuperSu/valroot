package io.valroot.ui

import io.valroot.core.application.HistoryPoint
import io.valroot.core.market.PriceStatus
import io.valroot.core.model.ExactDecimal

/**
 * Historical chart total: the sum of nonzero holdings with a fresh price at the sampled time. Holdings without one are
 * left out (see [historyUnpriced]), so an asset whose history is not known yet does not blank the rest; the total is
 * unavailable only when no holding has a fresh price.
 */
internal fun historyTotal(point: HistoryPoint): ExactDecimal? {
    if (point.valuations.isEmpty()) return null
    val holdings = point.valuations.filter { it.amount.atomicUnits.sign != 0 }
    val priced = holdings.filter { it.value != null && it.priceStatus == PriceStatus.FRESH }
    if (holdings.isNotEmpty() && priced.isEmpty()) return null
    return priced.fold(ExactDecimal.parse("0")) { sum, valuation -> sum + requireNotNull(valuation.value) }
}

/** Nonzero holdings left out of [historyTotal] because they have no fresh price at the sampled time. */
internal fun historyUnpriced(point: HistoryPoint): Int =
    point.valuations.count { it.amount.atomicUnits.sign != 0 && (it.value == null || it.priceStatus != PriceStatus.FRESH) }
