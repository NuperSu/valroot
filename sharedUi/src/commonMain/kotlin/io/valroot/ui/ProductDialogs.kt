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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.valroot.core.application.AssetValuation
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.application.TransactionDraft
import io.valroot.core.ledger.ActivityKind
import io.valroot.core.model.AccountId
import io.valroot.core.model.AssetId
import io.valroot.core.model.PortfolioId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.TrackingTarget
import io.valroot.core.reconcile.EffectiveActivity
import kotlin.time.Instant

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProductDialogs(
    page: Page,
    selectedPortfolio: PortfolioId?,
    setSelectedPortfolio: (PortfolioId?) -> Unit,
    selectedAsset: AssetValuation?,
    setSelectedAsset: (AssetValuation?) -> Unit,
    kind: ActivityKind?,
    setSelectedAccount: (AccountId?) -> Unit,
    selectedActivity: EffectiveActivity?,
    setSelectedActivity: (EffectiveActivity?) -> Unit,
    dialog: String?,
    setDialog: (String?) -> Unit,
    setMessage: (String?) -> Unit,
    removeAccount: Account?,
    setRemoveAccount: (Account?) -> Unit,
    addressWallet: TrackingTarget?,
    setAddressWallet: (TrackingTarget?) -> Unit,
    sourceScanTarget: TrackingTarget?,
    setSourceScanTarget: (TrackingTarget?) -> Unit,
    modelManual: Boolean,
    setModelManual: (Boolean) -> Unit,
    modelAdd: Boolean,
    setModelAdd: (Boolean) -> Unit,
    modelEditingId: String?,
    setModelEditingId: (String?) -> Unit,
    modelEditingDraft: TransactionDraft?,
    setModelEditingDraft: (TransactionDraft?) -> Unit,
    modelHistory: Boolean,
    setModelHistory: (Boolean) -> Unit,
    connectChooser: Boolean,
    setConnectChooser: (Boolean) -> Unit,
    exchangeChooser: Boolean,
    setExchangeChooser: (Boolean) -> Unit,
    modelConnect: Boolean,
    setModelConnect: (Boolean) -> Unit,
    modelSolanaConnect: Boolean,
    setModelSolanaConnect: (Boolean) -> Unit,
    modelEvmConnect: Boolean,
    setModelEvmConnect: (Boolean) -> Unit,
    exchangeConnect: String?,
    setExchangeConnect: (String?) -> Unit,
    csvImport: Boolean,
    setCsvImport: (Boolean) -> Unit,
    showRefreshDetails: Boolean,
    setShowRefreshDetails: (Boolean) -> Unit,
    manualAsset: AssetId?,
    setManualAsset: (AssetId?) -> Unit,
    sourceDraftEndpoint: String?,
    setSourceDraftEndpoint: (String?) -> Unit,
    sourceDraftConsent: Boolean?,
    setSourceDraftConsent: (Boolean?) -> Unit,
    refreshDetails: String?,
    selectedManualDraft: TransactionDraft?,
    selectedManualCanEdit: Boolean,
    revision: Int,
    onRevision: () -> Unit,
    app: PortfolioApplication,
    host: PlatformActions,
    presenter: ProductPresenter,
    snapshot: PortfolioSnapshot?,
    syncStatus: SyncStatus,
    busy: Boolean,
    modelMode: Boolean,
    modelDraftState: SaveableStateHolder,
    modelDraftScope: String,
    sourceFlowState: SaveableStateHolder,
    execute: (String, () -> Unit) -> Unit,
    refreshPrices: (Boolean) -> Unit,
) {
    // Whether the open CSV import was chosen from Add, so closing it returns there.
    var csvFromAdd by androidx.compose.runtime.saveable
        .rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    var exchangeImportFromAdd by androidx.compose.runtime.saveable
        .rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    if ((connectChooser || exchangeChooser) && snapshot != null) {
        WalletKindDialog(
            onBitcoin = {
                setConnectChooser(false)
                setModelConnect(true)
            },
            onSolana = {
                setConnectChooser(false)
                setModelSolanaConnect(true)
            },
            onEvm = {
                setConnectChooser(false)
                setModelEvmConnect(true)
            },
            onDismiss = {
                setConnectChooser(false)
                setExchangeChooser(false)
            },
            onExchange = { kind ->
                setConnectChooser(false)
                setExchangeChooser(false)
                setExchangeConnect(kind.id)
            },
            exchangesOnly = exchangeChooser,
        )
    }
    io.valroot.core.exchange.ExchangeKind.entries
        .firstOrNull {
            it.id == exchangeConnect &&
                it != io.valroot.core.exchange.ExchangeKind.HYPERLIQUID
        }?.let { kind ->
            if (snapshot != null) {
                ExchangeConnectDialog(
                    kind,
                    app,
                    host,
                    snapshot,
                    selectedPortfolio,
                    close = { setExchangeConnect(null) },
                    onSaved = { execute("${kind.label} account saved") {} },
                    notify = { presenter.notify(it) },
                )
            }
        }
    if (modelSolanaConnect && snapshot != null) {
        sourceFlowState.SaveableStateProvider("solana-connect") {
            SolanaConnectDialog(
                app,
                host,
                snapshot,
                selectedPortfolio,
                close = { setModelSolanaConnect(false) },
                onSaved = {
                    sourceFlowState.removeState("solana-connect")
                    execute("Solana address saved") {}
                },
                notify = { presenter.notify(it) },
                syncStatus = syncStatus,
            )
        }
    }
    if (modelEvmConnect && snapshot != null) {
        sourceFlowState.SaveableStateProvider("evm-connect") {
            EvmConnectDialog(
                app,
                host,
                snapshot,
                selectedPortfolio,
                close = { setModelEvmConnect(false) },
                onSaved = {
                    sourceFlowState.removeState("evm-connect")
                    execute("EVM address saved") {}
                },
                notify = { presenter.notify(it) },
                syncStatus = syncStatus,
            )
        }
    }
    if (modelConnect && snapshot != null) {
        sourceFlowState.SaveableStateProvider("bitcoin-connect") {
            BitcoinConnectDialog(
                app,
                host,
                snapshot,
                selectedPortfolio,
                close = { setModelConnect(false) },
                onSaved = {
                    sourceFlowState.removeState("bitcoin-connect")
                    execute("Public Bitcoin source saved") {}
                },
                notify = { presenter.notify(it) },
                syncStatus = syncStatus,
            )
        }
    }
    if (modelHistory && snapshot != null) {
        sourceFlowState.SaveableStateProvider("bitcoin-history") {
            BitcoinHistoryDialog(
                app,
                host,
                snapshot,
                syncStatus,
                close = { setModelHistory(false) },
                onSaved = {
                    sourceFlowState.removeState("bitcoin-history")
                    execute("Bitcoin source settings saved") {}
                },
                notify = { presenter.notify(it) },
            )
        }
    }
    if (modelAdd && snapshot != null && (modelEditingId == null || modelEditingDraft?.id?.value == modelEditingId)) {
        modelDraftState.SaveableStateProvider(modelDraftScope) {
            TransactionEntry(
                app,
                host,
                snapshot,
                modelManual,
                manualAsset,
                modelEditingDraft.takeIf { modelEditingId != null },
                onManual = { setModelManual(true) },
                onClose = { setModelAdd(false) },
                onWallet = {
                    setModelAdd(false)
                    setConnectChooser(true)
                },
                onExchange = {
                    setModelAdd(false)
                    setExchangeChooser(true)
                },
                onImport = {
                    setModelAdd(false)
                    csvFromAdd = true
                    setCsvImport(true)
                },
                onExchangeImport = {
                    setModelAdd(false)
                    exchangeImportFromAdd = true
                    setDialog("exchange-import")
                },
                onSaved = {
                    setModelAdd(false)
                    modelDraftState.removeState(modelDraftScope)
                    setModelEditingId(null)
                    setModelEditingDraft(null)
                    execute("Transaction saved on this device") {}
                },
                onAccountCreated = { execute("Local account created") {} },
            )
        }
    }

    if (refreshDetails != null && showRefreshDetails) {
        AlertDialog(
            onDismissRequest = { setShowRefreshDetails(false) },
            title = { Text("Price refresh") },
            text = { Text(refreshDetails) },
            confirmButton = { TextButton(onClick = { setShowRefreshDetails(false) }) { Text("Close") } },
        )
    }
    if (dialog == "utxo") {
        UtxoReviewDialog(app, host) { setDialog(null) }
    }
    if (dialog == "device-sync" && host.deviceSyncSupported) {
        DeviceSyncDialog(
            host = host,
            close = { setDialog(null) },
            notify = { setMessage(it) },
        )
    }
    if (csvImport) {
        // Closing an import opened from Add returns to Add's choices, as Back does from its other steps.
        CsvImportFlow(app, host, onClose = {
            setCsvImport(false)
            if (csvFromAdd) setModelAdd(true)
            csvFromAdd = false
        }, onChanged = { onRevision() })
    }
    if (dialog == "wallet" && snapshot != null) {
        WalletDialog(
            snapshot.copy(
                sourceEndpoint = sourceDraftEndpoint ?: snapshot.sourceEndpoint,
                sourceConsent =
                    sourceDraftConsent ?: snapshot.sourceConsent,
            ),
            app,
            host,
            { setDialog(null) },
            {
                setMessage(it)
                onRevision()
            },
            host::discoverWallet,
        )
    }
    if (dialog != null &&
        dialog != "wallet" &&
        dialog != "device-sync" &&
        dialog != "add" &&
        dialog != ProductDialog.ACTIVITY.key &&
        snapshot != null
    ) {
        WorkflowDialog(
            dialog,
            snapshot.copy(
                sourceEndpoint = sourceDraftEndpoint ?: snapshot.sourceEndpoint,
                sourceConsent = sourceDraftConsent ?: snapshot.sourceConsent,
            ),
            app,
            host,
            {
                setDialog(null)
                if (dialog == "exchange-import" && exchangeImportFromAdd) {
                    exchangeImportFromAdd = false
                    setModelAdd(true)
                }
            },
            { success, action -> execute(success, action) },
            {
                setMessage(it)
                onRevision()
            },
            { endpoint, allowed ->
                setSourceDraftEndpoint(endpoint)
                setSourceDraftConsent(allowed)
            },
            initialAsset = manualAsset,
        )
    }
    addressWallet?.let { wallet ->
        AlertDialog(
            onDismissRequest = { setAddressWallet(null) },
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
            confirmButton = { TextButton(onClick = { setAddressWallet(null) }) { Text("Close") } },
        )
    }
    removeAccount?.let { account ->
        AlertDialog(
            onDismissRequest = { setRemoveAccount(null) },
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
                        execute("Account archived; saved history retained") { app.accounts.archiveAccount(account.id) }
                        setSelectedAccount(null)
                        setRemoveAccount(null)
                    },
                    enabled = !busy && syncStatus.phase != SyncPhase.SYNCING,
                    modifier =
                        Modifier.testTag(
                            "confirm-archive-account",
                        ),
                ) {
                    Text("Archive account")
                }
            },
            dismissButton = { TextButton(onClick = { setRemoveAccount(null) }) { Text("Keep account") } },
        )
    }
    sourceScanTarget?.let { target -> SourceScanDialog(app, host, target) { setSourceScanTarget(null) } }
    if (!modelMode) {
        selectedAsset?.let { asset ->
            AssetDialog(
                asset,
                snapshot!!,
                app,
                host,
                if (page ==
                    Page.HOME
                ) {
                    null
                } else {
                    selectedPortfolio
                },
                revision,
                { setSelectedAsset(null) },
                {
                    setManualAsset(asset.asset)
                    setSelectedAsset(null)
                    setDialog("price")
                },
                {
                    if (page == Page.HOME) setSelectedPortfolio(null)
                    presenter.dispatch(ProductEvent.AssetActivity(asset.asset))
                },
                { activity -> setSelectedActivity(activity) },
                {
                    execute(
                        "Provider prices selected; manual history retained",
                    ) { app.prices.useProvider(asset.asset, snapshot.currency) }
                    setSelectedAsset(null)
                },
                onAddTransaction = { assetId ->
                    setManualAsset(assetId)
                    setSelectedAsset(null)
                    setModelEditingId(null)
                    setModelEditingDraft(null)
                    setModelManual(true)
                    setModelAdd(true)
                },
                onRefreshPrices = { refreshPrices(true) },
            )
        }
    }
    selectedActivity?.let { item ->
        // Coins no longer held still need a symbol and decimals to show their amounts.
        var activityMetadata by androidx.compose.runtime.remember(item.activity.id) {
            androidx.compose.runtime.mutableStateOf(emptyMap<io.valroot.core.model.AssetId, io.valroot.core.market.AssetMetadata>())
        }
        androidx.compose.runtime.LaunchedEffect(item.activity.id) {
            host.loadOrNull { app.assets.metadata(item.activity.movements.map { it.amount.assetId }) }?.let { activityMetadata = it }
        }
        ActivityDialog(
            item,
            snapshot!!,
            {
                if (item.original.manual) {
                    selectedManualDraft?.let { draft ->
                        val executionTime = kotlin.time.Instant.fromEpochMilliseconds(draft.atMillis)
                        Text("${draft.type.name} · ${draft.asset.value}/${draft.quote.value} · $executionTime")
                        draft.unitPrice?.let { Text("Execution / acquisition evidence: ${quotePrice(it, draft.quote)} per unit") }
                        draft.feeUnitPrice?.let {
                            Text(
                                "Fee conversion evidence: ${quotePrice(it, draft.quote)} per ${draft.feeAsset?.value}",
                            )
                        }
                        Text("Fees are separate expense disposals at zero proceeds. Trade consideration excludes fees.")
                    }
                } else {
                    ActivityEvidence(app, host, item.activity.id, if (page == Page.HOME) null else selectedPortfolio)
                }
            },
            { setSelectedActivity(null) },
            edit =
                if (item.original.manual && selectedManualCanEdit && selectedManualDraft?.id == item.activity.id) {
                    {
                        setModelEditingId(item.activity.id.value)
                        setModelEditingDraft(null)
                        setModelManual(true)
                        setModelAdd(true)
                        setSelectedActivity(null)
                    }
                } else {
                    null
                },
            reverse =
                if (item.original.manual) {
                    {
                        execute(
                            "Manual transaction reversed; history retained",
                        ) { app.transactions.reverseManual(item.activity.id) }
                        setSelectedActivity(null)
                    }
                } else {
                    null
                },
            metadata = activityMetadata,
        ) { overlay ->
            execute("Correction saved; original evidence preserved") { app.transactions.saveOverlay(overlay) }
            setSelectedActivity(null)
        }
    }
}
