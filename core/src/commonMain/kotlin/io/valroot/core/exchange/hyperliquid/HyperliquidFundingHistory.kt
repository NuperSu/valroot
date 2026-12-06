package io.valroot.core.exchange.hyperliquid

import io.valroot.core.application.AppContext
import io.valroot.core.exchange.ExchangeAssets
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.holdings.BalanceKey
import io.valroot.core.holdings.TimedBalanceChange
import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.Rounding

/** Retimes accepted daily funding for the equity chart using the original settlement records. */
internal class HyperliquidFundingHistory(
    private val context: AppContext,
) {
    fun adjustments(
        times: List<Long>,
        selected: Set<AccountId>,
        effective: (ActivityId) -> Activity?,
    ): Sequence<TimedBalanceChange> {
        if (times.isEmpty()) return emptySequence()
        val samples = times.distinct().sorted()
        val kind = ExchangeKind.HYPERLIQUID
        val targets =
            context.app.exchanges
                .targets(kind)
                .filter { it.first in selected }
        if (targets.isEmpty()) return emptySequence()
        val coin =
            context.exchangeCoins
                .coins(kind.id)[HyperliquidDecoder.USDC]
                ?.first
                .orEmpty()
        val asset =
            if (coin.isEmpty() || coin.startsWith(":")) {
                ExchangeAssets.unlisted(kind.id, HyperliquidDecoder.USDC)
            } else {
                ExchangeAssets.asset(coin)
            }
        val decimals = context.market.metadataAt(asset, Long.MAX_VALUE)?.decimals ?: return emptySequence()
        return sequence {
            for ((account, address) in targets) {
                val snapshot = context.exchangeSync.snapshot(account)?.first ?: continue
                val periods = HyperliquidPooled.periodsIn(snapshot).orEmpty()
                if (periods.isEmpty()) continue
                val key = BalanceKey(account, asset)
                val events = HyperliquidPooled.pooled(context.exchangeSync.rows(account), address, periods)
                for (day in HyperliquidPooled.fundingDays(events)) {
                    val sampleIndex = samples.binarySearch(day.events.first().atMillis).let { if (it < 0) -it - 1 else it }
                    val firstAffectedSample = samples.getOrNull(sampleIndex) ?: continue
                    if (firstAffectedSample >= day.lastPayment) continue
                    val activity = effective(ActivityId("${kind.id}:$address:${day.key}"))
                    val total = day.total
                    val amount = total.rescale(decimals, Rounding.DOWN)
                    if (amount.compareTo(total) != 0 || !matches(activity, day, key, amount.coefficient)) continue
                    var cumulative = ExactDecimal.parse("0")
                    var units = ExactInteger.ZERO
                    for (payment in day.events) {
                        cumulative += payment.perp
                        val next = cumulative.rescale(decimals, Rounding.DOWN).coefficient
                        if (next != units) yield(TimedBalanceChange(payment.atMillis, key, next - units))
                        units = next
                    }
                    if (units.sign != 0) yield(TimedBalanceChange(day.lastPayment, key, -units))
                }
            }
        }
    }

    private fun matches(
        activity: Activity?,
        day: HyperliquidPooled.FundingDay,
        key: BalanceKey,
        units: ExactInteger,
    ): Boolean {
        // A net-zero day has no ledger movement, but settlements can affect intraday equity.
        if (units.sign == 0) return activity == null || activity.status == ActivityStatus.SUPERSEDED
        if (activity?.status != ActivityStatus.CONFIRMED || activity.occurredAtEpochMillis != day.lastPayment) return false
        val movement = activity.movements.singleOrNull() ?: return false
        val sources = activity.sources.mapTo(mutableSetOf()) { it.value }
        return movement.accountId == key.account &&
            movement.amount == AtomicAmount(key.asset, units) &&
            day.events.all { it.row.source in sources }
    }
}
