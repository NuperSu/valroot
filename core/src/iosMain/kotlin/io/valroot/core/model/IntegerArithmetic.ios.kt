package io.valroot.core.model

internal actual object IntegerArithmetic {
    actual fun multiply(
        a: String,
        b: String,
    ): String = DecimalStringArithmetic.multiply(a, b)

    actual fun reduce(
        numerator: String,
        denominator: String,
    ): Pair<String, String> = DecimalStringArithmetic.reduce(numerator, denominator)
}
