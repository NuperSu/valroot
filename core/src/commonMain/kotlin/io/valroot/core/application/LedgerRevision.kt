package io.valroot.core.application

import io.valroot.core.storage.SqliteDatabase

/**
 * A value that changes whenever any connection changes what the replayed ledger is built from. SQLite triggers on each
 * of [TABLES] set it to a new random number, so a cached ledger and holdings projection are rebuilt after another
 * connection's write (a background sync, a worker) as after this connection's own, without a reload. A random value
 * rather than a count keeps a rolled-back change from handing its revision to a later, different one.
 *
 * The value is device-local cache state: backups and erasure leave it out ([LOCAL_TABLES]).
 */
internal object LedgerRevision {
    private const val TABLE = "ledger_revision"

    /** Tables that are never part of a backup or an erasure. */
    val LOCAL_TABLES = setOf(TABLE, "holdings_projection_state")

    /**
     * Every table the ledger replay reads: activities and their parts, overlays and decisions, exchange transfers,
     * Ledger Live transaction IDs, and the coin links and metadata that decide which amounts compare as one coin.
     */
    val TABLES =
        listOf(
            "ledger_activities",
            "ledger_movements",
            "ledger_sources",
            "ledger_fee_candidates",
            "ledger_unallocated_fees",
            "overlay_revisions",
            "overlay_amounts",
            "classification_rules",
            "link_decisions",
            "duplicate_decisions",
            "exchange_transfers",
            "ledger_live_transactions",
            "asset_coin_links",
            "market_metadata",
        )

    /** Creates the counter and one trigger per change kind on each of [TABLES]; every table must already exist. */
    fun install(db: SqliteDatabase) =
        db.transaction {
            db.execute("CREATE TABLE IF NOT EXISTS $TABLE (id INTEGER PRIMARY KEY CHECK(id=1), value INTEGER NOT NULL)")
            db.execute("INSERT OR IGNORE INTO $TABLE VALUES (1, 0)")
            for (table in TABLES) {
                for (change in listOf("INSERT", "UPDATE", "DELETE")) {
                    db.execute(
                        "CREATE TRIGGER IF NOT EXISTS ${table}_revision_${change.lowercase()} AFTER $change ON $table " +
                            "BEGIN INSERT INTO $TABLE VALUES (1, random()) ON CONFLICT(id) DO UPDATE SET value = random(); END",
                    )
                }
            }
        }

    /** The current value; read inside a transaction it is the value that transaction's reads see. */
    fun current(db: SqliteDatabase): Long =
        db
            .query("SELECT value FROM $TABLE WHERE id=1")
            .singleOrNull()
            ?.single()
            ?.toLong() ?: 0L
}
