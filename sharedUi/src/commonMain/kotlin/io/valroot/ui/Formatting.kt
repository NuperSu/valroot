package io.valroot.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import io.valroot.core.application.displayCurrencyLabel
import io.valroot.core.bitcoin.BITCOIN_ASSET
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.Rounding
import kotlin.time.Instant

internal fun formatUnits(
    units: ExactInteger,
    decimals: Int,
): String =
    ExactDecimal(units, decimals).toString().let {
        if ('.' in
            it
        ) {
            it.trimEnd('0').trimEnd('.')
        } else {
            it
        }
    }

/** Large market figures such as market cap, rounded to three significant digits with a T, B or M suffix. */
internal fun compactMoney(
    value: ExactDecimal,
    currency: AssetId,
): String {
    val amount = value.toString().toDouble()
    val (divisor, suffix) =
        listOf(1e12 to "T", 1e9 to "B", 1e6 to "M").firstOrNull { kotlin.math.abs(amount) >= it.first } ?: return money(value, currency)
    val scaled = amount / divisor
    val digits =
        if (kotlin.math.abs(scaled) >= 100) {
            0
        } else if (kotlin.math.abs(scaled) >= 10) {
            1
        } else {
            2
        }
    val factor = listOf(1.0, 10.0, 100.0)[digits]
    val rounded = kotlin.math.round(scaled * factor) / factor
    val text =
        if (digits ==
            0
        ) {
            rounded.toLong().toString()
        } else {
            rounded.toString().let { it + "0".repeat(maxOf(0, digits - it.substringAfter('.').length)) }
        }
    val prefix =
        when (currency.value) {
            "USD" -> "$"
            "EUR" -> "€"
            "GBP" -> "£"
            else -> ""
        }
    return if (prefix.isEmpty()) "$text$suffix ${displayCurrencyLabel(currency)}" else "$prefix$text$suffix"
}

internal fun money(
    value: ExactDecimal,
    currency: AssetId,
): String {
    val base = displayCurrencyLabel(currency)
    val btc = currency == BITCOIN_ASSET
    val places = if (btc) 8 else 2
    val prefix =
        when (base) {
            "USD" -> "$"
            "EUR" -> "€"
            "GBP" -> "£"
            "BTC" -> "₿"
            else -> "$base "
        }
    if (value.coefficient.sign != 0 && value.abs() < ExactDecimal.parse(if (btc) "0.00000001" else "0.01")) {
        return (if (value.coefficient.sign < 0) "-" else "") + "<" + prefix + if (btc) "0.00000001" else "0.01"
    }
    val rounded = value.rescale(places, Rounding.HALF_EVEN).toString()
    val parts = rounded.removePrefix("-").split('.')
    val grouped =
        parts
            .first()
            .reversed()
            .chunked(3)
            .joinToString(",")
            .reversed()
    return (if (rounded.startsWith('-')) "-" else "") + prefix + grouped + "." + parts.last()
}

internal fun date(millis: Long) = Instant.fromEpochMilliseconds(millis).toString().take(10)

/**
 * A quantity for everyday lists: thousands grouped, two decimals from 1,000, four from 1 and eight below 1, without
 * trailing zeros. A nonzero amount too small for eight decimals reads "<0.00000001". Exact amounts stay in details.
 */
internal fun quantity(
    units: ExactInteger,
    decimals: Int,
): String {
    val exact = ExactDecimal(units, decimals)
    val negative = units.sign < 0
    val magnitude = if (negative) ExactDecimal(-exact.coefficient, exact.scale) else exact
    val places =
        when {
            magnitude >= ExactDecimal.parse("1000") -> 2
            magnitude >= ExactDecimal.parse("1") -> 4
            else -> 8
        }
    val rounded = magnitude.rescale(places, Rounding.HALF_EVEN)
    if (rounded.coefficient.sign == 0 && units.sign != 0) return (if (negative) "-" else "") + "<0.00000001"
    val parts = rounded.toString().split('.')
    val whole =
        parts
            .first()
            .reversed()
            .chunked(3)
            .joinToString(",")
            .reversed()
    val fraction = parts.getOrNull(1)?.trimEnd('0').orEmpty()
    return (if (negative) "-" else "") + whole + if (fraction.isEmpty()) "" else ".$fraction"
}

/** A price provider by the name people know it, or its ID when it has none here. */
internal fun providerName(id: String): String =
    when (id) {
        io.valroot.core.market.CoingeckoPrices.PROVIDER_ID -> "CoinGecko"
        io.valroot.core.market.KrakenPrices.PROVIDER_ID -> "Kraken"
        io.valroot.core.market.DefiLlamaPrices.PROVIDER_ID -> "DefiLlama"
        else -> id
    }
