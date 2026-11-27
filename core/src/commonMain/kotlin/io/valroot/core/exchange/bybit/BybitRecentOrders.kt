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
 * Each category is read on its own, with its own share of the budget, in passes: a pass starts where the last one ended
 * (at most a week back) and keeps its start until it is read to its end, across refreshes if need be. What a finished
 * pass read is kept as intervals, one set for what Bybit keeps a week and one for what it keeps a day, each claiming
 * only what was still listed when the pass ended; a pause longer than Bybit keeps orders shows as a gap.
 */
internal class BybitRecentOrders(
    private val app: PortfolioApplication,
    private val account: AccountId,
    private val budget: RequestBudget<BybitRequest>,
    private val now: Long,
    private val sync: BybitFuturesSync,
) {
    /** Reads each category; returns whether both are read up to now. */
    fun read(): Boolean = BybitFutures.CATEGORIES.map(::read).all { it }

    private fun read(category: String): Boolean {
        val keys = Keys(category)
        val cursors = app.exchanges.cursors(account)
        val start =
            cursors[keys.pass]?.toLongOrNull()
                ?: maxOf((cursors[keys.through]?.toLongOrNull() ?: 0L) - OVERLAP_MILLIS, now - WEEK).also {
                    app.exchanges.saveCursor(account, keys.pass, it.toString())
                }
        // A pass reads at most a week, as each request may; a pass that fell behind ends there and the next goes on.
        val end = minOf(now, start + WEEK)
        val share = RequestBudget<BybitRequest>(minOf(SHARE, budget.left)) { budget.send(it) }
        val finished =
            sync.guarded(keys.week) {
                BybitConnector.pagedWindow(app, account, keys.week, start, end, share) { from, to, cursor ->
                    sync.historyPage(BybitFutures.History.ORDERS, category, from, to, cursor, share)
                } != null
            } ?: return false
        if (finished) {
            add(keys.weekRead, start, end, now - WEEK)
            add(keys.dayRead, start, end, now - DAY)
            app.exchanges.saveCursor(account, keys.through, end.toString())
            app.exchanges.clearCursor(account, keys.pass)
        }
        coverage(keys.week, keys.weekRead, finished, "${ExchangeKind.BYBIT.label} lists orders without fills for a week")
        coverage(keys.day, keys.dayRead, finished, "${ExchangeKind.BYBIT.label} lists cancelled or rejected orders without fills for a day")
        return finished && end == now
    }

    /** Adds what a pass read of [from]..[to] still covered: the part after [listedFrom], what Bybit still listed. */
    private fun add(
        key: String,
        from: Long,
        to: Long,
        listedFrom: Long,
    ) {
        val start = maxOf(from, listedFrom)
        if (start >= to) return
        val merged = merge(intervals(app.exchanges.cursors(account)[key]) + (start to to)).takeLast(MAX_INTERVALS)
        app.exchanges.saveCursor(account, key, merged.joinToString(";") { "${it.first}-${it.second}" })
    }

    /** The coverage of [stream]: the intervals read, with the periods between them named as not read. */
    private fun coverage(
        stream: String,
        key: String,
        finished: Boolean,
        retention: String,
    ) {
        val read = intervals(app.exchanges.cursors(account)[key])
        val gaps = read.zipWithNext { a, b -> "${utc(a.second)} to ${utc(b.first)}" }
        val (state, note) =
            when {
                gaps.isNotEmpty() -> FuturesCoverageState.GAP to "not read from ${gaps.joinToString(", from ")}; $retention"
                finished && read.isNotEmpty() -> FuturesCoverageState.COMPLETE to ""
                else -> FuturesCoverageState.READING to ""
            }
        app.futures.saveCoverage(
            account,
            FuturesCoverage(stream, FuturesSource.API, read.firstOrNull()?.first, read.lastOrNull()?.second, state, note),
        )
    }

    private class Keys(
        category: String,
    ) {
        val week = "$WEEK_STREAM$category"
        val day = "$DAY_STREAM$category"
        val pass = "$week:pass"
        val through = "$week:through"
        val weekRead = "$week:read"
        val dayRead = "$day:read"
    }

    companion object {
        /** Coverage streams per category: closed orders Bybit lists for a week, and those it lists for a day. */
        const val WEEK_STREAM = FuturesStreams.BYBIT_RECENT_ORDERS
        const val DAY_STREAM = FuturesStreams.BYBIT_CANCELLED_ORDERS

        /** Requests each category may use per refresh, so one category's backlog never keeps the other unread. */
        const val SHARE = 40

        /** How far before the last pass's end the next starts, for orders Bybit lists late. */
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

        private fun utc(millis: Long) =
            Instant
                .fromEpochMilliseconds(millis)
                .toString()
                .take(16)
                .replace('T', ' ') + " UTC"
    }
}
