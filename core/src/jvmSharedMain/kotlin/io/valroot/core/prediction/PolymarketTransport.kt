package io.valroot.core.prediction

import io.valroot.core.storage.openHttpConnection
import io.valroot.core.storage.readCappedUtf8
import java.io.IOException
import java.io.InterruptedIOException

actual val predictionTransportAvailable = true

internal actual fun polymarketGet(path: String): String {
    require(path.startsWith("/v2/positions?") || path.startsWith("/v2/activity?"))
    val connection = openHttpConnection("https://data-api.polymarket.com$path")
    try {
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 8_000
        connection.readTimeout = 10_000
        connection.setRequestProperty("Accept", "application/json")
        when (connection.responseCode) {
            200 -> return readCappedUtf8(connection.inputStream, 1_048_576, onChunk = {
                if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            }) { error("Polymarket response exceeded the page size limit.") }
            429 -> error("Polymarket is rate-limiting requests. Try again later.")
            else -> error("Polymarket could not open this page. Check the public wallet address and retry from page one.")
        }
    } catch (_: IOException) {
        // Don't expose a URL (containing a wallet address) from a transport exception.
        error("Polymarket is unreachable.")
    } finally {
        connection.disconnect()
    }
}
