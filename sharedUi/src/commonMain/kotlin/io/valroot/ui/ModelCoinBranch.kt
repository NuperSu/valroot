package io.valroot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.valroot.core.alerts.AlertCondition
import io.valroot.core.application.AccountingView
import io.valroot.core.application.ActivityFilter
import io.valroot.core.application.AssetValuation
import io.valroot.core.application.HistoryPoint
import io.valroot.core.application.MARKET_QUOTE_CURRENCY
import io.valroot.core.application.MarketOverview
import io.valroot.core.application.MarketPricePoint
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.market.EvmPlatform
import io.valroot.core.market.MarketListing
import io.valroot.core.market.PriceStatus
import io.valroot.core.model.AssetId
import io.valroot.core.model.PortfolioId
import io.valroot.core.reconcile.EffectiveActivity
import io.valroot.ui.model.COIN_RANGES
import io.valroot.ui.model.ChartData
import io.valroot.ui.model.ChartStyle
import io.valroot.ui.model.ModelAlertEditor
import io.valroot.ui.model.ModelAlertEditorState
import io.valroot.ui.model.ModelChainRow
import io.valroot.ui.model.ModelCoinDetail
import io.valroot.ui.model.ModelCoinDetailActions
import io.valroot.ui.model.ModelCoinDetailState
import io.valroot.ui.model.ModelCoinTab
import io.valroot.ui.model.ModelMetric
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ColumnScope.ModelCoinBranch(
    app: PortfolioApplication,
    host: PlatformActions,
    data: PortfolioSnapshot,
    selectedAsset: AssetValuation,
    selectedPortfolio: PortfolioId?,
    chart: List<HistoryPoint>,
    chartStyle: ChartStyle,
    timelineFilter: ActivityFilter,
    amountsHidden: Boolean,
    favorite: Boolean,
    onToggleFavorite: (() -> Unit)?,
    transactionScope: CoroutineScope,
    onChartStyle: (ChartStyle) -> Unit,
    onAdvanced: (Page) -> Unit,
    onManual: (AssetValuation?) -> Unit,
    onAddSource: () -> Unit,
    onAsset: (AssetValuation?) -> Unit,
    onTransaction: (EffectiveActivity) -> Unit,
    onPriceSourceChanged: () -> Unit,
    changeCoin: (onDone: () -> Unit, onFailure: (Exception) -> Unit, change: () -> Unit) -> Unit,
    updateEditor: ((ModelAlertEditorState) -> ModelAlertEditorState) -> Unit,
    saveAlert: (String, ModelAlertEditorState) -> Unit,
    setAlertEnabled: (String, Boolean) -> Unit,
    deleteAlert: (ModelAlertEditorState, String) -> Unit,
    coinAssetsState: MutableState<Set<AssetId>>,
    chainChoicesState: MutableState<List<EvmPlatform>>,
    marketOverviewState: MutableState<MarketOverview?>,
    coinMarketState: MutableState<CoinMarketLoad?>,
    alertEditorState: MutableState<ModelAlertEditorState?>,
    alertNoticeState: MutableState<String?>,
    orderNoticeState: MutableState<String?>,
    transactionSearchState: MutableState<String>,
    transactionTypeState: MutableState<String>,
    transactionStatusState: MutableState<String>,
    transactionOffsetState: MutableState<Int>,
    timelineState: MutableState<TransactionTimeline?>,
    timelineErrorState: MutableState<Boolean>,
    timelineRetryState: MutableState<Int>,
    timelineLoadingState: MutableState<Boolean>,
    transactionExplanationState: MutableState<Boolean>,
    exportMessageState: MutableState<String?>,
    priceDetailsState: MutableState<Boolean>,
    priceLoadingState: MutableState<Boolean>,
    priceErrorState: MutableState<Boolean>,
    priceRetryState: MutableState<Int>,
    accountingLoadingState: MutableState<Boolean>,
    accountingErrorState: MutableState<Boolean>,
    tabState: MutableState<String>,
    expandedState: MutableState<Boolean>,
    coinRange: String,
    onCoinRange: (String) -> Unit,
    listing: MarketListing?,
    accountingState: MutableState<AccountingView?>,
    pricesState: MutableState<List<MarketPricePoint>>,
) {
    val coinAssets by coinAssetsState
    val chainChoices by chainChoicesState
    val marketOverview by marketOverviewState
    val coinMarket by coinMarketState
    var alertEditor by alertEditorState
    var alertNotice by alertNoticeState
    var orderNotice by orderNoticeState
    var transactionSearch by transactionSearchState
    var transactionType by transactionTypeState
    var transactionStatus by transactionStatusState
    var transactionOffset by transactionOffsetState
    val timeline by timelineState
    val timelineError by timelineErrorState
    var timelineRetry by timelineRetryState
    val timelineLoading by timelineLoadingState
    var transactionExplanation by transactionExplanationState
    var exportMessage by exportMessageState
    var priceDetails by priceDetailsState
    val priceLoading by priceLoadingState
    val priceError by priceErrorState
    var priceRetry by priceRetryState
    val accountingLoading by accountingLoadingState
    val accountingError by accountingErrorState
    var tab by tabState
    var expanded by expandedState
    val accounting by accountingState
    val prices by pricesState
    var replaceOverride by remember(selectedAsset.asset) { mutableStateOf(false) }
    var overrideFailure by remember(selectedAsset.asset) { mutableStateOf(false) }

    val observed =
        prices.map { point ->
            point
                .takeIf { it.priceStatus == PriceStatus.FRESH }
                ?.price
                ?.takeUnless { amountsHidden && it.manual }
                ?.price
                ?.value
        }
    val observationCount =
        prices
            .filter { it.priceStatus == PriceStatus.FRESH }
            .mapNotNull { it.price?.takeUnless { quote -> amountsHidden && quote.manual }?.id }
            .distinct()
            .size
    val observedNumbers = observed.map { it?.toString()?.toDoubleOrNull()?.takeIf(Double::isFinite) }
    val lowest = observedNumbers.filterNotNull().minOrNull()
    val highest = observedNumbers.filterNotNull().maxOrNull()
    val priceCoordinates =
        if (observationCount < 2) {
            emptyList()
        } else {
            observedNumbers.map { value ->
                if (value == null || lowest == null || highest == null) {
                    null
                } else if (lowest == highest) {
                    .5f
                } else {
                    ((value - lowest) / (highest - lowest)).toFloat()
                }
            }
        }

    val asset = selectedAsset
    val marketQuote = MARKET_QUOTE_CURRENCY
    val symbol = asset.metadata?.symbol ?: asset.asset.value
    val coinHoldings = coinHoldings(data.valuations, asset.asset, coinAssets)
    val tracked = coinHoldings.isNotEmpty()
    val coinSummary =
        if (coinHoldings.map { it.asset } != listOf(asset.asset) &&
            tracked
        ) {
            coinTotals(coinHoldings, data.currency, chainChoices, exchangePlaces(data))
        } else {
            null
        }

    // Without two saved observations, the CoinGecko 7-day sparkline draws the chart.
    val useListing =
        listing != null && marketOverview?.currency == marketQuote && observationCount < 2 && listing.sparkline.size >= 2
    val listingPoints = if (useListing) sparklinePoints(listing.sparkline, 61) else emptyList()
    // Prices are public, so hidden amounts never mask this chart.
    val coinChart =
        remember(useListing, listing, prices, marketQuote, marketOverview?.markets?.observedAtMillis) {
            if (useListing) {
                val observedAt = marketOverview?.markets?.observedAtMillis ?: 0L
                val count = listing.sparkline.size
                ChartData(
                    listing.sparkline,
                    List(count) { observedAt - (count - 1 - it) * 3_600_000L },
                    { sparklinePrice(it, marketQuote) },
                    { chartTime(it, 7 * 86_400_000L) },
                )
            } else if (observationCount >= 2) {
                val span = (prices.lastOrNull()?.atMillis ?: 0L) - (prices.firstOrNull()?.atMillis ?: 0L)
                ChartData(
                    observedNumbers,
                    prices.map { it.atMillis },
                    { sparklinePrice(it, marketQuote) },
                    { chartTime(it, span) },
                )
            } else {
                null
            }
        }
    val coinLoad = coinMarket?.takeIf { it.asset == asset.asset }
    val coinId = coinLoad?.coinId
    // Alerts and order books need the coin in the cached list for the display currency.
    val listedCoin =
        coinId
            ?.let { id -> marketOverview?.markets?.items?.find { it.coinId == id } }
            ?.takeIf { marketOverview?.currency == marketQuote }
    // Candles are the market's own, loaded for the chosen range; without them the chart keeps its line.
    // Short ranges draw their line from candles too: saved prices are hourly at best.
    val candleLineWanted = chartStyle != ChartStyle.CANDLES && coinRange in CANDLE_LINE_RANGES
    val candleState =
        rememberCoinCandles(
            host,
            coinId,
            io.valroot.core.market.CandleRange
                .of(coinRange),
            marketQuote,
            active = (chartStyle == ChartStyle.CANDLES || candleLineWanted) && ModelCoinTab.valueOf(tab) == ModelCoinTab.GENERAL,
        )
    val balanceDiffers = data.balances.reportedBalanceDifferences.any { key -> coinHoldings.any { it.asset == key.asset } }
    var gains by remember(accounting, coinHoldings, balanceDiffers) {
        mutableStateOf(coinAccountingMetrics(null, emptyList()))
    }
    LaunchedEffect(accounting, coinHoldings, balanceDiffers) {
        if (accounting != null) {
            gains = withContext(Dispatchers.Default) { coinAccountingMetrics(accounting, coinHoldings, balanceDiffers) }
        }
    }
    val currentCandles = candleState.series?.takeIf { candleState.range?.label == coinRange && it.candles.isNotEmpty() }
    val candleChart = remember(currentCandles, marketQuote) { currentCandles?.let { candleChartData(it, marketQuote) } }
    val candleMode = chartStyle == ChartStyle.CANDLES && coinId != null
    val lineSeries =
        candleState.series?.takeIf { candleLineWanted && candleState.range?.label == coinRange && it.candles.isNotEmpty() }
    val candleLine = remember(lineSeries, marketQuote) { lineSeries?.let { candleLineData(it, marketQuote) } }
    val savedChange = if (observationCount >= 2) unitPriceChange(observed.firstOrNull(), observed.lastOrNull(), coinRange) else null
    val chartChoice =
        coinChartChoice(
            coinRange,
            candleMode,
            candleState,
            candleChart,
            candleLine ?: coinChart,
            useListing && candleLine == null,
            listing?.let { percentChange(it.change7d) }.orEmpty(),
            lineSeries?.let { unitPriceChange(it.candles.first().open, it.candles.last().close, coinRange) }
                ?: savedChange,
            candleLineRange = candleLineWanted && coinId != null,
        )
    // DetailChart is the plain-line fallback when there is no interactive chart. Keep its labels and data aligned with
    // the selected range just like the interactive chart selection above.
    val showListingFallback = usesListingChartFallback(useListing, chartChoice.chart, coinChart)
    val alertBlock = coinLoad?.let { alertBlockReason(coinId, it.marketConsent, listedCoin != null) }
    val orderConsent = coinLoad?.orderConsent == true
    val orderBook =
        rememberCoinOrderBook(
            host,
            coinId,
            active = orderConsent && ModelCoinTab.valueOf(tab) == ModelCoinTab.ORDER_BOOK,
        )
    val orderBookData = orderBook.book
    val owned =
        if (!tracked) {
            "—"
        } else if (coinSummary != null) {
            coinSummary.quantity?.let { "${quantity(it.coefficient, it.scale)} $symbol" } ?: "—"
        } else {
            holdingQuantity(asset)
        }
    ModelCoinDetail(
        ModelCoinDetailState(
            alertCheckNote = priceCheckSummary(host, coinLoad?.lastPriceCheckMillis, coinLoad?.marketQuoteObservedMillis),
            ticker = symbol,
            mark = symbol.take(1),
            logoColor = identity(asset.asset.value, symbol, null).color,
            coinId = asset.asset.value,
            portfolio =
                if (tracked) {
                    data.ownership.portfolios
                        .find { it.id == selectedPortfolio }
                        ?.label ?: "All portfolios"
                } else {
                    "Market data only · no tracked holding"
                },
            positionMetrics =
                if (tracked) {
                    val value = if (coinSummary != null) coinSummary.value else asset.value
                    listOf(
                        ModelMetric("Owned", owned.hiddenIf(amountsHidden)),
                        ModelMetric("Position value", (value?.let { money(it, data.currency) } ?: "—").hiddenIf(amountsHidden)),
                    )
                } else {
                    emptyList()
                },
            metrics =
                if (tracked) {
                    gains.map { if (it.value.endsWith("%")) it else it.copy(value = it.value.hiddenIf(amountsHidden)) }
                } else {
                    emptyList()
                },
            marketMetrics =
                listing
                    ?.takeIf { marketOverview?.currency == marketQuote }
                    ?.let {
                        listOf(
                            ModelMetric("24h Change", percentChange(it.change24h)),
                            ModelMetric("7d Change", percentChange(it.change7d)),
                            ModelMetric("Market Cap", it.marketCap?.let { cap -> compactMoney(cap, marketQuote) } ?: "—"),
                            ModelMetric("Market Cap Rank", it.rank?.let { rank -> "#$rank" } ?: "—"),
                        )
                    }.orEmpty(),
            favorite = favorite,
            hasHolding = tracked,
            chainRows =
                coinSummary
                    ?.chains
                    ?.map {
                        ModelChainRow(it.chain, it.quantity.hiddenIf(amountsHidden), it.value.hiddenIf(amountsHidden))
                    }.orEmpty(),
            breakdownExpanded = expanded,
            tab = ModelCoinTab.valueOf(tab),
            price =
                asset.price?.let {
                    if (asset.asset.value.startsWith("coingecko:")) {
                        marketPrice(it.price.value, it.price.quoteAssetId)
                    } else {
                        quotePrice(it.price.value, it.price.quoteAssetId)
                    }
                } ?: "—",
            change = chartChoice.change,
            priceSource =
                asset.price?.let {
                    val provider = if (it.manual) "saved override" else it.providerId?.value?.let(::providerName) ?: "source unavailable"
                    val status =
                        if (asset.priceStatus ==
                            io.valroot.core.market.PriceStatus.FRESH
                        ) {
                            ""
                        } else {
                            " · ${asset.priceStatus.name.lowercase()}"
                        }
                    val label = if (tracked) "Valuation quote" else "Market quote"
                    "$label · $provider · observed ${dateTime(it.observedAtMillis)}$status"
                } ?: if (tracked) "Valuation quote unavailable" else "Market quote unavailable",
            selectedRange = chartChoice.selectedRange,
            chartPoints = if (showListingFallback) listingPoints else priceCoordinates,
            chartTopLabel =
                if (showListingFallback) {
                    listing?.sparkline?.maxOrNull()?.let { sparklinePrice(it, marketQuote) } ?: "—"
                } else {
                    observed.filterNotNull().maxOrNull()?.let { quotePrice(it, marketQuote) } ?: "—"
                },
            chartBottomLabel =
                if (showListingFallback) {
                    listing?.sparkline?.minOrNull()?.let { sparklinePrice(it, marketQuote) } ?: "—"
                } else {
                    observed.filterNotNull().minOrNull()?.let { quotePrice(it, marketQuote) } ?: "—"
                },
            transactionMetrics =
                (
                    timeline?.metrics
                        ?: listOf(
                            ModelMetric("Avg. Buy Price", "—"),
                            ModelMetric("Avg. Sell Price", "—"),
                            ModelMetric("Transactions", "—"),
                        )
                ).filter { it.value != "—" }.map { metric ->
                    if (metric.label == "Transactions") metric else metric.copy(value = metric.value.hiddenIf(amountsHidden))
                },
            transactions =
                timeline?.cards.orEmpty().map { card ->
                    if (!amountsHidden) {
                        card
                    } else {
                        card.copy(
                            amount = HIDDEN_AMOUNT,
                            fee = card.fee.hiddenIf(true),
                            worthNow = card.worthNow.hiddenIf(true),
                            worthThen = card.worthThen.hiddenIf(true),
                            consideration = null,
                        )
                    }
                },
            alerts = coinLoad?.alerts.orEmpty().map(::coinAlertRule),
            orderSource =
                when {
                    orderBookData != null -> orderBookSource(orderBookData)
                    coinId != null && orderConsent && orderBook.noMarket == null && orderBook.issue == null ->
                        "Loading Kraken order book…"
                    else -> ""
                },
            orderRows = orderBookRows(orderBookData),
            orderAmountUnit = orderBookData?.pair?.substringBefore('/') ?: symbol,
            bidHeader = "Bid (${orderBookData?.pair?.substringAfter('/') ?: "price"})",
            askHeader = "Ask (${orderBookData?.pair?.substringAfter('/') ?: "price"})",
            // A coin charted by its 7-day sparkline still has candles for the short ranges' line.
            enabledRanges =
                if (useListing &&
                    !candleMode
                ) {
                    setOf("1W") + (if (coinId != null) CANDLE_LINE_RANGES else emptySet())
                } else {
                    COIN_RANGES.toSet()
                },
            canAddTransaction = !asset.asset.value.startsWith("coingecko:"),
            chart = chartChoice.chart,
            chartStyle = chartStyle,
            chartNote = if (candleMode || (candleLineWanted && coinId != null)) candleNote(candleState) else null,
            chartLoading = candleMode && candleState.loading,
            transactionEmpty = if (timelineLoading) "Loading saved transactions…" else "No matching transactions",
            alertsUnavailable = alertBlock,
            alertNotice = alertNotice,
            canAddAlert = coinLoad != null && alertBlock == null,
            orderUnavailable =
                when {
                    coinLoad == null -> null
                    coinId == null -> "Order books are available for coins with market data."
                    else -> orderBook.noMarket
                },
            orderConsentNeeded = coinId != null && coinLoad.orderConsent == false,
            orderIssue = orderBook.issue,
            orderOutOfDate = orderBook.outOfDate,
            orderNotice = orderNotice,
            changeTone = changeToneOf(chartChoice.change),
            changeSource =
                when {
                    chartChoice.chart?.candles != null -> candleState.series?.source
                    lineSeries != null -> lineSeries.source
                    showListingFallback -> "CoinGecko sparkline"
                    savedChange != null -> "Saved price history"
                    else -> null
                },
        ),
        ModelCoinDetailActions(
            onBreakdown = { expanded = it },
            onToggleFavorite = onToggleFavorite,
            onTab = { tab = it.name },
            onRange = onCoinRange,
            onChartStyle = onChartStyle,
            onAddTransaction = { onManual(asset) },
            onAddSource = onAddSource,
            onTransaction = { id -> timeline?.entries?.find { it.activity.id.value == id }?.let(onTransaction) },
            onAddAlert = {
                alertEditor =
                    ModelAlertEditorState(
                        alertId = null,
                        currency = marketQuote.value,
                        currentPrice = listedCoin?.let { marketPrice(it.price, marketQuote) },
                        observedAt = marketOverview?.markets?.observedAtMillis?.let(::dateTime),
                        condition = AlertCondition.ABOVE,
                        threshold = "",
                    )
            },
            onAlertOpen = { id ->
                coinLoad?.alerts?.find { it.id == id }?.let { alert ->
                    alertEditor =
                        ModelAlertEditorState(
                            alertId = alert.id,
                            currency = marketQuote.value,
                            currentPrice = listedCoin?.let { marketPrice(it.price, marketQuote) },
                            observedAt = marketOverview?.markets?.observedAtMillis?.let(::dateTime),
                            condition = alert.condition,
                            threshold = alert.threshold.toString(),
                        )
                }
            },
            onAlertEnabled = setAlertEnabled,
            onOrderConsent = {
                changeCoin(
                    { orderNotice = null },
                    { orderNotice = "Could not turn on Kraken order books. Try again." },
                ) { app.market.setOrderBookConsent(true) }
            },
            onOrderRetry = orderBook.retry,
        ),
        transactionControls = {
            OutlinedTextField(
                transactionSearch,
                {
                    transactionSearch = it
                    transactionOffset = 0
                },
                label = { Text("Search transactions") },
                singleLine = true,
                keyboardOptions = SearchKeyboard,
                modifier =
                    Modifier.fillMaxWidth().testTag("coin-transaction-search"),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                FilterPill(
                    "Type",
                    listOf(
                        "All",
                        "Buy",
                        "Sell",
                        "Transfer",
                        "Deposit",
                        "Withdrawal",
                        "Reward",
                        "Fee",
                        "Adjustment",
                        "Other",
                    ).map { it to it },
                    transactionType,
                ) {
                    transactionType = it
                    transactionOffset = 0
                }
                FilterPill(
                    "Status",
                    listOf(
                        "All" to "All",
                    ) + ActivityStatus.entries.map { it.name to it.name.lowercase().replaceFirstChar(Char::uppercase) },
                    transactionStatus,
                ) {
                    transactionStatus = it
                    transactionOffset = 0
                }
                Spacer(Modifier.weight(1f))
                MoreActionsPill(
                    "More transaction actions",
                    listOf(
                        "How values are calculated" to { transactionExplanation = !transactionExplanation },
                        "Export as CSV" to {
                            val exportFilter = timelineFilter
                            val exportType = transactionType
                            transactionScope.launch {
                                try {
                                    withContext(host.dispatcher) {
                                        val accounts = app.transactions.accounts(exportFilter.portfolio)
                                        val ids =
                                            app
                                                .transactions
                                                .entries(exportFilter)
                                                .filter {
                                                    exportType == "All" ||
                                                        transactionKind(it, setOf(asset.asset) + exportFilter.sameCoin, accounts) ==
                                                        exportType
                                                }.map { it.activity.id }
                                                .toSet()
                                        val csv = app.csv.export(exportFilter, ids)
                                        host.saveFile("valroot-${asset.asset.value}-transactions.csv", csv.encodeToByteArray()) {
                                            exportMessage =
                                                it
                                        }
                                    }
                                } catch (
                                    cancelled: CancellationException,
                                ) {
                                    throw cancelled
                                } catch (_: Exception) {
                                    exportMessage = "Could not export transactions. Try again."
                                }
                            }
                        },
                    ),
                )
            }
            if (transactionExplanation) {
                Column(
                    Modifier.testTag("coin-activity-explanation"),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text("About transaction values", style = MaterialTheme.typography.titleSmall)
                    Text(
                        "Average buy and sell prices exclude fees and use prices at the time of the trade. Pending and reversed " +
                            "transactions are left out. The average shows how many trades had prices. Worth Now uses the current price. " +
                            "Worth Then uses the recorded or saved price at the time of the trade. Neither is investment return. " +
                            "A missing party, cost or price shows as —.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    TextButton(onClick = { transactionExplanation = false }) { Text("Hide explanation") }
                }
            }
            if (timelineLoading) Text("Updating saved transactions…")
            if (timelineError) TextButton(onClick = { timelineRetry++ }) { Text("Retry transactions") }
            exportMessage?.let { Text(it) }
        },
        transactionFooter = {
            Text(
                "${if (timeline?.total == 0) 0 else transactionOffset + 1}–${minOf(
                    transactionOffset + (timeline?.cards?.size ?: 0),
                    timeline?.total ?: 0,
                )} of ${timeline?.total ?: 0}",
            )
            TextButton(enabled = transactionOffset > 0, onClick = {
                transactionOffset = maxOf(0, transactionOffset - 20)
            }) { Text("Previous transactions") }
            TextButton(
                enabled = transactionOffset + 20 < (timeline?.total ?: 0),
                onClick = { transactionOffset += 20 },
            ) { Text("More transactions") }
            if (tracked) TextButton(onClick = { onAdvanced(Page.ACTIVITY) }) { Text("Open in History") }
        },
    )
    alertEditor?.let { editor ->
        ModelAlertEditor(
            state = editor,
            onCondition = { condition -> updateEditor { it.copy(condition = condition, error = null) } },
            onThreshold = { text -> updateEditor { it.copy(threshold = text, error = null) } },
            onSave = { coinId?.let { saveAlert(it, editor) } },
            onDelete = { editor.alertId?.let { deleteAlert(editor, it) } },
            onCancel = { alertEditor = null },
        )
    }
    if (ModelCoinTab.valueOf(tab) == ModelCoinTab.GENERAL && asset.asset.value.startsWith("coingecko:")) {
        Text(
            listOfNotNull(
                "Market data from CoinGecko",
                asset.price?.observedAtMillis?.let { "Quote observed ${relativeAgo(it)}" },
            ).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("coin-market-source"),
        )
    } else if (ModelCoinTab.valueOf(tab) == ModelCoinTab.GENERAL) {
        // A chart drawn from candles names them in its note; saved prices describe only a chart drawn from them.
        val fromCandles = candleLine != null || chartChoice.chart?.candles != null
        val historyTag = if (!priceLoading && prices.isNotEmpty()) "coin-price-history-ready" else "coin-price-history-loading"
        val fromSavedPrices = !fromCandles && !showListingFallback && chartChoice.chart != null
        if (fromCandles) {
            // The chart's own note names its candles; a second caption would repeat it.
            Box(Modifier.testTag(historyTag))
        } else {
            val count = prices.mapNotNull { it.price?.id }.distinct().size
            Text(
                if (fromSavedPrices) "Chart from $count saved prices" else "Saved price observations · $count",
                modifier = Modifier.testTag(historyTag),
            )
            if (fromSavedPrices) Text("Times without a saved price are left out of the line.")
            if (!showListingFallback && observationCount < 2) Text("At least two saved prices in this range are needed to show a change.")
        }
        if (priceLoading) Text("Loading saved price history…")
        if (priceError) TextButton(onClick = { priceRetry++ }) { Text("Retry saved price history") }
        TextButton(
            onClick = { priceDetails = !priceDetails },
            modifier = Modifier.testTag("coin-price-sources-toggle"),
        ) { Text(if (priceDetails) "Hide saved price sources" else "Saved price sources") }
        if (priceDetails) {
            val observations =
                remember(prices, amountsHidden) {
                    prices
                        .mapNotNull { it.price?.takeUnless { quote -> amountsHidden && quote.manual } }
                        .distinctBy { it.id }
                        .sortedByDescending { it.validAtMillis }
                }
            var showAll by remember(asset.asset, coinRange) { mutableStateOf(false) }
            Column(
                Modifier.fillMaxWidth().testTag("coin-price-sources"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Saved unit-price observations", style = MaterialTheme.typography.titleSmall)
                if (observations.isEmpty()) {
                    Text("No eligible saved observations in this range.", style = MaterialTheme.typography.bodySmall)
                }
                (if (showAll) observations else observations.take(6)).forEach { observation ->
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Text(
                        "${quotePrice(observation.price.value, observation.price.quoteAssetId)} per unit",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    val source =
                        when {
                            observation.derived -> "Saved cross-rate"
                            observation.manual -> "Saved override"
                            else -> observation.providerId?.value?.let(::providerName)
                        }
                    Text(
                        "${source ?: "Source unavailable"} · ${dateTime(observation.validAtMillis)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        "Observed ${dateTime(observation.observedAtMillis)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (observations.size > 6) {
                    TextButton(onClick = { showAll = !showAll }) {
                        Text(if (showAll) "Show fewer observations" else "Show all ${observations.size} observations")
                    }
                }
            }
        }
        if (asset.price?.let { it.manual && !it.derived } == true) {
            TextButton(
                onClick = { replaceOverride = true },
                modifier = Modifier.testTag("use-provider-prices"),
            ) { Text("Use provider prices from today") }
            if (overrideFailure) {
                Text("Could not switch price sources. Try again.", color = MaterialTheme.colorScheme.error)
            }
            if (replaceOverride) {
                AlertDialog(
                    onDismissRequest = { replaceOverride = false },
                    title = { Text("Use provider prices from today?") },
                    text = { Text("The saved quote still applies to earlier dates. Current value will require a provider price.") },
                    confirmButton = {
                        TextButton(onClick = {
                            replaceOverride = false
                            overrideFailure = false
                            changeCoin(onPriceSourceChanged, { overrideFailure = true }) {
                                app.prices.useProvider(asset.asset, data.currency)
                            }
                        }) { Text("Use provider prices") }
                    },
                    dismissButton = { TextButton(onClick = { replaceOverride = false }) { Text("Cancel") } },
                )
            }
        }
        if (tracked && accountingLoading) Text("Updating cost basis and gains…")
        if (tracked && accountingError) Text("Accounting refresh failed; saved figures are retained.")
        if (tracked) {
            TextButton(
                onClick = { onAdvanced(Page.REPORTS) },
                modifier =
                    Modifier.testTag(
                        if (accounting != null &&
                            !accountingLoading
                        ) {
                            "coin-accounting-ready"
                        } else {
                            "coin-accounting-loading"
                        },
                    ),
            ) {
                Text("Cost basis records")
            }
        }
    }
}
