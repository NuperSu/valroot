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
import io.valroot.core.application.AccountingView
import io.valroot.core.application.ActivityFilter
import io.valroot.core.application.AssetListPreference
import io.valroot.core.application.AssetValuation
import io.valroot.core.application.HistoryPoint
import io.valroot.core.application.MarketOverview
import io.valroot.core.application.MarketPricePoint
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.ledger.ActivityStatus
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
    assetPreference: io.valroot.core.application.AssetListPreference,
    showPortfolioChart: Boolean = true,
    refreshing: Boolean,
    refreshQueued: Boolean,
    syncStatus: SyncStatus,
    favorites: Set<io.valroot.core.model.AssetId>,
    onFavorite: (io.valroot.core.model.AssetId) -> Unit,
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
    var chainChoices by chainChoicesState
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
        chainChoices = choices
    }
    val marketOverviewState = remember(app) { mutableStateOf<MarketOverview?>(null) }
    var marketOverview by marketOverviewState
    var coinSearch by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(app, dataRevision, snapshot?.currency) {
        marketOverview =
            try {
                withContext(host.dispatcher) { app.market.overview() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                marketOverview
            }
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
    var coinMarket by coinMarketState
    var coinReload by remember { mutableStateOf(0) }
    val alertEditorState = remember(selectedCoin) { mutableStateOf<ModelAlertEditorState?>(null) }
    var alertEditor by alertEditorState
    val alertNoticeState = remember(selectedCoin) { mutableStateOf<String?>(null) }
    var alertNotice by alertNoticeState
    val orderNoticeState = remember(selectedCoin) { mutableStateOf<String?>(null) }
    LaunchedEffect(app, selectedCoin, dataRevision, coinReload) {
        if (selectedCoin != null) {
            try {
                coinMarket = loadCoinMarket(app, host, selectedCoin)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Keeps the previous load; the Alerts tab stays empty until a later load succeeds.
            }
        }
    }

    /** Runs one change on the host dispatcher, then reloads the coin page. A failure is passed on, never dropped. */
    fun changeCoin(
        onDone: () -> Unit = {},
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
            onDone = {
                alertEditor = null
                alertNotice = null
                host.notificationSettingsChanged()
            },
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
            onDone = {
                alertNotice = null
                host.notificationSettingsChanged()
            },
            onFailure = { alertNotice = "Could not change this alert. Try again." },
        ) { app.notifications.setAlertEnabled(id, enabled) }
    }

    fun deleteAlert(
        editor: ModelAlertEditorState,
        id: String,
    ) {
        alertEditor = editor.copy(saving = true, error = null)
        changeCoin(
            onDone = {
                alertEditor = null
                alertNotice = null
                host.notificationSettingsChanged()
            },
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
            status =
                transactionStatus
                    .takeIf {
                        it !=
                            "All"
                    }?.let(ActivityStatus::valueOf),
        )
    val timelineState =
        remember(
            app,
            selectedAsset?.asset,
            selectedPortfolio,
            snapshot?.currency,
            transactionSearch,
            transactionType,
            transactionStatus,
            transactionOffset,
        ) {
            mutableStateOf<TransactionTimeline?>(null)
        }
    var timeline by timelineState
    val timelineErrorState = remember { mutableStateOf(false) }
    var timelineError by timelineErrorState
    val timelineRetryState = remember { mutableStateOf(0) }
    var timelineRetry by timelineRetryState
    val timelineLoadingState = remember { mutableStateOf(false) }
    var timelineLoading by timelineLoadingState
    val transactionExplanationState = rememberSaveable { mutableStateOf(false) }
    var transactionExplanation by transactionExplanationState
    val exportMessageState = remember { mutableStateOf<String?>(null) }
    LaunchedEffect(app, timelineFilter, transactionType, dataRevision, snapshot, timelineRetry) {
        val data = snapshot
        if (selectedAsset != null && data != null) {
            timelineLoading = true
            timelineError = false
            try {
                timeline = withContext(host.dispatcher) { transactionTimeline(app, data, timelineFilter, transactionType) }
            } catch (
                cancelled: CancellationException,
            ) {
                throw cancelled
            } catch (_: Exception) {
                timelineError = true
            } finally {
                timelineLoading = false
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
    var priceLoading by priceLoadingState
    val priceErrorState = remember { mutableStateOf(false) }
    var priceError by priceErrorState
    val priceRetryState = remember { mutableStateOf(0) }
    var priceRetry by priceRetryState
    val accountingLoadingState = remember { mutableStateOf(false) }
    var accountingLoading by accountingLoadingState
    val accountingErrorState = remember { mutableStateOf(false) }
    var accountingError by accountingErrorState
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
            try {
                movementSummary =
                    withContext(host.dispatcher) {
                        val after = app.analytics.report(end, selectedPortfolio)
                        val known =
                            (snapshot?.valuations.orEmpty() + after.allocation)
                                .mapNotNull { valuation -> valuation.metadata?.let { valuation.asset to it } }
                                .toMap()
                        portfolioMovementSummary(app.analytics.report(start, selectedPortfolio), after, known::get)
                    }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                movementSummary = "Deposits and payments could not be loaded."
            }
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
    var tab by tabState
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
    val accountingState = remember(app, selectedPortfolio, snapshot?.currency) { mutableStateOf<AccountingView?>(null) }
    var accounting by accountingState
    // The revision and time the report on screen was calculated at; moving between pages that show it reuses it.
    val accountingLoadedState = remember(app, selectedPortfolio, snapshot?.currency) { mutableStateOf<Pair<Long, Long>?>(null) }
    var accountingLoaded by accountingLoadedState
    // The same report feeds Portfolio performance, Insights gains and an owned coin's cost and gains.
    LaunchedEffect(app, selectedPortfolio, snapshot?.currency, selectedAsset?.asset, dataRevision, page) {
        val ownedCoin = selectedAsset != null && snapshot?.valuations?.any { it.asset == selectedAsset.asset } == true
        val started = app.analytics.evaluationTimeMillis()
        val reusable =
            accounting != null &&
                accountingLoaded?.let { (revision, at) -> revision == dataRevision && started - at in 0 until ACCOUNTING_REUSE_MILLIS } ==
                true
        if (!reusable && (ownedCoin || ((page == Page.OVERVIEW || page == Page.REPORTS) && selectedAsset == null && snapshot != null))) {
            accountingLoading = true
            accountingError = false
            try {
                accounting = withContext(host.dispatcher) { app.accounting.report(selectedPortfolio) }
                accountingLoaded = dataRevision to started
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                accountingError = true
            } finally {
                accountingLoading = false
            }
        }
    }
    val worthAssetState = rememberSaveable { mutableStateOf<String?>(null) }
    val rangeStart = chart.firstOrNull()?.atMillis
    val rangeEnd = chart.lastOrNull()?.atMillis
    val insightsDataState =
        remember(app, selectedPortfolio, snapshot?.currency, period, rangeStart, rangeEnd, chartLoading, chartError) {
            mutableStateOf<InsightsData?>(null)
        }
    var insightsData by insightsDataState
    // Insights calculations follow the history range on screen, so every section covers the same period.
    LaunchedEffect(app, page, selectedPortfolio, snapshot?.currency, period, rangeStart, rangeEnd, chartLoading, chartError, dataRevision) {
        if (!chartLoading && !chartError && page == Page.REPORTS && rangeStart != null && rangeEnd != null && rangeEnd > rangeStart) {
            insightsData =
                withContext(host.dispatcher) {
                    // A failed part stays null in loaded data, which the screen shows as unavailable rather than loading.
                    fun <T> part(calculate: () -> T): T? =
                        try {
                            calculate()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                    InsightsData(
                        part { app.analytics.moneyWeightedReturn(selectedPortfolio, rangeStart, rangeEnd) },
                        part { app.analytics.insights(selectedPortfolio, rangeStart, rangeEnd) },
                        part { app.analytics.report(rangeEnd, selectedPortfolio) },
                    )
                }
        }
    }
    val pricesState =
        remember(app, selectedAsset?.asset, snapshot?.currency, coinRange) {
            mutableStateOf<List<MarketPricePoint>>(emptyList())
        }
    var prices by pricesState
    LaunchedEffect(app, selectedAsset?.asset, snapshot?.currency, coinRange, dataRevision, priceRetry) {
        val asset = selectedAsset?.asset
        val quote = snapshot?.currency
        // Market-only coins have no saved prices; their page uses the CoinGecko listing instead.
        if (asset != null && quote != null && !asset.value.startsWith("coingecko:")) {
            val end = app.analytics.evaluationTimeMillis()
            val start =
                (
                    io.valroot.core.market.CandleRange
                        .of(coinRange) ?: io.valroot.core.market.CandleRange.DAY
                ).startMillis(end)
            val span = end - start
            priceLoading = true
            priceError = false
            try {
                prices =
                    withContext(host.dispatcher) {
                        app.analytics.priceSeries(asset, quote, (0..60).map { start + span * it / 60 })
                    }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                priceError = true
            } finally {
                priceLoading = false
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
    val modelPage =
        when (if (page == Page.SETTINGS || page == Page.ACCOUNTS) returnPage ?: page else page) {
            Page.HOME -> ModelPage.MAIN
            Page.REPORTS -> ModelPage.INSIGHTS
            else -> ModelPage.PORTFOLIO
        }
    val dark =
        when (appearance) {
            AppearanceTheme.DARK -> true
            AppearanceTheme.LIGHT -> false
            AppearanceTheme.SYSTEM -> isSystemInDarkTheme()
        }
    val title =
        selectedAsset?.let { it.metadata?.symbol ?: it.asset.value }
            ?: settingsTitle.takeIf { page == Page.SETTINGS } ?: page.label
    val logoLoader = remember(host) { CoinLogoLoader(logoStore(host.logoCacheDirectory)) }
    // Logos load only from feeds fetched with market data consent; each coin's page and rows share one image, and linked
    // EVM assets use their coin's logo.
    val logoUrls =
        remember(marketOverview) {
            val overview = marketOverview
            if (overview == null || !overview.consent) {
                emptyMap()
            } else {
                (
                    overview.trending?.items.orEmpty().mapNotNull { coin ->
                        coin.image?.let { overview.assetKeys[coin.coinId]?.value to it }
                    } +
                        overview.markets?.items.orEmpty().mapNotNull { coin ->
                            coin.image?.let {
                                overview.assetKeys[coin.coinId]?.value to
                                    it
                            }
                        }
                ).mapNotNull { (key, url) -> key?.let { it to url } }.toMap() +
                    overview.assetLogos.mapKeys { it.key.value }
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
                showBack = selectedAsset != null || page == Page.ACCOUNTS || page == Page.SETTINGS,
                refreshing = refreshing,
                refreshQueued = refreshQueued,
                menuItems = listOf("Settings"),
                dark = dark,
                showRefresh = !host.pullToRefresh,
                pullToRefresh = host.pullToRefresh && page != Page.SETTINGS && page != Page.ACCOUNTS,
                settingsOpen = page == Page.SETTINGS,
            ),
            onPage = {
                onAsset(null)
                onPage(
                    when (it) {
                        ModelPage.MAIN -> Page.HOME
                        ModelPage.PORTFOLIO -> Page.OVERVIEW
                        ModelPage.INSIGHTS -> Page.REPORTS
                    },
                )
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
                    accountingLoadingState = accountingLoadingState,
                    accountingErrorState = accountingErrorState,
                    tabState = tabState,
                    expandedState = expandedState,
                    coinRange = coinRange,
                    onCoinRange = { chosenCoinRange = it },
                    listing = coinListing,
                    accountingState = accountingState,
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
                    onPortfolioChart = { onPage(Page.OVERVIEW) },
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
                    accountingState = accountingState,
                    accountingError = accountingError,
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

/** The accounting report depends on the clock through current prices, so an unchanged one is reused for five minutes. */
private const val ACCOUNTING_REUSE_MILLIS = 300_000L
