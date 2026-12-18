package io.valroot.ui.host

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.Base64

internal sealed interface DeviceSyncDownload {
    data object Missing : DeviceSyncDownload

    data object Unchanged : DeviceSyncDownload

    data class Received(
        val etag: String,
    ) : DeviceSyncDownload
}

internal interface DeviceSyncRemote {
    fun download(
        destination: Path,
        knownEtag: String? = null,
    ): DeviceSyncDownload

    /** Returns a validator for the bytes just uploaded if the server supplied one. */
    fun upload(
        source: Path,
        previousEtag: String?,
    ): String?
}

/** Conditional, bounded transfer of a single device-sync file over HTTPS. */
internal class DeviceSyncWebDav(
    url: String,
    username: String,
    password: String,
    private val lockClient: OkHttpClient = LOCK_CLIENT,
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

    /** Writes to [destination] only after a complete response with a strong validator. */
    override fun download(
        destination: Path,
        knownEtag: String?,
    ): DeviceSyncDownload = download(destination, knownEtag, weakEtagRetries = 1)

    private fun download(
        destination: Path,
        knownEtag: String?,
        weakEtagRetries: Int,
    ): DeviceSyncDownload {
        val condition = knownEtag?.let(::strongEtag)
        val connection = connection("GET")
        condition?.let { connection.setRequestProperty("If-None-Match", it) }
        var staging: Path? = null
        try {
            val status = connection.responseCode
            val responseEtag = connection.getHeaderField("ETag")
            if (status == HttpURLConnection.HTTP_NOT_FOUND) return DeviceSyncDownload.Missing
            if (status == HttpURLConnection.HTTP_NOT_MODIFIED && condition != null) {
                // If-None-Match also permits weak matches. Only an exact strong match validates our cached bytes.
                if (responseEtag == condition) return DeviceSyncDownload.Unchanged
                connection.disconnect()
                return download(destination, null, weakEtagRetries)
            }
            require(status != HttpURLConnection.HTTP_UNAUTHORIZED && status != HttpURLConnection.HTTP_FORBIDDEN) {
                "WebDAV authentication failed; check the username and password"
            }
            require(status == HttpURLConnection.HTTP_OK) { "WebDAV download failed (HTTP $status)" }
            if (responseEtag?.startsWith("W/") == true && weakEtagRetries > 0) {
                connection.disconnect()
                Thread.sleep(1_100)
                return download(destination, knownEtag, weakEtagRetries - 1)
            }
            val etag = strongEtag(responseEtag)
            val downloaded = Files.createTempFile(destination.toAbsolutePath().parent, ".valroot-download-", ".tmp").also { staging = it }
            connection.inputStream.use { input ->
                Files.newOutputStream(downloaded, StandardOpenOption.TRUNCATE_EXISTING).use { output ->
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
            Files.move(downloaded, destination, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            return DeviceSyncDownload.Received(etag)
        } finally {
            connection.disconnect()
            staging?.let { Files.deleteIfExists(it) }
        }
    }

    /** Uploads only when the remote version still matches [previousEtag], or creates it when absent. */
    override fun upload(
        source: Path,
        previousEtag: String?,
    ): String? {
        val size = Files.size(source)
        require(size <= MAX_FILE_BYTES) { "The WebDAV file exceeds the supported size limit" }
        val condition = if (previousEtag == null) null else strongEtag(previousEtag)
        val lockToken = if (condition == null) null else acquireLock()
        var put: HttpURLConnection? = null
        var putFailure: Throwable? = null
        try {
            val connection =
                connection("PUT").apply {
                    put = this
                    doOutput = true
                    setRequestProperty("Content-Type", "application/octet-stream")
                    if (condition == null) {
                        setRequestProperty("If-None-Match", "*")
                    } else {
                        setRequestProperty("If-Match", condition)
                    }
                    lockToken?.let { setRequestProperty("If", "($it)") }
                    setFixedLengthStreamingMode(size)
                }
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
                HttpURLConnection.HTTP_CREATED, HttpURLConnection.HTTP_NO_CONTENT, HttpURLConnection.HTTP_OK ->
                    return connection.getHeaderField("ETag")?.takeIf(::isStrongWebDavEtag)
                HttpURLConnection.HTTP_PRECON_FAILED -> throw IllegalArgumentException(
                    "The remote WebDAV file changed; download the latest copy before uploading",
                )
                HttpURLConnection.HTTP_UNAUTHORIZED, HttpURLConnection.HTTP_FORBIDDEN ->
                    throw IllegalArgumentException("WebDAV authentication failed; check the username and password")
                else -> throw IllegalArgumentException("WebDAV upload failed (HTTP $status)")
            }
        } catch (failure: Throwable) {
            putFailure = failure
            throw failure
        } finally {
            put?.disconnect()
            if (lockToken != null) {
                try {
                    releaseLock(lockToken)
                } catch (unlockFailure: Throwable) {
                    if (putFailure != null) putFailure.addSuppressed(unlockFailure) else throw unlockFailure
                }
            }
        }
    }

    /** Class 2 servers serialize writes to an existing resource while ETag CAS detects stale copies. */
    private fun acquireLock(): String? {
        val options = connection("OPTIONS")
        val class2 =
            try {
                options.responseCode in 200..299 &&
                    options
                        .getHeaderField("DAV")
                        .orEmpty()
                        .split(',')
                        .any { it.trim() == "2" }
            } finally {
                options.disconnect()
            }
        if (!class2) return null

        val lock =
            lockRequest(
                "LOCK",
                mapOf(
                    "Content-Type" to "application/xml; charset=utf-8",
                    "Timeout" to "Second-300",
                    "Depth" to "0",
                ),
                LOCK_BODY,
            )
        try {
            val status = lock.code
            require(status == HttpURLConnection.HTTP_OK || status == HttpURLConnection.HTTP_CREATED) {
                "WebDAV server advertises class 2 locking but could not lock the existing file (HTTP $status)"
            }
            val token = lock.headers["Lock-Token"]
            require(!token.isNullOrBlank() && token.startsWith("<") && token.endsWith(">")) {
                "WebDAV server did not return a valid lock token"
            }
            return token
        } finally {
            lock.close()
        }
    }

    private fun releaseLock(token: String) {
        val unlock = lockRequest("UNLOCK", mapOf("Lock-Token" to token), null)
        try {
            val status = unlock.code
            require(status == HttpURLConnection.HTTP_OK || status == HttpURLConnection.HTTP_NO_CONTENT) {
                "WebDAV upload completed, but releasing its lock failed (HTTP $status)"
            }
        } finally {
            unlock.close()
        }
    }

    private fun lockRequest(
        method: String,
        headers: Map<String, String>,
        body: ByteArray?,
    ): okhttp3.Response {
        val requestBody = body?.toRequestBody("application/xml; charset=utf-8".toMediaType())
        val builder = Request.Builder().url(endpoint)
        headers.forEach { (name, value) -> builder.header(name, value) }
        authorization?.let { builder.header("Authorization", it) }
        return lockClient.newCall(builder.method(method, requestBody).build()).execute()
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
        require(value != null && isStrongWebDavEtag(value)) {
            "The WebDAV server must provide a strong ETag for safe synchronization"
        }
        return value
    }

    private companion object {
        const val BUFFER_SIZE = 16 * 1024
        const val MAX_FILE_BYTES = 256L * 1024 * 1024
        const val TIMEOUT_MILLIS = 30_000
        val LOCK_CLIENT =
            OkHttpClient
                .Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .retryOnConnectionFailure(false)
                .connectTimeout(TIMEOUT_MILLIS.toLong(), java.util.concurrent.TimeUnit.MILLISECONDS)
                .readTimeout(TIMEOUT_MILLIS.toLong(), java.util.concurrent.TimeUnit.MILLISECONDS)
                .build()

        val LOCK_BODY =
            (
                """<?xml version="1.0" encoding="utf-8"?><d:lockinfo xmlns:d="DAV:">""" +
                    "<d:lockscope><d:exclusive/></d:lockscope><d:locktype><d:write/></d:locktype>" +
                    "<d:owner>Valroot device sync</d:owner></d:lockinfo>"
            ).encodeToByteArray()
    }
}

internal fun isStrongWebDavEtag(value: String): Boolean =
    value.length >= 2 &&
        value.first() == '"' &&
        value.last() == '"' &&
        value.substring(1, value.lastIndex).none { it == '"' || it.isISOControl() || it == ' ' }
