package io.valroot.core.storage

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** Every check level opens a sound database and keeps its data; none leaves a transaction open. */
class StorageCheckTest {
    @Test fun eachCheckLevelOpensAnExistingDatabase() {
        val file = Files.createTempFile("storage-check", ".sqlite")
        try {
            BundledSqliteDatabase(file.toString()).use { Store(it) }
            for (check in StorageCheck.entries) {
                BundledSqliteDatabase(file.toString()).use { db ->
                    Store(db, check)
                    // A write right after opening proves no check left the connection inside a transaction.
                    db.transaction { db.execute("INSERT INTO owners VALUES (?, ?)", listOf("owner-${check.name}", check.name)) }
                }
            }
            BundledSqliteDatabase(file.toString()).use { db ->
                assertEquals(
                    StorageCheck.entries.size,
                    db
                        .query("SELECT COUNT(*) FROM owners")
                        .single()
                        .single()!!
                        .toInt(),
                )
            }
        } finally {
            Files.deleteIfExists(file)
            Files.deleteIfExists(file.resolveSibling(file.fileName.toString() + "-wal"))
            Files.deleteIfExists(file.resolveSibling(file.fileName.toString() + "-shm"))
        }
    }

    @Test fun onlyTheFirstSuccessfulOpenIsChecked() {
        val once = StorageCheckOnce()
        val seen = mutableListOf<StorageCheck>()
        assertFailsWith<IllegalStateException> {
            once.open<Unit> {
                seen += it
                error("corrupt")
            }
        }
        once.open { seen += it }
        once.open { seen += it }
        assertEquals(listOf(StorageCheck.QUICK, StorageCheck.QUICK, StorageCheck.NONE), seen)
    }
}
