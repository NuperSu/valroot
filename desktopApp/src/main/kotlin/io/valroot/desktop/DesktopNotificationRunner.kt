package io.valroot.desktop

import androidx.compose.runtime.MutableState
import io.valroot.core.alerts.NotificationMessage
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.storage.BundledSqliteDatabase
import io.valroot.ui.MARKET_SCHEDULED_AGE_MILLIS
import io.valroot.ui.PRICE_REFRESH_INTERVAL_MILLIS
import io.valroot.ui.PriceRefreshPhase
import io.valroot.ui.cooldownDelayMillis
import kotlinx.coroutines.flow.update
import java.time.LocalDate
import java.time.LocalTime
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities

/** Notification checks start this long after launch while an alert or notification setting is on, then repeat. */
private const val NOTIFICATION_FIRST_CHECK_MILLIS = 30_000L
private const val NOTIFICATION_INTERVAL_MILLIS = 300_000L

/**
 * Background alert checks and the scheduled automatic price refresh. Both run on the price worker under the price gate,
 * and each is scheduled only while its setting allows. [automaticPriceTransport] builds the Kraken transport for a run.
 */
internal class DesktopNotificationRunner(
    private val state: DesktopState,
    private val prices: DesktopPrices,
    private val automaticPriceTransport: (() -> Unit) -> (String) -> String,
    /** True while the privacy lock covers the app; notifications then say only that something arrived. */
    private val locked: () -> Boolean = { false },
) {
    private val app: MutableState<PortfolioApplication> get() = state.app
    private val manualPricePending = AtomicBoolean(false)
    private var automaticPriceTask: ScheduledFuture<*>? = null
    private var notificationTask: ScheduledFuture<*>? = null

    fun checkNotifications(onResult: (Int) -> Unit = {}) {
        try {
            state.priceExecutor.execute { notificationCheck(onResult) }
        } catch (_: RejectedExecutionException) {
            SwingUtilities.invokeLater { onResult(0) }
        }
    }

    fun notificationSettingsChanged() {
        if (reconcileChecks()) checkNotifications()
    }

    /** One check on the price worker with its own connection, then shows what it found and reports the count on the Swing thread. */
    private fun notificationCheck(onResult: (Int) -> Unit) {
        val messages: List<NotificationMessage> =
            runCatching {
                synchronized(state.priceGate) {
                    if (state.priceRestorePaused || state.closing.get()) {
                        emptyList()
                    } else {
                        BundledSqliteDatabase(state.file.toString()).use { connection ->
                            val notifications =
                                io.valroot.core.storage.ProcessStorageCheck
                                    .open { check ->
                                        PortfolioApplication(connection, System::currentTimeMillis, check)
                                    }.notifications
                            val found =
                                notifications.runCheck(
                                    state.priceTransport::feed,
                                    LocalDate.now().toString(),
                                    LocalTime.now().hour,
                                )
                            // What an earlier check could not show is offered again; what fails now waits for the next.
                            val hide = locked()
                            val failed =
                                (notifications.undisplayed() + found).distinctBy { it.key }.filterNot {
                                    if (hide) {
                                        DesktopNotifications.show(
                                            "Valroot",
                                            "New notification",
                                        )
                                    } else {
                                        DesktopNotifications.show(it.title, it.body)
                                    }
                                }
                            notifications.setUndisplayed(failed)
                            found
                        }
                    }
                }
            }.getOrDefault(emptyList())
        state.dataRevision.update { it + 1 }
        SwingUtilities.invokeLater { onResult(messages.size) }
    }

    /**
     * Runs the periodic check only while an alert or notification setting is on. Returns whether checks are running.
     * Called at launch, when settings change, and after a restore; the schedule is guarded by [DesktopState.hostLock].
     */
    internal fun reconcileChecks(): Boolean {
        // A failed read (a busy database, say) leaves the schedule as it is: it decides nothing about the settings.
        val read = if (state.closing.get()) Result.success(false) else runCatching { app.value.notifications.active() }
        synchronized(state.hostLock) {
            val running = notificationTask?.isDone == false
            val active = read.getOrElse { return running }
            if (!active) {
                notificationTask?.cancel(false)
                notificationTask = null
            } else if (!running) {
                notificationTask =
                    runCatching {
                        state.priceExecutor.scheduleWithFixedDelay(
                            { runCatching { notificationCheck {} } },
                            NOTIFICATION_FIRST_CHECK_MILLIS,
                            NOTIFICATION_INTERVAL_MILLIS,
                            TimeUnit.MILLISECONDS,
                        )
                    }.getOrNull()
            }
            return active
        }
    }

    fun refreshAutomaticPrices(onResult: (String) -> Unit) {
        if (state.closing.get() || !manualPricePending.compareAndSet(false, true)) {
            onResult("A price refresh is already queued or the app is closing.")
            return
        }
        if (state.priceRefreshStatus.value == PriceRefreshPhase.IDLE) {
            state.priceRefreshStatus.value = PriceRefreshPhase.QUEUED
        }
        try {
            state.priceExecutor.execute {
                try {
                    runAutomaticPriceRefresh()
                } finally {
                    manualPricePending.set(false)
                }
            }
            onResult("Price refresh queued.")
        } catch (_: RejectedExecutionException) {
            manualPricePending.set(false)
            state.priceRefreshStatus.value = PriceRefreshPhase.IDLE
            onResult("Could not schedule a price refresh.")
        }
    }

    internal fun schedulePrices(enabled: Boolean) {
        automaticPriceTask?.cancel(false)
        automaticPriceTask =
            if (enabled && !state.closing.get()) {
                val delay =
                    cooldownDelayMillis(
                        app.value.prices.automaticLastRunMillis(),
                        PRICE_REFRESH_INTERVAL_MILLIS,
                        System.currentTimeMillis(),
                    )
                state.priceExecutor.scheduleWithFixedDelay(
                    { runAutomaticPriceRefresh(periodic = true) },
                    delay,
                    PRICE_REFRESH_INTERVAL_MILLIS,
                    TimeUnit.MILLISECONDS,
                )
            } else {
                null
            }
    }

    /** Stops the scheduled price refresh and the alert checks; called when the host closes. */
    internal fun cancelSchedules() {
        automaticPriceTask?.cancel(false)
        synchronized(state.hostLock) { notificationTask?.cancel(false) }
    }

    private fun runAutomaticPriceRefresh(periodic: Boolean = false) {
        synchronized(state.priceGate) {
            if (state.priceRestorePaused) {
                state.priceRefreshStatus.value = PriceRefreshPhase.IDLE
                return
            }
            state.priceRefreshStatus.value = PriceRefreshPhase.RUNNING
            try {
                BundledSqliteDatabase(state.file.toString()).use { connection ->
                    val application =
                        io.valroot.core.storage.ProcessStorageCheck.open { check ->
                            PortfolioApplication(connection, System::currentTimeMillis, check)
                        }

                    fun mayContinue() =
                        !state.closing.get() && !state.priceRestorePaused && (!periodic || application.settings.automaticRefresh() == true)
                    val kraken = application.prices.automaticConsent()
                    if (!mayContinue() || (!kraken && (!periodic || !application.market.consent()))) return@use
                    try {
                        if (kraken) refreshKraken(application, ::mayContinue)
                        if (mayContinue() && application.market.consent()) {
                            val beforeRequest = { check(mayContinue() && application.market.consent()) }
                            runCatching {
                                application.market.refreshFeeds(
                                    { url, key ->
                                        beforeRequest()
                                        state.priceTransport.feed(url, key)
                                    },
                                    MARKET_SCHEDULED_AGE_MILLIS,
                                )
                            }
                            prices.refreshCatalogAndPrices(application, periodic, beforeRequest)
                        }
                    } finally {
                        state.dataRevision.update { it + 1 }
                    }
                }
            } catch (failure: Exception) {
                // Saved observations remain available until a later refresh succeeds.
                DesktopLog.failure("Automatic price refresh", failure)
            } finally {
                state.priceRefreshStatus.value = PriceRefreshPhase.IDLE
            }
        }
    }

    private fun refreshKraken(
        application: PortfolioApplication,
        mayContinue: () -> Boolean,
    ) {
        val generation = application.prices.automaticGeneration()
        val transport =
            automaticPriceTransport {
                check(mayContinue() && application.prices.automaticConsent() && application.prices.automaticGeneration() == generation)
            }
        try {
            application.prices.refreshAutomaticSet(transport) { check(mayContinue()) }
            application.prices.recordAutomaticStatus(true)
        } catch (failure: Exception) {
            if (mayContinue() && application.prices.automaticConsent()) {
                application.prices.recordAutomaticStatus(false, failure is io.valroot.core.market.KrakenRateLimitedException)
            }
        }
    }
}
