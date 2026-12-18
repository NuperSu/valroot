package io.valroot.ui

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import io.valroot.core.application.ActivityFilter
import io.valroot.core.application.AssetListPreference
import io.valroot.core.application.GeneralPreferences
import io.valroot.core.application.HistoryPoint
import io.valroot.core.application.NavigationPreferences
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.application.TransactionDraft
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.model.AccountId
import io.valroot.core.model.AssetId
import io.valroot.core.model.PortfolioId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.TrackingTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Shared UI state and shell actions for [Product], avoiding passing dozens of state/setter pairs through
 * [ModelLayout], [ClassicLayout], and [ProductDialogs]. Saveable fields delegate to [rememberSaveable] states.
 */
internal class ProductShellState(
    val app: PortfolioApplication,
    val host: PlatformActions,
    val presenter: ProductPresenter,
    val scope: CoroutineScope,
    val snackbar: SnackbarHostState,
    val modelWorkspaceState: SaveableStateHolder,
    val modelDraftState: SaveableStateHolder,
    val sourceFlowState: SaveableStateHolder,
    advancedModeState: MutableState<Boolean>,
    connectChooserState: MutableState<Boolean>,
    exchangeChooserState: MutableState<Boolean>,
    modelConnectState: MutableState<Boolean>,
    modelSolanaConnectState: MutableState<Boolean>,
    modelEvmConnectState: MutableState<Boolean>,
    exchangeConnectState: MutableState<String?>,
    modelHistoryState: MutableState<Boolean>,
    modelAddState: MutableState<Boolean>,
    csvImportState: MutableState<Boolean>,
    modelEditingIdState: MutableState<String?>,
    modelManualState: MutableState<Boolean>,
    modelReturnPageState: MutableState<String>,
    openedFromMoreState: MutableState<Boolean>,
    advancedOriginState: MutableState<List<String>>,
    val settingsSection: MutableState<String>,
    settingsFromToolsState: MutableState<List<String>>,
    hostRevisionState: State<Long>,
    syncStatusState: State<SyncStatus>,
    pricePhaseState: State<PriceRefreshPhase>,
) {
    var advancedMode by advancedModeState
    var connectChooser by connectChooserState
    var exchangeChooser by exchangeChooserState
    var modelConnect by modelConnectState
    var modelSolanaConnect by modelSolanaConnectState
    var modelEvmConnect by modelEvmConnectState
    var exchangeConnect by exchangeConnectState
    var modelHistory by modelHistoryState
    var modelAdd by modelAddState
    var csvImport by csvImportState
    var modelEditingId by modelEditingIdState
    var modelManual by modelManualState
    var modelReturnPage by modelReturnPageState
    var openedFromMore by openedFromMoreState
    var advancedOrigin by advancedOriginState
    var settingsFromTools by settingsFromToolsState

    var manualAsset by mutableStateOf<AssetId?>(null)
    var modelEditingDraft by mutableStateOf<TransactionDraft?>(null)
    var selectedManualDraft by mutableStateOf<TransactionDraft?>(null)
    var selectedManualCanEdit by mutableStateOf(false)
    var sourceScanTarget by mutableStateOf<TrackingTarget?>(null)
    var menuOpen by mutableStateOf(false)
    var showRefreshDetails by mutableStateOf(false)
    var refreshDetails by mutableStateOf<String?>(null)
    var automaticDisclosure by mutableStateOf(false)
    var marketDisclosure by mutableStateOf(false)
    var marketRefreshing by mutableStateOf(false)
    var notifiedPriceResult by mutableStateOf<String?>(null)
    var priceRequested by mutableStateOf(false)
    var observedPriceWork by mutableStateOf(false)

    var preferences by mutableStateOf(RefreshPreferences())
    var assetPreference by mutableStateOf(AssetListPreference())
    var marketFavorites by mutableStateOf(emptySet<AssetId>())
    var generalPreferences by mutableStateOf(GeneralPreferences())
        private set
    private val navigationSave = Mutex()
    private var savedNavigation = NavigationPreferences()
    private var pendingNavigation: NavigationPreferences? = null
    private var navigationChange = 0
    var biometric by mutableStateOf(host.biometricUnlock())
    var lockDelay by mutableStateOf(host.lockDelayMillis)
    var hasCoingeckoKey by mutableStateOf(false)
    var hasHeliusKey by mutableStateOf(false)
    var hasAlchemyKey by mutableStateOf(false)
    var hasOneInchKey by mutableStateOf(false)
    var hasEtherscanKey by mutableStateOf(false)

    val hostRevision by hostRevisionState
    val syncStatus by syncStatusState
    val pricePhase by pricePhaseState

    val snapshot: PortfolioSnapshot? get() = presenter.state.snapshot
    val snapshotFilter: ActivityFilter get() = presenter.state.snapshotFilter
    val busy: Boolean get() = presenter.state.busy
    val chart: List<HistoryPoint> get() = if (presenter.state.chartCurrency == snapshot?.currency) presenter.state.chart else emptyList()

    var page by presenter.field({ it.page }) { presenter.dispatch(ProductEvent.Navigate(it)) }
    var revision by presenter.field({ it.revision }) { presenter.update { copy(revision = it) } }
    var search by presenter.field({ it.search }) { presenter.dispatch(ProductEvent.Search(it)) }
    var kind by presenter.field({ it.kind }) { presenter.dispatch(ProductEvent.Kind(it)) }
    var activityStatus by presenter.field({ it.activityStatus }) { presenter.dispatch(ProductEvent.Status(it)) }
    var activityNetwork by presenter.field({ it.activityNetwork }) { presenter.dispatch(ProductEvent.Network(it)) }
    var offset by presenter.field({ it.offset }) { presenter.dispatch(ProductEvent.Offset(it)) }
    var selectedAccount by presenter.field({ it.selectedAccount }) { presenter.dispatch(ProductEvent.Account(it)) }
    var selectedPortfolio by presenter.field({ it.selectedPortfolio }) { presenter.dispatch(ProductEvent.Portfolio(it)) }
    var sourceDraftEndpoint by presenter.field({ it.sourceDraftEndpoint }) { presenter.update { copy(sourceDraftEndpoint = it) } }
    var sourceDraftConsent by presenter.field({ it.sourceDraftConsent }) { presenter.update { copy(sourceDraftConsent = it) } }
    var selectedActivity by presenter.field({ it.selectedActivity }) { presenter.update { copy(selectedActivity = it) } }
    var addressWallet by presenter.field({ it.addressWallet }) { presenter.update { copy(addressWallet = it) } }
    var removeAccount by presenter.field({ it.removeAccount }) { presenter.update { copy(removeAccount = it) } }
    var period by presenter.field({ it.period }) { presenter.dispatch(ProductEvent.Period(it)) }
    var dialog by presenter.field({ it.dialog?.key }) { presenter.dispatch(ProductEvent.Dialog(ProductDialog.fromKey(it))) }
    var selectedAsset by presenter.field({ state ->
        state.snapshot?.valuations?.find { it.asset == state.detailAsset }
            ?: state.snapshot
                ?.marketCoins
                ?.find { it.asset == state.detailAsset }
                ?.detailValuation()
            // A coin opened from the CoinGecko lists is not in the snapshot; it stays open across reloads.
            ?: state.selectedAsset?.takeIf { it.asset == state.detailAsset && it.price?.id?.startsWith("coingecko:") == true }
            ?: if (state.snapshot == null || state.snapshotFilter.portfolio != state.requestedFilter().portfolio) {
                state.selectedAsset
            } else {
                null
            }
    }) { asset -> presenter.update { copy(selectedAsset = asset, detailAsset = asset?.asset) } }

    // Drafts are scoped to their starting context, so an entry opened from one coin never reuses another coin's draft.
    val modelDraftScope: String get() = modelEditingId ?: "manual-draft:${manualAsset?.value.orEmpty()}"

    val modalOpen: Boolean
        get() =
            dialog != null ||
                modelAdd ||
                connectChooser ||
                exchangeChooser ||
                modelConnect ||
                modelSolanaConnect ||
                modelEvmConnect ||
                exchangeConnect != null ||
                csvImport ||
                modelHistory ||
                selectedActivity != null ||
                addressWallet != null ||
                removeAccount != null ||
                sourceScanTarget != null ||
                showRefreshDetails

    fun notify(message: String?) {
        message?.let(presenter::notify)
    }

    fun execute(
        success: String = "Saved on this device",
        action: () -> Unit,
    ) = presenter.execute(success, action)

    fun changeAutomaticRefresh(enabled: Boolean) {
        preferences = preferences.copy(automaticRefresh = enabled)
        execute("Refresh settings saved") { applyAutomaticRefresh(app, host, enabled) }
    }

    fun onAutomaticSwitch(enabled: Boolean) {
        if (enabled) automaticDisclosure = true else changeAutomaticRefresh(false)
    }

    fun saveGeneral(updated: GeneralPreferences) {
        val previous = generalPreferences
        generalPreferences = updated.copy(navigation = previous.navigation)
        execute("Settings saved") {
            if (updated.landing != previous.landing) app.settings.setLandingPage(updated.landing)
            if (updated.secondaryCurrency != previous.secondaryCurrency) app.settings.setSecondaryCurrency(updated.secondaryCurrency)
            if (updated.showPortfolioChart != previous.showPortfolioChart) app.settings.setShowPortfolioChart(updated.showPortfolioChart)
            if (updated.zeroBasisRewards != previous.zeroBasisRewards) app.settings.setZeroBasisRewards(updated.zeroBasisRewards)
            if (updated.costBasisMethod != previous.costBasisMethod) app.settings.setCostBasisMethod(updated.costBasisMethod)
            if (updated.deviceName != previous.deviceName) app.settings.setDeviceName(updated.deviceName)
            if (updated.hideAmounts != previous.hideAmounts) app.settings.setHideAmounts(updated.hideAmounts)
            if (updated.candleCharts != previous.candleCharts) app.settings.setCandleCharts(updated.candleCharts)
        }
        // A new secondary currency needs its own Bitcoin price; fetch it now when automatic prices are allowed.
        if (updated.secondaryCurrency != null && updated.secondaryCurrency != previous.secondaryCurrency && preferences.automaticRefresh) {
            refreshPrices()
        }
    }

    suspend fun reloadGeneralPreferences() {
        val mayReadNavigation = pendingNavigation == null
        val change = navigationChange
        val stored = withContext(host.dispatcher) { app.settings.general() }
        if (mayReadNavigation && change == navigationChange) savedNavigation = stored.navigation
        generalPreferences = stored.copy(navigation = pendingNavigation ?: savedNavigation)
    }

    fun saveNavigation(update: (NavigationPreferences) -> NavigationPreferences) {
        val updated = update(generalPreferences.navigation)
        if (updated == generalPreferences.navigation) return
        navigationChange++
        pendingNavigation = updated
        generalPreferences = generalPreferences.copy(navigation = updated)
        scope.launch {
            navigationSave.withLock {
                // Serialize rapid edits and skip intermediate values that never need to reach disk.
                if (pendingNavigation != updated) return@withLock
                try {
                    withContext(host.dispatcher) { app.settings.setNavigation(updated) }
                    savedNavigation = updated
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    presenter.notify("Could not save navigation on this device.")
                }
                if (pendingNavigation == updated) {
                    pendingNavigation = null
                    generalPreferences = generalPreferences.copy(navigation = savedNavigation)
                }
            }
        }
    }

    fun saveAssetPreference(preference: AssetListPreference) =
        execute("Asset display saved") {
            app.settings.setAssetList(preference)
            assetPreference = preference
        }

    /** Asks for consent the first time; [quiet] refreshes report nothing unless they fail. */
    fun refreshMarkets(
        maxAgeMillis: Long = 60_000L,
        quiet: Boolean = false,
    ) {
        if (marketRefreshing) return
        marketRefreshing = true
        scope.launch {
            val consent = runCatching { withContext(host.dispatcher) { app.market.consent() } }.getOrDefault(false)
            if (!consent) {
                marketRefreshing = false
                if (!quiet) marketDisclosure = true
                return@launch
            }
            host.refreshMarkets(maxAgeMillis) { msg ->
                marketRefreshing = false
                // Success messages start with "Market data"; a quiet refresh reports only problems.
                if (!quiet || !msg.startsWith("Market data")) presenter.notify(msg)
            }
        }
    }

    /** Without price consent this opens price setup, unless [promptForConsent] is false. */
    fun refreshPrices(promptForConsent: Boolean = true) {
        if (priceRequested || pricePhase != PriceRefreshPhase.IDLE) return
        priceRequested = true
        scope.launch {
            val consent = withContext(host.dispatcher) { app.prices.automaticConsent() }
            if (!promptForConsent && !consent) {
                priceRequested = false
                return@launch
            }
            if (!consent) {
                priceRequested = false
                dialog = "price"
                return@launch
            }
            notifiedPriceResult = null
            host.refreshAutomaticPrices { result ->
                refreshDetails = result
                if (host.priceRefreshStatus.value == PriceRefreshPhase.IDLE && !result.startsWith("Price refresh queued")) {
                    priceRequested = false
                    presenter.notify(result)
                }
            }
        }
    }

    fun showPriceRefreshDetails(fallback: String) {
        showRefreshDetails = true
        scope.launch {
            refreshDetails =
                withContext(host.dispatcher) { app.prices.automaticStatus()?.let(::readableTimes) } ?: fallback
        }
    }

    fun returnFromAdvanced() {
        advancedMode = false
        if (advancedOrigin.size >= 10) {
            val saved = advancedOrigin
            presenter.update {
                val restored =
                    copy(
                        page = Page.valueOf(saved[0]),
                        detailAsset = saved[1].takeIf(String::isNotEmpty)?.let(::AssetId),
                        selectedAsset = null,
                        selectedPortfolio =
                            if (saved.size > 10) saved[10].takeIf(String::isNotEmpty)?.let(::PortfolioId) else selectedPortfolio,
                    )
                if (saved[9] != "true") {
                    restored
                } else {
                    restored.copy(
                        search = saved[2],
                        kind = saved[3].takeIf(String::isNotEmpty)?.let(ActivityKind::valueOf),
                        activityStatus = saved[4].takeIf(String::isNotEmpty)?.let(ActivityStatus::valueOf),
                        activityNetwork = saved[5].ifEmpty { null },
                        selectedAccount = saved[6].takeIf(String::isNotEmpty)?.let(::AccountId),
                        offset = saved[7].toInt(),
                        activityAsset = saved[8].takeIf(String::isNotEmpty)?.let(::AssetId),
                    )
                }
            }
            advancedOrigin = emptyList()
        } else {
            page = Page.OVERVIEW
        }
    }

    var accountDetailsBack: (() -> Unit)? = null
    var historicalBack by mutableStateOf<(() -> Unit)?>(null)

    fun goBack() {
        historicalBack?.let { close ->
            close()
            return
        }
        accountDetailsBack?.let { close ->
            close()
            return
        }
        when {
            advancedMode -> returnFromAdvanced()
            selectedAsset != null -> selectedAsset = null
            // Back from a Settings section returns to the Settings list, like the top bar's back.
            page == Page.SETTINGS && settingsSection.value.isNotEmpty() ->
                settingsSection.value = settingsParentSection(settingsSection.value)
            openedFromMore -> {
                openedFromMore = false
                settingsSection.value = ""
                page = Page.SETTINGS
            }
            page == Page.ACCOUNTS || page == Page.SETTINGS -> {
                advancedMode = page == Page.SETTINGS && settingsFromTools.isNotEmpty()
                if (advancedMode) settingsSection.value = settingsFromTools[1]
                page = Page.valueOf(if (advancedMode) settingsFromTools[0] else modelReturnPage)
                settingsFromTools = emptyList()
            }
        }
    }
}

@Composable
internal fun rememberProductShellState(
    app: PortfolioApplication,
    host: PlatformActions,
    presenter: ProductPresenter,
    scope: CoroutineScope,
): ProductShellState {
    val snackbar = remember { SnackbarHostState() }
    val modelWorkspaceState = rememberSaveableStateHolder()
    val modelDraftState = rememberSaveableStateHolder()
    val sourceFlowState = rememberSaveableStateHolder()
    val advancedMode = rememberSaveable { mutableStateOf(false) }
    val connectChooser = rememberSaveable { mutableStateOf(false) }
    val exchangeChooser = rememberSaveable { mutableStateOf(false) }
    val modelConnect = rememberSaveable { mutableStateOf(false) }
    val modelSolanaConnect = rememberSaveable { mutableStateOf(false) }
    val modelEvmConnect = rememberSaveable { mutableStateOf(false) }
    val exchangeConnect = rememberSaveable { mutableStateOf<String?>(null) }
    val modelHistory = rememberSaveable { mutableStateOf(false) }
    val modelAdd = rememberSaveable { mutableStateOf(false) }
    val csvImport = rememberSaveable { mutableStateOf(false) }
    val modelEditingId = rememberSaveable { mutableStateOf<String?>(null) }
    val modelManual = rememberSaveable { mutableStateOf(false) }
    val modelReturnPage = rememberSaveable { mutableStateOf(Page.OVERVIEW.name) }
    val openedFromMore = rememberSaveable { mutableStateOf(false) }
    val advancedOrigin = rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    val settingsSection = rememberSaveable { mutableStateOf("") }
    val settingsFromTools = rememberSaveable { mutableStateOf(emptyList<String>()) }
    val hostRevisionState = host.dataRevision.collectAsState()
    val syncStatusState = host.syncStatus.collectAsState()
    val pricePhaseState = host.priceRefreshStatus.collectAsState()
    return remember(app, host, presenter) {
        ProductShellState(
            app = app,
            host = host,
            presenter = presenter,
            scope = scope,
            snackbar = snackbar,
            modelWorkspaceState = modelWorkspaceState,
            modelDraftState = modelDraftState,
            sourceFlowState = sourceFlowState,
            advancedModeState = advancedMode,
            connectChooserState = connectChooser,
            exchangeChooserState = exchangeChooser,
            modelConnectState = modelConnect,
            modelSolanaConnectState = modelSolanaConnect,
            modelEvmConnectState = modelEvmConnect,
            exchangeConnectState = exchangeConnect,
            modelHistoryState = modelHistory,
            modelAddState = modelAdd,
            csvImportState = csvImport,
            modelEditingIdState = modelEditingId,
            modelManualState = modelManual,
            modelReturnPageState = modelReturnPage,
            openedFromMoreState = openedFromMore,
            advancedOriginState = advancedOrigin,
            settingsSection = settingsSection,
            settingsFromToolsState = settingsFromTools,
            hostRevisionState = hostRevisionState,
            syncStatusState = syncStatusState,
            pricePhaseState = pricePhaseState,
        )
    }
}
