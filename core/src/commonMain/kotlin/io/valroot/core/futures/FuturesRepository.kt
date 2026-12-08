package io.valroot.core.futures

import io.valroot.core.model.AccountId
import io.valroot.core.storage.SqliteDatabase

/** Position in the deterministic time, key and account ordering of saved records. */
data class FuturesRecordCursor(
    val atMillis: Long,
    val key: String,
    val account: AccountId,
)

/** The latest snapshot of one source, and the last failure to read a newer one. */
data class SavedFuturesSnapshot(
    val account: AccountId,
    val source: String,
    val snapshot: FuturesSnapshot?,
    val errorAtMillis: Long?,
    val error: String?,
)

/**
 * Futures records, the sources that hold evidence for each, snapshots and coverage; all part of encrypted backups.
 * A record stays while any source still holds evidence for it.
 */
internal class FuturesRepository(
    private val db: SqliteDatabase,
) {
    init {
        db.execute(
            "CREATE TABLE IF NOT EXISTS futures_records (account TEXT NOT NULL, kind TEXT NOT NULL, key TEXT NOT NULL, " +
                "venue TEXT NOT NULL, product TEXT NOT NULL, instrument TEXT NOT NULL, at INTEGER NOT NULL, payload TEXT NOT NULL, " +
                "PRIMARY KEY(account, kind, key))",
        )
        db.execute("CREATE INDEX IF NOT EXISTS futures_records_at ON futures_records(account, kind, at)")
        db.execute("CREATE INDEX IF NOT EXISTS futures_records_newest ON futures_records(kind, at DESC, key, account)")
        db.execute("CREATE INDEX IF NOT EXISTS futures_records_oldest ON futures_records(kind, at, key, account)")
        db.execute(
            "CREATE TABLE IF NOT EXISTS futures_evidence (account TEXT NOT NULL, kind TEXT NOT NULL, key TEXT NOT NULL, " +
                "source TEXT NOT NULL, payload TEXT, PRIMARY KEY(account, kind, key, source))",
        )
        if (db.query("PRAGMA table_info(futures_evidence)").none { it[1] == "payload" }) {
            db.execute("ALTER TABLE futures_evidence ADD COLUMN payload TEXT")
        }
        db.execute(
            "CREATE TABLE IF NOT EXISTS futures_snapshots (account TEXT NOT NULL, source TEXT NOT NULL, taken_at INTEGER, " +
                "payload TEXT, error_at INTEGER, error TEXT, PRIMARY KEY(account, source))",
        )
        db.execute(
            "CREATE TABLE IF NOT EXISTS futures_coverage (account TEXT NOT NULL, stream TEXT NOT NULL, source TEXT NOT NULL, " +
                "from_at INTEGER, to_at INTEGER, state TEXT NOT NULL, note TEXT NOT NULL, PRIMARY KEY(account, stream, source))",
        )
    }

    /**
     * Saves [records] as evidence of [source], each source keeping what it said. A record shows what its API read said,
     * else what the latest import said; a file never replaces what an API read saved.
     */
    fun save(
        account: AccountId,
        source: String,
        records: List<FuturesRecord>,
    ) = records.forEach { record ->
        val keyArgs = listOf(account.value, record.kind.name, record.key)
        val payload = FuturesCodec.encode(record)
        val fromApi =
            db
                .query(
                    "SELECT 1 FROM futures_evidence WHERE account=? AND kind=? AND key=? AND source=?",
                    keyArgs + FuturesSource.API,
                ).isNotEmpty()
        val verb = if (source == FuturesSource.API || !fromApi) "INSERT OR REPLACE" else "INSERT OR IGNORE"
        db.execute(
            "$verb INTO futures_records VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
            keyArgs + listOf(record.venue.id, record.product, record.instrument, record.atMillis.toString(), payload),
        )
        db.execute(
            "INSERT OR REPLACE INTO futures_evidence (account, kind, key, source, payload) VALUES (?, ?, ?, ?, ?)",
            keyArgs + source + payload,
        )
    }

    fun records(
        accounts: Collection<AccountId>,
        kind: FuturesRecordKind,
        fromMillis: Long = Long.MIN_VALUE,
        toMillis: Long = Long.MAX_VALUE,
        limit: Int = -1,
        offset: Int = 0,
        oldestFirst: Boolean = false,
        after: FuturesRecordCursor? = null,
    ): List<Pair<AccountId, FuturesRecord>> {
        if (accounts.isEmpty()) return emptyList()
        val order = if (oldestFirst) "ASC" else "DESC"
        val index = if (oldestFirst) "futures_records_oldest" else "futures_records_newest"
        // Put the cursor in the indexed range itself, so SQLite starts at the next page's timestamp.
        val start = if (after != null && oldestFirst) maxOf(fromMillis, after.atMillis) else fromMillis
        val end = if (after != null && !oldestFirst) minOf(toMillis, after.atMillis) else toMillis
        val continuation =
            if (after == null) {
                ""
            } else {
                "AND (at ${if (oldestFirst) ">" else "<"} ? OR (at=? AND (key>? OR (key=? AND account>?)))) "
            }
        val cursorArguments =
            after
                ?.let {
                    listOf(it.atMillis.toString(), it.atMillis.toString(), it.key, it.key, it.account.value)
                }.orEmpty()
        return db
            .query(
                "SELECT account, payload FROM futures_records INDEXED BY $index " +
                    "WHERE account IN (${marks(accounts)}) AND kind=? AND at BETWEEN ? AND ? " +
                    continuation + "ORDER BY at $order, key, account LIMIT ? OFFSET ?",
                accounts.map { it.value } +
                    listOf(kind.name, start.toString(), end.toString()) + cursorArguments +
                    listOf(limit.toString(), offset.toString()),
            ).map { AccountId(it[0]!!) to FuturesCodec.decode(kind, it[1]!!) }
    }

    /**
     * The reports holding each cash record of [accounts] from [fromMillis] to [toMillis], by account and key: each
     * source with the report it saved the record from (`<source>|<origin>`).
     */
    fun cashReports(
        accounts: Collection<AccountId>,
        fromMillis: Long,
        toMillis: Long,
    ): Map<Pair<AccountId, String>, Set<String>> {
        if (accounts.isEmpty()) return emptyMap()
        return db
            .query(
                "SELECT e.account, e.key, e.source, COALESCE(e.payload, r.payload) FROM futures_evidence e JOIN futures_records r " +
                    "ON r.account=e.account AND r.kind=e.kind AND r.key=e.key WHERE e.account IN (${marks(accounts)}) AND e.kind=? " +
                    "AND r.at BETWEEN ? AND ?",
                accounts.map { it.value } + listOf(FuturesRecordKind.CASH.name, fromMillis.toString(), toMillis.toString()),
            ).groupBy({ AccountId(it[0]!!) to it[1]!! }) {
                "${it[2]}|${(FuturesCodec.decode(FuturesRecordKind.CASH, it[3]!!) as FuturesCash).origin}"
            }.mapValues { it.value.toSet() }
    }

    fun count(
        accounts: Collection<AccountId>,
        kind: FuturesRecordKind,
    ): Int {
        if (accounts.isEmpty()) return 0
        return db
            .query(
                "SELECT COUNT(*) FROM futures_records WHERE account IN (${marks(accounts)}) AND kind=?",
                accounts.map { it.value } + kind.name,
            ).single()[0]!!
            .toInt()
    }

    fun sources(
        account: AccountId,
        kind: FuturesRecordKind,
        key: String,
    ): List<String> =
        db
            .query(
                "SELECT source FROM futures_evidence WHERE account=? AND kind=? AND key=? ORDER BY source",
                listOf(account.value, kind.name, key),
            ).map { it[0]!! }

    fun saveSnapshot(
        account: AccountId,
        source: String,
        snapshot: FuturesSnapshot,
    ) = db.execute(
        "INSERT OR REPLACE INTO futures_snapshots VALUES (?, ?, ?, ?, NULL, NULL)",
        listOf(account.value, source, snapshot.takenAtMillis.toString(), FuturesCodec.encode(snapshot)),
    )

    /** Records a failed read; the snapshot saved before it stays. */
    fun saveSnapshotFailure(
        account: AccountId,
        source: String,
        atMillis: Long,
        message: String,
    ) {
        db.execute(
            "INSERT OR IGNORE INTO futures_snapshots VALUES (?, ?, NULL, NULL, NULL, NULL)",
            listOf(account.value, source),
        )
        db.execute(
            "UPDATE futures_snapshots SET error_at=?, error=? WHERE account=? AND source=?",
            listOf(atMillis.toString(), message, account.value, source),
        )
    }

    fun snapshots(accounts: Collection<AccountId>): List<SavedFuturesSnapshot> {
        if (accounts.isEmpty()) return emptyList()
        return db
            .query(
                "SELECT account, source, payload, error_at, error FROM futures_snapshots WHERE account IN (${marks(accounts)}) " +
                    "ORDER BY account, source",
                accounts.map { it.value },
            ).map {
                SavedFuturesSnapshot(
                    AccountId(it[0]!!),
                    it[1]!!,
                    it[2]?.let(FuturesCodec::decodeSnapshot),
                    it[3]?.toLong(),
                    it[4],
                )
            }
    }

    fun saveCoverage(
        account: AccountId,
        coverage: FuturesCoverage,
    ) = db.execute(
        "INSERT OR REPLACE INTO futures_coverage VALUES (?, ?, ?, ?, ?, ?, ?)",
        listOf(
            account.value,
            coverage.stream,
            coverage.source,
            coverage.fromMillis?.toString(),
            coverage.toMillis?.toString(),
            coverage.state.name,
            coverage.note,
        ),
    )

    fun coverage(accounts: Collection<AccountId>): List<Pair<AccountId, FuturesCoverage>> {
        if (accounts.isEmpty()) return emptyList()
        return db
            .query(
                "SELECT account, stream, source, from_at, to_at, state, note FROM futures_coverage WHERE account IN (${marks(accounts)}) " +
                    "ORDER BY account, stream, source",
                accounts.map { it.value },
            ).map {
                AccountId(it[0]!!) to
                    FuturesCoverage(it[1]!!, it[2]!!, it[3]?.toLong(), it[4]?.toLong(), FuturesCoverageState.valueOf(it[5]!!), it[6]!!)
            }
    }

    /** Removes everything [source] holds: its evidence, records no other source supports, its snapshots and coverage. */
    fun unlink(source: String) {
        forget("source=?", listOf(source))
        db.execute("DELETE FROM futures_snapshots WHERE source=?", listOf(source))
        db.execute("DELETE FROM futures_coverage WHERE source=?", listOf(source))
    }

    /** Removes [source]'s evidence and the records no other source supports, keeping its coverage and snapshots. */
    fun forgetEvidence(source: String) = forget("source=?", listOf(source))

    /** Forgets what API reads saved for [account]; records an import also holds stay, as that import saved them. */
    fun forgetApi(account: AccountId) {
        val args = listOf(account.value, FuturesSource.API)
        forget("account=? AND source=?", args)
        db.execute("DELETE FROM futures_snapshots WHERE account=? AND source=?", args)
        db.execute("DELETE FROM futures_coverage WHERE account=? AND source=?", args)
    }

    /**
     * Removes the evidence matching [where], deletes records left without any, and shows each remaining record as its
     * other sources said it: the API read's, else the latest import's.
     */
    private fun forget(
        where: String,
        args: List<String>,
    ) {
        val affected = db.query("SELECT account, kind, key FROM futures_evidence WHERE $where", args).map { it.map { cell -> cell!! } }
        db.execute("DELETE FROM futures_evidence WHERE $where", args)
        db.execute(
            "DELETE FROM futures_records WHERE NOT EXISTS (SELECT 1 FROM futures_evidence e WHERE e.account=futures_records.account " +
                "AND e.kind=futures_records.kind AND e.key=futures_records.key)",
        )
        affected.forEach { keyArgs ->
            val payload =
                db
                    .query(
                        "SELECT payload FROM futures_evidence WHERE account=? AND kind=? AND key=? AND payload IS NOT NULL " +
                            "ORDER BY source=? DESC, rowid DESC LIMIT 1",
                        keyArgs + FuturesSource.API,
                    ).singleOrNull()
                    ?.get(0) ?: return@forEach
            val record = FuturesCodec.decode(FuturesRecordKind.valueOf(keyArgs[1]), payload)
            db.execute(
                "UPDATE futures_records SET venue=?, product=?, instrument=?, at=?, payload=? WHERE account=? AND kind=? AND key=?",
                listOf(record.venue.id, record.product, record.instrument, record.atMillis.toString(), payload) + keyArgs,
            )
        }
    }

    private fun marks(items: Collection<*>) = items.joinToString(",") { "?" }
}
