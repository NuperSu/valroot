package io.valroot.core.backup

import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.core.storage.RawObservation
import io.valroot.core.storage.Store
import io.valroot.core.storage.sha256
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

class BackupTest {
    private fun encrypt(
        body: ByteArray,
        password: String = "password",
    ): ByteArray {
        val out = ByteArraySink()
        BackupEncryption.encrypt(out, password.toCharArray()).apply {
            write(body)
            close()
        }
        return out.toByteArray()
    }

    private fun decrypt(
        file: ByteArray,
        password: String = "password",
    ): ByteArray {
        val source = BackupEncryption.decrypt(ByteArraySource(file), password.toCharArray())
        val out = ByteArraySink()
        val buffer = ByteArray(1000)
        while (true) {
            val count = source.read(buffer, 0, buffer.size)
            if (count < 0) break
            out.write(buffer, 0, count)
        }
        return out.toByteArray()
    }

    @Test fun snapshotAndEncryptionRoundTrip() {
        BundledSqliteDatabase(":memory:").use { source ->
            val store = Store(source)
            store.ingest(
                RawObservation("id", "btc", "tx", "main", "provider", "2026-10-28T00:00:00Z", "payload", "1", sha256("payload"), "{}"),
            )
            val backup = PortableBackup.discover(source)
            val body = backup.export(source)
            val encrypted = encrypt(body)
            assertTrue(!encrypted.decodeToString().contains("payload"))
            assertFails { decrypt(encrypted, "wrong") }
            BundledSqliteDatabase(":memory:").use { staging ->
                val restored = Store(staging)
                backup.restoreToStaging(staging, decrypt(encrypted))
                assertEquals(store.records(), restored.records())
                assertEquals(store.revisions(), restored.revisions())
                assertEquals(store.observations(), restored.observations())
                assertFails { backup.restoreToStaging(staging, body) }
            }
            assertEquals(1, store.records().size)
        }
    }

    @Test fun envelopeStreamsManyChunksAndRejectsTamperingTruncationAndExtension() {
        // Several 64 KiB chunks plus a partial one.
        val body = ByteArray(300_000) { (it * 31 % 251).toByte() }
        val file = encrypt(body)
        assertTrue(decrypt(file).contentEquals(body))

        val flipped = file.copyOf().also { it[it.size / 2] = (it[it.size / 2] + 1).toByte() }
        assertFails { decrypt(flipped) }
        // Cutting the file at a chunk boundary is caught because that chunk was not sealed as the last one.
        val firstFrame = 34 + 4 + 64 * 1024 + 16
        assertFails { decrypt(file.copyOf(firstFrame)) }
        assertFails { decrypt(file.copyOf(file.size - 1)) }
        assertFails { decrypt(file + file.copyOfRange(34, firstFrame)) }
        val otherVersion = file.copyOf().also { it[5] = 2 }
        assertFails { decrypt(otherVersion) }
        // An empty body still has one authenticated final chunk.
        assertTrue(decrypt(encrypt(ByteArray(0))).isEmpty())
    }

    /**
     * Tables added since schema 6 that backups carry. A backup takes every table that is not excluded, so a new table is
     * exported unless someone decides otherwise; adding it here records that it belongs in a backup. A table holding
     * device-only or private data belongs in an exclusion list in [PortableBackup] instead.
     */
    private val exportedSinceSchemaSix =
        setOf(
            "asset_coin_links",
            "asset_visibility",
            "bitcoin_graph_delta_scopes",
            "bitcoin_graph_delta_snapshots",
            "bitcoin_graph_facts",
            "bitcoin_graph_membership",
            "bitcoin_graph_revision_inputs",
            "bitcoin_graph_revision_outputs",
            "bitcoin_graph_revisions",
            "csv_import_rows",
            "csv_imports",
            "evm_chains",
            "evm_recovered",
            "exchange_accounts",
            "exchange_coin_map",
            "exchange_cursors",
            "exchange_import_batches",
            "exchange_import_decisions",
            "exchange_import_events",
            "exchange_import_sources",
            "exchange_rows",
            "exchange_snapshots",
            "exchange_stream_ends",
            "exchange_sync",
            "exchange_transfers",
            "futures_coverage",
            "futures_evidence",
            "futures_records",
            "futures_snapshots",
            "ledger_fee_candidates",
            "ledger_live_transactions",
            "ledger_unallocated_fees",
            "notification_history",
            "price_alerts",
            "price_points",
            "price_series",
            "price_series_assets",
            "solana_block_time_attempts",
            "solana_block_times",
            "solana_epoch_schedule",
            "solana_mints",
            "solana_replay_checkpoints",
            "solana_rewards",
            "solana_scan_state",
            "solana_scheduler",
            "solana_snapshot_targets",
            "solana_snapshots",
            "solana_streams",
            "solana_transactions",
            "solana_valuation_gaps",
            "solana_wallet_transactions",
            "solana_wallets",
        )

    @Test fun everyTableIsDeliberatelyExportedOrExcluded() {
        BundledSqliteDatabase(":memory:").use { db ->
            io.valroot.core.application
                .PortfolioApplication(db) { 0L }
            val exported = PortableBackup.discover(db).tables.toSet()
            val unclassified = exported - PortableBackup.SCHEMA_TABLES - exportedSinceSchemaSix
            assertTrue(unclassified.isEmpty(), "Decide whether these tables belong in backups: ${unclassified.sorted()}")
            // A listed table that no longer exists, or is now excluded, is listed by mistake.
            assertEquals(emptySet(), exportedSinceSchemaSix - exported)
        }
    }

    @Test fun aBackupWithoutTablesAddedSinceSchemaSixRestoresThemEmptyButNotWithoutBaselineTables() {
        BundledSqliteDatabase(":memory:").use { source ->
            io.valroot.core.application
                .PortfolioApplication(source) { 0L }
            val full = PortableBackup.discover(source)
            assertTrue(
                full.tables.containsAll(PortableBackup.SCHEMA_TABLES),
                (PortableBackup.SCHEMA_TABLES - full.tables.toSet()).toString(),
            )
            // Made before the Solana and exchange tables existed.
            val earlier = PortableBackup(full.tables.filterNot { it.startsWith("solana_") || it.startsWith("exchange_") }).export(source)
            val withoutBaseline = PortableBackup(full.tables - "raw_observations").export(source)
            for ((archive, accepted) in listOf(earlier to true, withoutBaseline to false)) {
                BundledSqliteDatabase(":memory:").use { staging ->
                    io.valroot.core.application
                        .PortfolioApplication(staging) { 0L }
                    val result = runCatching { full.restoreToStaging(staging, archive) }
                    assertEquals(accepted, result.isSuccess, result.exceptionOrNull()?.message)
                }
            }
        }
    }

    @Test fun aBackupWithoutAColumnAddedLaterRestoresOnlyIfTheColumnMayStayEmpty() {
        fun archive(drop: String): ByteArray =
            BundledSqliteDatabase(":memory:").use { source ->
                io.valroot.core.application
                    .PortfolioApplication(source) { 0L }
                source.execute("ALTER TABLE $drop")
                PortableBackup.discover(source).export(source)
            }
        for ((drop, accepted) in listOf("evm_chains DROP COLUMN coverage" to true, "solana_transactions DROP COLUMN quality" to false)) {
            BundledSqliteDatabase(":memory:").use { staging ->
                io.valroot.core.application
                    .PortfolioApplication(staging) { 0L }
                val result = runCatching { PortableBackup.discover(staging).restoreToStaging(staging, archive(drop)) }
                assertEquals(accepted, result.isSuccess, "$drop: ${result.exceptionOrNull()?.message}")
            }
        }
    }

    @Test fun aBackupFromANewerVersionSaysToUpdateValroot() {
        fun archive(change: String): ByteArray =
            BundledSqliteDatabase(":memory:").use { source ->
                io.valroot.core.application
                    .PortfolioApplication(source) { 0L }
                source.execute(change)
                PortableBackup.discover(source).export(source)
            }
        for (change in listOf("ALTER TABLE market_prices ADD COLUMN later TEXT", "CREATE TABLE later_feature (id TEXT PRIMARY KEY)")) {
            BundledSqliteDatabase(":memory:").use { staging ->
                io.valroot.core.application
                    .PortfolioApplication(staging) { 0L }
                val result = runCatching { PortableBackup.discover(staging).restoreToStaging(staging, archive(change)) }
                assertEquals(PortableBackup.NEWER_VERSION, result.exceptionOrNull()?.message, change)
            }
        }
    }

    /** An earlier build backed up every table, including the revision counter a later build had added. */
    @Test fun aBackupHoldingTheRevisionCounterRestoresWithoutIt() {
        BundledSqliteDatabase(":memory:").use { source ->
            val app =
                io.valroot.core.application
                    .PortfolioApplication(source) { 0L }
            app.settings.updateOnboarding(io.valroot.core.onboarding.OnboardingAction.Skip)
            app.demo.seed()
            val withCounter = PortableBackup((PortableBackup.discover(source).tables + "ledger_revision").sorted()).export(source)
            BundledSqliteDatabase(":memory:").use { staging ->
                io.valroot.core.application
                    .PortfolioApplication(staging) { 0L }
                PortableBackup.discover(staging).restoreToStaging(staging, withCounter)
                assertEquals(
                    source.query("SELECT COUNT(*) FROM ledger_activities"),
                    staging.query("SELECT COUNT(*) FROM ledger_activities"),
                )
                assertEquals(
                    1,
                    staging
                        .query("SELECT COUNT(*) FROM ledger_revision")
                        .single()
                        .single()!!
                        .toInt(),
                )
            }
        }
    }

    @Test fun restoreRejectsDataAfterTheEndOfTheBody() {
        BundledSqliteDatabase(":memory:").use { source ->
            source.execute("CREATE TABLE item (id TEXT PRIMARY KEY)")
            source.execute("INSERT INTO item VALUES ('one')")
            val backup = PortableBackup.discover(source)
            val body = backup.export(source) + byteArrayOf(0)
            BundledSqliteDatabase(":memory:").use { staging ->
                staging.execute("CREATE TABLE item (id TEXT PRIMARY KEY)")
                assertFails { backup.restoreToStaging(staging, body) }
                assertEquals(0, staging.query("SELECT * FROM item").size)
            }
        }
    }

    @Test fun scanWorkingTablesAreExcludedFromBackups() {
        BundledSqliteDatabase(":memory:").use { source ->
            val store = Store(source)
            store.ingest(
                RawObservation("id", "btc", "tx", "main", "provider", "2026-10-28T00:00:00Z", "payload", "1", sha256("payload"), "{}"),
            )
            val oldArchive = PortableBackup.discover(source).export(source)
            io.valroot.core.bitcoin
                .BitcoinScanStage(
                    source,
                    store,
                    io.valroot.core.ledger
                        .ActivityRepository(source),
                )
            source.execute("INSERT INTO bitcoin_scan_blocks VALUES ('scratch-sensitive', 42, 0)")
            val archiveWithScratch = PortableBackup.discover(source).export(source)
            assertTrue(oldArchive.contentEquals(archiveWithScratch))
            assertTrue(!archiveWithScratch.decodeToString().contains("scratch-sensitive"))
            BundledSqliteDatabase(":memory:").use { staging ->
                val target = Store(staging)
                io.valroot.core.bitcoin
                    .BitcoinScanStage(
                        staging,
                        target,
                        io.valroot.core.ledger
                            .ActivityRepository(staging),
                    )
                val backup = PortableBackup.discover(staging)
                staging.execute("INSERT INTO bitcoin_scan_blocks VALUES ('unrelated', 42, 0)")
                assertFails { backup.restoreToStaging(staging, oldArchive) }
                staging.execute("DELETE FROM bitcoin_scan_blocks")
                backup.restoreToStaging(staging, oldArchive)
                assertEquals(store.records(), target.records())
                assertEquals("0", staging.query("SELECT COUNT(*) FROM bitcoin_scan_blocks").single().single())
            }
        }
    }

    @Test fun importPreviewJournalAndRollback() {
        BundledSqliteDatabase(":memory:").use { db ->
            db.execute("CREATE TABLE imported (id TEXT PRIMARY KEY, value TEXT NOT NULL)")
            val journal = ImportJournal(db)
            val importer =
                object : RowImporter<Pair<String, String>> {
                    override fun parse(row: String): Pair<String, String> {
                        val parts = row.split('=')
                        require(parts.size == 2 && parts[0].isNotBlank())
                        return parts[0] to parts[1]
                    }

                    override fun key(value: Pair<String, String>) = value.first
                }
            val preview = importer.preview(listOf("a=1", "invalid", "a=1", "b=2"))
            assertEquals(2, preview.valid.size)
            assertEquals(2, preview.diagnostics.size)

            fun apply(row: Pair<String, String>) {
                db.execute("INSERT INTO imported VALUES (?, ?)", listOf(row.first, row.second))
            }
            assertEquals(2, journal.commit("csv", importer, preview, { it.second }, ::apply))
            assertEquals(0, journal.commit("csv", importer, preview, { it.second }, ::apply))
            val conflict = importer.preview(listOf("c=3", "a=changed"))
            assertFails { journal.commit("csv", importer, conflict, { it.second }, ::apply) }
            assertEquals(2, db.query("SELECT * FROM imported").size)
        }
    }

    @Test fun interruptedRestoreRollsBackAndCorruptionIsRejected() {
        BundledSqliteDatabase(":memory:").use { source ->
            source.execute("CREATE TABLE item (id TEXT PRIMARY KEY)")
            source.execute("INSERT INTO item VALUES ('one')")
            source.execute("INSERT INTO item VALUES ('two')")
            val backup = PortableBackup.discover(source)
            val archive = backup.export(source)
            BundledSqliteDatabase(":memory:").use { staging ->
                staging.execute("CREATE TABLE item (id TEXT PRIMARY KEY)")
                var inserts = 0
                val interrupted =
                    object : io.valroot.core.storage.SqliteDatabase by staging {
                        override fun execute(
                            sql: String,
                            arguments: List<String?>,
                        ) {
                            if (sql.startsWith("INSERT INTO item") && ++inserts == 2) error("simulated interruption")
                            staging.execute(sql, arguments)
                        }
                    }
                assertFails { backup.restoreToStaging(interrupted, archive) }
                assertEquals(0, staging.query("SELECT * FROM item").size)
                assertFails { backup.restoreToStaging(staging, archive.copyOf(archive.size - 1) + "X".encodeToByteArray()) }
                assertEquals(2, source.query("SELECT * FROM item").size)
            }
        }
    }

    @Test fun secretTablesRequireExplicitPolicy() {
        BundledSqliteDatabase(":memory:").use { db ->
            db.execute("CREATE TABLE credentials (id TEXT)")
            assertFails { PortableBackup.discover(db) }
        }
    }

    @Test fun completeFinancialStateRoundTripsWithRelationshipsAndUnknownValues() {
        fun setup(db: io.valroot.core.storage.SqliteDatabase) {
            Store(db)
            io.valroot.core.market
                .MarketRepository(db)
            io.valroot.core.reconcile
                .OverlayRepository(db)
            io.valroot.core.accounting
                .TreatmentRepository(db)
            ImportJournal(db)
        }
        BundledSqliteDatabase(":memory:").use { source ->
            setup(source)
            source.execute("INSERT INTO owners VALUES ('owner','Alice')")
            source.execute("INSERT INTO accounts VALUES ('account','owner','Wallet','WALLET',NULL)")
            source.execute("INSERT INTO portfolios VALUES ('portfolio','Main','USD')")
            source.execute("INSERT INTO portfolio_accounts VALUES ('portfolio','account')")
            source.execute("INSERT INTO market_assets VALUES ('btc','NATIVE','btc','btc','')")
            source.execute("INSERT INTO market_metadata VALUES ('btc',0,'BTC','Bitcoin',8)")
            source.execute("INSERT INTO ledger_activities VALUES ('activity',0,'1','a','DEPOSIT','CONFIRMED',NULL,1)")
            source.execute("INSERT INTO ledger_movements VALUES ('activity',0,0,'event','account','btc','123456789','TRANSFER',NULL)")
            source.execute("INSERT INTO ledger_activities VALUES ('activity2',0,'1','b','DEPOSIT','CONFIRMED',NULL,1)")
            source.execute("INSERT INTO ledger_movements VALUES ('activity2',0,0,'event2','account','btc','123456789','TRANSFER',NULL)")
            source.execute("INSERT INTO duplicate_decisions VALUES ('activity','activity2',0,'activity','ACCEPTED')")
            source.execute("INSERT INTO overlay_revisions VALUES ('activity',0,'label','note',NULL)")
            source.execute("INSERT INTO accounting_treatments VALUES ('activity',0,'ACQUIRE','event',NULL,NULL,NULL,0,NULL)")
            val backup = PortableBackup.discover(source)
            val archive = backup.export(source)
            BundledSqliteDatabase(":memory:").use { staging ->
                setup(staging)
                backup.restoreToStaging(staging, archive)
                assertTrue(archive.contentEquals(backup.export(staging)))
                assertEquals(listOf(listOf(null, null)), staging.query("SELECT numerator, denominator FROM accounting_treatments"))
                assertEquals("note", staging.query("SELECT note FROM overlay_revisions").single().single())
                val ledger =
                    io.valroot.core.ledger
                        .ActivityRepository(staging)
                        .current()
                val effective =
                    io.valroot.core.reconcile
                        .OverlayRepository(staging)
                        .replayForLedger(ledger)
                assertEquals(1, effective.activities.size)
                val actions =
                    effective.activities.flatMap {
                        io.valroot.core.accounting.LedgerAccounting.actions(
                            it.activity,
                            io.valroot.core.accounting
                                .TreatmentRepository(staging)
                                .load(it.activity.id),
                        )
                    }
                val report =
                    io.valroot.core.accounting.FifoAccounting.calculate(
                        actions,
                        mapOf(
                            io.valroot.core.model
                                .AccountId("account") to
                                io.valroot.core.model
                                    .OwnerId("owner"),
                        ),
                        io.valroot.core.model
                            .AssetId("usd"),
                    )
                assertEquals(null, report.lots.single().basis)
                assertEquals(
                    "123456789",
                    report.lots
                        .single()
                        .quantity
                        .toString(),
                )
            }
        }
    }

    @Test fun restoreRejectsSchemaVersionMismatchWithoutChangingStaging() {
        BundledSqliteDatabase(":memory:").use { source ->
            source.execute("CREATE TABLE example_schema (version INTEGER NOT NULL)")
            source.execute("INSERT INTO example_schema VALUES (1)")
            source.execute("CREATE TABLE data (id TEXT)")
            source.execute("INSERT INTO data VALUES ('saved')")
            val backup = PortableBackup.discover(source)
            val archive = backup.export(source)
            BundledSqliteDatabase(":memory:").use { staging ->
                staging.execute("CREATE TABLE example_schema (version INTEGER NOT NULL)")
                staging.execute("INSERT INTO example_schema VALUES (2)")
                staging.execute("CREATE TABLE data (id TEXT)")
                assertFails { backup.restoreToStaging(staging, archive) }
                assertEquals("2", staging.query("SELECT version FROM example_schema").single().single())
                assertTrue(staging.query("SELECT * FROM data").isEmpty())
            }
        }
    }

    @Test fun anArchiveFromAnotherSchemaVersionIsRejected() {
        BundledSqliteDatabase(":memory:").use { source ->
            Store(source)
            source.execute("INSERT INTO owners VALUES ('owner','Alice')")
            for (version in listOf("5", "7")) {
                source.execute("PRAGMA user_version = $version")
                val archive = PortableBackup.discover(source).export(source)
                BundledSqliteDatabase(":memory:").use { staging ->
                    Store(staging)
                    assertFails { PortableBackup.discover(staging).restoreToStaging(staging, archive) }
                    assertEquals("0", staging.query("SELECT COUNT(*) FROM owners").single().single())
                }
            }
        }
    }
}
