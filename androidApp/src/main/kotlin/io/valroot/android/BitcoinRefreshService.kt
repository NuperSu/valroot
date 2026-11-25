package io.valroot.android

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import io.valroot.core.bitcoin.BitcoinProviderException
import io.valroot.core.bitcoin.BitcoinProviderFailure
import io.valroot.ui.SyncOperation
import io.valroot.ui.SyncPhase
import io.valroot.ui.SyncStatus
import kotlinx.coroutines.flow.update

/** User-started synchronization keeps its own database connection while activities are stopped. */
open class BitcoinRefreshService : Service() {
    private var running = false
    private var wakeLock: PowerManager.WakeLock? = null

    @Volatile private var stopping = false

    /** Why the service stopped early; replaces a failed run's message, since cancellation is the visible cause. */
    @Volatile private var stopMessage = "Sync stopped before it finished. Saved data is unchanged; retry."

    protected open val workExecutor: java.util.concurrent.Executor get() = RefreshWorker.syncExecutor

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        val queued = running
        running = true
        if (wakeLock == null) {
            wakeLock =
                getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Valroot:sync").apply {
                    // A safety bound, not a work limit: Android stops a data-sync service after six hours (onTimeout).
                    acquire(6 * 60 * 60 * 1000L)
                }
        }
        val walletId = intent?.getStringExtra("wallet_id")
        val verifyOrder = intent?.getBooleanExtra("verify_order", false) == true
        val recoverHistory = intent?.getBooleanExtra("recover_history", false) == true
        val withoutBitcoin = intent?.getBooleanExtra("without_bitcoin", false) == true
        val account = intent?.getStringExtra("account_id")?.let { io.valroot.core.model.AccountId(it) }
        val operation =
            when {
                verifyOrder -> SyncOperation.ORDER
                walletId != null -> SyncOperation.DISCOVERY
                else -> SyncOperation.HISTORY
            }
        val initialDetail =
            if (operation == SyncOperation.ORDER) {
                "Verifying Bitcoin order…"
            } else if (operation == SyncOperation.DISCOVERY) {
                "Discovering wallet addresses…"
            } else if (recoverHistory) {
                "Recovering full Bitcoin history…"
            } else {
                "Fetching public history…"
            }
        val notification = SyncNotification.create(this, if (queued) "Bitcoin request queued behind current work…" else initialDetail)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(SyncNotification.ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(SyncNotification.ID, notification)
        }
        if (!queued) RefreshWorker.syncStatus.value = SyncStatus(SyncPhase.SYNCING, initialDetail, operation)
        workExecutor.execute {
            if (stopping) return@execute
            RefreshWorker.syncStatus.value = SyncStatus(SyncPhase.SYNCING, initialDetail, operation)
            var lastNotification = 0L
            val status =
                runRefresh(walletId, verifyOrder, recoverHistory, withoutBitcoin, account) { detail ->
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - lastNotification >= 1000) {
                        SyncNotification.update(this, detail)
                        lastNotification = now
                    }
                }
            // Always written, even after a timeout: a progress report arriving after onTimeout may have set SYNCING again,
            // and periodic refresh waits while the status says SYNCING.
            val final = if (stopping && status.phase == SyncPhase.ERROR) SyncStatus(SyncPhase.ERROR, stopMessage) else status
            RefreshWorker.syncStatus.value = final.copy(operation = operation)
            RefreshWorker.dataRevision.update { it + 1 }
            Handler(Looper.getMainLooper()).post {
                if (stopSelfResult(startId)) stopForeground(STOP_FOREGROUND_REMOVE)
            }
        }
        return START_REDELIVER_INTENT
    }

    protected open fun runRefresh(
        walletId: String?,
        verifyOrder: Boolean,
        recoverHistory: Boolean,
        withoutBitcoin: Boolean,
        account: io.valroot.core.model.AccountId?,
        onProgress: (String) -> Unit,
    ): SyncStatus =
        RefreshWorker.performRefresh(
            applicationContext,
            walletId = walletId,
            verifyOrder = verifyOrder,
            recoverHistory = recoverHistory,
            withoutBitcoin = withoutBitcoin,
            account = account,
            ensureActive = {
                if (stopping) throw BitcoinProviderException(BitcoinProviderFailure.CANCELLED)
            },
            onProgress = onProgress,
        )

    override fun onTimeout(
        startId: Int,
        fgsType: Int,
    ) {
        stopMessage = "Android's background time limit was reached. Saved data is unchanged; retry."
        stopping = true
        RefreshWorker.syncStatus.value = RefreshWorker.syncStatus.value.copy(phase = SyncPhase.ERROR, message = stopMessage)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopping = true
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        super.onDestroy()
    }
}
