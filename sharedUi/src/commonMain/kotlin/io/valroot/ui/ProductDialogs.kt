package io.valroot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.market.AssetMetadata
import io.valroot.core.model.AssetId
import kotlin.time.Instant

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProductDialogs(
    shell: ProductShellState,
    workspace: @Composable () -> Unit,
) {
    val app = shell.app
    val host = shell.host
    val snapshot = shell.snapshot
    // Whether the open CSV import was chosen from Add, so closing it returns there.
    var csvFromAdd by rememberSaveable { mutableStateOf(false) }
    var exchangeImportFromAdd by rememberSaveable { mutableStateOf(false) }
    var chooserFromAdd by rememberSaveable { mutableStateOf(false) }
    var connectionParent by rememberSaveable { mutableStateOf<String?>(null) }

    fun returnToAccountChooser() {
        when (connectionParent) {
            "wallet" -> shell.connectChooser = true
            "exchange" -> shell.exchangeChooser = true
        }
        connectionParent = null
    }

    fun finishAccountConnection() {
        chooserFromAdd = false
        connectionParent = null
    }

    val selectedActivity = shell.selectedActivity
    val accountFlow =
        snapshot != null &&
            (
                shell.connectChooser ||
                    shell.exchangeChooser ||
                    shell.modelConnect ||
                    shell.modelEvmConnect ||
                    shell.modelSolanaConnect ||
                    shell.exchangeConnect != null
            )
    val importFlow = shell.csvImport || (snapshot != null && shell.dialog == "exchange-import")
    val foreground = selectedActivity != null || shell.modelAdd || accountFlow || importFlow
    if (selectedActivity != null && snapshot != null) {
        val item = selectedActivity
        val amountsHidden = LocalAmountsHidden.current
        // Coins no longer held still need a symbol and decimals to show their amounts.
        var activityMetadata by remember(item.activity.id) { mutableStateOf(emptyMap<AssetId, AssetMetadata>()) }
        LaunchedEffect(item.activity.id) {
            host.loadOrNull { app.assets.metadata(item.activity.movements.map { it.amount.assetId }) }?.let { activityMetadata = it }
        }
        ActivityDialog(
            item,
            snapshot,
            {
                if (item.original.manual) {
                    shell.selectedManualDraft?.let { draft ->
                        val executionTime = Instant.fromEpochMilliseconds(draft.atMillis)
                        Text("${draft.type.name} · ${draft.asset.value}/${draft.quote.value} · $executionTime")
                        draft.unitPrice?.takeUnless { amountsHidden }?.let {
                            Text(
                                "Execution / acquisition evidence: ${quotePrice(it, draft.quote)} per unit",
                            )
                        }
                        draft.feeUnitPrice?.takeUnless { amountsHidden }?.let {
                            Text("Fee conversion evidence: ${quotePrice(it, draft.quote)} per ${draft.feeAsset?.value}")
                        }
                        Text("Fees are separate expense disposals at zero proceeds. Trade consideration excludes fees.")
                    }
                } else {
                    ActivityEvidence(app, host, item.activity.id, if (shell.page == Page.HOME) null else shell.selectedPortfolio)
                }
            },
            { shell.selectedActivity = null },
            edit =
                if (item.original.manual && shell.selectedManualCanEdit && shell.selectedManualDraft?.id == item.activity.id) {
                    {
                        shell.modelEditingId = item.activity.id.value
                        shell.modelEditingDraft = null
                        shell.modelManual = true
                        shell.modelAdd = true
                        shell.selectedActivity = null
                    }
                } else {
                    null
                },
            reverse =
                if (item.original.manual) {
                    {
                        shell.execute("Manual transaction reversed; history retained") { app.transactions.reverseManual(item.activity.id) }
                        shell.selectedActivity = null
                    }
                } else {
                    null
                },
            metadata = activityMetadata,
        ) { overlay ->
            shell.execute("Correction saved; original evidence preserved") { app.transactions.saveOverlay(overlay) }
            shell.selectedActivity = null
        }
    } else if (shell.modelAdd &&
        snapshot != null &&
        (shell.modelEditingId == null || shell.modelEditingDraft?.id?.value == shell.modelEditingId)
    ) {
        val scopeKey = shell.modelDraftScope
        shell.modelDraftState.SaveableStateProvider(scopeKey) {
            TransactionEntry(
                app,
                host,
                snapshot,
                shell.modelManual,
                shell.manualAsset,
                shell.modelEditingDraft.takeIf { shell.modelEditingId != null },
                onManual = { shell.modelManual = true },
                onClose = { shell.modelAdd = false },
                onWallet = {
                    chooserFromAdd = true
                    shell.modelAdd = false
                    shell.connectChooser = true
                },
                onExchange = {
                    chooserFromAdd = true
                    shell.modelAdd = false
                    shell.exchangeChooser = true
                },
                onImport = {
                    shell.modelAdd = false
                    csvFromAdd = true
                    shell.csvImport = true
                },
                onExchangeImport = {
                    shell.modelAdd = false
                    exchangeImportFromAdd = true
                    shell.dialog = "exchange-import"
                },
                onSaved = {
                    shell.modelAdd = false
                    shell.modelDraftState.removeState(scopeKey)
                    shell.modelEditingId = null
                    shell.modelEditingDraft = null
                    shell.execute("Transaction saved on this device") {}
                },
                inline = true,
                onAccountCreated = { shell.execute("Local account created") {} },
            )
        }
    } else if (!accountFlow && !importFlow) {
        if (foreground) {
            WorkflowScreen("Opening transaction", onBack = {
                shell.modelAdd = false
                shell.selectedActivity = null
            }) {
                Text("Loading saved transaction details…")
            }
        } else {
            workspace()
        }
    }

    CompositionLocalProvider(LocalForegroundWorkflow provides (accountFlow || importFlow)) {
        if ((shell.connectChooser || shell.exchangeChooser) && snapshot != null) {
            WalletKindDialog(
                onBitcoin = {
                    connectionParent = "wallet"
                    shell.connectChooser = false
                    shell.modelConnect = true
                },
                onSolana = {
                    connectionParent = "wallet"
                    shell.connectChooser = false
                    shell.modelSolanaConnect = true
                },
                onEvm = {
                    connectionParent = "wallet"
                    shell.connectChooser = false
                    shell.modelEvmConnect = true
                },
                onDismiss = {
                    shell.connectChooser = false
                    shell.exchangeChooser = false
                    if (chooserFromAdd) shell.modelAdd = true
                    chooserFromAdd = false
                },
                onExchange = { kind ->
                    connectionParent = if (shell.exchangeChooser) "exchange" else "wallet"
                    shell.connectChooser = false
                    shell.exchangeChooser = false
                    shell.exchangeConnect = kind.id
                },
                exchangesOnly = shell.exchangeChooser,
            )
        }
        ExchangeKind.entries
            .firstOrNull { it.id == shell.exchangeConnect && it != ExchangeKind.HYPERLIQUID }
            ?.let { kind ->
                if (snapshot != null) {
                    ExchangeConnectDialog(
                        kind,
                        app,
                        host,
                        snapshot,
                        shell.selectedPortfolio,
                        close = {
                            shell.exchangeConnect = null
                            returnToAccountChooser()
                        },
                        onSaved = {
                            finishAccountConnection()
                            shell.execute("${kind.label} account saved") {}
                        },
                        notify = shell.presenter::notify,
                    )
                }
            }
        if (shell.modelSolanaConnect && snapshot != null) {
            shell.sourceFlowState.SaveableStateProvider("solana-connect") {
                SolanaConnectDialog(
                    app,
                    host,
                    snapshot,
                    shell.selectedPortfolio,
                    close = {
                        shell.modelSolanaConnect = false
                        returnToAccountChooser()
                    },
                    onSaved = {
                        finishAccountConnection()
                        shell.sourceFlowState.removeState("solana-connect")
                        shell.execute("Solana address saved") {}
                    },
                    notify = shell.presenter::notify,
                    syncStatus = shell.syncStatus,
                )
            }
        }
        if (shell.modelEvmConnect && snapshot != null) {
            shell.sourceFlowState.SaveableStateProvider("evm-connect") {
                EvmConnectDialog(
                    app,
                    host,
                    snapshot,
                    shell.selectedPortfolio,
                    close = {
                        shell.modelEvmConnect = false
                        returnToAccountChooser()
                    },
                    onSaved = {
                        finishAccountConnection()
                        shell.sourceFlowState.removeState("evm-connect")
                        shell.execute("EVM address saved") {}
                    },
                    notify = shell.presenter::notify,
                    syncStatus = shell.syncStatus,
                )
            }
        }
        if (shell.modelConnect && snapshot != null) {
            shell.sourceFlowState.SaveableStateProvider("bitcoin-connect") {
                BitcoinConnectDialog(
                    app,
                    host,
                    snapshot,
                    shell.selectedPortfolio,
                    close = {
                        shell.modelConnect = false
                        returnToAccountChooser()
                    },
                    onSaved = {
                        finishAccountConnection()
                        shell.sourceFlowState.removeState("bitcoin-connect")
                        shell.execute("Public Bitcoin source saved") {}
                    },
                    notify = shell.presenter::notify,
                    syncStatus = shell.syncStatus,
                )
            }
        }
        if (shell.modelHistory && snapshot != null) {
            shell.sourceFlowState.SaveableStateProvider("bitcoin-history") {
                BitcoinHistoryDialog(
                    app,
                    host,
                    snapshot,
                    shell.syncStatus,
                    close = { shell.modelHistory = false },
                    onSaved = {
                        shell.sourceFlowState.removeState("bitcoin-history")
                        shell.execute("Bitcoin source settings saved") {}
                    },
                    notify = shell.presenter::notify,
                )
            }
        }
        shell.refreshDetails?.takeIf { shell.showRefreshDetails }?.let { details ->
            AlertDialog(
                onDismissRequest = { shell.showRefreshDetails = false },
                title = { Text("Price refresh") },
                text = { Text(details) },
                confirmButton = { TextButton(onClick = { shell.showRefreshDetails = false }) { Text("Close") } },
            )
        }
        if (shell.dialog == "utxo") {
            UtxoReviewDialog(app, host) { shell.dialog = null }
        }
        if (shell.dialog == "device-sync" && host.deviceSyncSupported) {
            DeviceSyncDialog(host = host, close = { shell.dialog = null }, notify = shell::notify)
        }
        if (shell.csvImport) {
            // Closing an import opened from Add returns to Add's choices, as Back does from its other steps.
            CsvImportFlow(
                app,
                host,
                onClose = {
                    shell.csvImport = false
                    if (csvFromAdd) shell.modelAdd = true
                    csvFromAdd = false
                },
                onChanged = { shell.revision++ },
            )
        }
        val openDialog = shell.dialog
        if (openDialog == "wallet" && snapshot != null) {
            WalletDialog(
                snapshot.copy(
                    sourceEndpoint = shell.sourceDraftEndpoint ?: snapshot.sourceEndpoint,
                    sourceConsent = shell.sourceDraftConsent ?: snapshot.sourceConsent,
                ),
                app,
                host,
                { shell.dialog = null },
                {
                    shell.notify(it)
                    shell.revision++
                },
                host::discoverWallet,
            )
        }
        if (openDialog != null &&
            openDialog != "wallet" &&
            openDialog != "device-sync" &&
            openDialog != "add" &&
            openDialog != ProductDialog.ACTIVITY.key &&
            snapshot != null
        ) {
            WorkflowDialog(
                openDialog,
                snapshot.copy(
                    sourceEndpoint = shell.sourceDraftEndpoint ?: snapshot.sourceEndpoint,
                    sourceConsent = shell.sourceDraftConsent ?: snapshot.sourceConsent,
                ),
                app,
                host,
                {
                    shell.dialog = null
                    if (openDialog == "exchange-import" && exchangeImportFromAdd) {
                        exchangeImportFromAdd = false
                        shell.modelAdd = true
                    }
                },
                { success, action -> shell.execute(success, action) },
                {
                    shell.notify(it)
                    shell.revision++
                },
                { endpoint, allowed ->
                    shell.sourceDraftEndpoint = endpoint
                    shell.sourceDraftConsent = allowed
                },
                initialAsset = shell.manualAsset,
            )
        }
        shell.addressWallet?.let { wallet ->
            AlertDialog(
                onDismissRequest = { shell.addressWallet = null },
                title = { Text(wallet.label) },
                text = {
                    LazyColumn(Modifier.heightIn(max = 400.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(snapshot!!.ownership.targets.filter { it.walletId == wallet.id }, key = { it.id.value }) { target ->
                            Column {
                                Text(target.label, fontWeight = FontWeight.Medium)
                                Text(target.identity.canonicalKey, fontSize = 12.sp)
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { shell.addressWallet = null }) { Text("Close") } },
            )
        }
        shell.removeAccount?.let { account ->
            AlertDialog(
                onDismissRequest = { shell.removeAccount = null },
                title = { Text("Archive ${account.label}?") },
                text = {
                    Text(
                        "The account and its subaccounts will be hidden from active portfolios and their public address " +
                            "queries will stop. Saved addresses, activity, and accounting decisions stay on this device. This does not delete the account or its history. Restore it from Archived accounts on this page.",
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            shell.execute("Account archived; saved history retained") { app.accounts.archiveAccount(account.id) }
                            shell.selectedAccount = null
                            shell.removeAccount = null
                        },
                        enabled = !shell.busy && shell.syncStatus.phase != SyncPhase.SYNCING,
                        modifier = Modifier.testTag("confirm-archive-account"),
                    ) { Text("Archive account") }
                },
                dismissButton = { TextButton(onClick = { shell.removeAccount = null }) { Text("Keep account") } },
            )
        }
        shell.sourceScanTarget?.let { target -> SourceScanDialog(app, host, target) { shell.sourceScanTarget = null } }
    }
}
