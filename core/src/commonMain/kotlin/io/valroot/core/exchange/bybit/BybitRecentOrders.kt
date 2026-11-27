package io.valroot.core.exchange.bybit

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.RequestBudget
import io.valroot.core.futures.FuturesCoverage
import io.valroot.core.futures.FuturesCoverageState
import io.valroot.core.futures.FuturesSource
import io.valroot.core.futures.FuturesStreams
import io.valroot.core.model.AccountId
import kotlin.time.Instant

/**
 * Bybit's recent order history, read first in each refresh whatever the log shows: Bybit lists closed orders without
 * fills only briefly (cancelled, rejected and deactivated ones for a day, others for a week; orders with fills are read
 * with the history where the log shows trades).
 *
 * Each category keeps a queue of fixed windows. Each refresh adds a window from where the last one ended (at most a week
 * back) to now, split at a day back so the last day is a window of its own, and reads the windows newest first with the
 * category's share of the budget: orders that arrived since the last refresh are read first, however much older history
 * waits. A window keeps its bounds and its next page until it is read to its end, and is dropped once Bybit lists
 * nothing of it. What a read window covered is kept as intervals, one set for what Bybit keeps a week and one for what
 * it keeps a day, each claiming only what was still listed when the window was finished.
 */
internal class BybitRecentOrders(
    private val app: PortfolioApplication,
    private val account: AccountId,
    private val budget: RequestBudget<BybitRequest>,
    private val now: Long,
    private val sync: BybitFuturesSync,
) {
    /** Reads each category; returns whether every category is read up to now. */
    fun read(): Boolean = BybitFutures.CATEGORIES.map(::read).all { it }

    private fun read(category: String): Boolean {
        val keys = Keys(category)
        val cursors = app.exchanges.cursors(account)
        var windows = intervals(cursors[keys.windows])
        val through = cursors[keys.through]?.toLongOrNull()
        if (through == null || through < now) {
            val from = maxOf((through ?: 0L) - OVERLAP_MILLIS, now - WEEK)
            windows = windows + if (from < now - DAY) listOf(from to now - DAY, now - DAY to now) else listOf(from to now)
            app.exchanges.saveCursor(account, keys.through, now.toString())
        }
        // A window ending more than a week ago holds nothing Bybit still lists.
        windows.filter { it.second < now - WEEK }.forEach {
            app.exchanges.clearCursor(
                account,
                BybitConnector.WINDOW_CURSOR + keys.window(it),
            )
        }
        windows = windows.filter { it.second >= now - WEEK }.distinct()
        saveWindows(keys, windows)

        val share = RequestBudget<BybitRequest>(minOf(SHARE, budget.left)) { budget.send(it) }
        var failure: String? = null
        for (window in windows.sortedByDescending { it.second }) {
            val read =
                try {
                    BybitConnector.pagedWindow(app, account, keys.window(window), window.first, window.second, share) { from, to, cursor ->
                        sync.historyPage(BybitFutures.History.ORDERS, category, from, to, cursor, share)
                    }
                } catch (e: Exception) {
                    failure = sync.failure(e)
                    break
                }
            if (read == null) break
            add(keys.weekRead, window, now - WEEK)
            add(keys.dayRead, window, now - DAY)
            windows = windows - window
            saveWindows(keys, windows)
            app.exchanges.clearCursor(account, BybitConnector.WINDOW_CURSOR + keys.window(window))
        }
        val done = windows.isEmpty() && failure == null
        coverage(keys.week, keys.weekRead, WEEK, done, failure, "${ExchangeKind.BYBIT.label} lists orders without fills for a week")
        coverage(
            keys.day,
            keys.dayRead,
            DAY,
            done,
            failure,
            "${ExchangeKind.BYBIT.label} lists cancelled or rejected orders without fills for a day",
        )
        return done
    }

    private fun saveWindows(
        keys: Keys,
        windows: List<Pair<Long, Long>>,
    ) = app.exchanges.saveCursor(account, keys.windows, windows.joinToString(";") { "${it.first}-${it.second}" })

    /** Adds what reading [window] covered: the part after [listedFrom], what Bybit still listed. */
    private fun add(
        key: String,
        window: Pair<Long, Long>,
        listedFrom: Long,
    ) {
        val start = maxOf(window.first, listedFrom)
        if (start >= window.second) return
        val merged = merge(intervals(app.exchanges.cursors(account)[key]) + (start to window.second)).takeLast(MAX_INTERVALS)
        app.exchanges.saveCursor(account, key, merged.joinToString(";") { "${it.first}-${it.second}" })
    }

    /**
     * The coverage of [stream]: the intervals read, and [failure] when this refresh's read failed. A period not read is
     * lost once it is older than Bybit keeps such orders ([retention]), and still to read until then.
     */
    private fun coverage(
        stream: String,
        key: String,
        retention: Long,
        done: Boolean,
        failure: String?,
        note: String,
    ) {
        val read = intervals(app.exchanges.cursors(account)[key])
        val tail =
            read
                .lastOrNull()
                ?.second
                ?.takeIf { it < now }
                ?.let { it to now }
        val unread = read.zipWithNext { a, b -> a.second to b.first } + listOfNotNull(tail)
        val listedFrom = now - retention
        val lost = unread.map { it.first to minOf(it.second, listedFrom) }.filter { it.first < it.second }
        val pending = unread.map { maxOf(it.first, listedFrom) to it.second }.filter { it.first < it.second }
        val notes =
            listOfNotNull(
                lost.takeIf { it.isNotEmpty() }?.let { "not read from ${periods(it)}; $note" },
                pending.takeIf { it.isNotEmpty() }?.let { "still to read from ${periods(it)}" },
                failure?.let { "the last read failed: $it" },
            )
        val state =
            when {
                lost.isNotEmpty() || failure != null -> FuturesCoverageState.GAP
                pending.isNotEmpty() || !done || read.isEmpty() -> FuturesCoverageState.READING
                else -> FuturesCoverageState.COMPLETE
            }
        app.futures.saveCoverage(
            account,
            FuturesCoverage(
                stream,
                FuturesSource.API,
                read.firstOrNull()?.first,
                read.lastOrNull()?.second,
                state,
                notes.joinToString("; "),
            ),
        )
    }

    private class Keys(
        category: String,
    ) {
        val week = "$WEEK_STREAM$category"
        val day = "$DAY_STREAM$category"
        val windows = "$week:windows"
        val through = "$week:through"
        val weekRead = "$week:read"
        val dayRead = "$day:read"

        /** The page cursor of one window. */
        fun window(window: Pair<Long, Long>) = "$week:${window.first}-${window.second}"
    }

    companion object {
        /** Coverage streams per category: closed orders Bybit lists for a week, and those it lists for a day. */
        const val WEEK_STREAM = FuturesStreams.BYBIT_RECENT_ORDERS
        const val DAY_STREAM = FuturesStreams.BYBIT_CANCELLED_ORDERS

        /** Requests each category may use per refresh, so one category's backlog never keeps the other unread. */
        const val SHARE = 60

        /** How far before the last window's end the next starts, for orders Bybit lists late. */
        const val OVERLAP_MILLIS = 3_600_000L
        private const val DAY = Bybit.DAY_MILLIS
        private const val WEEK = 7 * Bybit.DAY_MILLIS
        private const val MAX_INTERVALS = 30

        /** Intervals saved as `from-to` pairs joined by semicolons, in order. */
        fun intervals(value: String?): List<Pair<Long, Long>> =
            value
                .orEmpty()
                .split(';')
                .mapNotNull { part ->
                    val (from, to) = part.split('-').takeIf { it.size == 2 } ?: return@mapNotNull null
                    (from.toLongOrNull() ?: return@mapNotNull null) to (to.toLongOrNull() ?: return@mapNotNull null)
                }

        /** [intervals] sorted, with those that overlap or touch joined. */
        fun merge(intervals: List<Pair<Long, Long>>): List<Pair<Long, Long>> =
            intervals.sortedBy { it.first }.fold(mutableListOf()) { merged, next ->
                val last = merged.lastOrNull()
                if (last != null && next.first <= last.second) {
                    merged[merged.lastIndex] = last.first to maxOf(last.second, next.second)
                } else {
                    merged += next
                }
                merged
            }

        private fun periods(periods: List<Pair<Long, Long>>) = periods.joinToString(", from ") { "${utc(it.first)} to ${utc(it.second)}" }

        private fun utc(millis: Long) =
            Instant
                .fromEpochMilliseconds(millis)
                .toString()
                .take(16)
                .replace('T', ' ') + " UTC"
    }
}
