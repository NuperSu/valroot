package io.valroot.core.exchange.hyperliquid

import io.valroot.core.exchange.ExchangeRow
import io.valroot.core.exchange.hyperliquid.Hyperliquid.text
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.MovementRole
import io.valroot.core.model.ExactDecimal

/**
 * The perp side of an account Hyperliquid reports as pooled (a unified or portfolio-margin account), whose spot balance
 * holds its perp collateral: USDC arriving in or leaving its perp balance, and its perp results and funding, change that
 * spot balance from when the account pooled.
 *
 * Hyperliquid tells only the account's mode now, so the records say when it pooled. Before, a standard account keeps a
 * separate perp balance: bridge deposits and withdrawals, transfers with others, spot↔perp transfers, perp results and
 * funding change it, and only spot↔perp transfers reach spot. Those transfers exist only in standard mode, so the account
 * pooled after the last of them, once its separate perp balance had emptied: from the first perp record after that, every
 * perp record changes spot. An account whose perp balance never emptied after its last spot↔perp transfer stays as
 * recorded.
 */
internal object HyperliquidPooled {
    /** A separate perp balance of at most this much USDC counts as emptied (funding leaves dust finer than a cent). */
    private val EMPTIED = ExactDecimal.parse("0.01")
    private val ZERO = ExactDecimal.parse("0")

    /** A perp-side record: what it does to spot once pooled, and to the separate perp balance before. */
    internal class Event(
        val row: ExchangeRow,
        val atMillis: Long,
        val kind: ActivityKind,
        val movements: List<Triple<String, ExactDecimal, MovementRole>>,
        /** Change to the separate perp balance in USDC. */
        val perp: ExactDecimal,
        /** A spot↔perp transfer, which only a standard account makes. */
        val standardOnly: Boolean = false,
    )

    /** The perp records of [rows] that change [address]'s spot balance because the account pooled, oldest first. */
    fun pooled(
        rows: List<ExchangeRow>,
        address: String,
    ): List<Event> {
        val events =
            rows
                .mapNotNull { event(it, address) }
                .sortedWith(compareBy({ it.atMillis }, { it.row.stream }, { it.row.key }))
        val lastStandard = events.lastOrNull { it.standardOnly }?.atMillis
        var perp = ZERO
        val start =
            events.indexOfFirst { event ->
                val begins =
                    !event.standardOnly &&
                        (lastStandard == null || event.atMillis > lastStandard) &&
                        magnitude(perp) <= EMPTIED
                if (!begins) perp += event.perp
                begins
            }
        return if (start < 0) emptyList() else events.drop(start).filter { !it.standardOnly && it.movements.isNotEmpty() }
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
                    // Between two of its perp balances: nothing leaves the account.
                    fromPerp && toPerp -> null
                    toPerp -> {
                        val moves = listOf(Triple(token, value, MovementRole.TRANSFER))
                        Event(row, entry.atMillis, ActivityKind.TRANSFER, moves, usdc(moves))
                    }
                    fromPerp -> {
                        val fee = amount("fee") ?: ZERO
                        val feeToken = d.text("feeToken").ifBlank { usdc }
                        val moves =
                            listOf(Triple(token, negate(value), MovementRole.TRANSFER), Triple(feeToken, negate(fee), MovementRole.FEE))
                                .filter { it.second.coefficient.sign != 0 }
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
