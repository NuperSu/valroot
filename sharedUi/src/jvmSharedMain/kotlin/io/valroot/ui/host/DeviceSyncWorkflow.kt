package io.valroot.ui.host

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.backup.BackupService
import io.valroot.core.backup.ByteSink
import io.valroot.core.backup.DeviceSyncConflict
import io.valroot.core.backup.mergeDeviceSnapshots
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.core.storage.StorageCheck
import io.valroot.core.storage.sha256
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
            val (base, validator, retired) =
                host.onData {
                    val backups = host.current().backup
                    val base = DeviceSyncBase.decode(backups.deviceSyncState(key))
                    val validator = base?.let { decodeValidator(it.remote, backups.deviceSyncState(validatorKey(key))) }
                    Triple(base, validator, retiredVersions(backups, key))
                }
            val downloaded = download(key, remote, archive, base, validator, secret)
            val (local, canJoin) =
                host.onData {
                    val app = host.current()
                    require(
                        DeviceSyncBase.decode(app.backup.deviceSyncState(key)) == base,
                    ) { "This device changed during sync. Try again." }
                    localFingerprint(app) to (base == null && downloaded != null && app.backup.canJoinDeviceSync())
                }
            val rollback =
                base != null &&
                    downloaded != null &&
                    downloaded.hash != local &&
                    downloaded.hash != base.remote &&
                    downloaded.hash in retired
            val action =
                if (rollback) {
                    rollbackChoice(key, requireNotNull(base), local, requireNotNull(downloaded).hash, resolutions)
                } else {
                    deviceSyncAction(base, local, downloaded?.hash, canJoin)
                }
            return when (action) {
                DeviceSyncAction.MISSING -> "The previously synced file is missing on the server. Restore it or choose a new file URL."
                DeviceSyncAction.CONFLICT ->
                    merge(key, base, local, requireNotNull(downloaded), remote, password, secret, resolutions)
                DeviceSyncAction.SAME -> {
                    val version = requireNotNull(downloaded)
                    val nextBase = DeviceSyncBase(local, version.hash)
                    if (!version.cached || base != nextBase) saveBase(key, nextBase, version.archive, version.etag)
                    "Device sync complete. No changes to transfer."
                }
                DeviceSyncAction.UPLOAD -> {
                    val uploaded =
                        host.onData {
                            Files.newOutputStream(archive).buffered().use { output ->
                                fingerprint { host.current().backup.deviceSnapshot(it, secret, ByteSink(output::write)) }
                            }
                        }
                    if (rollback) require(uploaded == local) { "This device changed during sync. Try again." }
                    val uploadedEtag = remote.upload(archive, downloaded?.etag)
                    saveBase(key, DeviceSyncBase(uploaded, uploaded), archive, uploadedEtag, replaced = downloaded?.hash)
                    "Device sync complete. This device’s data was published."
                }
                DeviceSyncAction.DOWNLOAD -> {
                    val version = requireNotNull(downloaded)
                    install(key, version.archive, local, version.hash, version.etag, password, "Applied the server copy.")
                }
            }
        } finally {
            secret.fill('\u0000')
            runCatching { Files.deleteIfExists(archive) }
        }
    }

    private fun rollbackChoice(
        key: String,
        base: DeviceSyncBase,
        local: String,
        remote: String,
        resolutions: Map<String, Boolean>,
    ): DeviceSyncAction {
        val id = sha256("device-sync-rollback:$key:${base.remote}:$local:$remote")
        val preferServer =
            resolutions[id]
                ?: throw ReviewRequired(
                    listOf(
                        DeviceSyncConflict(
                            id,
                            "The server returned a previously synced snapshot",
                            listOf("Keep current data" to "Publish this device’s current snapshot to the server."),
                            listOf("Replace current data" to "Apply the earlier server snapshot. Newer synced records may be removed."),
                        ),
                    ),
                )
        return if (preferServer) DeviceSyncAction.DOWNLOAD else DeviceSyncAction.UPLOAD
    }

    private data class RemoteSnapshot(
        val archive: Path,
        val hash: String,
        val etag: String,
        val cached: Boolean = false,
    )

    private fun download(
        key: String,
        remote: DeviceSyncRemote,
        destination: Path,
        base: DeviceSyncBase?,
        validator: String?,
        secret: CharArray,
    ): RemoteSnapshot? {
        val cached = base?.let { rememberedArchive(key, it.remote) }
        var response = remote.download(destination, validator.takeIf { cached != null })
        if (response == DeviceSyncDownload.Unchanged) {
            // Never infer a correct passphrase from a server ETag. Authenticate the exact prior archive first.
            val expected = requireNotNull(base)
            val cachedArchive = requireNotNull(cached)
            if (runCatching { hashArchive(cachedArchive, secret) }.getOrNull() == expected.remote) {
                return RemoteSnapshot(cachedArchive, expected.remote, requireNotNull(validator), cached = true)
            }
            response = remote.download(destination)
        }
        return when (response) {
            DeviceSyncDownload.Missing -> null
            DeviceSyncDownload.Unchanged -> error("WebDAV returned an unexpected unchanged response.")
            is DeviceSyncDownload.Received -> RemoteSnapshot(destination, hashArchive(destination, secret), response.etag)
        }
    }

    private fun merge(
        key: String,
        base: DeviceSyncBase?,
        local: String,
        version: RemoteSnapshot,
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
            restoreScratch(version.archive, peerPath, secret)
            if (base != null) {
                val remembered = rememberedArchive(key, base.remote)
                if (remembered != null && runCatching { hashArchive(remembered, secret) }.getOrNull() == base.remote) {
                    restoreScratch(remembered, files.createStaging().also { ancestorDb = it }, secret)
                }
            }
            val mergedFile = Files.createTempFile(directory, ".valroot-device-output-", ".tmp").also { output = it }
            val merged =
                BundledSqliteDatabase(localDb).use { db ->
                    val conflicts = mergeDeviceSnapshots(db, peerPath, ancestorDb, resolutions)
                    if (conflicts.isNotEmpty()) throw ReviewRequired(conflicts)
                    writeArchive(PortfolioApplication(db, System::currentTimeMillis, StorageCheck.NONE), mergedFile, secret)
                }
            if (merged == local && merged == version.hash) {
                saveBase(key, DeviceSyncBase(local, version.hash), version.archive, version.etag)
                return "Device sync complete. No changes to transfer."
            }
            host.onData {
                require(localFingerprint(host.current()) == local) { "This device changed during sync. Try again." }
            }
            val mergedEtag = if (merged != version.hash) remote.upload(mergedFile, version.etag) else version.etag
            if (merged == local) {
                saveBase(key, DeviceSyncBase(local, merged), mergedFile, mergedEtag, replaced = version.hash)
                return "Device sync complete. Published the reconciled records."
            }
            return install(
                key,
                mergedFile,
                local,
                merged,
                mergedEtag,
                password,
                "Reconciled this device with the server.",
                replaced = version.hash,
            )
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
        etag: String?,
        password: String,
        detail: String,
        replaced: String? = null,
    ): String {
        val outcome =
            backups.restoreNow(
                password,
                open = { read -> Files.newInputStream(archive).buffered().use { input -> read(input::read) } },
                beforeSwap = { live, staging ->
                    require(localFingerprint(live) == local) { "This device changed during sync. Try again." }
                    val stagedHash = fingerprint { live.backup.fingerprintStagedDeviceSnapshot(staging, it) }
                    val sync = versionStates(live.backup, key, DeviceSyncBase(stagedHash, remoteHash), etag, replaced)
                    live.backup.carryDeviceSettings(staging, sync)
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

    private fun rememberedArchive(
        key: String,
        hash: String,
    ): Path? = listOf(baselineFile(key, hash), baselineFile(key)).firstOrNull { Files.isRegularFile(it) }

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
        etag: String?,
        replaced: String? = null,
    ) {
        rememberArchive(key, base.remote, archive)
        host.onData {
            val backup = host.current().backup
            backup.saveDeviceSyncStates(versionStates(backup, key, base, etag, replaced))
        }
        pruneArchives(key, base.remote)
    }

    private fun versionStates(
        backup: BackupService,
        key: String,
        next: DeviceSyncBase,
        etag: String?,
        replaced: String?,
    ): Map<String, String> {
        val previous = DeviceSyncBase.decode(backup.deviceSyncState(key))?.remote
        val retired =
            (retiredVersions(backup, key) + listOfNotNull(previous, replaced))
                .filterNot { it == next.remote }
                .distinct()
                .takeLast(RETIRED_LIMIT)
        return mapOf(
            key to next.encode(),
            validatorKey(key) to encodeValidator(next.remote, etag),
            retiredKey(key) to retired.joinToString("\n"),
        )
    }

    private fun retiredKey(key: String): String = "$key:history"

    private fun retiredVersions(
        backup: BackupService,
        key: String,
    ): List<String> =
        backup
            .deviceSyncState(retiredKey(key))
            .orEmpty()
            .lineSequence()
            .filter { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
            .take(RETIRED_LIMIT)
            .toList()

    // Store separately so older app versions can still read the original two-hash baseline.
    private fun validatorKey(key: String): String = "$key:etag"

    private fun encodeValidator(
        hash: String,
        etag: String?,
    ): String = etag?.takeIf { it.length <= 1024 && isStrongWebDavEtag(it) }?.let { "$hash:$it" }.orEmpty()

    private fun decodeValidator(
        hash: String,
        value: String?,
    ): String? {
        val prefix = "$hash:"
        return value?.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)?.takeIf(::isStrongWebDavEtag)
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
        private const val RETIRED_LIMIT = 32

        /** Encrypted sync ancestry is part of the device data cleared by erasure. */
        fun forgetBaselines(directory: Path) {
            Files.newDirectoryStream(directory, ".valroot-sync-base-*.valroot").use { files ->
                files.forEach { file -> Files.deleteIfExists(file) }
            }
        }
    }
}
