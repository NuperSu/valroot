package io.valroot.core.model

import java.math.BigInteger
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals

class IntegerOracleTest {
    @Test
    fun randomLargeSignedValuesAgreeWithBigInteger() {
        val rng = Random(71234)
        repeat(1000) {
            fun number(): String {
                val digits =
                    buildString {
                        append(rng.nextInt(1, 10))
                        repeat(rng.nextInt(1, 150)) { append(rng.nextInt(10)) }
                    }
                return if (rng.nextBoolean()) "-$digits" else digits
            }
            val a = number()
            val b = number()
            val x = ExactInteger.parse(a)
            val y = ExactInteger.parse(b)
            val ax = BigInteger(a)
            val by = BigInteger(b)
            assertEquals((ax + by).toString(), (x + y).toString())
            assertEquals((ax - by).toString(), (x - y).toString())
            assertEquals((ax * by).toString(), (x * y).toString())
            assertEquals(ax.compareTo(by), x.compareTo(y).coerceIn(-1, 1))
        }
    }

    /** The decimal reference (used on iOS) and the platform arithmetic (JVM hosts) agree, including zero and signs. */
    @Test
    fun decimalReferenceAndPlatformArithmeticAgree() {
        val rng = Random(90210)

        fun number(signed: Boolean): String {
            if (rng.nextInt(12) == 0) return "0"
            val digits =
                buildString {
                    append(rng.nextInt(1, 10))
                    repeat(rng.nextInt(0, 60)) { append(rng.nextInt(10)) }
                }
            return if (signed && rng.nextBoolean()) "-$digits" else digits
        }
        repeat(400) {
            val a = number(signed = true)
            val b = number(signed = true)
            assertEquals(DecimalStringArithmetic.multiply(a, b), IntegerArithmetic.multiply(a, b))
            // Shared factors make reduction do real work.
            val factor = number(signed = false).takeIf { it != "0" } ?: "7"
            val numerator = IntegerArithmetic.multiply(a, factor)
            val denominator = IntegerArithmetic.multiply(number(signed = false).takeIf { it != "0" } ?: "3", factor)
            assertEquals(DecimalStringArithmetic.reduce(numerator, denominator), IntegerArithmetic.reduce(numerator, denominator))
            val reduced = Rational(ExactInteger.parse(numerator), ExactInteger.parse(denominator))
            val gcd = BigInteger(numerator).gcd(BigInteger(denominator))
            assertEquals(BigInteger(numerator).divide(gcd).toString(), reduced.numerator.toString())
            assertEquals(BigInteger(denominator).divide(gcd).toString(), reduced.denominator.toString())
        }
        assertEquals("0" to "1", IntegerArithmetic.reduce("0", "250"))
    }

    @Test
    fun rationalOperationsRetainReducedExactValuesAndTruncateTowardZero() {
        val rng = Random(252)
        repeat(120) {
            val a = BigInteger.valueOf(rng.nextLong(-1_000_000, 1_000_000)) * BigInteger.TEN.pow(90)
            val b = BigInteger.valueOf(rng.nextLong(1, 1_000_000)) * BigInteger.TEN.pow(70) + BigInteger.ONE
            val c = BigInteger.valueOf(rng.nextLong(1, 1_000_000)) * BigInteger.TEN.pow(40)
            val d = b * BigInteger.valueOf(17)

            fun rational(
                n: BigInteger,
                den: BigInteger,
            ) = Rational(ExactInteger.parse(n.toString()), ExactInteger.parse(den.toString()))
            val x = rational(a, b)
            val y = rational(c, d)
            assertEquals(rational(a * d + c * b, b * d), x + y)
            assertEquals(rational(a * d - c * b, b * d), x - y)
            assertEquals(rational(a * c, b * d), x * y)
            assertEquals(rational(a * d, b * c), x / y)
            assertEquals(rational(-a * d, b * c), x / rational(-c, d))
            assertEquals((a * d).compareTo(c * b), x.compareTo(y))
            assertEquals((a * BigInteger.valueOf(1_000) / b).toString(), x.truncatedDecimal(3).coefficient.toString())
        }
    }

    @Test
    fun batchSumEqualsPairwiseAdditionAcrossLargeSharedAndIndependentDenominators() {
        val large = BigInteger.TEN.pow(100) + BigInteger.valueOf(39)
        val values =
            (1..30).flatMap { index ->
                val divisor = large * BigInteger.valueOf(index.toLong())
                val denominator = ExactInteger.parse(divisor.toString())
                listOf(
                    Rational(ExactInteger.parse(index.toString()), denominator),
                    Rational(ExactInteger.parse((1 - index).toString()), denominator),
                    Rational(ExactInteger.parse("-17"), ExactInteger.parse((divisor + BigInteger.ONE).toString())),
                )
            }
        assertEquals(values.fold(Rational.ZERO) { sum, value -> sum + value }, Rational.sum(values))
        assertEquals(Rational.ZERO, Rational.sum(emptyList()))
    }

    @Test
    fun batchSumRemainsExactWhenIndependentDenominatorsExceedTheBatchLimit() {
        val primes = listOf(2, 3, 5, 7, 11, 13, 17, 19, 23, 29, 31, 37, 41, 43, 47, 53)
        val values =
            primes.map { prime ->
                val denominator = BigInteger.valueOf(prime.toLong()).pow(1_200)
                Rational(ExactInteger.parse("1"), ExactInteger.parse(denominator.toString()))
            }
        val sum = values.fold(Rational.ZERO, Rational::plus)
        assertEquals(sum, Rational.sum(values))
        assertEquals(Rational.ZERO, Rational.sum(values + values.map { Rational.ZERO - it }))
    }
}
