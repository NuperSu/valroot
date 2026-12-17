package io.valroot.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.backhandler.BackHandler
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.model.ActivityId
import io.valroot.core.sources.SourceWorkflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ValrootApp(
    application: PortfolioApplication,
    platform: PlatformActions,
    locked: Boolean = false,
) {
    // The host's saved key avoids a database read on the UI thread, where it could wait behind background work.
    var appearance by remember(application) { mutableStateOf(AppearanceTheme.fromKey(platform.savedThemeKey ?: "dark")) }
    val preferenceRevision by platform.dataRevision.collectAsState()
    LaunchedEffect(application, preferenceRevision) {
        platform.loadOrNull { application.settings.theme() }?.let { appearance = AppearanceTheme.fromKey(it) }
    }
    val dark = appearance == AppearanceTheme.DARK || (appearance == AppearanceTheme.SYSTEM && isSystemInDarkTheme())
    LaunchedEffect(appearance, dark) { platform.appearanceChanged(appearance.key, dark) }
    // Preserve saveable screen state when the host reopens the database during activity recreation.
    val workspaceKey = rememberSaveable(application) { uniqueId("workspace") }
    ValrootTheme(appearance) {
        Surface(Modifier.fillMaxSize(), color = Paper) {
            // Saveable navigation and drafts survive a lock cycle; disposing the product removes its dialogs and input.
            val workspaceState = rememberSaveableStateHolder()
            val notices = remember { Channel<String>(Channel.UNLIMITED) }
            if (locked) {
                if (!StartupPending(ready = true)) LockScreen(platform)
            } else {
                workspaceState.SaveableStateProvider(workspaceKey) {
                    CompositionLocalProvider(LocalLastingNotices provides notices) {
                        OnboardingProduct(application, platform, appearance) { selected -> appearance = selected }
                    }
                    BackupWorkDialog(platform)
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun Product(
    app: PortfolioApplication,
    host: PlatformActions,
    appearance: AppearanceTheme,
    onAppearance: (AppearanceTheme) -> Unit,
    onSetup: (Boolean) -> Unit,
    setupError: String?,
    initialWorkflow: SourceWorkflow?,
    onWorkflowOpened: () -> Unit,
    onLocalDataChanged: () -> Unit,
    openPortfolio: Boolean = false,
    onPortfolioOpened: () -> Unit = {},
    initialAdd: Boolean = false,
    onAddOpened: () -> Unit = {},
    initialRestore: Boolean = false,
    onRestoreOpened: () -> Unit = {},
) {
    val presenter = rememberProductPresenter(app, host)
    val scope = rememberCoroutineScope()
    val shell = rememberProductShellState(app, host, presenter, scope)
    val hostRevision = shell.hostRevision
    val pricePhase = shell.pricePhase

    LaunchedEffect(shell.modelEditingId) {
        shell.modelEditingDraft =
            shell.modelEditingId?.let { id ->
                withContext(host.dispatcher) { app.transactions.draftForEditing(ActivityId(id)) }
            }
    }
    LaunchedEffect(app, host, hostRevision) {
        shell.preferences = withContext(host.dispatcher) { host.refreshPreferences() }
    }
    var preferencesReady by remember(app) { mutableStateOf(false) }
    LaunchedEffect(app, hostRevision, shell.revision) {
        shell.assetPreference = withContext(host.dispatcher) { app.settings.assetList() }
        shell.marketFavorites = withContext(host.dispatcher) { app.market.favorites() }
        shell.generalPreferences = withContext(host.dispatcher) { app.settings.general() }
        preferencesReady = true
        shell.biometric = host.biometricUnlock()
    }
    // Keys can also be saved from Connect Wallet dialogs, so their status is read again on every page change.
    LaunchedEffect(app, hostRevision, shell.revision, shell.page) {
        shell.hasCoingeckoKey = withContext(host.dispatcher) { app.market.coingeckoApiKey() != null }
        shell.hasHeliusKey = withContext(host.dispatcher) { app.solana.heliusApiKey() != null }
        shell.hasAlchemyKey = withContext(host.dispatcher) { app.evm.alchemyApiKey() != null }
        shell.hasOneInchKey = withContext(host.dispatcher) { app.evm.oneInchApiKey() != null }
        shell.hasEtherscanKey = withContext(host.dispatcher) { app.evm.etherscanApiKey() != null }
    }
    val landingReady = ApplyLandingPage(app, host, shell.page, { shell.page = it }, openPortfolio, onPortfolioOpened)
    val ready = presenter.state.snapshot != null && preferencesReady && landingReady
    if (StartupPending(ready || presenter.initialSnapshotFailed)) return
    LaunchedEffect(shell.revision) {
        if (shell.revision != 0) onLocalDataChanged()
        // Workflow dialogs change automatic refresh through the same action, so cached preferences reload after each change.
        shell.preferences = withContext(host.dispatcher) { host.refreshPreferences() }
    }
    LaunchedEffect(shell.selectedActivity?.activity?.id) {
        shell.selectedManualDraft = null
        shell.selectedManualCanEdit = false
        shell.selectedActivity?.takeIf { it.original.manual }?.let { item ->
            val (draft, overlay) =
                withContext(host.dispatcher) {
                    app.transactions.draft(item.activity.id) to app.transactions.overlay(item.activity.id)
                }
            shell.selectedManualDraft = draft
            shell.selectedManualCanEdit = draft != null && (overlay == null || overlay.amounts.isEmpty() && overlay.kind == null)
        }
    }
    val openedBackup by host.openedBackup.collectAsState()
    LaunchedEffect(openedBackup) { if (openedBackup != null) shell.dialog = ProductDialog.RESTORE.key }
    LaunchedEffect(initialWorkflow) {
        initialWorkflow?.let {
            shell.dialog = it.productDialog().key
            onWorkflowOpened()
        }
    }
    LaunchedEffect(pricePhase) {
        if (pricePhase != PriceRefreshPhase.IDLE) shell.observedPriceWork = true
        if (pricePhase == PriceRefreshPhase.IDLE && shell.observedPriceWork) {
            shell.observedPriceWork = false
            shell.priceRequested = false
            val result = withContext(host.dispatcher) { app.prices.automaticStatus()?.let(::readableTimes) }
            shell.refreshDetails = result ?: "Price refresh finished. Saved values remain available."
            if (result != shell.notifiedPriceResult || result == null) {
                presenter.notify(
                    if (result?.startsWith("Last refresh succeeded") == true) {
                        "Prices refreshed"
                    } else {
                        "Price refresh finished · see refresh details"
                    },
                )
                shell.notifiedPriceResult = result
            }
        }
    }
    LaunchedEffect(hostRevision) {
        if (shell.priceRequested && pricePhase != PriceRefreshPhase.IDLE) {
            val result = withContext(host.dispatcher) { app.prices.automaticStatus()?.let(::readableTimes) }
            if (result != null &&
                result != shell.notifiedPriceResult &&
                (result.startsWith("Some price requests failed") || result.contains("rate limiting"))
            ) {
                shell.refreshDetails = result
                shell.notifiedPriceResult = result
                presenter.notify("Price refresh delayed · saved prices retained. See refresh details.")
            }
        }
    }
    val lastingNotices = LocalLastingNotices.current
    LaunchedEffect(presenter, shell.snackbar) {
        launch { lastingNotices?.receiveAsFlow()?.collect { shell.snackbar.showSnackbar(it) } }
        presenter.messages.collect { shell.snackbar.showSnackbar(it) }
    }
    if (shell.marketDisclosure) {
        AlertDialog(
            onDismissRequest = { shell.marketDisclosure = false },
            title = { Text("Load market data from CoinGecko?") },
            text = {
                Text(
                    "Main shows the top 250 coins by market cap, trending coins and daily movers from CoinGecko, with their " +
                        "logos. CoinGecko receives your display currency and IP address; no wallet data is sent. " +
                        "US dollar prices of coins on EVM chains come from DefiLlama, which receives those coins and " +
                        "your IP address. " +
                        "Without an API key, CoinGecko allows a few requests per minute; you can add a free key in " +
                        "Settings › Provider access.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        shell.marketDisclosure = false
                        scope.launch {
                            withContext(host.dispatcher) { applyMarketDataConsent(app, host, true) }
                            shell.refreshMarkets()
                        }
                    },
                    modifier = Modifier.testTag("market-consent-confirm"),
                ) { Text("Load") }
            },
            dismissButton = { TextButton(onClick = { shell.marketDisclosure = false }) { Text("Cancel") } },
        )
    }
    if (shell.automaticDisclosure) {
        AlertDialog(
            onDismissRequest = { shell.automaticDisclosure = false },
            title = { Text("Turn on automatic refresh?") },
            text = {
                Text(
                    "Valroot will refresh prices and wallet history on a schedule using the sources you’ve allowed. " +
                        "To choose price providers, open Settings › General › Prices and price sources.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        shell.automaticDisclosure = false
                        shell.changeAutomaticRefresh(true)
                    },
                    modifier = Modifier.testTag("automatic-refresh-confirm"),
                ) { Text("Turn on") }
            },
            dismissButton = { TextButton(onClick = { shell.automaticDisclosure = false }) { Text("Cancel") } },
        )
    }
    LaunchedEffect(initialRestore) {
        if (initialRestore) {
            shell.dialog = ProductDialog.RESTORE.key
            onRestoreOpened()
        }
    }
    LaunchedEffect(shell.dialog, initialAdd) {
        val manual = shell.dialog == ProductDialog.ACTIVITY.key
        if (shell.dialog == "add" || initialAdd || manual) {
            if (shell.dialog == "add" || manual) shell.dialog = null
            shell.manualAsset = null
            shell.modelEditingId = null
            shell.modelManual = manual
            shell.modelAdd = true
            if (initialAdd) onAddOpened()
        }
    }

    val moreScroll = rememberLazyListState()
    val activityScroll = rememberLazyListState()
    val accountScroll = rememberLazyListState()
    val reportScroll = rememberLazyListState()
    var snackbarHeight by remember { mutableIntStateOf(0) }
    val snackbarInset =
        with(LocalDensity.current) { snackbarHeight.toDp() } +
            if (snackbarHeight > 0) {
                // The advanced tools' overview keeps a floating add button; the main screens put add in the top bar.
                if (shell.advancedMode && shell.page == Page.OVERVIEW) 88.dp else 16.dp
            } else {
                0.dp
            }
    val modelMode =
        !shell.advancedMode && shell.page in setOf(Page.HOME, Page.OVERVIEW, Page.ACTIVITY, Page.REPORTS, Page.ACCOUNTS, Page.SETTINGS)
    LaunchedEffect(shell.page, shell.advancedMode) {
        if (shell.page != Page.SETTINGS && !shell.advancedMode) shell.settingsSection.value = ""
    }
    val canGoBack = shell.advancedMode || shell.selectedAsset != null || shell.page == Page.ACCOUNTS || shell.page == Page.SETTINGS
    BackHandler(enabled = canGoBack && !shell.modalOpen, onBack = shell::goBack)
    val workspaceUiState = rememberSaveableStateHolder()
    CompositionLocalProvider(LocalAmountsHidden provides shell.generalPreferences.hideAmounts) {
        BoxWithConstraints(
            Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).onPreviewKeyEvent { event ->
                if (canGoBack && !shell.modalOpen && event.key == Key.Escape && event.type == KeyEventType.KeyUp) {
                    shell.goBack()
                    true
                } else {
                    false
                }
            },
        ) {
            val compact = maxWidth < 700.dp
            ProductDialogs(shell) {
                workspaceUiState.SaveableStateProvider("work-area") {
                    if (modelMode) {
                        ModelLayout(shell, appearance, onAppearance, onSetup)
                    } else {
                        ClassicLayout(
                            shell = shell,
                            compact = compact,
                            appearance = appearance,
                            moreScroll = moreScroll,
                            activityScroll = activityScroll,
                            accountScroll = accountScroll,
                            reportScroll = reportScroll,
                            snackbarInset = snackbarInset,
                            setSnackbarHeight = { snackbarHeight = it },
                        )
                    }
                }
            }
        }
    }
}
