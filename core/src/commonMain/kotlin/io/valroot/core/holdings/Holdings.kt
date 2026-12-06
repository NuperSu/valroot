package io.valroot.core.holdings

import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.model.AccountId
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.OwnerId
import io.valroot.core.model.PortfolioId
import io.valroot.core.model.ProviderId
import io.valroot.core.ownership.OwnershipCatalog
import io.valroot.core.storage.OwnershipSnapshot
import io.valroot.core.storage.SqliteDatabase
import io.valroot.core.storage.sha256

enum class BalanceCoverage { UNKNOWN, PARTIAL, COMPLETE }

data class BalanceKey(
    val account: AccountId,
    val asset: AssetId,
)

internal data class TimedBalanceChange(
    val atMillis: Long,
    val key: BalanceKey,
    val units: ExactInteger,
)

data class BalanceView(
    val quantities: Map<BalanceKey, ExactInteger>,
    val coverage: BalanceCoverage,
    val atMillis: Long,
    val reportedBalanceDifferences: Set<BalanceKey> = emptySet(),
) {
    fun scoped(include: (BalanceKey) -> Boolean): BalanceView =
        copy(quantities = quantities.filterKeys(include), reportedBalanceDifferences = reportedBalanceDifferences.filter(include).toSet())
}

data class ReportedBalance(
    val account: AccountId,
    val asset: AssetId,
    val quantity: ExactInteger,
    val atMillis: Long,
    val provider: ProviderId,
)

data class BalanceComparison(
    val reported: ReportedBalance,
    val reconstructed: ExactInteger?,
    val difference: ExactInteger?,
    val coverage: BalanceCoverage,
)

/** Materialized account deltas are reversible when an activity is reclassified or reorganized. */
class HoldingsRepository(
    private val db: SqliteDatabase,
) {
    init {
        db.transaction {
            db.execute("CREATE TABLE IF NOT EXISTS holdings_schema (version INTEGER PRIMARY KEY CHECK(version=1))")
            db.execute("INSERT OR IGNORE INTO holdings_schema VALUES (1)")
            require(db.query("SELECT version FROM holdings_schema").single().single() == "1")
            db.execute("CREATE TABLE IF NOT EXISTS holdings_events (id TEXT PRIMARY KEY, fingerprint TEXT NOT NULL)")
            db.execute(
                "CREATE TABLE IF NOT EXISTS holdings_deltas (id TEXT NOT NULL REFERENCES holdings_events(id) ON DELETE CASCADE, account TEXT NOT NULL, asset TEXT NOT NULL, units TEXT NOT NULL, PRIMARY KEY(id, account, asset))",
            )
            db.execute(
                "CREATE TABLE IF NOT EXISTS holdings_balances (account TEXT NOT NULL, asset TEXT NOT NULL, units TEXT NOT NULL, PRIMARY KEY(account, asset))",
            )
            db.execute(
                "CREATE TABLE IF NOT EXISTS holdings_projection_state (id INTEGER PRIMARY KEY CHECK(id=1), " +
                    "revision INTEGER NOT NULL, as_of INTEGER NOT NULL, next_at INTEGER)",
            )
            db.execute(
                "CREATE TABLE IF NOT EXISTS balance_observations (account TEXT NOT NULL, asset TEXT NOT NULL, at_millis INTEGER NOT NULL, provider TEXT NOT NULL, units TEXT NOT NULL, PRIMARY KEY(account,asset,at_millis,provider))",
            )
        }
    }

    /** The input is the complete current revision set, not a page or a partial update. */
    fun refresh(
        activities: List<Activity>,
        forceReplay: Boolean = false,
    ) = refreshStream(activities.asSequence(), forceReplay)

    /** Atomically reconcile a complete stream. Pages must contain globally reconciled activities. */
    fun refreshStream(
        activities: Sequence<Activity>,
        forceReplay: Boolean = false,
    ) = db.transaction {
        db.execute("DELETE FROM holdings_projection_state")
        if (forceReplay) {
            db.execute("DELETE FROM holdings_deltas")
            db.execute("DELETE FROM holdings_events")
            db.execute("DELETE FROM holdings_balances")
        }
        db.execute("CREATE TEMP TABLE holdings_refresh_seen (id TEXT PRIMARY KEY)")
        try {
            activities.forEach { activity ->
                val id = activity.id.value
                require(db.query("SELECT 1 FROM holdings_refresh_seen WHERE id=?", listOf(id)).isEmpty()) { "Duplicate activity identity" }
                db.execute("INSERT INTO holdings_refresh_seen VALUES (?)", listOf(id))
                val nextFingerprint = fingerprint(activity)
                val previous = db.query("SELECT fingerprint FROM holdings_events WHERE id=?", listOf(id)).singleOrNull()?.single()
                if (previous != nextFingerprint) {
                    if (previous != null) removeEvent(id)
                    db.execute("INSERT INTO holdings_events VALUES (?,?)", listOf(id, nextFingerprint))
                    if (activity.status == ActivityStatus.CONFIRMED) {
                        activity.movements.groupBy { BalanceKey(it.accountId, it.amount.assetId) }.forEach { (key, movements) ->
                            val units = movements.fold(ExactInteger.ZERO) { sum, m -> sum + m.amount.atomicUnits }
                            db.execute(
                                "INSERT INTO holdings_deltas VALUES (?,?,?,?)",
                                listOf(id, key.account.value, key.asset.value, units.toString()),
                            )
                            add(key.account.value, key.asset.value, units)
                        }
                    }
                }
            }
            var after = ""
            while (true) {
                val removed =
                    db.query(
                        "SELECT id FROM holdings_events WHERE id>? AND NOT EXISTS (SELECT 1 FROM holdings_refresh_seen s WHERE s.id=holdings_events.id) ORDER BY id LIMIT 128",
                        listOf(after),
                    )
                if (removed.isEmpty()) break
                removed.forEach { removeEvent(requireNotNull(it.single())) }
                after = requireNotNull(removed.last().single())
            }
        } finally {
            db.execute("DROP TABLE holdings_refresh_seen")
        }
    }

    private fun removeEvent(id: String) {
        db.query("SELECT account,asset,units FROM holdings_deltas WHERE id=?", listOf(id)).forEach {
            add(it[0]!!, it[1]!!, -ExactInteger.parse(it[2]!!))
        }
        db.execute("DELETE FROM holdings_deltas WHERE id=?", listOf(id))
        db.execute("DELETE FROM holdings_events WHERE id=?", listOf(id))
    }

    fun current(
        coverage: BalanceCoverage,
        atMillis: Long,
    ): BalanceView =
        BalanceView(
            db.query("SELECT account,asset,units FROM holdings_balances").associate {
                BalanceKey(AccountId(it[0]!!), AssetId(it[1]!!)) to
                    ExactInteger.parse(it[2]!!)
            },
            coverage,
            atMillis,
        )

    fun historical(
        activities: List<Activity>,
        atMillis: Long,
        coverage: BalanceCoverage,
    ): BalanceView {
        require(activities.map { it.id }.distinct().size == activities.size)
        val amounts = mutableMapOf<BalanceKey, ExactInteger>()
        activities.filter { it.occurredAtEpochMillis <= atMillis && it.status == ActivityStatus.CONFIRMED }.forEach { a ->
            a.movements.forEach { m ->
                val key = BalanceKey(m.accountId, m.amount.assetId)
                amounts[key] = (amounts[key] ?: ExactInteger.ZERO) + m.amount.atomicUnits
            }
        }
        return BalanceView(amounts, coverage, atMillis)
    }

    /** Replay confirmed movements once, retaining results in the caller's timestamp order. */
    fun historicalSeries(
        activities: List<Activity>,
        times: List<Long>,
        coverage: BalanceCoverage,
    ): List<BalanceView> {
        require(activities.map { it.id }.distinct().size == activities.size)
        return historicalSeries(activities.asSequence(), times, coverage) { true }
    }

    /** Each resolved movement contributes to the first sample at or after its time. No activity sort is needed. */
    internal fun historicalSeries(
        activities: Sequence<Activity>,
        times: List<Long>,
        coverage: BalanceCoverage,
        adjustments: Sequence<TimedBalanceChange> = emptySequence(),
        included: (BalanceKey) -> Boolean,
    ): List<BalanceView> {
        if (times.isEmpty()) return emptyList()
        val instants = times.distinct().sorted()
        val deltas = List(instants.size) { mutableMapOf<BalanceKey, ExactInteger>() }

        fun deltaAt(atMillis: Long): MutableMap<BalanceKey, ExactInteger> {
            val index = instants.binarySearch(atMillis).let { if (it < 0) -it - 1 else it }
            return deltas[index]
        }
        activities.filter { it.status == ActivityStatus.CONFIRMED && it.occurredAtEpochMillis <= instants.last() }.forEach { activity ->
            val delta = deltaAt(activity.occurredAtEpochMillis)
            activity.movements.forEach { movement ->
                val key = BalanceKey(movement.accountId, movement.amount.assetId)
                if (included(key)) delta[key] = (delta[key] ?: ExactInteger.ZERO) + movement.amount.atomicUnits
            }
        }
        adjustments.filter { it.atMillis <= instants.last() && included(it.key) }.forEach { adjustment ->
            val delta = deltaAt(adjustment.atMillis)
            delta[adjustment.key] = (delta[adjustment.key] ?: ExactInteger.ZERO) + adjustment.units
        }
        val amounts = mutableMapOf<BalanceKey, ExactInteger>()
        val results =
            instants.zip(deltas).associate { (at, delta) ->
                delta.forEach { (key, units) ->
                    amounts[key] = (amounts[key] ?: ExactInteger.ZERO) + units
                }
                delta.clear()
                at to BalanceView(amounts.toMap(), coverage, at)
            }
        return times.map(results::getValue)
    }

    fun observe(observation: ReportedBalance) {
        db.execute(
            "INSERT OR REPLACE INTO balance_observations VALUES (?,?,?,?,?)",
            listOf(
                observation.account.value,
                observation.asset.value,
                observation.atMillis.toString(),
                observation.provider.value,
                observation.quantity.toString(),
            ),
        )
    }

    /** The latest observation of each account and asset by [provider], at or before [at]. */
    fun latestReported(
        provider: ProviderId,
        at: Long = Long.MAX_VALUE,
    ): Map<BalanceKey, ReportedBalance> =
        db
            .query(
                "SELECT account, asset, at_millis, units FROM balance_observations o WHERE provider=? AND at_millis<=? " +
                    "AND at_millis=(SELECT MAX(at_millis) FROM balance_observations p WHERE p.account=o.account " +
                    "AND p.asset=o.asset AND p.provider=o.provider AND p.at_millis<=?)",
                listOf(provider.value, at.toString(), at.toString()),
            ).associate { row ->
                val key = BalanceKey(AccountId(row[0]!!), AssetId(row[1]!!))
                key to ReportedBalance(key.account, key.asset, ExactInteger.parse(row[3]!!), row[2]!!.toLong(), provider)
            }

    /** Observations after [start] through [end], inclusive of the end. */
    fun reportedBetween(
        provider: ProviderId,
        start: Long,
        end: Long,
    ): List<ReportedBalance> =
        db
            .query(
                "SELECT account, asset, at_millis, units FROM balance_observations WHERE provider=? AND at_millis>? AND at_millis<=?",
                listOf(provider.value, start.toString(), end.toString()),
            ).map { row ->
                ReportedBalance(AccountId(row[0]!!), AssetId(row[1]!!), ExactInteger.parse(row[3]!!), row[2]!!.toLong(), provider)
            }

    /** Compares observations with confirmed activity at their own times, replaying the affected balances once. */
    fun reportedDifferences(
        activities: List<Activity>,
        observations: List<ReportedBalance>,
    ): Set<BalanceKey> {
        if (observations.isEmpty()) return emptySet()
        val watched = observations.map { BalanceKey(it.account, it.asset) }.toSet()
        val events = activities.filter { it.status == ActivityStatus.CONFIRMED }.sortedBy { it.occurredAtEpochMillis }
        val amounts = mutableMapOf<BalanceKey, ExactInteger>()
        val differences = mutableSetOf<BalanceKey>()
        var cursor = 0
        observations.sortedBy { it.atMillis }.forEach { observation ->
            while (cursor < events.size && events[cursor].occurredAtEpochMillis <= observation.atMillis) {
                events[cursor++].movements.forEach { movement ->
                    val key = BalanceKey(movement.accountId, movement.amount.assetId)
                    if (key in watched) amounts[key] = (amounts[key] ?: ExactInteger.ZERO) + movement.amount.atomicUnits
                }
            }
            val key = BalanceKey(observation.account, observation.asset)
            if ((amounts[key] ?: ExactInteger.ZERO) != observation.quantity) differences += key
        }
        return differences
    }

    /**
     * [view] with the latest balances [providers] reported in place of what history adds up to, for accounts and assets
     * whose current balance is read directly rather than derived (HyperEVM): history stays as observed.
     */
    fun withReported(
        view: BalanceView,
        providers: Collection<ProviderId>,
    ): BalanceView {
        val reported = providers.flatMap { latestReported(it, view.atMillis).entries }.associate { it.key to it.value.quantity }
        if (reported.isEmpty()) return view
        val differences = reported.filter { (key, amount) -> (view.quantities[key] ?: ExactInteger.ZERO) != amount }.keys
        return view.copy(quantities = view.quantities + reported, reportedBalanceDifferences = differences)
    }

    fun reconcile(
        observation: ReportedBalance,
        historical: BalanceView,
    ): BalanceComparison {
        require(observation.atMillis == historical.atMillis)
        val known =
            historical.quantities[BalanceKey(observation.account, observation.asset)]
                ?: if (historical.coverage == BalanceCoverage.COMPLETE) ExactInteger.ZERO else null
        return BalanceComparison(observation, known, known?.let { observation.quantity - it }, historical.coverage)
    }

    private fun add(
        account: String,
        asset: String,
        units: ExactInteger,
    ) {
        val previous =
            db
                .query(
                    "SELECT units FROM holdings_balances WHERE account=? AND asset=?",
                    listOf(account, asset),
                ).singleOrNull()
                ?.single()
                ?.let(ExactInteger::parse)
                ?: ExactInteger.ZERO
        db.execute(
            "INSERT OR REPLACE INTO holdings_balances VALUES (?,?,?)",
            listOf(
                account,
                asset,
                (
                    previous +
                        units
                ).toString(),
            ),
        )
    }

    private fun fingerprint(activity: Activity): String {
        fun field(value: String) = "${value.length}:$value"
        return sha256(
            field(activity.id.value) + field(activity.status.name) +
                activity.movements.joinToString("") {
                    field(it.accountId.value) + field(it.amount.assetId.value) + field(it.amount.atomicUnits.toString())
                },
        )
    }
}

object HoldingsScopes {
    fun accounts(
        view: BalanceView,
        selected: Set<AccountId>,
    ): Map<AssetId, ExactInteger> =
        view.quantities
            .filterKeys {
                it.account in
                    selected
            }.entries
            .groupBy { it.key.asset }
            .mapValues { (_, rows) -> rows.fold(ExactInteger.ZERO) { sum, row -> sum + row.value } }

    fun owner(
        view: BalanceView,
        snapshot: OwnershipSnapshot,
        id: OwnerId,
    ) = accounts(
        view,
        snapshot.accounts
            .filter {
                it.ownerId == id
            }.map { it.id }
            .toSet(),
    )

    fun wallet(
        view: BalanceView,
        snapshot: OwnershipSnapshot,
        root: AccountId,
    ): Map<AssetId, ExactInteger> = accounts(view, descendants(snapshot, root))

    fun portfolio(
        view: BalanceView,
        snapshot: OwnershipSnapshot,
        id: PortfolioId,
    ): Map<AssetId, ExactInteger> {
        OwnershipCatalog(snapshot.owners, snapshot.accounts, snapshot.targets, snapshot.portfolios)
        val portfolio = snapshot.portfolios.single { it.id == id }
        val scope =
            if (portfolio.accountIds.isEmpty()) {
                snapshot.accounts
                    .map {
                        it.id
                    }.toSet()
            } else {
                portfolio.accountIds.flatMap { descendants(snapshot, it) }.toSet()
            }
        return accounts(
            view,
            snapshot.accounts
                .filter {
                    it.id in scope && (portfolio.ownerIds.isEmpty() || it.ownerId in portfolio.ownerIds)
                }.map { it.id }
                .toSet(),
        )
    }

    private fun descendants(
        snapshot: OwnershipSnapshot,
        root: AccountId,
    ): Set<AccountId> {
        require(snapshot.accounts.any { it.id == root })
        val result = mutableSetOf(root)
        do {
            val before = result.size
            snapshot.accounts.filter { it.parentId in result }.forEach { result.add(it.id) }
        } while (result.size !=
            before
        )
        return result
    }
}
