package io.valroot.android

import io.valroot.core.market.DefiLlamaTransport
import io.valroot.core.market.HttpCoingeckoTransport
import io.valroot.core.market.KrakenPriceTransport
import android.content.Context
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.ui.OrderBookResult
import io.valroot.ui.host.MarketGate
import io.valroot.ui.host.MarketWork
import kotlinx.coroutines.flow.update
import java.util.concurrent.Executors

/** On-demand CoinGecko market refreshes on their own connection, so network waits never hold the UI database thread. */
internal object MarketFeedRefresher {
    private val executor = Executors.newSingleThreadExecutor()
    val transport = HttpCoingeckoTransport()
    private val defiLlama = DefiLlamaTransport()

    fun refresh(
        context: Context,
        maxAgeMillis: Long,
        onResult: (String) -> Unit,
    ) {
        val market = market(context) { false }
        executor.execute {
            val message = market.refreshMarkets(maxAgeMillis, ::refreshCatalogAndPrices)
            queueHistory(context)
            RefreshWorker.dataRevision.update { it + 1 }
            onResult(message)
        }
    }

    /** Refreshes the CoinGecko catalog when it is due, so exchange symbols can be matched to coins. Never fails the caller. */
    fun refreshCatalog(app: PortfolioApplication) {
        if (app.market.consent()) runCatching { app.solanaAssetLinks.refreshCatalog(transport::feed) }
    }

    /**
     * Refreshes the CoinGecko catalog and links EVM and Solana assets, then the prices of Bitcoin and linked coins (CoinGecko first, DefiLlama's
     * US dollar prices as the fallback) and logos. Each step is isolated, so a failure never fails the caller. Does nothing without market
     * data consent. Missing price history is filled afterwards by [queueHistory], outside the caller's connection and locks.
     */
    fun refreshCatalogAndPrices(
        app: PortfolioApplication,
        beforeRequest: () -> Unit = {},
    ) {
        if (!app.market.consent()) return
        val feed: (String, String?) -> String = { url, key ->
            beforeRequest()
            transport.feed(url, key)
        }
        val usd: (String) -> String = { url ->
            beforeRequest()
            defiLlama.get(url)
        }
        runCatching { app.solanaAssetLinks.refreshCatalog(feed) }
        runCatching { app.linkedCoins.refreshUsdPrices(usd) }
        runCatching { app.linkedCoins.refreshPrices(feed) }
        runCatching { app.linkedCoins.refreshLogos(feed) }
    }

    private val historyExecutor = Executors.newSingleThreadExecutor()
    private val historyQueued = java.util.concurrent.atomic.AtomicBoolean(false)

    /**
     * Thins saved price history once a day, then fills missing linked-coin price history in the background: DefiLlama's
     * US dollar history, then CoinGecko's. One
     * request at a time takes the price gate on a fresh connection, so a restore never meets an open connection; the
     * waits the providers' rate limits need run outside the gate, so price checks, order books and restores are not held
     * up. A call while one is queued does nothing.
     */
    fun queueHistory(
        context: Context,
        automaticWifiOnly: Boolean? = null,
    ) {
        if (automaticWifiOnly != null) {
            AutomaticHistoryWorker.schedule(context, automaticWifiOnly)
            return
        }
        if (!historyQueued.compareAndSet(false, true)) return
        historyExecutor.execute {
            historyQueued.set(false)
            runHistory(context) { true }
        }
    }

    fun runHistory(context: Context, allowed: (PortfolioApplication) -> Boolean) {
        val path = context.applicationContext.getDatabasePath("portfolio.sqlite").path
        // One step that reports no work, so the downloads below start without a wait.
        historySteps(path, 1, allowed) { app ->
            app.market.compactPriceHistory()
            0 to 0L
        }
        val usd =
            historySteps(path, USD_HISTORY_REQUESTS_PER_RUN, allowed) { app ->
                app.linkedCoins.backfillUsdHistory(defiLlama::get, maxRequests = 1) to USD_HISTORY_INTERVAL_MILLIS
            }
        val coingecko =
            historySteps(path, HISTORY_REQUESTS_PER_RUN, allowed, yieldToScreen = true) { app ->
                app.linkedCoins.backfillHistory({ url, key -> transport.get(url, key.orEmpty()) }, maxRequests = 1) to
                    app.linkedCoins.historyIntervalMillis()
            }
        if (usd || coingecko) RefreshWorker.dataRevision.update { it + 1 }
    }

    /**
     * Runs [step] up to [steps] times until it reports no work, waiting the interval it returns between steps. A rate
     * limit is waited out twice at most; any other failure ends the run. With [yieldToScreen], the run ends while a
     * CoinGecko request for the screen is recent ([io.valroot.core.market.CoingeckoPriority]); the next run continues.
     * Returns whether any step did work.
     */
    private fun historySteps(
        path: String,
        steps: Int,
        allowed: (PortfolioApplication) -> Boolean,
        yieldToScreen: Boolean = false,
        step: (PortfolioApplication) -> Pair<Int, Long>,
    ): Boolean {
        var changed = false
        var limits = 0
        repeat(steps) { index ->
            if (yieldToScreen && !io.valroot.core.market.CoingeckoPriority.backgroundMayRun(System.currentTimeMillis())) return changed
            val (done, wait) =
                try {
                    synchronized(AutomaticPriceGate.lock) {
                        if (AutomaticPriceGate.paused) return changed
                        BundledSqliteDatabase(path).use { db ->
                            val app =
                                io.valroot.core.storage.ProcessStorageCheck.open { check ->
                                    PortfolioApplication(db, System::currentTimeMillis, check)
                                }
                            if (!app.market.consent() || !allowed(app)) return changed
                            step(app)
                        }
                    }
                } catch (failure: Exception) {
                    val limited =
                        (failure as? io.valroot.core.market.CoingeckoProviderException)?.failure ==
                            io.valroot.core.market.CoingeckoProviderFailure.RATE_LIMITED ||
                            (failure as? io.valroot.core.market.DefiLlamaException)?.rateLimited == true
                    if (!limited || ++limits > 2) return changed
                    Thread.sleep(HISTORY_RATE_LIMIT_WAIT_MILLIS)
                    return@repeat
                }
            if (done == 0) return changed
            changed = true
            if (index + 1 < steps) Thread.sleep(wait)
        }
        return changed
    }

    private const val USD_HISTORY_REQUESTS_PER_RUN = 40
    private const val USD_HISTORY_INTERVAL_MILLIS = 1_000L
    private const val HISTORY_REQUESTS_PER_RUN = 12
    private const val HISTORY_RATE_LIMIT_WAIT_MILLIS = 60_000L

    /**
     * Runs a price alert and notification check on this executor, posts what it finds and reports how many were posted.
     * Nothing runs while a restore is in progress or [closing] is true. Screens reload only after a check that ran, since
     * only that one can save market data or alert state.
     */
    fun checkNotifications(
        context: Context,
        closing: () -> Boolean,
        onResult: (Int) -> Unit,
    ) {
        val app = context.applicationContext
        executor.execute {
            val posted =
                synchronized(AutomaticPriceGate.lock) {
                    if (AutomaticPriceGate.paused || closing()) return@synchronized 0
                    val count = runCatching { checkPriceAlerts(app) }.getOrNull() ?: return@synchronized 0
                    RefreshWorker.dataRevision.update { it + 1 }
                    count
                }
            onResult(posted)
        }
    }

    /** Loads Kraken's order book for [coinId] on this executor, under the same pause gate as market refreshes. */
    fun orderBook(
        context: Context,
        coinId: String,
        closing: () -> Boolean,
        onResult: (OrderBookResult) -> Unit,
    ) {
        val market = market(context, closing)
        executor.execute {
            val result = market.orderBook(coinId)
            onResult(result)
        }
    }

    fun candles(
        context: Context,
        coinId: String,
        range: io.valroot.core.market.CandleRange,
        closing: () -> Boolean,
        onResult: (io.valroot.ui.CandleResult) -> Unit,
    ) {
        val market = market(context, closing)
        executor.execute {
            val result = market.candles(coinId, range)
            onResult(result)
        }
    }

    fun coin(
        context: Context,
        coinId: String,
        closing: () -> Boolean,
        onResult: (io.valroot.ui.CoinLookup) -> Unit,
    ) {
        val market = market(context, closing)
        executor.execute { onResult(market.coin(coinId)) }
    }

    /** Shared market work on a fresh connection to the app's database, stopped by a restore or by [closing]. */
    private fun market(
        context: Context,
        closing: () -> Boolean,
    ): MarketWork {
        val path = context.applicationContext.getDatabasePath("portfolio.sqlite").path
        return MarketWork(
            object : MarketGate {
                override val stopped: Boolean get() = AutomaticPriceGate.paused || closing()

                override fun <T> underGate(block: () -> T): T = synchronized(AutomaticPriceGate.lock) { block() }

                override fun <T> withApplication(block: (PortfolioApplication) -> T): T =
                    BundledSqliteDatabase(path).use { block(io.valroot.core.storage.ProcessStorageCheck.open { check -> PortfolioApplication(it, System::currentTimeMillis, check) }) }
            },
            transport::feed,
        ) { beforeRequest -> KrakenPriceTransport(beforeRequest = beforeRequest)::get }
    }
}
