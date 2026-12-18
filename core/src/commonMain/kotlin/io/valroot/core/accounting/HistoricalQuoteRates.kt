package io.valroot.core.accounting

import io.valroot.core.market.MarketRepository
import io.valroot.core.market.PricePolicy
import io.valroot.core.market.PriceStatus
import io.valroot.core.model.AssetId
import io.valroot.core.model.Rational

/** Historical rates are whole-asset prices. Apply them to total recorded values, not atomic units. */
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
        if (from == to) return times.associateWith { ONE }
        val distinct = times.distinct().sorted()
        val rates = directOrInverse(from, to, distinct).toMutableMap()
        if (from != USD && to != USD) {
            val gaps = distinct.filter { it !in rates }
            val toDollars = directOrInverse(from, USD, gaps)
            val fromDollars = directOrInverse(USD, to, toDollars.keys.toList())
            fromDollars.forEach { (time, rate) -> rates[time] = toDollars.getValue(time) * rate }
        }
        return rates
    }

    private fun directOrInverse(
        from: AssetId,
        to: AssetId,
        times: List<Long>,
    ): Map<Long, Rational> {
        val direct = observed(from, to, times).toMutableMap()
        val missing = times.filter { it !in direct }
        observed(to, from, missing).forEach { (time, rate) -> direct[time] = ONE / rate }
        return direct
    }

    private fun observed(
        from: AssetId,
        to: AssetId,
        times: List<Long>,
    ): Map<Long, Rational> =
        times
            .zip(market.lookupSeries(from, to, times, knownAt, { policy }))
            .mapNotNull { (time, result) ->
                val value = result.observation?.price?.value
                if (result.status == PriceStatus.FRESH && value != null && value.coefficient.sign > 0) {
                    time to Rational.fromDecimal(value)
                } else {
                    null
                }
            }.toMap()

    private companion object {
        val ONE = Rational.of("1")
        val USD = AssetId("USD")
    }
}
