package io.valroot.core.accounting

import io.valroot.core.market.MarketRepository
import io.valroot.core.market.PricePolicy
import io.valroot.core.market.PriceStatus
import io.valroot.core.market.SavedReportingQuotes
import io.valroot.core.market.sameReportingUnit
import io.valroot.core.model.AssetId
import io.valroot.core.model.Rational

/** Exact whole-unit reporting rates for recorded amounts, independent of the device's current market price. */
internal class HistoricalQuoteRates(
    private val market: MarketRepository,
    private val knownAt: Long,
    private val policy: PricePolicy,
) {
    fun resolve(
        from: AssetId,
        to: AssetId,
        times: List<Long>,
    ): Map<Long, Rational> {
        require(times.all { it <= knownAt }) { "Historical conversion cannot use future dates" }
        if (sameReportingUnit(from, to)) return times.associateWith { Rational.of("1") }
        return times
            .zip(SavedReportingQuotes(market, knownAt) { policy }.lookup(from, to, times))
            .mapNotNull { (at, result) ->
                result.wholeUnitRate()?.takeIf { result.status == PriceStatus.FRESH }?.let { at to it }
            }.toMap()
    }
}
