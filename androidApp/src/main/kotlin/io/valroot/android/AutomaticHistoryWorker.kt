package io.valroot.android

import android.content.Context
import android.net.ConnectivityManager
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters

/** Periodic backfills own their network constraint even after the wallet or price worker finishes. */
class AutomaticHistoryWorker(
    context: Context,
    parameters: WorkerParameters,
) : Worker(context, parameters) {
    override fun doWork(): Result {
        val network = applicationContext.getSystemService(ConnectivityManager::class.java) ?: return Result.retry()
        val deadline = android.os.SystemClock.elapsedRealtime() + 7 * 60_000L
        MarketFeedRefresher.runHistory(applicationContext) { app ->
            !isStopped && android.os.SystemClock.elapsedRealtime() < deadline &&
                app.settings.automaticRefresh() == true && network.activeNetwork != null &&
                (!app.settings.wifiOnlyRefresh() || !network.isActiveNetworkMetered)
        }
        return Result.success()
    }

    companion object {
        internal fun schedule(
            context: Context,
            wifiOnly: Boolean,
            name: String = "valroot-price-history",
            initialDelayMillis: Long = 0,
        ): androidx.work.Operation {
            val request = OneTimeWorkRequestBuilder<AutomaticHistoryWorker>()
                .setInitialDelay(initialDelayMillis, java.util.concurrent.TimeUnit.MILLISECONDS)
                .setConstraints(AndroidRefreshScheduling.constraints(wifiOnly))
                .build()
            return WorkManager.getInstance(context).enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, request)
        }
    }
}
