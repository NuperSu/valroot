package io.valroot.core.market

import io.valroot.core.bitcoin.BITCOIN_ASSET
import io.valroot.core.exchange.ExchangeAssets
import io.valroot.core.model.AssetId
import io.valroot.core.model.Price
import io.valroot.core.model.ProviderId
import io.valroot.core.model.Rational

internal val REPORTING_USD = AssetId("USD")
internal val REPORTING_EUR = AssetId("EUR")
internal val REPORTING_GBP = AssetId("GBP")
internal val REPORTING_FIAT = setOf(REPORTING_USD, REPORTING_EUR, REPORTING_GBP)
internal val ECB_REFERENCE = ProviderId("ecb-csv-import")
internal const val FX_MAX_AGE = 5 * 86_400_000L
private val SAVED_CONVERSION = ProviderId("saved-cross-rate")
private val ONE = Rational.of("1")
private val MISSING = PriceResult(PriceStatus.MISSING, null)

/** Canonical fiat held on an exchange, and exchange Bitcoin. Tokens such as USDC, WBTC and FDUSD are distinct assets. */
internal fun reportingUnit(asset: AssetId): AssetId =
    ExchangeAssets.currencyOf(asset) ?: if (ExchangeAssets.coinOf(asset) == "bitcoin") BITCOIN_ASSET else asset

/** True when a holding is denominated in the reporting currency, including exchange aliases. */
fun sameReportingUnit(
    base: AssetId,
    quote: AssetId,
): Boolean = reportingUnit(base) == quote

/**
 * Resolves valuation prices without a provider request. Fresh direct prices win. Other rates use only saved
 * positive observations effective at that point and visible by the caller's knowledge time. Fiat cross rates
 * use EUR reference rates, never a crypto proxy; crypto cross rates use USD as the single canonical pivot.
 */
internal class SavedReportingQuotes(
    private val market: MarketRepository,
    private val knownAt: Long,
    private val policyAt: (Long) -> PricePolicy,
) {
    private data class Leg(
        val value: Rational,
        val quotes: List<PriceObservation>,
    ) {
        operator fun times(other: Leg): Leg = Leg(value * other.value, quotes + other.quotes)
    }

    fun lookup(
        base: AssetId,
        quote: AssetId,
        times: List<Long>,
    ): List<PriceResult> {
        if (base == quote || times.isEmpty()) return times.map { MISSING }
        val original = read(base, quote, times)
        if (quote !in REPORTING_FIAT && quote != BITCOIN_ASSET) return times.map { original.getValue(it) }
        val from = reportingUnit(base)
        val unresolved = times.distinct().filter { original.getValue(it).status != PriceStatus.FRESH }
        // A missing USD price for an ordinary crypto asset stays missing. Do not fan out across other providers/quote
        // currencies or treat a stablecoin as an interchangeable dollar leg.
        if (unresolved.isEmpty() || (quote == REPORTING_USD && from == base && from !in REPORTING_FIAT && from != BITCOIN_ASSET)) {
            return times.map { original.getValue(it) }
        }
        val fallback = rates(from, quote, unresolved, includeDirect = from != base)
        return times.map { at ->
            val leg = fallback[at]
            if (leg == null || leg.quotes.isEmpty()) {
                original.getValue(at)
            } else {
                val sensitive = leg.quotes.any { it.manual }
                val observation =
                    PriceObservation(
                        "saved-cross:${leg.quotes.joinToString("+") { it.id }}",
                        Price(base, quote, leg.value.reportingDecimal()),
                        SAVED_CONVERSION.takeUnless { sensitive },
                        leg.quotes.maxOf { it.validAtMillis },
                        leg.quotes.maxOf { it.observedAtMillis },
                        manual = sensitive,
                        derived = true,
                    )
                PriceResult(PriceStatus.FRESH, observation, leg.value)
            }
        }
    }

    private fun rates(
        from: AssetId,
        to: AssetId,
        times: List<Long>,
        includeDirect: Boolean,
    ): Map<Long, Leg> {
        if (from == to) return times.associateWith { Leg(ONE, emptyList()) }
        if (from in REPORTING_FIAT && to in REPORTING_FIAT) return fiat(from, to, times, includeDirect)
        val result = pair(from, to, times, includeDirect, inverse = from in REPORTING_FIAT || from == BITCOIN_ASSET).toMutableMap()
        if (from != REPORTING_USD && to != REPORTING_USD) {
            val missing = times.filter { it !in result }
            val left =
                if (from in REPORTING_FIAT) {
                    fiat(from, REPORTING_USD, missing, true)
                } else {
                    pair(from, REPORTING_USD, missing, true, inverse = false)
                }
            val right =
                if (to in REPORTING_FIAT) {
                    fiat(REPORTING_USD, to, left.keys.toList(), true)
                } else {
                    pair(REPORTING_USD, to, left.keys.toList(), true, inverse = true)
                }
            right.forEach { (at, rate) -> result[at] = left.getValue(at) * rate }
        }
        return result
    }

    private fun fiat(
        from: AssetId,
        to: AssetId,
        times: List<Long>,
        includeDirect: Boolean,
    ): Map<Long, Leg> {
        val result = pair(from, to, times, includeDirect, inverse = true).toMutableMap()
        if (from != REPORTING_EUR && to != REPORTING_EUR) {
            val left = pair(from, REPORTING_EUR, times.filter { it !in result }, true, inverse = true)
            pair(REPORTING_EUR, to, left.keys.toList(), true, inverse = true).forEach { (at, right) ->
                result[at] = left.getValue(at) * right
            }
        }
        return result
    }

    private fun pair(
        from: AssetId,
        to: AssetId,
        times: List<Long>,
        includeDirect: Boolean,
        inverse: Boolean,
    ): Map<Long, Leg> {
        val result =
            if (includeDirect) {
                fresh(from, to, times).toMutableMap()
            } else {
                mutableMapOf()
            }
        if (inverse) {
            fresh(to, from, times.filter { it !in result }).forEach { (at, leg) ->
                result[at] = Leg(ONE / leg.value, leg.quotes)
            }
        }
        return result
    }

    private fun fresh(
        from: AssetId,
        to: AssetId,
        times: List<Long>,
    ): Map<Long, Leg> =
        read(from, to, times)
            .mapNotNull { (at, result) ->
                val observation = result.observation
                if (result.status == PriceStatus.FRESH && observation != null && observation.price.value.coefficient.sign > 0) {
                    at to Leg(Rational.fromDecimal(observation.price.value), listOf(observation))
                } else {
                    null
                }
            }.toMap()

    private fun read(
        base: AssetId,
        quote: AssetId,
        times: List<Long>,
    ): Map<Long, PriceResult> {
        val instants = times.distinct().sorted()
        if (instants.isEmpty() || base == quote) return emptyMap()
        val fiatPair = base in REPORTING_FIAT && quote in REPORTING_FIAT

        fun policy(at: Long): PricePolicy {
            val default = policyAt(at)
            return if (fiatPair) {
                default.copy(providerPriority = (listOf(ECB_REFERENCE) + default.providerPriority).distinct(), maxAgeMillis = FX_MAX_AGE)
            } else {
                default
            }
        }
        if (instants.size == 1) {
            val at = instants.single()
            return mapOf(at to market.lookup(base, quote, at, knownAt, policy(at)))
        }
        return instants.zip(market.lookupSeries(base, quote, instants, knownAt, ::policy)).toMap()
    }
}
