package io.valroot.core.model

import java.math.BigInteger

/** [BigInteger] arithmetic, whose canonical decimal form matches [ExactInteger.canonical]. */
internal actual object IntegerArithmetic {
    actual fun multiply(
        a: String,
        b: String,
    ): String = BigInteger(a).multiply(BigInteger(b)).toString()

    actual fun reduce(
        numerator: String,
        denominator: String,
    ): Pair<String, String> {
        val n = BigInteger(numerator)
        val d = BigInteger(denominator)
        require(d.signum() > 0)
        val divisor = n.gcd(d)
        // gcd(0, d) is d, so zero reduces to 0/1 as in the decimal reference.
        return n.divide(divisor).toString() to d.divide(divisor).toString()
    }
}
