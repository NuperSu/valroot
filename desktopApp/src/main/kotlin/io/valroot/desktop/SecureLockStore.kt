package io.valroot.desktop

import io.valroot.ui.host.LockVerifierStore
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

internal fun interface SecretCommand {
    fun run(
        arguments: List<String>,
        input: String?,
    ): String
}

internal class SecretToolCommand : SecretCommand {
    override fun run(
        arguments: List<String>,
        input: String?,
    ): String {
        val process =
            ProcessBuilder(listOf("secret-tool") + arguments)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
        try {
            process.outputStream.bufferedWriter().use { if (input != null) it.write(input) }
            check(process.waitFor(15, TimeUnit.SECONDS)) { "Secret Service timed out" }
            check(process.exitValue() == 0) { "Secret Service unavailable" }
            return process.inputStream
                .bufferedReader()
                .use { it.readText() }
                .trimEnd('\n', '\r')
        } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }
}

/** Where the privacy-lock verifier itself is kept: the platform's store for secrets. */
internal interface VerifierVault {
    /** Written to the marker file; a marker from another vault is not read. */
    val marker: String

    /** The vault's name in messages, such as "Secret Service". */
    val name: String

    fun store(verifier: String)

    fun lookup(): String

    fun clear()
}

/** The demo's vault: the verifier lives only as long as the process, like the demo's data. */
internal class MemoryVault : VerifierVault {
    private var verifier: String? = null
    override val marker = "memory"
    override val name = "Demo storage"

    override fun store(verifier: String) {
        this.verifier = verifier
    }

    override fun lookup(): String = checkNotNull(verifier)

    override fun clear() {
        verifier = null
    }
}

/** Linux: the desktop's Secret Service (GNOME Keyring, KWallet) through `secret-tool`. */
internal class SecretServiceVault(
    private val attributes: List<String>,
    private val command: SecretCommand = SecretToolCommand(),
) : VerifierVault {
    override val marker = "valroot-secret-service-v1"
    override val name = "Secret Service"

    override fun store(verifier: String) {
        command.run(listOf("store", "--label=Valroot privacy lock") + attributes, verifier)
    }

    override fun lookup(): String = command.run(listOf("lookup") + attributes, null)

    override fun clear() {
        command.run(listOf("clear") + attributes, null)
    }
}

/**
 * The verifier behind a marker file in the data folder. The marker keeps the screen locked even when the vault's entry
 * is unavailable; the verifier itself is only in the [vault].
 */
internal class SecureLockStore(
    private val marker: Path,
    private val vault: VerifierVault,
) : LockVerifierStore {
    /** Linux, with [command] standing for `secret-tool`. */
    constructor(marker: Path, command: SecretCommand) : this(marker, SecretServiceVault(attributes(marker), command))

    override val hasLock: Boolean get() = Files.exists(marker)

    /** Where the verifier is kept, in messages. */
    val vaultName: String get() = vault.name

    override fun read(): String {
        check(Files.readString(marker) == vault.marker) { "Unknown privacy lock marker" }
        return vault.lookup().also { check(it.isNotEmpty()) }
    }

    override fun write(verifier: String) {
        vault.store(verifier)
        writePrivately(marker, vault.marker.toByteArray())
    }

    override fun remove() {
        vault.clear()
        Files.delete(marker)
    }

    companion object {
        /** The Secret Service attributes of the data folder holding [marker]. */
        fun attributes(marker: Path) = listOf("application", "valroot", "profile", profileId(marker.parent))

        /** The lock store of [os] for the data folder [directory]. */
        fun forPlatform(
            os: DesktopOs,
            directory: Path,
        ): SecureLockStore {
            val marker = directory.resolve("lock-verifier")
            return when (os) {
                DesktopOs.LINUX -> SecureLockStore(marker, SecretServiceVault(attributes(marker)))
                DesktopOs.MACOS -> SecureLockStore(marker, KeychainVault(profileId(directory)))
                DesktopOs.WINDOWS -> SecureLockStore(marker, DpapiVault(directory.resolve("lock-verifier.dpapi")))
            }
        }

        /** Identifies one data folder in shared stores, so two profiles never share a lock. */
        fun profileId(directory: Path): String =
            MessageDigest
                .getInstance("SHA-256")
                .digest(
                    directory
                        .toAbsolutePath()
                        .normalize()
                        .toString()
                        .toByteArray(Charsets.UTF_8),
                ).joinToString("") { "%02x".format(it) }
    }
}
