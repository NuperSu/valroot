package io.valroot.core.model

import java.math.BigInteger

/** Reduced exact fractions backed by binary integers on the JVM. */
internal actual class RationalValue private constructor(
    private val n: BigInteger,
    private val d: BigInteger,
) {
    private constructor(parts: Pair<BigInteger, BigInteger>) : this(parts.first, parts.second)

    actual constructor(numerator: ExactInteger, denominator: ExactInteger) : this(
        reduce(BigInteger(numerator.canonical), BigInteger(denominator.canonical)),
    )

    actual val numerator: ExactInteger by lazy(LazyThreadSafetyMode.PUBLICATION) { ExactInteger.parse(n.toString()) }
    actual val denominator: ExactInteger by lazy(LazyThreadSafetyMode.PUBLICATION) { ExactInteger.parse(d.toString()) }

    actual fun add(other: RationalValue) = combine(other.n, other.d)

    actual fun subtract(other: RationalValue) = combine(other.n.negate(), other.d)

    private fun combine(
        rhs: BigInteger,
        divisor: BigInteger,
    ): RationalValue {
        if (rhs.signum() == 0) return this
        if (n.signum() == 0) return RationalValue(rhs, divisor)
        // Only factors shared by the original denominators can divide the resulting numerator.
        val shared = d.gcd(divisor)
        val leftScale = divisor / shared
        val rightScale = d / shared
        val sum = n * leftScale + rhs * rightScale
        val common = sum.gcd(shared)
        return RationalValue(sum / common, rightScale * (divisor / common))
    }

    actual fun multiply(other: RationalValue): RationalValue {
        if (n.signum() == 0 || other.n.signum() == 0) return ZERO
        val left = n.gcd(other.d)
        val right = other.n.gcd(d)
        return RationalValue((n / left) * (other.n / right), (d / right) * (other.d / left))
    }

    actual fun divide(other: RationalValue): RationalValue {
        require(other.n.signum() != 0)
        if (n.signum() == 0) return ZERO
        val divisor = other.n.abs()
        val left = n.gcd(divisor)
        val right = d.gcd(other.d)
        val numerator = (n / left) * (other.d / right)
        return RationalValue(
            if (other.n.signum() < 0) numerator.negate() else numerator,
            (d / right) * (divisor / left),
        )
    }

    actual fun compare(other: RationalValue): Int {
        if (n.signum() != other.n.signum()) return n.signum().compareTo(other.n.signum())
        if (d == other.d) return n.compareTo(other.n)
        val shared = d.gcd(other.d)
        return (n * (other.d / shared)).compareTo(other.n * (d / shared))
    }

    actual fun atomicUnits(scale: Int): ExactInteger {
        require(scale >= 0)
        return ExactInteger.parse((n * BigInteger.TEN.pow(scale) / d).toString())
    }

    override fun equals(other: Any?) = other is RationalValue && n == other.n && d == other.d

    override fun hashCode() = 31 * n.hashCode() + d.hashCode()

    actual companion object {
        private val ZERO = RationalValue(BigInteger.ZERO, BigInteger.ONE)

        actual fun sum(values: List<RationalValue>): RationalValue {
            if (values.size < 4 || values.none { it.d.bitLength() >= 128 }) return sumReduced(values)
            return sumBatches(values, maxOf(65_536L, values.maxOf { it.d.bitLength() }.toLong() + 8_192))
        }

        private fun sumBatches(
            values: List<RationalValue>,
            maxBits: Long,
        ): RationalValue {
            if (values.size < 4) return sumReduced(values)
            // Allow large shared denominators. Split when combining independent denominators adds too many bits.
            var denominator = BigInteger.ONE
            values.forEach { value ->
                if (denominator != value.d) denominator = (denominator / denominator.gcd(value.d)) * value.d
                if (denominator.bitLength() > maxBits) {
                    val middle = values.size / 2
                    return sumBatches(values.subList(0, middle), maxBits).add(sumBatches(values.subList(middle, values.size), maxBits))
                }
            }
            val numerator = values.fold(BigInteger.ZERO) { sum, value -> sum + value.n * (denominator / value.d) }
            return RationalValue(reduce(numerator, denominator))
        }

        private fun sumReduced(values: List<RationalValue>) = values.fold(ZERO) { sum, value -> sum.add(value) }

        private fun reduce(
            n: BigInteger,
            d: BigInteger,
        ): Pair<BigInteger, BigInteger> {
            require(d.signum() > 0)
            val shared = n.gcd(d)
            return n / shared to d / shared
        }
    }
}
