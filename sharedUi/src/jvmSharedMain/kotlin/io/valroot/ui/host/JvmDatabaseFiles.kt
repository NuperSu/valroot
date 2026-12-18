package io.valroot.ui.host

import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/** [DatabaseFiles] for the live database at [live] on a JVM host (Android or desktop). */
class JvmDatabaseFiles(
    private val live: Path,
) : DatabaseFiles {
    override fun createStaging(): String = Files.createTempFile(live.parent, "restore-", ".sqlite").toString()

    override fun flush(path: String) = FileChannel.open(Path.of(path), StandardOpenOption.WRITE).use { it.force(true) }

    override fun walIsEmpty(): Boolean =
        io.valroot.core.storage
            .walIsEmpty(live)

    /**
     * Windows refuses to replace a file another program (a virus scanner, the search indexer) briefly holds open, so a
     * refused replacement is retried for up to [REPLACE_WAIT_MILLIS]; a missing file is not retried.
     */
    override fun replaceLive(staging: String) {
        var waited = 0L
        while (true) {
            try {
                Files.move(Path.of(staging), live, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                return
            } catch (refused: java.nio.file.FileSystemException) {
                val busy =
                    refused !is java.nio.file.NoSuchFileException && refused !is java.nio.file.AtomicMoveNotSupportedException
                if (!busy || waited >= REPLACE_WAIT_MILLIS) throw refused
                Thread.sleep(REPLACE_RETRY_MILLIS)
                waited += REPLACE_RETRY_MILLIS
            }
        }
    }

    /** Deletes [path] with any write-ahead log and shared-memory file SQLite left beside it. */
    override fun delete(path: String) {
        for (suffix in listOf("", "-wal", "-shm", "-journal")) Files.deleteIfExists(Path.of(path + suffix))
    }

    companion object {
        private val scratch =
            Regex(
                """(?:restore-[0-9]+\.sqlite(?:-(?:wal|shm|journal))?|\.valroot-(?:device-(?:sync|input|output|base)|download)-[0-9]+\.tmp)""",
            )

        /** Run once with exclusive ownership, before any restore or device sync can start. */
        fun clearAbandonedStaging(directory: Path) {
            if (!Files.isDirectory(directory)) return
            Files.newDirectoryStream(directory).use { entries ->
                entries
                    .filter { scratch.matches(it.fileName.toString()) && !Files.isDirectory(it) }
                    .forEach { Files.deleteIfExists(it) }
            }
        }

        private const val REPLACE_WAIT_MILLIS = 3_000L
        private const val REPLACE_RETRY_MILLIS = 100L
    }
}
