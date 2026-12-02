package io.valroot.core.futures.imports

import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.imports.ImportValues
import io.valroot.core.futures.FuturesCash
import io.valroot.core.futures.FuturesCashKind
import io.valroot.core.futures.FuturesClosedPosition
import io.valroot.core.futures.FuturesFill
import io.valroot.core.futures.FuturesRecord
import io.valroot.core.futures.imports.FuturesImports.ZERO
import io.valroot.core.futures.imports.FuturesImports.negate
import io.valroot.core.futures.imports.FuturesImports.plain
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.parseBounded
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** One entry of a Bybit account log, from an export row or an API answer. */
internal data class BybitLogLine(
    val type: String,
    val product: String,
    val contract: String,
    val currency: String,
    val atMillis: Long,
    val quantity: ExactDecimal?,
    val change: ExactDecimal?,
    val cashFlow: ExactDecimal,
    val fee: ExactDecimal,
    val funding: ExactDecimal,
    val tradeId: String,
    val orderId: String,
    val direction: String,
    val side: io.valroot.core.futures.FuturesSide?,
    val price: ExactDecimal?,
    val occurrence: Int,
    val raw: String,
    val origin: String,
)

/**
 * Bybit derivatives reports. The account logs (the derivatives transaction log and the derivative rows of the Unified
 * account log) are the futures ledger: a trade's closed result and fee, funding, transfers, liquidation and delivery.
 * Trade histories add fills; closed P&L reports add closed positions.
 */
internal object BybitFuturesRows {
    private const val LOG = "bybit.derivatives.0"
    private const val COPY = "bybit.derivatives.1"
    private val CLOSED = setOf("bybit.derivatives.2", "bybit.derivatives.4")
    private val FILLS = setOf("bybit.derivatives.3", "bybit.derivatives.5")
    private val UNIFIED = setOf("bybit.unified", "bybit.unified.legacy")

    val readers: Map<String, (FuturesCells) -> List<FuturesRecord>> =
        mapOf(LOG to ::log, COPY to ::closed) +
            UNIFIED.associateWith { { c: FuturesCells -> log(c) } } +
            CLOSED.associateWith { { c: FuturesCells -> closed(c) } } +
            FILLS.associateWith { { c: FuturesCells -> fill(c) } }

    /**
     * The identity of a log entry without its repeat number: its trade ID when it has one, else its type, contract,
     * currency, second, quantity and change, and the size of its cash flow, fee and funding (whose signs the API and the
     * export may write differently). An API read of the same log gives the same identities, so the two match.
     */
    fun logIdentity(line: BybitLogLine): String =
        if (line.tradeId.isNotBlank() && line.tradeId != "--") {
            "trade:${line.tradeId}"
        } else {
            val prefix = "log:${line.type.uppercase()}:${line.contract}:${line.currency.uppercase()}:${line.atMillis / 1000}:"
            (listOf(line.quantity, line.change) + listOf(line.cashFlow, line.fee, line.funding).map(::size))
                .joinToString(":", prefix) { plain(it) }
        }

    private fun size(value: ExactDecimal) = if (value.coefficient.sign < 0) negate(value) else value

    /** Absolute trade quantity when the saved evidence supplies one, including API and export payloads. */
    fun tradeQuantity(record: FuturesCash): String? {
        if (record.venue != ExchangeKind.BYBIT || record.raw.isBlank() && !record.key.startsWith("log:TRADE:")) return null
        val row =
            try {
                Json.parseBounded(record.raw) as? JsonObject
            } catch (_: IllegalArgumentException) {
                null
            }

        fun cell(name: String) = (row?.get(name) as? JsonPrimitive)?.contentOrNull

        val tradeKey = record.key.startsWith("log:TRADE:")
        val type = cell("type") ?: cell("Type")
        if (!tradeKey && !type.equals("TRADE", ignoreCase = true)) return null
        val saved = cell("qty") ?: cell("Quantity")
        val keyed = if (tradeKey) record.key.split(':', limit = 7).getOrNull(5) else null
        val text = saved.orEmpty().trim().ifBlank { keyed.orEmpty() }
        val quantity =
            try {
                ImportValues.optionalDecimal(text.replace(",", ""), "trade quantity")
            } catch (_: IllegalArgumentException) {
                return null
            }
        return quantity?.takeIf { it.coefficient.sign != 0 }?.let { plain(size(it)) }
    }

    /** How a report writes signs: a paid fee as negative (the Unified log exports), funding received as negative. */
    private class Signs(
        val paidFeeNegative: Boolean,
        val receivedFundingNegative: Boolean,
    )

    /**
     * Each export's signs, as its rows add up: the Unified log exports write a paid fee as negative, the older
     * derivatives log writes funding received as negative. The API writes neither.
     */
    private val SIGNS =
        mapOf(
            "bybit.unified" to Signs(paidFeeNegative = true, receivedFundingNegative = false),
            "bybit.unified.legacy" to Signs(paidFeeNegative = true, receivedFundingNegative = false),
            LOG to Signs(paidFeeNegative = false, receivedFundingNegative = true),
        )

    /**
     * Log types that are rebates: a trading fee refunded, and bonus claimed or reclaimed after expiring, as the API
     * and the older derivatives log name them.
     */
    private val REBATES = setOf("FEE_REFUND", "BONUS", "BONUS_RECOLLECT", "BONUS_CLAIMED", "BONUS_RECYCLE")

    /** The key of a log entry: its identity, numbered when earlier entries of the same log had the same one. */
    private fun logKey(line: BybitLogLine): String {
        val identity = logIdentity(line)
        return if (identity.startsWith("log:") && line.occurrence > 0) "$identity:${line.occurrence}" else identity
    }

    /** The coin a contract settles in: its dollar quote, USDC for `…PERP`, else its base coin (inverse contracts). */
    fun settlement(contract: String): String {
        val name = contract.uppercase().substringBefore('-')
        return when {
            name.endsWith("USDT") -> "USDT"
            name.endsWith("USDC") || name.endsWith("PERP") -> "USDC"
            else -> name.substringBefore("USD").ifEmpty { "USD" }
        }
    }

    /** A log type in Bybit's API form: `TRANSFER_IN` for the older logs' `transferIn`. */
    private fun typeName(text: String) = text.replace(Regex("([a-z0-9])([A-Z])"), "$1_$2").uppercase()

    private fun log(c: FuturesCells): List<FuturesRecord> {
        val type = typeName(c.text("Type"))
        if (c.report.id in UNIFIED && c.text("Action") in setOf("", "--") && type !in setOf("SETTLEMENT", "LIQUIDATION", "FUNDING")) {
            return emptyList()
        }
        val at = c.time(c.first("Time(UTC)", "Time")) ?: return emptyList()
        val contract = c.text("Contract").takeUnless { it == "--" }.orEmpty()
        // The older derivatives log leaves the currency of inverse contracts blank.
        val currency = c.text("Currency").ifBlank { if (contract.isBlank()) "" else settlement(contract) }
        val line =
            BybitLogLine(
                type,
                FuturesImports.product(currency),
                contract,
                currency,
                at,
                c.decimal("Quantity"),
                c.decimal("Change"),
                c.decimal("Cash Flow") ?: ZERO,
                c.decimal("Fee Paid") ?: ZERO,
                c.decimal("Funding") ?: ZERO,
                if (c.has("Trade ID")) c.text("Trade ID") else "",
                c.text("Order ID"),
                listOf(c.text("Direction"), c.text("Action")).filter { it.isNotBlank() && it != "--" }.joinToString(" "),
                FuturesImports.side(c.text("Action")),
                c.decimal("Filled Price"),
                0,
                c.raw,
                c.report.id,
            )
        return logRecords(line.copy(occurrence = c.occurrenceOf(logIdentity(line))))
    }

    /**
     * One account log entry as futures records: a trade's fill with its closed result and fee, funding, or another
     * settled change. Bybit's change is the cash flow less the fee paid, with funding received added, but its reports
     * write signs differently ([SIGNS]). The fee's and then the funding's sign are the ones that add up to the entry's
     * change; when the change is missing or both signs fit, the report's own.
     */
    fun logRecords(line: BybitLogLine): List<FuturesRecord> {
        val key = logKey(line)

        fun cash(
            suffix: String,
            kind: FuturesCashKind,
            amount: ExactDecimal,
            label: String,
        ) = FuturesCash(
            ExchangeKind.BYBIT,
            line.product,
            line.contract,
            "$key:$suffix",
            line.atMillis,
            kind,
            line.currency,
            amount,
            true,
            label,
            line.raw,
            line.origin,
        )
        val cashFlow = line.cashFlow
        val funding = line.funding
        val change = line.change

        val signs = SIGNS[line.origin] ?: Signs(paidFeeNegative = false, receivedFundingNegative = false)

        /** [written] as the report means it: itself or negated, by which [fits] the change, else by the report's [negative]. */
        fun resolve(
            written: ExactDecimal,
            negative: Boolean,
            fits: (ExactDecimal) -> Boolean,
        ): ExactDecimal {
            val other = negate(written)
            return when {
                written.coefficient.sign == 0 -> written
                fits(written) && !fits(other) -> written
                fits(other) && !fits(written) -> other
                negative -> other
                else -> written
            }
        }

        fun adds(
            fee: ExactDecimal,
            received: ExactDecimal,
        ) = change != null && change.compareTo(cashFlow - fee + received) == 0
        val fee = resolve(line.fee, signs.paidFeeNegative) { adds(it, funding) || adds(it, negate(funding)) }
        val fundingCash = resolve(funding, signs.receivedFundingNegative) { adds(fee, it) }
        val records = mutableListOf<FuturesRecord>()
        when (line.type) {
            "TRADE" -> {
                records +=
                    FuturesFill(
                        ExchangeKind.BYBIT,
                        line.product,
                        line.contract,
                        key,
                        line.atMillis,
                        line.direction,
                        line.side,
                        line.price,
                        line.quantity,
                        cashFlow,
                        fee,
                        line.currency,
                        line.orderId.ifBlank { null },
                        line.raw,
                    )
                if (cashFlow.coefficient.sign != 0) records += cash("pnl", FuturesCashKind.REALIZED, cashFlow, "Closed profit or loss")
                if (fee.coefficient.sign != 0) {
                    val kind = if (fee.coefficient.sign > 0) FuturesCashKind.FEE else FuturesCashKind.REBATE
                    records += cash("fee", kind, negate(fee), "Trading fee")
                }
                if (funding.coefficient.sign != 0) records += cash("funding", FuturesCashKind.FUNDING, fundingCash, "Funding")
            }
            "SETTLEMENT", "FUNDING" ->
                records +=
                    cash("funding", FuturesCashKind.FUNDING, if (funding.coefficient.sign != 0) fundingCash else change ?: ZERO, "Funding")
            else -> {
                val kind =
                    when {
                        // Bonus transfers move bonus between wallets; they are not bonus received.
                        "TRANSFER" in line.type || line.type in setOf("WITHDRAW", "DEPOSIT") -> FuturesCashKind.TRANSFER
                        line.type in setOf("LIQUIDATION", "ADL", "AUTO_DELEVERAGING") -> FuturesCashKind.LIQUIDATION
                        line.type == "DELIVERY" -> FuturesCashKind.DELIVERY
                        line.type in REBATES -> FuturesCashKind.REBATE
                        else -> FuturesCashKind.OTHER
                    }
                val amount = change ?: cashFlow
                if (amount.coefficient.sign != 0) records += cash("cash", kind, amount, line.type.lowercase().replace('_', ' '))
            }
        }
        return records
    }

    private fun fill(c: FuturesCells): List<FuturesRecord> {
        val contract = c.text(c.first("Contracts", "contracts"))
        val at = c.time("Transaction Time(UTC+0)") ?: return emptyList()
        val id = c.text("Transaction ID")
        val settlement = settlement(contract)
        return listOf(
            FuturesFill(
                ExchangeKind.BYBIT,
                FuturesImports.product(settlement),
                contract,
                if (id.isNotBlank() && id != "--") "trade:$id" else c.rowKey,
                at,
                c.text("Direction"),
                FuturesImports.side(c.text("Direction")),
                c.decimal("Filled Price"),
                c.decimal("Filled Qty"),
                null,
                c.decimal("Fees Paid"),
                settlement,
                c.text(c.first("Order No", "Order No.")).ifBlank { null },
                c.raw,
            ),
        )
    }

    private fun closed(c: FuturesCells): List<FuturesRecord> {
        val copy = c.report.id == COPY
        val contract = c.text(c.first("Contracts", "Positions"))
        val at = c.time(c.first("Trade Time(UTC+0)", "Filled/Settlement Time(UTC+0)", "Closed On")) ?: return emptyList()
        val order = c.text(c.first("Order No", "Order No."))
        val settlement = settlement(contract.substringBefore(' '))
        return listOf(
            FuturesClosedPosition(
                ExchangeKind.BYBIT,
                FuturesImports.product(settlement),
                contract,
                if (order.isNotBlank() && order != "--") "closed:$order:${c.occurrenceOf("closed:$order")}" else c.rowKey,
                at,
                FuturesImports.side(c.text(c.first("Closing Direction", "Trade Type", "Positions"))),
                c.decimal("Qty"),
                c.decimal("Entry Price"),
                c.decimal(c.first("Exit Price", "Filled Price", "Closing Price")),
                c.decimal(c.first("Closed P&L", "Realized P&L")),
                if (copy) c.decimal("Fees") else null,
                settlement,
                if (copy) "copy trading" else "",
                c.raw,
            ),
        )
    }
}
