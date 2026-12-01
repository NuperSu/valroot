package io.valroot.desktop

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.market.KrakenPriceTransport
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.ui.OrderBookResult
import io.valroot.ui.host.MarketGate
import io.valroot.ui.host.MarketWork
import kotlinx.coroutines.flow.update
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities

/** CoinGecko linked-coin history requests (currencies other than USD) per backfill run, spaced past its transport's 6-second pacing. */
private const val LINKED_HISTORY_REQUESTS_PER_RUN = 24
private const val LINKED_HISTORY_INTERVAL_MILLIS = 6_100L
private const val LINKED_HISTORY_RATE_LIMIT_WAIT_MILLIS = 61_000L

/** DefiLlama USD history requests per backfill run, one a second: enough for a few years of thirty coins. */
private const val LINKED_USD_HISTORY_REQUESTS_PER_RUN = 600
private const val LINKED_USD_HISTORY_INTERVAL_MILLIS = 1_000L

/**
 * Market feeds, the chain catalog, order books, and linked-coin prices and history. Work runs on the price worker, or on the
 * history worker for backfills, and holds the price gate while it touches the database file.
 */
internal class DesktopPrices(
    private val state: DesktopState,
) {
    private val historyBackfillQueued = AtomicBoolean(false)

    private val market =
        MarketWork(
            object : MarketGate {
                override val stopped: Boolean get() = state.priceRestorePaused || state.closing.get()

                override fun <T> underGate(block: () -> T): T = synchronized(state.priceGate) { block() }

                override fun <T> withApplication(block: (PortfolioApplication) -> T): T =
                    BundledSqliteDatabase(state.file.toString()).use {
                        block(
                            io.valroot.core.storage.ProcessStorageCheck.open { check ->
                                PortfolioApplication(it, System::currentTimeMillis, check)
                            },
                        )
                    }
            },
            state.priceTransport::feed,
        ) { beforeRequest -> KrakenPriceTransport(beforeRequest = beforeRequest)::get }

    fun refreshMarkets(
        maxAgeMillis: Long,
        onResult: (String) -> Unit,
    ) {
        if (state.closing.get()) {
            onResult("The app is closing.")
            return
        }
        try {
            state.priceExecutor.execute {
                val message = market.refreshMarkets(maxAgeMillis, ::refreshCatalogAndPrices)
                state.dataRevision.update { it + 1 }
                SwingUtilities.invokeLater { onResult(message) }
            }
        } catch (_: RejectedExecutionException) {
            onResult("Could not schedule a market refresh.")
        }
    }

    fun fetchOrderBook(
        coinId: String,
        onResult: (OrderBookResult) -> Unit,
    ) {
        try {
            state.priceExecutor.execute {
                val result = market.orderBook(coinId)
                SwingUtilities.invokeLater { onResult(result) }
            }
        } catch (_: RejectedExecutionException) {
            SwingUtilities.invokeLater { onResult(OrderBookResult.Failed("Could not schedule an order book request.")) }
        }
    }

    fun fetchMarketCoin(
        coinId: String,
        onResult: (io.valroot.ui.CoinLookup) -> Unit,
    ) {
        try {
            state.priceExecutor.execute {
                val result = market.coin(coinId)
                SwingUtilities.invokeLater { onResult(result) }
            }
        } catch (_: RejectedExecutionException) {
            SwingUtilities.invokeLater {
                onResult(
                    io.valroot.ui.CoinLookup
                        .Failed("Could not schedule a coin request."),
                )
            }
        }
    }

    fun fetchCandles(
        coinId: String,
        range: io.valroot.core.market.CandleRange,
        onResult: (io.valroot.ui.CandleResult) -> Unit,
    ) {
        try {
            state.priceExecutor.execute {
                val result = market.candles(coinId, range)
                SwingUtilities.invokeLater { onResult(result) }
            }
        } catch (_: RejectedExecutionException) {
            SwingUtilities.invokeLater {
                onResult(
                    io.valroot.ui.CandleResult
                        .Unavailable("Could not schedule a candle request."),
                )
            }
        }
    }

    /**
     * Refreshes the CoinGecko catalog and links EVM and Solana assets, then the prices of Bitcoin and linked coins (CoinGecko first, DefiLlama's
     * US dollar prices as the fallback), logos and missing price history. Each step is isolated, so a failure leaves the caller's refresh
     * successful. Does nothing without market data consent.
     */
    internal fun refreshCatalogAndPrices(
        application: PortfolioApplication,
        periodic: Boolean = false,
        beforeRequest: () -> Unit = {},
    ) {
        if (!application.market.consent()) return
        val feed: (String, String?) -> String = { url, key ->
            beforeRequest()
            state.priceTransport.feed(url, key)
        }
        val usd: (String) -> String = { url ->
            beforeRequest()
            state.defiLlamaTransport.get(url)
        }
        runCatching { application.solanaAssetLinks.refreshCatalog(feed) }
        runCatching { application.linkedCoins.refreshUsdPrices(usd) }
        runCatching { application.linkedCoins.refreshPrices(feed) }
        runCatching { application.linkedCoins.refreshLogos(feed) }
        backfillLinkedCoinHistory(periodic)
    }

    /**
     * Thins saved price history once a day, then fills missing linked-coin price history in the background: DefiLlama's
     * US dollar history back to each coin's
     * first movement, then CoinGecko's year, which is preferred where both exist. Later calls while one is queued do nothing.
     */
    private fun backfillLinkedCoinHistory(periodic: Boolean) {
        if (state.closing.get() || !historyBackfillQueued.compareAndSet(false, true)) return
        runCatching {
            state.historyExecutor.execute {
                historyBackfillQueued.set(false)
                // An interrupted pause (the app closing) ends the run.
                runCatching {
                    backfillSteps(1, 0L, periodic) { application ->
                        application.market.compactPriceHistory()
                        0
                    }
                }
                val usd =
                    runCatching {
                        backfillSteps(LINKED_USD_HISTORY_REQUESTS_PER_RUN, LINKED_USD_HISTORY_INTERVAL_MILLIS, periodic) { application ->
                            application.linkedCoins.backfillUsdHistory(state.defiLlamaTransport::get, maxRequests = 1)
                        }
                    }.getOrDefault(true)
                val other =
                    !state.closing.get() &&
                        runCatching {
                            backfillSteps(
                                LINKED_HISTORY_REQUESTS_PER_RUN,
                                LINKED_HISTORY_INTERVAL_MILLIS,
                                periodic,
                                { it.linkedCoins.historyIntervalMillis() },
                                yieldToScreen = true,
                            ) { application ->
                                application.linkedCoins.backfillHistory(
                                    { url, key -> state.priceTransport.get(url, key.orEmpty()) },
                                    maxRequests = 1,
                                )
                            }
                        }.getOrDefault(true)
                if (usd || other) state.dataRevision.update { it + 1 }
            }
        }.onFailure { historyBackfillQueued.set(false) }
    }

    /**
     * Runs [step] up to [steps] times until it reports no work: [intervalMillis] before the first, then what [nextInterval]
     * gives for the provider's rate limit. Each step and its write run under
     * the price gate on a fresh connection, so a restore never meets an open connection; the pauses run outside it. A
     * rate limit is waited out twice at most; any other failure ends the run. With [yieldToScreen], the run ends while a
     * CoinGecko request for the screen is recent ([io.valroot.core.market.CoingeckoPriority]); the next run continues.
     * Returns whether any step did work.
     */
    private fun backfillSteps(
        steps: Int,
        intervalMillis: Long,
        periodic: Boolean,
        nextInterval: (PortfolioApplication) -> Long = { intervalMillis },
        yieldToScreen: Boolean = false,
        step: (PortfolioApplication) -> Int,
    ): Boolean {
        var changed = false
        var rateLimits = 0
        var wait = intervalMillis
        repeat(steps) {
            Thread.sleep(wait)
            if (yieldToScreen &&
                !io.valroot.core.market.CoingeckoPriority
                    .backgroundMayRun(System.currentTimeMillis())
            ) {
                return changed
            }
            val done =
                try {
                    synchronized(state.priceGate) {
                        if (state.closing.get() || state.priceRestorePaused) return changed
                        BundledSqliteDatabase(state.file.toString()).use { connection ->
                            val application =
                                io.valroot.core.storage.ProcessStorageCheck.open { check ->
                                    PortfolioApplication(connection, System::currentTimeMillis, check)
                                }
                            if (!application.market.consent() ||
                                (periodic && application.settings.automaticRefresh() != true)
                            ) {
                                return changed
                            }
                            wait = nextInterval(application)
                            step(application)
                        }
                    }
                } catch (failure: Exception) {
                    if (failure is InterruptedException) throw failure
                    val limited =
                        (failure as? io.valroot.core.market.CoingeckoProviderException)?.failure ==
                            io.valroot.core.market.CoingeckoProviderFailure.RATE_LIMITED ||
                            (failure as? io.valroot.core.market.DefiLlamaException)?.rateLimited == true
                    if (!limited || ++rateLimits > 2) return changed
                    Thread.sleep(LINKED_HISTORY_RATE_LIMIT_WAIT_MILLIS)
                    return@repeat
                }
            if (done == 0) return changed
            changed = true
        }
        return changed
    }
}
