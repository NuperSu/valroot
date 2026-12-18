package io.valroot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.valroot.core.model.AssetId
import io.valroot.ui.model.ChartStyle
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun ModelLayout(
    shell: ProductShellState,
    appearance: AppearanceTheme,
    onAppearance: (AppearanceTheme) -> Unit,
    onSetup: (Boolean) -> Unit,
) {
    val app = shell.app
    val host = shell.host
    val snapshot = shell.snapshot
    val scope = rememberCoroutineScope()

    suspend fun saveProviderKey(
        label: String,
        key: String?,
        setPresent: (Boolean) -> Unit,
        save: (String?) -> String?,
    ): String? {
        val problem = withContext(host.dispatcher) { save(key) }
        if (problem == null) {
            setPresent(key != null)
            shell.presenter.notify(if (key == null) "$label key removed" else "$label key saved")
        }
        return problem
    }

    fun openAccountTool(tool: AccountTool) {
        shell.dialog =
            when (tool) {
                AccountTool.RULES -> "rule"
                AccountTool.RECONCILIATION -> "reconcile"
                AccountTool.UTXO -> "utxo"
            }
    }

    fun navigate(
        destination: Page,
        fromMore: Boolean = false,
    ) {
        if ((destination == Page.ACCOUNTS || destination == Page.SETTINGS) && shell.page !in setOf(Page.ACCOUNTS, Page.SETTINGS)) {
            shell.modelReturnPage = shell.page.name
        }
        if (shell.page == Page.SETTINGS && destination != shell.page && shell.settingsFromTools.isNotEmpty()) {
            shell.settingsFromTools = emptyList()
            if (!shell.advancedMode) shell.advancedOrigin = emptyList()
        }
        if (destination == Page.SETTINGS) shell.settingsSection.value = ""
        shell.openedFromMore = fromMore
        shell.selectedAsset = null
        shell.page = destination
        if (destination != Page.HOME) shell.marketDisclosure = false
    }

    shell.modelWorkspaceState.SaveableStateProvider("workspace") {
        ModelWorkspace(
            app = app,
            host = host,
            dataRevision = shell.hostRevision + shell.revision,
            page = shell.page,
            snapshot =
                snapshot?.takeIf {
                    shell.page !in setOf(Page.OVERVIEW, Page.REPORTS, Page.ACCOUNTS) ||
                        shell.snapshotFilter.portfolio == shell.selectedPortfolio
                },
            selectedPortfolio = if (shell.page == Page.HOME || shell.page == Page.FAVORITES) null else shell.selectedPortfolio,
            selectedAsset = shell.selectedAsset,
            chart = shell.chart,
            chartLoading = shell.presenter.state.chartLoading,
            chartError = shell.presenter.state.chartError,
            period = shell.period,
            appearance = appearance,
            preferences = shell.preferences,
            wifiOnlyRefreshSupported = host.wifiOnlyRefreshSupported,
            assetPreference = shell.assetPreference,
            showPortfolioChart = shell.generalPreferences.showPortfolioChart,
            refreshing = shell.pricePhase == PriceRefreshPhase.RUNNING || shell.marketRefreshing,
            refreshQueued = shell.pricePhase == PriceRefreshPhase.QUEUED,
            syncStatus = shell.syncStatus,
            favorites = shell.marketFavorites,
            onFavorite = { asset ->
                val updated = if (asset in shell.marketFavorites) shell.marketFavorites - asset else shell.marketFavorites + asset
                shell.marketFavorites = updated
                shell.execute("Favorites saved") { app.market.setFavorites(updated) }
            },
            onPage = { navigate(it) },
            onBackAux = shell::goBack,
            onPortfolio = { shell.selectedPortfolio = it },
            onAsset = { shell.selectedAsset = it },
            onPeriod = { shell.period = it },
            onAssetPreference = shell::saveAssetPreference,
            onCurrency = { currency ->
                val portfolio = snapshot?.ownership?.portfolios?.find { it.id == shell.selectedPortfolio }
                shell.execute("Display currency saved") {
                    if (portfolio == null) {
                        app.assets.setCurrency(currency)
                    } else {
                        app.accounts.savePortfolio(portfolio.copy(valuationCurrency = currency.value))
                    }
                }
            },
            // On Main, refresh updates market lists and, when allowed, prices; the load card asks for market consent.
            onRefresh = {
                if (shell.page == Page.HOME && shell.selectedAsset == null) {
                    shell.refreshMarkets(60_000L, true)
                    shell.refreshPrices(false)
                } else {
                    shell.refreshPrices(true)
                }
            },
            onMarketRefresh = { age -> shell.refreshMarkets(age, age > 60_000L) },
            marketConsent = {
                if (shell.marketDisclosure) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Load market data?", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "CoinGecko receives your display currency and IP address for market prices and logos. " +
                                "It does not receive wallet addresses. DefiLlama receives the EVM coins it prices and your IP address. " +
                                "You can change this in Settings.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = {
                                shell.marketDisclosure = false
                                scope.launch {
                                    withContext(host.dispatcher) { applyMarketDataConsent(app, host, true) }
                                    shell.refreshMarkets()
                                }
                            }, modifier = Modifier.testTag("market-consent-confirm")) { Text("Load market data") }
                            TextButton(onClick = { shell.marketDisclosure = false }) { Text("Not now") }
                        }
                    }
                }
            },
            onToggleAmounts = { shell.saveGeneral(shell.generalPreferences.copy(hideAmounts = !shell.generalPreferences.hideAmounts)) },
            chartStyle = if (shell.generalPreferences.candleCharts) ChartStyle.CANDLES else ChartStyle.LINE,
            onChartStyle = { style ->
                shell.saveGeneral(shell.generalPreferences.copy(candleCharts = style == ChartStyle.CANDLES))
            },
            onAdd = {
                shell.manualAsset = null
                shell.modelEditingId = null
                shell.modelManual = false
                shell.modelAdd = true
            },
            onAdvanced = openAdvanced@{ destination ->
                if (destination == Page.ACTIVITY && shell.selectedAsset == null && shell.page != Page.SETTINGS) {
                    shell.page = Page.ACTIVITY
                    return@openAdvanced
                }
                val current = shell.presenter.state
                shell.advancedOrigin =
                    listOf(
                        current.page.name,
                        current.detailAsset?.value.orEmpty(),
                        current.search,
                        current.kind?.name.orEmpty(),
                        current.activityStatus?.name.orEmpty(),
                        current.activityNetwork.orEmpty(),
                        current.selectedAccount?.value.orEmpty(),
                        current.offset.toString(),
                        current.activityAsset?.value.orEmpty(),
                        (destination == Page.ACTIVITY && shell.selectedAsset != null).toString(),
                        current.selectedPortfolio?.value.orEmpty(),
                    )
                shell.advancedMode = true
                if ((current.page == Page.HOME || current.page == Page.FAVORITES) && current.detailAsset != null) {
                    shell.selectedPortfolio = null
                }
                val selected = shell.selectedAsset
                if (destination == Page.ACTIVITY && selected != null) {
                    shell.presenter.dispatch(ProductEvent.AssetActivity(selected.asset))
                } else {
                    shell.selectedAsset = null
                    shell.page = destination
                }
            },
            onRefreshDetails = { shell.showPriceRefreshDetails("Price refresh has not run.") },
            onOpenPrices = { shell.dialog = "price" },
            onSyncDetails = { shell.modelHistory = true },
            settingsTitle = settingsSectionTitle(shell.settingsSection.value),
            onSyncAttention = {
                shell.modelReturnPage = shell.page.name
                shell.openedFromMore = false
                shell.settingsSection.value = "connections"
                shell.page = Page.SETTINGS
            },
            onConnectBitcoin = { shell.connectChooser = true },
            onAccountChanged = { shell.execute("Account updated; saved history retained") {} },
            onAssetChanged = { message -> shell.execute(message) {} },
            onNewPortfolio = { shell.dialog = "portfolio" },
            onAccountTool = ::openAccountTool,
            onAccountProviderAccess = {
                shell.openedFromMore = false
                shell.settingsSection.value = "keys"
                shell.page = Page.SETTINGS
            },
            onAutomatic = shell::onAutomaticSwitch,
            onWifi = { enabled ->
                val updated = shell.preferences.copy(wifiOnly = enabled).also { shell.preferences = it }
                shell.execute("Refresh settings saved") { host.updateRefreshPreferences(updated) }
            },
            onTransaction = { shell.selectedActivity = it },
            statusContent = { SnackbarHost(shell.snackbar, Modifier.testTag("status-message")) },
            settingsContent = { openAdvanced ->
                val defaultCurrency by produceState<AssetId?>(null, app, host, shell.revision, shell.hostRevision) {
                    value = host.loadOrNull { app.assets.currency() }
                }
                ProductSettings(
                    snapshot,
                    shell.preferences,
                    host.wifiOnlyRefreshSupported,
                    appearance,
                    shell.assetPreference,
                    host.hasLock,
                    openAdvanced,
                    SettingsActions(
                        onLoadPriceStatus = { withContext(host.dispatcher) { app.prices.automaticStatus()?.let(::readableTimes) } },
                        onDestination = { navigate(it.modelPage.primaryPage(), fromMore = true) },
                        onNavigation = shell::saveNavigation,
                        onAutomatic = shell::changeAutomaticRefresh,
                        onWifi = { enabled ->
                            val updated = shell.preferences.copy(wifiOnly = enabled).also { shell.preferences = it }
                            shell.execute("Refresh settings saved") { host.updateRefreshPreferences(updated) }
                        },
                        onCurrency = { code -> shell.execute("Currency saved") { app.assets.setCurrency(AssetId(code)) } },
                        onAppearance = { selected ->
                            shell.execute("Appearance saved") {
                                app.settings.setTheme(selected.key)
                                onAppearance(selected)
                            }
                        },
                        onAssetPreference = shell::saveAssetPreference,
                        onDialog = { shell.dialog = it },
                        onExportCsv = {
                            shell.execute("Export ready") {
                                host.saveFile("valroot-activities.csv", app.csv.export().encodeToByteArray(), shell::notify)
                            }
                        },
                        onConnect = {
                            shell.manualAsset = null
                            shell.modelEditingId = null
                            shell.modelManual = false
                            shell.modelAdd = true
                        },
                        onLockNow = host::lock,
                        onRemoveLock = {
                            host.removeLockPassword {
                                shell.notify(it)
                                shell.revision++
                            }
                        },
                        onSetup = onSetup,
                        onRemoveExample = { shell.execute("Example data removed") { app.demo.removeExampleData() } },
                        onGeneral = shell::saveGeneral,
                        onLockDelay = { millis ->
                            shell.lockDelay = millis
                            host.setLockDelay(millis)
                        },
                        onCoingeckoKey = { key ->
                            shell.hasCoingeckoKey = key != null
                            shell.execute(if (key == null) "CoinGecko key removed" else "CoinGecko key saved") {
                                app.market.setCoingeckoApiKey(key)
                            }
                        },
                        onHeliusKey = { key -> saveProviderKey("Helius", key, { shell.hasHeliusKey = it }) { saveHeliusKey(app, it) } },
                        onAlchemyKey = { key -> saveProviderKey("Alchemy", key, { shell.hasAlchemyKey = it }) { saveAlchemyKey(app, it) } },
                        onOneInchKey = { key -> saveProviderKey("1inch", key, { shell.hasOneInchKey = it }) { saveOneInchKey(app, it) } },
                        onEtherscanKey = { key ->
                            saveProviderKey("Etherscan", key, { shell.hasEtherscanKey = it }) { saveEtherscanKey(app, it) }
                        },
                        onScreenCaptureBlocked = host::setScreenCaptureBlocked,
                        onBiometric = { enabled ->
                            host.setBiometricUnlock(enabled) { result ->
                                shell.biometric = host.biometricUnlock()
                                shell.presenter.notify(result)
                            }
                        },
                    ),
                    general = shell.generalPreferences,
                    // The top bar's back returns to the Settings list, so sections show no second back control.
                    sectionState = shell.settingsSection,
                    sectionBack = false,
                    device =
                        SettingsDevice(
                            host.defaultDeviceName,
                            shell.biometric,
                            shell.hasCoingeckoKey,
                            shell.lockDelay,
                            hasHeliusKey = shell.hasHeliusKey,
                            hasAlchemyKey = shell.hasAlchemyKey,
                            hasOneInchKey = shell.hasOneInchKey,
                            hasEtherscanKey = shell.hasEtherscanKey,
                            deviceSyncSupported = host.deviceSyncSupported,
                            defaultDisplayCurrency = defaultCurrency,
                            priceRefreshPhase = shell.pricePhase,
                            priceRefreshDetails = shell.refreshDetails,
                            screenCaptureBlocked = host.screenCaptureBlocked,
                        ),
                    notifications = { NotificationSettingsSection(app, host) },
                    csvImports = { CsvImportHistorySection(app, host, onChanged = { shell.revision++ }) },
                ) {
                    snapshot?.let { data ->
                        AccountsWorkspace(
                            app,
                            host,
                            data,
                            shell.selectedPortfolio,
                            shell.hostRevision + shell.revision,
                            shell.syncStatus,
                            onConnect = {
                                shell.manualAsset = null
                                shell.modelEditingId = null
                                shell.modelManual = false
                                shell.modelAdd = true
                            },
                            onProviderAccess = { shell.settingsSection.value = "keys" },
                            onHistory = { shell.modelHistory = true },
                            onAdvanced = openAdvanced,
                            onChanged = { shell.execute("Account updated; saved history retained") {} },
                            onTool = ::openAccountTool,
                            compact = true,
                        )
                    }
                }
            },
            activityContent = { data, wide ->
                val activityAccounts =
                    remember(data.ownership, shell.snapshotFilter) {
                        activityAccountScope(data.ownership, shell.snapshotFilter)
                    }
                LazyColumn(
                    Modifier.fillMaxSize().testTag("activity-page"),
                    state = rememberLazyListState(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) { classicActivityItems(shell, data, !wide, activityAccounts, modern = true) }
            },
            onManual = { asset ->
                shell.modelEditingId = null
                shell.manualAsset = asset?.asset
                shell.modelManual = true
                shell.modelAdd = true
            },
            navigation = shell.generalPreferences.navigation.modelPages,
            openedFromMore = shell.openedFromMore,
            registerHistoricalBack = remember(shell) { { shell.historicalBack = it } },
        )
    }
}
