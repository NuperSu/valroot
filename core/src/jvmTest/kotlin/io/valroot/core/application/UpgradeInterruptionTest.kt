package io.valroot.core.application

import io.valroot.core.backup.PortableBackup
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.core.storage.SqliteDatabase
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Opening a database an earlier build left upgrades it in place: tables and columns added since are created, and saved
 * data is read again where a reader changed. An upgrade stopped at any write (the app killed, the disk full) must leave
 * a database the next start opens and finishes upgrading, with every saved activity and balance intact.
 */
class UpgradeInterruptionTest {
    private val now = 1_800_000_000_000L

    /** Fails the [failAt]th write statement (1-based); counts writes in [writes]. */
    private class Interrupted(
        private val inner: BundledSqliteDatabase,
        private val failAt: Int,
    ) : SqliteDatabase by inner {
        var writes = 0

        override fun execute(
            sql: String,
            arguments: List<String?>,
        ) {
            if (++writes == failAt) throw java.io.IOException("No space left on device")
            inner.execute(sql, arguments)
        }

        override fun <T> transaction(block: () -> T): T = inner.transaction(block)

        override fun <T> readTransaction(block: () -> T): T = inner.readTransaction(block)
    }

    /**
     * A database as an early schema-6 build left it: demo data in the tables every such database has, without the
     * tables, columns and triggers added later.
     */
    private fun olderDatabase(path: Path): Saved =
        BundledSqliteDatabase(path.toString()).use { db ->
            val app = PortfolioApplication(db) { now }
            app.settings.updateOnboarding(OnboardingAction.Skip)
            app.demo.seed()
            val before = saved(app)
            val kept = PortableBackup.SCHEMA_TABLES + listOf("ledger_unallocated_fees", "ledger_fee_candidates")
            db.execute("PRAGMA foreign_keys = OFF")
            db.query("SELECT name FROM sqlite_master WHERE type='trigger'").forEach { db.execute("DROP TRIGGER ${it.single()}") }
            db
                .query("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%'")
                .map { it.single()!! }
                .filter { it !in kept && !it.startsWith("bitcoin_graph_") }
                .forEach { db.execute("DROP TABLE $it") }
            db.execute("DROP INDEX market_prices_revision")
            db.execute("ALTER TABLE market_prices DROP COLUMN revision")
            before
        }

    private data class Saved(
        val activities: Int,
        val balances: Map<String, String>,
    )

    private fun saved(app: PortfolioApplication) =
        app.snapshot().let { snapshot ->
            Saved(
                snapshot.activityTotal,
                snapshot.balances.quantities.entries
                    .associate { "${it.key}" to "${it.value}" },
            )
        }

    @Test fun anUpgradeStoppedAtAnyWriteFinishesOnTheNextStart() {
        val directory = Files.createTempDirectory("valroot-upgrade")
        try {
            val older = directory.resolve("older.sqlite")
            val before = olderDatabase(older)
            // The upgrade without interruption: how many writes it makes, and what the upgraded data says.
            val copy = directory.resolve("portfolio.sqlite")
            Files.copy(older, copy)
            val (writes, expected) =
                BundledSqliteDatabase(copy.toString()).use { db ->
                    val counting = Interrupted(db, failAt = 0)
                    val app = PortfolioApplication(counting) { now }
                    counting.writes to saved(app)
                }
            assertTrue(writes > 10, "the upgrade writes ($writes)")
            // Upgrading changes no saved activity or balance.
            assertEquals(before, expected)
            assertTrue(before.activities > 0)
            for (failAt in 1..writes) {
                Files.copy(older, copy, StandardCopyOption.REPLACE_EXISTING)
                listOf("-wal", "-shm").forEach { Files.deleteIfExists(Path.of("$copy$it")) }
                BundledSqliteDatabase(copy.toString()).use { db ->
                    val stopped = runCatching { saved(PortfolioApplication(Interrupted(db, failAt)) { now }) }
                    assertTrue(stopped.isFailure, "write $failAt of $writes stops the upgrade")
                }
                BundledSqliteDatabase(copy.toString()).use { db ->
                    assertEquals(expected, saved(PortfolioApplication(db) { now }), "after stopping at write $failAt of $writes")
                }
            }
        } finally {
            directory.toFile().deleteRecursively()
        }
    }
}
