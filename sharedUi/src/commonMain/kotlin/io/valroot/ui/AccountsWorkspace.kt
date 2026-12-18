package io.valroot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.valroot.core.application.AccountOverview
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.bitcoin.BITCOIN_MAINNET
import io.valroot.core.evm.EVM_FAMILY
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.model.PortfolioId
import io.valroot.core.ownership.TargetRole
import io.valroot.core.solana.SolanaIds
import io.valroot.ui.model.ModelAccountRow
import io.valroot.ui.model.ModelAccounts
import io.valroot.ui.model.ModelAccountsState
import io.valroot.ui.model.SettingsCard
import io.valroot.ui.model.SettingsNote
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val LocalAccountDetailsBack = compositionLocalOf<((() -> Unit)?) -> Unit> { {} }

internal enum class AccountTool { RULES, RECONCILIATION, UTXO }

@Composable
internal fun AccountsWorkspace(
    app: PortfolioApplication,
    host: PlatformActions,
    data: PortfolioSnapshot,
    portfolio: PortfolioId?,
    revision: Long,
    sync: SyncStatus,
    onConnect: () -> Unit,
    onHistory: () -> Unit,
    onAdvanced: (Page) -> Unit,
    onChanged: () -> Unit,
    onTool: (AccountTool) -> Unit,
    compact: Boolean = false,
    onProviderAccess: (() -> Unit)? = null,
) {
    var importing by rememberSaveable { mutableStateOf(false) }
    if (importing) ExchangeImportDialog(app, host, data, { importing = false }) { onChanged() }
    val scope = rememberCoroutineScope()
    var accounts by remember(app, portfolio, data.currency) { mutableStateOf<List<AccountOverview>?>(null) }
    var retry by remember { mutableStateOf(0) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var archive by rememberSaveable { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var request by remember(selected) { mutableStateOf<String?>(null) }
    LaunchedEffect(app, revision, data, portfolio, retry) {
        loading = true
        try {
            accounts = withContext(host.dispatcher) { app.analytics.accountOverview(portfolio) }
            error = null
        } catch (
            cancelled: CancellationException,
        ) {
            throw cancelled
        } catch (_: Exception) {
            error = "Account details could not be loaded."
        } finally {
            loading = false
        }
    }
    val detail = accounts?.find { it.account.id.value == selected }
    val registerBack = LocalAccountDetailsBack.current
    val closeDetail by rememberUpdatedState<() -> Unit>({ if (!busy && archive == null) selected = null })
    DisposableEffect(detail?.account?.id, registerBack) {
        if (detail != null) registerBack { closeDetail() }
        onDispose { if (detail != null) registerBack(null) }
    }
    if (detail == null && compact) {
        // The connection being synced from its row, and each row's last result, shown under it.
        var syncingId by remember { mutableStateOf<String?>(null) }
        val results = remember { mutableStateMapOf<String, String>() }
        error?.let { message ->
            Text(message, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { retry++ }) { Text("Retry account details") }
        }
        if (accounts != null ||
            error == null
        ) {
            ConnectionList(accounts, sync.phase == SyncPhase.SYNCING, syncingId, results, { selected = it }, onProviderAccess) { id ->
                syncingId = id
                results.remove(id)
                host.refreshAccount(
                    io.valroot.core.model
                        .AccountId(id),
                ) { message ->
                    results[id] = message
                    if (syncingId == id) syncingId = null
                    onChanged()
                }
            }
        }
    } else if (detail == null) {
        Column {
            if (shouldShowSyncBanner(sync, data.sourceStatus)) {
                val operation =
                    when (sync.operation) {
                        SyncOperation.HISTORY -> "Wallet history"
                        SyncOperation.DISCOVERY -> "Wallet discovery and history"
                        SyncOperation.ORDER -> "Order verification"
                        SyncOperation.PRICES -> "Price import"
                    }
                val title =
                    when (sync.phase) {
                        SyncPhase.SYNCING -> "$operation requested or running"
                        SyncPhase.SUCCESS -> "$operation complete"
                        SyncPhase.ERROR -> "Wallet refresh needs attention"
                        SyncPhase.IDLE -> "Wallet refresh interrupted"
                    }
                Text(title)
                Text(if (sync.phase == SyncPhase.IDLE) "Saved accepted holdings are retained." else sync.message)
                TextButton(onClick = onHistory) { Text("History progress and retry") }
            }
            ModelAccounts(
                ModelAccountsState(
                    accounts.orEmpty().map { summary ->
                        val account = summary.account
                        val archived = "valroot:archived" in account.tags
                        val last = summary.accepted?.observedAt
                        val status =
                            when {
                                archived -> "Archived · history retained" + (last?.let { " · last accepted $it" } ?: "")
                                summary.sources.isEmpty() -> "Local ledger · no provider source"
                                last == null -> "No accepted wallet history yet"
                                !summary.currentSourcesAccepted -> "Last accepted $last · source configuration changed"
                                else -> "Last accepted $last · provider-based coverage"
                            }
                        ModelAccountRow(
                            account.label,
                            account.kind.name.lowercase(),
                            status,
                            account.id.value,
                            summary.sources.map { target ->
                                val identity = target.identity.canonicalKey
                                if (target.identity.networkId == SolanaIds.NETWORK_ID) return@map "Solana · ${shortSolanaAddress(identity)}"
                                if (target.identity.networkId == EVM_FAMILY) return@map "EVM address · ${shortEvmAddress(identity)}"
                                "Bitcoin ${if (target.role == TargetRole.WALLET) "wallet" else "address"} · ${if (identity.length > 44) {
                                    identity.take(
                                        22,
                                    ) + "…" + identity.takeLast(12)
                                } else {
                                    identity
                                }}"
                            },
                            "Portfolios: " + summary.portfolios.joinToString().ifEmpty { "All portfolios only" },
                            summary.currentSourcesAccepted && !archived,
                        )
                    },
                ),
                onConnect,
                { selected = it },
            )
            if (loading) Text("Updating saved account details…")
            error?.let {
                Text(it)
                TextButton(onClick = { retry++ }) { Text("Retry account details") }
            }
            TextButton(onClick = { importing = true }, modifier = Modifier.testTag("accounts-import-history")) { Text("Import history") }
            TextButton(onClick = onHistory, modifier = Modifier.testTag("accounts-refresh-history")) { Text("Refresh wallet history") }
            TextButton(onClick = { onAdvanced(Page.ACTIVITY) }) { Text("History") }
            TextButton(onClick = { onAdvanced(Page.ACCOUNTS) }) { Text("Account and sync tools") }
        }
    }
    detail?.let { detail ->
        val archived = "valroot:archived" in detail.account.tags
        val needsKey = detail.needsConnectionKey()
        Column(Modifier.fillMaxWidth().testTag("account-detail-page"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TextButton(enabled = !busy, onClick = { selected = null }) { Text("All accounts") }
            Text(detail.account.label, style = MaterialTheme.typography.headlineMedium)
            Text("Connection", style = MaterialTheme.typography.titleSmall)
            val providers = accountProviderLabels(detail, data.sourceEndpoint)
            Text(providers.joinToString().ifEmpty { "Local records" })
            Text(detail.lastSyncMillis?.let { "Last synced ${relativeAgo(it)}" } ?: "Not synced yet")
            val exchangeConnection = detail.sources.any { ExchangeKind.ofNetwork(it.identity.networkId) != null }
            if (!needsKey || !exchangeConnection) {
                detail.attention?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
            if (!archived && detail.needsAlchemyKey() && onProviderAccess != null) {
                TextButton(onClick = {
                    selected = null
                    onProviderAccess()
                }) { Text("Open provider access") }
            }
            Text("Portfolio · " + detail.portfolios.joinToString().ifEmpty { "All portfolios" })
            var showProvenance by rememberSaveable(detail.account.id.value) { mutableStateOf(false) }
            detail.accepted?.let { accepted ->
                TextButton(onClick = { showProvenance = !showProvenance }) {
                    Text(if (showProvenance) "Hide source details" else "Source details")
                }
                if (showProvenance) {
                    val endpoint = detail.acceptedProviderEndpoint ?: "Saved provider identity ${accepted.providerSourceId}"
                    Text("Saved snapshot · ${accepted.observedAt}\n$endpoint", style = MaterialTheme.typography.bodySmall)
                }
            }
            if (!archived && !needsKey && detail.sources.any { it.enabled }) {
                TextButton(
                    enabled = sync.phase != SyncPhase.SYNCING,
                    onClick = {
                        host.refreshAccount(detail.account.id) {
                            request = it
                            onChanged()
                        }
                    },
                ) { Text("Refresh this connection") }
            }
            SelectionContainer {
                Column {
                    detail.sources
                        .filter {
                            it.identity.networkId != EVM_FAMILY &&
                                it.identity.networkId != SolanaIds.NETWORK_ID &&
                                ExchangeKind.ofNetwork(
                                    it.identity.networkId,
                                ) == null
                        }.forEach {
                            Text(
                                "${it.label}\n${it.identity.canonicalKey}",
                            )
                        }
                }
            }
            detail.sources.filter { it.identity.networkId == SolanaIds.NETWORK_ID }.forEach {
                SolanaAddressDetails(app, host, it.accountId, it.identity.canonicalKey, revision, onChanged)
            }
            detail.sources.filter { it.identity.networkId == EVM_FAMILY }.forEach {
                EvmAddressDetails(app, host, it.accountId, it.identity.canonicalKey, revision, onChanged)
            }
            detail.sources.forEach { source ->
                ExchangeKind.ofNetwork(source.identity.networkId)?.let { kind ->
                    ExchangeAccountDetails(kind, app, host, source.accountId, revision, onChanged, detail.account.label, data)
                }
            }
            if (detail.derivedAddresses >
                0
            ) {
                Text(
                    "${detail.derivedAddresses} derived address${if (detail.derivedAddresses == 1) "" else "es"} · manage in account tools",
                )
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.surfaceVariant)
            Text(if (archived) "Saved holdings (archived)" else "Holdings in this account")
            // Balances of zero are left out; amounts are rounded as in lists and named by where they are.
            val held = detail.holdings.filter { it.amount.atomicUnits.sign != 0 }
            if (held.isEmpty()) Text("No recorded holdings")
            val hidden = LocalAmountsHidden.current
            held.forEach { asset ->
                val place = holdingPlace(asset.asset)?.let { " · $it" }.orEmpty()
                Text(
                    "${holdingQuantity(asset).hiddenIf(hidden)}$place · ${(
                        asset.value?.let { money(it, data.currency) } ?: "—"
                    ).hiddenIf(hidden)}",
                )
            }
            if (!archived) {
                if (detail.sources.any { it.identity.networkId == BITCOIN_MAINNET }) {
                    TextButton(onClick = onHistory, modifier = Modifier.testTag("account-refresh-history")) {
                        Text("Bitcoin history tools")
                    }
                }
                detail.sources.filter { it.role == TargetRole.WALLET }.forEach { wallet ->
                    TextButton(enabled = !busy && sync.phase != SyncPhase.SYNCING, onClick = {
                        request = "Discovery requested; progress is shown in Accounts."
                        host.discoverWallet(wallet.id) { request = it }
                    }) { Text("Discover addresses · ${wallet.label}") }
                }
            }
            request?.let { Text(it) }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.surfaceVariant)
            var advanced by rememberSaveable(detail.account.id.value) { mutableStateOf(false) }
            TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) "Hide account tools" else "More account tools") }
            if (advanced) {
                TextButton(onClick = {
                    selected = null
                    onAdvanced(Page.ACCOUNTS)
                }) { Text("Owners and address groups") }
                TextButton(onClick = {
                    selected = null
                    onTool(AccountTool.RULES)
                }) { Text("Classification") }
                TextButton(onClick = {
                    selected = null
                    onTool(AccountTool.RECONCILIATION)
                }) { Text("Reconciliation") }
                // Unspent outputs and on-chain order belong to Bitcoin.
                if (detail.sources.any { it.identity.networkId == BITCOIN_MAINNET }) {
                    TextButton(onClick = {
                        selected = null
                        onTool(AccountTool.UTXO)
                    }) { Text("Review UTXOs") }
                    TextButton(onClick = {
                        selected = null
                        onAdvanced(Page.REPORTS)
                    }) { Text("Order verification and accounting") }
                }
            }
            TextButton(
                enabled = !busy && sync.phase != SyncPhase.SYNCING,
                colors =
                    if (archived) {
                        ButtonDefaults.textButtonColors()
                    } else {
                        ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    },
                modifier =
                    Modifier.testTag(
                        "account-archive-action",
                    ),
                onClick = {
                    archive =
                        detail.account.id.value
                },
            ) { Text(if (archived) "Restore account" else "Archive account") }
            error?.let { Text(it) }
        }
    }
    accounts?.find { it.account.id.value == archive }?.let { detail ->
        val restoring = "valroot:archived" in detail.account.tags
        AlertDialog(onDismissRequest = {
            if (!busy) archive = null
        }, title = { Text(if (restoring) "Restore account?" else "Archive account?") }, text = {
            Text(
                if (restoring) {
                    "Restore this account and its eligible sources to active views. Independent archive choices remain in effect."
                } else {
                    "Pause this account's sources and hide its holdings from active portfolios. Saved history and treatments are retained."
                },
            )
        }, confirmButton = {
            TextButton(
                enabled = !busy,
                modifier = Modifier.testTag("confirm-account-archive"),
                colors =
                    if (restoring) {
                        ButtonDefaults.textButtonColors()
                    } else {
                        ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    },
                onClick = {
                    busy = true
                    scope.launch {
                        try {
                            withContext(host.dispatcher) { app.accounts.archiveAccount(detail.account.id, !restoring) }
                            archive = null
                            selected = null
                            onChanged()
                            retry++
                        } catch (
                            cancelled: CancellationException,
                        ) {
                            throw cancelled
                        } catch (
                            _: Exception,
                        ) {
                            error = "Could not change the account. Saved history is retained."
                        } finally {
                            busy = false
                        }
                    }
                },
            ) { Text(if (restoring) "Restore" else "Archive") }
        }, dismissButton = { TextButton(enabled = !busy, onClick = { archive = null }) { Text("Cancel") } })
    }
}

private fun AccountOverview.needsConnectionKey(): Boolean =
    attention?.let { it.startsWith("Needs ") && it.contains("API key", ignoreCase = true) } == true

private fun AccountOverview.needsAlchemyKey(): Boolean =
    sources.any { it.identity.networkId == EVM_FAMILY } && attention?.startsWith("Needs an Alchemy API key") == true

/** Compact connection list with visible access problems and a direct path to recovery details. */
@Composable
private fun ConnectionList(
    accounts: List<AccountOverview>?,
    syncing: Boolean,
    syncingId: String?,
    results: Map<String, String>,
    onOpen: (String) -> Unit,
    onProviderAccess: (() -> Unit)?,
    onSync: (String) -> Unit,
) {
    // What needs the user comes first and archived accounts last; manual accounts holding nothing fold away.
    val sorted =
        accounts.orEmpty().sortedWith(
            compareBy({ "valroot:archived" in it.account.tags }, { it.attention == null }),
        )
    val empty =
        sorted.filter {
            it.sources.isEmpty() &&
                it.holdings.none { h -> h.amount.atomicUnits.sign != 0 } &&
                "valroot:archived" !in it.account.tags
        }
    var showEmpty by remember { mutableStateOf(false) }
    val visible = if (showEmpty) sorted else sorted - empty.toSet()
    if (accounts == null) {
        SettingsNote("Loading connections…")
        return
    }
    if (sorted.isEmpty()) {
        SettingsNote("No connections yet.")
        return
    }
    if (visible.isNotEmpty()) {
        SettingsCard {
            visible.forEachIndexed { index, summary ->
                val archived = "valroot:archived" in summary.account.tags
                val synced =
                    when {
                        archived -> "Archived"
                        summary.sources.isEmpty() -> "Manual records"
                        else ->
                            summary.lastSyncMillis?.let { "Last synced ${relativeAgo(it)}." } ?: "Not synced yet."
                    }
                val kind =
                    when {
                        summary.sources.any { it.role == TargetRole.WALLET } -> "Wallet"
                        // An exchange account is read with an API key (or Hyperliquid's user ID), not watched at an address.
                        summary.sources.isNotEmpty() &&
                            summary.sources.all { source ->
                                io.valroot.core.exchange.ExchangeKind.entries
                                    .any { it.network == source.identity.networkId }
                            } -> "Exchange"
                        summary.sources.isNotEmpty() -> "Address"
                        else -> "Manual"
                    }
                val accessNeedsRepair = summary.needsConnectionKey()
                // Keep the details row and recovery control as separate touch targets.
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(
                        Modifier
                            .weight(1f)
                            .clickable(role = Role.Button) { onOpen(summary.account.id.value) }
                            .testTag("connection-${summary.account.id.value}")
                            .padding(vertical = 14.dp),
                    ) {
                        Text(summary.account.label, fontWeight = FontWeight.Bold, fontSize = 17.sp)
                        Text(synced, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp)
                        // What keeps this account from syncing, on its own row; its details hold the fix (such as Enter API key).
                        if (!archived) {
                            summary.attention?.let {
                                Text(
                                    it,
                                    color = MaterialTheme.colorScheme.error,
                                    fontSize = 14.sp,
                                    modifier = Modifier.testTag("connection-attention"),
                                )
                            }
                        }
                        results[summary.account.id.value]?.let {
                            Text(
                                it,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 14.sp,
                                modifier = Modifier.testTag("connection-result-${summary.account.id.value}"),
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
                            Text(
                                kind,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.background,
                                modifier =
                                    Modifier
                                        .background(MaterialTheme.colorScheme.onSurfaceVariant, RoundedCornerShape(4.dp))
                                        .padding(horizontal = 5.dp, vertical = 1.dp),
                            )
                            Text(
                                summary.portfolios.joinToString().ifEmpty { "All portfolios" },
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 14.sp,
                                modifier = Modifier.padding(start = 8.dp),
                            )
                        }
                    }
                    if (accessNeedsRepair && !archived) {
                        TextButton(
                            onClick = {
                                if (summary.needsAlchemyKey() && onProviderAccess != null) {
                                    onProviderAccess()
                                } else {
                                    onOpen(summary.account.id.value)
                                }
                            },
                            modifier = Modifier.testTag("connection-recover-${summary.account.id.value}"),
                        ) { Text("Fix access") }
                    } else if (summary.account.id.value == syncingId) {
                        CircularProgressIndicator(
                            Modifier
                                .padding(horizontal = 18.dp)
                                .size(22.dp)
                                .semantics { contentDescription = "Syncing" }
                                .testTag("connection-syncing-${summary.account.id.value}"),
                            strokeWidth = 2.dp,
                        )
                    } else if (summary.sources.isNotEmpty() && !archived) {
                        TextButton(
                            onClick = { onSync(summary.account.id.value) },
                            enabled = !syncing,
                            modifier =
                                Modifier
                                    .semantics { contentDescription = "Sync connection" }
                                    .testTag("connection-sync-${summary.account.id.value}"),
                        ) { Text("⟳", fontSize = 22.sp) }
                    }
                }
                if (index < visible.lastIndex) HorizontalDivider(color = MaterialTheme.colorScheme.surfaceVariant)
            }
        }
    }
    if (empty.isNotEmpty()) {
        TextButton(onClick = { showEmpty = !showEmpty }, modifier = Modifier.testTag("connections-empty-toggle")) {
            Text(
                if (showEmpty) {
                    "Hide empty manual accounts"
                } else {
                    "Show ${empty.size} empty manual account${if (empty.size == 1) "" else "s"}"
                },
            )
        }
    }
}

/** Provider identities for the sources attached to a connection; manual accounts have none. */
internal fun accountProviderLabels(
    detail: AccountOverview,
    bitcoinEndpoint: String,
): List<String> =
    detail.sources
        .map { target ->
            when (target.identity.networkId) {
                BITCOIN_MAINNET -> bitcoinEndpoint
                SolanaIds.NETWORK_ID -> "Helius"
                EVM_FAMILY -> "Alchemy"
                else -> ExchangeKind.ofNetwork(target.identity.networkId)?.label ?: target.identity.networkId.value
            }
        }.distinct()
