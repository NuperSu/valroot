package io.valroot.ui

import androidx.compose.foundation.isSystemInDarkTheme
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.valroot.ui.model.ModelPage
import io.valroot.ui.model.ModelShell
import io.valroot.ui.model.ModelShellState
import io.valroot.ui.model.RefreshablePage

@OptIn(ExperimentalMaterial3Api::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun ClassicLayout(
    shell: ProductShellState,
    compact: Boolean,
    appearance: AppearanceTheme,
    moreScroll: LazyListState,
    activityScroll: LazyListState,
    accountScroll: LazyListState,
    reportScroll: LazyListState,
    snackbarInset: Dp,
    setSnackbarHeight: (Int) -> Unit,
) {
    val page = shell.page
    val data =
        shell.snapshot?.takeIf {
            page !in setOf(Page.OVERVIEW, Page.REPORTS) || shell.snapshotFilter.portfolio == shell.selectedPortfolio
        }

    fun onPrimaryPage(destination: Page) {
        if (destination == Page.SETTINGS) {
            if (shell.advancedMode) {
                shell.settingsFromTools = listOf(page.name, shell.settingsSection.value)
            } else {
                shell.modelReturnPage = page.name
            }
            shell.settingsSection.value = ""
        } else {
            shell.advancedOrigin = emptyList()
        }
        shell.advancedMode = false
        shell.selectedAsset = null
        shell.page = destination
    }

    ModelShell(
        state =
            ModelShellState(
                page =
                    when (page) {
                        Page.HOME -> ModelPage.MAIN
                        Page.REPORTS -> ModelPage.INSIGHTS
                        else -> ModelPage.PORTFOLIO
                    },
                title =
                    when (page) {
                        Page.ACTIVITY -> "History"
                        Page.REPORTS -> "Accounting"
                        else -> page.label
                    },
                showBack = true,
                refreshing = shell.pricePhase == PriceRefreshPhase.RUNNING,
                refreshQueued = shell.pricePhase == PriceRefreshPhase.QUEUED,
                dark =
                    when (appearance) {
                        AppearanceTheme.DARK -> true
                        AppearanceTheme.LIGHT -> false
                        AppearanceTheme.SYSTEM -> isSystemInDarkTheme()
                    },
                pullToRefresh = false,
                scrollContent = false,
            ),
        onPage = { destination ->
            onPrimaryPage(
                when (destination) {
                    ModelPage.MAIN -> Page.HOME
                    ModelPage.PORTFOLIO -> Page.OVERVIEW
                    ModelPage.INSIGHTS -> Page.REPORTS
                },
            )
        },
        onBack = shell::returnFromAdvanced,
        onMenu = { onPrimaryPage(Page.SETTINGS) },
        onRefresh = { shell.refreshPrices(true) },
        statusContent = { SnackbarHost(shell.snackbar, Modifier.testTag("status-message").onSizeChanged { setSnackbarHeight(it.height) }) },
        toolActions = {
            Box {
                TextButton(
                    onClick = { shell.menuOpen = true },
                    modifier = Modifier.testTag("workspace-menu").semantics { contentDescription = "Open tools menu" },
                ) { RevisedIcon("menu", Modifier.size(23.dp)) }
                DropdownMenu(shell.menuOpen, { shell.menuOpen = false }) {
                    listOf(Page.ACCOUNTS, Page.SETTINGS, Page.MORE).forEach { destination ->
                        DropdownMenuItem(text = { Text(destination.label) }, onClick = {
                            shell.menuOpen = false
                            if (destination == Page.SETTINGS) onPrimaryPage(destination) else shell.page = destination
                        })
                    }
                    DropdownMenuItem(text = { Text("Refresh details") }, onClick = {
                        shell.menuOpen = false
                        shell.showPriceRefreshDetails("Refresh saved prices across portfolios.")
                    })
                }
            }
        },
    ) { _, _ ->
        val activityAccounts =
            remember(data, shell.snapshotFilter) {
                data?.let { activityAccountScope(it.ownership, shell.snapshotFilter) }.orEmpty()
            }
        RefreshablePage(
            shell.host.pullToRefresh,
            shell.pricePhase == PriceRefreshPhase.RUNNING,
            { shell.refreshPrices(true) },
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
                if (page == Page.ACCOUNTS) item { SyncBanner(shell.syncStatus, data?.sourceStatus) { shell.dialog = "sync" } }
                if (data?.sampleData == true) item { StatusPill("EXAMPLE DATA · stored only on this device", false) }
                if (data == null) {
                    item { EmptyCard("Opening your portfolio", "Your local data stays on this device.") }
                } else {
                    when (page) {
                        Page.MORE -> {
                            item {
                                Panel {
                                    Text("Advanced tools", fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
                                    listOf(Page.ACCOUNTS, Page.ACTIVITY, Page.REPORTS, Page.SETTINGS).forEach { destination ->
                                        OutlinedButton(
                                            onClick = {
                                                if (destination == Page.SETTINGS) onPrimaryPage(destination) else shell.page = destination
                                            },
                                            modifier = Modifier.fillMaxWidth().testTag("more-${destination.name}"),
                                        ) { Text(destination.label) }
                                    }
                                }
                            }
                            item { PrivacyFootnote() }
                        }
                        Page.ACTIVITY -> classicActivityItems(shell, data, compact, activityAccounts)
                        Page.ACCOUNTS -> classicAccountsItems(shell, data)
                        Page.REPORTS -> classicReportsItems(shell, data)
                        else -> Unit
                    }
                }
                item { Spacer(Modifier.height(12.dp)) }
            }
        }
    }
}
