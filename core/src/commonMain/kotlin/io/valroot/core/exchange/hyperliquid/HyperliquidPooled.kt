package io.valroot.core.exchange.hyperliquid

import io.valroot.core.exchange.ExchangePooledPeriod
import io.valroot.core.exchange.ExchangeRow
import io.valroot.core.exchange.ExchangeSnapshot
import io.valroot.core.exchange.hyperliquid.Hyperliquid.text
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.MovementRole
import io.valroot.core.model.ActivityId
import io.valroot.core.model.ExactDecimal

/**
 * The perp side of an account Hyperliquid reports as pooled (a unified or portfolio-margin account), whose spot balance
 * holds its perp collateral: USDC arriving in or leaving its perp balance, and its perp results and funding, change that
 * spot balance from when the account pooled.
 *
 * Refreshes save the observed periods of pooled mode. For the first snapshot of an already pooled account, history
 * before that observation can locate the start: the first perp record after its last spot↔perp transfer and after its
 * separate perp balance emptied. Later mode changes use the time of observation.
 */
internal object HyperliquidPooled {
    const val DAY_MILLIS = 86_400_000L

    /** Key prefix of a pooled account's activity holding one UTC day's funding in one period; [fundingKey] completes it. */
    const val FUNDING_DAY = "pooled:${HyperliquidPerps.FUNDING}:"

    /** Key prefix of a pooled account's perp fill result. */
    const val FILL = "pooled:${HyperliquidDecoder.PERP_FILLS}:"

    /** The date of [day] (days since 1970), and the period after a tilde from the second recorded period on. */
    fun fundingKey(
        day: Long,
        period: Int,
    ): String =
        FUNDING_DAY +
            kotlin.time.Instant
                .fromEpochMilliseconds(day * DAY_MILLIS)
                .toString()
                .take(10) + if (period == 0) "" else "~$period"

    /** A separate perp balance of at most this much USDC counts as emptied (funding leaves dust finer than a cent). */
    private val EMPTIED = ExactDecimal.parse("0.01")
    private val ZERO = ExactDecimal.parse("0")

    /** A perp-side record: what it does to spot once pooled, and to the separate perp balance before. */
    internal data class Event(
        val row: ExchangeRow,
        val atMillis: Long,
        val kind: ActivityKind,
        val movements: List<Triple<String, ExactDecimal, MovementRole>>,
        /** Change to the separate perp balance in USDC. */
        val perp: ExactDecimal,
        /** A spot↔perp transfer, which only a standard account makes. */
        val standardOnly: Boolean = false,
        /** Index of the pooled period the record falls in. */
        val period: Int = 0,
    )

    internal class FundingDay(
        val key: String,
        val events: List<Event>,
    ) {
        val lastPayment get() = events.last().atMillis
        val total get() = events.fold(ZERO) { sum, event -> sum + event.perp }
    }

    fun fundingDays(events: List<Event>): List<FundingDay> =
        events
            .filter { it.row.stream == HyperliquidPerps.FUNDING }
            .groupBy { it.period to it.atMillis.floorDiv(DAY_MILLIS) }
            .map { (periodAndDay, payments) -> FundingDay(fundingKey(periodAndDay.second, periodAndDay.first), payments) }

    /** The pooled periods as of [mode]'s observation at [now]. An unknown mode leaves the periods as recorded. */
    fun periods(
        previous: ExchangeSnapshot?,
        mode: HyperliquidMode,
        now: Long,
    ): List<ExchangePooledPeriod>? {
        val saved = previous?.let(::periodsIn)
        if (mode == HyperliquidMode.UNKNOWN) return saved
        if (saved == null) return if (mode.pooled) listOf(ExchangePooledPeriod(now, inferStart = true)) else emptyList()
        val last = saved.lastOrNull()
        val open = last != null && last.untilMillis == null
        if (open == mode.pooled) return saved
        val boundary = maxOf(now, last?.untilMillis ?: last?.fromMillis ?: now)
        return if (mode.pooled) {
            saved + ExchangePooledPeriod(boundary)
        } else {
            saved.dropLast(1) + requireNotNull(last).copy(untilMillis = boundary)
        }
    }

    /** Older snapshots can still identify a first pooled or standard observation by the wallet. */
    fun periodsIn(snapshot: ExchangeSnapshot): List<ExchangePooledPeriod>? =
        snapshot.pooledPeriods ?: when {
            snapshot.balances.any { it.wallet == HyperliquidDecoder.WALLET_POOLED } ->
                listOf(ExchangePooledPeriod(snapshot.atMillis, inferStart = true))
            snapshot.balances.any { it.wallet == HyperliquidDecoder.WALLET_SPOT } -> emptyList()
            else -> null
        }

    /** The perp records of [rows] that change [address]'s spot balance in [periods], oldest first. */
    fun pooled(
        rows: List<ExchangeRow>,
        address: String,
        periods: List<ExchangePooledPeriod>,
    ): List<Event> {
        val events =
            rows
                .mapNotNull { event(it, address) }
                .sortedWith(EVENT_ORDER)
        val bounds = bounds(events, periods)
        return events.mapNotNull { event ->
            val period = bounds.indexOfFirst { (from, until) -> event.atMillis >= from && (until == null || event.atMillis < until) }
            event.copy(period = period).takeIf { !event.standardOnly && event.movements.isNotEmpty() && period >= 0 }
        }
    }

    fun resolvedPeriods(
        rows: List<ExchangeRow>,
        address: String,
        periods: List<ExchangePooledPeriod>,
    ): List<Pair<Long, Long?>> = bounds(rows.mapNotNull { event(it, address) }.sortedWith(EVENT_ORDER), periods)

    private fun bounds(
        events: List<Event>,
        periods: List<ExchangePooledPeriod>,
    ): List<Pair<Long, Long?>> =
        periods.map { period ->
            val start =
                if (period.inferStart) {
                    inferredStart(events.takeWhile { it.atMillis <= period.fromMillis }) ?: period.fromMillis
                } else {
                    period.fromMillis
                }
            start to period.untilMillis
        }

    private val EVENT_ORDER = compareBy<Event>({ it.atMillis }, { it.row.stream }, { it.row.key })

    private fun inferredStart(events: List<Event>): Long? {
        val lastStandard = events.lastOrNull { it.standardOnly }?.atMillis
        var perp = ZERO
        for (event in events) {
            if (!event.standardOnly && (lastStandard == null || event.atMillis > lastStandard) && magnitude(perp) <= EMPTIED) {
                return event.atMillis
            }
            perp += event.perp
        }
        return null
    }

    private fun event(
        row: ExchangeRow,
        address: String,
    ): Event? =
        when (row.stream) {
            HyperliquidDecoder.PERP_FILLS -> fill(row)
            HyperliquidPerps.FUNDING -> funding(row)
            HyperliquidDecoder.LEDGER -> ledger(row, address)
            else -> null
        }

    /** A perp fill's closed result, and its fee. */
    private fun fill(row: ExchangeRow): Event? {
        val o = Hyperliquid.row(row.payload)
        val result = decimal(o.text("closedPnl")) ?: ZERO
        val fee = decimal(o.text("fee")) ?: ZERO
        val feeToken = o.text("feeToken").ifBlank { HyperliquidDecoder.USDC }
        val moves = mutableListOf<Triple<String, ExactDecimal, MovementRole>>()
        if (result.coefficient.sign != 0) moves += Triple(HyperliquidDecoder.USDC, result, MovementRole.TRANSFER)
        when {
            fee.coefficient.sign > 0 -> moves += Triple(feeToken, negate(fee), MovementRole.FEE)
            fee.coefficient.sign < 0 -> moves += Triple(feeToken, negate(fee), MovementRole.REWARD)
        }
        return Event(row, row.atMillis, ActivityKind.OTHER, moves, usdc(moves))
    }

    private fun funding(row: ExchangeRow): Event? {
        val delta = Hyperliquid.row(row.payload)["delta"] as? kotlinx.serialization.json.JsonObject ?: return null
        val amount = decimal(delta.text("usdc")) ?: return null
        val moves = listOf(Triple(HyperliquidDecoder.USDC, amount, MovementRole.TRANSFER))
        return Event(row, row.atMillis, ActivityKind.OTHER, moves, amount)
    }

    private fun ledger(
        row: ExchangeRow,
        address: String,
    ): Event? {
        val entry = Hyperliquid.parseLedger("[${row.payload}]").single()
        val d = entry.delta

        fun amount(key: String) = decimal(d.text(key))
        val usdc = HyperliquidDecoder.USDC
        return when (entry.type) {
            "deposit" -> {
                val value = amount("usdc") ?: return null
                Event(row, entry.atMillis, ActivityKind.TRANSFER, listOf(Triple(usdc, value, MovementRole.TRANSFER)), value)
            }
            "withdraw" -> {
                val value = amount("usdc") ?: return null
                val fee = amount("fee") ?: ZERO
                val moves =
                    listOf(Triple(usdc, negate(value), MovementRole.TRANSFER), Triple(usdc, negate(fee), MovementRole.FEE))
                        .filter { it.second.coefficient.sign != 0 }
                Event(row, entry.atMillis, ActivityKind.TRANSFER, moves, usdc(moves))
            }
            "accountClassTransfer" -> {
                val value = amount("usdc") ?: return null
                val toPerp = d.text("toPerp") == "true"
                Event(row, entry.atMillis, ActivityKind.TRANSFER, emptyList(), if (toPerp) value else negate(value), standardOnly = true)
            }
            "send" -> {
                val token = d.text("token").ifBlank { return null }
                val value = amount("amount") ?: return null
                val fromMine = d.text("user").lowercase() == address
                val toMine = d.text("destination").lowercase() == address
                val fromPerp = fromMine && d.text("sourceDex") != "spot"
                val toPerp = toMine && d.text("destinationDex") != "spot"
                val fromSpot = fromMine && !fromPerp
                val toSpot = toMine && !toPerp
                when {
                    // Between the account's own spot and perp balances: a spot↔perp transfer.
                    fromSpot && toPerp ->
                        Event(
                            row,
                            entry.atMillis,
                            ActivityKind.TRANSFER,
                            emptyList(),
                            usdcOf(token, value),
                            standardOnly = true,
                        )
                    fromPerp && toSpot ->
                        Event(
                            row,
                            entry.atMillis,
                            ActivityKind.TRANSFER,
                            emptyList(),
                            negate(usdcOf(token, value)),
                            standardOnly = true,
                        )
                    // The principal stays within the account. Only the sender's fees leave it.
                    fromPerp && toPerp -> {
                        val fees = HyperliquidDecoder.senderFees(d)
                        Event(row, entry.atMillis, ActivityKind.TRANSFER, fees, usdc(fees))
                    }
                    toPerp -> {
                        val moves = listOf(Triple(token, value, MovementRole.TRANSFER))
                        Event(row, entry.atMillis, ActivityKind.TRANSFER, moves, usdc(moves))
                    }
                    fromPerp -> {
                        val moves =
                            listOf(Triple(token, negate(value), MovementRole.TRANSFER)).filter { value.coefficient.sign != 0 } +
                                HyperliquidDecoder.senderFees(d)
                        Event(row, entry.atMillis, ActivityKind.TRANSFER, moves, usdc(moves))
                    }
                    else -> null
                }
            }
            else -> null
        }
    }

    private fun usdc(moves: List<Triple<String, ExactDecimal, MovementRole>>) =
        moves.filter { it.first == HyperliquidDecoder.USDC }.fold(ZERO) { sum, it -> sum + it.second }

    private fun usdcOf(
        token: String,
        value: ExactDecimal,
    ) = if (token == HyperliquidDecoder.USDC) value else ZERO

    private fun decimal(text: String) = text.takeIf { it.isNotBlank() }?.let { runCatching { Hyperliquid.decimal(it) }.getOrNull() }

    private fun negate(value: ExactDecimal) = ExactDecimal(-value.coefficient, value.scale)

    private fun magnitude(value: ExactDecimal) = if (value.coefficient.sign < 0) negate(value) else value
}

/** What a pooled HyperCore account's perp-side activity records in spot USDC. */
enum class HyperliquidPerpActivity {
    /** A perp fill's closed result and fee. */
    RESULT,

    /** One UTC day's funding payments. */
    FUNDING,
    ;

    companion object {
        /** The perp-side record an activity ID names, or null for any other activity. */
        fun of(id: ActivityId): HyperliquidPerpActivity? {
            val prefix = "${io.valroot.core.exchange.ExchangeKind.HYPERLIQUID.id}:"
            if (!id.value.startsWith(prefix)) return null
            // Hyperliquid activity IDs are hyperliquid:<address>:<key>.
            val key = id.value.removePrefix(prefix).substringAfter(':', "")
            return when {
                key.startsWith(HyperliquidPooled.FUNDING_DAY) -> FUNDING
                key.startsWith(HyperliquidPooled.FILL) -> RESULT
                else -> null
            }
        }
    }
}
