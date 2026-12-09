package io.valroot.core.model

/** Exact reduced rational amount. Values are not rounded during accounting. */
class Rational private constructor(
    private val value: RationalValue,
) : Comparable<Rational> {
    constructor(numerator: ExactInteger, denominator: ExactInteger) : this(RationalValue(numerator, denominator))

    val numerator: ExactInteger get() = value.numerator
    val denominator: ExactInteger get() = value.denominator

    operator fun plus(other: Rational) = Rational(value.add(other.value))

    operator fun minus(other: Rational) = Rational(value.subtract(other.value))

    operator fun times(other: Rational) = Rational(value.multiply(other.value))

    operator fun div(other: Rational) = Rational(value.divide(other.value))

    override fun compareTo(other: Rational) = value.compare(other.value)

    override fun equals(other: Any?) = this === other || other is Rational && value == other.value

    override fun hashCode() = value.hashCode()

    override fun toString() = "$numerator/$denominator"

    /** Converts to a decimal at [scale] by truncating toward zero. */
    fun truncatedDecimal(scale: Int): ExactDecimal = ExactDecimal(atomicUnits(scale), scale)

    internal fun atomicUnits(scale: Int): ExactInteger = value.atomicUnits(scale)

    companion object {
        val ZERO = of("0")

        /** Sums exact fractions, with cancellation before reduction where the platform supports it. */
        fun sum(values: List<Rational>): Rational = Rational(RationalValue.sum(values.map { it.value }))

        fun of(integer: String) = Rational(ExactInteger.parse(integer), ExactInteger.parse("1"))

        fun fromDecimal(value: ExactDecimal) = Rational(value.coefficient, ExactInteger.parse("1").timesPowerOfTen(value.scale))

        fun units(value: ExactInteger) = Rational(value, ExactInteger.parse("1"))
    }
}

/** Keeps exact fractions in the platform's arithmetic representation until a caller needs their decimal digits. */
internal expect class RationalValue(
    numerator: ExactInteger,
    denominator: ExactInteger,
) {
    val numerator: ExactInteger
    val denominator: ExactInteger

    fun add(other: RationalValue): RationalValue

    fun subtract(other: RationalValue): RationalValue

    fun multiply(other: RationalValue): RationalValue

    fun divide(other: RationalValue): RationalValue

    fun compare(other: RationalValue): Int

    fun atomicUnits(scale: Int): ExactInteger

    companion object {
        fun sum(values: List<RationalValue>): RationalValue
    }
}
