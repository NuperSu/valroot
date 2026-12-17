package io.valroot.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.valroot.core.application.ActivityFilter
import io.valroot.core.application.AssetListPreference
import io.valroot.core.application.AssetValuation
import io.valroot.core.application.HistoryPoint
import io.valroot.core.application.MarketOverview
import io.valroot.core.application.MarketPricePoint
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.market.CandleRange
import io.valroot.core.market.EvmPlatform
import io.valroot.core.model.AssetId
import io.valroot.core.model.PortfolioId
import io.valroot.core.reconcile.EffectiveActivity
import io.valroot.ui.model.ChartStyle
import io.valroot.ui.model.LocalCoinLogos
import io.valroot.ui.model.ModelAlertEditorState
import io.valroot.ui.model.ModelCoinIdentity
import io.valroot.ui.model.ModelCoinTab
import io.valroot.ui.model.ModelPage
import io.valroot.ui.model.ModelShell
import io.valroot.ui.model.ModelShellState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun Page.shellPage(): ModelPage =
    when (this) {
        Page.HOME -> ModelPage.MAIN
        Page.REPORTS -> ModelPage.INSIGHTS
        else -> ModelPage.PORTFOLIO
    }

internal fun ModelPage.primaryPage(): Page =
    when (this) {
        ModelPage.MAIN -> Page.HOME
        ModelPage.PORTFOLIO -> Page.OVERVIEW
        ModelPage.INSIGHTS -> Page.REPORTS
    }

@Composable
internal fun AppearanceTheme.shellDark(): Boolean =
    this == AppearanceTheme.DARK || (this == AppearanceTheme.SYSTEM && isSystemInDarkTheme())

private suspend fun <T> PlatformActions.loadInto(
    target: MutableState<T>,
    loading: MutableState<Boolean>,
    error: MutableState<Boolean>,
    fetch: () -> T,
) {
    loading.value = true
    error.value = false
    try {
        target.value = withContext(dispatcher) { fetch() }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        error.value = true
    } finally {
        loading.value = false
    }
}

@Composable
internal fun ModelWorkspace(
    app: PortfolioApplication,
    host: PlatformActions,
    dataRevision: Long,
    page: Page,
    snapshot: PortfolioSnapshot?,
    selectedPortfolio: PortfolioId?,
    selectedAsset: AssetValuation?,
    chart: List<HistoryPoint>,
    chartLoading: Boolean,
    chartError: Boolean,
    period: Int,
    appearance: AppearanceTheme,
    preferences: RefreshPreferences,
    wifiOnlyRefreshSupported: Boolean,
    assetPreference: AssetListPreference,
    showPortfolioChart: Boolean = true,
    refreshing: Boolean,
    refreshQueued: Boolean,
    syncStatus: SyncStatus,
    favorites: Set<AssetId>,
    onFavorite: (AssetId) -> Unit,
    onPage: (Page) -> Unit,
    onBackAux: () -> Unit,
    onPortfolio: (PortfolioId?) -> Unit,
    onAsset: (AssetValuation?) -> Unit,
    onPeriod: (Int) -> Unit,
    onCurrency: (AssetId) -> Unit,
    onAssetPreference: (AssetListPreference) -> Unit,
    onRefresh: () -> Unit,
    onAdd: () -> Unit,
    onAdvanced: (Page) -> Unit,
    onRefreshDetails: () -> Unit,
    onOpenPrices: () -> Unit = {},
    onSyncDetails: () -> Unit,
    /** Opens what the sync banner reports on: the connections, each with what it needs. */
    onSyncAttention: () -> Unit = onSyncDetails,
    /** The main page Settings or Accounts was opened from, whose tab stays selected there. */
    returnPage: Page? = null,
    settingsTitle: String? = null,
    onAutomatic: (Boolean) -> Unit,
    onWifi: (Boolean) -> Unit,
    onManual: (AssetValuation?) -> Unit,
    onConnectBitcoin: () -> Unit = onAdd,
    onAccountChanged: () -> Unit = {},
    /** Reports a change to hidden or shown tokens; the message is shown to the user. */
    onAssetChanged: (String) -> Unit = {},
    onAccountTool: (AccountTool) -> Unit = {},
    onNewPortfolio: () -> Unit = {},
    onTransaction: (EffectiveActivity) -> Unit = {},
    statusContent: @Composable () -> Unit = {},
    onMarketRefresh: (maxAgeMillis: Long) -> Unit = {},
    onToggleAmounts: () -> Unit = {},
    chartStyle: ChartStyle = ChartStyle.LINE,
    onChartStyle: (ChartStyle) -> Unit = {},
    settingsContent: (@Composable ColumnScope.(onAdvanced: (Page) -> Unit) -> Unit)? = null,
) {
    val transactionScope = rememberCoroutineScope()
    val amountsHidden = LocalAmountsHidden.current
    // Asset IDs that make up the selected coin, and chain names for its per-chain breakdown.
    val coinAssetsState = remember(app, selectedAsset?.asset) { mutableStateOf<Set<AssetId>>(emptySet()) }
    var coinAssets by coinAssetsState
    val chainChoicesState = remember(app, selectedAsset?.asset) { mutableStateOf<List<EvmPlatform>>(emptyList()) }
    val hiddenReviewState = rememberSaveable { mutableStateOf(false) }
    var hiddenReview by hiddenReviewState
    LaunchedEffect(app, dataRevision, selectedAsset?.asset) {
        val coin = selectedAsset?.asset
        if (coin == null) {
            coinAssets = emptySet()
            return@LaunchedEffect
        }
        // Until linked identities load, the coin shows only its selected asset.
        val (ids, choices) =
            host.loadOrNull {
                val coinId = app.market.coinId(coin)
                (coinId?.let { app.assets.forCoin(it) }?.toSet() ?: emptySet()) to app.evm.chainChoices()
            } ?: return@LaunchedEffect
        coinAssets = ids
        chainChoicesState.value = choices
    }
    val marketOverviewState = remember(app) { mutableStateOf<MarketOverview?>(null) }
    var marketOverview by marketOverviewState
    var coinSearch by rememberSaveable { mutableStateOf(false) }
    // Null means collapsed. Retain the query when a coin detail replaces Main.
    val favoritesFilterState = rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(app, dataRevision, snapshot?.currency) {
        marketOverview = host.loadOrNull { app.market.overview() } ?: marketOverview
    }
    // With Auto-sync on, opening Main refreshes market lists older than the scheduled age, once per launch.
    var marketOpenChecked by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(page, marketOverview, preferences.automaticRefresh) {
        val overview = marketOverview
        if (page == Page.HOME && overview != null && !marketOpenChecked && overview.consent && preferences.automaticRefresh) {
            marketOpenChecked = true
            val observed = overview.markets?.observedAtMillis
            val now =
                kotlin.time.Clock.System
                    .now()
                    .toEpochMilliseconds()
            if (observed == null || now - observed >= MARKET_SCHEDULED_AGE_MILLIS) onMarketRefresh(MARKET_SCHEDULED_AGE_MILLIS)
        }
    }
    // Coin pages load alerts and consent on the host dispatcher. A load for another asset is ignored, so the page never
    // shows the previous coin's alerts.
    val selectedCoin = selectedAsset?.asset
    val coinMarketState = remember { mutableStateOf<CoinMarketLoad?>(null) }
    var coinReload by remember { mutableStateOf(0) }
    val alertEditorState = remember(selectedCoin) { mutableStateOf<ModelAlertEditorState?>(null) }
    var alertEditor by alertEditorState
    val alertNoticeState = remember(selectedCoin) { mutableStateOf<String?>(null) }
    var alertNotice by alertNoticeState
    val orderNoticeState = remember(selectedCoin) { mutableStateOf<String?>(null) }
    LaunchedEffect(app, selectedCoin, dataRevision, coinReload) {
        if (selectedCoin != null) {
            // Keeps the previous load; the Alerts tab stays empty until a later load succeeds.
            catchingFailures { coinMarketState.value = loadCoinMarket(app, host, selectedCoin) }
        }
    }

    /** Runs one change on the host dispatcher, then reloads the coin page. A failure is passed on, never dropped. */
    fun changeCoin(
        onDone: () -> Unit,
        onFailure: (Exception) -> Unit,
        change: () -> Unit,
    ) {
        transactionScope.launch {
            try {
                withContext(host.dispatcher) { change() }
                coinReload++
                onDone()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                onFailure(failure)
            }
        }
    }

    fun updateEditor(update: (ModelAlertEditorState) -> ModelAlertEditorState) {
        alertEditor = alertEditor?.let(update)
    }

    fun alertChanged(closeEditor: Boolean) {
        if (closeEditor) alertEditor = null
        alertNotice = null
        host.notificationSettingsChanged()
    }

    fun saveAlert(
        coinId: String,
        editor: ModelAlertEditorState,
    ) {
        val threshold =
            try {
                parseAlertThreshold(editor.threshold)
            } catch (invalid: IllegalArgumentException) {
                alertEditor = editor.copy(error = invalid.message)
                return
            }
        alertEditor = editor.copy(saving = true, error = null)
        changeCoin(
            onDone = { alertChanged(closeEditor = true) },
            onFailure = { failure ->
                alertEditor =
                    editor.copy(error = (failure as? IllegalArgumentException)?.message ?: "Could not save this alert. Try again.")
            },
        ) { app.notifications.saveAlert(coinId, editor.condition, threshold, editor.alertId) }
    }

    fun setAlertEnabled(
        id: String,
        enabled: Boolean,
    ) {
        changeCoin(
            onDone = { alertChanged(closeEditor = false) },
            onFailure = { alertNotice = "Could not change this alert. Try again." },
        ) { app.notifications.setAlertEnabled(id, enabled) }
    }

    fun deleteAlert(
        editor: ModelAlertEditorState,
        id: String,
    ) {
        alertEditor = editor.copy(saving = true, error = null)
        changeCoin(
            onDone = { alertChanged(closeEditor = true) },
            onFailure = { alertEditor = editor.copy(error = "Could not delete this alert. Try again.") },
        ) { app.notifications.deleteAlert(id) }
    }
    val transactionSearchState = rememberSaveable { mutableStateOf("") }
    var transactionSearch by transactionSearchState
    val transactionTypeState = rememberSaveable { mutableStateOf("All") }
    var transactionType by transactionTypeState
    val transactionStatusState = rememberSaveable { mutableStateOf("All") }
    var transactionStatus by transactionStatusState
    val transactionOffsetState = rememberSaveable { mutableStateOf(0) }
    var transactionOffset by transactionOffsetState
    var savedTransactionScope by rememberSaveable { mutableStateOf<List<String>?>(null) }
    val activeTransactionScope = selectedAsset?.let { listOf(it.asset.value, selectedPortfolio?.value.orEmpty()) }
    LaunchedEffect(activeTransactionScope) {
        if (activeTransactionScope != null) {
            if (savedTransactionScope != null && savedTransactionScope != activeTransactionScope) {
                transactionSearch = ""
                transactionType = "All"
                transactionStatus = "All"
                transactionOffset = 0
            }
            savedTransactionScope = activeTransactionScope
        }
    }
    val timelineFilter =
        ActivityFilter(
            search = transactionSearch,
            portfolio = selectedPortfolio,
            asset = selectedAsset?.asset,
            // A coin's page lists the transactions of all its assets, such as Bitcoin on-chain and on exchanges.
            sameCoin = if (selectedAsset == null) emptySet() else coinAssets - selectedAsset.asset,
            offset = transactionOffset,
            limit = 20,
            status = transactionStatus.takeUnless { it == "All" }?.let(ActivityStatus::valueOf),
        )
    val timelineState =
        remember(
            app,
            timelineFilter,
            snapshot?.currency,
            transactionSearch,
            transactionType,
            transactionStatus,
            transactionOffset,
        ) {
            mutableStateOf<TransactionTimeline?>(null)
        }
    val timelineErrorState = remember { mutableStateOf(false) }
    val timelineRetryState = remember { mutableStateOf(0) }
    val timelineLoadingState = remember { mutableStateOf(false) }
    val transactionExplanationState = rememberSaveable { mutableStateOf(false) }
    var transactionExplanation by transactionExplanationState
    val exportMessageState = remember { mutableStateOf<String?>(null) }
    LaunchedEffect(app, timelineFilter, transactionType, dataRevision, snapshot, timelineRetryState.value) {
        val data = snapshot
        if (selectedAsset != null && data != null) {
            host.loadInto(timelineState, timelineLoadingState, timelineErrorState) {
                transactionTimeline(app, data, timelineFilter, transactionType)
            }
        }
    }
    if (transactionExplanation) {
        AlertDialog(onDismissRequest = { transactionExplanation = false }, title = { Text("Transaction values") }, text = {
            Text(
                "Average buy and sell prices are what each coin cost or brought, without fees. A trade paid in another asset, such as USDT, counts at that asset's price at the time of the trade. Pending and reversed transactions are left out; when some trades have no price, the average says how many it covers. Worth Now values the amount at today's price, Worth Then at the price recorded with the trade or the saved market price of that time. Neither is an investment return. A missing party, cost or price shows as —.",
            )
        }, confirmButton = { TextButton(onClick = { transactionExplanation = false }) { Text("Close") } })
    }
    val priceDetailsState = rememberSaveable { mutableStateOf(false) }
    var priceDetails by priceDetailsState
    val priceLoadingState = remember { mutableStateOf(false) }
    val priceErrorState = remember { mutableStateOf(false) }
    val priceRetryState = remember { mutableStateOf(0) }
    val explainState = rememberSaveable { mutableStateOf(false) }
    var explain by explainState
    val currencyMenuState = remember { mutableStateOf(false) }
    val sortMenuState = remember { mutableStateOf(false) }
    val filterMenuState = remember { mutableStateOf(false) }
    var movementSummary by remember(app, selectedPortfolio, period) { mutableStateOf("Loading deposits and payments…") }
    LaunchedEffect(explain, app, selectedPortfolio, period, dataRevision, chart) {
        val start = chart.firstOrNull()?.atMillis
        val end = chart.lastOrNull()?.atMillis
        if (explain && (start == null || end == null)) {
            movementSummary = "There is no saved history for this range yet."
        }
        if (explain && start != null && end != null) {
            movementSummary =
                host.loadOrNull {
                    val after = app.analytics.report(end, selectedPortfolio)
                    val known =
                        (snapshot?.valuations.orEmpty() + after.allocation)
                            .mapNotNull { valuation -> valuation.metadata?.let { valuation.asset to it } }
                            .toMap()
                    portfolioMovementSummary(app.analytics.report(start, selectedPortfolio), after, known::get)
                } ?: "Deposits and payments could not be loaded."
        }
    }
    if (explain && snapshot != null) {
        val unpriced = pricingSummary(snapshot.valuations).missing
        val hasPriceGaps = chart.any { historyUnpriced(it) > 0 } || unpriced > 0
        AlertDialog(
            onDismissRequest = { explain = false },
            title = { Text("Explain value change") },
            text = {
                Column(
                    Modifier.heightIn(max = 400.dp).verticalScroll(rememberScrollState()).testTag("portfolio-value-explanation"),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    portfolioCoverageDates(chart).forEach { Text(it) }
                    listOfNotNull(
                        portfolioHistoryCoverage(chart).note,
                        portfolioValueChange(chart, snapshot.currency, HISTORY_RANGE_LABELS[period] ?: "Selected period", amountsHidden),
                        reportedChangeNote(chart, snapshot.currency, amountsHidden),
                        historicalPerpPnlNote(chart),
                        portfolioPriceSummary(chart),
                        "Value change includes money moved in or out and changes in prices.",
                        movementSummary.hiddenIf(amountsHidden),
                    ).forEach { Text(it) }
                    if (hasPriceGaps) {
                        Text(
                            "A saved quote for the holding near each missing date fills the gap. Check the price sources or download available history.",
                        )
                    }
                }
            },
            confirmButton = { TextButton(onClick = { explain = false }) { Text("Close") } },
            dismissButton =
                if (hasPriceGaps) {
                    {
                        TextButton(onClick = {
                            explain = false
                            onOpenPrices()
                        }) { Text("Price sources") }
                    }
                } else {
                    null
                },
        )
    }
    val tabState = rememberSaveable { mutableStateOf(ModelCoinTab.GENERAL.name) }
    val expandedState = rememberSaveable { mutableStateOf(true) }
    var chosenCoinRange by rememberSaveable(selectedAsset?.asset?.value) { mutableStateOf<String?>(null) }
    val coinListing =
        selectedAsset?.let { asset ->
            marketOverview?.let { overview ->
                overview.markets?.items?.firstOrNull { overview.assetKeys[it.coinId] == asset.asset }
            }
        }
    val marketOnlyWithWeek =
        selectedAsset != null &&
            coinListing != null &&
            coinListing.sparkline.size >= 2 &&
            marketOverview?.currency == snapshot?.currency &&
            coinHoldings(snapshot?.valuations.orEmpty(), selectedAsset.asset, coinAssets).isEmpty()
    val coinRange = chosenCoinRange ?: if (marketOnlyWithWeek) "1W" else "1D"
    val accountingController =
        rememberWorkspaceAccounting(
            app,
            host,
            selectedPortfolio,
            snapshot,
            selectedAsset?.asset,
            coinAssets,
            dataRevision,
            page,
        )
    val worthAssetState = rememberSaveable { mutableStateOf<String?>(null) }
    val rangeStart = chart.firstOrNull()?.atMillis
    val rangeEnd = chart.lastOrNull()?.atMillis
    val insightsDataState =
        rememberWorkspaceInsights(
            app,
            host,
            selectedPortfolio,
            snapshot?.currency,
            page,
            period,
            rangeStart,
            rangeEnd,
            chartLoading,
            chartError,
            dataRevision,
        )
    val pricesState =
        remember(app, selectedAsset?.asset, snapshot?.currency, coinRange) {
            mutableStateOf<List<MarketPricePoint>>(emptyList())
        }
    val prices by pricesState
    LaunchedEffect(app, selectedAsset?.asset, snapshot?.currency, coinRange, dataRevision, priceRetryState.value) {
        val asset = selectedAsset?.asset
        val quote = snapshot?.currency
        // Market-only coins have no saved prices; their page uses the CoinGecko listing instead.
        if (asset != null && quote != null && !asset.value.startsWith("coingecko:")) {
            val end = app.analytics.evaluationTimeMillis()
            val start = (CandleRange.of(coinRange) ?: CandleRange.DAY).startMillis(end)
            val span = end - start
            host.loadInto(pricesState, priceLoadingState, priceErrorState) {
                app.analytics.priceSeries(asset, quote, (0..60).map { start + span * it / 60 })
            }
        }
    }
    if (priceDetails) {
        AlertDialog(onDismissRequest = { priceDetails = false }, title = { Text("Saved unit-price observations") }, text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                prices.mapNotNull { it.price }.distinctBy { it.id }.sortedByDescending { it.validAtMillis }.forEach { observation ->
                    Text("${quotePrice(observation.price.value, observation.price.quoteAssetId)} per unit")
                    val source = if (observation.manual) "Saved override" else observation.providerId?.value?.let(::providerName)
                    Text("${source ?: "Source unavailable"} · ${dateTime(observation.validAtMillis)}")
                    Text("Observed ${dateTime(observation.observedAtMillis)}")
                }
                if (prices.none { it.price != null }) Text("No eligible saved observations in this range.")
            }
        }, confirmButton = { TextButton(onClick = { priceDetails = false }) { Text("Close") } })
    }
    // Settings and Accounts keep the tab of the page they were opened from.
    val auxiliary = page == Page.SETTINGS || page == Page.ACCOUNTS
    val modelPage = (if (auxiliary) returnPage ?: page else page).shellPage()
    val dark = appearance.shellDark()
    val title =
        selectedAsset?.let { it.metadata?.symbol ?: it.asset.value }
            ?: settingsTitle.takeIf { page == Page.SETTINGS } ?: page.label
    val logoLoader = remember(host) { CoinLogoLoader(logoStore(host.logoCacheDirectory)) }
    // Logos load only from feeds fetched with market data consent; each coin's page and rows share one image, and linked
    // EVM assets use their coin's logo.
    val logoUrls =
        remember(marketOverview) {
            val overview = marketOverview
            if (overview == null || !overview.consent) return@remember emptyMap()
            buildMap<String, String> {
                fun addLogo(
                    coinId: String,
                    image: String?,
                ) {
                    if (image != null) overview.assetKeys[coinId]?.let { put(it.value, image) }
                }
                overview.trending?.items?.forEach { addLogo(it.coinId, it.image) }
                overview.markets?.items?.forEach { addLogo(it.coinId, it.image) }
                overview.assetLogos.forEach { (asset, url) -> put(asset.value, url) }
            }
        }
    if (hiddenReview) {
        snapshot?.let { data ->
            HiddenAssetsDialog(app, host, data, onAssetChanged) { hiddenReview = false }
        }
    }
    CompositionLocalProvider(LocalCoinLogos provides logoLoader.source(logoUrls)) {
        ModelShell(
            ModelShellState(
                modelPage,
                title,
                showBack = selectedAsset != null || auxiliary,
                refreshing = refreshing,
                refreshQueued = refreshQueued,
                menuItems = listOf("Settings"),
                dark = dark,
                showRefresh = !host.pullToRefresh,
                pullToRefresh = host.pullToRefresh && !auxiliary,
                settingsOpen = page == Page.SETTINGS,
            ),
            onPage = {
                onAsset(null)
                onPage(it.primaryPage())
            },
            onBack = { if (selectedAsset != null) onAsset(null) else onBackAux() },
            onMenu = {
                when (it) {
                    "Settings" -> onPage(Page.SETTINGS)
                    else -> onRefreshDetails()
                }
            },
            onRefresh = onRefresh,
            onAdd = if (page == Page.OVERVIEW && selectedAsset == null) onAdd else null,
            statusContent = statusContent,
            onSearch = if (page == Page.HOME && selectedAsset == null) ({ coinSearch = true }) else null,
        ) { wide, short ->
            val data = snapshot
            if (coinSearch && data != null) {
                CoinSearchDialog(app, host, marketOverview, data, favorites, onFavorite, onOpen = {
                    coinSearch = false
                    onAsset(it)
                }) { coinSearch = false }
            }
            if (data?.sampleData == true) {
                Text(
                    "EXAMPLE DATA · stored only on this device",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall,
                )
            }
            // One place: the Portfolio list, whose holdings the sync fills.
            if (page == Page.OVERVIEW && selectedAsset == null && shouldShowSyncBanner(syncStatus, data?.sourceStatus)) {
                SyncBanner(syncStatus, data?.sourceStatus, "Connections →", onSyncAttention)
            }
            if (data == null) {
                Text("Opening your portfolio")
            } else if (selectedAsset != null) {
                ModelCoinBranch(
                    app = app,
                    host = host,
                    data = data,
                    selectedAsset = selectedAsset,
                    selectedPortfolio = selectedPortfolio,
                    chart = chart,
                    chartStyle = chartStyle,
                    timelineFilter = timelineFilter,
                    amountsHidden = amountsHidden,
                    transactionScope = transactionScope,
                    onChartStyle = onChartStyle,
                    onAdvanced = onAdvanced,
                    onManual = onManual,
                    onAddSource = onAdd,
                    onAsset = onAsset,
                    onTransaction = onTransaction,
                    changeCoin = ::changeCoin,
                    onPriceSourceChanged = { onAssetChanged("Provider prices selected") },
                    updateEditor = ::updateEditor,
                    saveAlert = ::saveAlert,
                    setAlertEnabled = ::setAlertEnabled,
                    deleteAlert = ::deleteAlert,
                    coinAssetsState = coinAssetsState,
                    chainChoicesState = chainChoicesState,
                    marketOverviewState = marketOverviewState,
                    coinMarketState = coinMarketState,
                    alertEditorState = alertEditorState,
                    alertNoticeState = alertNoticeState,
                    orderNoticeState = orderNoticeState,
                    transactionSearchState = transactionSearchState,
                    transactionTypeState = transactionTypeState,
                    transactionStatusState = transactionStatusState,
                    transactionOffsetState = transactionOffsetState,
                    timelineState = timelineState,
                    timelineErrorState = timelineErrorState,
                    timelineRetryState = timelineRetryState,
                    timelineLoadingState = timelineLoadingState,
                    transactionExplanationState = transactionExplanationState,
                    exportMessageState = exportMessageState,
                    priceDetailsState = priceDetailsState,
                    priceLoadingState = priceLoadingState,
                    priceErrorState = priceErrorState,
                    priceRetryState = priceRetryState,
                    accountingLoadingState = accountingController.loading,
                    accountingErrorState = accountingController.error,
                    tabState = tabState,
                    expandedState = expandedState,
                    coinRange = coinRange,
                    onCoinRange = { chosenCoinRange = it },
                    listing = coinListing,
                    accountingState = accountingController.report,
                    pricesState = pricesState,
                )
            } else {
                ModelPortfolioPages(
                    app = app,
                    host = host,
                    dataRevision = dataRevision,
                    data = data,
                    page = page,
                    selectedPortfolio = selectedPortfolio,
                    chart = chart,
                    chartLoading = chartLoading,
                    chartError = chartError,
                    period = period,
                    preferences = preferences,
                    wifiOnlyRefreshSupported = wifiOnlyRefreshSupported,
                    assetPreference = assetPreference,
                    showPortfolioChart = showPortfolioChart,
                    syncStatus = syncStatus,
                    favorites = favorites,
                    amountsHidden = amountsHidden,
                    wide = wide,
                    short = short,
                    settingsContent = settingsContent,
                    onFavorite = onFavorite,
                    onPeriod = onPeriod,
                    onCurrency = onCurrency,
                    onAsset = onAsset,
                    onAssetPreference = onAssetPreference,
                    onPortfolio = onPortfolio,
                    onAdvanced = onAdvanced,
                    onSyncDetails = onSyncDetails,
                    onToggleAmounts = onToggleAmounts,
                    onAutomatic = onAutomatic,
                    onWifi = onWifi,
                    onMarketRefresh = onMarketRefresh,
                    onAccountChanged = onAccountChanged,
                    onAccountTool = onAccountTool,
                    onAdd = onAdd,
                    onNewPortfolio = onNewPortfolio,
                    onConnectBitcoin = onConnectBitcoin,
                    hiddenReviewState = hiddenReviewState,
                    marketOverviewState = marketOverviewState,
                    favoritesFilterState = favoritesFilterState,
                    accountingState = accountingController.report,
                    accountingError = accountingController.error.value,
                    currencyMenuState = currencyMenuState,
                    sortMenuState = sortMenuState,
                    filterMenuState = filterMenuState,
                    explainState = explainState,
                    worthAssetState = worthAssetState,
                    insightsDataState = insightsDataState,
                )
            }
        }
    }
}

/** Bitcoin keeps its orange mark; other coins get a stable colour derived from their ID. */
internal fun identity(
    id: String,
    symbol: String?,
    name: String?,
) = ModelCoinIdentity(
    symbol ?: id,
    name ?: symbol ?: id,
    if (symbol == "BTC") Color(0xFFF7931A) else Color.hsv((id.hashCode().mod(360)).toFloat(), .55f, .8f),
    (
        symbol
            ?: id
    ).take(1),
    id,
)

/**
 * Distinct colours for chart slices in order: Bitcoin keeps its orange and the others take the next palette colour, so
 * neighbouring slices never share one the way colours derived from IDs can.
 */
internal fun sliceColors(symbols: List<String>): List<Color> {
    var next = 0
    return symbols.map { symbol -> if (symbol == "BTC") Color(0xFFF7931A) else SLICE_PALETTE[next++ % SLICE_PALETTE.size] }
}

private val SLICE_PALETTE =
    listOf(0xFF2BB39A, 0xFF5B8DEF, 0xFF9B6BDF, 0xFFE4697A, 0xFF4BC6D6, 0xFF9CCC65, 0xFFD67BC2, 0xFFD4B13F).map { Color(it) }
