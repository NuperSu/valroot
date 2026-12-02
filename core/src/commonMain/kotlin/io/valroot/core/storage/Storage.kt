package io.valroot.core.storage

import io.valroot.core.model.SourceRecordId
import kotlin.time.ExperimentalTime
import kotlin.time.Instant

/** Platform SQLite connections serialize transactions and roll them back when the block fails. */
interface SqliteDatabase : AutoCloseable {
    fun execute(
        sql: String,
        arguments: List<String?> = emptyList(),
    )

    fun query(
        sql: String,
        arguments: List<String?> = emptyList(),
    ): List<List<String?>>

    /** Runs [block] atomically; inside another transaction it is part of that one and undoes only its own writes on failure. */
    fun <T> transaction(block: () -> T): T

    /**
     * A transaction for reads only: one consistent snapshot that does not hold the write lock where the platform allows.
     * Inside another transaction it is part of that one.
     */
    fun <T> readTransaction(block: () -> T): T = transaction(block)
}

/** Lowercase hex SHA-256 of [value]'s UTF-8 bytes. */
fun sha256(value: String): String = sha256Hex(value.encodeToByteArray())

/** Lowercase hex SHA-256 of [bytes]. */
fun sha256Hex(bytes: ByteArray): String =
    io.valroot.core.crypto.Crypto
        .sha256(bytes)
        .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }

/**
 * A query on a connection that was closed, such as the one a backup restore replaced. It is a cancellation: a screen
 * still holding the old connection stops its load quietly and shows the replacement instead of failing.
 */
class DatabaseClosed : kotlin.coroutines.cancellation.CancellationException("The database was closed")

/** The database's `user_version`. */
const val SCHEMA_VERSION = 6

/**
 * How much of an existing database [Store] verifies when it opens.
 * - [FULL]: `PRAGMA integrity_check` and `PRAGMA foreign_key_check`; restored backups are opened this way.
 * - [QUICK]: `PRAGMA quick_check`, which reads every page and row but does not compare indexes with their tables. The
 *   first connection in a host process opens this way, whether a window or a background job opens it, so the first
 *   screen does not wait for a full check.
 * - [NONE]: schema version and tables only, for further connections in a process that has already checked the file.
 *   SQLite still reports corruption on any page such a connection reads.
 */
enum class StorageCheck { FULL, QUICK, NONE }

class Store(
    private val db: SqliteDatabase,
    verify: StorageCheck = StorageCheck.FULL,
) : AutoCloseable {
    init {
        db.execute("PRAGMA foreign_keys = ON")
        db.transaction {
            val version =
                db
                    .query("PRAGMA user_version")
                    .single()
                    .single()!!
                    .toInt()
            require(version == 0 || version == SCHEMA_VERSION) { "Unsupported database schema version $version" }
            // A new database gets every table at once; an existing one is already at [SCHEMA_VERSION].
            if (version == 0) {
                db.execute(
                    "CREATE TABLE raw_records (id TEXT PRIMARY KEY, namespace TEXT NOT NULL, external_id TEXT NOT NULL, network TEXT NOT NULL, UNIQUE(namespace, external_id, network))",
                )
                db.execute(
                    "CREATE TABLE raw_revisions (record_id TEXT NOT NULL REFERENCES raw_records(id), checksum TEXT NOT NULL, payload TEXT NOT NULL, payload_version TEXT NOT NULL, PRIMARY KEY(record_id, checksum))",
                )
                db.execute(
                    "CREATE TABLE raw_observations (record_id TEXT NOT NULL, checksum TEXT NOT NULL, source_id TEXT NOT NULL, retrieved_at TEXT NOT NULL, context TEXT NOT NULL, PRIMARY KEY(record_id, checksum, source_id, retrieved_at), FOREIGN KEY(record_id, checksum) REFERENCES raw_revisions(record_id, checksum))",
                )
                db.execute(
                    "CREATE TABLE ledger_activities (id TEXT NOT NULL, revision INTEGER NOT NULL, occurred TEXT NOT NULL, ordering_key TEXT NOT NULL, kind TEXT NOT NULL, status TEXT NOT NULL, decoder TEXT, manual INTEGER NOT NULL, PRIMARY KEY(id, revision))",
                )
                db.execute(
                    "CREATE TABLE ledger_movements (activity_id TEXT NOT NULL, revision INTEGER NOT NULL, position INTEGER NOT NULL, event_id TEXT NOT NULL, account_id TEXT NOT NULL, asset_id TEXT NOT NULL, units TEXT NOT NULL, role TEXT NOT NULL, counterparty TEXT, PRIMARY KEY(activity_id, revision, position), FOREIGN KEY(activity_id, revision) REFERENCES ledger_activities(id, revision))",
                )
                db.execute(
                    "CREATE TABLE ledger_sources (activity_id TEXT NOT NULL, revision INTEGER NOT NULL, source_id TEXT NOT NULL, PRIMARY KEY(activity_id, revision, source_id), FOREIGN KEY(activity_id, revision) REFERENCES ledger_activities(id, revision))",
                )
                db.execute("CREATE TABLE owners (id TEXT PRIMARY KEY, label TEXT NOT NULL)")
                db.execute(
                    "CREATE TABLE accounts (id TEXT PRIMARY KEY, owner_id TEXT NOT NULL REFERENCES owners(id), label TEXT NOT NULL, kind TEXT NOT NULL, parent_id TEXT REFERENCES accounts(id) DEFERRABLE INITIALLY DEFERRED)",
                )
                db.execute(
                    "CREATE TABLE targets (id TEXT PRIMARY KEY, account_id TEXT NOT NULL REFERENCES accounts(id), network TEXT NOT NULL, kind TEXT NOT NULL, canonical_key TEXT NOT NULL, role TEXT NOT NULL, label TEXT NOT NULL, enabled INTEGER NOT NULL, wallet_id TEXT REFERENCES targets(id) DEFERRABLE INITIALLY DEFERRED)",
                )
                db.execute("CREATE TABLE portfolios (id TEXT PRIMARY KEY, label TEXT NOT NULL, currency TEXT NOT NULL)")
                db.execute(
                    "CREATE TABLE portfolio_owners (portfolio_id TEXT NOT NULL REFERENCES portfolios(id), owner_id TEXT NOT NULL REFERENCES owners(id), PRIMARY KEY(portfolio_id, owner_id))",
                )
                db.execute(
                    "CREATE TABLE portfolio_accounts (portfolio_id TEXT NOT NULL REFERENCES portfolios(id), account_id TEXT NOT NULL REFERENCES accounts(id), PRIMARY KEY(portfolio_id, account_id))",
                )
                db.execute(
                    "CREATE TABLE ownership_tags (entity_type TEXT NOT NULL, entity_id TEXT NOT NULL, tag TEXT NOT NULL, PRIMARY KEY(entity_type, entity_id, tag))",
                )
                db.execute(
                    "CREATE TABLE ledger_unallocated_fees (activity_id TEXT NOT NULL, revision INTEGER NOT NULL, position INTEGER NOT NULL, asset_id TEXT NOT NULL, units TEXT NOT NULL, reason TEXT NOT NULL, PRIMARY KEY(activity_id, revision, position), FOREIGN KEY(activity_id, revision) REFERENCES ledger_activities(id, revision))",
                )
                db.execute(
                    "CREATE TABLE ledger_fee_candidates (activity_id TEXT NOT NULL, revision INTEGER NOT NULL, fee_position INTEGER NOT NULL, account_id TEXT NOT NULL, PRIMARY KEY(activity_id, revision, fee_position, account_id), FOREIGN KEY(activity_id, revision, fee_position) REFERENCES ledger_unallocated_fees(activity_id, revision, position))",
                )
                io.valroot.core.bitcoin
                    .createBitcoinGraphTables(db)
                io.valroot.core.bitcoin
                    .createBitcoinGraphDeltaTables(db)
                db.execute("PRAGMA user_version = $SCHEMA_VERSION")
            }
            val requiredTables =
                listOf(
                    "raw_records",
                    "raw_revisions",
                    "raw_observations",
                    "ledger_activities",
                    "ledger_movements",
                    "ledger_sources",
                    "ledger_unallocated_fees",
                    "ledger_fee_candidates",
                    "owners",
                    "accounts",
                    "targets",
                    "portfolios",
                    "portfolio_owners",
                    "portfolio_accounts",
                    "ownership_tags",
                )
            val tables = db.query("SELECT name FROM sqlite_master WHERE type='table'").mapNotNull { it.single() }.toSet()
            check(
                tables.containsAll(
                    requiredTables + io.valroot.core.bitcoin.bitcoinGraphTables + io.valroot.core.bitcoin.bitcoinGraphDeltaTables,
                ),
            ) { "Database schema is incomplete" }
        }
        // Read-only checks run after the schema transaction, so they never hold the write lock other connections wait on.
        when (verify) {
            StorageCheck.FULL -> {
                check(db.query("PRAGMA integrity_check").single().single() == "ok") { "Database integrity check failed" }
                check(db.query("PRAGMA foreign_key_check").isEmpty()) { "Database foreign key check failed" }
            }
            StorageCheck.QUICK -> check(db.query("PRAGMA quick_check").single().single() == "ok") { "Database integrity check failed" }
            StorageCheck.NONE -> Unit
        }
    }

    /** A shared namespace identifies records from different providers only when their native IDs are comparable. */
    fun ingest(record: RawObservation) = db.transaction { ingestInTransaction(record) }

    @OptIn(ExperimentalTime::class)
    fun ingestInTransaction(record: RawObservation): SourceRecordId {
        require(
            listOf(record.id, record.namespace, record.externalId, record.sourceId, record.checksum, record.retrievedAt).all {
                it.isNotBlank()
            },
        )
        require(record.retrievedAt.endsWith("Z")) { "Retrieval timestamp must be UTC" }
        Instant.parse(record.retrievedAt)
        require(record.checksum == sha256(record.payload)) { "Payload checksum mismatch" }
        db.execute(
            "INSERT OR IGNORE INTO raw_records VALUES (?, ?, ?, ?)",
            listOf(record.id, record.namespace, record.externalId, record.network),
        )
        val found =
            db
                .query(
                    "SELECT id FROM raw_records WHERE namespace=? AND external_id=? AND network=?",
                    listOf(record.namespace, record.externalId, record.network),
                ).singleOrNull()
                ?.single()
        require(found != null) { "Record ID already identifies a different source record" }
        val existing =
            db
                .query(
                    "SELECT payload=? AND payload_version=? FROM raw_revisions WHERE record_id=? AND checksum=?",
                    listOf(record.payload, record.payloadVersion, found, record.checksum),
                ).singleOrNull()
        require(existing == null || existing.single() == "1") {
            "Checksum collision or inconsistent payload version"
        }
        db.execute(
            "INSERT OR IGNORE INTO raw_revisions VALUES (?, ?, ?, ?)",
            listOf(found, record.checksum, record.payload, record.payloadVersion),
        )
        val previous =
            db
                .query(
                    "SELECT context FROM raw_observations WHERE record_id=? AND checksum=? AND source_id=? AND retrieved_at=?",
                    listOf(found, record.checksum, record.sourceId, record.retrievedAt),
                ).singleOrNull()
        require(previous == null || previous.single() == record.context) { "Conflicting observation metadata" }
        db.execute(
            "INSERT OR IGNORE INTO raw_observations VALUES (?, ?, ?, ?, ?)",
            listOf(found, record.checksum, record.sourceId, record.retrievedAt, record.context),
        )
        return SourceRecordId(found)
    }

    /** The payload version a record already holds this exact payload under ([checksum]), or null when it does not. */
    fun payloadVersion(
        recordId: String,
        checksum: String,
    ): String? =
        db
            .query("SELECT payload_version FROM raw_revisions WHERE record_id=? AND checksum=?", listOf(recordId, checksum))
            .singleOrNull()
            ?.single()

    fun records(): List<List<String?>> = db.query("SELECT id, namespace, external_id, network FROM raw_records ORDER BY id")

    fun revisions(): List<List<String?>> =
        db.query("SELECT record_id, checksum, payload, payload_version FROM raw_revisions ORDER BY record_id, checksum")

    fun observations(): List<List<String?>> =
        db.query(
            "SELECT record_id, checksum, source_id, retrieved_at, context FROM raw_observations ORDER BY record_id, source_id, retrieved_at",
        )

    override fun close() = db.close()
}

data class RawObservation(
    val id: String,
    val namespace: String,
    val externalId: String,
    val network: String,
    val sourceId: String,
    val retrievedAt: String,
    val payload: String,
    val payloadVersion: String,
    val checksum: String,
    val context: String,
)

/** Blocks the calling thread for [millis] milliseconds. */
internal expect fun sleepMillis(millis: Long)
