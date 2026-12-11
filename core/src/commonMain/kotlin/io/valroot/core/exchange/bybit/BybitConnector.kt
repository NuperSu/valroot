package io.valroot.core.exchange.bybit

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.SourceRefreshOptions
import io.valroot.core.connectors.Capability
import io.valroot.core.connectors.Coverage
import io.valroot.core.connectors.IntegrationManifest
import io.valroot.core.exchange.ExchangeBalance
import io.valroot.core.exchange.ExchangeConnector
import io.valroot.core.exchange.ExchangeContract
import io.valroot.core.exchange.ExchangeHistory
import io.valroot.core.exchange.ExchangeKeyInfo
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.ExchangeProvider
import io.valroot.core.exchange.ExchangeRow
import io.valroot.core.exchange.ExchangeSnapshot
import io.valroot.core.exchange.ExchangeTransport
import io.valroot.core.exchange.RequestBudget
import io.valroot.core.exchange.StreamWindows
import io.valroot.core.model.AccountId
import io.valroot.core.model.NetworkId

/** Bybit accounts are tracked by their user ID on this network. */
val BYBIT_NETWORK: NetworkId = ExchangeKind.BYBIT.network

const val BYBIT_EXCHANGE = "bybit"

/** Bybit accounts through a read-only API key: balances, both balance logs, deposits, withdrawals and converts. */
val BYBIT_MANIFEST =
    IntegrationManifest(
        "bybit-api",
        setOf(BYBIT_NETWORK),
        setOf("uid"),
        setOf(Capability.BALANCE, Capability.HISTORY, Capability.DECODING),
        requiresAuthentication = true,
        coverage = Coverage.PARTIAL,
    )

/** One history stream: its request window, how far back Bybit keeps it, and when reading back may stop early. */
private data class BybitStream(
    val name: String,
    val windowMillis: Long,
    val retentionMillis: Long,
    /** Stop reading back after this many windows in a row without a record; null reads back to [retentionMillis]. */
    val stopAfterEmpty: Int?,
)

/**
 * Refreshes every tracked Bybit account through [get], which signs and sends a request with the account's API key.
 *
 * Each refresh checks the key (it must be read-only and belong to the tracked account), reads the balances, then each
 * history stream: forward from where it stopped (one day of overlap, so late records are caught), then further back
 * until Bybit's retention ends or the account's start is passed. At most [MAX_REQUESTS] requests are made per account
 * and refresh; the rest continues next time. Every record is saved as it arrives, so an interrupted refresh resumes.
 * Symbols not matched to a coin yet get their token contracts from Bybit's coin information, which CoinGecko's
 * contract map turns into coins. Then the account's activities are derived again from all saved records
 * ([BybitDecoder]).
 */
class BybitConnector(
    private val get: (account: AccountId, request: BybitRequest) -> String,
) : ExchangeConnector(ExchangeKind.BYBIT) {
    override val manifest = BYBIT_MANIFEST

    override fun sync(
        app: PortfolioApplication,
        account: AccountId,
        uid: String,
        options: SourceRefreshOptions,
    ): Boolean {
        val key = Bybit.parseKeyInfo(get(account, Bybit.keyInfo()))
        require(key.uid == uid) { "This API key belongs to another Bybit account" }
        require(key.readOnly) { "This API key can trade or withdraw; Valroot accepts only read-only keys" }
        val now = app.clockMillis()
        val balances =
            (if (key.unified) Bybit.parseUnifiedBalance(get(account, Bybit.unifiedBalance())) else emptyList()) +
                Bybit.parseFundingBalance(get(account, Bybit.fundingBalance())) +
                Bybit.parseOverview(get(account, Bybit.overview()))
        val budget = RequestBudget<BybitRequest>(MAX_REQUESTS) { get(account, it) }
        // Orders without fills are listed only briefly, so they are read before older history can spend the budget.
        val recentRead = !key.unified || BybitRecentOrders(app, account, budget, now, BybitFuturesSync(app, account, budget, now)).read()
        val streams =
            listOfNotNull(
                BybitStream(BybitDecoder.LOG, Bybit.LOG_WINDOW_MILLIS, Bybit.LOG_RETENTION_MILLIS, null).takeIf { key.unified },
                // The Funding history can be quiet for months while deposits and withdrawals happened, so it is read
                // back fully, until Bybit refuses older windows.
                BybitStream(BybitDecoder.FUNDING, Bybit.LOG_WINDOW_MILLIS, MAX_RETENTION_MILLIS, null),
                BybitStream(BybitDecoder.DEPOSITS, Bybit.RECORD_WINDOW_MILLIS, MAX_RETENTION_MILLIS, 12),
                BybitStream(BybitDecoder.WITHDRAWALS, Bybit.RECORD_WINDOW_MILLIS, MAX_RETENTION_MILLIS, 12),
            )
        var unfinished = !recentRead
        streams.forEach { stream ->
            options.onProgress("Bybit · ${STREAM_LABELS.getValue(stream.name)}")
            val windows = StreamWindows(stream.name, stream.windowMillis, now - stream.retentionMillis, stream.stopAfterEmpty)
            val complete =
                readStream(
                    app,
                    account,
                    windows,
                    now,
                    { !budget.spent },
                ) { from, to -> readWindow(app, account, uid, stream.name, from, to, budget) }
            if (!complete) unfinished = true
        }
        if (!readConverts(app, account, uid, budget)) unfinished = true
        // Symbols not matched to a coin yet: Bybit's token contracts let CoinGecko's contract map name the coin.
        val held = balances.filter { it.amount.coefficient.sign != 0 }.map { it.coin }
        val unmatched = app.exchanges.unmatchedSymbols(BYBIT_EXCHANGE, app.exchanges.rowSymbols(ExchangeKind.BYBIT, account) + held)
        val contracts = mutableMapOf<String, List<ExchangeContract>>()
        unmatched.sorted().take(MAX_COIN_LOOKUPS).forEach { symbol ->
            if (!budget.spent) contracts += Bybit.parseCoinContracts(budget.send(Bybit.coin(symbol)))
        }
        val covered = app.exchanges.streams(account).filterKeys { it == BybitDecoder.LOG || it == BybitDecoder.FUNDING }
        val coveredFrom =
            covered
                .map { (stream, state) ->
                    (
                        if (stream ==
                            BybitDecoder.LOG
                        ) {
                            BybitDecoder.UNIFIED
                        } else {
                            BybitDecoder.FUND
                        }
                    ) to state.fromMillis
                }.toMap()
        val snapshot =
            ExchangeSnapshot(
                now,
                balances.map { ExchangeBalance(it.accountType, it.coin, it.amount) },
                contracts = contracts,
                coveredFrom = coveredFrom,
                keyExpiresAtMillis = key.expiresAtMillis,
            )
        app.exchanges.applyHistory(ExchangeKind.BYBIT, account, uid, snapshot)
        options.onProgress("Bybit · futures")
        if (!readFutures(app, account, key.unified, now, budget)) unfinished = true
        return unfinished
    }

    /**
     * Futures, after the account's own history: positions and working orders, the transaction log's derivative entries
     * as the futures ledger, then executions, closed positions and order history. Those are read in 7-day windows back
     * to Bybit's two-year limit once the log has been read that far, and only for windows in which the log shows trades
     * of the category, so quiet periods cost no requests; the last week of orders is read first in each refresh. Returns
     * false while futures history remains to be read.
     */
    private fun readFutures(
        app: PortfolioApplication,
        account: AccountId,
        unified: Boolean,
        now: Long,
        budget: RequestBudget<BybitRequest>,
    ): Boolean {
        val futures = BybitFuturesSync(app, account, budget, now)
        futures.snapshot()
        if (!unified) return true
        val rows = app.exchanges.savedRows(account)
        futures.ledger(rows)
        val logRead = app.exchanges.streams(account)[BybitDecoder.LOG]?.complete == true
        var done = logRead
        BybitFutures.CATEGORIES.forEach { category ->
            val trades = BybitFutures.tradeTimes(rows, category)
            BybitFutures.History.entries.forEach { history ->
                val stream = history.stream(category)
                if (logRead) {
                    val windows = StreamWindows(stream, Bybit.LOG_WINDOW_MILLIS, now - Bybit.LOG_RETENTION_MILLIS, null)
                    val complete =
                        futures.guarded(stream) {
                            readStream(app, account, windows, now, { !budget.spent }) { from, to ->
                                futures.window(history, category, from, to, trades)
                            }
                        }
                    if (complete != true) done = false
                    // A failed read stays the stream's coverage.
                    if (complete == null) return@forEach
                }
                if (history == BybitFutures.History.ORDERS) {
                    futures.coverage(stream, retention = ORDER_RETENTION)
                } else {
                    futures.coverage(stream)
                }
            }
        }
        return done
    }

    /** Reads every page of one window of [stream] and saves each page's rows; see [pagedWindow]. */
    private fun readWindow(
        app: PortfolioApplication,
        account: AccountId,
        uid: String,
        stream: String,
        from: Long,
        to: Long,
        budget: RequestBudget<BybitRequest>,
    ): Int? =
        pagedWindow(app, account, stream, from, to, budget) { start, end, cursor ->
            val request = budget::send
            val (page, next) =
                when (stream) {
                    BybitDecoder.LOG ->
                        Bybit.parseTransactionLog(request(Bybit.transactionLog(start, end, cursor))).let { page ->
                            page.items.map { ExchangeRow(stream, it.key, it.atMillis, it.raw, "") } to page.next
                        }
                    BybitDecoder.FUNDING ->
                        Bybit.parseFundingHistory(request(Bybit.fundingHistory(start, end, cursor))).let { page ->
                            page.items.map { ExchangeRow(stream, it.id, it.atMillis, it.raw, "") } to page.next
                        }
                    BybitDecoder.DEPOSITS ->
                        Bybit.parseDeposits(request(Bybit.deposits(start, end, cursor))).let { page ->
                            page.items.map { ExchangeRow(stream, it.id, it.atMillis, it.raw, "") } to page.next
                        }
                    else ->
                        Bybit.parseWithdrawals(request(Bybit.withdrawals(start, end, cursor))).let { page ->
                            page.items.map { ExchangeRow(stream, it.id, it.atMillis, it.raw, "") } to page.next
                        }
                }
            app.exchanges.saveRows(ExchangeKind.BYBIT, account, uid, page, BybitDecoder.VERSION)
            page.size to next
        }

    /**
     * Convert history has no time filter: pages are read newest first. New converts are read until a page holds only
     * known ones; until the history has been read to its last page once, reading then continues from the page saved in
     * [CONVERTS_CURSOR], so an interrupted refresh resumes there. Returns false when older pages remain.
     */
    private fun readConverts(
        app: PortfolioApplication,
        account: AccountId,
        uid: String,
        budget: RequestBudget<BybitRequest>,
    ): Boolean {
        val known = app.exchanges.rowKeys(account, BybitDecoder.CONVERTS)
        val saved = app.exchanges.cursors(account)[CONVERTS_CURSOR]
        val readToEnd = saved == CONVERTS_DONE
        // New converts push older ones to later pages, so resuming at a saved page may read some again but skips none.
        var resumeAt = saved?.toIntOrNull() ?: 1
        var page = 1
        var reads = 0
        while (reads < MAX_CONVERT_PAGES && !budget.spent) {
            val converts = Bybit.parseConverts(budget.send(Bybit.converts(page)))
            reads++
            app.exchanges.saveRows(
                ExchangeKind.BYBIT,
                account,
                uid,
                converts.map {
                    ExchangeRow(BybitDecoder.CONVERTS, it.id, it.atMillis, it.raw, "")
                },
                BybitDecoder.VERSION,
            )
            if (converts.size < CONVERT_PAGE) {
                app.exchanges.saveCursor(account, CONVERTS_CURSOR, CONVERTS_DONE)
                return true
            }
            if (readToEnd && converts.all { it.id in known }) return true
            if (!readToEnd) {
                resumeAt = maxOf(resumeAt, page + 1)
                app.exchanges.saveCursor(account, CONVERTS_CURSOR, "$resumeAt")
            }
            page = if (!readToEnd && converts.all { it.id in known }) resumeAt else page + 1
        }
        return false
    }

    companion object {
        /** Requests per account and refresh; a first refresh of two years of history takes a few refreshes. */
        const val MAX_REQUESTS = 400
        const val MAX_RETENTION_MILLIS = 5 * 365 * Bybit.DAY_MILLIS
        const val MAX_CONVERT_PAGES = 50
        const val CONVERT_PAGE = 100

        /** Next convert page to read until the history has been read to its end, then [CONVERTS_DONE]. */
        const val CONVERTS_CURSOR = "converts-page"
        const val CONVERTS_DONE = "done"

        /** What Bybit's order history holds, as Bybit documents it. */
        private val ORDER_RETENTION =
            "${ExchangeKind.BYBIT.label} keeps orders with fills for two years, and cancelled or rejected orders without fills for a day"

        /**
         * The progress of each unfinished window of a stream by its start, as `from|done|end|cursor` entries joined by
         * newlines: read through `done`, and reading `done`..`end` from page `cursor` when a part is under way.
         */
        const val WINDOW_CURSOR = "window:"

        /**
         * Unfinished windows kept per stream: the newest window, whose end moves with each refresh, and the older one
         * being read back, with room to spare.
         */
        private const val OPEN_WINDOWS = 4

        /** A three-part window entry's cursor meaning the window is read through its end; never a page token. */
        private const val WINDOW_READ = "#done"

        /** How far a window starting at [from] has been read, and the part being read with its next page. */
        internal data class WindowProgress(
            val done: Long,
            val end: Long? = null,
            val cursor: String? = null,
            val seen: Set<String> = emptySet(),
        )

        /**
         * Reads every page of the window [from]..[to] with [read], which reads and saves one page of a part of it and
         * returns how many items it held and the next page's cursor; returns how many items there were, or null when the
         * budget ran out. Progress is kept per window start: a part, once begun, keeps its bounds and resumes at its next
         * page, and a finished part counts as read even when the budget is spent with its last page, so a window whose end
         * moves on with each refresh (the newest one) never reads a page twice.
         */
        internal fun pagedWindow(
            app: PortfolioApplication,
            account: AccountId,
            stream: String,
            from: Long,
            to: Long,
            budget: RequestBudget<*>,
            read: (from: Long, to: Long, cursor: String?) -> Pair<Int, String?>,
        ): Int? {
            val pageKey = WINDOW_CURSOR + stream

            fun save(progress: WindowProgress?) {
                val others = openWindows(app.exchanges.cursors(account)[pageKey]) - from
                app.exchanges.saveCursor(account, pageKey, windowsCursor(if (progress == null) others else others + (from to progress)))
            }
            val saved = openWindows(app.exchanges.cursors(account)[pageKey])[from]
            var done = saved?.done ?: from
            var end = saved?.end
            var cursor = saved?.cursor
            var pagination = BybitPagination(saved?.seen.orEmpty() + listOfNotNull(cursor))
            // A resumed window had records on its earlier pages.
            var count = if (saved != null) 1 else 0
            while (done < to) {
                val partEnd = end?.takeIf { cursor != null && it in (done + 1)..to } ?: to
                if (partEnd != end) {
                    cursor = null
                    pagination = BybitPagination()
                }
                do {
                    if (budget.spent) {
                        save(WindowProgress(done, partEnd.takeIf { cursor != null }, cursor, pagination.seen))
                        return null
                    }
                    val (size, next) = read(done, partEnd, cursor)
                    count += size
                    if (!pagination.advance(next)) {
                        save(WindowProgress(done, partEnd, cursor, pagination.seen))
                        return null
                    }
                    cursor = next
                    if (cursor != null) save(WindowProgress(done, partEnd, cursor, pagination.seen))
                } while (cursor != null)
                done = partEnd
                end = null
                if (done < to) save(WindowProgress(done))
            }
            save(null)
            return count
        }

        /**
         * The unfinished windows in a [WINDOW_CURSOR] value, by start. A three-part entry `from|to|cursor` is a window
         * being read from page `cursor`, or read through `to` when the cursor is [WINDOW_READ].
         */
        internal fun openWindows(value: String?): Map<Long, WindowProgress> =
            value
                .orEmpty()
                .lines()
                .mapNotNull { line ->
                    val parts = line.split('|', limit = 5)
                    val from = parts[0].toLongOrNull() ?: return@mapNotNull null
                    when (parts.size) {
                        3 ->
                            parts[1].toLongOrNull()?.takeIf { parts[2].isNotEmpty() }?.let { end ->
                                from to if (parts[2] == WINDOW_READ) WindowProgress(end) else WindowProgress(from, end, parts[2])
                            }
                        4, 5 ->
                            parts[1].toLongOrNull()?.let { done ->
                                val end = parts[2].toLongOrNull()
                                from to
                                    WindowProgress(
                                        done,
                                        end?.takeIf { parts[3].isNotEmpty() },
                                        parts[3].ifEmpty { null }?.takeIf {
                                            end !=
                                                null
                                        },
                                        parts.getOrNull(4)?.let(BybitPagination::decode).orEmpty(),
                                    )
                            }
                        else -> null
                    }
                }.toMap()

        private fun windowsCursor(windows: Map<Long, WindowProgress>) =
            windows.entries
                .toList()
                .takeLast(OPEN_WINDOWS)
                .joinToString(
                    "\n",
                ) { (from, p) -> "$from|${p.done}|${p.end ?: ""}|${p.cursor.orEmpty()}|${BybitPagination.encode(p.seen)}" }

        /** Coins whose contracts are looked up per refresh; the rest follow on later refreshes. */
        const val MAX_COIN_LOOKUPS = 50
        private val STREAM_LABELS =
            mapOf(
                BybitDecoder.LOG to "trading history",
                BybitDecoder.FUNDING to "funding history",
                BybitDecoder.DEPOSITS to "deposits",
                BybitDecoder.WITHDRAWALS to "withdrawals",
            )
    }
}

/** Bybit: Unified and Funding wallets with both balance logs; keys report their permissions and expiry. */
object BybitProvider : ExchangeProvider<BybitRequest> {
    override val kind = ExchangeKind.BYBIT
    override val manifest = BYBIT_MANIFEST
    override val history: ExchangeHistory = BybitDecoder
    override val exports = BybitExports

    override fun connector(transport: ExchangeTransport<BybitRequest>) = BybitConnector(transport::get)

    override fun checkKey(send: (BybitRequest) -> String): ExchangeKeyInfo =
        Bybit.parseKeyInfo(send(Bybit.keyInfo())).let { ExchangeKeyInfo(it.uid, it.readOnly, it.expiresAtMillis) }
}
