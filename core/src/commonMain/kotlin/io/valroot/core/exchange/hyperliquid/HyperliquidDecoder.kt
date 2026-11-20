package io.valroot.core.exchange.hyperliquid

import io.valroot.core.exchange.ExchangeDecoded
import io.valroot.core.exchange.ExchangeHistory
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.ExchangeLedgerBuilder
import io.valroot.core.exchange.ExchangeRow
import io.valroot.core.exchange.ExchangeSnapshot
import io.valroot.core.exchange.ExchangeStreamState
import io.valroot.core.exchange.FuturesMove
import io.valroot.core.exchange.hyperliquid.Hyperliquid.text
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.MovementRole
import io.valroot.core.model.AccountId
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.SourceRecordId

/**
 * Turns a Hyperliquid account's saved fills and ledger updates into activities of its spot balance:
 *
 * - **Spot fills** are trades of the market's base and quote token; the fee is a movement in the fee token, a rebate
 *   (negative fee) a reward. Perpetual fills are not saved.
 * - **Spot transfers and sends** that debit or credit the address's spot balance are transfers out or in, with the
 *   sender's fee as a fee.
 * - **Spot↔perpetual transfers** (`accountClassTransfer`, or a `send` between the address's own spot and perp
 *   balances) are transfers out of or into spot, and the only records that count as futures flows ([futuresFlows]).
 * - **Staking transfers** of HYPE are transfers out of or into spot; **genesis distributions** are rewards; HYPE paid
 *   in gossip priority auctions is a fee.
 * - Everything else (bridge deposits and withdrawals, vaults, liquidations, USDC moves between perp balances, unknown
 *   types) changes perpetual or pooled balances, so it is kept as a record but moves nothing in spot.
 *
 * **Balance check:** only after a refresh read the whole history of a standard-mode account, with no recorded gap
 * ([ExchangeSnapshot.reconcilable]), is each coin's running balance filled 1 ms before it would fall below zero and the
 * rest brought to Hyperliquid's spot total ([WALLET_SPOT]). Pooled collateral ([WALLET_POOLED]), balances read while
 * the mode is unknown ([WALLET_UNVERIFIED]), partly read history and history with gaps infer nothing.
 */
object HyperliquidDecoder : ExchangeHistory {
    const val VERSION = "hyperliquid-1"
    const val FILLS = "fills"
    const val LEDGER = "ledger"

    /** Snapshot wallet of balances read in standard mode, which describe spot holdings alone. */
    const val WALLET_SPOT = "spot"

    /** Snapshot wallet of collateral pooled with perpetuals (unified and portfolio-margin accounts). */
    const val WALLET_POOLED = "pooled"

    /** Snapshot wallet of balances read while the account's mode is unknown. */
    const val WALLET_UNVERIFIED = "unverified"

    /** HyperCore's quote and fee coin; `accountClassTransfer` moves only USDC. */
    const val USDC = "USDC"

    /** HyperCore's native token, in which `nativeTokenFee` is charged. */
    const val HYPE = "HYPE"

    /** One record's effect on spot: movements as coin, signed amount and role, and the activity kind. */
    internal data class SpotEffect(
        val kind: ActivityKind,
        val movements: List<Triple<String, ExactDecimal, MovementRole>>,
        val futures: FuturesMove? = null,
    )

    override val version: String get() = VERSION

    override fun coins(
        rows: List<ExchangeRow>,
        pairs: Map<String, Pair<String, String>>,
    ): Set<String> =
        rows
            .filterNot(io.valroot.core.exchange.ImportedEvents::owns)
            .flatMap { row ->
                when (row.stream) {
                    FILLS -> {
                        val o = Hyperliquid.row(row.payload)
                        listOfNotNull(pairs[o.text("coin")]?.first, pairs[o.text("coin")]?.second, o.text("feeToken"))
                    }
                    LEDGER -> spotEffect(entry(row), "").movements.map { it.first }
                    else -> emptyList()
                }
            }.filter { it.isNotBlank() }
            .toSet()

    override fun balanceRecord(snapshot: ExchangeSnapshot): String =
        "hyperliquid-balances-1\n" +
            snapshot.held
                .sortedWith(compareBy({ it.wallet }, { it.coin }))
                .joinToString("\n") { "${it.wallet}|${it.coin}|${it.amount}" }

    /** The earliest record of the fills and ledger streams. */
    override fun recordsFrom(
        streams: Map<String, ExchangeStreamState>,
        snapshot: ExchangeSnapshot,
    ): Long? = streams.values.filter { it.stream == FILLS || it.stream == LEDGER }.minOfOrNull { it.fromMillis }

    override fun futuresFlows(
        uid: String,
        rows: List<ExchangeRow>,
    ): List<FuturesMove> =
        rows
            .filter {
                it.stream == LEDGER &&
                    !io.valroot.core.exchange.ImportedEvents
                        .owns(it)
            }.mapNotNull { spotEffect(entry(it), uid).futures }

    override fun decode(
        account: AccountId,
        uid: String,
        rows: List<ExchangeRow>,
        assets: Map<String, AssetId>,
        snapshot: ExchangeSnapshot,
        source: SourceRecordId,
        recordsFrom: Long?,
        decimals: (AssetId) -> Int,
    ): ExchangeDecoded {
        val ledger = ExchangeLedgerBuilder(ExchangeKind.HYPERLIQUID, account, uid, assets, decimals, VERSION)
        val sequences =
            executionOrder(
                rows
                    .filter {
                        it.stream == FILLS &&
                            !io.valroot.core.exchange.ImportedEvents
                                .owns(it)
                    }.map { Hyperliquid.parseFills("[${it.payload}]").single() },
                snapshot.pairs,
            )
        rows.filterNot(io.valroot.core.exchange.ImportedEvents::owns).forEach { row ->
            val sources = setOf(SourceRecordId(row.source))
            when (row.stream) {
                FILLS -> {
                    val fill = Hyperliquid.parseFills("[${row.payload}]").single()
                    val (base, quote) =
                        snapshot.pairs[fill.coin] ?: run {
                            ledger.failures += "Hyperliquid market ${fill.coin} is not listed, so its trade is left out"
                            return@forEach
                        }
                    val notional = fill.px * fill.sz
                    ledger.build("fill:${row.key}", fill.atMillis, sources, sequences[fill.key]) {
                        add(base, if (fill.buy) fill.sz else negate(fill.sz), MovementRole.TRADE_LEG)
                        add(quote, if (fill.buy) negate(notional) else notional, MovementRole.TRADE_LEG)
                        if (fill.feeToken.isNotBlank()) fee(fill.feeToken, fill.fee)
                        ActivityKind.TRADE
                    }
                }
                LEDGER -> {
                    val entry = entry(row)
                    val effect = spotEffect(entry, uid)
                    if (effect.movements.isEmpty()) return@forEach
                    ledger.build("ledger:${row.key}", entry.atMillis, sources) {
                        effect.movements.forEach { (coin, amount, role) -> add(coin, amount, role) }
                        effect.kind
                    }
                }
            }
        }
        io.valroot.core.exchange.ImportedEvents
            .apply(ledger, rows)
        if (snapshot.balancesKnown && snapshot.reconcilable) {
            // Only a complete read of a standard-mode account explains spot balances, so only then are gaps filled and
            // the rest adjusted; otherwise the records stand as they are.
            ledger.settleByRunningBalance(
                snapshot.held.filter { it.wallet == WALLET_SPOT }.associate { it.coin to it.amount },
                source,
                snapshot.atMillis,
                rows.maxOfOrNull { it.atMillis },
            )
        }
        return ledger.result()
    }

    /**
     * The order fills of one moment were executed in, as a sequence key per fill. Fills of one base token (over every
     * market it trades in) each start at the position the one before ended at (`startPosition`; the end subtracts a fee
     * only when it is charged in the base token), so an order is searched in which every fill follows the previous one.
     * The search starts with the fill that begins where the token's previous fill ended, or, before any is known, with
     * the lowest starting position, so a buy and a sale that return to the same position are not replayed backwards.
     * Where no order chains every fill (a position missing, or more fills than the search covers), each next fill is the
     * one that follows the previous where one does, otherwise the lowest numeric trade ID.
     */
    internal fun executionOrder(
        fills: List<HyperliquidFill>,
        pairs: Map<String, Pair<String, String>>,
    ): Map<String, String> {
        val result = mutableMapOf<String, String>()
        val last = mutableMapOf<String, ExactDecimal>()
        fills
            .groupBy { it.atMillis to (pairs[it.coin]?.first ?: it.coin) }
            .entries
            .sortedWith(compareBy({ it.key.first }, { it.key.second }))
            .forEach { (moment, group) ->
                val base = moment.second

                fun end(fill: HyperliquidFill): ExactDecimal? =
                    fill.startPosition?.let { start ->
                        (if (fill.buy) start + fill.sz else start - fill.sz) - (if (fill.feeToken == base) fill.fee else ZERO)
                    }

                fun follows(
                    before: HyperliquidFill,
                    after: HyperliquidFill,
                ): Boolean = after.startPosition != null && end(before)?.compareTo(after.startPosition) == 0
                val ordered = chain(group, last[base], ::follows) ?: greedy(group, ::follows)
                ordered.forEachIndexed { index, fill -> result[fill.key] = "$base:${index.toString().padStart(6, '0')}" }
                end(ordered.last())?.let { last[base] = it }
            }
        return result
    }

    /** An order of [group] in which each fill [follows] the one before, or null when none is found within the search's limit. */
    private fun chain(
        group: List<HyperliquidFill>,
        before: ExactDecimal?,
        follows: (HyperliquidFill, HyperliquidFill) -> Boolean,
    ): List<HyperliquidFill>? {
        if (group.any { it.startPosition == null }) return null
        val candidates =
            group.sortedWith(
                compareBy<HyperliquidFill>(
                    { if (before != null && it.startPosition!!.compareTo(before) == 0) 0 else 1 },
                    { it.startPosition!! },
                    { it.tid.padStart(20, '0') },
                ),
            )
        val used = BooleanArray(candidates.size)
        val path = mutableListOf<HyperliquidFill>()
        var steps = 0

        fun search(): Boolean {
            if (path.size == candidates.size) return true
            if (++steps > CHAIN_SEARCH_STEPS) return false
            candidates.forEachIndexed { index, fill ->
                if (!used[index] && (path.isEmpty() || follows(path.last(), fill))) {
                    used[index] = true
                    path += fill
                    if (search()) return true
                    path.removeAt(path.lastIndex)
                    used[index] = false
                }
            }
            return false
        }
        return if (search()) path.toList() else null
    }

    /** Each next fill is one that [follows] the previous, otherwise the lowest numeric trade ID left. */
    private fun greedy(
        group: List<HyperliquidFill>,
        follows: (HyperliquidFill, HyperliquidFill) -> Boolean,
    ): List<HyperliquidFill> {
        val remaining = group.sortedBy { it.tid.padStart(20, '0') }.toMutableList()
        val ordered = mutableListOf<HyperliquidFill>()
        while (remaining.isNotEmpty()) {
            val next = ordered.lastOrNull()?.let { previous -> remaining.firstOrNull { follows(previous, it) } } ?: remaining.first()
            remaining.remove(next)
            ordered += next
        }
        return ordered
    }

    /** How many steps the search for a chaining order may take for one moment before falling back to [greedy]. */
    private const val CHAIN_SEARCH_STEPS = 100_000

    private val ZERO = ExactDecimal.parse("0")

    private fun entry(row: ExchangeRow): HyperliquidLedgerEntry = Hyperliquid.parseLedger("[${row.payload}]").single()

    /**
     * What one ledger update does to [address]'s spot balance. With an empty [address] only the coins matter, as when
     * listing the coins records move.
     */
    internal fun spotEffect(
        entry: HyperliquidLedgerEntry,
        address: String,
    ): SpotEffect {
        val d = entry.delta
        val none = SpotEffect(ActivityKind.OTHER, emptyList())

        fun amount(key: String) = runCatching { Hyperliquid.decimal(d.text(key)) }.getOrNull()
        val user = d.text("user").lowercase()
        val destination = d.text("destination").lowercase()
        val any = address.isEmpty()
        return when (entry.type) {
            "accountClassTransfer" -> {
                val usdc = amount("usdc") ?: return none
                val toPerp = d.text("toPerp") == "true"
                SpotEffect(
                    ActivityKind.TRANSFER,
                    listOf(Triple(USDC, if (toPerp) negate(usdc) else usdc, MovementRole.TRANSFER)),
                    FuturesMove(USDC, toPerp, magnitude(usdc)),
                )
            }
            "send" -> {
                val token = d.text("token").ifBlank { return none }
                val value = amount("amount") ?: return none
                val fromSpot = d.text("sourceDex") == "spot"
                val toSpot = d.text("destinationDex") == "spot"
                val fromMe = any || user == address
                val toMe = any || destination == address
                val moves = mutableListOf<Triple<String, ExactDecimal, MovementRole>>()
                if (fromMe && fromSpot) moves += Triple(token, negate(value), MovementRole.TRANSFER)
                if (toMe && toSpot) moves += Triple(token, value, MovementRole.TRANSFER)
                if (fromMe && fromSpot) moves += senderFees(d)
                val own = !any && user == address && destination == address && fromSpot != toSpot
                SpotEffect(
                    ActivityKind.TRANSFER,
                    moves.filter { it.second.coefficient.sign != 0 },
                    if (own) FuturesMove(token, fromSpot, magnitude(value)) else null,
                )
            }
            "spotTransfer" -> {
                val token = d.text("token").ifBlank { return none }
                val value = amount("amount") ?: return none
                val fromMe = any || user == address
                val toMe = any || destination == address
                val moves = mutableListOf<Triple<String, ExactDecimal, MovementRole>>()
                if (fromMe) moves += Triple(token, negate(value), MovementRole.TRANSFER)
                if (toMe) moves += Triple(token, value, MovementRole.TRANSFER)
                if (fromMe) moves += senderFees(d)
                SpotEffect(ActivityKind.TRANSFER, moves.filter { it.second.coefficient.sign != 0 })
            }
            "cStakingTransfer" -> {
                val token = d.text("token").ifBlank { return none }
                val value = amount("amount") ?: return none
                val deposit = d.text("isDeposit") == "true"
                SpotEffect(ActivityKind.TRANSFER, listOf(Triple(token, if (deposit) negate(value) else value, MovementRole.TRANSFER)))
            }
            "gossipPriorityGasAuction" -> {
                val token = d.text("token").ifBlank { return none }
                val value = amount("amount") ?: return none
                SpotEffect(ActivityKind.PAYMENT, listOf(Triple(token, negate(value), MovementRole.FEE)))
            }
            "spotGenesis" -> {
                val token = d.text("token").ifBlank { return none }
                val value = amount("amount") ?: return none
                SpotEffect(ActivityKind.REWARD, listOf(Triple(token, value, MovementRole.REWARD)))
            }
            else -> none
        }
    }

    /** The sender's fees of a transfer: `fee` in `feeToken` (USDC when not named) and `nativeTokenFee` in HYPE. */
    private fun senderFees(d: kotlinx.serialization.json.JsonObject): List<Triple<String, ExactDecimal, MovementRole>> =
        listOfNotNull(
            runCatching {
                Hyperliquid.decimal(
                    d.text("fee"),
                )
            }.getOrNull()?.let { Triple(d.text("feeToken").ifBlank { USDC }, it, MovementRole.FEE) },
            runCatching { Hyperliquid.decimal(d.text("nativeTokenFee")) }.getOrNull()?.let { Triple(HYPE, it, MovementRole.FEE) },
        ).filter { it.second.coefficient.sign > 0 }
            .map { Triple(it.first, negate(it.second), it.third) }

    private fun negate(value: ExactDecimal) = ExactDecimal(-value.coefficient, value.scale)

    private fun magnitude(value: ExactDecimal) = if (value.coefficient.sign < 0) negate(value) else value
}
