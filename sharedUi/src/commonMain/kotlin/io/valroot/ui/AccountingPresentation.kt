package io.valroot.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.Rational

internal fun accountingQuantity(
    asset: AssetId,
    units: ExactInteger,
    decimals: Int?,
    symbol: String?,
    hidden: Boolean,
): String {
    val name =
        symbol ?: when (asset.value) {
            "bitcoin:btc" -> "BTC"
            else -> asset.value.substringAfterLast(':').uppercase()
        }
    val scale = decimals ?: if (asset.value == "bitcoin:btc") 8 else null
    val amount = if (hidden) HIDDEN_AMOUNT else scale?.let { formatUnits(units, it) } ?: "Quantity unknown"
    return "$amount $name"
}

internal fun accountingMoney(
    value: Rational?,
    quote: AssetId,
    hidden: Boolean,
): String =
    when {
        value == null -> "unknown"
        hidden -> HIDDEN_AMOUNT
        else -> value.asMoney(quote)
    }

/** Decimal input is exact; recurring or exceptionally long expansions retain their rational form. */
internal fun Rational.accountingExactInput(): String {
    val negative = numerator.sign < 0
    val digits = numerator.toString().removePrefix("-")
    var remainder = ExactInteger.ZERO

    fun divideDigit(digit: Char): Int {
        remainder = remainder.timesPowerOfTen(1) + ExactInteger.parse(digit.toString())
        var count = 0
        while (remainder >= denominator) {
            remainder -= denominator
            count++
        }
        return count
    }
    val whole =
        digits
            .map { divideDigit(it) }
            .joinToString("")
            .trimStart('0')
            .ifEmpty { "0" }
    val fraction = StringBuilder()
    val seen = mutableSetOf<ExactInteger>()
    while (remainder != ExactInteger.ZERO) {
        if (!seen.add(remainder) || fraction.length >= 1000) return toString()
        fraction.append(divideDigit('0'))
    }
    return (if (negative) "-" else "") + whole + if (fraction.isEmpty()) "" else ".$fraction"
}

@Composable
internal fun AccountingEvidence(content: @Composable () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Column {
        TextButton(onClick = { expanded = !expanded }) {
            Text(if (expanded) "Hide technical evidence" else "Technical evidence")
        }
        if (expanded) content()
    }
}
