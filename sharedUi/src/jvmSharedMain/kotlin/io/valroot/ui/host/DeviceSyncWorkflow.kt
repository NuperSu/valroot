package io.valroot.ui.host

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.backup.BackupService
import io.valroot.core.backup.ByteSink
import kotlinx.coroutines.flow.MutableStateFlow
import java.nio.file.Files
import java.nio.file.Path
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
        onResult: (String) -> Unit,
    ) {
        if (progress.value != null) {
            onResult("Wait for the current backup or device sync to finish.")
            return
        }
        progress.value = "Syncing devices…"
        var result = "Device sync could not finish. Check the connection and try again."
        val accepted =
            try {
                exclusive({
                    result =
                        try {
                            require(encryptionPassword.length >= 12) { "Use an encryption passphrase of at least 12 characters." }
                            val remote = DeviceSyncWebDav(url.trim(), username.trim(), webDavPassword)
                            exchange(url.trim(), remote, encryptionPassword)
                        } catch (failure: IllegalArgumentException) {
                            failure.message ?: result
                        } catch (_: Exception) {
                            result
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
            onResult("Wait for the current refresh to finish, then sync devices.")
        }
    }

    internal fun exchange(
        url: String,
        remote: DeviceSyncRemote,
        password: String,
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
                DeviceSyncAction.CONFLICT -> "This device and the server have different changes. Both copies have been kept."
                DeviceSyncAction.SAME -> {
                    saveBase(key, DeviceSyncBase(local, requireNotNull(remoteHash)))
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
                    saveBase(key, DeviceSyncBase(uploaded, uploaded))
                    "Device sync complete. This device’s data was published."
                }
                DeviceSyncAction.DOWNLOAD -> {
                    val downloaded = requireNotNull(remoteHash)
                    val outcome =
                        backups.restoreNow(
                            password,
                            open = { read ->
                                Files.newInputStream(archive).buffered().use { input ->
                                    read { bytes, offset, length -> input.read(bytes, offset, length) }
                                }
                            },
                            beforeSwap = { live, staging ->
                                require(localFingerprint(live) == local) { "This device changed during sync. Try again." }
                                val stagedHash = fingerprint { live.backup.fingerprintStagedDeviceSnapshot(staging, it) }
                                val baseAfterPull = DeviceSyncBase(stagedHash, downloaded)
                                live.backup.carryDeviceSettings(staging, key, baseAfterPull.encode())
                            },
                        )
                    when {
                        outcome == "Backup restored" -> "Device sync complete. Applied the server copy."
                        outcome.startsWith("Backup restored; ") ->
                            "Device sync complete. Applied the server copy; ${outcome.substringAfter("; ")}."
                        else -> outcome
                    }
                }
            }
        } finally {
            secret.fill('\u0000')
            runCatching { Files.deleteIfExists(archive) }
        }
    }

    private fun saveBase(
        key: String,
        base: DeviceSyncBase,
    ) {
        host.onData { host.current().backup.saveDeviceSyncState(key, base.encode()) }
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
}
