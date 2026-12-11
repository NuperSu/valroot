package io.valroot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.valroot.core.application.ActivityFilter
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.ledger.ActivityStatus
import io.valroot.core.model.AccountId
import io.valroot.core.model.PortfolioId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.TrackingTarget
import io.valroot.core.reconcile.EffectiveActivity

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun ClassicLayout(
    page: Page,
    setPage: (Page) -> Unit,
    onPrimaryPage: (Page) -> Unit,
    selectedPortfolio: PortfolioId?,
    search: String,
    kind: ActivityKind?,
    offset: Int,
    activityStatus: ActivityStatus?,
    activityNetwork: String?,
    selectedAccount: AccountId?,
    setDialog: (String?) -> Unit,
    menuOpen: Boolean,
    setMenuOpen: (Boolean) -> Unit,
    setSnackbarHeight: (Int) -> Unit,
    revision: Int,
    app: PortfolioApplication,
    host: PlatformActions,
    presenter: ProductPresenter,
    data: PortfolioSnapshot?,
    snapshotFilter: ActivityFilter,
    compact: Boolean,
    moreScroll: LazyListState,
    activityScroll: LazyListState,
    accountScroll: LazyListState,
    reportScroll: LazyListState,
    syncStatus: SyncStatus,
    pricePhase: PriceRefreshPhase,
    busy: Boolean,
    snackbar: SnackbarHostState,
    snackbarInset: Dp,
    appearance: AppearanceTheme,
    execute: (String, () -> Unit) -> Unit,
    refreshPrices: (Boolean) -> Unit,
    showPriceRefreshDetails: (String) -> Unit,
    onReturnFromAdvanced: () -> Unit,
    hostRevision: Long,
    setSelectedPortfolio: (PortfolioId?) -> Unit,
    setMessage: (String?) -> Unit,
    onRevision: () -> Unit,
    setSearch: (String) -> Unit,
    setKind: (ActivityKind?) -> Unit,
    updateOffset: ((Int) -> Int) -> Unit,
    setActivityStatus: (ActivityStatus?) -> Unit,
    setActivityNetwork: (String?) -> Unit,
    setSelectedAccount: (AccountId?) -> Unit,
    setSelectedActivity: (EffectiveActivity?) -> Unit,
    setRemoveAccount: (Account?) -> Unit,
    setAddressWallet: (TrackingTarget?) -> Unit,
    setSourceScanTarget: (TrackingTarget?) -> Unit,
) {
    io.valroot.ui.model.ModelShell(
        state =
            io.valroot.ui.model.ModelShellState(
                page =
                    when (page) {
                        Page.HOME -> io.valroot.ui.model.ModelPage.MAIN
                        Page.REPORTS -> io.valroot.ui.model.ModelPage.INSIGHTS
                        else -> io.valroot.ui.model.ModelPage.PORTFOLIO
                    },
                title =
                    if (page == Page.ACTIVITY) {
                        "History"
                    } else if (page == Page.REPORTS) {
                        "Accounting"
                    } else {
                        page.label
                    },
                showBack = true,
                refreshing = pricePhase == PriceRefreshPhase.RUNNING,
                refreshQueued = pricePhase == PriceRefreshPhase.QUEUED,
                dark =
                    when (appearance) {
                        AppearanceTheme.DARK -> true
                        AppearanceTheme.LIGHT -> false
                        AppearanceTheme.SYSTEM -> androidx.compose.foundation.isSystemInDarkTheme()
                    },
                pullToRefresh = false,
                scrollContent = false,
            ),
        onPage = { destination ->
            onPrimaryPage(
                when (destination) {
                    io.valroot.ui.model.ModelPage.MAIN -> Page.HOME
                    io.valroot.ui.model.ModelPage.PORTFOLIO -> Page.OVERVIEW
                    io.valroot.ui.model.ModelPage.INSIGHTS -> Page.REPORTS
                },
            )
        },
        onBack = onReturnFromAdvanced,
        onMenu = { onPrimaryPage(Page.SETTINGS) },
        onRefresh = { refreshPrices(true) },
        statusContent = { SnackbarHost(snackbar, Modifier.testTag("status-message").onSizeChanged { setSnackbarHeight(it.height) }) },
        toolActions = {
            Box {
                TextButton(
                    onClick = { setMenuOpen(true) },
                    modifier = Modifier.testTag("workspace-menu").semantics { contentDescription = "Open tools menu" },
                ) { RevisedIcon("menu", Modifier.size(23.dp)) }
                DropdownMenu(menuOpen, { setMenuOpen(false) }) {
                    listOf(Page.ACCOUNTS, Page.SETTINGS, Page.MORE).forEach { destination ->
                        DropdownMenuItem(text = { Text(destination.label) }, onClick = {
                            setMenuOpen(false)
                            if (destination == Page.SETTINGS) onPrimaryPage(destination) else setPage(destination)
                        })
                    }
                    DropdownMenuItem(text = { Text("Refresh details") }, onClick = {
                        setMenuOpen(false)
                        showPriceRefreshDetails("Refresh saved prices across portfolios.")
                    })
                }
            }
        },
    ) { _, _ ->
        val activityAccounts =
            remember(data, snapshotFilter) {
                data?.let { activityAccountScope(it.ownership, snapshotFilter) }.orEmpty()
            }
        io.valroot.ui.model.RefreshablePage(
            host.pullToRefresh,
            pricePhase == PriceRefreshPhase.RUNNING,
            { refreshPrices(true) },
            Modifier,
        ) {
            LazyColumn(
                Modifier
                    .fillMaxSize()
                    .padding(bottom = snackbarInset)
                    .testTag("page-content"),
                state =
                    when (page) {
                        Page.MORE -> moreScroll
                        Page.ACTIVITY -> activityScroll
                        Page.ACCOUNTS -> accountScroll
                        Page.REPORTS -> reportScroll
                        else -> activityScroll
                    },
                contentPadding =
                    PaddingValues(
                        horizontal = if (compact) ValrootSpacing.compactGutter else ValrootSpacing.wideGutter,
                        vertical = if (compact) 20.dp else 28.dp,
                    ),
                verticalArrangement = Arrangement.spacedBy(22.dp),
            ) {
                if (page == Page.ACCOUNTS) item { SyncBanner(syncStatus, data?.sourceStatus) { setDialog("sync") } }
                if (data?.sampleData == true) item { StatusPill("EXAMPLE DATA · stored only on this device", false) }
                if (data == null) {
                    item { EmptyCard("Opening your portfolio", "Your local data stays on this device.") }
                } else {
                    when (page) {
                        Page.MORE -> {
                            item {
                                Panel {
                                    Text("Advanced tools", fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
                                    val destinations = listOf(Page.ACCOUNTS, Page.ACTIVITY, Page.REPORTS, Page.SETTINGS)
                                    destinations.forEach { destination ->
                                        OutlinedButton(
                                            onClick = {
                                                if (destination == Page.SETTINGS) onPrimaryPage(destination) else setPage(destination)
                                            },
                                            modifier = Modifier.fillMaxWidth().testTag("more-${destination.name}"),
                                        ) {
                                            Text(destination.label)
                                        }
                                    }
                                }
                            }
                            item { PrivacyFootnote() }
                        }
                        Page.ACTIVITY ->
                            classicActivityItems(
                                search = search,
                                setSearch = setSearch,
                                kind = kind,
                                setKind = setKind,
                                offset = offset,
                                updateOffset = updateOffset,
                                activityStatus = activityStatus,
                                setActivityStatus = setActivityStatus,
                                activityNetwork = activityNetwork,
                                setActivityNetwork = setActivityNetwork,
                                selectedAccount = selectedAccount,
                                setSelectedAccount = setSelectedAccount,
                                setSelectedActivity = setSelectedActivity,
                                setDialog = setDialog,
                                data = data,
                                compact = compact,
                                presenter = presenter,
                                snapshotFilter = snapshotFilter,
                                activityAccounts = activityAccounts,
                            )
                        Page.ACCOUNTS ->
                            classicAccountsItems(
                                setDialog = setDialog,
                                setMessage = setMessage,
                                setRemoveAccount = setRemoveAccount,
                                setAddressWallet = setAddressWallet,
                                setSourceScanTarget = setSourceScanTarget,
                                onRevision = onRevision,
                                app = app,
                                host = host,
                                data = data,
                                busy = busy,
                                syncStatus = syncStatus,
                                execute = execute,
                            )
                        Page.REPORTS ->
                            classicReportsItems(
                                selectedPortfolio = selectedPortfolio,
                                setSelectedPortfolio = setSelectedPortfolio,
                                setDialog = setDialog,
                                setMessage = setMessage,
                                revision = revision,
                                onRevision = onRevision,
                                app = app,
                                host = host,
                                data = data,
                                hostRevision = hostRevision,
                                onActivity = setSelectedActivity,
                                execute = execute,
                            )
                        else -> Unit
                    }
                }
                item { Spacer(Modifier.height(12.dp)) }
            }
        }
    }
}
