package io.valroot.core.application

import io.valroot.core.exchange.HistoryCoverage
import io.valroot.core.exchange.hyperliquid.HyperliquidDecoder
import io.valroot.core.exchange.hyperliquid.HyperliquidPerps
import io.valroot.core.holdings.BalanceKey
import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.model.AccountId

/** Saved evidence that prevents a recorded-ledger return from representing the full requested scope. */
internal class RecordedReturnCoverage(
    context: AppContext,
) : AppService(context) {
    data class LinkedReturnTransfer(
        val outgoing: Activity,
        val sent: io.valroot.core.ledger.Movement,
        val incoming: Activity,
        val received: io.valroot.core.ledger.Movement,
    ) {
        val firstMillis: Long get() = minOf(outgoing.occurredAtEpochMillis, incoming.occurredAtEpochMillis)
        val lastMillis: Long get() = maxOf(outgoing.occurredAtEpochMillis, incoming.occurredAtEpochMillis)

        fun inTransitAt(at: Long): Boolean = firstMillis <= at && at < lastMillis
    }

    /** Read both confirmed sides, including those outside the range, before classifying a transfer as external. */
    fun scopedReturnTransfers(accounts: Set<AccountId>): List<LinkedReturnTransfer> {
        val effective = ledger()
        if (effective.transferLinks.isEmpty()) return emptyList()
        val ids = effective.transferLinks.flatMap { listOf(it.outgoingActivity, it.incomingActivity) }.toSet()
        val byId =
            effective.activities
                .asSequence()
                .map { it.activity }
                .filter { it.id in ids && it.status == ActivityStatus.CONFIRMED }
                .associateBy { it.id }
        return effective.transferLinks.mapNotNull { link ->
            val out = byId[link.outgoingActivity] ?: return@mapNotNull null
            val into = byId[link.incomingActivity] ?: return@mapNotNull null
            val sent =
                out.movements.firstOrNull { it.id == link.outgoingEvent && it.accountId in accounts }
                    ?: return@mapNotNull null
            val received =
                into.movements.firstOrNull { it.id == link.incomingEvent && it.accountId in accounts }
                    ?: return@mapNotNull null
            LinkedReturnTransfer(out, sent, into, received)
        }
    }

    fun reportedReturnGaps(
        accounts: Set<AccountId>,
        startMillis: Long,
        endMillis: Long,
        currentEnd: Boolean,
    ): Set<BalanceKey> {
        val observed =
            REPORTED_BALANCE_PROVIDERS
                .flatMap { provider ->
                    holdings.latestReported(provider, startMillis).values + holdings.reportedBetween(provider, startMillis, endMillis)
                }.filter { it.account in accounts }
        if (observed.isEmpty()) return emptySet()
        // Also check the amount shown at the current end point, in case the latest observation is behind the ledger.
        val current =
            if (currentEnd) {
                observed
                    .groupBy { BalanceKey(it.account, it.asset) }
                    .values
                    .map { group -> group.maxBy { it.atMillis }.copy(atMillis = endMillis) }
            } else {
                emptyList()
            }
        val differences = holdings.reportedDifferences(ledger().activities.map { it.activity }, observed + current)
        val hidden = app.assets.hiddenAmong(differences.map { it.asset }.toSet())
        return differences.filterNot { it.asset in hidden }.toSet()
    }

    fun incompleteExchangeAccounts(
        accounts: Set<AccountId>,
        startMillis: Long,
        endMillis: Long,
        currentEnd: Boolean,
    ): Set<AccountId> =
        accounts.filterTo(mutableSetOf()) {
            val coverage = app.exchanges.coverage(it)
            val lastRequired = if (currentEnd) endMillis - CURRENT_PRICE_MAX_AGE_MILLIS else endMillis
            coverage.coverage != HistoryCoverage.COMPLETE ||
                coverage.historyFromMillis?.let { from -> startMillis < from } == true ||
                app.exchanges
                    .streams(it)
                    .values
                    .any { stream -> stream.toMillis < lastRequired }
        }

    /**
     * Recorded spot balances cannot account for derivatives equity or funding. A saved open/partial snapshot or a
     * fill that could carry into the period prevents certification, even if reported collateral equals the ledger.
     */
    fun unmeasuredFuturesAccounts(
        accounts: Set<AccountId>,
        hyperliquidAccounts: Set<AccountId>,
        startMillis: Long,
        endMillis: Long,
    ): Set<AccountId> {
        val affected = mutableSetOf<AccountId>()
        for (batch in accounts.chunked(200)) {
            val args = batch.map { it.value }
            val marks = batch.joinToString(",") { "?" }
            futuresRepository.snapshots(batch).forEach { saved ->
                val snapshot = saved.snapshot ?: return@forEach
                if (snapshot.takenAtMillis <= endMillis &&
                    (!snapshot.complete || snapshot.positions.any { it.size.coefficient.sign != 0 })
                ) {
                    affected += saved.account
                }
            }
            db
                .query(
                    "SELECT DISTINCT account FROM futures_records WHERE account IN ($marks) AND at<=? " +
                        "AND (kind='FILL' OR (kind IN ('CASH', 'CLOSED') AND at>?))",
                    args + listOf(endMillis.toString(), startMillis.toString()),
                ).forEach { affected += AccountId(it.single()!!) }
            val hyperliquid = batch.filter { it in hyperliquidAccounts }
            if (hyperliquid.isNotEmpty()) {
                val placeholders = hyperliquid.joinToString(",") { "?" }
                // Pooled HyperCore moves may be saved before evidence has reached the distinct futures reports.
                db
                    .query(
                        "SELECT DISTINCT account FROM exchange_rows WHERE account IN ($placeholders) AND at<=? " +
                            "AND (stream=? OR (stream=? AND at>?))",
                        hyperliquid.map { it.value } +
                            listOf(
                                endMillis.toString(),
                                HyperliquidDecoder.PERP_FILLS,
                                HyperliquidPerps.FUNDING,
                                startMillis.toString(),
                            ),
                    ).forEach { affected += AccountId(it.single()!!) }
            }
        }
        return affected
    }
}
