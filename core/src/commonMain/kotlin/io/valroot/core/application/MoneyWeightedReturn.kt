package io.valroot.core.application

import io.valroot.core.model.AccountId
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.expm1
import kotlin.math.ln1p
import kotlin.math.pow

/** Why a money-weighted return is or is not shown. */
enum class ReturnStatus {
    OK,

    /** Nothing was invested at the start or during the period. */
    NO_INVESTMENT,

    /** No asset has a price at every point the return needs, so nothing can be measured. */
    MISSING_PRICES,

    /** The cash flows allow more than one rate. */
    NO_UNIQUE_RATE,

    /** The solver could not establish whether there is exactly one rate. */
    UNVERIFIED_RATE,

    /** The rate could not be found within the search bounds. */
    NO_CONVERGENCE,
}

/**
 * The money-weighted return (internal rate of return) of a portfolio over a period. Contributions and withdrawals are
 * transfers into or out of the portfolio's accounts, valued at their time; trades, fees and rewards are part of the
 * return. [periodReturn] is the rate compounded over the period; [annualReturn] is shown only for periods of a year or
 * more, because annualising a shorter period exaggerates it.
 */
data class MoneyWeightedReturn(
    val startMillis: Long,
    val endMillis: Long,
    val currency: AssetId,
    val startValue: ExactDecimal?,
    val endValue: ExactDecimal?,
    val contributions: ExactDecimal?,
    val withdrawals: ExactDecimal?,
    /** End value minus start value minus net contributions: what the portfolio earned, in money. */
    val gain: ExactDecimal?,
    val periodReturn: Double?,
    val annualReturn: Double?,
    val status: ReturnStatus,
    /** Assets left out because they lack a price at their start or end holding or at one of their flows. */
    val leftOutAssets: Int = 0,
    val flowCount: Int = 0,
    /** Assets dropped from one or more accounts because the chain history is incomplete. */
    val incompleteHistoryAssets: Int = 0,
)

/** Fees paid in one asset over a period, in that asset's atomic units, with their value when it is known. */
data class FeeTotal(
    val asset: AssetId,
    val atomicUnits: ExactInteger,
    val decimals: Int?,
    val value: ExactDecimal?,
    val unpriced: Int,
)

data class AccountUse(
    val account: AccountId,
    val label: String,
    /** Confirmed activities in the period with a movement in this account. */
    val activities: Int,
)

/** Counts over confirmed activities in a period, for the accounts in a portfolio. */
data class ActivityInsights(
    val trades: Int,
    val tradedAssets: Int,
    val fees: List<FeeTotal>,
    val accounts: List<AccountUse>,
)

/** A dated investor cash flow: negative when money goes into the portfolio, positive when it comes out. */
data class DatedFlow(
    val years: Double,
    val amount: Double,
)

/** Solves for the rate r with Σ amount × (1 + r)^-years = 0, rejecting inputs without one reliable answer. */
object InternalRate {
    private const val LOW = -0.9999
    private const val HIGH = 1_000_000.0

    fun npv(
        flows: List<DatedFlow>,
        rate: Double,
    ): Double = flows.sumOf { it.amount * (1 + rate).pow(-it.years) }

    /**
     * Flows at the same time are combined first: money in and out at one instant cancels at every rate, so it must
     * neither count as an investment nor let the search accept an arbitrary rate.
     */
    fun solve(dated: List<DatedFlow>): Pair<Double?, ReturnStatus> {
        val flows =
            dated
                .groupBy { it.years }
                .map { (years, group) -> DatedFlow(years, group.sumOf { it.amount }) }
                .filter { it.amount != 0.0 }
                .sortedBy { it.years }
        if (flows.any { !it.amount.isFinite() || !it.years.isFinite() }) return null to ReturnStatus.NO_CONVERGENCE
        if (flows.none { it.amount < 0 }) return null to ReturnStatus.NO_INVESTMENT
        // Capital invested with no proceeds has a complete loss, including deposits made during the range.
        if (flows.none { it.amount > 0 }) return -1.0 to ReturnStatus.OK

        val roots = isolateRoots(flows) ?: return null to ReturnStatus.UNVERIFIED_RATE
        return when (roots.size) {
            0 -> null to ReturnStatus.NO_CONVERGENCE
            1 -> expm1(-roots.single()) to ReturnStatus.OK
            else -> null to ReturnStatus.NO_UNIQUE_RATE
        }
    }

    private const val ZERO_TOLERANCE = 1e-12
    private const val MAX_DERIVATIVE_TERMS = 250_000
    private const val MAX_EVALUATION_TERMS = 10_000_000L
    private const val BISECTION_STEPS = 60

    /**
     * Work in log discount factor. Factoring out the first exponential preserves roots and makes the first term
     * constant. The derivative then has one fewer term. Its roots divide the factored curve into monotone intervals.
     * A single coefficient sign change bounds the number of real roots by one and ends the derivative descent.
     */
    private fun isolateRoots(flows: List<DatedFlow>): List<Double>? {
        if (!(flows.last().years - flows.first().years).isFinite()) return null
        val levels = mutableListOf(normalized(flows) ?: return null)
        var termCount = flows.size
        while (signChanges(levels.last()) > 1) {
            val terms = levels.last()
            val first = terms.first().years
            val span = terms.last().years - first
            termCount += terms.size - 1
            if (termCount > MAX_DERIVATIVE_TERMS || !span.isFinite()) return null
            levels += normalized(terms.drop(1).map { it.copy(amount = it.amount * ((it.years - first) / span)) }) ?: return null
        }

        val left = -ln1p(HIGH)
        val right = -ln1p(LOW)
        var roots = emptyList<Double>()
        var evaluatedTerms = 0L
        for (terms in levels.asReversed()) {
            val points = listOf(left) + roots + right
            evaluatedTerms += points.size.toLong() * terms.size
            if (evaluatedTerms > MAX_EVALUATION_TERMS) return null
            val values = points.map { evaluate(terms, it) }
            // At an extremum, cancellation can hide a tangent root or a pair of very close roots.
            val uncertain =
                values.withIndex().any { (index, value) ->
                    abs(value) <= ZERO_TOLERANCE && (index in 1 until values.lastIndex || value != 0.0)
                }
            if (uncertain) return null
            roots =
                buildList {
                    if (values.first() == 0.0) add(left)
                    for (i in 0 until points.lastIndex) {
                        if (values[i] != 0.0 && values[i + 1] != 0.0 && (values[i] < 0) != (values[i + 1] < 0)) {
                            evaluatedTerms += BISECTION_STEPS.toLong() * terms.size
                            if (evaluatedTerms > MAX_EVALUATION_TERMS) return null
                            add(bisect(terms, points[i], points[i + 1], values[i] < 0))
                        }
                    }
                    if (values.last() == 0.0) add(right)
                }
        }
        return roots
    }

    private fun signChanges(flows: List<DatedFlow>) = flows.zipWithNext().count { (a, b) -> (a.amount < 0) != (b.amount < 0) }

    private fun normalized(flows: List<DatedFlow>): List<DatedFlow>? {
        val scale = flows.maxOf { abs(it.amount) }
        val scaled = flows.map { it.copy(amount = it.amount / scale) }
        return scaled.takeIf { terms -> terms.all { it.amount.isFinite() && it.amount != 0.0 } }
    }

    // Shift the exponent so every weight is at most one. Divide by the sum of absolute terms to measure cancellation.
    private fun evaluate(
        flows: List<DatedFlow>,
        logDiscount: Double,
    ): Double {
        val anchor = if (logDiscount < 0) flows.first().years else flows.last().years
        var sum = 0.0
        var magnitude = 0.0
        flows.forEach {
            val term = it.amount * exp(logDiscount * (it.years - anchor))
            sum += term
            magnitude += abs(term)
        }
        return sum / magnitude
    }

    private fun bisect(
        flows: List<DatedFlow>,
        left: Double,
        right: Double,
        leftNegative: Boolean,
    ): Double {
        var low = left
        var high = right
        repeat(BISECTION_STEPS) {
            val middle = (low + high) / 2
            val value = evaluate(flows, middle)
            if (value == 0.0 || middle == low || middle == high) return middle
            if ((value < 0) == leftNegative) low = middle else high = middle
        }
        return (low + high) / 2
    }
}
