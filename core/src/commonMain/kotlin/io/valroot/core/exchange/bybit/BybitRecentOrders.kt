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
 * Each category is read in two kinds of pass, each with its own checkpoint and share of the budget: the latest pass
 * reads the last day first, so a cancellation is read before it expires however much older history waits; the week
 * pass then reads what the read intervals do not reach yet, back to a week. A pass keeps its start until it is read to
 * its end, across refreshes if need be. What a finished pass read is kept as intervals, one set for what Bybit keeps a
 * week and one for what it keeps a day, each claiming only what was still listed when the pass ended.
 */
internal class BybitRecentOrders(
    private val app: PortfolioApplication,
    private val account: AccountId,
    private val budget: RequestBudget<BybitRequest>,
    private val now: Long,
    private val sync: BybitFuturesSync,
) {
    private enum class Pass(
        val reach: Long,
        val share: Int,
    ) {
        LATEST(DAY, LATEST_SHARE),
        WEEK(WEEK_MILLIS, WEEK_SHARE),
    }

    /** Reads each category's latest day, then the rest of its week; returns whether every category is read up to now. */
    fun read(): Boolean {
        // Every category's latest day first, then every category's week.
        val results = Pass.entries.flatMap { pass -> BybitFutures.CATEGORIES.map { category -> category to read(category, pass) } }
        val byCategory = results.groupBy({ it.first }) { it.second }
        // A failed read keeps its failure as the category's coverage until a later read succeeds.
        byCategory.filterValues { passes -> null !in passes }.forEach { (category, passes) ->
            val keys = Keys(category)
            val done = passes.all { it == true }
            coverage(keys.week, keys.weekRead, WEEK_MILLIS, done, "${ExchangeKind.BYBIT.label} lists orders without fills for a week")
            coverage(
                keys.day,
                keys.dayRead,
                DAY,
                done,
                "${ExchangeKind.BYBIT.label} lists cancelled or rejected orders without fills for a day",
            )
        }
        return results.all { it.second == true }
    }

    /** Reads [category]'s [pass]; returns whether it is read up to now, or null when the read failed. */
    private fun read(
        category: String,
        pass: Pass,
    ): Boolean? {
        val keys = Keys(category)
        val stream = "${keys.week}:${pass.name.lowercase()}"
        val passKey = "$stream:pass"
        val throughKey = "$stream:through"
        val cursors = app.exchanges.cursors(account)
        val saved = cursors[passKey]?.toLongOrNull()
        // The latest pass is for what expires within a day: one that fell further behind starts again from the last day.
        val start =
            if (saved != null && (pass == Pass.WEEK || saved >= now - DAY)) {
                saved
            } else {
                val through = cursors[throughKey]?.toLongOrNull() ?: 0L
                var from = maxOf(through - OVERLAP_MILLIS, now - pass.reach)
                if (pass == Pass.WEEK) {
                    // What the latest passes read needs no second read.
                    val reached = intervals(cursors[keys.weekRead]).firstOrNull { from in it.first..it.second }?.second
                    if (reached != null) from = maxOf(from, reached - OVERLAP_MILLIS)
                    if (from >= now - OVERLAP_MILLIS) {
                        app.exchanges.saveCursor(account, throughKey, now.toString())
                        return true
                    }
                }
                app.exchanges.saveCursor(account, BybitConnector.WINDOW_CURSOR + stream, "")
                app.exchanges.saveCursor(account, passKey, from.toString())
                from
            }
        // A pass reads at most a week, as each request may; a pass that fell behind ends there and the next goes on.
        val end = minOf(now, start + WEEK_MILLIS)
        val share = RequestBudget<BybitRequest>(minOf(pass.share, budget.left)) { budget.send(it) }
        val finished =
            sync.guarded(keys.week) {
                BybitConnector.pagedWindow(app, account, stream, start, end, share) { from, to, cursor ->
                    sync.historyPage(BybitFutures.History.ORDERS, category, from, to, cursor, share)
                } != null
            } ?: return null
        if (!finished) return false
        add(keys.weekRead, start, end, now - WEEK_MILLIS)
        add(keys.dayRead, start, end, now - DAY)
        app.exchanges.saveCursor(account, throughKey, end.toString())
        app.exchanges.clearCursor(account, passKey)
        return end == now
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

    /**
     * The coverage of [stream]: the intervals read. A period not read is lost once it is older than Bybit keeps such
     * orders ([retention]), and still to read until then.
     */
    private fun coverage(
        stream: String,
        key: String,
        retention: Long,
        done: Boolean,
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
            )
        val state =
            when {
                lost.isNotEmpty() -> FuturesCoverageState.GAP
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
        val weekRead = "$week:read"
        val dayRead = "$day:read"
    }

    companion object {
        /** Coverage streams per category: closed orders Bybit lists for a week, and those it lists for a day. */
        const val WEEK_STREAM = FuturesStreams.BYBIT_RECENT_ORDERS
        const val DAY_STREAM = FuturesStreams.BYBIT_CANCELLED_ORDERS

        /** Requests each category's latest and week passes may use per refresh. */
        const val LATEST_SHARE = 20
        const val WEEK_SHARE = 40

        /** How far before the last pass's end the next starts, for orders Bybit lists late. */
        const val OVERLAP_MILLIS = 3_600_000L
        private const val DAY = Bybit.DAY_MILLIS
        private const val WEEK_MILLIS = 7 * Bybit.DAY_MILLIS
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
