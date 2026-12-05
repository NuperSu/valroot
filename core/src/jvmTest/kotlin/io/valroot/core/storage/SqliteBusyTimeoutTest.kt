package io.valroot.core.storage

import java.nio.file.Files
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SqliteBusyTimeoutTest {
    /** Commits must survive power loss: WAL with FULL synchronization (2), not NORMAL (1). */
    @Test fun aFileDatabaseSyncsEveryCommit() {
        val file = Files.createTempFile("valroot-durable", ".sqlite")
        try {
            BundledSqliteDatabase(file.toString()).use { db ->
                assertEquals("wal", db.query("PRAGMA journal_mode").single().single())
                assertEquals("2", db.query("PRAGMA synchronous").single().single())
            }
        } finally {
            listOf("", "-wal", "-shm").forEach {
                Files.deleteIfExists(
                    java.nio.file.Path
                        .of(file.toString() + it),
                )
            }
        }
    }

    /**
     * While another connection keeps the file open, as a phone's long-lived process does, the log of a large
     * transaction is cut back once the log starts over instead of keeping that transaction's size.
     */
    @Test fun aLargeTransactionsLogIsCutBackWhileTheFileStaysOpen() {
        val file = Files.createTempFile("valroot-wal-limit", ".sqlite")
        val wal =
            java.nio.file.Path
                .of("$file-wal")
        try {
            BundledSqliteDatabase(file.toString()).use { keeper ->
                BundledSqliteDatabase(file.toString()).use { db ->
                    db.execute("CREATE TABLE t (v TEXT)")
                    val chunk = "x".repeat(4_000)
                    db.transaction { repeat(5_000) { db.execute("INSERT INTO t VALUES (?)", listOf(chunk)) } }
                    assertTrue(Files.size(wal) > 2 * BundledSqliteDatabase.WAL_SIZE_LIMIT_BYTES, "log ${Files.size(wal)}")
                    db.query("PRAGMA wal_checkpoint(PASSIVE)")
                    db.execute("INSERT INTO t VALUES ('a')")
                    assertTrue(Files.size(wal) <= BundledSqliteDatabase.WAL_SIZE_LIMIT_BYTES, "log ${Files.size(wal)}")
                }
                assertEquals("5001", keeper.query("SELECT COUNT(*) FROM t").single().single())
            }
        } finally {
            listOf("", "-wal", "-shm").forEach {
                Files.deleteIfExists(
                    java.nio.file.Path
                        .of(file.toString() + it),
                )
            }
        }
    }

    /** A file from an earlier version is in rollback-journal mode; opening it beside a writer must wait, not fail. */
    @Test fun openingARollbackJournalFileBesideAWriterWaitsToSwitchItToWal() {
        val file = Files.createTempFile("valroot-journal", ".sqlite")
        try {
            BundledSqliteDatabase(file.toString()).use { writer ->
                writer.query("PRAGMA journal_mode = DELETE")
                writer.execute("CREATE TABLE t (v TEXT)")
                val started = java.util.concurrent.CountDownLatch(1)
                val holder =
                    thread {
                        writer.transaction {
                            writer.execute("INSERT INTO t VALUES ('a')")
                            started.countDown()
                            Thread.sleep(1_000)
                        }
                    }
                started.await()
                BundledSqliteDatabase(file.toString()).use { reader ->
                    assertEquals("1", reader.query("SELECT COUNT(*) FROM t").single().single())
                    assertEquals("wal", reader.query("PRAGMA journal_mode").single().single())
                }
                holder.join()
            }
        } finally {
            listOf("", "-wal", "-shm", "-journal").forEach {
                Files.deleteIfExists(
                    java.nio.file.Path
                        .of(file.toString() + it),
                )
            }
        }
    }

    @Test fun aSecondConnectionWaitsForAWriterInsteadOfFailing() {
        val file = Files.createTempFile("valroot-busy", ".sqlite")
        try {
            BundledSqliteDatabase(file.toString()).use { first ->
                BundledSqliteDatabase(file.toString()).use { second ->
                    assertEquals("30000", second.query("PRAGMA busy_timeout").single().single())
                    first.execute("CREATE TABLE t (v TEXT)")
                    val writer =
                        thread {
                            first.transaction {
                                first.execute("INSERT INTO t VALUES ('a')")
                                Thread.sleep(500)
                            }
                        }
                    Thread.sleep(100)
                    // Without a busy timeout this write fails immediately with SQLITE_BUSY.
                    second.execute("INSERT INTO t VALUES ('b')")
                    writer.join()
                    assertEquals(2, second.query("SELECT v FROM t").size)
                }
            }
        } finally {
            Files.deleteIfExists(file)
        }
    }

    /** A backup streaming to a slow destination keeps its snapshot without holding the write lock. */
    @Test fun aSlowBackupExportDoesNotBlockAnotherConnectionsWrites() {
        val file = Files.createTempFile("valroot-export", ".sqlite")
        try {
            BundledSqliteDatabase(file.toString()).use { exporter ->
                BundledSqliteDatabase(file.toString()).use { writer ->
                    exporter.execute("CREATE TABLE t (v TEXT)")
                    exporter.execute("INSERT INTO t VALUES ('a')")
                    val writing = java.util.concurrent.CountDownLatch(1)
                    val written = java.util.concurrent.CountDownLatch(1)
                    val body = java.io.ByteArrayOutputStream()
                    val export =
                        thread {
                            io.valroot.core.backup.PortableBackup(listOf("t")).export(exporter) { bytes, offset, length ->
                                writing.countDown()
                                check(written.await(10, java.util.concurrent.TimeUnit.SECONDS)) { "The write waited for the export" }
                                body.write(bytes, offset, length)
                            }
                        }
                    writing.await()
                    val started = System.nanoTime()
                    writer.execute("INSERT INTO t VALUES ('b')")
                    written.countDown()
                    export.join()
                    assertTrue(System.nanoTime() - started < 5_000_000_000L)
                    assertEquals(2, writer.query("SELECT v FROM t").size)
                    assertTrue(body.size() > 0)
                }
            }
        } finally {
            listOf("", "-wal", "-shm").forEach {
                Files.deleteIfExists(
                    java.nio.file.Path
                        .of(file.toString() + it),
                )
            }
        }
    }
}
