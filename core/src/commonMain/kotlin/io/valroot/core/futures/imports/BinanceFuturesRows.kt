package io.valroot.core.futures.imports

import io.valroot.core.futures.FuturesCash
import io.valroot.core.futures.FuturesCashKind
import io.valroot.core.futures.FuturesProduct
import io.valroot.core.futures.FuturesRecord

/**
 * Binance transaction statement rows of a futures wallet (`USDⓈ-M Futures`, `COIN-M Futures`) as the futures ledger:
 * realized results, funding, fees, rebates, liquidation and delivery settlements and transfers. Binance's own
 * operation name is kept as the record's label; an operation Valroot does not know is shown as other.
 */
internal object BinanceFuturesRows {
    val readers: Map<String, (FuturesCells) -> List<FuturesRecord>> = mapOf("binance.statement" to ::statement)

    private fun statement(c: FuturesCells): List<FuturesRecord> {
        val wallet = c.text("Account")
        if (!wallet.contains("futures", ignoreCase = true)) return emptyList()
        val at = c.time("Time") ?: return emptyList()
        val change = c.decimal("Change") ?: return emptyList()
        val operation = c.text("Operation")
        val inverse = wallet.contains("coin", ignoreCase = true) || wallet.contains("CM ", ignoreCase = false)
        return listOf(
            FuturesCash(
                c.venue,
                if (inverse) FuturesProduct.INVERSE else FuturesProduct.LINEAR,
                "",
                c.rowKey,
                at,
                kind(operation),
                c.text("Coin"),
                change,
                true,
                operation,
                c.raw,
                c.report.id,
            ),
        )
    }

    /** What a futures wallet operation is, by Binance's wording. */
    fun kind(operation: String): FuturesCashKind {
        val text = operation.lowercase()
        return when {
            "funding" in text -> FuturesCashKind.FUNDING
            "realize" in text || "profit" in text -> FuturesCashKind.REALIZED
            "rebate" in text || "kickback" in text || "referral" in text -> FuturesCashKind.REBATE
            "liquidation" in text || "insurance" in text -> FuturesCashKind.LIQUIDATION
            "delivery" in text || "settlement" in text -> FuturesCashKind.DELIVERY
            "transfer" in text -> FuturesCashKind.TRANSFER
            "fee" in text || "commission" in text -> FuturesCashKind.FEE
            else -> FuturesCashKind.OTHER
        }
    }
}
