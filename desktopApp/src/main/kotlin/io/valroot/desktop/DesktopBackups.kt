package io.valroot.desktop

import androidx.compose.runtime.MutableState
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.core.storage.readBoundedText
import io.valroot.ui.host.BackupWorkflow
import io.valroot.ui.host.DeviceSyncWorkflow
import io.valroot.ui.host.JvmDatabaseFiles
import io.valroot.ui.host.RestoreHost
import kotlinx.coroutines.flow.update
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import javax.swing.SwingUtilities

/**
 * File import and export: saves generated files and encrypted backups, reads text files, and restores a backup into a
 * staging database before it replaces the open one. [reconcileRefreshPreferences] and [reconcileNotificationChecks] run
 * after a successful swap, since restored data can change both schedules.
 */
internal class DesktopBackups(
    private val state: DesktopState,
    private val reconcileRefreshPreferences: () -> Unit,
    private val reconcileNotificationChecks: () -> Unit,
    private val applyLockDelay: (Long) -> Unit,
) {
    private val files = BackupFiles()
    private val app: MutableState<PortfolioApplication> get() = state.app

    fun saveFile(
        name: String,
        bytes: ByteArray,
        onResult: (String) -> Unit,
    ) = save(name, { it.write(bytes) }, onResult)

    fun saveTextFile(
        name: String,
        produce: ((String) -> Unit) -> Unit,
        onResult: (String) -> Unit,
    ) = save(name, { out -> produce { out.write(it.encodeToByteArray()) } }, onResult)

    private fun save(
        name: String,
        write: (java.io.OutputStream) -> Unit,
        onResult: (String) -> Unit,
    ) {
        SwingUtilities.invokeLater {
            val destination =
                runCatching { files.chooseExportDestination(name) }.getOrElse {
                    onResult("Could not open file picker")
                    return@invokeLater
                }
            if (destination == null) {
                onResult("Cancelled")
                return@invokeLater
            }
            try {
                state.executor.execute {
                    val result = runCatching { writePrivately(destination, write) }
                    SwingUtilities.invokeLater { onResult(if (result.isSuccess) "File saved" else "Could not save file") }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                onResult("Could not save file")
            }
        }
    }

    fun openTextFile(
        maxChars: Int,
        onResult: (name: String, text: String?) -> Unit,
    ) {
        SwingUtilities.invokeLater {
            val path = runCatching { files.chooseImport() }.onFailure { DesktopLog.failure("Opening the file picker", it) }.getOrNull()
            if (path == null) {
                onResult("", null)
                return@invokeLater
            }
            try {
                state.executor.execute {
                    val text = runCatching { readBoundedText(Files.newInputStream(path), maxChars) }.getOrNull()
                    SwingUtilities.invokeLater { onResult(path.fileName.toString(), text) }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                onResult(path.fileName.toString(), null)
            }
        }
    }

    fun saveBackup(
        password: String,
        allowedOmissions: Set<String>,
        onResult: (String) -> Unit,
    ) {
        SwingUtilities.invokeLater {
            val path =
                runCatching { files.chooseBackupDestination() }
                    .onFailure {
                        DesktopLog.failure(
                            "Opening the file picker",
                            it,
                        )
                    }.getOrNull()
            if (path == null) {
                onResult("Backup was not saved")
                return@invokeLater
            }
            workflow.save(
                password,
                { export ->
                    // Written beside the destination and moved into place, so a failed export never leaves a partial backup.
                    val temp = Files.createTempFile(path.toAbsolutePath().parent, ".valroot-backup-", ".tmp")
                    try {
                        Files.newOutputStream(temp).buffered().use { out -> export { b, o, l -> out.write(b, o, l) } }
                        replaceDurably(temp, path)
                    } finally {
                        Files.deleteIfExists(temp)
                    }
                },
                allowedOmissions,
                onResult,
            )
        }
    }

    private var selectedBackup: Path? = null
    val openedBackup = kotlinx.coroutines.flow.MutableStateFlow<io.valroot.ui.BackupSelection?>(null)
    private var selectionGeneration = 0

    fun forgetOpenedBackup() {
        selectionGeneration++
        selectedBackup = null
        openedBackup.value = null
    }

    fun selectRestoreBackup(onResult: (String?) -> Unit) {
        val generation = ++selectionGeneration
        SwingUtilities.invokeLater {
            val path = runCatching { files.chooseBackup() }.onFailure { DesktopLog.failure("Opening the file picker", it) }.getOrNull()
            if (generation != selectionGeneration || state.closing.get()) return@invokeLater
            when {
                path == null -> onResult(null)
                !path.fileName.toString().endsWith(".valroot", ignoreCase = true) -> onResult("Choose a Valroot backup (a .valroot file)")
                else -> {
                    selectedBackup = path
                    openedBackup.value = io.valroot.ui.BackupSelection(path.fileName.toString(), generation)
                    onResult(null)
                }
            }
        }
    }

    fun restoreBackup(
        selection: io.valroot.ui.BackupSelection,
        password: String,
        onResult: (String) -> Unit,
    ) {
        val path = selectedBackup
        if (path == null || selection != openedBackup.value) {
            onResult("Select a backup and confirm the replacement again.")
        } else {
            restoreBackup(path, password, onResult)
        }
    }

    /** Restores [path] on the sync thread, so it never overlaps a sync; the database work runs on [DesktopState.executor]. */
    internal fun restoreBackup(
        path: Path,
        password: String,
        onResult: (String) -> Unit,
    ) = workflow.restore(
        password,
        ::runExclusive,
        { read -> Files.newInputStream(path).buffered().use { input -> read { b, o, l -> input.read(b, o, l) } } },
        onResult,
    )

    private val restoreHost =
        object : RestoreHost {
            override val files = JvmDatabaseFiles(state.file)

            override fun <T> onData(task: () -> T): T =
                try {
                    state.executor
                        .submit(
                            Callable {
                                check(!state.closing.get()) { "Valroot closed during the restore" }
                                task()
                            },
                        ).get()
                } catch (failure: ExecutionException) {
                    throw failure.cause as? Exception ?: failure
                }

            override fun current(): PortfolioApplication = app.value

            override fun pauseBackgroundWork(app: PortfolioApplication) {
                state.priceRestorePaused = true
            }

            override fun resumeBackgroundWork() {
                state.priceRestorePaused = false
            }

            override fun <T> underWriteGate(block: () -> T): T = synchronized(state.priceGate) { block() }

            override fun closeLive() {
                state.closeSyncConnection()
                state.db.close()
            }

            override fun reopenLive() {
                state.db = BundledSqliteDatabase(state.file.toString())
            }

            override fun publishFresh() {
                val replacement = PortfolioApplication(state.db, System::currentTimeMillis)
                val lockDelay = replacement.settings.lockDelayMillis() ?: io.valroot.core.application.DEFAULT_LOCK_DELAY_MILLIS
                SwingUtilities.invokeAndWait {
                    applyLockDelay(lockDelay)
                    app.value = replacement
                    state.dataRevision.update { it + 1 }
                }
            }

            override fun afterRestore(app: PortfolioApplication) {
                // Restored data can turn alerts on or off, so the check schedule follows it.
                runCatching { reconcileNotificationChecks() }
                reconcileRefreshPreferences()
            }
        }

    private val workflow = BackupWorkflow(restoreHost, state.threads, state.backupWork)

    fun eraseData(onResult: (Boolean) -> Unit) =
        workflow.erase(
            ::runExclusive,
            { DeviceSyncWorkflow.forgetBaselines(state.file.toAbsolutePath().parent) },
            onResult,
        )

    private fun runExclusive(
        task: () -> Unit,
        released: () -> Unit,
    ): Boolean = state.syncQueue.tryStart(onReleased = released, task = task)

    private val deviceSync =
        DeviceSyncWorkflow(state.file.toAbsolutePath().parent, restoreHost, state.threads, state.backupWork, workflow, ::runExclusive)

    fun syncDevices(
        url: String,
        username: String,
        webDavPassword: String,
        encryptionPassword: String,
        resolutions: Map<String, Boolean>,
        onResult: (io.valroot.ui.DeviceSyncResult) -> Unit,
    ) = deviceSync.sync(url, username, webDavPassword, encryptionPassword, resolutions, onResult)
}
