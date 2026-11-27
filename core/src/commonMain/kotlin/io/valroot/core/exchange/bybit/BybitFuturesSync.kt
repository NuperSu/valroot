package io.valroot.core.exchange.bybit

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.RefreshCancelled
import io.valroot.core.exchange.ExchangeApiException
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.ExchangeRow
import io.valroot.core.exchange.RequestBudget
import io.valroot.core.exchange.StreamEndReason
import io.valroot.core.futures.FuturesCoverage
import io.valroot.core.futures.FuturesCoverageState
import io.valroot.core.futures.FuturesRecord
import io.valroot.core.futures.FuturesSnapshot
import io.valroot.core.futures.FuturesSource
import io.valroot.core.model.AccountId
import kotlin.coroutines.cancellation.CancellationException

/**
 * One refresh's futures reads of a Bybit account. Each part fails on its own: a failure is recorded next to the futures
 * data already saved, which stays, and the account's other history is unaffected.
 */
internal class BybitFuturesSync(
    private val app: PortfolioApplication,
    private val account: AccountId,
    private val budget: RequestBudget<BybitRequest>,
    private val now: Long,
) {
    /** Reads positions and working orders; a complete empty answer clears them, a failed read keeps the last ones. */
    fun snapshot() {
        try {
            var complete = true

            fun <T> all(read: (cursor: String?) -> Pair<List<T>, String?>): List<T> {
                val items = mutableListOf<T>()
                var cursor: String? = null
                var pages = 0
                do {
                    val (page, next) = read(cursor)
                    items += page
                    pages++
                    cursor = next?.takeIf { it != cursor }
                } while (cursor != null && pages < MAX_PAGES)
                if (cursor != null) complete = false
                return items
            }
            val positions =
                BybitFutures.SCOPES.flatMap { (category, coin) ->
                    all { cursor ->
                        BybitFutures.page(
                            budget.send(BybitFutures.positions(category, coin, cursor)),
                        ) { BybitFutures.position(category, it) }
                    }
                }
            val orders =
                BybitFutures.SCOPES.flatMap { (category, coin) ->
                    all { cursor ->
                        BybitFutures.page(
                            budget.send(BybitFutures.openOrders(category, coin, cursor)),
                        ) { BybitFutures.order(category, true, it) }
                    }
                }
            app.futures.saveSnapshot(
                account,
                FuturesSource.API,
                FuturesSnapshot(ExchangeKind.BYBIT, now, complete, emptyMap(), positions, orders),
            )
        } catch (e: Exception) {
            app.futures.saveSnapshotFailure(account, FuturesSource.API, now, "Positions could not be read: ${failure(e)}")
        }
    }

    /** Keeps the derivative entries of the saved transaction log as the account's futures ledger. */
    fun ledger(rows: List<ExchangeRow>) {
        app.futures.save(account, FuturesSource.API, BybitFutures.logRecords(rows))
        coverage(BybitDecoder.LOG, LEDGER)
    }

    /**
     * Reads one window of [history] for [category], page by page, when the log shows trades in it, and returns how many
     * records it held, or null when the budget ran out; an unfinished window resumes at its next page on the next
     * refresh. Orders without fills are read by [recentOrders].
     */
    fun window(
        history: BybitFutures.History,
        category: String,
        from: Long,
        to: Long,
        trades: List<Long>,
    ): Int? {
        if (trades.none { it in (from - SLACK_MILLIS)..(to + SLACK_MILLIS) }) return 0
        return BybitConnector.pagedWindow(app, account, history.stream(category), from, to, budget) { start, end, cursor ->
            historyPage(history, category, start, end, cursor)
        }
    }

    /**
     * Reads order history since the last such read, at most [ORDER_DAYS] back, whatever the log shows: Bybit lists
     * orders without fills only that recently (cancelled or rejected ones for a day). It runs at the start of each
     * refresh, before older history spends the budget; a failure or a spent budget is read again next time.
     */
    fun recentOrders() {
        val since = app.exchanges.cursors(account)[RECENT_ORDERS]?.toLongOrNull()
        val from = maxOf((since ?: 0L) - RECENT_OVERLAP_MILLIS, now - ORDER_DAYS * Bybit.DAY_MILLIS)
        val read =
            guarded(RECENT_ORDERS) {
                BybitFutures.CATEGORIES.all { category ->
                    val stream = "$RECENT_ORDERS-$category"
                    BybitConnector.pagedWindow(app, account, stream, from, now, budget) { start, end, cursor ->
                        historyPage(BybitFutures.History.ORDERS, category, start, end, cursor)
                    } != null
                }
            }
        if (read != true) return
        app.exchanges.saveCursor(account, RECENT_ORDERS, now.toString())
        val oldest =
            app.futures
                .coverage(listOf(account))
                .firstOrNull { it.second.stream == RECENT_ORDERS }
                ?.second
                ?.fromMillis
        app.futures.saveCoverage(
            account,
            FuturesCoverage(RECENT_ORDERS, FuturesSource.API, minOf(oldest ?: from, from), now, FuturesCoverageState.COMPLETE, ""),
        )
    }

    /** Reads and saves one page of [history]; returns how many records it held and the next page's cursor. */
    private fun historyPage(
        history: BybitFutures.History,
        category: String,
        from: Long,
        to: Long,
        cursor: String?,
    ): Pair<Int, String?> {
        val payload = budget.send(BybitFutures.history(history, category, from, to, cursor))
        val (records: List<FuturesRecord>, next) =
            when (history) {
                BybitFutures.History.EXECUTIONS -> BybitFutures.page(payload) { BybitFutures.execution(category, it) }
                BybitFutures.History.CLOSED -> BybitFutures.page(payload) { BybitFutures.closed(category, it) }
                BybitFutures.History.ORDERS -> BybitFutures.page(payload) { BybitFutures.order(category, false, it) }
            }
        app.futures.save(account, FuturesSource.API, records)
        return records.size to next
    }

    /**
     * Runs one stream's read and returns whether the stream finished, or null when it failed: the failure is then the
     * stream's coverage, beside the period read before, and stays until a later read succeeds.
     */
    fun guarded(
        stream: String,
        read: () -> Boolean,
    ): Boolean? =
        try {
            read()
        } catch (e: Exception) {
            val saved =
                app.futures.coverage(listOf(account)).map { it.second }.firstOrNull {
                    it.stream == stream &&
                        it.source == FuturesSource.API
                }
            app.futures.saveCoverage(
                account,
                FuturesCoverage(stream, FuturesSource.API, saved?.fromMillis, saved?.toMillis, FuturesCoverageState.GAP, failure(e)),
            )
            null
        }

    /**
     * What the API holds of [stream]: from its oldest window read to its newest. Bybit keeps two years, so a stream read
     * back in full ends at that limit; a refused window keeps it incomplete.
     */
    fun coverage(
        stream: String,
        name: String = stream,
        retention: String = "${ExchangeKind.BYBIT.label} keeps two years",
    ) {
        val state = app.exchanges.streams(account)[stream]
        val end = app.exchanges.streamEnds(account)[stream]
        val (coverage, note) =
            when {
                end?.reason == StreamEndReason.REFUSED || end?.reason == StreamEndReason.GAP ->
                    (if (end.reason == StreamEndReason.GAP) FuturesCoverageState.GAP else FuturesCoverageState.REFUSED) to end.message
                state?.complete == true -> FuturesCoverageState.RETENTION to retention
                else -> FuturesCoverageState.READING to ""
            }
        app.futures.saveCoverage(account, FuturesCoverage(name, FuturesSource.API, state?.fromMillis, state?.toMillis, coverage, note))
    }

    /** A failure's message; cancellation and failures that stop the whole refresh are thrown on. */
    private fun failure(e: Exception): String {
        if (e is CancellationException || e is RefreshCancelled) throw e
        if (e is ExchangeApiException && e.stopsRefresh) throw e
        return e.message ?: "unknown error"
    }

    companion object {
        /** The coverage name of the transaction log's futures entries. */
        const val LEDGER = "bybit-ledger"

        /** Pages of positions or working orders read per settlement scope. */
        const val MAX_PAGES = 10

        /** Days of order history read whether or not the log shows trades; older orders without fills are not kept. */
        const val ORDER_DAYS = 7

        /** The coverage name and cursor of [recentOrders]. */
        const val RECENT_ORDERS = "bybit-recent-orders"

        /** How far before the last read [recentOrders] starts, for orders Bybit lists late. */
        const val RECENT_OVERLAP_MILLIS = 3_600_000L

        /** How far from a window a logged trade may fall and still have its execution in that window. */
        const val SLACK_MILLIS = 60_000L
    }
}
