package io.valroot.core.model

/**
 * Multiplication and reduction of canonical base-10 integers ([ExactInteger.canonical]), the operations whose cost grows
 * with the square of the digit count. Each platform supplies its fastest exact implementation; results are identical.
 */
internal expect object IntegerArithmetic {
    /** The product of two canonical integers, in canonical form. */
    fun multiply(
        a: String,
        b: String,
    ): String

    /** [numerator] and positive [denominator] divided by their greatest common divisor, in canonical form. */
    fun reduce(
        numerator: String,
        denominator: String,
    ): Pair<String, String>
}

/** Schoolbook arithmetic on decimal digit strings, exact on every platform; the reference for [IntegerArithmetic]. */
internal object DecimalStringArithmetic {
    fun multiply(
        a: String,
        b: String,
    ): String {
        val left = a.removePrefix("-")
        val right = b.removePrefix("-")
        if (left == "0" || right == "0") return "0"
        val out = IntArray(left.length + right.length)
        for (i in left.indices.reversed()) {
            for (j in right.indices.reversed()) {
                val k = i + j + 1
                val n = (left[i] - '0') * (right[j] - '0') + out[k]
                out[k] = n % 10
                out[k - 1] += n / 10
            }
        }
        val magnitude = out.joinToString("").trimStart('0').ifEmpty { "0" }
        return if (a.startsWith('-') != b.startsWith('-')) "-$magnitude" else magnitude
    }

    fun reduce(
        numerator: String,
        denominator: String,
    ): Pair<String, String> {
        val n = ExactInteger.parse(numerator)
        val d = ExactInteger.parse(denominator)
        require(d.sign > 0)
        val divisor = gcd(if (n.sign < 0) -n else n, d)
        return divideExact(n, divisor).toString() to divideExact(d, divisor).toString()
    }

    internal fun divRem(
        a: ExactInteger,
        b: ExactInteger,
    ): Pair<ExactInteger, ExactInteger> {
        require(a.sign >= 0 && b.sign > 0)
        var remainder = ExactInteger.ZERO
        val quotient = StringBuilder()
        for (digit in a.toString()) {
            remainder = remainder.timesPowerOfTen(1) + ExactInteger.parse(digit.toString())
            var n = 0
            while (remainder >= b) {
                remainder -= b
                n++
            }
            quotient.append(n)
        }
        return ExactInteger.parse(quotient.toString()) to remainder
    }

    private fun gcd(
        a: ExactInteger,
        b: ExactInteger,
    ): ExactInteger {
        var left = a
        var right = b
        while (right.sign != 0) {
            val rest = divRem(left, right).second
            left = right
            right = rest
        }
        return left
    }

    private fun divideExact(
        a: ExactInteger,
        b: ExactInteger,
    ): ExactInteger {
        val result = divRem(if (a.sign < 0) -a else a, b)
        check(result.second.sign == 0)
        return if (a.sign < 0) -result.first else result.first
    }
}
