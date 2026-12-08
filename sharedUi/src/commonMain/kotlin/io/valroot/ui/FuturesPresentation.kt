package io.valroot.ui

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.hyperliquid.HyperliquidDecoder
import io.valroot.core.futures.FuturesCoverage
import io.valroot.core.futures.FuturesCoverageState
import io.valroot.core.futures.FuturesOrder
import io.valroot.core.futures.FuturesPnl
import io.valroot.core.futures.FuturesRecord
import io.valroot.core.futures.FuturesRecordKind
import io.valroot.core.futures.FuturesSnapshot
import io.valroot.core.futures.FuturesSource
import io.valroot.core.futures.FuturesStreams
import io.valroot.core.futures.SavedFuturesSnapshot
import io.valroot.core.futures.imports.DeferredFutures
import io.valroot.core.model.AccountId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.PortfolioId
import io.valroot.core.storage.OwnershipSnapshot

/** An exchange account the Futures view covers. */
internal data class FuturesScopeAccount(
    val id: AccountId,
    val label: String,
    val venue: ExchangeKind,
)

internal enum class FuturesTab(
    val label: String,
) {
    POSITIONS("Positions"),
    ORDERS("Orders"),
    HISTORY("History"),
}

internal enum class FuturesHistoryKind(
    val label: String,
    val kind: FuturesRecordKind,
) {
    CASH("Results, funding and fees", FuturesRecordKind.CASH),
    FILLS("Fills", FuturesRecordKind.FILL),
    CLOSED("Closed positions", FuturesRecordKind.CLOSED),
}

internal enum class FuturesRange(
    val label: String,
    val days: Int?,
) {
    MONTH("30 days", 30),
    QUARTER("90 days", 90),
    YEAR("1 year", 365),
    ALL("All", null),
    ;

    fun startAt(now: Long): Long = days?.let { now - it * DAY_MILLIS } ?: Long.MIN_VALUE
}

/**
 * One account's current state: its latest API snapshot (shown even when a later read failed), what the status line
 * says about it, and notes on what its history covers and what is missing.
 */
internal data class FuturesAccountState(
    val account: FuturesScopeAccount,
    val snapshot: FuturesSnapshot?,
    val status: String,
    val failed: Boolean,
    val hasHistory: Boolean,
    val notes: List<String>,
)

/** Everything the Futures view shows for its accounts and period. */
internal data class FuturesData(
    val accounts: List<FuturesAccountState>,
    val pnl: List<FuturesPnl>,
    val deferred: DeferredFutures,
)

/**
 * The active exchange accounts of [portfolio] (all accounts when null), with the exchange each one is at; archived
 * accounts and accounts in archived groups stay out, as they do of portfolio totals.
 */
internal fun futuresAccounts(
    ownership: OwnershipSnapshot,
    portfolio: PortfolioId?,
): List<FuturesScopeAccount> {
    val selected = ownership.portfolios.find { it.id == portfolio }
    val scope =
        selected
            ?.accountIds
            ?.takeIf { it.isNotEmpty() }
            ?.let { roots ->
                ownership.accounts
                    .filter { account ->
                        generateSequence(account) { child -> ownership.accounts.find { it.id == child.parentId } }.any { it.id in roots }
                    }.map { it.id }
                    .toSet()
            }
    return ownership.accounts
        .filter { scope == null || it.id in scope }
        .filter { selected == null || selected.ownerIds.isEmpty() || it.ownerId in selected.ownerIds }
        .filter { account ->
            generateSequence(
                account,
            ) { child -> ownership.accounts.find { it.id == child.parentId } }.none { "valroot:archived" in it.tags }
        }.mapNotNull { account ->
            ownership.targets
                .filter { it.accountId == account.id && it.identity.kind == "uid" }
                .firstNotNullOfOrNull { ExchangeKind.ofNetwork(it.identity.networkId) }
                ?.let { FuturesScopeAccount(account.id, account.label, it) }
        }.sortedBy { it.label }
}

/** Loads the Futures view's data. Call on the host dispatcher. */
internal fun loadFutures(
    app: PortfolioApplication,
    accounts: List<FuturesScopeAccount>,
    range: FuturesRange,
    now: Long,
): FuturesData {
    // Rows earlier imports read are read again once after the reading changes, so the view shows today's records. If
    // that fails, the saved records are still shown, and the next load tries again.
    try {
        app.exchangeImports.updateFuturesReading()
    } catch (_: Exception) {
    }
    val ids = accounts.map { it.id }
    val from = range.startAt(now)
    val snapshots = app.futures.snapshots(ids)
    val coverage = app.futures.coverage(ids)
    val counts = FuturesRecordKind.entries.associateWith { kind -> ids.associateWith { app.futures.count(listOf(it), kind) } }
    return FuturesData(
        accounts.map { account ->
            val api = snapshots.firstOrNull { it.account == account.id && it.source == FuturesSource.API }
            val records = counts.values.sumOf { it[account.id] ?: 0 }
            val (status, failed) = futuresStatus(account.venue, api, records > 0, now)
            FuturesAccountState(
                account,
                api?.snapshot,
                status,
                failed,
                records > 0,
                coverageNotes(account.venue, coverage.filter { it.first == account.id }.map { it.second }),
            )
        },
        app.futures.pnl(ids, from),
        app.exchangeImports.deferredFutures(ids),
    )
}

/** What an account's positions are as of, and whether its last read failed; the positions stay shown either way. */
internal fun futuresStatus(
    venue: ExchangeKind,
    api: SavedFuturesSnapshot?,
    hasRecords: Boolean,
    now: Long,
): Pair<String, Boolean> {
    val snapshot = api?.snapshot
    val error = api?.error
    return when {
        snapshot != null && error != null -> "Positions as of ${evmSyncTime(snapshot.takenAtMillis)}. The last read failed: $error" to true
        snapshot != null ->
            "Positions as of ${evmSyncTime(snapshot.takenAtMillis)}" +
                (if (now - snapshot.takenAtMillis > DAY_MILLIS) " · not refreshed since" else " · current") to false
        error != null -> "Positions could not be read: $error" to true
        else ->
            "No current positions: ${unreadReason(venue)}" + (if (hasRecords) " Saved futures history is available." else "") to
                false
    }
}

/** Why there is no current read, and what gives one. */
private fun unreadReason(venue: ExchangeKind): String =
    when (venue) {
        ExchangeKind.HYPERLIQUID -> "refresh the account to read its perps."
        ExchangeKind.BYBIT -> "refresh the account to read its futures."
        ExchangeKind.BINANCE -> "Binance futures cannot be read with a read-only key; import Binance futures files."
        ExchangeKind.MEXC -> "MEXC futures are read from imported files."
    }

/**
 * Notes on an account's futures history: what each API stream and imported report covers and how it ends, and the
 * period between the API's earliest record and the imported files that is missing.
 */
internal fun coverageNotes(
    venue: ExchangeKind,
    coverage: List<FuturesCoverage>,
): List<String> {
    val notes =
        coverage.map { c ->
            val file = FuturesSource.isFile(c.source)
            val what =
                when {
                    file -> c.note.ifBlank { c.stream }
                    c.stream == HyperliquidDecoder.FILLS -> "Fills"
                    c.stream.startsWith(FuturesStreams.BYBIT_RECENT_ORDERS) ->
                        "Recent orders, ${c.stream.removePrefix(FuturesStreams.BYBIT_RECENT_ORDERS)} contracts"
                    c.stream.startsWith(FuturesStreams.BYBIT_CANCELLED_ORDERS) ->
                        "Cancelled and rejected orders, ${c.stream.removePrefix(FuturesStreams.BYBIT_CANCELLED_ORDERS)} contracts"
                    c.stream.endsWith("funding") -> "Funding"
                    c.stream.endsWith("orders") -> "Order history"
                    c.stream.endsWith("ledger") -> "Results, funding and fees"
                    c.stream.startsWith("futures-") -> {
                        val (kind, category) =
                            c.stream
                                .removePrefix(
                                    "futures-",
                                ).split('-', limit = 2)
                                .let { it[0] to it.getOrElse(1) { "" } }
                        val what = mapOf("executions" to "Fills", "closed" to "Closed positions", "orders" to "Order history")[kind] ?: kind
                        if (category.isEmpty()) what else "$what, $category contracts"
                    }
                    else -> c.stream.replace('-', ' ').replaceFirstChar { it.uppercase() }
                }
            val source = if (file) "imported file" else "read from ${venue.label}"
            val span =
                if (c.fromMillis != null && c.toMillis != null) "${date(c.fromMillis!!)} to ${date(c.toMillis!!)}" else "no records yet"
            val state =
                when (c.state) {
                    FuturesCoverageState.COMPLETE -> ""
                    FuturesCoverageState.READING -> " · still reading"
                    FuturesCoverageState.RETENTION -> " · " + c.note.ifBlank { "${venue.label} keeps nothing older" }
                    FuturesCoverageState.GAP ->
                        " · incomplete" +
                            c.note
                                .takeIf { it.isNotBlank() }
                                ?.let { ": $it" }
                                .orEmpty()
                    FuturesCoverageState.REFUSED ->
                        " · refused" +
                            c.note
                                .takeIf { it.isNotBlank() }
                                ?.let { ": $it" }
                                .orEmpty()
                }
            "$what ($source): $span$state"
        }
    val limited = coverage.filter { !FuturesSource.isFile(it.source) && it.state == FuturesCoverageState.RETENTION }
    val apiFrom = limited.mapNotNull { it.fromMillis }.minOrNull() ?: return notes
    val filesTo = coverage.filter { FuturesSource.isFile(it.source) }.mapNotNull { it.toMillis }.maxOrNull()
    if (filesTo != null && filesTo >= apiFrom - DAY_MILLIS) return notes
    val missing = if (filesTo == null) "before ${date(apiFrom)}" else "from ${date(filesTo)} to ${date(apiFrom)}"
    return notes + "History $missing is missing: import ${venue.label} futures files for that period."
}

/**
 * An order status as the venue gives it, in plain words: `reduceOnlyCanceled` reads "cancelled (reduce only)",
 * `PartiallyFilled` "partially filled".
 */
internal fun orderStatus(status: String): String {
    if (status.isBlank()) return "status not given"
    val words =
        status
            .replace(Regex("([a-z0-9])([A-Z])"), "$1 $2")
            .replace('_', ' ')
            .lowercase()
            .replace("canceled", "cancelled")
    return when (words) {
        "reduce only cancelled" -> "cancelled (reduce only)"
        "margin cancelled" -> "cancelled (not enough margin)"
        "min trade ntl rejected" -> "rejected (below the minimum order value)"
        "partially filled cancelled" -> "partially filled, then cancelled"
        "untriggered" -> "not triggered"
        else -> words
    }
}

/** An exact amount without trailing zeros, signed when [signed]. */
internal fun futuresAmount(
    value: ExactDecimal?,
    signed: Boolean = false,
): String {
    if (value == null) return "not given"
    val raw = value.toString().let { if ('.' in it) it.trimEnd('0').trimEnd('.') else it }
    val parts = raw.removePrefix("-").split('.')
    val grouped =
        parts
            .first()
            .reversed()
            .chunked(3)
            .joinToString(",")
            .reversed()
    val text = (if (raw.startsWith('-')) "-" else "") + grouped + parts.getOrNull(1)?.let { ".$it" }.orEmpty()
    return if (signed && value.coefficient.sign > 0) "+$text" else text
}

/** Filters all period records before pagination; result totals remain the complete period's ledger totals. */
private fun matchesFuturesRecord(
    record: FuturesRecord,
    query: String,
): Boolean =
    query.isEmpty() ||
        listOf(
            record.instrument,
            record.venue.label,
            (record as? FuturesOrder)?.status.orEmpty(),
            (record as? FuturesOrder)?.direction.orEmpty(),
            (record as? io.valroot.core.futures.FuturesCash)?.label.orEmpty(),
        ).any { it.contains(query, ignoreCase = true) }

/** Reads ordered batches until the requested page and one additional matching record are known. */
internal fun futuresRecordPage(
    query: String,
    limit: Int,
    read: (after: io.valroot.core.futures.FuturesRecordCursor?, count: Int) -> List<Pair<AccountId, FuturesRecord>>,
): List<Pair<AccountId, FuturesRecord>> {
    val needle = query.trim()
    if (needle.isEmpty()) return read(null, limit + 1)
    val matches = mutableListOf<Pair<AccountId, FuturesRecord>>()
    val batchSize = 200
    var after: io.valroot.core.futures.FuturesRecordCursor? = null
    while (matches.size <= limit) {
        val batch = read(after, batchSize)
        batch.filterTo(matches) { matchesFuturesRecord(it.second, needle) }
        if (batch.size < batchSize) break
        val (account, record) = batch.last()
        after =
            io.valroot.core.futures
                .FuturesRecordCursor(record.atMillis, record.key, account)
    }
    return matches.take(limit + 1)
}

internal fun futuresVisibleRecords(
    records: List<Pair<AccountId, FuturesRecord>>,
    query: String,
    oldestFirst: Boolean,
): List<Pair<AccountId, FuturesRecord>> {
    val needle = query.trim()
    val matching = records.filter { matchesFuturesRecord(it.second, needle) }
    return if (oldestFirst) matching.sortedBy { it.second.atMillis } else matching.sortedByDescending { it.second.atMillis }
}
