package io.valroot.ui

import androidx.compose.ui.graphics.Color
import io.valroot.core.application.AccountingView
import io.valroot.core.application.ActivityInsights
import io.valroot.core.application.AnalyticsSnapshot
import io.valroot.core.application.HistoryPoint
import io.valroot.core.application.MoneyWeightedReturn
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.application.ReturnStatus
import io.valroot.core.market.PriceStatus
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.Rational
import io.valroot.ui.model.ChartData
import io.valroot.ui.model.ModelChangeTone
import io.valroot.ui.model.ModelFeeRow
import io.valroot.ui.model.ModelGainRow
import io.valroot.ui.model.ModelInsightsState
import io.valroot.ui.model.ModelMetric
import io.valroot.ui.model.ModelReturnState
import io.valroot.ui.model.ModelSlice

/** Calculations behind Insights for one range, once loaded; a null part failed and is shown as unavailable. */
internal data class InsightsData(
    val performance: MoneyWeightedReturn?,
    val activity: ActivityInsights?,
    val analytics: AnalyticsSnapshot?,
)

private const val UNAVAILABLE_LOWER = "could not be calculated for this period."

private const val SLICES = 6

private fun Rational.signed(currency: AssetId) = signedMoney(this, currency)

private fun ExactDecimal.rational() = Rational.fromDecimal(this)

internal fun returnState(
    result: MoneyWeightedReturn?,
    hidden: Boolean,
    failed: Boolean = false,
): ModelReturnState {
    if (result == null) {
        return ModelReturnState(
            status = if (failed) "The return $UNAVAILABLE_LOWER" else "Calculating…",
            recovery = if (failed) "Review Portfolio history or change the range" else null,
        )
    }
    val currency = result.currency

    fun amount(value: ExactDecimal?) = (value?.let { money(it, currency) } ?: "—").hiddenIf(hidden)
    val rows =
        listOf(
            ModelMetric("Value at start", amount(result.startValue)),
            ModelMetric("Money in", amount(result.contributions)),
            ModelMetric("Money out", amount(result.withdrawals)),
            ModelMetric("Value at end", amount(result.endValue)),
            ModelMetric("Investment gain", (result.gain?.rational()?.signed(currency) ?: "—").hiddenIf(hidden)),
        )
    val leftOut =
        result.leftOutAssets.takeIf { it > 0 }?.let { count ->
            if (count == 1) {
                "The return leaves out 1 asset that lacks a saved price at some point in this period."
            } else {
                "The return leaves out $count assets that lack a saved price at some point in this period."
            }
        }
    val incomplete =
        result.incompleteHistoryAssets.takeIf { it > 0 }?.let { count ->
            "Excludes affected holdings in $count ${if (count == 1) "coin" else "coins"} with incomplete activity history."
        }
    val status =
        when (result.status) {
            ReturnStatus.OK -> leftOut
            ReturnStatus.NO_INVESTMENT ->
                listOfNotNull(
                    if (incomplete == null) "Nothing was invested during this period." else "No measured investment during this period.",
                    leftOut,
                ).joinToString(" ")
            ReturnStatus.MISSING_PRICES -> "No rate: no coin has a saved price at every point this period needs."
            ReturnStatus.NO_UNIQUE_RATE -> listOfNotNull("No single rate fits these deposits and withdrawals.", leftOut).joinToString(" ")
            ReturnStatus.UNVERIFIED_RATE, ReturnStatus.NO_CONVERGENCE ->
                listOfNotNull(
                    "The rate could not be determined for these cash flows.",
                    leftOut,
                ).joinToString(" ")
        }
    val period = result.periodReturn
    return ModelReturnState(
        periodReturn = percentChange(period?.times(100)),
        annualReturn = result.annualReturn?.let { "${percentChange(it * 100)} a year" },
        tone =
            when {
                period == null || period == 0.0 -> ModelChangeTone.NEUTRAL
                period > 0 -> ModelChangeTone.POSITIVE
                else -> ModelChangeTone.NEGATIVE
            },
        rows = if (period != null) rows else emptyList(),
        available = period != null,
        recovery = if (period == null) "Review Portfolio history or change the range" else null,
        status = listOfNotNull(status, incomplete).joinToString(" ").ifEmpty { null },
    )
}

internal fun insightsState(
    data: PortfolioSnapshot,
    chart: List<HistoryPoint>,
    range: String,
    ranges: List<String>,
    portfolio: String,
    insights: InsightsData?,
    accounting: AccountingView?,
    hidden: Boolean,
    worthSelected: String?,
    loading: Boolean,
    historyError: Boolean = false,
    accountingError: Boolean = false,
    /** The loaded history has fewer than two moments, so there is no period to calculate over. */
    shortHistory: Boolean = false,
    /** The coin each linked asset is, so a coin held through several assets is one entry ([coinKey]). */
    coins: Map<AssetId, String> = emptyMap(),
    /** "Hide small holdings" is on: coins worth less than one unit with little realized result fold away. */
    hideSmall: Boolean = false,
    gainRows: List<ModelGainRow>? = null,
): ModelInsightsState {
    val currency = data.currency
    val summary = pricingSummary(data.valuations)

    fun moneyOrHidden(value: ExactDecimal?) = (value?.let { money(it, currency) } ?: "—").hiddenIf(hidden)

    // A coin held through several assets (HYPE on HyperCore and HyperEVM, ETH on several networks) is one slice.
    val shares = coinAllocation(data.valuations, coins)
    val diversity =
        shares
            .take(SLICES)
            .let { top ->
                top.zip(sliceColors(top.map { (coin, _) -> coin.symbol }))
            }.map { (entry, color) ->
                val (coin, share) = entry
                ModelSlice(coin.id, coin.symbol, share.toFloat(), moneyOrHidden(coin.value), color, coin.primary.metadata?.name)
            } +
            listOfNotNull(
                shares.drop(SLICES).takeIf { it.isNotEmpty() }?.let { rest ->
                    ModelSlice("other", "Other", rest.sumOf { it.second }.toFloat(), "", Color.Gray)
                },
            )
    val report = accounting?.takeIf { it.report.quoteAsset == currency }
    val uncertain = report == null || report.missingTreatments.isNotEmpty() || report.invalidTreatments.isNotEmpty()
    val gains = gainRows ?: insightsGainRows(data, accounting, hidden, coins, hideSmall)
    val unpricedHoldings =
        insights
            ?.analytics
            ?.accounts
            .orEmpty()
            .sumOf { account -> account.valuations.count { it.value == null } }
    val location =
        insights
            ?.analytics
            ?.accounts
            .orEmpty()
            .mapNotNull { account ->
                val priced = account.valuations.mapNotNull { it.value }
                if (priced.isEmpty()) null else account to priced.fold(ExactDecimal.parse("0")) { sum, value -> sum + value }
            }.let { accounts ->
                val sum = accounts.sumOf { it.second.toString().toDouble() }
                accounts.sortedByDescending { it.second }.mapNotNull { (account, value) ->
                    if (sum <= 0) {
                        null
                    } else {
                        ModelSlice(
                            account.account.value,
                            account.label,
                            (value.toString().toDouble() / sum).toFloat(),
                            moneyOrHidden(value),
                            identity(account.account.value, account.label, null).color,
                        )
                    }
                }
            }
    val activity = insights?.activity
    // Fees paid in one coin on several networks are one row.
    val fees =
        activity?.fees.orEmpty().groupBy { coinKey(it.asset, coins) }.values.map { paid ->
            val symbol =
                paid.firstNotNullOfOrNull { fee ->
                    data.valuations
                        .find { it.asset == fee.asset }
                        ?.metadata
                        ?.symbol
                }
                    ?: paid.first().asset.value
            // Without every token's precision the amount cannot be shown in whole units.
            val amount =
                paid
                    .takeIf { list -> list.all { it.decimals != null } }
                    ?.map { ExactDecimal(it.atomicUnits, it.decimals!!) }
                    ?.reduce { sum, next -> sum + next }
            val unpriced = paid.sumOf { it.unpriced }
            val value = paid.takeIf { list -> list.all { it.value != null } }?.map { it.value!! }?.reduce { sum, next -> sum + next }
            ModelFeeRow(
                amount?.let { "${quantity(it.coefficient, it.scale)} $symbol".hiddenIf(hidden) } ?: "Unknown $symbol amount",
                if (value == null) "$unpriced unpriced" else moneyOrHidden(value),
            )
        }
    val feesTotal =
        activity?.fees?.takeIf { list -> list.isNotEmpty() && list.all { it.value != null } }?.let { list ->
            moneyOrHidden(list.fold(ExactDecimal.parse("0")) { sum, fee -> sum + fee.value!! })
        }
    // Asset Worth follows the history range: each coin's position value at each sampled time.
    val worthAssets = diversity.filter { it.id != "other" }
    val selectedWorth = worthSelected?.takeIf { id -> worthAssets.any { it.id == id } } ?: worthAssets.firstOrNull()?.id
    val worth =
        selectedWorth?.let { id ->
            // A coin's worth adds up every asset it was held as at each moment, which need not be the assets it is held as
            // now (HYPE moved from HyperCore to HyperEVM).
            val coin = coinKey(AssetId(id), coins)
            val values =
                chart.map { point ->
                    val parts = point.valuations.filter { coinKey(it.asset, coins) == coin }
                    val held = parts.filter { it.amount.atomicUnits.sign != 0 }
                    when {
                        // Sold out at this moment: worth nothing, not unknown.
                        held.isEmpty() -> if (parts.isEmpty()) null else 0.0
                        // A part held without a price is a gap, not a partial sum.
                        held.any { it.priceStatus != PriceStatus.FRESH || it.value == null } -> null
                        else ->
                            held
                                .mapNotNull { it.value }
                                .reduce { sum, next -> sum + next }
                                .toString()
                                .toDoubleOrNull()
                    }
                }
            if (chart.size < 2 || values.all { it == null }) {
                null
            } else {
                val span = chart.last().atMillis - chart.first().atMillis
                ChartData(
                    values,
                    chart.map { it.atMillis },
                    { it.asMoney(currency) },
                    { chartTime(it, span) },
                    hidden,
                )
            }
        }
    return ModelInsightsState(
        balance = (summary.total?.let { money(it, currency) } ?: "—").hiddenIf(hidden),
        portfolio = portfolio,
        range = range,
        ranges = ranges,
        history = portfolioChartData(chart, currency, hidden),
        historyNote =
            listOfNotNull(
                reportedChangeNote(chart, currency, hidden),
                historicalPerpPnlNote(chart),
            ).joinToString(" ").ifEmpty { null },
        performance =
            if (historyError) {
                ModelReturnState(status = "Historical values could not be loaded for this period.", recovery = "Review Portfolio history")
            } else if (shortHistory) {
                ModelReturnState(
                    status = "There is not enough history in this period to calculate a return.",
                    recovery = "View Portfolio history and choose a wider range",
                )
            } else {
                returnState(insights?.performance, hidden, failed = insights != null)
            },
        diversity = diversity,
        diversityNote =
            when (summary.missing) {
                0 -> null
                1 -> "1 holding without a price is not in the total."
                else -> "${summary.missing} holdings without a price are not in the total."
            },
        gains = gains,
        gainsMethod = report?.report?.method?.label,
        gainsNote =
            when {
                report == null && accountingError -> "Cost basis $UNAVAILABLE_LOWER"
                report == null -> "Calculating cost basis…"
                uncertain -> "Some transactions need a classification; affected figures show —."
                data.balances.reportedBalanceDifferences.isNotEmpty() ->
                    "Unrealized gains are unavailable for holdings whose reported balance differs from recorded activity."
                report.estimatedAssets.isNotEmpty() -> ESTIMATED_COST_NOTE
                else -> null
            },
        location = location,
        locationNote =
            when {
                insights != null && insights.analytics == null -> "Account values $UNAVAILABLE_LOWER"
                unpricedHoldings == 1 -> "1 holding without a price is not in these account values."
                unpricedHoldings > 1 -> "$unpricedHoldings holdings without a price are not in these account values."
                else -> null
            },
        accountUse =
            activity?.accounts.orEmpty().map {
                ModelMetric(it.label, "${it.activities} activit${if (it.activities == 1) "y" else "ies"}")
            },
        trades = activity?.trades?.toString() ?: if (insights != null) "Unavailable" else "—",
        tradedAssets = activity?.tradedAssets?.toString() ?: "—",
        fees = fees,
        feesTotal = feesTotal,
        worthAssets = worthAssets,
        worthSelected = selectedWorth,
        worth = worth,
        loading = loading,
    )
}

internal fun insightsGainRows(
    data: PortfolioSnapshot,
    accounting: AccountingView?,
    hidden: Boolean,
    coins: Map<AssetId, String>,
    hideSmall: Boolean,
): List<ModelGainRow> {
    val currency = data.currency
    val report = accounting?.takeIf { it.report.quoteAsset == currency }
    val uncertain = report == null || report.missingTreatments.isNotEmpty() || report.invalidTreatments.isNotEmpty()

    fun total(values: List<Rational?>): Rational? =
        if (uncertain || values.any { it == null }) null else values.filterNotNull().fold(Rational.ZERO) { a, b -> a + b }
    val exchanges = exchangePlaces(data)
    val lotsByAsset =
        report
            ?.report
            ?.valuations
            .orEmpty()
            .groupBy { it.lot.asset }
    val salesByAsset =
        report
            ?.report
            ?.disposals
            .orEmpty()
            .groupBy { it.asset }
    // Hidden tokens stay out, as they do everywhere else.
    val hiddenTokens = data.hiddenAssets.map { it.asset }.toSet()
    val gainAssets =
        (
            data.valuations.filter { it.amount.atomicUnits.sign != 0 }.map { it.asset } +
                report
                    ?.report
                    ?.disposals
                    .orEmpty()
                    .map { it.asset }
                    .filterNot { it in hiddenTokens }
        ).distinct()
    // One row per coin, adding up the gains of every asset it is held or was sold through.
    // Coins still held come first, largest first; sold-out ones follow by the size of their realized result.
    return gainAssets
        .groupBy { coinKey(it, coins) }
        .values
        .mapNotNull { assets ->
            val held = data.valuations.filter { it.asset in assets }
            val group = held.takeIf { it.isNotEmpty() }?.let(::CoinGroup)
            val id = group?.id ?: assets.first().value
            val symbol = group?.symbol ?: assets.first().value
            val unrealized =
                if (data.balances.reportedBalanceDifferences.any { it.asset in assets }) {
                    null
                } else {
                    total(
                        assets.flatMap { lotsByAsset[it].orEmpty() }.map { it.unrealizedGain },
                    )
                }
            val realized =
                total(
                    assets.flatMap { salesByAsset[it].orEmpty() }.map { it.gain },
                )
            // A coin sold off at no gain or loss has nothing to report; an unknown gain still shows as —.
            val soldOut = held.all { it.amount.atomicUnits.sign == 0 }
            if (soldOut && realized?.numerator?.sign == 0) return@mapNotNull null
            val size =
                if (soldOut) {
                    realized?.displayAmount()?.toDoubleOrNull()?.let { kotlin.math.abs(it) } ?: 0.0
                } else {
                    group?.value?.toString()?.toDoubleOrNull() ?: 0.0
                }
            val one = Rational.of("1")
            val worth = group?.value
            val small =
                hideSmall &&
                    !soldOut &&
                    worth != null &&
                    worth.coefficient.sign > 0 &&
                    worth < ExactDecimal.parse("1") &&
                    realized != null &&
                    realized > Rational.ZERO - one &&
                    realized < one
            ModelGainRow(
                id,
                symbol,
                (group?.quantity?.let { quantity(it.coefficient, it.scale) } ?: "—").hiddenIf(hidden),
                (realized?.signed(currency) ?: "—").hiddenIf(hidden),
                (unrealized?.signed(currency) ?: "—").hiddenIf(hidden),
                tone(unrealized),
                closed = soldOut,
                realizedTone = tone(realized),
                place = (held.firstOrNull()?.asset ?: assets.first()).let { holdingPlace(it, exchanges) },
                small = small,
            ) to size
        }.sortedWith(compareBy<Pair<ModelGainRow, Double>> { it.first.closed }.thenByDescending { it.second })
        .map { it.first }
        .let { rows ->
            // Only rows that share a symbol say where they are held.
            val repeated =
                rows
                    .groupingBy { it.asset.uppercase() }
                    .eachCount()
                    .filterValues { it > 1 }
                    .keys
            rows.map { if (it.asset.uppercase() in repeated) it else it.copy(place = null) }
        }
}
