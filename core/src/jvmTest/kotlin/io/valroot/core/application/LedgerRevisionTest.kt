package io.valroot.core.application

import io.valroot.core.bitcoin.BITCOIN_ASSET
import io.valroot.core.holdings.BalanceKey
import io.valroot.core.ledger.Activity
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.ledger.Movement
import io.valroot.core.ledger.MovementRole
import io.valroot.core.model.AccountId
import io.valroot.core.model.ActivityId
import io.valroot.core.model.AtomicAmount
import io.valroot.core.model.EventId
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.OwnerId
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.Owner
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.core.storage.SqliteDatabase
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

// A json_each(...) table-valued function supplies rows, but has no mutable state to watch.
private val tableReference = Regex("""(?i)\b(?:FROM|JOIN)\s+(?!json_each\s*\()([a-z_][a-z0-9_]*)""")

private fun readTables(sql: String): Sequence<String> = tableReference.findAll(sql).map { it.groupValues[1].lowercase() }

/** Cached ledgers and holdings follow every connection's writes, and one read sees one state of the database. */
class LedgerRevisionTest {
    private val account = AccountId("main")

    private fun deposit(
        id: String,
        units: String,
    ) = Activity(
        ActivityId(id),
        1_700_000_000_000L,
        id,
        ActivityKind.DEPOSIT,
        ActivityStatus.CONFIRMED,
        listOf(Movement(EventId(id), account, AtomicAmount(BITCOIN_ASSET, ExactInteger.parse(units)), MovementRole.TRANSFER)),
        emptySet(),
        null,
        true,
    )

    private fun PortfolioSnapshot.bitcoin() = balances.quantities[BalanceKey(account, BITCOIN_ASSET)]?.toString()

    private fun withFile(block: (String) -> Unit) {
        val file = Files.createTempFile("valroot-revision", ".sqlite")
        try {
            block(file.toString())
        } finally {
            listOf("", "-wal", "-shm").forEach { Files.deleteIfExists(Path.of(file.toString() + it)) }
        }
    }

    private fun PortfolioApplication.prepare() {
        settings.updateOnboarding(OnboardingAction.Skip)
        accounts.saveOwner(Owner(OwnerId("owner"), "Owner"))
        accounts.saveAccount(Account(account, OwnerId("owner"), "Main", AccountKind.ACCOUNT))
    }

    @Test fun anotherConnectionsWriteShowsWithoutAReload() =
        withFile { path ->
            BundledSqliteDatabase(path).use { screenDb ->
                BundledSqliteDatabase(path).use { workerDb ->
                    val screen = PortfolioApplication(screenDb) { 1_800_000_000_000L }
                    screen.prepare()
                    screen.transactions.saveManualActivity(deposit("first", "5000"))
                    assertEquals("5000", screen.snapshot().bitcoin())
                    val worker = PortfolioApplication(workerDb) { 1_800_000_000_000L }
                    worker.transactions.saveManualActivity(deposit("second", "7000"))
                    val after = screen.snapshot()
                    assertEquals("12000", after.bitcoin())
                    assertEquals(2, after.activityTotal)
                    val holdings =
                        screen.analytics
                            .accountOverview()
                            .single { it.account.id == account }
                            .holdings
                    assertEquals(
                        "12000",
                        holdings
                            .single { it.asset == BITCOIN_ASSET }
                            .amount.atomicUnits
                            .toString(),
                    )
                }
            }
        }

    /** A commit from another connection in the middle of a snapshot shows in neither part of it, or in both. */
    @Test fun aSnapshotDoesNotMixStatesWhenAnotherConnectionCommitsMidway() =
        withFile { path ->
            BundledSqliteDatabase(path).use { workerDb ->
                val screenDb = Interrupting(BundledSqliteDatabase(path))
                screenDb.use {
                    val screen = PortfolioApplication(screenDb) { 1_800_000_000_000L }
                    screen.prepare()
                    screen.transactions.saveManualActivity(deposit("first", "5000"))
                    screen.snapshot()
                    val worker = PortfolioApplication(workerDb) { 1_800_000_000_000L }
                    // After the snapshot has read the ledger, the worker saves a deposit and rebuilds the shared holdings.
                    screenDb.interruption = {
                        worker.transactions.saveManualActivity(deposit("second", "7000"))
                        assertEquals("12000", worker.snapshot().bitcoin())
                    }
                    val during = screen.snapshot()
                    assertTrue(screenDb.interrupted)
                    assertEquals(1, during.activityTotal)
                    assertEquals("5000", during.bitcoin())
                    val after = screen.snapshot()
                    assertEquals(2, after.activityTotal)
                    assertEquals("12000", after.bitcoin())
                }
            }
        }

    /** A ledger read inside a transaction that rolls back is not kept as the ledger of a later, different state. */
    @Test fun aRolledBackChangeLeavesNoCachedLedgerOrHoldings() {
        BundledSqliteDatabase(":memory:").use { db ->
            val app = PortfolioApplication(db) { 1_800_000_000_000L }
            app.prepare()
            app.transactions.saveManualActivity(deposit("first", "5000"))
            assertEquals("5000", app.snapshot().bitcoin())
            assertFailsWith<IllegalStateException> {
                db.transaction {
                    app.transactions.saveManualActivity(deposit("undone", "9000"))
                    assertEquals("14000", app.snapshot().bitcoin())
                    error("undo")
                }
            }
            val after = app.snapshot()
            assertEquals("5000", after.bitcoin())
            assertEquals(1, after.activityTotal)
        }
    }

    /** Every table the ledger replay reads raises the revision when it changes, and the counter stays out of backups. */
    @Test fun tableReadRecorderSkipsJsonRowsButKeepsNamedJoins() {
        val sql =
            "SELECT m.* FROM json_each(?) page CROSS JOIN ledger_movements m ON m.activity_id=page.value " +
                "JOIN JSON_EACH (?) scope ON m.account_id=scope.value JOIN ledger_sources s ON m.activity_id=s.activity_id"
        assertEquals(setOf("ledger_movements", "ledger_sources"), readTables(sql).toSet())
        assertEquals(setOf("json_each", "ledger_activities"), readTables("SELECT * FROM json_each JOIN ledger_activities").toSet())
    }

    @Test fun theRevisionWatchesEveryTableTheLedgerReplayReads() {
        val db = Recording(BundledSqliteDatabase(":memory:"))
        db.use {
            val app = PortfolioApplication(db) { 1_800_000_000_000L }
            app.settings.updateOnboarding(OnboardingAction.Skip)
            app.demo.seed()
            app.reload()
            db.reads.clear()
            app.analytics.firstHistoryActivity()
            // The holdings projection is built from the ledger, and ownership is read to scope the result.
            val read =
                db.reads.filterNot { it.startsWith("holdings_") }.toSet() -
                    setOf("ledger_revision", "overlay_replay_seen", "accounts", "owners", "portfolios")
            val ownership = setOf("ownership_tags", "portfolio_accounts", "portfolio_owners", "targets")
            assertTrue(
                LedgerRevision.TABLES.containsAll(read - ownership),
                "Unwatched: ${read - ownership - LedgerRevision.TABLES.toSet()}",
            )
            val triggers =
                db
                    .query(
                        "SELECT tbl_name FROM sqlite_master WHERE type='trigger' AND name LIKE '%_revision_%'",
                    ).map { it.single() }
            LedgerRevision.TABLES.forEach { table -> assertEquals(3, triggers.count { it == table }, table) }
            assertTrue(
                io.valroot.core.backup.PortableBackup
                    .discover(db)
                    .tables
                    .none { it in LedgerRevision.LOCAL_TABLES },
            )
            val before = LedgerRevision.current(db)
            app.backup.wipe()
            assertTrue(LedgerRevision.current(db) != before)
            assertEquals(
                1,
                db
                    .query("SELECT COUNT(*) FROM ledger_revision")
                    .single()
                    .single()!!
                    .toInt(),
            )
        }
    }

    /** Runs [interruption] once, on the first holdings read after it is set. */
    private class Interrupting(
        private val inner: BundledSqliteDatabase,
    ) : SqliteDatabase by inner {
        var interruption: (() -> Unit)? = null
        var interrupted = false

        override fun query(
            sql: String,
            arguments: List<String?>,
        ): List<List<String?>> {
            val pending = interruption
            if (pending != null && "holdings_balances" in sql) {
                interruption = null
                pending()
                interrupted = true
            }
            return inner.query(sql, arguments)
        }

        override fun <T> transaction(block: () -> T): T = inner.transaction(block)

        override fun <T> readTransaction(block: () -> T): T = inner.readTransaction(block)
    }

    /** Records the tables each query reads. */
    private class Recording(
        private val inner: BundledSqliteDatabase,
    ) : SqliteDatabase by inner {
        val reads = mutableSetOf<String>()

        override fun query(
            sql: String,
            arguments: List<String?>,
        ): List<List<String?>> {
            reads += readTables(sql)
            return inner.query(sql, arguments)
        }

        override fun <T> transaction(block: () -> T): T = inner.transaction(block)

        override fun <T> readTransaction(block: () -> T): T = inner.readTransaction(block)
    }
}
