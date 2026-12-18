package io.valroot.core.backup

import io.valroot.core.bitcoin.BitcoinScanStage
import io.valroot.core.model.isLowerIdentifier
import io.valroot.core.storage.SqliteDatabase

/**
 * Portable backup body, formats 3 and 4: a stream of length-prefixed UTF-8 fields (see [FieldWriter]).
 *
 * ```
 * "VALROOT-BACKUP" "3" <schema user_version> <table count>
 * per table, in dependency order:
 *   <table> <column count> <column>...
 *   per row: "R" <value>...        (null values are encoded as null fields)
 *   "E" <row count>
 * format 4 only: "CREDENTIALS", per credential: "C" <key> <plaintext>, then "E"
 * "END"
 * ```
 *
 * Rows stream in rowid order straight from the database and straight into the staging database, so memory use does not
 * grow with the backup. Format 3 excludes credentials; format 4 is reserved for password-encrypted portable export.
 * Integrity and confidentiality come from the [BackupEncryption] envelope around this body.
 */
class PortableBackup(
    internal val tables: List<String>,
) {
    companion object {
        const val FORMAT = "3"
        private const val CREDENTIAL_FORMAT = "4"
        private const val MAGIC = "VALROOT-BACKUP"

        /** A backup with a table or column this build does not have was made by a later version. */
        internal const val NEWER_VERSION = "This backup comes from a newer version of Valroot. Update Valroot, then restore it."
        internal const val NOT_THIS_VERSION = "This backup does not match this version of Valroot."

        /**
         * The durable tables every schema-6 database has. Tables added since then without a schema change can be missing
         * from a backup made by an earlier build; they restore empty. A backup missing one of these is refused.
         */
        val SCHEMA_TABLES =
            setOf(
                "accounting_treatments",
                "accounts",
                "application_settings",
                "balance_observations",
                "classification_rules",
                "duplicate_decisions",
                "holdings_balances",
                "holdings_deltas",
                "holdings_events",
                "holdings_schema",
                "ledger_activities",
                "ledger_movements",
                "ledger_sources",
                "link_decisions",
                "market_assets",
                "market_metadata",
                "market_override_withdrawals",
                "market_prices",
                "market_provider_mappings",
                "market_schema",
                "overlay_amounts",
                "overlay_revisions",
                "overlay_schema",
                "owners",
                "ownership_tags",
                "portfolio_accounts",
                "portfolio_owners",
                "portfolios",
                "raw_observations",
                "raw_records",
                "raw_revisions",
                "sync_cursors",
                "sync_errors",
                "sync_jobs",
                "sync_provider_health",
                "sync_schema",
                "targets",
                "bitcoin_graph_conflicts",
                "bitcoin_graph_inputs",
                "bitcoin_graph_missing_parents",
                "bitcoin_graph_outputs",
                "bitcoin_graph_owned_outputs",
                "bitcoin_graph_replacements",
                "bitcoin_graph_scope",
                "bitcoin_graph_snapshots",
                "bitcoin_graph_transactions",
                "bitcoin_graph_utxo_diffs",
            )
        private const val PAGE = 500

        // Each installation projects these tables from the ledger at its own clock time.
        private val deviceSyncDerivedTables = setOf("holdings_balances", "holdings_deltas", "holdings_events")
        internal val deviceSyncLocalSettings =
            "key IN ('device_name', 'hide_amounts', 'landing_page', 'primary_navigation', " +
                "'source_consent', 'refresh_automatic', 'refresh_wifi_only', " +
                "'price_source_consent', 'price_source_generation', 'market_data_consent', 'order_book_consent', 'kraken_retry_after') " +
                "OR key GLOB 'automatic_price_*'"
        private val excludedTables =
            (
                BitcoinScanStage.SCRATCH_TABLES + io.valroot.core.market.MarketFeedRepository.LOCAL_TABLES +
                    io.valroot.core.application.LedgerRevision.LOCAL_TABLES + "android_metadata"
            ).joinToString(",") { "'$it'" }

        /** Reads one table's columns and rows without restoring them. */
        private fun skipTable(input: FieldReader) {
            val columnCount = input.number().toInt()
            require(columnCount in 1..1000) { "Malformed backup" }
            repeat(columnCount) { input.required() }
            var rows = 0L
            while (true) {
                when (input.required()) {
                    "R" -> {
                        repeat(columnCount) { input.next() }
                        rows++
                    }
                    "E" -> {
                        require(input.number() == rows) { "Backup row count mismatch" }
                        return
                    }
                    else -> throw IllegalArgumentException("Malformed backup")
                }
            }
        }

        /**
         * Discover durable application tables; Bitcoin scan working tables, market feed caches, device settings and the
         * ledger revision counter are excluded.
         */
        fun discover(db: SqliteDatabase): PortableBackup {
            val tables =
                db
                    .query(
                        "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT IN ($excludedTables) ORDER BY name",
                    ).map { it.single()!! }
            return PortableBackup(tables)
        }
    }

    init {
        require(tables.isNotEmpty() && tables.distinct().size == tables.size)
        require(tables.all { it.isLowerIdentifier() && !it.contains("secret") && !it.contains("credential") })
    }

    /** Streams one consistent snapshot of every durable table into [sink]; other connections keep writing meanwhile. */
    fun export(
        db: SqliteDatabase,
        sink: ByteSink,
    ) = export(db, sink, deviceSync = false)

    internal fun export(
        db: SqliteDatabase,
        sink: ByteSink,
        deviceSync: Boolean,
        credentials: BackupCredentials? = null,
        allowedOmissions: Set<String> = emptySet(),
    ) = db.readTransaction {
        val writeCredentials = credentials?.prepare(db, allowedOmissions)
        val out = FieldWriter(sink)
        out.field(MAGIC)
        out.field(if (credentials == null) FORMAT else CREDENTIAL_FORMAT)
        out.field(
            db
                .query("PRAGMA user_version")
                .single()
                .single(),
        )
        out.field(tables.size.toString())
        tables.forEach { table ->
            val metadata = db.query("PRAGMA table_info($table)")
            require(metadata.none { (it[2] ?: "").uppercase().contains("BLOB") }) { "Binary columns require an explicit backup codec" }
            val columns = metadata.map { it[1]!! }
            require(columns.isNotEmpty() && columns.all { it.isLowerIdentifier() })
            out.field(table)
            out.field(columns.size.toString())
            columns.forEach(out::field)
            var rows = 0L
            var after = Long.MIN_VALUE
            val filter =
                when {
                    deviceSync && table in deviceSyncDerivedTables -> " AND 0"
                    deviceSync && table == "application_settings" -> " AND NOT ($deviceSyncLocalSettings)"
                    else -> ""
                }
            while (true) {
                val page =
                    db.query(
                        "SELECT rowid, ${columns.joinToString(
                            ",",
                        )} FROM $table WHERE rowid > CAST(? AS INTEGER)$filter ORDER BY rowid LIMIT $PAGE",
                        listOf(after.toString()),
                    )
                page.forEach { row ->
                    out.field("R")
                    row.drop(1).forEach(out::field)
                }
                rows += page.size
                if (page.size < PAGE) break
                after = page.last()[0]!!.toLong()
            }
            out.field("E")
            out.field(rows.toString())
        }
        writeCredentials?.invoke(out)
        out.field("END")
        out.flush()
    }

    /** In-memory body (unencrypted), for tests and small data. */
    fun export(db: SqliteDatabase): ByteArray = ByteArraySink().also { export(db, it) }.toByteArray()

    fun restoreToStaging(
        db: SqliteDatabase,
        body: ByteArray,
    ) = restoreToStaging(db, ByteArraySource(body))

    /** Restore into a new, empty database with application-created schemas. The original database is untouched. */
    fun restoreToStaging(
        db: SqliteDatabase,
        source: ByteSource,
    ) = restoreToStaging(db, source, credentials = null)

    internal fun restoreToStaging(
        db: SqliteDatabase,
        source: ByteSource,
        credentials: BackupCredentials?,
    ) {
        val input = FieldReader(source)
        require(input.next() == MAGIC) { "This is not a Valroot backup" }
        val format = input.next()
        require(format == FORMAT || format == CREDENTIAL_FORMAT) { "This backup was made by an unsupported Valroot version" }
        require(format != CREDENTIAL_FORMAT || credentials != null) { "Provider credentials are not allowed in this snapshot" }
        val archiveVersion = input.number().toInt()
        val tableCount = input.number().toInt()
        require(tableCount >= 1) { "Backup table set mismatch" }
        require(tableCount <= tables.size + io.valroot.core.application.LedgerRevision.LOCAL_TABLES.size) { NEWER_VERSION }
        // A row the schema refuses (a missing value, a broken reference) is a damaged backup, like any other.
        try {
            db.transaction {
                val stagingVersion =
                    db
                        .query("PRAGMA user_version")
                        .single()
                        .single()!!
                        .toInt()
                require(archiveVersion <= stagingVersion) { NEWER_VERSION }
                require(archiveVersion == stagingVersion) { NOT_THIS_VERSION }
                val targetTables =
                    db
                        .query(
                            "SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name NOT IN ($excludedTables) ORDER BY name",
                        ).map { it.single()!! }
                require(targetTables.toSet() == tables.toSet()) { "Staging table set mismatch" }
                BitcoinScanStage.SCRATCH_TABLES.forEach { table ->
                    val exists = db.query("SELECT name FROM sqlite_master WHERE type='table' AND name=?", listOf(table)).isNotEmpty()
                    require(!exists || db.query("SELECT COUNT(*) FROM $table").single().single() == "0") { "Staging database is not empty" }
                }
                val expectedVersions = tables.filter { it.endsWith("_schema") }.associateWith { db.query("SELECT * FROM $it") }
                db.execute("PRAGMA defer_foreign_keys = ON")
                tables.asReversed().forEach { table ->
                    val count =
                        db
                            .query("SELECT COUNT(*) FROM $table")
                            .single()
                            .single()!!
                            .toInt()
                    require(count == 0 || table.endsWith("_schema") && count == 1) { "Staging database is not empty" }
                    if (count != 0) db.execute("DELETE FROM $table")
                }
                val restored = mutableSetOf<String>()
                var expectedIndex = 0
                repeat(tableCount) {
                    val table = input.required()
                    // An earlier build backed up the device-local revision counter a later build had added; it is
                    // cache state, so it is read past instead of refused as a newer table.
                    if (table in io.valroot.core.application.LedgerRevision.LOCAL_TABLES) {
                        skipTable(input)
                        return@repeat
                    }
                    val position = tables.indexOf(table)
                    require(position >= 0) { NEWER_VERSION }
                    require(position >= expectedIndex) { "Backup table order mismatch" }
                    expectedIndex = position + 1
                    restored += table
                    val columnCount = input.number().toInt()
                    require(columnCount in 1..1000)
                    val columns = List(columnCount) { input.required() }
                    // A backup made before a column was added lacks it; such a column must be able to stay empty or take
                    // its default. Columns keep their order, and an unknown column is refused.
                    val staged = db.query("PRAGMA table_info($table)")
                    val names = staged.map { it[1]!! }
                    require(columns.all { it in names }) { NEWER_VERSION }
                    require(columns.distinct() == columns && columns == names.filter { it in columns }) { NOT_THIS_VERSION }
                    require(staged.filter { it[1] !in columns }.all { it[3] == "0" || it[4] != null }) { NOT_THIS_VERSION }
                    val insert = "INSERT INTO $table (${columns.joinToString(",")}) VALUES (${List(columnCount) { "?" }.joinToString(",")})"
                    var rows = 0L
                    while (true) {
                        when (input.required()) {
                            "R" -> {
                                val row = List(columnCount) { input.next() }
                                if (table in expectedVersions) {
                                    require(row == expectedVersions.getValue(table).single()) { "Subsystem schema version mismatch" }
                                }
                                db.execute(insert, row)
                                rows++
                            }
                            "E" -> {
                                require(input.number() == rows) { "Backup row count mismatch" }
                                break
                            }
                            else -> throw IllegalArgumentException("Malformed backup")
                        }
                    }
                    if (table in
                        expectedVersions
                    ) {
                        require(rows == expectedVersions.getValue(table).size.toLong()) { "Subsystem schema mismatch" }
                    }
                }
                if (format == CREDENTIAL_FORMAT) requireNotNull(credentials).read(db, input)
                require(input.required() == "END") { "Malformed backup" }
                input.requireEnd()
                // Only tables added after schema 6 began may be absent, from a backup made before they existed.
                require(tables.filter { it !in restored }.none { it in SCHEMA_TABLES }) { "Backup table set mismatch" }
                require(db.query("PRAGMA foreign_key_check").isEmpty())
            }
        } catch (refused: androidx.sqlite.SQLiteException) {
            throw IllegalArgumentException("Damaged backup", refused)
        }
    }
}

interface EncryptingSink : ByteSink {
    fun close()
}
