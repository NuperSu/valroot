package io.valroot.core.exchange.hyperliquid

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.SourceRefreshOptions
import io.valroot.core.connectors.Capability
import io.valroot.core.connectors.Coverage
import io.valroot.core.connectors.IntegrationManifest
import io.valroot.core.evm.evmAddress
import io.valroot.core.exchange.ExchangeBalance
import io.valroot.core.exchange.ExchangeConnector
import io.valroot.core.exchange.ExchangeContract
import io.valroot.core.exchange.ExchangeHistory
import io.valroot.core.exchange.ExchangeKeyInfo
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.ExchangeProvider
import io.valroot.core.exchange.ExchangeRow
import io.valroot.core.exchange.ExchangeSnapshot
import io.valroot.core.exchange.ExchangeStreamState
import io.valroot.core.exchange.ExchangeTransport
import io.valroot.core.exchange.RequestBudget
import io.valroot.core.exchange.StreamEnd
import io.valroot.core.exchange.StreamEndReason
import io.valroot.core.model.AccountId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.storage.sha256

/** Hyperliquid spot accounts, read through the public info API by address. */
val HYPERLIQUID_MANIFEST =
    IntegrationManifest(
        "hyperliquid-api",
        setOf(ExchangeKind.HYPERLIQUID.network),
        setOf("uid"),
        setOf(Capability.BALANCE, Capability.HISTORY, Capability.DECODING),
        requiresAuthentication = false,
        coverage = Coverage.PARTIAL,
    )

/** One item of a page read forward in time: when it happened and the record to save, if it is kept. */
internal data class PageItem(
    val atMillis: Long,
    val row: ExchangeRow?,
)

/**
 * Refreshes every tracked Hyperliquid address through [get], which posts one info request.
 *
 * Each refresh reads the account's mode (see [Hyperliquid.mode]), spot metadata and spot balances, then the fills and
 * the non-funding ledger forward from where the last refresh stopped, all up to one moment fixed when the refresh
 * starts. Answers are oldest first and hold at most a page; a long page is cut at its last moment and the next request
 * starts at that moment again, so records sharing a moment are never split between pages. A page whose records all
 * share one moment cannot be split further: what it misses is recorded as a gap. Hyperliquid keeps only an account's
 * 10,000 most recent fills, so reading that many in one pass records a gap before them.
 *
 * Perps are kept as futures records ([HyperliquidPerpSync]): positions from the same `clearinghouseState` answer that
 * gives the account's perp value, perp fills from the fills stream, then working orders, order history and funding.
 */
class HyperliquidConnector(
    private val requestLimit: Int = MAX_REQUESTS,
    private val get: (account: AccountId, request: HyperliquidRequest) -> String,
) : ExchangeConnector(ExchangeKind.HYPERLIQUID) {
    override val manifest = HYPERLIQUID_MANIFEST

    override fun sync(
        app: PortfolioApplication,
        account: AccountId,
        uid: String,
        options: SourceRefreshOptions,
    ): Boolean {
        val budget = RequestBudget<HyperliquidRequest>(requestLimit) { get(account, it) }
        val now = app.clockMillis()
        options.onProgress("Hyperliquid · balances")
        val abstraction = Hyperliquid.parseAbstraction(budget.send(Hyperliquid.abstraction(uid)))
        val perpPayload = budget.send(Hyperliquid.perpState(uid))
        val perps = Hyperliquid.parsePerpState(perpPayload)
        val mode = Hyperliquid.mode(abstraction, perps.accountValue)
        app.exchanges.saveCursor(account, MODE_CURSOR, mode.name)
        val meta = Hyperliquid.parseSpotMeta(budget.send(Hyperliquid.spotMeta()))
        val balances = Hyperliquid.parseSpotBalances(budget.send(Hyperliquid.spotState(uid)))

        fun save(
            rows: List<ExchangeRow>,
            state: ExchangeStreamState,
            cursors: Map<String, String>,
        ) = app.exchanges.savePage(ExchangeKind.HYPERLIQUID, account, uid, rows, HyperliquidDecoder.VERSION, state, cursors)
        val perpSync = HyperliquidPerpSync(app, account, uid, budget, now)
        perpSync.prepareBackfill()
        val legacyDustKeys = prepareDustFillRead(app, account)
        options.onProgress("Hyperliquid · trades")
        val fillsDone =
            readForward(app, account, HyperliquidDecoder.FILLS, now, budget, ::save, countsFills = true) { from, to ->
                val fills = Hyperliquid.parseFills(budget.send(Hyperliquid.fills(uid, from, to)))
                // Perp fills go to the futures records; spot fills are the account's history.
                perpSync.saveFills(fills)
                fills.map { fill ->
                    PageItem(
                        fill.atMillis,
                        if (fill.spot) {
                            val key = legacyDustKeys[fill.key] ?: fill.key
                            ExchangeRow(HyperliquidDecoder.FILLS, key, fill.atMillis, fill.raw, "")
                        } else {
                            null
                        },
                    )
                }
            }
        options.onProgress("Hyperliquid · transfers")
        val ledgerDone =
            readForward(app, account, HyperliquidDecoder.LEDGER, now, budget, ::save, countsFills = false) { from, to ->
                ledgerItems(Hyperliquid.parseLedger(budget.send(Hyperliquid.ledger(uid, from, to))))
            }
        options.onProgress("Hyperliquid · perps")
        val perpsDone =
            perpSync.run(perpPayload) {
                readForward(app, account, HyperliquidPerps.FUNDING, now, budget, ::save, countsFills = false) { from, to ->
                    val payments = HyperliquidPerps.funding(budget.send(Hyperliquid.funding(uid, from, to)))
                    app.futures.save(account, io.valroot.core.futures.FuturesSource.API, payments)
                    payments.map { PageItem(it.atMillis, ExchangeRow(HyperliquidPerps.FUNDING, it.key, it.atMillis, it.raw, "")) }
                }
            }

        val gaps =
            app.exchanges
                .streamEnds(account)
                .values
                .any { it.reason == StreamEndReason.GAP && it.stream != HyperliquidPerps.FUNDING }
        val pooledPeriods = HyperliquidPooled.periods(app.exchanges.latestSnapshot(account), mode, now)
        val snapshot =
            ExchangeSnapshot(
                now,
                balances.map { ExchangeBalance(wallet(mode, it), it.coin, it.total) },
                meta.pairNames(),
                meta.tokens.associate { it.name to listOf(ExchangeContract(TOKEN_CHAIN, "hyperliquid", it.tokenId)) },
                // Balances are inferred only from a complete read, without gaps, of a standard-mode account: elsewhere a
                // missing page, fills Hyperliquid no longer lists, or a collateral movement no record shows would appear
                // as money entering or leaving.
                reconcilable = mode == HyperliquidMode.STANDARD && pooledPeriods.isNullOrEmpty() && fillsDone && ledgerDone && !gaps,
                pooledPeriods = pooledPeriods,
            )
        app.exchanges.applyHistory(ExchangeKind.HYPERLIQUID, account, uid, snapshot)
        // The account's current holdings are what Hyperliquid reports, perps included; history stays as recorded.
        val reported =
            balances
                .groupBy { it.coin }
                .mapValues { (_, list) -> list.fold(ExactDecimal.parse("0")) { sum, balance -> sum + balance.total } }
                .toMutableMap()
        val perpUsdc = Hyperliquid.perpUsdc(mode, perps)
        if (perpUsdc.coefficient.sign != 0) {
            reported[HyperliquidDecoder.USDC] = (reported[HyperliquidDecoder.USDC] ?: ExactDecimal.parse("0")) + perpUsdc
        }
        app.exchanges.recordReportedBalances(ExchangeKind.HYPERLIQUID, account, now, reported, Hyperliquid.BALANCE_PROVIDER)
        if (!pooledPeriods.isNullOrEmpty() && !budget.spent) {
            val perpFills =
                app.futures
                    .records(listOf(account), io.valroot.core.futures.FuturesRecordKind.FILL)
                    .map { it.second }
                    .filter { it.venue == ExchangeKind.HYPERLIQUID && ':' !in it.instrument }
            val openInstruments = HyperliquidPerps.snapshot(perpPayload, now, emptyList()).positions.map { it.instrument }
            app.exchanges.hyperliquidPerpPrices.refresh(
                openInstruments + perpFills.map { it.instrument },
                perpFills.minOfOrNull { it.atMillis } ?: now,
                now,
                budget,
            )
        }
        return !fillsDone || !ledgerDone || !perpsDone
    }

    /** Re-read available fills once, keeping retained records, gaps and the activity IDs of saved conversions. */
    private fun prepareDustFillRead(
        app: PortfolioApplication,
        account: AccountId,
    ): Map<String, String> {
        val stream = HyperliquidDecoder.FILLS
        val legacy =
            app.exchanges
                .savedRowsContaining(account, stream, "\"Spot Dust Conversion\"")
                .mapNotNull { row ->
                    val fill = Hyperliquid.parseFills("[${row.payload}]").single()
                    (fill.key to row.key).takeIf { fill.spot && fill.dustConversion && row.key == fill.tradeKey }
                }.toMap()
        if (legacy.isNotEmpty() && app.exchanges.cursors(account)[DUST_FILL_READING] == null) {
            app.exchanges.saveStreamEndAndCursors(
                account,
                null,
                mapOf(throughKey(stream) to "0", countKey(stream) to "0", DUST_FILL_READING to "1"),
            )
        }
        return legacy
    }

    /**
     * Reads [stream] forward from where it stopped (less [OVERLAP_MILLIS], for records indexed late) up to [end], saving
     * each page's records. Returns false when the budget ran out first.
     */
    private fun readForward(
        app: PortfolioApplication,
        account: AccountId,
        stream: String,
        end: Long,
        budget: RequestBudget<HyperliquidRequest>,
        save: (List<ExchangeRow>, ExchangeStreamState, Map<String, String>) -> Unit,
        countsFills: Boolean,
        page: (from: Long, to: Long) -> List<PageItem>,
    ): Boolean {
        val throughKey = throughKey(stream)
        val countKey = countKey(stream)
        val cursors = app.exchanges.cursors(account)
        val through = cursors[throughKey]?.toLongOrNull() ?: 0L
        var state = app.exchanges.streams(account)[stream]
        var from = if (through > 0) maxOf(0L, through - OVERLAP_MILLIS) else 0L
        var read = cursors[countKey]?.toLongOrNull() ?: 0L
        var earliestRead: Long? = null
        while (from <= end) {
            if (budget.spent) return false
            val items = page(from, end)
            items.firstOrNull()?.let { first -> earliestRead = minOf(earliestRead ?: first.atMillis, first.atMillis) }
            val last = items.lastOrNull()?.atMillis
            val next: Long
            val kept: List<PageItem>
            when {
                items.size < Hyperliquid.SATURATED || last == null -> {
                    kept = items
                    next = end + 1
                }
                items.first().atMillis == last -> {
                    // Every record shares one moment: the page cannot be cut, so whatever it misses there is a gap.
                    kept = items
                    next = last + 1
                    gap(app, account, stream, last, "More ${ExchangeKind.HYPERLIQUID.label} records share one moment than one answer holds")
                }
                else -> {
                    kept = items.filter { it.atMillis < last }
                    next = last
                }
            }
            // Pages never overlap in what they keep; records read again from the last refresh's overlap are not new.
            read += kept.count { it.atMillis >= through }
            val earliest = listOfNotNull(state?.fromMillis, kept.firstOrNull()?.atMillis).minOrNull() ?: end
            state = ExchangeStreamState(stream, earliest, minOf(next, end), state?.complete == true || next > end, 0)
            save(kept.mapNotNull { it.row }, state, mapOf(throughKey to next.toString(), countKey to read.toString()))
            from = next
        }
        // The pass's count is cleared together with the gap it shows, so an interruption cannot lose the gap.
        val gap =
            if (countsFills && read >= Hyperliquid.FILL_RETENTION) {
                StreamEnd(
                    stream,
                    StreamEndReason.GAP,
                    0,
                    "${ExchangeKind.HYPERLIQUID.label} lists only an account's most recent fills; older ones may be missing",
                    0L,
                    earliestRead ?: end,
                    Long.MAX_VALUE,
                    1,
                )
            } else {
                null
            }
        app.exchanges.saveStreamEndAndCursors(account, gap, mapOf(countKey to "0"))
        return true
    }

    private fun throughKey(stream: String) = "hyperliquid:$stream:through"

    private fun countKey(stream: String) = "hyperliquid:$stream:pass-count"

    /** Records that [stream] misses records before [atMillis], which no later read can recover. */
    private fun gap(
        app: PortfolioApplication,
        account: AccountId,
        stream: String,
        atMillis: Long,
        message: String,
    ) = app.exchanges.saveStreamEnd(
        account,
        StreamEnd(stream, StreamEndReason.GAP, 0, message, 0L, atMillis, Long.MAX_VALUE, 1),
    )

    companion object {
        private const val DUST_FILL_READING = "hyperliquid:spot-dust-reading"

        /** Requests per account and refresh; a first refresh of a busy account continues with the next refresh. */
        const val MAX_REQUESTS = 200

        /** How far before the last read moment the next refresh starts again, for records indexed late. */
        const val OVERLAP_MILLIS = 10 * 60_000L

        /** Cursor holding the account's mode at the last refresh ([HyperliquidMode] name). */
        const val MODE_CURSOR = "hyperliquid:mode"

        /** The contract chain code of HyperCore token IDs, matched against CoinGecko's `hyperliquid` platform. */
        const val TOKEN_CHAIN = "HYPERCORE"

        /**
         * Ledger updates as saved records. Updates share hashes and moments (a batch of sends, a vault distribution), so
         * each key is its moment, hash and a digest of its delta, numbered when identical updates repeat.
         */
        internal fun ledgerItems(entries: List<HyperliquidLedgerEntry>): List<PageItem> {
            val seen = mutableMapOf<String, Int>()
            return entries.map { entry ->
                val base = "${entry.atMillis}:${entry.hash}:${sha256(entry.delta.toString()).take(16)}"
                val occurrence = seen[base] ?: 0
                seen[base] = occurrence + 1
                PageItem(entry.atMillis, ExchangeRow(HyperliquidDecoder.LEDGER, "$base:$occurrence", entry.atMillis, entry.raw, ""))
            }
        }

        /**
         * Where a balance belongs: in standard mode, spot. In pooled modes, collateral (entries with margin fields, and
         * USDC) is pooled and the rest is shown as read; in an unknown mode nothing is verified.
         */
        internal fun wallet(
            mode: HyperliquidMode,
            balance: HyperliquidBalance,
        ): String =
            when {
                mode == HyperliquidMode.STANDARD -> HyperliquidDecoder.WALLET_SPOT
                mode.pooled && (balance.pooled || balance.token == 0) -> HyperliquidDecoder.WALLET_POOLED
                else -> HyperliquidDecoder.WALLET_UNVERIFIED
            }
    }
}

/** Hyperliquid: spot balances, spot trades and spot transfers of an address, and its perps as futures records. */
object HyperliquidProvider : ExchangeProvider<HyperliquidRequest> {
    override val kind = ExchangeKind.HYPERLIQUID
    override val manifest = HYPERLIQUID_MANIFEST
    override val history: ExchangeHistory = HyperliquidDecoder

    override fun connector(transport: ExchangeTransport<HyperliquidRequest>) = HyperliquidConnector(get = transport::get)

    override fun checkKey(send: (HyperliquidRequest) -> String): ExchangeKeyInfo =
        throw UnsupportedOperationException("Hyperliquid accounts are connected by address")

    /** Accepts an account or subaccount address; agent (API) wallets, vaults and unused addresses are refused. */
    override fun checkAddress(
        address: String,
        send: (HyperliquidRequest) -> String,
    ): ExchangeKeyInfo {
        val user = evmAddress(address)
        return when (Hyperliquid.parseRole(send(Hyperliquid.role(user)))) {
            HyperliquidRole.USER, HyperliquidRole.SUB_ACCOUNT -> ExchangeKeyInfo(user, true, null)
            HyperliquidRole.AGENT ->
                throw IllegalArgumentException("This is an API wallet that trades for another account. Enter that account's address.")
            HyperliquidRole.VAULT -> throw IllegalArgumentException("This is a vault. Enter your own account or subaccount address.")
            HyperliquidRole.MISSING -> throw IllegalArgumentException("Hyperliquid has no account at this address.")
            HyperliquidRole.UNKNOWN -> throw IllegalStateException("Hyperliquid did not say what this address is. Try again later.")
        }
    }
}
