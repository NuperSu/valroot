package io.valroot.ui.host

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.backup.BackupService
import io.valroot.core.backup.ByteSink
import io.valroot.core.backup.DeviceSyncConflict
import io.valroot.core.backup.mergeDeviceSnapshots
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.core.storage.StorageCheck
import io.valroot.ui.DeviceSyncResult
import kotlinx.coroutines.flow.MutableStateFlow
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal data class DeviceSyncBase(
    val local: String,
    val remote: String,
) {
    fun encode(): String = "$local:$remote"

    companion object {
        fun decode(value: String?): DeviceSyncBase? {
            if (value == null) return null
            val parts = value.split(':')
            require(parts.size == 2 && parts.all { it.matches(Regex("[a-f0-9]{64}")) }) { "Device sync state could not be read." }
            return DeviceSyncBase(parts[0], parts[1])
        }
    }
}

internal enum class DeviceSyncAction { UPLOAD, DOWNLOAD, SAME, CONFLICT, MISSING }

internal fun deviceSyncAction(
    base: DeviceSyncBase?,
    local: String,
    remote: String?,
    canJoin: Boolean,
): DeviceSyncAction =
    when {
        remote == null -> if (base == null) DeviceSyncAction.UPLOAD else DeviceSyncAction.MISSING
        local == remote -> DeviceSyncAction.SAME
        base == null -> if (canJoin) DeviceSyncAction.DOWNLOAD else DeviceSyncAction.CONFLICT
        base.local == local && base.remote == remote -> DeviceSyncAction.SAME
        base.remote == remote -> DeviceSyncAction.UPLOAD
        base.local == local -> DeviceSyncAction.DOWNLOAD
        else -> DeviceSyncAction.CONFLICT
    }

/** Runs an explicit encrypted snapshot exchange on the host's exclusive refresh worker. */
class DeviceSyncWorkflow(
    private val directory: Path,
    private val host: RestoreHost,
    private val threads: HostThreads,
    private val progress: MutableStateFlow<String?>,
    private val backups: BackupWorkflow,
    private val exclusive: (task: () -> Unit, released: () -> Unit) -> Boolean,
) {
    fun sync(
        url: String,
        username: String,
        webDavPassword: String,
        encryptionPassword: String,
        resolutions: Map<String, Boolean>,
        onResult: (DeviceSyncResult) -> Unit,
    ) {
        if (progress.value != null) {
            onResult(DeviceSyncResult("Wait for the current backup or device sync to finish."))
            return
        }
        progress.value = "Syncing devices…"
        val failed = DeviceSyncResult("Device sync could not finish. Check the connection and try again.")
        var result = failed
        val accepted =
            try {
                exclusive({
                    result =
                        try {
                            require(encryptionPassword.length >= 12) { "Use an encryption passphrase of at least 12 characters." }
                            val remote = DeviceSyncWebDav(url.trim(), username.trim(), webDavPassword)
                            DeviceSyncResult(exchange(url.trim(), remote, encryptionPassword, resolutions))
                        } catch (review: ReviewRequired) {
                            DeviceSyncResult("Choose which version to keep for each of these records.", review.conflicts)
                        } catch (failure: IllegalArgumentException) {
                            DeviceSyncResult(failure.message ?: failed.message)
                        } catch (_: Exception) {
                            failed
                        }
                }) {
                    threads.main {
                        progress.value = null
                        onResult(result)
                    }
                }
            } catch (_: java.util.concurrent.RejectedExecutionException) {
                false
            }
        if (!accepted) {
            progress.value = null
            onResult(DeviceSyncResult("Wait for the current refresh to finish, then sync devices."))
        }
    }

    internal fun exchange(
        url: String,
        remote: DeviceSyncRemote,
        password: String,
        resolutions: Map<String, Boolean> = emptyMap(),
    ): String {
        val archive = Files.createTempFile(directory, ".valroot-device-sync-", ".tmp")
        val secret = password.toCharArray()
        try {
            val address = url.encodeToByteArray()
            val key = "device_sync:" + fingerprint { it.write(address, 0, address.size) }
            val etag = remote.download(archive)
            val remoteHash =
                etag?.let {
                    fingerprint { sink ->
                        Files.newInputStream(archive).buffered().use { input ->
                            hostSnapshotAuthentication(input, secret, sink)
                        }
                    }
                }
            val (base, local, canJoin) =
                host.onData {
                    val app = host.current()
                    Triple(
                        DeviceSyncBase.decode(app.backup.deviceSyncState(key)),
                        localFingerprint(app),
                        remoteHash != null && app.backup.canJoinDeviceSync(),
                    )
                }
            return when (deviceSyncAction(base, local, remoteHash, canJoin)) {
                DeviceSyncAction.MISSING -> "The previously synced file is missing on the server. Restore it or choose a new file URL."
                DeviceSyncAction.CONFLICT ->
                    merge(
                        key,
                        base,
                        local,
                        requireNotNull(remoteHash),
                        archive,
                        requireNotNull(etag),
                        remote,
                        password,
                        secret,
                        resolutions,
                    )
                DeviceSyncAction.SAME -> {
                    saveBase(key, DeviceSyncBase(local, requireNotNull(remoteHash)), archive)
                    "Device sync complete. No changes to transfer."
                }
                DeviceSyncAction.UPLOAD -> {
                    val uploaded =
                        host.onData {
                            Files.newOutputStream(archive).buffered().use { output ->
                                fingerprint { host.current().backup.deviceSnapshot(it, secret, ByteSink(output::write)) }
                            }
                        }
                    remote.upload(archive, etag)
                    saveBase(key, DeviceSyncBase(uploaded, uploaded), archive)
                    "Device sync complete. This device’s data was published."
                }
                DeviceSyncAction.DOWNLOAD -> install(key, archive, local, requireNotNull(remoteHash), password, "Applied the server copy.")
            }
        } finally {
            secret.fill('\u0000')
            runCatching { Files.deleteIfExists(archive) }
        }
    }

    private fun merge(
        key: String,
        base: DeviceSyncBase?,
        local: String,
        remoteHash: String,
        archive: Path,
        etag: String,
        remote: DeviceSyncRemote,
        password: String,
        secret: CharArray,
        resolutions: Map<String, Boolean>,
    ): String {
        val files = host.files
        val localDb = files.createStaging()
        var peerDb: String? = null
        var ancestorDb: String? = null
        var output: Path? = null
        try {
            val localArchive = Files.createTempFile(directory, ".valroot-device-input-", ".tmp")
            try {
                host.onData {
                    val written = writeArchive(host.current(), localArchive, secret)
                    require(written == local) { "This device changed during sync. Try again." }
                }
                restoreScratch(localArchive, localDb, secret)
            } finally {
                Files.deleteIfExists(localArchive)
            }
            val peerPath = files.createStaging().also { peerDb = it }
            restoreScratch(archive, peerPath, secret)
            val remembered =
                base?.let { baselineFile(key, it.remote) }?.takeIf { Files.isRegularFile(it) }
                    ?: baselineFile(key)
            if (base != null &&
                Files.isRegularFile(remembered) &&
                runCatching { hashArchive(remembered, secret) }.getOrNull() == base.remote
            ) {
                restoreScratch(remembered, files.createStaging().also { ancestorDb = it }, secret)
            }
            val mergedFile = Files.createTempFile(directory, ".valroot-device-output-", ".tmp").also { output = it }
            val merged =
                BundledSqliteDatabase(localDb).use { db ->
                    val conflicts = mergeDeviceSnapshots(db, peerPath, ancestorDb, resolutions)
                    if (conflicts.isNotEmpty()) throw ReviewRequired(conflicts)
                    writeArchive(PortfolioApplication(db, System::currentTimeMillis, StorageCheck.NONE), mergedFile, secret)
                }
            if (merged == local && merged == remoteHash) {
                saveBase(key, DeviceSyncBase(local, remoteHash), archive)
                return "Device sync complete. No changes to transfer."
            }
            host.onData {
                require(localFingerprint(host.current()) == local) { "This device changed during sync. Try again." }
            }
            if (merged != remoteHash) remote.upload(mergedFile, etag)
            if (merged == local) {
                saveBase(key, DeviceSyncBase(local, merged), mergedFile)
                return "Device sync complete. Published the reconciled records."
            }
            return install(key, mergedFile, local, merged, password, "Reconciled this device with the server.")
        } finally {
            listOfNotNull(localDb, peerDb, ancestorDb).forEach { runCatching { files.delete(it) } }
            output?.let { runCatching { Files.deleteIfExists(it) } }
        }
    }

    private fun restoreScratch(
        archive: Path,
        destination: String,
        secret: CharArray,
    ) {
        BundledSqliteDatabase(destination).use { db ->
            host.onData {
                Files.newInputStream(archive).buffered().use { input ->
                    host.current().backup.restoreToStaging(db, input::read, secret, allowCredentials = false)
                }
            }
        }
    }

    private fun install(
        key: String,
        archive: Path,
        local: String,
        remoteHash: String,
        password: String,
        detail: String,
    ): String {
        val outcome =
            backups.restoreNow(
                password,
                open = { read -> Files.newInputStream(archive).buffered().use { input -> read(input::read) } },
                beforeSwap = { live, staging ->
                    require(localFingerprint(live) == local) { "This device changed during sync. Try again." }
                    val stagedHash = fingerprint { live.backup.fingerprintStagedDeviceSnapshot(staging, it) }
                    live.backup.carryDeviceSettings(staging, key, DeviceSyncBase(stagedHash, remoteHash).encode())
                    rememberArchive(key, remoteHash, archive)
                },
                afterSwap = { pruneArchives(key, remoteHash) },
                allowCredentials = false,
            )
        return when {
            outcome == "Backup restored" -> "Device sync complete. $detail"
            outcome.startsWith(
                "Backup restored; ",
            ) -> "Device sync complete. $detail ${outcome.substringAfter("; ").replaceFirstChar(Char::uppercaseChar)}."
            else -> outcome
        }
    }

    // The database chooses its own ancestor by hash, even if the process dies between file and database writes.
    private fun baselineFile(
        key: String,
        hash: String? = null,
    ): Path {
        val suffix = hash?.let { "-$it" }.orEmpty()
        return directory.resolve(".valroot-sync-base-${key.substringAfter(':')}$suffix.valroot")
    }

    private fun pruneArchives(
        key: String,
        hash: String,
    ) {
        val keep = baselineFile(key, hash)
        runCatching {
            Files.newDirectoryStream(directory, ".valroot-sync-base-${key.substringAfter(':')}*.valroot").use { entries ->
                entries.filter { it != keep }.forEach { Files.deleteIfExists(it) }
            }
        }
    }

    private fun rememberArchive(
        key: String,
        hash: String,
        archive: Path,
    ) {
        val temp = Files.createTempFile(directory, ".valroot-device-base-", ".tmp")
        try {
            Files.copy(archive, temp, StandardCopyOption.REPLACE_EXISTING)
            Files.move(temp, baselineFile(key, hash), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(temp)
        }
    }

    private fun writeArchive(
        app: PortfolioApplication,
        archive: Path,
        secret: CharArray,
    ): String =
        Files.newOutputStream(archive).buffered().use { output ->
            fingerprint { app.backup.deviceSnapshot(it, secret, ByteSink(output::write)) }
        }

    private fun hashArchive(
        archive: Path,
        secret: CharArray,
    ): String =
        fingerprint { sink ->
            Files.newInputStream(archive).buffered().use { input -> hostSnapshotAuthentication(input, secret, sink) }
        }

    internal class ReviewRequired(
        val conflicts: List<DeviceSyncConflict>,
    ) : IllegalArgumentException("Review the differing records before syncing.")

    private fun saveBase(
        key: String,
        base: DeviceSyncBase,
        archive: Path,
    ) {
        rememberArchive(key, base.remote, archive)
        host.onData { host.current().backup.saveDeviceSyncState(key, base.encode()) }
        pruneArchives(key, base.remote)
    }

    private fun hostSnapshotAuthentication(
        input: java.io.InputStream,
        secret: CharArray,
        sink: ByteSink,
    ) {
        BackupService.authenticateDeviceSnapshot(
            { bytes, offset, length -> input.read(bytes, offset, length) },
            secret,
            sink,
        )
    }

    private fun localFingerprint(app: PortfolioApplication): String = fingerprint { app.backup.deviceSnapshot(it) }

    private fun fingerprint(write: (ByteSink) -> Unit): String {
        val hash = MessageDigest.getInstance("SHA-256")
        write(ByteSink(hash::update))
        return hash.digest().joinToString("") { "%02x".format(it) }
    }

    companion object {
        /** Encrypted sync ancestry is part of the device data cleared by erasure. */
        fun forgetBaselines(directory: Path) {
            Files.newDirectoryStream(directory, ".valroot-sync-base-*.valroot").use { files ->
                files.forEach { file -> Files.deleteIfExists(file) }
            }
        }
    }
}
