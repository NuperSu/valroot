package io.valroot.ui

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

internal actual fun logoStore(directory: String?): LogoStore = directory?.let { FileLogoStore(File(it)) } ?: NoLogoStore

/**
 * Coin logos as files in the host's cache folder, one per URL, named by the URL's SHA-256. A file older than
 * [maxAgeMillis] counts as missing, so the logo is fetched again and replaced. Files are written beside their final
 * name and moved into place, so a reader never sees a partial image. The operating system may clear the folder; logos
 * are then fetched again.
 */
internal class FileLogoStore(
    private val directory: File,
    private val now: () -> Long = System::currentTimeMillis,
    private val maxAgeMillis: Long = 30L * 86_400_000L,
) : LogoStore {
    override fun read(url: String): ByteArray? {
        val file = file(url)
        if (!file.isFile || now() - file.lastModified() >= maxAgeMillis) return null
        return runCatching { file.readBytes() }.getOrNull()
    }

    override fun write(
        url: String,
        bytes: ByteArray,
    ) {
        require(bytes.size <= io.valroot.core.market.MarketFeedRepository.MAX_LOGO_BYTES)
        directory.mkdirs()
        val target = file(url)
        val partial = File.createTempFile(target.name, ".part", directory)
        try {
            partial.writeBytes(bytes)
            Files.move(partial.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } finally {
            partial.delete()
        }
    }

    private fun file(url: String): File =
        File(
            directory,
            MessageDigest
                .getInstance("SHA-256")
                .digest(url.encodeToByteArray())
                .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') },
        )
}
