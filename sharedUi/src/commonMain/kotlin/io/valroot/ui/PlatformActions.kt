package io.valroot.ui

import io.valroot.core.application.PortfolioApplication
import io.valroot.core.model.AssetId
import io.valroot.core.model.TrackingTargetId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

enum class SyncPhase { IDLE, SYNCING, SUCCESS, ERROR }

enum class SyncOperation { HISTORY, DISCOVERY, ORDER, PRICES }

enum class PriceRefreshPhase { IDLE, QUEUED, RUNNING }

private val idlePriceRefresh = MutableStateFlow(PriceRefreshPhase.IDLE)
private val noOpenedBackup = MutableStateFlow<BackupSelection?>(null)
private val noBackupWork = MutableStateFlow<String?>(null)

data class SyncStatus(
    val phase: SyncPhase = SyncPhase.IDLE,
    val message: String = "Not synced yet",
    val operation: SyncOperation = SyncOperation.HISTORY,
)

data class RefreshPreferences(
    val automaticRefresh: Boolean = false,
    val wifiOnly: Boolean = false,
)

data class RefreshSchedulePlan(
    val walletHistory: Boolean,
    val prices: Boolean,
    val wifiOnly: Boolean,
)

fun refreshSchedulePlan(
    preferences: RefreshPreferences,
    historySources: Boolean,
    priceConsent: Boolean,
) = RefreshSchedulePlan(
    preferences.automaticRefresh && historySources,
    preferences.automaticRefresh && priceConsent,
    preferences.wifiOnly,
)

const val WALLET_REFRESH_INTERVAL_MILLIS = 30L * 60_000L
const val PRICE_REFRESH_INTERVAL_MILLIS = 60L * 60_000L

/** Scheduled and on-open market refreshes skip feeds younger than this; a manual refresh uses one minute. */
const val MARKET_SCHEDULED_AGE_MILLIS = 15L * 60_000L

/**
 * Delay before the next scheduled run. It is zero when there is no successful run or the last one is due, so a run
 * never repeats on app start within the interval after a success.
 */
fun cooldownDelayMillis(
    lastSuccessMillis: Long?,
    intervalMillis: Long,
    nowMillis: Long,
): Long {
    if (lastSuccessMillis == null) return 0L
    return (lastSuccessMillis + intervalMillis - nowMillis).coerceAtLeast(0L)
}

/** Saves the schedule preference and reschedules work using the existing provider permissions. */
internal fun applyAutomaticRefresh(
    app: PortfolioApplication,
    host: PlatformActions,
    enabled: Boolean,
) {
    val preferences = host.refreshPreferences().copy(automaticRefresh = enabled)
    app.settings.setRefreshPreferences(enabled, preferences.wifiOnly)
    host.updateRefreshPreferences(preferences)
}

internal const val SOURCE_SCHEDULE_FAILURE = "Account saved. Automatic refresh could not be scheduled. Check sync settings."

internal suspend fun PlatformActions.rescheduleSourceRefresh(): Boolean =
    withContext(dispatcher) {
        try {
            updateRefreshPreferences(refreshPreferences())
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

data class UnlockResult(
    val success: Boolean,
    val message: String? = null,
)

/** A chosen backup's visible name and selection identity. */
data class BackupSelection(
    val name: String,
    val generation: Int,
)

/**
 * Local application work uses [dispatcher]. Provider requests run elsewhere: hosts run refreshes on their own workers,
 * and the UI calls blocking provider checks (exchange keys, endpoints) on an I/O dispatcher.
 */
interface PlatformActions {
    val dispatcher: CoroutineDispatcher
    val dataRevision: StateFlow<Long>
    val syncStatus: StateFlow<SyncStatus>
    val priceRefreshStatus: StateFlow<PriceRefreshPhase> get() = idlePriceRefresh

    /**
     * The exact name of the backup selected for restore, including files handed to the app with "Open with".
     */
    val openedBackup: StateFlow<BackupSelection?> get() = noOpenedBackup

    /**
     * A folder for coin logo files that survives restarts and that the operating system may clear, such as Android's
     * cache directory. Without one, logos are fetched again on each launch.
     */
    val logoCacheDirectory: String? get() = null

    /** Opens the backup picker. Publishes the selection and reports a message only if the picker fails. */
    fun selectRestoreBackup(onResult: (String?) -> Unit) {
        onResult(null)
    }

    /** Drops [openedBackup] when its restore dialog closes without restoring. */
    fun forgetOpenedBackup() {}

    /** The appearance key last saved, kept by the host so the app starts in it without a database read on the UI thread. */
    val savedThemeKey: String? get() = null

    /**
     * The appearance in use: its saved key and whether it is dark. A host keeps the key for its start screen, which shows
     * before local data opens, and styles its system bars.
     */
    fun appearanceChanged(
        themeKey: String,
        dark: Boolean,
    ) {}

    /**
     * What a backup save or restore is doing once its file is chosen, such as "Restoring backup…", or null when none
     * runs. The app shows it until the result arrives.
     */
    val backupWork: StateFlow<String?> get() = noBackupWork

    val deviceSyncSupported: Boolean get() = false

    fun syncDevices(
        url: String,
        username: String,
        webDavPassword: String,
        encryptionPassword: String,
        resolutions: Map<String, Boolean>,
        onResult: (DeviceSyncResult) -> Unit,
    ) {
        onResult(DeviceSyncResult("Device sync is unavailable on this platform."))
    }

    /**
     * Whether pulling a page down refreshes prices, as on a phone; there the header needs no refresh button. Off on
     * desktop, where a mouse or trackpad scroll would only reveal the indicator, and the refresh button stays.
     */
    val pullToRefresh: Boolean get() = false

    val hasLock: Boolean

    /** Reads selected exchange ZIP, CSV and XLSX files on the host worker. Null results mean cancellation. */
    fun openExchangeExports(onResult: (List<io.valroot.core.exchange.imports.ImportTable>?, String?) -> Unit) {
        onResult(null, "Exchange export selection is unavailable on this platform")
    }

    /** Hosts run [produce] on the database dispatcher after a destination is chosen. */
    fun saveTextFile(
        name: String,
        produce: ((String) -> Unit) -> Unit,
        onResult: (String) -> Unit,
    ) {
        val text = buildString { produce { append(it) } }
        saveFile(name, text.encodeToByteArray(), onResult)
    }

    /** Saves a small generated file to a location the user chooses. */
    fun saveFile(
        name: String,
        bytes: ByteArray,
        onResult: (String) -> Unit,
    )

    /**
     * Asks for a text file, such as a CSV export, and reads it in the background. [onResult] runs on the main thread with
     * the file name and text, or with null text when the user cancelled, the file is over [maxChars] or is not UTF-8 text.
     */
    fun openTextFile(
        maxChars: Int,
        onResult: (name: String, text: String?) -> Unit,
    ) {
        onResult("", null)
    }

    /** Asks where to save, then streams an encrypted backup there in the background. */
    fun saveBackup(
        password: String,
        onResult: (String) -> Unit,
    )

    fun saveBackup(
        password: String,
        allowedOmissions: Set<String>,
        onResult: (String) -> Unit,
    ) {
        if (allowedOmissions.isEmpty()) saveBackup(password, onResult) else onResult("Could not save backup")
    }

    /** Streams the selected backup into a staging database and replaces local data only if it is valid. */
    fun restoreBackup(
        selection: BackupSelection,
        password: String,
        onResult: (String) -> Unit,
    )

    fun verifyAccountingOrder(onResult: (String) -> Unit)

    fun discoverWallet(
        walletId: TrackingTargetId,
        onResult: (String) -> Unit,
    )

    fun fetchHistoricalPrice(
        asset: AssetId,
        quote: AssetId,
        dayUtcMillis: Long,
        apiKey: String,
        onResult: (String) -> Unit,
    )

    fun fetchPriceHistory(
        asset: AssetId,
        quote: AssetId,
        days: Int,
        apiKey: String,
        onResult: (String) -> Unit,
    ) {
        onResult("Price history is unavailable on this host.")
    }

    fun refresh(onResult: (String) -> Unit)

    /** Refreshes only this connection's public sources. */
    fun refreshAccount(
        account: io.valroot.core.model.AccountId,
        onResult: (String) -> Unit,
    ) {
        onResult("Connection sync is unavailable on this host.")
    }

    fun recoverBitcoinHistory(onResult: (String) -> Unit)

    /**
     * Asks an exchange what an API key may do and whose account it reads, before the key is saved. Throws
     * [IllegalStateException] with a short message when the exchange cannot be reached or rejects the key. Blocking network
     * request; call it on an I/O dispatcher, not [dispatcher].
     */
    fun exchangeKeyInfo(
        kind: io.valroot.core.exchange.ExchangeKind,
        key: String,
        secret: String,
    ): io.valroot.core.exchange.ExchangeKeyInfo = throw IllegalStateException("Exchange accounts are not available here.")

    /**
     * Asks an exchange read by address (Hyperliquid) whether [address] names an account that can be tracked. Throws
     * [IllegalArgumentException] when it cannot, and [IllegalStateException] when the exchange cannot be reached. Blocking
     * network request; call it on an I/O dispatcher, not [dispatcher].
     */
    fun exchangeAddressInfo(
        kind: io.valroot.core.exchange.ExchangeKind,
        address: String,
    ): io.valroot.core.exchange.ExchangeKeyInfo = throw IllegalStateException("Exchange accounts are not available here.")

    /** Refreshes EVM addresses and exchange accounts, for example right after one is connected, without waiting for Bitcoin. */
    fun refreshWithoutBitcoin(onResult: (String) -> Unit) = refresh(onResult)

    val wifiOnlyRefreshSupported: Boolean get() = false

    /** How often this device checks prices for alerts, shown under a coin's alerts. */
    val alertCheckNote: String get() = io.valroot.ui.model.ALERT_CHECK_NOTE

    fun refreshPreferences(): RefreshPreferences = RefreshPreferences(backgroundRefreshEnabled())

    fun updateRefreshPreferences(preferences: RefreshPreferences) {
        setBackgroundRefresh(preferences.automaticRefresh)
    }

    fun setBackgroundRefresh(enabled: Boolean)

    fun refreshAutomaticPrices(onResult: (String) -> Unit) {
        onResult("Price refresh is unavailable on this host.")
    }

    fun backgroundRefreshEnabled(): Boolean

    fun lock()

    fun unlock(
        password: String,
        onResult: (UnlockResult) -> Unit,
    )

    fun setLockPassword(
        password: String,
        onResult: (String) -> Unit,
    )

    fun removeLockPassword(onResult: (String) -> Unit)

    /** Erases this device's portfolio and encrypted sync ancestry while host writers are excluded. */
    fun eraseLocalData(onResult: (String) -> Unit) {
        onResult("Erasing local data is unavailable on this host.")
    }

    /**
     * Recovery for a forgotten lock password or a lost lock key: erases this device's Valroot data, turns automatic refresh
     * off and removes the lock. Data can come back only from an encrypted backup.
     */
    fun eraseAndRemoveLock(onResult: (String) -> Unit) {
        onResult("Erasing locked data is not available here.")
    }

    /**
     * Refreshes CoinGecko market feeds older than [maxAgeMillis] in the background, then bumps [dataRevision]. Needs market
     * data consent.
     */
    fun refreshMarkets(
        maxAgeMillis: Long = 60_000L,
        onResult: (String) -> Unit,
    ) {
        onResult("Market data is unavailable on this host.")
    }

    /**
     * Runs a notification check in the background now (see [io.valroot.core.alerts.NotificationService.runCheck])
     * and shows what it finds as system notifications; [onResult] receives how many were shown, on the main thread.
     */
    fun checkNotifications(onResult: (Int) -> Unit = {}) {
        onResult(0)
    }

    /**
     * Alerts or notification settings changed. Hosts schedule background checks while
     * [io.valroot.core.alerts.NotificationService.active] is true, cancel them otherwise, and on Android
     * ask for notification permission. Main thread.
     */
    fun notificationSettingsChanged() {}

    /** Loads Kraken's order book for [coinId] in the display currency in the background; [onResult] runs on the main thread. */
    fun fetchOrderBook(
        coinId: String,
        onResult: (OrderBookResult) -> Unit,
    ) {
        onResult(OrderBookResult.Failed("Order books are not available here."))
    }

    /** Loads candles of [coinId] for [range] in the display currency in the background; [onResult] runs on the main thread. */
    fun fetchCandles(
        coinId: String,
        range: io.valroot.core.market.CandleRange,
        onResult: (CandleResult) -> Unit,
    ) {
        onResult(CandleResult.Unavailable("Candles are not available here."))
    }

    /** Loads one coin's market entry from CoinGecko in the background, for a coin found by search; [onResult] runs on the main thread. */
    fun fetchMarketCoin(
        coinId: String,
        onResult: (CoinLookup) -> Unit,
    ) {
        onResult(CoinLookup.Failed("Coin details are not available here."))
    }

    /** Null if screen capture cannot be toggled independently of Recent Apps protection. */
    val screenCaptureBlocked: Boolean? get() = null

    fun setScreenCaptureBlocked(blocked: Boolean) {}

    /** How long the app may be left before it locks. Main thread; hosts keep the saved value in memory. */
    val lockDelayMillis: Long get() = io.valroot.core.application.DEFAULT_LOCK_DELAY_MILLIS

    /** Saves the lock delay for this device; one of [io.valroot.core.application.LOCK_DELAYS]. Main thread. */
    fun setLockDelay(millis: Long) {}

    /**
     * Asks a custom Esplora endpoint for its block 0 and returns a message when it is unreachable or not Bitcoin mainnet,
     * or null when it is. Blocking; call off the main thread.
     */
    fun checkBitcoinEndpoint(endpoint: String): String? = null

    /** Shown in Settings when the user has not named this device. */
    val defaultDeviceName: String get() = "This device"

    /** Fingerprint unlock over the privacy lock; a device setting, never part of backups. Main thread. */
    fun biometricUnlock(): BiometricUnlock = BiometricUnlock.UNSUPPORTED

    /** Turning fingerprint unlock on asks for a fingerprint first. Main thread. */
    fun setBiometricUnlock(
        enabled: Boolean,
        onResult: (String) -> Unit,
    ) {
        onResult("Fingerprint unlock is not available here.")
    }

    fun unlockWithBiometrics(onResult: (UnlockResult) -> Unit) {
        onResult(UnlockResult(false, "Fingerprint unlock is not available here."))
    }
}

enum class BiometricUnlock {
    /** The host or hardware has no strong biometric unlock. */
    UNSUPPORTED,

    /** Supported, but the device has no enrolled fingerprint. */
    NOT_ENROLLED,
    OFF,
    ON,
}

/** Hosts report a market refresh with the same wording. */
fun marketRefreshMessage(result: io.valroot.core.application.MarketRefreshResult): String =
    when (result.failure) {
        null -> if (result.updatedFeeds == 0) "Market data is up to date." else "Market data updated."
        io.valroot.core.market.CoingeckoProviderFailure.RATE_LIMITED ->
            "CoinGecko is limiting requests. Try again in a minute, or add a free API key in Settings."
        io.valroot.core.market.CoingeckoProviderFailure.ACCESS_DENIED ->
            "CoinGecko rejected the API key. Check it in Settings › Provider access."
        io.valroot.core.market.CoingeckoProviderFailure.OFFLINE -> "Could not reach CoinGecko. Showing saved market data."
        else -> "CoinGecko returned data Valroot could not read. Showing saved market data."
    }

/** One coin's market entry for a coin page, or why it could not be read. */
sealed interface CoinLookup {
    data class Found(
        val listing: io.valroot.core.market.MarketListing,
        val observedAtMillis: Long,
    ) : CoinLookup

    data class Failed(
        val message: String,
    ) : CoinLookup
}

/** The outcome of one candle request. */
sealed interface CandleResult {
    data class Loaded(
        val series: io.valroot.core.market.CandleSeries,
    ) : CandleResult

    /** No source could give candles; the chart shows its line, with this reason. */
    data class Unavailable(
        val message: String,
    ) : CandleResult
}

/**
 * Loads [coinId]'s candles for [range] (CoinGecko first, then Kraken when allowed), with the wording hosts show.
 * Blocking; hosts call it on a worker with their own database connection.
 */
fun loadCandles(
    app: io.valroot.core.application.PortfolioApplication,
    coinId: String,
    range: io.valroot.core.market.CandleRange,
    coingecko: (url: String, apiKey: String?) -> String,
    kraken: (url: String) -> String,
): CandleResult =
    try {
        app.market.candles(coinId, range, coingecko, kraken)?.let { CandleResult.Loaded(it) }
            ?: CandleResult.Unavailable("No candles for this coin yet. Allow market data, or Kraken data on the Order book tab.")
    } catch (failure: io.valroot.core.market.CoingeckoProviderException) {
        CandleResult.Unavailable(
            if (failure.failure == io.valroot.core.market.CoingeckoProviderFailure.RATE_LIMITED) {
                "CoinGecko's request limit was reached. Try again in a minute."
            } else {
                "Could not load candles from CoinGecko."
            },
        )
    } catch (_: io.valroot.core.market.KrakenRateLimitedException) {
        CandleResult.Unavailable("Kraken's request limit was reached. Try again shortly.")
    } catch (_: Exception) {
        CandleResult.Unavailable("Could not load candles.")
    }

/** The outcome of one order book request. */
sealed interface OrderBookResult {
    data class Loaded(
        val book: io.valroot.core.market.OrderBookSnapshot,
    ) : OrderBookResult

    /** Kraken has no market for this coin in the display currency. */
    data class NoMarket(
        val message: String,
    ) : OrderBookResult

    data class Failed(
        val message: String,
    ) : OrderBookResult
}

/**
 * Resolves the Kraken market for [coinId] and loads its book, with the wording hosts show. Blocking; hosts call it on a
 * worker with their own database connection.
 */
fun loadOrderBook(
    app: io.valroot.core.application.PortfolioApplication,
    coinId: String,
    coingecko: (url: String, apiKey: String?) -> String,
    kraken: (url: String) -> String,
): OrderBookResult =
    try {
        val pair = app.market.krakenPair(coinId, coingecko)
        if (pair == null) {
            OrderBookResult.NoMarket("Kraken has no ${app.assets.currency().value} market for this coin.")
        } else {
            OrderBookResult.Loaded(app.market.orderBook(pair, kraken))
        }
    } catch (failure: io.valroot.core.market.CoingeckoProviderException) {
        OrderBookResult.Failed(
            if (failure.failure == io.valroot.core.market.CoingeckoProviderFailure.RATE_LIMITED) {
                "CoinGecko's request limit was reached. Try again in a minute."
            } else {
                "Could not find this coin's Kraken market."
            },
        )
    } catch (_: io.valroot.core.market.KrakenRateLimitedException) {
        OrderBookResult.Failed("Kraken's request limit was reached. Try again shortly.")
    } catch (_: Exception) {
        OrderBookResult.Failed("Could not load Kraken's order book.")
    }

data class DeviceSyncResult(
    val message: String,
    val conflicts: List<io.valroot.core.backup.DeviceSyncConflict> = emptyList(),
)
