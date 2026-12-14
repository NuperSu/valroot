package io.valroot.core.bitcoin

import io.valroot.core.storage.openHttpConnection
import io.valroot.core.storage.readCappedUtf8
import io.valroot.core.storage.requireHttpsBaseUrl
import io.valroot.core.storage.retryAfterMillisOrNull
import java.io.IOException
import java.net.SocketTimeoutException

/** Requests public Bitcoin data from Blockstream without forwarding requests to redirects. */
class BlockstreamTransport(
    private val endpoint: String = "https://blockstream.info/api",
    onProgress: (String) -> Unit = {},
    private val ensureActive: () -> Unit = {},
) : EsploraTransport {
    init {
        requireHttpsBaseUrl(endpoint)
    }

    private val paced =
        PacedEsploraTransport(
            delegate = EsploraTransport(::request),
            nowMillis = { System.nanoTime() / 1_000_000 },
            sleepMillis = { delay ->
                try {
                    Thread.sleep(delay)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw BitcoinProviderException(BitcoinProviderFailure.CANCELLED)
                }
            },
            ensureActive = ::ensureRequestActive,
            onRetry = { onProgress(it.userMessage) },
        )

    override fun get(path: String): String = paced.get(path)

    private fun ensureRequestActive() {
        ensureActive()
        if (Thread.currentThread().isInterrupted) throw BitcoinProviderException(BitcoinProviderFailure.CANCELLED)
    }

    private fun request(path: String): String {
        require(
            (
                path.startsWith("/address/") ||
                    path == "/blocks/tip/hash" ||
                    path == "/blocks/tip/height" ||
                    path.matches(BLOCK_PATH) ||
                    path.matches(HEIGHT_PATH)
            ) &&
                !path.contains("..") &&
                !path.contains('?') &&
                !path.contains('#'),
        )
        val connection = openHttpConnection("${endpoint.trimEnd('/')}$path")
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 20_000
            connection.instanceFollowRedirects = false
            val response = connection.responseCode
            if (response == 429) {
                throw BitcoinProviderException(BitcoinProviderFailure.RATE_LIMITED, retryAfterMillisOrNull(connection))
            }
            // Server errors are temporary and another provider may answer; a 4xx rejects this request, which another
            // provider would reject too (Esplora refuses an address with too much history with 400).
            if (response in 500..599) throw BitcoinProviderException(BitcoinProviderFailure.TEMPORARILY_UNAVAILABLE)
            if (response !in 200..299) throw BitcoinProviderException(BitcoinProviderFailure.UNAVAILABLE)
            return readCappedUtf8(connection.inputStream, MAX_RESPONSE_BYTES, onChunk = ::ensureRequestActive) {
                throw BitcoinProviderException(BitcoinProviderFailure.RESPONSE_TOO_LARGE)
            }
        } catch (_: SocketTimeoutException) {
            ensureRequestActive()
            throw BitcoinProviderException(BitcoinProviderFailure.TIMEOUT)
        } catch (_: IOException) {
            ensureRequestActive()
            throw BitcoinProviderException(BitcoinProviderFailure.OFFLINE)
        } finally {
            connection.disconnect()
        }
    }
}

private val BLOCK_PATH = Regex("/block/[0-9a-f]{64}(/txids)?")
private val HEIGHT_PATH = Regex("/block-height/[0-9]+")

/** A history page holds up to 25 full transactions; very large consolidations can exceed several megabytes. */
private const val MAX_RESPONSE_BYTES = 16 * 1024 * 1024
