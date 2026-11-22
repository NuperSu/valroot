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
                if (!app.prices.automaticConsent() ||
                    (inputData.getBoolean("automatic", false) && app.settings.automaticRefresh() == false)
                ) {
                    return Result.success()
                }
                try {
                    val generation = app.prices.automaticGeneration()
                    val transport =
                        KrakenPriceTransport(beforeRequest = {
                            check(
                                !isStopped && !AutomaticPriceGate.paused && app.prices.automaticConsent() &&
                                    (!inputData.getBoolean("automatic", false) || app.settings.automaticRefresh() != false) &&
                                    app.prices.automaticGeneration() == generation,
                            )
                        })
                    app.prices.refreshAutomaticSet(transport::get) { check(!isStopped && !AutomaticPriceGate.paused) }
                    app.prices.recordAutomaticStatus(true)
                    // Market lists ride on the same schedule; a failure here never fails the price refresh.
                    if (app.market.consent()) {
                        runCatching { app.market.refreshFeeds(MarketFeedRefresher.transport::feed, MARKET_SCHEDULED_AGE_MILLIS) }
                        MarketFeedRefresher.refreshCatalogAndPrices(app)
                        MarketFeedRefresher.queueHistory(applicationContext)
                    }
                } catch (failure: Exception) {
                    if (!isStopped &&
                        !AutomaticPriceGate.paused
                    ) {
                        app.prices.recordAutomaticStatus(false, failure is KrakenRateLimitedException)
                    }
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
