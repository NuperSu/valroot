package io.valroot.android

import io.valroot.core.market.KrakenPriceTransport
import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters
import io.valroot.core.application.PortfolioApplication
import io.valroot.ui.MARKET_SCHEDULED_AGE_MILLIS
import io.valroot.core.market.KrakenRateLimitedException
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.ui.PriceRefreshPhase
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

internal object AutomaticPriceGate {
    val lock = Any()

    @Volatile var paused = false
}

internal class PriceRefreshTracker {
    val status = MutableStateFlow(PriceRefreshPhase.IDLE)
    private var workerRunning = false
    private var workQueued = false
    private var workRunning = false

    @Synchronized
    fun setWorkerRunning(value: Boolean) {
        workerRunning = value
        publish()
    }

    @Synchronized
    fun setWorkState(
        queued: Boolean,
        running: Boolean,
    ) {
        workQueued = queued
        workRunning = running
        publish()
    }

    private fun publish() {
        status.value =
            when {
                workerRunning || workRunning -> PriceRefreshPhase.RUNNING
                workQueued -> PriceRefreshPhase.QUEUED
                else -> PriceRefreshPhase.IDLE
            }
    }
}

class AutomaticPriceWorker(
    context: Context,
    parameters: WorkerParameters,
) : Worker(context, parameters) {
    companion object {
        internal val tracker = PriceRefreshTracker()
        val status = tracker.status
    }

    override fun doWork(): Result =
        synchronized(AutomaticPriceGate.lock) {
            if (AutomaticPriceGate.paused) {
                Result.retry()
            } else {
                tracker.setWorkerRunning(true)
                try {
                    refresh()
                } finally {
                    tracker.setWorkerRunning(false)
                }
            }
        }

    private fun refresh(): Result =
        try {
            BundledSqliteDatabase(applicationContext.getDatabasePath("portfolio.sqlite").path).use { db ->
                val app = io.valroot.core.storage.ProcessStorageCheck.open { check -> PortfolioApplication(db, System::currentTimeMillis, check) }
                val periodic = inputData.getBoolean("automatic", false)

                fun mayContinue() = !isStopped && !AutomaticPriceGate.paused && (!periodic || app.settings.automaticRefresh() == true)
                if (!mayContinue() || (!app.prices.automaticConsent() && (!periodic || !app.market.consent()))) {
                    return Result.success()
                }
                try {
                    var providerFailure: Exception? = null
                    if (app.prices.automaticConsent()) {
                        try {
                            val generation = app.prices.automaticGeneration()
                            val transport =
                                KrakenPriceTransport(beforeRequest = {
                                    check(mayContinue() && app.prices.automaticConsent() && app.prices.automaticGeneration() == generation)
                                })
                            app.prices.refreshAutomaticSet(transport::get) { check(mayContinue()) }
                            app.prices.recordAutomaticStatus(true)
                        } catch (failure: Exception) {
                            providerFailure = failure
                            if (mayContinue() && app.prices.automaticConsent()) {
                                app.prices.recordAutomaticStatus(false, failure is KrakenRateLimitedException)
                            }
                        }
                    }
                    // CoinGecko runs on its own consent, even when Kraken price refresh is disabled.
                    if (app.market.consent() && mayContinue()) {
                        runCatching {
                            app.market.refreshFeeds(
                                { url, key ->
                                    check(mayContinue() && app.market.consent())
                                    MarketFeedRefresher.transport.feed(url, key)
                                },
                                MARKET_SCHEDULED_AGE_MILLIS,
                            )
                        }
                        MarketFeedRefresher.refreshCatalogAndPrices(app) { check(mayContinue() && app.market.consent()) }
                        if (mayContinue() && app.market.consent()) MarketFeedRefresher.queueHistory(applicationContext, if (periodic) app.settings.wifiOnlyRefresh() else null)
                    }
                    providerFailure?.let { throw it }
                } catch (failure: Exception) {
                    RefreshWorker.dataRevision.update { it + 1 }
                    throw failure
                }
            }
            RefreshWorker.dataRevision.update { it + 1 }
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
}
