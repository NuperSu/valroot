package io.valroot.core.storage

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized

/**
 * One connection to a SQLite file, on every platform. SQLite itself is bundled with the app (androidx.sqlite's bundled
 * driver), so Android, desktop and iOS run the same SQLite version with the same settings:
 * - write-ahead logging, so readers continue while another connection writes; the last connection to close checkpoints
 *   and removes the `-wal` file, so a closed database is one self-contained file. While connections stay open (a phone
 *   keeps the app's process for days), each one truncates the log to [WAL_SIZE_LIMIT_BYTES] when it starts over, so a
 *   large transaction such as a price backfill or a full scan does not leave a log of its size on the device;
 * - `synchronous = FULL`, so a committed transaction survives power loss;
 * - a [LOCK_WAIT_MILLIS] wait for another connection's lock (the screen, workers and refreshers each hold their own
 *   connection to the same file) instead of failing at once;
 * - transactions that take the write lock when they begin (`BEGIN IMMEDIATE`), so two writers queue instead of
 *   failing when a reader upgrades; [readTransaction] takes no write lock, so a long read, such as a backup export,
 *   never blocks other connections' writes.
 *
 * Calls are serialized; a transaction's block may call [execute] and [query] on the same thread. A transaction begun
 * inside another is a savepoint of it: its failure undoes only its own writes, it commits with the outer one, and the
 * outer one's kind decides the locking (a write inside a read transaction takes the write lock at its first statement).
 * Every value is read as text, as SQLite converts it.
 */
class BundledSqliteDatabase(
    path: String,
) : SqliteDatabase {
    private val lock = SynchronizedObject()
    private val connection: SQLiteConnection = BundledSQLiteDriver().open(path)
    private var closed = false
    private var depth = 0

    init {
        try {
            connection.execSQL("PRAGMA busy_timeout = $LOCK_WAIT_MILLIS")
            if (path != ":memory:") {
                useWriteAheadLog()
                connection.prepare("PRAGMA journal_size_limit = $WAL_SIZE_LIMIT_BYTES").use { it.step() }
                // Every commit reaches storage before it returns: manual entries and reviewed decisions cannot be
                // downloaded again, so WAL's weaker NORMAL setting (which can lose recent commits on power loss) is not used.
                connection.execSQL("PRAGMA synchronous = FULL")
            }
        } catch (failure: Throwable) {
            connection.close()
            throw failure
        }
    }

    override fun execute(
        sql: String,
        arguments: List<String?>,
    ) = synchronized(lock) {
        open().prepare(sql).use { statement ->
            statement.bind(arguments)
            while (statement.step()) {
                // Drain all result rows to completion.
            }
        }
    }

    override fun query(
        sql: String,
        arguments: List<String?>,
    ): List<List<String?>> =
        synchronized(lock) {
            open().prepare(sql).use { statement ->
                statement.bind(arguments)
                buildList {
                    while (statement.step()) {
                        add((0 until statement.getColumnCount()).map { if (statement.isNull(it)) null else statement.getText(it) })
                    }
                }
            }
        }

    override fun <T> transaction(block: () -> T): T = transaction("BEGIN IMMEDIATE", block)

    /** With write-ahead logging the first read fixes the snapshot, and other connections keep writing meanwhile. */
    override fun <T> readTransaction(block: () -> T): T = transaction("BEGIN DEFERRED", block)

    private fun <T> transaction(
        begin: String,
        block: () -> T,
    ): T =
        synchronized(lock) {
            if (depth > 0) return@synchronized nested(block)
            open().execSQL(begin)
            depth = 1
            try {
                val result = block()
                connection.execSQL("COMMIT")
                result
            } catch (failure: Throwable) {
                // SQLite may already have rolled back (a full disk, for one); the original failure is what matters.
                runCatching { connection.execSQL("ROLLBACK") }
                throw failure
            } finally {
                depth = 0
            }
        }

    private fun <T> nested(block: () -> T): T {
        val savepoint = "nested_$depth"
        connection.execSQL("SAVEPOINT $savepoint")
        depth++
        try {
            val result = block()
            connection.execSQL("RELEASE $savepoint")
            return result
        } catch (failure: Throwable) {
            runCatching {
                connection.execSQL("ROLLBACK TO $savepoint")
                connection.execSQL("RELEASE $savepoint")
            }
            throw failure
        } finally {
            depth--
        }
    }

    /** Writes a transactionally consistent copy of the database to the new file [destination]. */
    fun snapshot(destination: String) =
        synchronized(lock) {
            check(depth == 0) { "Snapshot requires no active transaction" }
            execute("VACUUM INTO ?", listOf(destination))
        }

    override fun close() =
        synchronized(lock) {
            if (!closed) {
                closed = true
                connection.close()
            }
        }

    /**
     * Switches a new file, which SQLite creates in rollback-journal mode, to write-ahead logging. The switch needs the
     * file to itself, and SQLite refuses it at once, without the busy wait, while another connection is writing (workers
     * may open the file at the same time on first launch); so a refusal is retried for up to [LOCK_WAIT_MILLIS]. A file
     * already in WAL mode needs no switch.
     */
    private fun useWriteAheadLog() {
        var waited = 0L
        while (true) {
            try {
                val mode = connection.prepare("PRAGMA journal_mode").use { if (it.step()) it.getText(0) else "" }
                if (mode.equals("wal", ignoreCase = true)) return
                connection.prepare("PRAGMA journal_mode = WAL").use { it.step() }
                return
            } catch (failure: androidx.sqlite.SQLiteException) {
                val locked = failure.message.orEmpty().let { "locked" in it || "busy" in it.lowercase() || "code: 5" in it }
                if (!locked || waited >= LOCK_WAIT_MILLIS) throw failure
                sleepMillis(RETRY_MILLIS)
                waited += RETRY_MILLIS
            }
        }
    }

    private fun open(): SQLiteConnection = if (closed) throw DatabaseClosed() else connection

    private fun SQLiteStatement.bind(arguments: List<String?>) =
        arguments.forEachIndexed { index, value -> if (value == null) bindNull(index + 1) else bindText(index + 1, value) }

    companion object {
        /** How long a statement waits for another connection's lock before failing. */
        const val LOCK_WAIT_MILLIS = 30_000L

        /** The size the write-ahead log is cut back to when it starts over. */
        const val WAL_SIZE_LIMIT_BYTES = 4L * 1024 * 1024
        private const val RETRY_MILLIS = 100L
    }
}
