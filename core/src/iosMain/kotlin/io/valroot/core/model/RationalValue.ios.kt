package io.valroot.core.model

internal actual class RationalValue actual constructor(
    numerator: ExactInteger,
    denominator: ExactInteger,
) {
    actual val numerator: ExactInteger
    actual val denominator: ExactInteger

    init {
        require(denominator.sign > 0)
        val reduced = IntegerArithmetic.reduce(numerator.canonical, denominator.canonical)
        this.numerator = ExactInteger.parse(reduced.first)
        this.denominator = ExactInteger.parse(reduced.second)
    }

    actual fun add(other: RationalValue) = combine(other.numerator, other.denominator)

    actual fun subtract(other: RationalValue) = combine(-other.numerator, other.denominator)

    private fun combine(
        rhs: ExactInteger,
        divisor: ExactInteger,
    ): RationalValue =
        if (denominator == divisor) {
            RationalValue(numerator + rhs, denominator)
        } else {
            RationalValue(numerator * divisor + rhs * denominator, denominator * divisor)
        }

    actual fun multiply(other: RationalValue) = RationalValue(numerator * other.numerator, denominator * other.denominator)

    actual fun divide(other: RationalValue): RationalValue {
        val sign = other.numerator.sign
        require(sign != 0)
        val result = numerator * other.denominator
        return RationalValue(
            if (sign < 0) -result else result,
            denominator * if (sign < 0) -other.numerator else other.numerator,
        )
    }

    actual fun compare(other: RationalValue) =
        if (denominator == other.denominator) {
            numerator.compareTo(other.numerator)
        } else {
            (numerator * other.denominator).compareTo(other.numerator * denominator)
        }

    actual fun atomicUnits(scale: Int): ExactInteger {
        val negative = numerator.sign < 0
        val magnitude = if (negative) -numerator else numerator
        val units = DecimalStringArithmetic.divRem(magnitude.timesPowerOfTen(scale), denominator).first
        return if (negative) -units else units
    }

    override fun equals(other: Any?) = other is RationalValue && numerator == other.numerator && denominator == other.denominator

    override fun hashCode() = 31 * numerator.hashCode() + denominator.hashCode()

    actual companion object {
        actual fun sum(values: List<RationalValue>): RationalValue =
            values.fold(RationalValue(ExactInteger.ZERO, ExactInteger.parse("1"))) { sum, value -> sum.add(value) }
    }
}
