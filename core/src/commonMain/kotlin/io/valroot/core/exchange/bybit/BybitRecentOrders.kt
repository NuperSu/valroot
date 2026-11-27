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
 * back, and after any window still being read) to now, split at a day back so the last day is a window of its own. The
 * window of orders that arrived since the last refresh is read first with part of the category's share of the budget.
 * A bounded replay checks recent pages for late orders, then saved windows get priority over more new pages.
 * Each window keeps its bounds and next page until it finishes or expires. The first request failure stops that
 * category's reads for the refresh. What a read window covered is kept as
 * intervals, one set for what Bybit keeps a week and one for what it keeps a day, each claiming only what was still
 * listed when the window was finished; coverage names every period since the queue began that was not read.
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
        val replayCutoff = now - DAY
        var replays = intervals(cursors[keys.replays]).filter { it.second > replayCutoff }
        val through = cursors[keys.through]?.toLongOrNull()
        val updates = mutableMapOf<String, String>()
        var arrived: Pair<Long, Long>? = null
        if (through == null || through < now) {
            var from = maxOf((through ?: 0L) - OVERLAP_MILLIS, now - WEEK)
            if (through != null && windows.any { it.second > from && it.first < through }) {
                val replayFrom = maxOf(from, replayCutoff)
                if (replayFrom < through) {
                    val replay = replayFrom to through
                    if (replay !in replays) {
                        // Keep the active replay's cursor and retain the unread span of the waiting replay.
                        val waitingStart = replays.getOrNull(1)?.first ?: replayFrom
                        replays = replays.take(1) + (maxOf(replayCutoff, minOf(waitingStart, replayFrom)) to through)
                    }
                }
                from = through
            }
            if (from < now) {
                val added = if (from < now - DAY) listOf(from to now - DAY, now - DAY to now) else listOf(from to now)
                windows = windows + added
                arrived = added.last()
            }
            // Where coverage begins: what Bybit still listed when the queue began.
            if (cursors[keys.start] == null) {
                updates[keys.start] = from.toString()
                updates[keys.dayStart] = maxOf(from, now - DAY).toString()
            }
            updates[keys.through] = now.toString()
        }
        // A window ending more than a week ago holds nothing Bybit still lists; coverage keeps its period as unread.
        val expired = windows.filter { it.second < now - WEEK }
        expired.forEach { updates[BybitConnector.WINDOW_CURSOR + keys.window(it)] = "" }
        windows = (windows - expired.toSet()).distinct()
        updates[keys.windows] = format(windows)
        updates[keys.replays] = format(replays)
        // The checkpoint and the windows it added are saved together, so an interrupted save loses no period.
        app.exchanges.saveStreamEndAndCursors(account, null, updates)

        val share = RequestBudget<BybitRequest>(minOf(SHARE, budget.left)) { budget.send(it) }
        var failure: String? = null

        fun readWindow(
            stream: String,
            window: Pair<Long, Long>,
            requests: RequestBudget<BybitRequest>,
        ): Boolean =
            try {
                BybitConnector.pagedWindow(app, account, stream, window.first, window.second, requests) { from, to, cursor ->
                    sync.historyPage(BybitFutures.History.ORDERS, category, from, to, cursor, requests)
                } != null
            } catch (e: Exception) {
                failure = sync.failure(e)
                false
            }

        fun readForward(
            window: Pair<Long, Long>,
            requests: RequestBudget<BybitRequest>,
        ) {
            if (readWindow(keys.window(window), window, requests)) {
                windows = windows - window
                finished(keys, window, windows)
            }
        }

        arrived?.let { window ->
            readForward(window, RequestBudget(minOf(ARRIVED_SHARE, share.left), share::send))
        }
        val replayRequests = RequestBudget(minOf(REPLAY_SHARE, share.left), share::send)
        while (failure == null && replays.isNotEmpty() && !replayRequests.spent) {
            if (!readWindow(keys.replay, replays.first(), replayRequests)) break
            replays = replays.drop(1)
            app.exchanges.saveCursor(account, keys.replays, format(replays))
        }
        val saved = windows.filter { it != arrived }.sortedWith(compareBy({ it.second <= replayCutoff }, { it.second }))
        for (window in saved) {
            if (failure != null || share.spent) break
            readForward(window, share)
        }
        if (arrived != null && arrived in windows && !share.spent && failure == null) readForward(arrived, share)
        val done = windows.isEmpty() && replays.isEmpty() && failure == null
        val starts = app.exchanges.cursors(account)
        val weekNote = "${ExchangeKind.BYBIT.label} lists orders without fills for a week"
        val dayNote = "${ExchangeKind.BYBIT.label} lists cancelled or rejected orders without fills for a day"
        coverage(keys.week, keys.weekRead, starts[keys.start]?.toLongOrNull(), WEEK, done, failure, weekNote)
        coverage(keys.day, keys.dayRead, starts[keys.dayStart]?.toLongOrNull(), DAY, done, failure, dayNote)
        return done
    }

    /**
     * Saves together what reading [window] covered and the windows still to read ([left]). Intervals beyond
     * [MAX_INTERVALS] are forgotten, oldest first, and that coverage's start moves past them, so coverage never names a
     * forgotten period as unread.
     */
    private fun finished(
        keys: Keys,
        window: Pair<Long, Long>,
        left: List<Pair<Long, Long>>,
    ) {
        val cursors = app.exchanges.cursors(account)
        var week = covered(cursors[keys.weekRead], window, now - WEEK)
        var day = covered(cursors[keys.dayRead], window, now - DAY)
        val updates = mutableMapOf(keys.windows to format(left))
        if (week.size > MAX_INTERVALS) {
            week = week.takeLast(MAX_INTERVALS)
            updates[keys.start] = maxOf(cursors[keys.start]?.toLongOrNull() ?: 0L, week.first().first).toString()
        }
        if (day.size > MAX_INTERVALS) {
            day = day.takeLast(MAX_INTERVALS)
            updates[keys.dayStart] = maxOf(cursors[keys.dayStart]?.toLongOrNull() ?: 0L, day.first().first).toString()
        }
        updates[keys.weekRead] = format(week)
        updates[keys.dayRead] = format(day)
        app.exchanges.saveStreamEndAndCursors(account, null, updates)
        app.exchanges.clearCursor(account, BybitConnector.WINDOW_CURSOR + keys.window(window))
    }

    /** [saved] intervals with what reading [window] covered: the part after [listedFrom], what Bybit still listed. */
    private fun covered(
        saved: String?,
        window: Pair<Long, Long>,
        listedFrom: Long,
    ): List<Pair<Long, Long>> {
        val start = maxOf(window.first, listedFrom)
        val read = intervals(saved)
        return if (start >= window.second) read else merge(read + (start to window.second))
    }

    /**
     * The coverage of [stream]: the intervals read since its [start], and [failure] when this refresh's read
     * failed. A period not read is lost once it is older than Bybit keeps such orders ([retention]), and still to read
     * until then.
     */
    private fun coverage(
        stream: String,
        key: String,
        start: Long?,
        retention: Long,
        done: Boolean,
        failure: String?,
        note: String,
    ) {
        val read = intervals(app.exchanges.cursors(account)[key])
        val head = start?.let { from -> (read.firstOrNull()?.first ?: now).takeIf { from < it }?.let { from to it } }
        val tail =
            read
                .lastOrNull()
                ?.second
                ?.takeIf { it < now }
                ?.let { it to now }
        val unread = listOfNotNull(head) + read.zipWithNext { a, b -> a.second to b.first } + listOfNotNull(tail)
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
        val replays = "$week:replays"
        val replay = "$week:replay"
        val through = "$week:through"
        val start = "$week:start"
        val dayStart = "$day:start"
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

        /** Of [SHARE], what the window of orders arrived since the last refresh may use before saved pages go on. */
        const val ARRIVED_SHARE = 20

        /** Requests reserved for revisiting pages where a late-listed order may appear. */
        private const val REPLAY_SHARE = 10

        /** How far before the last window's end the next starts, for orders Bybit lists late. */
        const val OVERLAP_MILLIS = 3_600_000L
        private const val DAY = Bybit.DAY_MILLIS
        private const val WEEK = 7 * Bybit.DAY_MILLIS
        private const val MAX_INTERVALS = 200

        /** Intervals saved as `from-to` pairs joined by semicolons, in order. */
        fun intervals(value: String?): List<Pair<Long, Long>> =
            value
                .orEmpty()
                .split(';')
                .mapNotNull { part ->
                    val (from, to) = part.split('-').takeIf { it.size == 2 } ?: return@mapNotNull null
                    (from.toLongOrNull() ?: return@mapNotNull null) to (to.toLongOrNull() ?: return@mapNotNull null)
                }

        fun format(intervals: List<Pair<Long, Long>>) = intervals.joinToString(";") { "${it.first}-${it.second}" }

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
