package io.valroot.desktop

import java.awt.FileDialog
import java.awt.Frame
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/** Native file selection for encrypted portable backups, exports and CSV imports. */
class BackupFiles {
    companion object {
        /**
         * True while a file picker is open. The native picker is a window of another process on some systems, so the
         * app loses focus to it; the privacy lock then only remembers when instead of locking at once.
         */
        @Volatile
        var choosing: Boolean = false
            private set

        private fun <T> picking(block: () -> T): T {
            choosing = true
            return try {
                block()
            } finally {
                choosing = false
            }
        }
    }

    fun chooseExportDestination(name: String): Path? = choose(FileDialog.SAVE, "Export file", name)

    fun chooseBackupDestination(): Path? =
        choose(
            FileDialog.SAVE,
            "Save encrypted backup",
            io.valroot.ui.host
                .backupFileName(System.currentTimeMillis()),
        )

    /** Lists only Valroot backups (`.valroot`). */
    fun chooseBackup(): Path? = choose(FileDialog.LOAD, "Restore encrypted backup", extension = ".valroot")

    fun chooseImport(): Path? = choose(FileDialog.LOAD, "Import CSV file")

    /** Selects exchange exports together so overlapping reports can be reviewed as one batch. */
    fun chooseExchangeExports(): List<Path> {
        val dialog = FileDialog(null as Frame?, "Import exchange exports", FileDialog.LOAD)
        return try {
            dialog.isMultipleMode = true
            dialog.setFilenameFilter { _, name -> name.substringAfterLast('.').lowercase() in setOf("csv", "xlsx", "zip", "xls") }
            picking { dialog.isVisible = true }
            dialog.files.map { it.toPath() }
        } finally {
            dialog.dispose()
        }
    }

    private fun choose(
        mode: Int,
        title: String,
        name: String = "valroot-backup.enc",
        extension: String? = null,
    ): Path? {
        val dialog = FileDialog(null as Frame?, title, mode)
        try {
            if (mode == FileDialog.SAVE) dialog.file = name
            extension?.let { wanted -> dialog.setFilenameFilter { _, file -> file.endsWith(wanted, ignoreCase = true) } }
            picking { dialog.isVisible = true }
            val name = dialog.file ?: return null
            return Path.of(dialog.directory, name)
        } finally {
            dialog.dispose()
        }
    }
}

/**
 * Writes [bytes] to [path] whole or not at all: a temporary file beside it, readable only by the user, replaces the
 * destination once complete. An export holds portfolio amounts, so it is not left readable to other users.
 */
internal fun writePrivately(
    path: Path,
    bytes: ByteArray,
) {
    writePrivately(path) { it.write(bytes) }
}

internal fun writePrivately(
    path: Path,
    write: (java.io.OutputStream) -> Unit,
) {
    val directory = path.toAbsolutePath().parent
    val temporary = createPrivateExport(directory)
    try {
        Files.newOutputStream(temporary).buffered().use(write)
        replaceDurably(temporary, path)
    } finally {
        Files.deleteIfExists(temporary)
    }
}

/**
 * Moves the complete file [temporary] over [path], first forcing its contents to disk so a power loss cannot leave a
 * truncated file in place of the earlier one.
 */
internal fun replaceDurably(
    temporary: Path,
    path: Path,
) {
    java.nio.channels.FileChannel
        .open(temporary, java.nio.file.StandardOpenOption.WRITE)
        .use { it.force(true) }
    try {
        Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } catch (_: AtomicMoveNotSupportedException) {
        Files.move(temporary, path, StandardCopyOption.REPLACE_EXISTING)
    }
}

/** Applies and checks access controls before portfolio bytes are written; unsupported stores fail closed. */
internal fun createPrivateExport(directory: Path): Path {
    val store = Files.getFileStore(directory)
    val ownerOnly = setOf(java.nio.file.attribute.PosixFilePermission.OWNER_READ, java.nio.file.attribute.PosixFilePermission.OWNER_WRITE)
    val temporary =
        when {
            store.supportsFileAttributeView("posix") ->
                Files.createTempFile(
                    directory,
                    ".valroot-export-",
                    ".tmp",
                    java.nio.file.attribute.PosixFilePermissions
                        .asFileAttribute(ownerOnly),
                )
            store.supportsFileAttributeView("acl") -> Files.createTempFile(directory, ".valroot-export-", ".tmp")
            else -> throw java.io.IOException("This destination cannot restrict export access to its owner.")
        }
    try {
        if (store.supportsFileAttributeView("posix")) {
            check(Files.getPosixFilePermissions(temporary) == ownerOnly) { "Export permissions are not owner-only." }
        } else {
            val view = Files.getFileAttributeView(temporary, java.nio.file.attribute.AclFileAttributeView::class.java)
            val owner = view.owner
            val entry =
                java.nio.file.attribute.AclEntry
                    .newBuilder()
                    .setType(java.nio.file.attribute.AclEntryType.ALLOW)
                    .setPrincipal(owner)
                    .setPermissions(java.util.EnumSet.allOf(java.nio.file.attribute.AclEntryPermission::class.java))
                    .build()
            view.acl = listOf(entry)
            check(view.acl == listOf(entry)) { "Export ACL is not owner-only." }
        }
        return temporary
    } catch (failure: Throwable) {
        Files.deleteIfExists(temporary)
        throw failure
    }
}
