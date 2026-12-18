package io.valroot.core.exchange.binance

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.exchange.ExchangeRow
import io.valroot.core.exchange.RequestBudget
import io.valroot.core.exchange.StreamEnd
import io.valroot.core.exchange.StreamEndReason
import io.valroot.core.exchange.StreamWindows
import io.valroot.core.model.AccountId

/** Convert has a truncation flag but no cursor or sort guarantee. Re-read each half of a truncated range. */
internal class BinanceConvertHistory(
    private val app: PortfolioApplication,
    private val account: AccountId,
    now: Long,
    private val budget: RequestBudget<BinanceRequest>,
    private val save: (List<ExchangeRow>) -> Unit,
) {
    private var pending =
        app.exchanges
            .cursors(account)[PENDING]
            ?.let(Pending::decode)
            ?.takeIf { it.target <= now }
    val target = pending?.target ?: now

    fun windows(): StreamWindows {
        val state = app.exchanges.streams(account)[POSITION]
        val window = pending?.window
        val overlap =
            when {
                state == null || window == null -> Binance.DAY_MILLIS
                window.first <= state.toMillis && state.toMillis < window.last -> state.toMillis - window.first
                state.toMillis == target -> 0L // A pending backfill has already read forward through this target.
                else -> Binance.DAY_MILLIS
            }
        return StreamWindows(POSITION, Binance.MONTH_WINDOW_MILLIS, Binance.LAUNCH_MILLIS, 12, overlap)
    }

    fun read(
        from: Long,
        to: Long,
    ): Int? {
        val window = from..to
        val resumed = pending?.takeIf { it.window == window }
        val parts = ArrayDeque(resumed?.remaining ?: listOf(window))
        var found = resumed?.found == true
        while (parts.isNotEmpty()) {
            if (budget.spent) return null
            val part = parts.removeFirst()
            val (rows, more) =
                try {
                    BinanceParsers.parseConverts(budget.send(Binance.converts(part.first, part.last)))
                } catch (refused: BinanceException) {
                    if (part == window || refused.stopsRefresh) throw refused
                    // A refusal of only a subrange is not evidence that this whole period is too old.
                    clearPending(window)
                    throw BinanceException(-1, "Binance refused part of a truncated Convert history window")
                }
            require(rows.all { it.atMillis in part }) { "Binance returned a Convert trade outside the requested window" }
            save(rows.map { ExchangeRow(BinanceDecoder.CONVERTS, it.id, it.atMillis, it.raw, "") })
            found = found || rows.isNotEmpty()
            if (more) {
                if (part.last - part.first > 1) {
                    // Share the midpoint rather than risking a skipped boundary. Upserts deduplicate by order ID.
                    val middle = part.first + (part.last - part.first) / 2
                    parts.addFirst(middle..part.last)
                    parts.addFirst(part.first..middle)
                } else {
                    app.exchanges.saveStreamEnd(
                        account,
                        StreamEnd(
                            "${BinanceDecoder.CONVERTS}:${part.first}",
                            StreamEndReason.GAP,
                            0,
                            "Binance returned only part of the Convert history in its smallest request window",
                            part.first,
                            part.last + 1,
                            Long.MAX_VALUE,
                            1,
                        ),
                    )
                }
            }
            // The request bounds must survive a retry after the wall clock moves. Save rows before advancing the queue.
            if (parts.isNotEmpty()) {
                pending =
                    Pending(target, window, found, parts.toList()).also {
                        app.exchanges.saveCursor(account, PENDING, it.encode())
                    }
            }
        }
        clearPending(window)
        // The shared stream reader uses only zero/nonzero to count empty windows.
        return if (found) 1 else 0
    }

    private fun clearPending(window: LongRange) {
        if (pending?.window == window) {
            app.exchanges.clearCursor(account, PENDING)
            pending = null
        }
    }

    private data class Pending(
        val target: Long,
        val window: LongRange,
        val found: Boolean,
        val remaining: List<LongRange>,
    ) {
        fun encode(): String =
            (
                listOf(target.toString(), found.toString(), "${window.first}:${window.last}") +
                    remaining.map { "${it.first}:${it.last}" }
            ).joinToString("|")

        companion object {
            fun decode(value: String): Pending? =
                runCatching {
                    fun range(text: String): LongRange = text.substringBefore(':').toLong()..text.substringAfter(':').toLong()
                    val pieces = value.split('|')
                    val window = range(pieces[2])
                    val remaining = pieces.drop(3).map(::range)
                    require(remaining.isNotEmpty() && remaining.all { it.first in window && it.last in window && it.first < it.last })
                    Pending(pieces[0].toLong(), window, pieces[1].toBooleanStrict(), remaining)
                }.getOrNull()
        }
    }

    companion object {
        const val POSITION = "converts-split"
        const val PENDING = "binance-convert-pending"
    }
}
