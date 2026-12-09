package io.valroot.ui.host

import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.Base64

internal interface DeviceSyncRemote {
    fun download(destination: Path): String?

    fun upload(
        source: Path,
        previousEtag: String?,
    )
}

/** Conditional, bounded transfer of a single device-sync file over HTTPS. */
internal class DeviceSyncWebDav(
    url: String,
    username: String,
    password: String,
    private val openConnection: (String) -> HttpURLConnection = { URI(it).toURL().openConnection() as HttpURLConnection },
) : DeviceSyncRemote {
    private val endpoint: String
    private val authorization: String?

    init {
        val parsed =
            try {
                URI(url)
            } catch (_: Exception) {
                throw IllegalArgumentException("Enter a valid HTTPS WebDAV address")
            }
        require(
            parsed.scheme.equals("https", ignoreCase = true) &&
                !parsed.host.isNullOrBlank() &&
                parsed.rawUserInfo == null &&
                parsed.rawFragment == null,
        ) {
            "Enter a valid HTTPS WebDAV address"
        }
        require(username.isEmpty() == password.isEmpty() && ':' !in username && (username + password).none(Char::isISOControl)) {
            "Enter valid WebDAV credentials"
        }
        endpoint = parsed.toASCIIString()
        authorization =
            username.takeIf(String::isNotEmpty)?.let {
                "Basic " +
                    Base64.getEncoder().encodeToString("$it:$password".toByteArray(Charsets.UTF_8))
            }
    }

    /** Downloads the remote file to [destination], returning its strong ETag, or null when it is absent. */
    override fun download(destination: Path): String? {
        val connection = connection("GET")
        val staging = Files.createTempFile(destination.toAbsolutePath().parent, ".valroot-download-", ".tmp")
        try {
            val status = connection.responseCode
            if (status == HttpURLConnection.HTTP_NOT_FOUND) return null
            require(status != HttpURLConnection.HTTP_UNAUTHORIZED && status != HttpURLConnection.HTTP_FORBIDDEN) {
                "WebDAV authentication failed; check the username and password"
            }
            require(status == HttpURLConnection.HTTP_OK) { "WebDAV download failed (HTTP $status)" }
            val etag = strongEtag(connection.getHeaderField("ETag"))
            connection.inputStream.use { input ->
                Files.newOutputStream(staging, StandardOpenOption.TRUNCATE_EXISTING).use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= MAX_FILE_BYTES) { "The WebDAV file exceeds the supported size limit" }
                        output.write(buffer, 0, count)
                    }
                }
            }
            Files.move(staging, destination, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            return etag
        } finally {
            connection.disconnect()
            Files.deleteIfExists(staging)
        }
    }

    /** Uploads only when the remote version still matches [previousEtag], or creates it when absent. */
    override fun upload(
        source: Path,
        previousEtag: String?,
    ) {
        val size = Files.size(source)
        require(size <= MAX_FILE_BYTES) { "The WebDAV file exceeds the supported size limit" }
        val condition = if (previousEtag == null) null else strongEtag(previousEtag)
        val connection =
            connection("PUT").apply {
                doOutput = true
                setRequestProperty("Content-Type", "application/octet-stream")
                if (condition == null) {
                    setRequestProperty("If-None-Match", "*")
                } else {
                    setRequestProperty("If-Match", condition)
                }
                setFixedLengthStreamingMode(size)
            }
        try {
            Files.newInputStream(source).use { input ->
                connection.outputStream.use { output ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var total = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        total += count
                        require(total <= MAX_FILE_BYTES) { "The WebDAV file exceeds the supported size limit" }
                        output.write(buffer, 0, count)
                    }
                }
            }
            when (val status = connection.responseCode) {
                HttpURLConnection.HTTP_CREATED, HttpURLConnection.HTTP_NO_CONTENT, HttpURLConnection.HTTP_OK -> Unit
                HttpURLConnection.HTTP_PRECON_FAILED -> throw IllegalArgumentException(
                    "The remote WebDAV file changed; download the latest copy before uploading",
                )
                HttpURLConnection.HTTP_UNAUTHORIZED, HttpURLConnection.HTTP_FORBIDDEN ->
                    throw IllegalArgumentException("WebDAV authentication failed; check the username and password")
                else -> throw IllegalArgumentException("WebDAV upload failed (HTTP $status)")
            }
        } finally {
            connection.disconnect()
        }
    }

    private fun connection(method: String) =
        openConnection(endpoint).apply {
            requestMethod = method
            instanceFollowRedirects = false
            connectTimeout = TIMEOUT_MILLIS
            readTimeout = TIMEOUT_MILLIS
            authorization?.let { setRequestProperty("Authorization", it) }
        }

    private fun strongEtag(value: String?): String {
        require(
            value != null &&
                !value.startsWith("W/") &&
                value.length >= 2 &&
                value.first() == '"' &&
                value.last() == '"' &&
                value.drop(1).dropLast(1).none { it == '"' || it == '\r' || it == '\n' },
        ) {
            "The WebDAV server must provide a strong ETag for safe synchronization"
        }
        return value
    }

    private companion object {
        const val BUFFER_SIZE = 16 * 1024
        const val MAX_FILE_BYTES = 256L * 1024 * 1024
        const val TIMEOUT_MILLIS = 30_000
    }
}
