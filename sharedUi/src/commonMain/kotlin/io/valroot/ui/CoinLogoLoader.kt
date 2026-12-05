package io.valroot.ui

import androidx.compose.ui.graphics.ImageBitmap
import io.valroot.core.market.CoingeckoMarkets
import io.valroot.ui.model.CoinLogoSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/** Decodes PNG, JPEG or WebP bytes; null when they are not an image. */
internal expect fun decodeLogo(bytes: ByteArray): ImageBitmap?

/** Blocking HTTPS download of a CoinGecko logo URL, at most [maxBytes]; null on any failure. */
internal expect fun downloadLogo(
    url: String,
    maxBytes: Int,
): ByteArray?

/** Logo bytes kept on the device between launches, by URL. */
internal interface LogoStore {
    fun read(url: String): ByteArray?

    fun write(
        url: String,
        bytes: ByteArray,
    )
}

/** Keeps nothing: logos are fetched again on each launch. */
internal object NoLogoStore : LogoStore {
    override fun read(url: String): ByteArray? = null

    override fun write(
        url: String,
        bytes: ByteArray,
    ) = Unit
}

/** Logo files in the host's cache [directory]; without one, [NoLogoStore]. */
internal expect fun logoStore(directory: String?): LogoStore

/**
 * Loads CoinGecko logos from memory, then the device's cache folder, then the network. A logo that failed is not
 * retried until the app restarts, so a missing image never causes repeated requests.
 */
internal class CoinLogoLoader(
    private val store: LogoStore,
    private val download: (String, Int) -> ByteArray? = ::downloadLogo,
) {
    private val memory = mutableMapOf<String, ImageBitmap>()
    private val failed = mutableSetOf<String>()
    private val lock = kotlinx.atomicfu.locks.SynchronizedObject()
    private val downloads = Semaphore(4)

    fun cached(url: String): ImageBitmap? = kotlinx.atomicfu.locks.synchronized(lock) { memory[url] }

    suspend fun load(url: String): ImageBitmap? {
        cached(url)?.let { return it }
        if (kotlinx.atomicfu.locks.synchronized(lock) { url in failed } || CoingeckoMarkets.logoUrl(url) != url) return null
        return try {
            val saved = withContext(Dispatchers.IO) { store.read(url) }
            val bytes =
                saved ?: downloads.withPermit {
                    withContext(Dispatchers.IO) { download(url, io.valroot.core.market.MarketFeedRepository.MAX_LOGO_BYTES) }
                }
            val image = bytes?.let(::decodeLogo)
            if (image != null && saved == null) runCatching { withContext(Dispatchers.IO) { store.write(url, bytes) } }
            kotlinx.atomicfu.locks.synchronized(lock) { if (image == null) failed += url else memory[url] = image }
            image
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            kotlinx.atomicfu.locks.synchronized(lock) { failed += url }
            null
        }
    }

    fun source(urls: Map<String, String>) = CoinLogoSource(urls, ::cached, ::load)
}

/** Local date and time for chart tooltips; longer ranges omit the clock time. */
internal expect fun chartTime(
    millis: Long,
    spanMillis: Long,
): String

/** A moment for everyday text, in the device's language and time zone, such as "29 Nov 2026, 04:25". */
internal expect fun dateTime(millis: Long): String

private val ISO_INSTANT = Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(:\d{2}(\.\d+)?)?Z""")

/** [text] with every ISO-8601 UTC instant in it written as [dateTime], for status messages saved with one. */
internal fun readableTimes(text: String): String =
    ISO_INSTANT.replace(text) { match ->
        runCatching {
            dateTime(
                kotlin.time.Instant
                    .parse(match.value)
                    .toEpochMilliseconds(),
            )
        }.getOrDefault(match.value)
    }

/** Epoch milliseconds for a date and time in the device's time zone; a time skipped by a clock change moves forward. */
internal fun localToEpochMillis(stamp: io.valroot.core.application.LocalStamp): Long =
    kotlinx.datetime
        .LocalDateTime(stamp.year, stamp.month, stamp.day, stamp.hour, stamp.minute, stamp.second)
        .toInstant(kotlinx.datetime.TimeZone.currentSystemDefault())
        .toEpochMilliseconds()

/** The device's time zone name, for example "Europe/Berlin". */
internal fun localZoneName(): String =
    kotlinx.datetime.TimeZone
        .currentSystemDefault()
        .id

/** Local time of day with seconds, for example "14:03:27". */
internal fun clockTime(millis: Long): String {
    val time =
        kotlin.time.Instant
            .fromEpochMilliseconds(millis)
            .toLocalDateTime(kotlinx.datetime.TimeZone.currentSystemDefault())
    return listOf(time.hour, time.minute, time.second).joinToString(":") { it.toString().padStart(2, '0') }
}
