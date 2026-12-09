package io.valroot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.valroot.core.accounting.CostBasisMethod
import io.valroot.core.application.AccountingView
import io.valroot.core.application.AssetListPreference
import io.valroot.core.application.AssetSort
import io.valroot.core.application.AssetValuation
import io.valroot.core.application.HistoryPoint
import io.valroot.core.application.MarketOverview
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.model.AssetId
import io.valroot.core.model.PortfolioId
import io.valroot.ui.model.ModelAllocationBar
import io.valroot.ui.model.ModelAllocationSlice
import io.valroot.ui.model.ModelHoldingRow
import io.valroot.ui.model.ModelInsights
import io.valroot.ui.model.ModelInsightsAction
import io.valroot.ui.model.ModelMain
import io.valroot.ui.model.ModelMainAction
import io.valroot.ui.model.ModelPortfolioHoldings
import io.valroot.ui.model.ModelPortfolioHoldingsState
import io.valroot.ui.model.ModelPortfolioStats
import io.valroot.ui.model.ModelPortfolioSummary
import io.valroot.ui.model.ModelPortfolioSummaryState
import io.valroot.ui.model.ModelSettings
import io.valroot.ui.model.ModelSettingsState
import io.valroot.ui.model.ModelStat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ColumnScope.ModelPortfolioPages(
    app: PortfolioApplication,
    host: PlatformActions,
    dataRevision: Long,
    data: PortfolioSnapshot,
    page: Page,
    selectedPortfolio: PortfolioId?,
    chart: List<HistoryPoint>,
    chartLoading: Boolean,
    chartError: Boolean,
    period: Int,
    preferences: RefreshPreferences,
    wifiOnlyRefreshSupported: Boolean,
    assetPreference: io.valroot.core.application.AssetListPreference,
    showPortfolioChart: Boolean,
    syncStatus: SyncStatus,
    favorites: Set<io.valroot.core.model.AssetId>,
    amountsHidden: Boolean,
    wide: Boolean,
    short: Boolean,
    settingsContent: (@Composable ColumnScope.(onAdvanced: (Page) -> Unit) -> Unit)?,
    onFavorite: (io.valroot.core.model.AssetId) -> Unit,
    onPeriod: (Int) -> Unit,
    onCurrency: (AssetId) -> Unit,
    onAsset: (AssetValuation?) -> Unit,
    onAssetPreference: (io.valroot.core.application.AssetListPreference) -> Unit,
    onPortfolio: (PortfolioId?) -> Unit,
    onAdvanced: (Page) -> Unit,
    onPortfolioChart: () -> Unit,
    onSyncDetails: () -> Unit,
    onToggleAmounts: () -> Unit,
    onAutomatic: (Boolean) -> Unit,
    onWifi: (Boolean) -> Unit,
    onMarketRefresh: (maxAgeMillis: Long) -> Unit,
    onAccountChanged: () -> Unit,
    onAccountTool: (AccountTool) -> Unit,
    onAdd: () -> Unit = {},
    onNewPortfolio: () -> Unit = {},
    onConnectBitcoin: () -> Unit,
    hiddenReviewState: MutableState<Boolean>,
    marketOverviewState: MutableState<MarketOverview?>,
    accountingState: MutableState<AccountingView?>,
    /** The accounting report failed; Insights shows cost basis as unavailable instead of loading. */
    accountingError: Boolean,
    currencyMenuState: MutableState<Boolean>,
    sortMenuState: MutableState<Boolean>,
    filterMenuState: MutableState<Boolean>,
    explainState: MutableState<Boolean>,
    worthAssetState: MutableState<String?>,
    insightsDataState: MutableState<InsightsData?>,
) {
    var hiddenReview by hiddenReviewState
    val marketOverview by marketOverviewState
    val accounting by accountingState
    var currencyMenu by currencyMenuState
    var sortMenu by sortMenuState
    var filterMenu by filterMenuState
    var explain by explainState
    var worthAsset by worthAssetState
    val insightsData by insightsDataState
    val reportedDifferences =
        data.balances.reportedBalanceDifferences
            .filter { key -> data.valuations.any { it.asset == key.asset } }
            .toSet()
    val overviewAccounting = accounting?.takeIf { page == Page.OVERVIEW && it.report.quoteAsset == data.currency }
    var accountingProjection by remember(overviewAccounting, data.valuations, data.currency, reportedDifferences) {
        mutableStateOf<PortfolioAccountingProjection?>(null)
    }
    LaunchedEffect(overviewAccounting, data.valuations, data.currency, reportedDifferences) {
        if (overviewAccounting != null) {
            accountingProjection =
                withContext(Dispatchers.Default) {
                    portfolioAccountingProjection(overviewAccounting, data.valuations, reportedDifferences, data.currency)
                }
        }
    }
    // The coin each linked asset is, so charts and reports show a coin held through several assets once.
    var coinLinks by remember(app) { mutableStateOf(emptyMap<AssetId, String>()) }
    androidx.compose.runtime.LaunchedEffect(app, dataRevision) {
        host.loadOrNull { app.market.coinLinks() }?.let { coinLinks = it }
    }

    when (page) {
        Page.HOME -> {
            ModelMain(
                marketMainState(
                    marketOverview,
                    data.marketCoins,
                    favorites,
                    kotlin.time.Clock.System
                        .now()
                        .toEpochMilliseconds(),
                    holdings = data.valuations,
                ),
                wide,
            ) { action ->
                when (action) {
                    is ModelMainAction.ToggleFavorite -> onFavorite(AssetId(action.identity.id))
                    is ModelMainAction.LoadMarkets -> onMarketRefresh(60_000L)
                    is ModelMainAction.OpenCoin -> {
                        val key = AssetId(action.identity.id)
                        val owned = data.valuations.find { it.asset == key }
                        val saved = data.marketCoins.find { it.asset == key }
                        val overview = marketOverview
                        val listing = overview?.markets?.items?.find { overview.assetKeys[it.coinId] == key }
                        val trend = overview?.trending?.items?.find { overview.assetKeys[it.coinId] == key }
                        val now =
                            kotlin.time.Clock.System
                                .now()
                                .toEpochMilliseconds()
                        (
                            owned ?: saved?.detailValuation()
                                ?: listing?.detailValuation(key, overview.currency, overview.markets!!.observedAtMillis, now)
                                ?: trend?.detailValuation(key, overview.currency, overview.trending!!.observedAtMillis, now)
                        )?.let(onAsset)
                    }
                }
            }
        }
        Page.OVERVIEW -> {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Box(Modifier.weight(1f)) {
                    PortfolioSelector(data, selectedPortfolio, onNewPortfolio, onPortfolio)
                }
                if (data.hasActiveAccounts) {
                    TextButton(onClick = { onAdvanced(Page.ACTIVITY) }, modifier = Modifier.testTag("portfolio-history")) {
                        Text("Transaction history")
                    }
                }
            }
            if (!data.hasActiveAccounts) {
                EmptyPortfolio(onAdd)
                return
            }
            PortfolioDashboard(
                value = {
                    val summary = pricingSummary(data.valuations)
                    // The secondary total is shown only when it covers the same holdings as the main total.
                    val secondary =
                        data.secondaryCurrency?.let { code ->
                            val other = pricingSummary(data.secondaryValuations)
                            if (other.total != null && other.missing == summary.missing) {
                                money(other.total, code).hiddenIf(amountsHidden)
                            } else {
                                "${code.value} price not available yet"
                            }
                        }
                    val exactValues = chart.map(::historyTotal)
                    val values = exactValues.map { it?.toString()?.toDoubleOrNull() }
                    val finite = values.filterNotNull().filter { it.isFinite() }
                    val low = finite.minOrNull()
                    val high = finite.maxOrNull()
                    val points =
                        if (low == null ||
                            high == null
                        ) {
                            emptyList()
                        } else {
                            values.map { value ->
                                value?.takeIf { it.isFinite() }?.let {
                                    if (high ==
                                        low
                                    ) {
                                        .5f
                                    } else {
                                        ((it - low) / (high - low)).toFloat()
                                    }
                                }
                            }
                        }
                    val labels = HISTORY_RANGE_LABELS
                    val delta = historyComparisonDelta(chart)
                    val coverage = remember(chart) { portfolioHistoryCoverage(chart) }
                    ModelPortfolioSummary(
                        ModelPortfolioSummaryState(
                            balance = (summary.total?.let { money(it, data.currency) } ?: "—").hiddenIf(amountsHidden),
                            currency = data.currency.value,
                            change =
                                (
                                    delta?.let {
                                        signedMoney(
                                            io.valroot.core.model.Rational
                                                .fromDecimal(it),
                                            data.currency,
                                        )
                                    } ?: "—"
                                ).hiddenIf(amountsHidden),
                            changeTone =
                                tone(
                                    delta?.let {
                                        io.valroot.core.model.Rational
                                            .fromDecimal(it)
                                    },
                                ),
                            changeLabel = "Value change · ${labels[period] ?: "Selected period"}",
                            changeNote = reportedChangeNote(chart, data.currency, amountsHidden),
                            changeIncludesMovements = delta != null,
                            historyCoverage = coverage.note.takeUnless { chartLoading || chartError },
                            compactChart = coverage.compact,
                            percentChange = portfolioValuePercent(chart),
                            selectedRange = labels[period] ?: "",
                            chartPoints = points,
                            enabledRanges = labels.values.toSet(),
                            ranges = labels.values.toList(),
                            chartTopLabel =
                                (
                                    exactValues.filterNotNull().maxOrNull()?.let {
                                        money(
                                            it,
                                            data.currency,
                                        )
                                    } ?: "—"
                                ).hiddenIf(amountsHidden),
                            chartBottomLabel =
                                (
                                    exactValues.filterNotNull().minOrNull()?.let {
                                        money(
                                            it,
                                            data.currency,
                                        )
                                    } ?: "—"
                                ).hiddenIf(amountsHidden),
                            amountsHidden = amountsHidden,
                            secondaryBalance = secondary,
                            showChart = showPortfolioChart,
                            chart =
                                remember(
                                    chart,
                                    data.currency,
                                    amountsHidden,
                                ) { portfolioChartData(chart, data.currency, amountsHidden).takeIf { coverage.available >= 2 } },
                            loading = chartLoading,
                        ),
                        wide,
                        short,
                        { label -> labels.entries.find { it.value == label }?.let { onPeriod(it.key) } },
                        onExplain = { explain = true },
                        onToggleAmounts = onToggleAmounts,
                        onCurrency = { currencyMenu = true },
                        currencyMenuContent = {
                            DropdownMenu(currencyMenu, { currencyMenu = false }) {
                                CurrencyMenuItems { code ->
                                    currencyMenu = false
                                    onCurrency(AssetId(code))
                                }
                            }
                        },
                    )
                    listOfNotNull(
                        if (chartLoading) {
                            "Updating history…"
                        } else if (chartError) {
                            "History unavailable"
                        } else {
                            null
                        },
                        historicalPerpPnlNote(chart),
                        if (summary.stale > 0) stalePriceMessage(summary.stale) else null,
                        if (summary.missing >
                            0
                        ) {
                            "${summary.missing} unpriced asset${if (summary.missing == 1) "" else "s"} excluded"
                        } else {
                            null
                        },
                    ).takeIf { it.isNotEmpty() }?.let { notes ->
                        Text(notes.joinToString(" · "), color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                    }
                },
                holdings = {
                    val futuresAccounts = remember(data.ownership, selectedPortfolio) { futuresAccounts(data.ownership, selectedPortfolio) }
                    var futures by rememberSaveable { mutableStateOf(false) }
                    if (futuresAccounts.isNotEmpty()) FuturesEntry(true) { futures = true }
                    if (futures) {
                        val name =
                            data.ownership.portfolios
                                .find { it.id == selectedPortfolio }
                                ?.label ?: "All portfolios"
                        FuturesDialog(app, host, "Futures · $name", futuresAccounts, data, onAccountChanged) { futures = false }
                    }
                    // With small holdings hidden, holdings without a current price (none, or an old one under one unit) fold behind
                    // a toggle too: their size is unknown, so the small-holdings rule cannot judge them.
                    var showUnpriced by remember { mutableStateOf(false) }
                    val listed = displayedAssets(data.valuations, assetPreference)
                    val unpriced =
                        if (assetPreference.hideSmall) {
                            listed.filter { holding ->
                                val value = holding.value
                                holding.amount.atomicUnits.sign > 0 &&
                                    (
                                        value == null ||
                                            (
                                                holding.priceStatus != io.valroot.core.market.PriceStatus.FRESH &&
                                                    value <
                                                    io.valroot.core.model.ExactDecimal
                                                        .parse("1")
                                            )
                                    )
                            }
                        } else {
                            emptyList()
                        }
                    ModelPortfolioHoldings(
                        ModelPortfolioHoldingsState(
                            (if (showUnpriced) listed else listed - unpriced.toSet())
                                .let { shown ->
                                    // Rows sharing a symbol in any case (USDC on several chains, NVDAx and NVDAX) also name where each one is.
                                    fun symbolOf(asset: AssetValuation) = (asset.metadata?.symbol ?: asset.asset.value).uppercase()
                                    val repeated =
                                        shown
                                            .groupingBy(::symbolOf)
                                            .eachCount()
                                            .filterValues { it > 1 }
                                            .keys
                                    val exchanges = exchangePlaces(data)
                                    shown.map { asset ->
                                        asset to
                                            symbolOf(asset).takeIf { it in repeated }?.let { holdingPlace(asset.asset, exchanges) }
                                    }
                                }.map { (asset, place) ->
                                    val symbol = asset.metadata?.symbol ?: asset.asset.value
                                    val amount =
                                        asset.metadata?.let { quantity(asset.amount.atomicUnits, it.decimals) }
                                            ?: "${asset.amount.atomicUnits} atomic units"
                                    // A row's change is its unrealized gain: deposits and withdrawals are not gains.
                                    val (gain, gainPercent, gainTone) =
                                        accountingProjection?.holdingGains?.get(asset.asset)
                                            ?: Triple("—", "—", io.valroot.ui.model.ModelChangeTone.NEUTRAL)
                                    ModelHoldingRow(
                                        identity(asset.asset.value, symbol, asset.metadata?.name),
                                        "${amount.hiddenIf(
                                            amountsHidden,
                                        )} $symbol${place?.let { " · $it" }.orEmpty()} · ${asset.price?.let {
                                            quotePrice(it.price.value, it.price.quoteAssetId)
                                        } ?: "—"}",
                                        (asset.value?.let { money(it, data.currency) } ?: "—").hiddenIf(amountsHidden),
                                        gain.hiddenIf(amountsHidden),
                                        gainPercent,
                                        gainTone,
                                    )
                                },
                            if (assetPreference.sort == AssetSort.VALUE) "Highest Holdings" else "Name",
                        ),
                        onHolding = { coin -> onAsset(data.valuations.find { it.asset.value == coin.id }) },
                        onSort = { sortMenu = true },
                        onView = { filterMenu = true },
                        hiddenCount = data.hiddenAssets.size,
                        unpricedCount = unpriced.size,
                        unpricedShown = showUnpriced,
                        onUnpriced = { showUnpriced = !showUnpriced },
                        onHidden = { hiddenReview = true },
                        viewMenuContent = {
                            DropdownMenu(filterMenu, { filterMenu = false }) {
                                CheckedMenuItem("Hide empty holdings", assetPreference.hideEmpty) {
                                    onAssetPreference(assetPreference.copy(hideEmpty = !assetPreference.hideEmpty))
                                    filterMenu = false
                                }
                                val small =
                                    money(
                                        io.valroot.core.model.ExactDecimal
                                            .parse("1"),
                                        data.currency,
                                    ).removeSuffix(".00")
                                CheckedMenuItem("Hide holdings under $small", assetPreference.hideSmall) {
                                    onAssetPreference(assetPreference.copy(hideSmall = !assetPreference.hideSmall))
                                    filterMenu = false
                                }
                            }
                        },
                        sortMenuContent = {
                            DropdownMenu(sortMenu, { sortMenu = false }) {
                                listOf(AssetSort.VALUE to "Highest Holdings", AssetSort.NAME to "Name").forEach { (sort, label) ->
                                    CheckedMenuItem(label, assetPreference.sort == sort, choice = true) {
                                        sortMenu = false
                                        onAssetPreference(assetPreference.copy(sort = sort))
                                    }
                                }
                            }
                        },
                    )
                },
                performance = {
                    val performance = accountingProjection?.performance
                    if (performance != null) {
                        fun amount(value: io.valroot.core.model.Rational?) =
                            (value?.let { signedMoney(it, data.currency) } ?: "—").hiddenIf(amountsHidden)
                        ModelPortfolioStats(
                            listOf(
                                ModelStat("Total gains", amount(performance.total), tone = tone(performance.total)),
                                ModelStat(
                                    "Unrealized",
                                    amount(performance.unrealized),
                                    performance.unrealizedPercent.takeIf { it != "—" },
                                    tone(performance.unrealized),
                                ),
                                ModelStat("Realized", amount(performance.realized), tone = tone(performance.realized)),
                                ModelStat(
                                    "Cost basis",
                                    (performance.basis?.asMoney(data.currency) ?: "—").hiddenIf(amountsHidden),
                                ),
                            ),
                            wide,
                            listOfNotNull(
                                performance.differing.takeIf { it > 0 }?.let { count ->
                                    "Cost basis and unrealized gains leave out $count ${if (count == 1) "holding" else "holdings"} " +
                                        "whose current balance differs from ${if (count == 1) "its" else "their"} recorded history."
                                },
                                "Figures needing a missing classification show —.".takeIf {
                                    performance.total == null || performance.basis == null
                                },
                                (
                                    "Cost basis and gains leave out ${performance.leftOut} " +
                                        "${if (performance.leftOut == 1) "holding" else "holdings"} without a past price."
                                ).takeIf { performance.leftOut > 0 },
                            ).joinToString(" ").ifEmpty { null },
                            accounting?.report?.method?.label ?: CostBasisMethod.FIFO.label,
                        )
                    }
                    val shares = remember(data.valuations, coinLinks) { coinAllocation(data.valuations, coinLinks) }
                    if (shares.size > 1) {
                        val top = shares.take(5)
                        val rest = shares.drop(5).sumOf { it.second }
                        val symbols = top.map { (group, _) -> group.symbol }
                        val repeats = symbols.groupingBy(String::uppercase).eachCount()
                        val exchanges = exchangePlaces(data)
                        val slices =
                            top.zip(sliceColors(symbols)).map { (entry, color) ->
                                val (group, share) = entry
                                val place =
                                    holdingPlace(group.primary.asset, exchanges).takeIf {
                                        repeats.getValue(group.symbol.uppercase()) > 1
                                    }
                                val label = listOfNotNull(group.symbol, place).joinToString(" · ")
                                ModelAllocationSlice(label, share.toFloat(), color)
                            }
                        val other = ModelAllocationSlice("Other", rest.toFloat(), MaterialTheme.colorScheme.onSurfaceVariant)
                        ModelAllocationBar(if (rest > 0) slices + other else slices)
                    }
                },
            )
        }
        Page.REPORTS -> {
            val hideSmall = assetPreference.hideSmall
            var gainRows by remember(data, accounting, amountsHidden, coinLinks, hideSmall) {
                mutableStateOf<List<io.valroot.ui.model.ModelGainRow>?>(null)
            }
            LaunchedEffect(data, accounting, amountsHidden, coinLinks, hideSmall) {
                gainRows = withContext(Dispatchers.Default) { insightsGainRows(data, accounting, amountsHidden, coinLinks, hideSmall) }
            }
            val labels = HISTORY_RANGE_LABELS
            ModelInsights(
                insightsState(
                    data,
                    chart.takeUnless { chartLoading || chartError }.orEmpty(),
                    labels[period] ?: "",
                    labels.values.toList(),
                    data.ownership.portfolios
                        .find { it.id == selectedPortfolio }
                        ?.label ?: "All portfolios",
                    insightsData,
                    accounting.takeIf { gainRows != null },
                    amountsHidden,
                    worthAsset,
                    chartLoading,
                    historyError = chartError,
                    accountingError = accountingError,
                    shortHistory = !chartLoading && !chartError && chart.map { it.atMillis }.distinct().size < 2,
                    coins = coinLinks,
                    hideSmall = hideSmall,
                    gainRows = gainRows.orEmpty(),
                ),
                wide,
            ) { action ->
                when (action) {
                    is ModelInsightsAction.Range -> labels.entries.find { it.value == action.label }?.let { onPeriod(it.key) }
                    is ModelInsightsAction.WorthAsset -> worthAsset = action.id
                    is ModelInsightsAction.OpenAsset -> data.valuations.find { it.asset.value == action.id }?.let(onAsset)
                    ModelInsightsAction.OpenPortfolio -> onPortfolioChart()
                    ModelInsightsAction.OpenAccounting -> onAdvanced(Page.REPORTS)
                }
            }
            Spacer(Modifier.height(24.dp))
        }
        Page.ACCOUNTS -> {
            AccountsWorkspace(
                app,
                host,
                data,
                selectedPortfolio,
                dataRevision,
                syncStatus,
                onConnectBitcoin,
                onSyncDetails,
                onAdvanced,
                onAccountChanged,
                onAccountTool,
            )
        }
        Page.SETTINGS if settingsContent != null -> settingsContent(onAdvanced)
        Page.SETTINGS -> {
            ModelSettings(
                ModelSettingsState(
                    preferences.automaticRefresh,
                    preferences.wifiOnly,
                    "Valroot refreshes allowed price sources and checks connected wallets for new history.",
                    "Background jobs use an unmetered network. Manual refresh uses the current connection."
                        .takeIf { wifiOnlyRefreshSupported },
                    wifiOnlySupported = wifiOnlyRefreshSupported,
                ),
                onAutomatic,
                onWifi,
            )
            TextButton(
                onClick = onSyncDetails,
                modifier = Modifier.testTag("settings-wallet-history"),
            ) { Text("Wallet history and recovery") }
            TextButton(onClick = { onAdvanced(Page.SETTINGS) }) { Text("Appearance, privacy, backup and price settings") }
        }
        else -> Unit
    }
}

@Composable
private fun PortfolioDashboard(
    value: @Composable ColumnScope.() -> Unit,
    holdings: @Composable ColumnScope.() -> Unit,
    performance: @Composable ColumnScope.() -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = Arrangement.spacedBy(18.dp)
        if (maxWidth >= 900.dp) {
            Row(horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                Column(Modifier.weight(1.1f), verticalArrangement = gap) {
                    value()
                    performance()
                }
                Column(Modifier.weight(1f), verticalArrangement = gap, content = holdings)
            }
        } else {
            Column(verticalArrangement = gap) {
                value()
                holdings()
                performance()
            }
        }
    }
}

/** A menu item with a check mark while [checked]: one of several choices when [choice], otherwise an on/off option. */
@Composable
private fun CheckedMenuItem(
    label: String,
    checked: Boolean,
    choice: Boolean = false,
    onClick: () -> Unit,
) {
    DropdownMenuItem(
        text = { Text(label) },
        onClick = onClick,
        trailingIcon = { Text(if (checked) "✓" else "", color = MaterialTheme.colorScheme.primary) },
        modifier =
            Modifier.semantics {
                if (choice) {
                    role = Role.RadioButton
                    selected = checked
                } else {
                    role = Role.Checkbox
                    toggleableState = ToggleableState(checked)
                }
            },
    )
}

/** The way to Futures from Portfolio: a row naming what it holds, greyed out until an exchange account is connected. */
@Composable
private fun FuturesEntry(
    enabled: Boolean,
    onOpen: () -> Unit,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        Modifier
            .fillMaxWidth()
            .clip(
                androidx.compose.foundation.shape
                    .RoundedCornerShape(16.dp),
            ).background(MaterialTheme.colorScheme.surface)
            .clickable(enabled = enabled, role = Role.Button, onClick = onOpen)
            .padding(16.dp)
            .alpha(if (enabled) 1f else .5f)
            .testTag("portfolio-futures"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("Futures", fontWeight = FontWeight.SemiBold)
            Text(
                if (enabled) "Positions, orders and results from your exchange accounts" else "Connect an exchange account to see futures",
                color = muted,
                fontSize = 12.sp,
            )
        }
        Text("›", fontSize = 22.sp, color = muted)
    }
}

/** A portfolio with no account yet: what goes into it, and the way to add the first source. */
@Composable
private fun EmptyPortfolio(onAdd: () -> Unit) {
    Column(
        Modifier
            .fillMaxWidth()
            .clip(
                androidx.compose.foundation.shape
                    .RoundedCornerShape(16.dp),
            ).background(MaterialTheme.colorScheme.surface)
            .padding(16.dp)
            .testTag("portfolio-empty"),
        verticalArrangement =
            androidx.compose.foundation.layout.Arrangement
                .spacedBy(8.dp),
    ) {
        Text("Nothing here yet", fontWeight = FontWeight.SemiBold)
        Text(
            "Follow a wallet address or an exchange account, import an export file, or enter transactions yourself. " +
                "Values, the chart and gains appear once there is something to count.",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 13.sp,
        )
        androidx.compose.material3.Button(
            onClick = onAdd,
            modifier = Modifier.testTag("portfolio-empty-add"),
        ) { Text("Add your first source") }
    }
}
