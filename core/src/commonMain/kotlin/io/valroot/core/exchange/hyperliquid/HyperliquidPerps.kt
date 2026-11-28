package io.valroot.core.exchange.hyperliquid

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.RefreshCancelled
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.ExchangeRow
import io.valroot.core.exchange.RequestBudget
import io.valroot.core.exchange.StreamEndReason
import io.valroot.core.exchange.hyperliquid.Hyperliquid.text
import io.valroot.core.futures.FuturesCash
import io.valroot.core.futures.FuturesCashKind
import io.valroot.core.futures.FuturesCoverage
import io.valroot.core.futures.FuturesCoverageState
import io.valroot.core.futures.FuturesFill
import io.valroot.core.futures.FuturesOrder
import io.valroot.core.futures.FuturesPosition
import io.valroot.core.futures.FuturesProduct
import io.valroot.core.futures.FuturesRecord
import io.valroot.core.futures.FuturesSide
import io.valroot.core.futures.FuturesSnapshot
import io.valroot.core.futures.FuturesSource
import io.valroot.core.model.AccountId
import io.valroot.core.model.ExactDecimal
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlin.coroutines.cancellation.CancellationException

/** Hyperliquid perpetuals as futures records: positions, fills with their results and fees, funding and orders. */
internal object HyperliquidPerps {
    /** The stream of funding payments, read forward like the ledger. */
    const val FUNDING = "perp-funding"

    /** Perps settle in USDC on the first perp DEX. */
    const val SETTLEMENT = "USDC"

    private val ZERO = ExactDecimal.parse("0")

    /** Spot markets are named `BASE/QUOTE` or `@<index>`; perps never are. */
    fun isSpot(coin: String) = coin.startsWith("@") || '/' in coin

    /** A perp DEX's markets are named `dex:COIN`; the first DEX's have no prefix. */
    fun product(coin: String) = FuturesProduct.perpDex(coin.substringBefore(':', ""))

    /** Open positions and account value from a `clearinghouseState` answer; positions without a size are skipped. */
    fun snapshot(
        payload: String,
        atMillis: Long,
        orders: List<FuturesOrder>,
    ): FuturesSnapshot {
        val root = Hyperliquid.body(payload) as JsonObject
        val value = (root["marginSummary"] as? JsonObject)?.text("accountValue")?.takeIf { it.isNotBlank() }
        val positions =
            (root["assetPositions"] as? JsonArray).orEmpty().mapNotNull { element ->
                val p = (element as? JsonObject)?.get("position") as? JsonObject ?: return@mapNotNull null
                val size = p.decimal("szi")?.takeIf { it.coefficient.sign != 0 } ?: return@mapNotNull null
                val coin = p.text("coin")
                val leverage = p["leverage"] as? JsonObject
                FuturesPosition(
                    product(coin),
                    coin,
                    if (size.coefficient.sign > 0) FuturesSide.LONG else FuturesSide.SHORT,
                    abs(size),
                    p.decimal("entryPx"),
                    null,
                    p.decimal("positionValue"),
                    p.decimal("unrealizedPnl"),
                    leverage?.let { "${it.text("value")}x ${it.text("type")}".trim() },
                    p.decimal("liquidationPx"),
                    p.decimal("marginUsed"),
                    SETTLEMENT,
                )
            }
        return FuturesSnapshot(
            ExchangeKind.HYPERLIQUID,
            atMillis,
            complete = true,
            equity = value?.let { mapOf(SETTLEMENT to Hyperliquid.decimal(it)) }.orEmpty(),
            positions = positions,
            orders = orders,
        )
    }

    /** A perp fill, and the closed profit or loss and fee it settled as cash records of the account's ledger. */
    fun records(fill: HyperliquidFill): List<FuturesRecord> {
        val o = Hyperliquid.row(fill.raw)
        val direction = o.text("dir").ifBlank { if (fill.buy) "Buy" else "Sell" }
        val closed = o.decimal("closedPnl")
        val product = product(fill.coin)
        val side =
            when {
                "Long" in direction -> FuturesSide.LONG
                "Short" in direction -> FuturesSide.SHORT
                else -> null
            }
        val feeAsset = fill.feeToken.ifBlank { SETTLEMENT }
        val records =
            mutableListOf<FuturesRecord>(
                FuturesFill(
                    ExchangeKind.HYPERLIQUID,
                    product,
                    fill.coin,
                    fill.key,
                    fill.atMillis,
                    direction,
                    side,
                    fill.px,
                    fill.sz,
                    closed,
                    fill.fee,
                    feeAsset,
                    o.text("oid").ifBlank { null },
                    fill.raw,
                ),
            )
        if (closed != null && closed.coefficient.sign != 0) {
            records += cash(product, fill, "${fill.key}:pnl", FuturesCashKind.REALIZED, SETTLEMENT, closed, "Closed profit or loss")
        }
        if (fill.fee.coefficient.sign != 0) {
            val kind = if (fill.fee.coefficient.sign > 0) FuturesCashKind.FEE else FuturesCashKind.REBATE
            records += cash(product, fill, "${fill.key}:fee", kind, feeAsset, ZERO - fill.fee, "Trading fee")
        }
        return records
    }

    private fun cash(
        product: String,
        fill: HyperliquidFill,
        key: String,
        kind: FuturesCashKind,
        asset: String,
        amount: ExactDecimal,
        label: String,
    ) = FuturesCash(ExchangeKind.HYPERLIQUID, product, fill.coin, key, fill.atMillis, kind, asset, amount, true, label, fill.raw)

    /** Funding payments from a `userFunding` answer, oldest first. */
    fun funding(payload: String): List<FuturesCash> =
        (Hyperliquid.body(payload) as JsonArray).mapNotNull { element ->
            val o = element.jsonObject
            val delta = o["delta"] as? JsonObject ?: return@mapNotNull null
            val amount = delta.decimal("usdc") ?: return@mapNotNull null
            val coin = delta.text("coin")
            val at = o.text("time").toLong()
            FuturesCash(
                ExchangeKind.HYPERLIQUID,
                product(coin),
                coin,
                "funding:$coin:$at",
                at,
                FuturesCashKind.FUNDING,
                SETTLEMENT,
                amount,
                true,
                "Funding",
                o.toString(),
            )
        }

    /** How many entries an order list holds, spot and perp orders and each status change alike. */
    fun entries(payload: String): Int = (Hyperliquid.body(payload) as JsonArray).size

    /**
     * Perp orders from `frontendOpenOrders` (working) or `historicalOrders`. The history lists an order once per status
     * change, newest first, and an order filled at once has its opening and fill at the same time; each order keeps its
     * latest status, a final one over `open` at the same time.
     */
    fun orders(
        payload: String,
        working: Boolean,
    ): List<FuturesOrder> {
        val orders = parsed(payload, working)
        if (working) return orders
        return orders.groupBy { it.key }.values.map { changes -> changes.maxWith(compareBy({ it.atMillis }, { it.status != "open" })) }
    }

    private fun parsed(
        payload: String,
        working: Boolean,
    ): List<FuturesOrder> =
        (Hyperliquid.body(payload) as JsonArray).mapNotNull { element ->
            val entry = element.jsonObject
            val order = if (working) entry else entry["order"] as? JsonObject ?: return@mapNotNull null
            val coin = order.text("coin")
            if (coin.isBlank() || isSpot(coin)) return@mapNotNull null
            val oid = order.text("oid")
            val original = order.decimal("origSz")
            val left = order.decimal("sz")
            FuturesOrder(
                ExchangeKind.HYPERLIQUID,
                product(coin),
                coin,
                "order:$oid",
                (if (working) null else entry.text("statusTimestamp").toLongOrNull()) ?: order.text("timestamp").toLongOrNull() ?: 0L,
                oid,
                if (order.text("side") == "B") "Buy" else "Sell",
                order.text("orderType").ifBlank { "Limit" },
                if (working) "open" else entry.text("status"),
                order.decimal("limitPx"),
                original ?: left,
                if (original != null && left != null) original - left else null,
                working,
                entry.toString(),
            )
        }

    private fun JsonObject.decimal(name: String): ExactDecimal? = text(name).takeIf { it.isNotBlank() }?.let(Hyperliquid::decimal)

    private fun abs(value: ExactDecimal) = if (value.coefficient.sign < 0) ZERO - value else value
}

/**
 * One refresh's perp reads for an account: fills seen by the fills stream, working orders with the positions already
 * read, order history, funding, and a one-time read of perp fills from before perps were kept.
 *
 * Order and funding reads fail on their own: a failure is recorded next to the positions and history already saved,
 * which stay.
 */
internal class HyperliquidPerpSync(
    private val app: PortfolioApplication,
    private val account: AccountId,
    private val uid: String,
    private val budget: RequestBudget<HyperliquidRequest>,
    private val now: Long,
) {
    /** Saves the perp fills of a page the fills stream read: as futures records, and as the account's records. */
    fun saveFills(fills: List<HyperliquidFill>) {
        val perps = fills.filterNot { HyperliquidPerps.isSpot(it.coin) }
        if (perps.isEmpty()) return
        app.futures.save(account, FuturesSource.API, perps.flatMap(HyperliquidPerps::records))
        app.exchanges.saveRows(
            ExchangeKind.HYPERLIQUID,
            account,
            uid,
            perps.map { ExchangeRow(HyperliquidDecoder.PERP_FILLS, it.key, it.atMillis, it.raw, "") },
            HyperliquidDecoder.VERSION,
        )
    }

    /**
     * Notes, on the first refresh that keeps perps, how far the fills stream had already read; those fills are read again
     * once by [backfill] for their perp fills.
     */
    fun prepareBackfill() {
        val cursors = app.exchanges.cursors(account)
        if (SINCE in cursors && ROWS in cursors) return
        val through = cursors[FILLS_THROUGH]?.toLongOrNull() ?: 0L
        // Perp fills and funding read before they were kept as the account's records are read again, once.
        val updates = mutableMapOf(SINCE to through.toString(), ROWS to "1", FUNDING_THROUGH to "")
        if (through > 0) updates[BACKFILL_TO] = through.toString()
        updates[BACKFILL_FROM] = ""
        app.exchanges.saveStreamEndAndCursors(account, null, updates)
    }

    /**
     * Reads working orders (with the positions of [statePayload]), order history, funding ([funding] reads that stream
     * and returns whether it finished) and any pending backfill. Returns whether everything was read.
     */
    fun run(
        statePayload: String,
        funding: () -> Boolean,
    ): Boolean {
        val previous =
            app.futures
                .snapshots(listOf(account))
                .firstOrNull { it.source == FuturesSource.API }
                ?.snapshot
        if (budget.spent) {
            // Positions were read with the balances; orders and history wait for the next refresh.
            app.futures.saveSnapshot(account, FuturesSource.API, HyperliquidPerps.snapshot(statePayload, now, previous?.orders.orEmpty()))
            return false
        }
        var failure: String? = null
        val working =
            guarded("Working orders") { HyperliquidPerps.orders(budget.send(Hyperliquid.openOrders(uid)), working = true) }
                .onFailure { failure = it }
                .getOrNull() ?: previous?.orders.orEmpty()
        app.futures.saveSnapshot(account, FuturesSource.API, HyperliquidPerps.snapshot(statePayload, now, working))
        failure?.let { app.futures.saveSnapshotFailure(account, FuturesSource.API, now, it) }

        guarded(
            "Order history",
        ) { budget.send(Hyperliquid.historicalOrders(uid)).let { it to HyperliquidPerps.orders(it, working = false) } }
            .onSuccess { (payload, orders) ->
                app.futures.save(account, FuturesSource.API, orders)
                val full = HyperliquidPerps.entries(payload) >= Hyperliquid.ORDER_RETENTION
                app.futures.saveCoverage(
                    account,
                    FuturesCoverage(
                        ORDERS,
                        FuturesSource.API,
                        orders.minOfOrNull { it.atMillis },
                        now,
                        if (full) FuturesCoverageState.RETENTION else FuturesCoverageState.COMPLETE,
                        if (full) "${ExchangeKind.HYPERLIQUID.label} lists only an account's most recent orders" else "",
                    ),
                )
            }.onFailure { coverageFailure(ORDERS, it) }

        val fundingDone =
            guarded("Funding") { funding() }
                .onFailure { coverageFailure(HyperliquidPerps.FUNDING, it) }
                .getOrNull()
        if (fundingDone != null) streamCoverage(HyperliquidPerps.FUNDING, fundingDone, retention = false)

        // A failed backfill keeps its failure as the fills' coverage until a later refresh reads them.
        val backfilled =
            guarded("Earlier perp fills") { backfill() }
                .onFailure { coverageFailure(HyperliquidDecoder.FILLS, it) }
                .getOrNull()
        if (backfilled != null) streamCoverage(HyperliquidDecoder.FILLS, backfilled, retention = true)
        return fundingDone == true && backfilled == true
    }

    /** Reads perp fills up to where the fills stream stood when perps started being kept; true once none are left. */
    private fun backfill(): Boolean {
        val cursors = app.exchanges.cursors(account)
        val to = cursors[BACKFILL_TO]?.toLongOrNull() ?: return true
        var from = cursors[BACKFILL_FROM]?.toLongOrNull() ?: 0L
        while (from <= to) {
            if (budget.spent) return false
            val fills = Hyperliquid.parseFills(budget.send(Hyperliquid.fills(uid, from, to)))
            val last = fills.lastOrNull()?.atMillis
            val next =
                when {
                    fills.size < Hyperliquid.SATURATED || last == null -> to + 1
                    fills.first().atMillis == last -> last + 1
                    else -> last
                }
            saveFills(if (next == last) fills.filter { it.atMillis < last } else fills)
            app.exchanges.saveCursor(account, BACKFILL_FROM, next.toString())
            from = next
        }
        app.exchanges.clearCursor(account, BACKFILL_FROM)
        app.exchanges.clearCursor(account, BACKFILL_TO)
        return true
    }

    /** What the API holds of [stream]: from its first record to where reading stopped, and why it stops there. */
    private fun streamCoverage(
        stream: String,
        done: Boolean,
        retention: Boolean,
    ) {
        val state = app.exchanges.streams(account)[stream]
        val end =
            app.exchanges
                .streamEnds(account)
                .values
                .firstOrNull { it.stream == stream && it.reason == StreamEndReason.GAP }
        val coverageState =
            when {
                retention && end != null -> FuturesCoverageState.RETENTION
                !done || state?.complete != true -> FuturesCoverageState.READING
                else -> FuturesCoverageState.COMPLETE
            }
        app.futures.saveCoverage(
            account,
            FuturesCoverage(stream, FuturesSource.API, state?.fromMillis, state?.toMillis, coverageState, end?.message.orEmpty()),
        )
    }

    private fun coverageFailure(
        stream: String,
        message: String,
    ) {
        val saved =
            app.futures.coverage(listOf(account)).map { it.second }.firstOrNull {
                it.stream == stream &&
                    it.source == FuturesSource.API
            }
        app.futures.saveCoverage(
            account,
            FuturesCoverage(stream, FuturesSource.API, saved?.fromMillis, saved?.toMillis, FuturesCoverageState.GAP, message),
        )
    }

    /** Runs [read]; a failure other than cancellation becomes its message, prefixed with what was being read. */
    private fun <T> guarded(
        what: String,
        read: () -> T,
    ): Result<T, String> =
        try {
            Result.Ok(read())
        } catch (e: CancellationException) {
            throw e
        } catch (e: RefreshCancelled) {
            throw e
        } catch (e: Exception) {
            Result.Failed("$what could not be read: ${e.message ?: "unknown error"}")
        }

    private sealed interface Result<out T, out E> {
        data class Ok<T>(
            val value: T,
        ) : Result<T, Nothing>

        data class Failed<E>(
            val error: E,
        ) : Result<Nothing, E>

        fun getOrNull(): T? = (this as? Ok)?.value

        fun onSuccess(block: (T) -> Unit): Result<T, E> = also { if (it is Ok) block(it.value) }

        fun onFailure(block: (E) -> Unit): Result<T, E> = also { if (it is Failed) block(it.error) }
    }

    companion object {
        const val ORDERS = "perp-orders"
        private val FILLS_THROUGH = "hyperliquid:${HyperliquidDecoder.FILLS}:through"
        const val SINCE = "hyperliquid:perp-fills:since"
        const val BACKFILL_TO = "hyperliquid:perp-fills:backfill-to"
        const val BACKFILL_FROM = "hyperliquid:perp-fills:backfill-from"

        /** Set once perp fills and funding are kept as the account's records too. */
        const val ROWS = "hyperliquid:perp-rows"
        private val FUNDING_THROUGH = "hyperliquid:${HyperliquidPerps.FUNDING}:through"
    }
}
