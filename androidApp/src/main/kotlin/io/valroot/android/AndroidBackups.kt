package io.valroot.android

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.core.storage.readBoundedText
import io.valroot.ui.host.BackupWorkflow
import io.valroot.ui.host.DeviceSyncWorkflow
import io.valroot.ui.host.JvmDatabaseFiles
import io.valroot.ui.host.RestoreHost
import kotlinx.coroutines.flow.update

/**
 * File import and export: CSV text in, and encrypted backups out and back in. A restore builds the new database in a
 * staging file and replaces the live one only after it validates.
 */
internal class AndroidBackups(
    private val state: AndroidState,
    private val sync: AndroidSync,
    private val applyLockDelay: (Long) -> Unit,
) {
    fun saveTextFile(
        name: String,
        produce: ((String) -> Unit) -> Unit,
        onResult: (String) -> Unit,
    ) {
        state.threads.main {
            if (state.files.isChoosing) {
                onResult("Another file picker is open")
                return@main
            }
            state.files.chooseDestination(name) { uri ->
                if (uri == null) {
                    onResult("File was not saved")
                } else {
                    state.threads.data {
                        val result = runCatching { state.files.write(uri) { out -> produce { out.write(it.encodeToByteArray()) } } }
                        state.threads.main { onResult(if (result.isSuccess) "File saved" else "File was not saved") }
                    }
                }
            }
        }
    }

    fun saveFile(
        name: String,
        bytes: ByteArray,
        onResult: (String) -> Unit,
    ) {
        state.main.post { state.files.save(name, bytes) { onResult(if (it) "File saved" else "File was not saved") } }
    }

    /**
     * Asks for a text file, such as a CSV export, and reads it in the background. [onResult] runs on the main thread with
     * the file name and text, or with null text when the user cancelled, the file is over [maxChars] or is not UTF-8 text.
     */
    fun openTextFile(
        maxChars: Int,
        onResult: (name: String, text: String?) -> Unit,
    ) {
        state.main.post {
            state.files.chooseSource { uri ->
                if (uri == null) {
                    onResult("", null)
                } else {
                    state.executor.execute {
                        val name = state.files.displayName(uri) ?: "import.csv"
                        val text =
                            runCatching {
                                state.activity.contentResolver.openInputStream(uri)?.let { readBoundedText(it, maxChars) }
                            }.getOrNull()
                        state.main.post { if (!state.closed) onResult(name, text) }
                    }
                }
            }
        }
    }

    fun saveBackup(
        password: String,
        allowedOmissions: Set<String>,
        onResult: (String) -> Unit,
    ) {
        state.main.post {
            state.files.chooseDestination(io.valroot.ui.host.backupFileName(System.currentTimeMillis())) { uri ->
                if (uri == null) {
                    onResult("Backup was not saved")
                } else {
                    workflow.save(
                        password,
                        { export -> state.files.write(uri) { out -> export { b, o, l -> out.write(b, o, l) } } },
                        allowedOmissions,
                        onResult,
                    )
                }
            }
        }
    }

    fun restoreBackup(
        selection: io.valroot.ui.BackupSelection,
        password: String,
        onResult: (String) -> Unit,
    ) {
        val opened = state.openedBackupUri
        if (opened == null || selection != state.openedBackup.value) {
            onResult("Select a backup and confirm the replacement again.")
        } else {
            restoreBackup(opened, password, onResult)
        }
    }

    private var selectionGeneration = 0

    fun selectRestoreBackup(onResult: (String?) -> Unit) {
        val generation = ++selectionGeneration
        state.main.post {
            if (state.closed || generation != selectionGeneration) return@post
            state.files.chooseSource(BACKUP_TYPES) { uri ->
                if (!state.closed && generation == selectionGeneration) {
                    val name = uri?.let(state.files::displayName)
                    when {
                        uri == null -> onResult(null)
                        name == null -> onResult("Could not read the backup file name. Choose another file.")
                        !isBackupName(name) -> onResult("Choose a Valroot backup (a .valroot file)")
                        else -> {
                            state.openedBackupUri = uri
                            state.openedBackup.value = io.valroot.ui.BackupSelection(name, generation)
                            onResult(null)
                        }
                    }
                }
            }
        }
    }

    /** A file handed to the app to open: a backup opens the restore dialog; anything else is declined. Main thread. */
    fun receive(uri: android.net.Uri) {
        val name = state.files.displayName(uri)
        if (!isBackupName(name)) {
            android.widget.Toast
                .makeText(state.activity, "Valroot opens only its own backups (.valroot files)", android.widget.Toast.LENGTH_LONG)
                .show()
            return
        }
        selectionGeneration++
        state.openedBackupUri = uri
        state.openedBackup.value = io.valroot.ui.BackupSelection(name ?: "Selected backup (file name unavailable)", selectionGeneration)
    }

    fun forgetOpenedBackup() {
        selectionGeneration++
        state.openedBackupUri = null
        state.openedBackup.value = null
    }

    /**
     * Restores on the sync thread, so it never overlaps a scan. Every use of the live connection runs on the database
     * executor through [RestoreHost.onData], in turn with the screens' queries and the activity's close, so none of them
     * meets a connection being closed or replaced.
     */
    private fun restoreBackup(
        uri: android.net.Uri,
        password: String,
        onResult: (String) -> Unit,
    ) = workflow.restore(
        password,
        ::runExclusive,
        { read -> state.files.read(uri) { input -> read { b, o, l -> input.read(b, o, l) } } },
        onResult,
    )

    private val restoreHost =
        object : RestoreHost {
            override val files = JvmDatabaseFiles(state.file)

            /** Runs [task] on the database executor and waits; fails once the activity has closed, since its close follows. */
            override fun <T> onData(task: () -> T): T =
                try {
                    state.executor
                        .submit(
                            java.util.concurrent.Callable {
                                check(!state.closed) { "Valroot closed during the restore" }
                                task()
                            },
                        ).get()
                } catch (failure: java.util.concurrent.ExecutionException) {
                    throw failure.cause as? Exception ?: failure
                }

            override fun current(): PortfolioApplication = requireNotNull(state.app.value)

            override fun pauseBackgroundWork(app: PortfolioApplication) {
                AutomaticPriceGate.paused = true
                PriceHistoryWorker.invalidate()
                // This short transaction waits for earlier price commits and invalidates their consent generation.
                app.prices.invalidateSourceRequests()
            }

            override fun resumeBackgroundWork() {
                AutomaticPriceGate.paused = false
            }

            override fun <T> underWriteGate(block: () -> T): T = synchronized(AutomaticPriceGate.lock) { block() }

            override fun closeLive() = state.db.close()

            override fun reopenLive() {
                state.db = BundledSqliteDatabase(state.file.toString())
            }

            /** Hands a new application to the screens on the main thread and waits until they hold it. */
            override fun publishFresh() {
                val replacement = PortfolioApplication(state.db, System::currentTimeMillis)
                val lockDelay = replacement.settings.lockDelayMillis() ?: io.valroot.core.application.DEFAULT_LOCK_DELAY_MILLIS
                val updated = java.util.concurrent.CountDownLatch(1)
                state.main.post {
                    applyLockDelay(lockDelay)
                    state.app.value = replacement
                    state.dataRevision.update { it + 1 }
                    updated.countDown()
                }
                updated.await()
            }

            override fun afterRestore(app: PortfolioApplication) {
                sync.reconcileRefreshPreferences(app)
                // The restored settings decide whether periodic notification checks run.
                runCatching { NotificationWorker.schedule(state.activity, app.notifications.active()) }
            }
        }

    private val workflow = BackupWorkflow(restoreHost, state.threads, state.backupWork)

    fun eraseData(onResult: (Boolean) -> Unit) = workflow.erase(
        ::runExclusive,
        { DeviceSyncWorkflow.forgetBaselines(state.file.toAbsolutePath().parent) },
        onResult,
    )


    private fun runExclusive(task: () -> Unit, released: () -> Unit): Boolean {
        RefreshWorker.syncExecutor.execute {
            try {
                task()
            } finally {
                released()
            }
        }
        return true
    }

    private val deviceSync = DeviceSyncWorkflow(state.file.toAbsolutePath().parent, restoreHost, state.threads, state.backupWork, workflow, ::runExclusive)

    fun syncDevices(url: String, username: String, webDavPassword: String, encryptionPassword: String, resolutions: Map<String, Boolean>, onResult: (io.valroot.ui.DeviceSyncResult) -> Unit) =
        deviceSync.sync(url, username, webDavPassword, encryptionPassword, resolutions, onResult)
}
