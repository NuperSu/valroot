package io.valroot.ui

import io.valroot.core.application.AccountingView
import io.valroot.core.application.AssetValuation
import io.valroot.core.model.Rational
import io.valroot.ui.model.ModelMetric

internal fun coinAccountingMetrics(
    view: AccountingView?,
    asset: AssetValuation,
): List<ModelMetric> = coinAccountingMetrics(view, listOf(asset))

/** A coin's cost basis and gains in the report currency; each is null when the evidence does not support it. */
internal data class CoinGains(
    val basis: Rational?,
    val unrealized: Rational?,
    val realized: Rational?,
) {
    val total: Rational? get() = if (unrealized == null || realized == null) null else unrealized + realized
}

/**
 * Gains and cost basis of [held], the coin's assets the page totals (one per chain it is held on). Scoped accounting
 * evidence supplies figures only when treatments and acquisition basis permit them.
 */
internal fun coinGains(
    view: AccountingView?,
    held: List<AssetValuation>,
    reportedBalanceDifference: Boolean = false,
): CoinGains {
    val assets = held.map { it.asset }.toSet()
    val heldAssets = held.filter { it.amount.atomicUnits.sign != 0 }.map { it.asset }
    val uncertain = view == null || view.missingTreatments.isNotEmpty() || view.invalidTreatments.isNotEmpty()

    fun total(values: List<Rational?>): Rational? =
        if (uncertain || values.any { it == null }) null else values.filterNotNull().fold(Rational.ZERO) { a, b -> a + b }
    val lots =
        view
            ?.report
            ?.lots
            .orEmpty()
            .filter { it.asset in assets }
    val valuations =
        view
            ?.report
            ?.valuations
            .orEmpty()
            .filter { it.lot.asset in assets }
    val basis = if (reportedBalanceDifference || heldAssets.any { a -> lots.none { it.asset == a } }) null else total(lots.map { it.basis })
    val unrealized =
        if (reportedBalanceDifference || heldAssets.any { a -> valuations.none { it.lot.asset == a } }) {
            null
        } else {
            total(valuations.map { it.unrealizedGain })
        }
    val realized =
        total(
            view
                ?.report
                ?.disposals
                .orEmpty()
                .filter { it.asset in assets }
                .map { it.gain },
        )
    return CoinGains(basis, unrealized, realized)
}

/** The coin page's gains and cost basis metrics for [held]; see [coinGains]. */
internal fun coinAccountingMetrics(
    view: AccountingView?,
    held: List<AssetValuation>,
    reportedBalanceDifference: Boolean = false,
): List<ModelMetric> {
    val coin = coinGains(view, held, reportedBalanceDifference)
    val quote = view?.report?.quoteAsset

    fun figure(
        value: Rational?,
        signed: Boolean = true,
    ): String =
        if (value == null || quote == null) {
            "—"
        } else if (signed) {
            signedMoney(value, quote)
        } else {
            value.asMoney(quote)
        }
    return listOf(
        ModelMetric("Total Gains", figure(coin.total)),
        ModelMetric("Total Cost Basis", figure(coin.basis, signed = false)),
        ModelMetric("Unrealized Gain", figure(coin.unrealized)),
        ModelMetric("Realized Gain", figure(coin.realized)),
    )
}

/**
 * A holding row's unrealized gain and its share of the cost basis, as "+$1.00" and "+5.00%"; "—" when unknown, so
 * deposits and withdrawals never read as gains.
 */
internal fun holdingGain(
    view: AccountingView?,
    asset: AssetValuation,
    reportedBalanceDifference: Boolean,
): Triple<String, String, io.valroot.ui.model.ModelChangeTone> {
    val quote = view?.report?.quoteAsset
    val coin = coinGains(view, listOf(asset), reportedBalanceDifference)
    val gain = coin.unrealized
    if (gain == null || quote == null) return Triple("—", "—", io.valroot.ui.model.ModelChangeTone.NEUTRAL)
    val basis = coin.basis
    val percent =
        if (basis == null || basis <= Rational.ZERO) {
            "—"
        } else {
            val ratio = gain / basis * Rational.of("100")
            val text = ratio.displayAmount()
            (if (ratio > Rational.ZERO && text.trimStart('0', '.').isNotEmpty()) "+$text" else text) + "%"
        }
    return Triple(signedMoney(gain, quote), percent, tone(gain))
}
