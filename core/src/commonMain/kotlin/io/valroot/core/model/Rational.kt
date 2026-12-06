package io.valroot.core.model

/** Exact reduced rational amount. Values are not rounded during accounting. */
class Rational(
    numerator: ExactInteger,
    denominator: ExactInteger,
) : Comparable<Rational> {
    val numerator: ExactInteger
    val denominator: ExactInteger

    init {
        require(denominator.sign > 0)
        val (reducedNumerator, reducedDenominator) = IntegerArithmetic.reduce(numerator.canonical, denominator.canonical)
        this.numerator = ExactInteger.parse(reducedNumerator)
        this.denominator = ExactInteger.parse(reducedDenominator)
    }

    operator fun plus(other: Rational) =
        Rational(
            numerator * other.denominator + other.numerator * denominator,
            denominator * other.denominator,
        )

    operator fun minus(other: Rational) =
        Rational(
            numerator * other.denominator - other.numerator * denominator,
            denominator * other.denominator,
        )

    operator fun times(other: Rational) = Rational(numerator * other.numerator, denominator * other.denominator)

    operator fun div(other: Rational): Rational {
        require(other.numerator.sign != 0)
        val sign = other.numerator.sign
        return Rational(
            if (sign <
                0
            ) {
                -(numerator * other.denominator)
            } else {
                numerator * other.denominator
            },
            denominator * if (sign < 0) -other.numerator else other.numerator,
        )
    }

    override fun compareTo(other: Rational) = (numerator * other.denominator).compareTo(other.numerator * denominator)

    override fun equals(other: Any?) = other is Rational && numerator == other.numerator && denominator == other.denominator

    override fun hashCode() = 31 * numerator.hashCode() + denominator.hashCode()

    override fun toString() = "$numerator/$denominator"

    /** Converts to atomic units once, truncating toward zero. */
    internal fun atomicUnits(scale: Int): ExactInteger {
        val negative = numerator.sign < 0
        val magnitude = if (negative) -numerator else numerator
        val units = DecimalStringArithmetic.divRem(magnitude.timesPowerOfTen(scale), denominator).first
        return if (negative) -units else units
    }

    companion object {
        val ZERO = of("0")

        fun of(integer: String) = Rational(ExactInteger.parse(integer), ExactInteger.parse("1"))

        fun fromDecimal(value: ExactDecimal) = Rational(value.coefficient, ExactInteger.parse("1").timesPowerOfTen(value.scale))

        fun units(value: ExactInteger) = Rational(value, ExactInteger.parse("1"))
    }
}
