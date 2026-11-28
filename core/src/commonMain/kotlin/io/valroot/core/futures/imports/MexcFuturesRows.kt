package io.valroot.core.futures.imports

import io.valroot.core.futures.FuturesCash
import io.valroot.core.futures.FuturesCashKind
import io.valroot.core.futures.FuturesClosedPosition
import io.valroot.core.futures.FuturesFill
import io.valroot.core.futures.FuturesOrder
import io.valroot.core.futures.FuturesRecord
import io.valroot.core.futures.imports.FuturesImports.negate
import io.valroot.core.model.ExactDecimal

/**
 * MEXC futures reports. The funds log (`capital`) and the futures rows of a balance statement are the futures ledger;
 * trades add fills, orders add order history, and position, event, grid and copy-trading reports add closed positions.
 * MEXC names no trade or order IDs in these reports, so rows are identified by their content.
 */
internal object MexcFuturesRows {
    val readers: Map<String, (FuturesCells) -> List<FuturesRecord>> =
        mapOf(
            "mexc.futures.capital" to ::capital,
            "mexc.statement" to ::statement,
            "mexc.futures.trades" to ::trade,
            "mexc.futures.orders" to ::order,
            "mexc.futures.positions.utc3" to ::position,
            "mexc.futures.positions.utc4" to ::position,
            "mexc.futures.events" to { c -> closed(c, "Futures", "Closing Time(UTC+04:00)", "event") },
            "mexc.futures.grid" to { c -> closed(c, "Trading Pair", "Stop Time", "grid bot") },
            "mexc.futures.copy" to { c -> closed(c, "futures", "close_time(UTC+04:00)", "copy trading") },
        )

    /** A futures pair (`BTC_USDT`) and the coin it settles in: its dollar quote, or its base coin when inverse. */
    private fun settlement(pair: String): String {
        val parts = pair.uppercase().split('_', '/', '-').filter { it.isNotBlank() }
        val quote = parts.getOrNull(1) ?: return "USDT"
        return if (quote == "USD") parts[0] else quote
    }

    /** What a funds log or statement operation is, by MEXC's wording. */
    fun kind(operation: String): FuturesCashKind {
        val text = operation.lowercase()
        return when {
            "funding" in text -> FuturesCashKind.FUNDING
            "pnl" in text || "profit" in text || "close_position" in text -> FuturesCashKind.REALIZED
            "liquidat" in text -> FuturesCashKind.LIQUIDATION
            "rebate" in text || "bonus" in text || "kickback" in text -> FuturesCashKind.REBATE
            "transfer" in text -> FuturesCashKind.TRANSFER
            "fee" in text -> FuturesCashKind.FEE
            "delivery" in text || "settle" in text -> FuturesCashKind.DELIVERY
            else -> FuturesCashKind.OTHER
        }
    }

    private val OUTFLOWS = setOf("outflow", "out", "expense", "expenditure", "pay", "paid", "deduction")

    private fun cash(
        c: FuturesCells,
        at: Long,
        pair: String,
        coin: String,
        operation: String,
        amount: ExactDecimal,
    ) = FuturesCash(
        c.venue,
        FuturesImports.product(if (pair.isBlank()) coin else settlement(pair)),
        pair,
        c.rowKey,
        at,
        kind(operation),
        coin,
        amount,
        true,
        operation,
        c.raw,
        c.report.id,
    )

    private fun capital(c: FuturesCells): List<FuturesRecord> {
        val at = c.time("Time(UTC+04:00)") ?: return emptyList()
        val amount = c.decimal("Amount") ?: return emptyList()
        val out = c.text("Fund Flow Type").lowercase() in OUTFLOWS
        val signed = if (out && amount.coefficient.sign > 0) negate(amount) else amount
        return listOf(cash(c, at, c.text("Futures Trading Pair"), c.text("Crypto"), c.text("Fund Type"), signed))
    }

    private fun statement(c: FuturesCells): List<FuturesRecord> {
        val at = c.time("Creation Time(UTC+04:00)") ?: return emptyList()
        val quantity = c.decimal("Quantity") ?: return emptyList()
        val magnitude = if (quantity.coefficient.sign < 0) negate(quantity) else quantity
        val signed = if (c.text("Direction").lowercase() in OUTFLOWS) negate(magnitude) else magnitude
        return listOf(cash(c, at, "", c.text("Crypto"), c.text("Transaction Type"), signed))
    }

    private fun trade(c: FuturesCells): List<FuturesRecord> {
        val at = c.time("Time(UTC+04:00)") ?: return emptyList()
        val pair = c.text("Futures Trading Pair")
        val settlement = settlement(pair)
        return listOf(
            FuturesFill(
                c.venue,
                FuturesImports.product(settlement),
                pair,
                c.rowKey,
                at,
                c.text("Direction"),
                FuturesImports.side(c.text("Direction")),
                c.decimal("Filled Price"),
                c.decimal("Filled Qty (Crypto)") ?: c.decimal("Filled Qty (Cont.)"),
                c.decimal("Closing PNL"),
                c.decimal("Trading Fee"),
                c.text("Fee-payment Crypto").ifBlank { settlement },
                null,
                c.raw,
            ),
        )
    }

    private fun order(c: FuturesCells): List<FuturesRecord> {
        val at = c.time("Time(UTC+04:00)") ?: return emptyList()
        val pair = c.text("Futures Trading Pair")
        return listOf(
            FuturesOrder(
                c.venue,
                FuturesImports.product(settlement(pair)),
                pair,
                c.rowKey,
                at,
                "",
                c.text("Direction"),
                c.text("Order Type"),
                c.text("Status"),
                c.decimal("Order Price"),
                c.decimal("Order Qty (Crypto)") ?: c.decimal("Order Qty (Cont.)"),
                c.decimal("Filled Qty (Crypto)") ?: c.decimal("Filled Qty (Cont.)"),
                false,
                c.raw,
            ),
        )
    }

    private fun position(c: FuturesCells): List<FuturesRecord> {
        val open = c.first("Open Time(UTC+03:00)", "Open Time(UTC+04:00)")
        val at = c.time("Close Time") ?: c.time(open) ?: return emptyList()
        val pair = c.text("Futures")
        val settlement = settlement(pair)
        return listOf(
            FuturesClosedPosition(
                c.venue,
                FuturesImports.product(settlement),
                pair,
                c.rowKey,
                at,
                FuturesImports.side(c.text("Direction")),
                c.decimal("Closing Qty (Cont.)"),
                c.decimal("Avg Entry Price"),
                c.decimal("Avg Close Price"),
                c.decimal("Realized PNL"),
                c.decimal("Fee"),
                settlement,
                "",
                c.raw,
            ),
        )
    }

    private fun closed(
        c: FuturesCells,
        pairColumn: String,
        timeColumn: String,
        origin: String,
    ): List<FuturesRecord> {
        val at = c.time(timeColumn) ?: return emptyList()
        val pair = c.text(pairColumn)
        val settlement = settlement(pair)
        return listOf(
            FuturesClosedPosition(
                c.venue,
                FuturesImports.product(settlement),
                pair,
                c.rowKey,
                at,
                FuturesImports.side(c.text(c.first("Direction", "open_type"))),
                c.decimal(c.first("Quantity", "vol(Cont)")),
                c.decimal(c.first("Entry Price", "deal_avg_price")),
                c.decimal(c.first("Close Price", "close_avg_price")),
                c.decimal(c.first("PNL", "Total PNL", "Position Profit/Loss(USDT)")),
                if (c.has("fee")) c.decimal("fee") else null,
                settlement,
                origin,
                c.raw,
            ),
        )
    }
}
