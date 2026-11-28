package io.valroot.core.futures

import io.valroot.core.application.AppContext
import io.valroot.core.application.AppService
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.futures.imports.BybitFuturesRows
import io.valroot.core.futures.imports.FuturesImports
import io.valroot.core.model.AccountId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.Rounding

/**
 * Futures results in one settlement [asset] over a period, from the designated ledger records only.
 *
 * [components] holds each cash kind that has records; a kind without records is absent, not zero. [net] adds the
 * kinds that are results (realized, funding, fees, rebates, liquidation and delivery); transfers and unknown operations
 * are in [components] but not in [net]. [uncounted] is how many cash records were left out: records that are not
 * ledger records and [possibleCopies] counted once across overlapping reports.
 */
data class FuturesPnl(
    val asset: String,
    val components: Map<FuturesCashKind, ExactDecimal>,
    val net: ExactDecimal,
    val venues: Set<ExchangeKind>,
    val firstAtMillis: Long,
    val lastAtMillis: Long,
    val uncounted: Int,
    /** Groups whose contribution is provisional because their records could not be identified individually. */
    val estimated: Int = 0,
    val possibleCopies: Int = 0,
)

/** Exchange futures: records from API reads and imports, current and imported snapshots, and what each source covers. */
class FuturesService internal constructor(
    ctx: AppContext,
) : AppService(ctx) {
    private val repository get() = futuresRepository

    fun save(
        account: AccountId,
        source: String,
        records: List<FuturesRecord>,
    ) = db.transaction { repository.save(account, source, records) }

    fun saveSnapshot(
        account: AccountId,
        source: String,
        snapshot: FuturesSnapshot,
    ) = db.transaction { repository.saveSnapshot(account, source, snapshot) }

    fun saveSnapshotFailure(
        account: AccountId,
        source: String,
        atMillis: Long,
        message: String,
    ) = db.transaction { repository.saveSnapshotFailure(account, source, atMillis, message) }

    fun saveCoverage(
        account: AccountId,
        coverage: FuturesCoverage,
    ) = db.transaction { repository.saveCoverage(account, coverage) }

    /** Removes what one import batch contributed; records another source also holds stay. */
    fun unlink(source: String) = db.transaction { repository.unlink(source) }

    fun records(
        accounts: Collection<AccountId>,
        kind: FuturesRecordKind,
        fromMillis: Long = Long.MIN_VALUE,
        toMillis: Long = Long.MAX_VALUE,
        limit: Int = -1,
        offset: Int = 0,
    ): List<Pair<AccountId, FuturesRecord>> = db.readTransaction { repository.records(accounts, kind, fromMillis, toMillis, limit, offset) }

    fun count(
        accounts: Collection<AccountId>,
        kind: FuturesRecordKind,
    ): Int = db.readTransaction { repository.count(accounts, kind) }

    /** The sources (`api`, `file:<batch>`) that hold evidence for one record. */
    fun sources(
        account: AccountId,
        kind: FuturesRecordKind,
        key: String,
    ): List<String> = db.readTransaction { repository.sources(account, kind, key) }

    fun snapshots(accounts: Collection<AccountId>): List<SavedFuturesSnapshot> = db.readTransaction { repository.snapshots(accounts) }

    fun coverage(accounts: Collection<AccountId>): List<Pair<AccountId, FuturesCoverage>> =
        db.readTransaction { repository.coverage(accounts) }

    /** Whether any of [accounts] has futures records, snapshots or coverage. */
    fun hasData(accounts: Collection<AccountId>): Boolean =
        db.readTransaction {
            repository.snapshots(accounts).isNotEmpty() ||
                repository.coverage(accounts).isNotEmpty() ||
                FuturesRecordKind.entries.any { repository.count(accounts, it) > 0 }
        }

    /**
     * Results per settlement asset from [fromMillis] to [toMillis], both inclusive; see [FuturesPnl].
     *
     * Records with different exchange IDs are different changes. Reports that describe one ledger without shared
     * identities (a MEXC funds log and its balance statement, a Bybit log read by API and exported with or without trade
     * IDs) may list one change under different keys: equal records of one account in such a ledger (same venue, kind,
     * asset, amount whatever its precision, or at [LEDGER_DECIMALS] where a report rounds another's, and second) are counted as the fewest changes the reports holding them
     * allow when the group is small. Large groups use a bounded greedy estimate. Inferred matches are provisional.
     */
    fun pnl(
        accounts: Collection<AccountId>,
        fromMillis: Long = Long.MIN_VALUE,
        toMillis: Long = Long.MAX_VALUE,
    ): List<FuturesPnl> {
        val (cash, reports) =
            db.readTransaction {
                repository.records(accounts, FuturesRecordKind.CASH, fromMillis, toMillis).map { it.first to it.second as FuturesCash } to
                    repository.cashReports(accounts, fromMillis, toMillis)
            }
        return cash
            .groupBy { it.second.asset }
            .map { (asset, all) ->
                val ledgerRows = all.filter { it.second.ledger }
                val changes =
                    ledgerRows
                        .groupBy { (account, it) ->
                            val amount = LEDGER_DECIMALS[LEDGERS[it.origin]]?.let { places -> it.amount.rescale(places, Rounding.HALF_UP) }
                            listOf(
                                account.value,
                                it.venue.id,
                                it.cashKind.name,
                                FuturesImports.plain(amount ?: it.amount),
                                it.atMillis / 1000,
                            )
                        }.values
                        .flatMap { same ->
                            val account = same.first().first
                            same.map { it.second }.groupBy { LEDGERS[it.origin] ?: it.origin }.values.map { ledger ->
                                // Each change counts at its most precise amount.
                                FuturesMatching.changes(
                                    ledger.sortedByDescending { it.amount.scale },
                                    reports = { reports[account to it.key].orEmpty() },
                                    identified = { record -> CONTENT_KEYS.none { record.key.startsWith(it) } },
                                    quantity = BybitFuturesRows::tradeQuantity,
                                )
                            }
                        }
                val counted = changes.flatMap { it.records }
                val components =
                    counted
                        .groupBy { it.cashKind }
                        .mapValues { (_, list) -> list.fold(ZERO) { sum, it -> sum + it.amount } }
                val net = components.filterKeys { it in RESULTS }.values.fold(ZERO) { sum, it -> sum + it }
                FuturesPnl(
                    asset,
                    components,
                    net,
                    counted.map { it.venue }.toSet(),
                    all.minOf { it.second.atMillis },
                    all.maxOf { it.second.atMillis },
                    all.size - counted.size,
                    changes.count { !it.certain },
                    ledgerRows.size - counted.size,
                )
            }.sortedBy { it.asset }
    }

    private companion object {
        val ZERO = ExactDecimal.parse("0")

        /** Reports that describe one ledger under different keys, by the ledger they describe. */
        val LEDGERS =
            mapOf(
                "mexc.futures.capital" to "mexc",
                "mexc.statement" to "mexc",
                "bybit.api.log" to "bybit",
                "bybit.derivatives.0" to "bybit",
                "bybit.unified" to "bybit",
                "bybit.unified.legacy" to "bybit",
            )

        /**
         * Decimal places a ledger's reports are compared at: MEXC's balance statement rounds its funds log's amounts
         * half up to 8 places.
         */
        val LEDGER_DECIMALS = mapOf("mexc" to 8)

        /** Key prefixes of records known by their content, not an exchange ID: export rows and Bybit log entries. */
        val CONTENT_KEYS = listOf("row:", "log:")
        val RESULTS =
            setOf(
                FuturesCashKind.REALIZED,
                FuturesCashKind.FUNDING,
                FuturesCashKind.FEE,
                FuturesCashKind.REBATE,
                FuturesCashKind.LIQUIDATION,
                FuturesCashKind.DELIVERY,
            )
    }
}
