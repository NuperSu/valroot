package io.valroot.android

import io.valroot.core.market.HttpCoingeckoTransport
import android.content.Context
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.market.CoingeckoProviderException
import io.valroot.core.market.CoingeckoProviderFailure
import io.valroot.core.market.PriceStatus
import io.valroot.core.model.AssetId
import io.valroot.core.storage.BundledSqliteDatabase
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

/** User-requested price history uses a separate worker and database connection. */
internal object PriceHistoryWorker {
    private val executor = Executors.newSingleThreadExecutor()
    private val transport = HttpCoingeckoTransport()
    private val generation = AtomicLong()

    /** Invalidates queued and in-flight requests without waiting for network I/O. */
    fun invalidate() {
        generation.incrementAndGet()
    }

    fun fetchRange(
        context: Context,
        asset: AssetId,
        quote: AssetId,
        days: Int,
        apiKey: String,
        onResult: (String) -> Unit,
    ) {
        val requestGeneration = generation.get()
        executor.execute {
            val message =
                try {
                    withLiveDatabase(context, requestGeneration) { db ->
                        val count =
                            io.valroot.core.storage.ProcessStorageCheck.open { check -> PortfolioApplication(db, System::currentTimeMillis, check) }.prices.fetchHistory(
                                { url ->
                                    checkGeneration(requestGeneration)
                                    transport.get(url, apiKey)
                                },
                                asset,
                                quote,
                                days,
                                authorize = { checkGeneration(requestGeneration) },
                            )
                        "Saved $count Bitcoin price points from CoinGecko."
                    }
                } catch (failure: CoingeckoProviderException) {
                    failure.failure.message
                } catch (_: Exception) {
                    "Could not fetch price history. Check consent, connection and storage."
                }
            RefreshWorker.dataRevision.update { it + 1 }
            onResult(message)
        }
    }

    fun fetch(
        context: Context,
        asset: AssetId,
        quote: AssetId,
        dayUtcMillis: Long,
        apiKey: String,
        onResult: (String) -> Unit,
    ) {
        val requestGeneration = generation.get()
        executor.execute {
            val message =
                try {
                    withLiveDatabase(context, requestGeneration) { db ->
                        val result =
                            io.valroot.core.storage.ProcessStorageCheck.open { check -> PortfolioApplication(db, System::currentTimeMillis, check) }.prices.fetchHistorical(
                                { url ->
                                    checkGeneration(requestGeneration)
                                    transport.get(url, apiKey)
                                },
                                asset,
                                quote,
                                dayUtcMillis,
                                authorize = { checkGeneration(requestGeneration) },
                            )
                        if (result.status == PriceStatus.MISSING) {
                            "No historical quote was returned. Saved prices are unchanged."
                        } else {
                            "Daily historical price saved from CoinGecko."
                        }
                    }
                } catch (failure: CoingeckoProviderException) {
                    failure.failure.message
                } catch (_: Exception) {
                    "Could not fetch a historical price. Check consent, date, connection and storage."
                }
            RefreshWorker.dataRevision.update { it + 1 }
            onResult(message)
        }
    }

    private fun checkGeneration(expected: Long) {
        if (AutomaticPriceGate.paused || generation.get() != expected) {
            throw CoingeckoProviderException(CoingeckoProviderFailure.CANCELLED)
        }
    }

    private fun <T> withLiveDatabase(
        context: Context,
        requestGeneration: Long,
        block: (BundledSqliteDatabase) -> T,
    ): T =
        synchronized(AutomaticPriceGate.lock) {
            checkGeneration(requestGeneration)
            BundledSqliteDatabase(context.getDatabasePath("portfolio.sqlite").path).use(block)
        }
}
