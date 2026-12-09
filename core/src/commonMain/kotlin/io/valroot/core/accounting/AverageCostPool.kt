package io.valroot.core.accounting

import io.valroot.core.model.ExactInteger
import io.valroot.core.model.Rational

/** Keeps cost per unit while consuming lots, since a disposal does not change the pool's average. */
internal class AverageCostPool {
    private var quantity = ExactInteger.ZERO
    private var basis: Rational? = Rational.ZERO
    private var perUnit = false

    fun add(
        units: ExactInteger,
        cost: Rational?,
    ) {
        basis =
            basis?.let { existing ->
                cost?.let { if (perUnit) existing * Rational.units(quantity) + it else existing + it }
            }
        quantity += units
        perUnit = false
    }

    fun unitCost(): Rational? {
        if (quantity.sign == 0) return null
        if (!perUnit) {
            basis = basis?.div(Rational.units(quantity))
            perUnit = true
        }
        return basis
    }

    /** A shortage makes the disposal's complete basis unknown. */
    fun basisFor(units: ExactInteger): Rational? = if (units <= quantity) unitCost()?.times(Rational.units(units)) else null

    fun remove(units: ExactInteger) {
        quantity -= units
        if (quantity.sign == 0) {
            basis = Rational.ZERO
            perUnit = false
        }
    }
}
