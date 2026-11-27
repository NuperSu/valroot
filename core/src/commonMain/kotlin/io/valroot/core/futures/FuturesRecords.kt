package io.valroot.core.futures

import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.model.ExactDecimal

/** The contract family a record belongs to; Hyperliquid perps are scoped by perp DEX ([perpDex]). */
object FuturesProduct {
    const val LINEAR = "linear"
    const val INVERSE = "inverse"
    const val DATED = "dated"

    /** Hyperliquid perps of one perp DEX; the first DEX has an empty name. */
    fun perpDex(name: String) = "perp:$name"
}

/** A position's side: hedge-mode legs are [LONG] and [SHORT]; one-way positions are [BOTH]. */
enum class FuturesSide { LONG, SHORT, BOTH }

/** What a cash record is: a settled change of the futures balance. */
enum class FuturesCashKind { REALIZED, FUNDING, FEE, REBATE, LIQUIDATION, DELIVERY, TRANSFER, OTHER }

/** The record tables of the futures store. */
enum class FuturesRecordKind { FILL, ORDER, CASH, CLOSED }

/**
 * One futures record of an exchange account. [key] is the provider's identity for it within [product] (a trade or
 * order ID, or a digest of its content numbered by occurrence), so the same record from an API read and a file matches.
 * [raw] keeps the evidence as read: the API JSON or the file's cells.
 */
sealed interface FuturesRecord {
    val venue: ExchangeKind
    val product: String
    val instrument: String
    val key: String
    val atMillis: Long
    val raw: String
    val kind: FuturesRecordKind
}

/** One execution. [realized] and [fee] are as the provider states them; null when the source does not say. */
data class FuturesFill(
    override val venue: ExchangeKind,
    override val product: String,
    override val instrument: String,
    override val key: String,
    override val atMillis: Long,
    val direction: String,
    val side: FuturesSide?,
    val price: ExactDecimal?,
    val size: ExactDecimal?,
    val realized: ExactDecimal? = null,
    val fee: ExactDecimal? = null,
    val feeAsset: String? = null,
    val orderId: String? = null,
    override val raw: String,
) : FuturesRecord {
    override val kind get() = FuturesRecordKind.FILL
}

/** An order: working when [working], otherwise from order history. */
data class FuturesOrder(
    override val venue: ExchangeKind,
    override val product: String,
    override val instrument: String,
    override val key: String,
    override val atMillis: Long,
    val orderId: String,
    val direction: String,
    val type: String,
    val status: String,
    val price: ExactDecimal?,
    val size: ExactDecimal?,
    val filled: ExactDecimal?,
    val working: Boolean,
    override val raw: String,
) : FuturesRecord {
    override val kind get() = FuturesRecordKind.ORDER
}

/**
 * A settled cash change in [asset]. Only ledger records ([ledger]: account logs, funding, fees and results the venue
 * settled) count in P&L totals. [origin] names the report or API stream the record came from; when two origins describe
 * the same change, it counts once (see [FuturesService.pnl]).
 */
data class FuturesCash(
    override val venue: ExchangeKind,
    override val product: String,
    override val instrument: String,
    override val key: String,
    override val atMillis: Long,
    val cashKind: FuturesCashKind,
    val asset: String,
    val amount: ExactDecimal,
    val ledger: Boolean,
    val label: String,
    override val raw: String,
    val origin: String = "",
) : FuturesRecord {
    override val kind get() = FuturesRecordKind.CASH
}

/** A closed position as the venue reports it; [realized] uses the venue's own definition. */
data class FuturesClosedPosition(
    override val venue: ExchangeKind,
    override val product: String,
    override val instrument: String,
    override val key: String,
    override val atMillis: Long,
    val side: FuturesSide?,
    val size: ExactDecimal?,
    val entry: ExactDecimal?,
    val exit: ExactDecimal?,
    val realized: ExactDecimal?,
    val fee: ExactDecimal?,
    val asset: String?,
    val origin: String = "",
    override val raw: String,
) : FuturesRecord {
    override val kind get() = FuturesRecordKind.CLOSED
}

/** An open position at a snapshot. Missing values are null, never zero. */
data class FuturesPosition(
    val product: String,
    val instrument: String,
    val side: FuturesSide,
    val size: ExactDecimal,
    val entry: ExactDecimal?,
    val mark: ExactDecimal?,
    val notional: ExactDecimal?,
    val unrealized: ExactDecimal?,
    val leverage: String?,
    val liquidation: ExactDecimal?,
    val margin: ExactDecimal?,
    val asset: String?,
)

/**
 * Positions, working orders and equity at [takenAtMillis]. A [complete] snapshot lists everything open, so an empty
 * one means nothing is open; a partial one lists what was read.
 */
data class FuturesSnapshot(
    val venue: ExchangeKind,
    val takenAtMillis: Long,
    val complete: Boolean,
    val equity: Map<String, ExactDecimal>,
    val positions: List<FuturesPosition>,
    val orders: List<FuturesOrder>,
)

/** How far a stream reaches: read in full, stopped at the venue's retention, missing records, refused, or still reading. */
enum class FuturesCoverageState { COMPLETE, READING, RETENTION, GAP, REFUSED }

/** Coverage stream names shared by the venue reads that save them and the view that names them. */
object FuturesStreams {
    /** Prefix, before a category, of Bybit's recent orders: closed orders without fills it lists for a week. */
    const val BYBIT_RECENT_ORDERS = "bybit-recent-orders-"

    /** Prefix, before a category, of Bybit's cancelled and rejected orders without fills, which it lists for a day. */
    const val BYBIT_CANCELLED_ORDERS = "bybit-cancelled-orders-"
}

/** What one source (`api` or `file:<batch>`) holds of one stream, from [fromMillis] to [toMillis]. */
data class FuturesCoverage(
    val stream: String,
    val source: String,
    val fromMillis: Long?,
    val toMillis: Long?,
    val state: FuturesCoverageState,
    val note: String = "",
)

/** Evidence sources: an API read, or an import batch. */
object FuturesSource {
    const val API = "api"

    fun file(batch: String) = "file:$batch"

    fun isFile(source: String) = source.startsWith("file:")
}
