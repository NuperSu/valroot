package io.valroot.ui.host

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.backup.ByteSink
import io.valroot.core.backup.ByteSource
import io.valroot.core.backup.UnreadableBackupCredentials
import io.valroot.core.storage.BundledSqliteDatabase
import kotlinx.coroutines.flow.MutableStateFlow

/** File operations a restore needs beside the live database file. */
interface DatabaseFiles {
    /** Creates an empty file beside the live database for the restored copy and returns its path. */
    fun createStaging(): String

    /** Forces [path]'s contents to storage. */
    fun flush(path: String)

    /** Whether the live database's write-ahead log is missing or empty, so no connection still holds writes. */
    fun walIsEmpty(): Boolean

    /** Atomically replaces the live database file with [staging]. */
    fun replaceLive(staging: String)

    fun delete(path: String)
}

/** What a host provides around a backup restore. Every method except [onData] and [publishFresh] runs on the data thread. */
interface RestoreHost {
    val files: DatabaseFiles

    /** Runs [task] on the host's database thread and waits for it; fails once the host has closed. */
    fun <T> onData(task: () -> T): T

    /** The application the screens hold now. */
    fun current(): PortfolioApplication

    /** Stops background price, market and notification work from starting or writing until [resumeBackgroundWork]. */
    fun pauseBackgroundWork(app: PortfolioApplication)

    fun resumeBackgroundWork()

    /** Runs [block] holding the gate background work takes before it reads or writes the database. */
    fun <T> underWriteGate(block: () -> T): T

    /** Closes every connection the host holds to the live database file. */
    fun closeLive()

    /** Opens the live database file again. */
    fun reopenLive()

    /** Builds an application on the live connection and hands it to the screens, waiting until they hold it. */
    fun publishFresh()

    /** Restored settings decide the host's schedules (automatic refresh, notification checks); throws when they fail. */
    fun afterRestore(app: PortfolioApplication)
}

/**
 * Backup save and restore, shared by every host. A restore decrypts into a staging file, and replaces the live database
 * only after the backup validated, with background work paused and every live connection closed. [progress] holds what
 * is running for the progress dialog.
 */
class BackupWorkflow(
    private val host: RestoreHost,
    private val threads: HostThreads,
    private val progress: MutableStateFlow<String?>,
) {
    /** Exports an encrypted backup through [write], which opens the destination and hands it a sink. Main thread. */
    fun save(
        password: String,
        write: ((ByteSink) -> Unit) -> Unit,
        allowedOmissions: Set<String>,
        onResult: (String) -> Unit,
    ) {
        progress.value = "Saving backup…"
        threads.data {
            val secret = password.toCharArray()
            val message =
                try {
                    val backup = host.current().backup
                    val unreadable = backup.unreadableCredentials()
                    val unexpected = unreadable - allowedOmissions
                    if (unexpected.isNotEmpty()) throw UnreadableBackupCredentials(unexpected)
                    write { sink -> backup.export(secret, sink, allowedOmissions) }
                    if (unreadable.isEmpty()) {
                        "Backup saved"
                    } else {
                        "Backup saved without unreadable credentials for ${unreadable.sorted().joinToString()}."
                    }
                } catch (unreadable: UnreadableBackupCredentials) {
                    unreadable.message!!
                } catch (_: Exception) {
                    "Could not save backup"
                } finally {
                    secret.fill('\u0000')
                }
            threads.main {
                progress.value = null
                onResult(message)
            }
        }
    }

    /**
     * Restores the backup [open] reads. [exclusive] runs the task on a thread of its own, apart from the data thread
     * and never beside a sync, then calls its second function once that slot is free again, or returns false when it
     * cannot start now. The result is reported only then, so work started from it is never refused as overlapping.
     * Main thread.
     */
    fun restore(
        password: String,
        exclusive: (task: () -> Unit, released: () -> Unit) -> Boolean,
        open: ((ByteSource) -> Unit) -> Unit,
        onResult: (String) -> Unit,
    ) {
        progress.value = "Restoring backup…"
        var message = "Could not restore backup"
        val accepted =
            exclusive({ message = restoreNow(password, open) }) {
                threads.main {
                    progress.value = null
                    onResult(message)
                }
            }
        if (!accepted) {
            progress.value = null
            onResult("Wait for the active sync to finish, then restore")
        }
    }

    /** Erases device data while sync and every background writer are excluded. */
    fun erase(
        exclusive: (task: () -> Unit, released: () -> Unit) -> Boolean,
        forgetAncestry: () -> Unit,
        onResult: (Boolean) -> Unit,
    ) {
        if (progress.value != null) {
            onResult(false)
            return
        }
        progress.value = "Erasing local data…"
        var erased = false
        val accepted =
            exclusive({
                var paused = false
                try {
                    host.onData {
                        paused = true
                        host.pauseBackgroundWork(host.current())
                        host.current().prices.invalidateAutomaticRequests()
                        host.underWriteGate {
                            val app = host.current()
                            app.backup.wipe()
                            app.settings.setRefreshPreferences(automatic = false, wifiOnly = false)
                            forgetAncestry()
                            host.publishFresh()
                            host.afterRestore(host.current())
                            erased = true
                        }
                    }
                } catch (_: Exception) {
                    // Report failure until both database and encrypted ancestry have been cleared.
                } finally {
                    if (paused) host.resumeBackgroundWork()
                }
            }) {
                threads.main {
                    progress.value = null
                    onResult(erased)
                }
            }
        if (!accepted) {
            progress.value = null
            onResult(false)
        }
    }

    /** The restore itself, on the exclusive thread; returns the message for the user. */
    internal fun restoreNow(
        password: String,
        open: ((ByteSource) -> Unit) -> Unit,
        beforeSwap: ((PortfolioApplication, BundledSqliteDatabase) -> Unit)? = null,
        allowCredentials: Boolean = true,
        afterSwap: () -> Unit = {},
    ): String {
        val files = host.files
        var staging: String? = null
        var result = "Could not restore backup"
        var swapped = false
        var reopened = false
        var paused = false
        var ready = false
        try {
            staging = files.createStaging()
            BundledSqliteDatabase(staging).use { stagingDb ->
                host.onData {
                    val secret = password.toCharArray()
                    try {
                        open { source -> host.current().backup.restoreToStaging(stagingDb, source, secret, allowCredentials) }
                    } finally {
                        secret.fill('\u0000')
                    }
                }
            }
            files.flush(staging)
            paused = true
            host.onData {
                host.pauseBackgroundWork(host.current())
                host.current().prices.invalidateAutomaticRequests()
            }
            host.onData {
                host.underWriteGate {
                    if (beforeSwap != null) {
                        BundledSqliteDatabase(staging).use { beforeSwap(host.current(), it) }
                        files.flush(staging)
                    }
                    host.closeLive()
                    try {
                        // Another connection still holding a write-ahead log would replay it into the restored file.
                        check(files.walIsEmpty()) { STILL_WRITING }
                        files.replaceLive(staging)
                        swapped = true
                        afterSwap()
                    } finally {
                        host.reopenLive()
                        reopened = true
                    }
                    host.publishFresh()
                    ready = true
                }
            }
            result = "Backup restored"
        } catch (failure: Exception) {
            // Validation messages (wrong password, damaged or unsupported backup) explain a rejected file.
            if (!swapped && failure is IllegalArgumentException) result = failure.message ?: result
            if (!swapped && failure is IllegalStateException && failure.message == STILL_WRITING) result = STILL_WRITING
            if (swapped) result = "Backup restored; reopen the app to load it"
            if (reopened && !ready) runCatching { host.onData { host.publishFresh() } }
        } finally {
            if (paused) {
                host.resumeBackgroundWork()
                if (swapped && ready && runCatching { host.onData { host.afterRestore(host.current()) } }.isFailure) {
                    result = "Backup restored; automatic price scheduling could not be updated"
                }
            }
            staging?.let { runCatching { files.delete(it) } }
        }
        return result
    }

    private companion object {
        const val STILL_WRITING = "Valroot is still writing; retry the restore"
    }
}

/** The suggested name of a backup saved at [nowMillis], dated so later backups do not overwrite or renumber it. */
fun backupFileName(nowMillis: Long): String =
    "valroot-backup-" +
        kotlin.time.Instant
            .fromEpochMilliseconds(nowMillis)
            .toString()
            .take(10) + ".valroot"
