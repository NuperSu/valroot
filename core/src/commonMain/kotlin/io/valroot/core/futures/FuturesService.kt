package io.valroot.core.futures

import io.valroot.core.application.AppContext
import io.valroot.core.application.AppService
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.futures.imports.FuturesImports
import io.valroot.core.model.AccountId
import io.valroot.core.model.ExactDecimal

/**
 * Futures results in one settlement [asset] over a period, from the designated ledger records only.
 *
 * [components] holds each cash kind that has records; a kind without records is absent, not zero. [net] adds the
 * kinds that are results (realized, funding, fees, rebates, liquidation and delivery); transfers and unknown operations
 * are in [components] but not in [net]. [uncounted] is how many cash records were left out: records that are not
 * ledger records, and copies of a change another origin already counts.
 */
data class FuturesPnl(
    val asset: String,
    val components: Map<FuturesCashKind, ExactDecimal>,
    val net: ExactDecimal,
    val venues: Set<ExchangeKind>,
    val firstAtMillis: Long,
    val lastAtMillis: Long,
    val uncounted: Int,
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
     * IDs) are matched by content: records of one account that agree in venue, kind, asset, amount (whatever its
     * precision), second and contract are one change; see [once].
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
                val counted =
                    all
                        .filter { it.second.ledger }
                        .groupBy { (account, it) ->
                            listOf(
                                account.value,
                                it.venue.id,
                                it.cashKind.name,
                                FuturesImports.plain(it.amount),
                                it.atMillis / 1000,
                            )
                        }.values
                        .flatMap { same ->
                            val account = same.first().first
                            once(same.map { it.second }) { reports[account to it.key].orEmpty() }
                        }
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
                )
            }.sortedBy { it.asset }
    }

    /**
     * The changes among [same] (equal changes of one moment): every record with an exchange ID, and those known only by
     * content that are no copy of one. [reports] gives the reports holding a record (see [FuturesRepository.cashReports]).
     *
     * Within one ledger, a content record is a copy of a record another report gives an ID when no report lists both (a
     * report listing both has them as rows of their own). Each report's content records are matched one to one, as a
     * report's rows are distinct changes, while one change can have copies in several reports. The content records left
     * are matched among themselves by [byContract].
     */
    private fun once(
        same: List<FuturesCash>,
        reports: (FuturesCash) -> Set<String>,
    ): List<FuturesCash> =
        same.groupBy { LEDGERS[it.origin] ?: it.origin }.values.flatMap { ledger ->
            val (identified, content) = ledger.partition { record -> CONTENT_KEYS.none { record.key.startsWith(it) } }
            // Which identified record each report has matched a row of its own to.
            val taken = mutableSetOf<Pair<String, String>>()
            // Records naming a contract take their match first; one naming none can be a copy of any.
            val unmatched =
                content.sortedBy { it.instrument.isBlank() }.filter { record ->
                    val listedIn = reports(record)
                    val match =
                        identified.firstOrNull { candidate ->
                            (record.instrument.isBlank() || candidate.instrument == record.instrument) &&
                                reports(candidate).none { it in listedIn } &&
                                listedIn.none { (it to candidate.key) in taken }
                        }
                    match?.let { listedIn.forEach { report -> taken += report to it.key } }
                    match == null
                }
            identified + byContract(unmatched, reports)
        }

    /**
     * Records of one ledger known only by content: per contract, as many as the report listing them most often lists
     * (a record counts in every report holding it), so repeated changes within one report all count and changes of
     * different contracts stay apart. A report that names no contract (a balance statement) can describe any of them;
     * when it lists more, its count is used.
     */
    private fun byContract(
        same: List<FuturesCash>,
        reports: (FuturesCash) -> Set<String>,
    ): List<FuturesCash> {
        fun mostListed(records: List<FuturesCash>) =
            records
                .flatMap { record -> reports(record).ifEmpty { setOf(record.origin) }.map { it to record } }
                .groupBy({ it.first }) { it.second }
                .values
                .maxByOrNull { it.size }
                .orEmpty()
        val (named, unnamed) = same.partition { it.instrument.isNotBlank() }
        val byContract = named.groupBy { it.instrument }.values.flatMap(::mostListed)
        val withoutContract = mostListed(unnamed)
        return if (byContract.size >= withoutContract.size) byContract else withoutContract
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
