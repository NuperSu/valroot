package io.valroot.core.storage

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URI

internal fun openHttpConnection(url: String): HttpURLConnection = URI(url).toURL().openConnection() as HttpURLConnection

internal fun requireHttpsBaseUrl(baseUrl: String) {
    val uri = URI(baseUrl)
    require(uri.scheme == "https" && uri.host != null && uri.userInfo == null && uri.query == null && uri.fragment == null)
}

/** Reads UTF-8 text from [stream], failing via [onTooLarge] if it exceeds [maxBytes]. */
internal inline fun readCappedUtf8(
    stream: InputStream,
    maxBytes: Int,
    onChunk: () -> Unit = {},
    onTooLarge: () -> Nothing,
): String =
    stream.use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (true) {
            onChunk()
            val count = input.read(buffer)
            if (count < 0) break
            if (output.size() + count > maxBytes) onTooLarge()
            output.write(buffer, 0, count)
        }
        output.toByteArray().toString(Charsets.UTF_8)
    }

/** Parses `Retry-After` in seconds or as an HTTP date, or returns null when missing or unreadable. */
internal fun retryAfterMillisOrNull(
    connection: HttpURLConnection,
    wallClock: () -> Long = System::currentTimeMillis,
): Long? {
    val value = connection.getHeaderField("Retry-After")?.trim() ?: return null
    if (value.isNotEmpty() && value.all { it in '0'..'9' }) {
        val seconds = value.toLongOrNull() ?: return Long.MAX_VALUE
        return if (seconds > Long.MAX_VALUE / 1_000L) Long.MAX_VALUE else seconds * 1_000L
    }
    val at = connection.getHeaderFieldDate("Retry-After", -1)
    return if (at < 0) null else (at - wallClock()).coerceAtLeast(0L)
}

internal fun retryAfterMillis(
    connection: HttpURLConnection,
    wallClock: () -> Long,
    fallbackMillis: Long,
    minMillis: Long = 0L,
    maxMillis: Long,
): Long = (retryAfterMillisOrNull(connection, wallClock) ?: fallbackMillis).coerceIn(minMillis, maxMillis)

/**
 * Opens an [HttpURLConnection] with fixed timeouts and no redirects, runs [block], maps timeouts/IO errors via
 * [onFailure], and always disconnects.
 */
internal inline fun <T> withHttpConnection(
    url: String,
    openConnection: (String) -> HttpURLConnection,
    connectTimeout: Int = 10_000,
    readTimeout: Int = 60_000,
    provider: String,
    onTimeout: () -> Nothing = { throw IllegalStateException("$provider did not respond in time.") },
    onIoError: () -> Nothing = { throw IllegalStateException("Could not reach $provider.") },
    block: (HttpURLConnection) -> T,
): T {
    val connection =
        try {
            openConnection(url)
        } catch (_: Exception) {
            onIoError()
        }
    try {
        connection.connectTimeout = connectTimeout
        connection.readTimeout = readTimeout
        connection.instanceFollowRedirects = false
        return block(connection)
    } catch (_: SocketTimeoutException) {
        onTimeout()
    } catch (_: IOException) {
        onIoError()
    } finally {
        connection.disconnect()
    }
}

/** Configures [this] for a JSON POST with [payload] and writes the request body. */
internal fun HttpURLConnection.postJson(
    payload: ByteArray,
    fixedLength: Boolean = false,
) {
    requestMethod = "POST"
    doOutput = true
    setRequestProperty("Content-Type", "application/json")
    if (fixedLength) setFixedLengthStreamingMode(payload.size)
    outputStream.use { it.write(payload) }
}

/** Process-wide request pacer supporting a global minimum gap, optional per-key spacing, and rate-limit cooldowns. */
internal class PathPacer(
    private val minGapMillis: Long,
    private val keySpacing: Map<String, Long> = emptyMap(),
) {
    private var lastAt: Long? = null
    private val lastByKey = mutableMapOf<String, Long>()
    private var blockedUntil: Long? = null

    @Synchronized
    fun await(
        key: String? = null,
        clock: () -> Long,
        sleep: (Long) -> Unit,
        beforeRequest: () -> Unit,
        onBlocked: (Long) -> Nothing,
    ) {
        blockedUntil?.let { until ->
            val remaining = until - clock()
            if (remaining > 0) onBlocked(remaining)
        }
        val now = clock()
        val keyGap = key?.let { keySpacing[it] }
        val wait =
            maxOf(
                lastAt?.let { minGapMillis - (now - it) } ?: 0L,
                if (key != null && keyGap != null) lastByKey[key]?.let { keyGap - (now - it) } ?: 0L else 0L,
            )
        if (wait > 0) sleep(wait)
        beforeRequest()
        val sentAt = clock()
        lastAt = sentAt
        if (key != null && keyGap != null) lastByKey[key] = sentAt
    }

    @Synchronized
    fun block(
        clock: () -> Long,
        delayMillis: Long,
    ) {
        blockedUntil = clock() + delayMillis
    }
}
