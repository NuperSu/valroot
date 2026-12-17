package io.valroot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.model.AccountId
import io.valroot.core.model.OwnerId
import io.valroot.core.model.PortfolioId
import io.valroot.core.model.TrackingTargetId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.AccountKind
import io.valroot.core.ownership.TargetIdentity
import io.valroot.core.ownership.TargetRole
import io.valroot.core.ownership.TrackingTarget
import io.valroot.core.solana.SolanaIds
import io.valroot.core.solana.SolanaService
import io.valroot.core.solana.SolanaWalletState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val HELIUS_KEY_HELP =
    "Free key from helius.dev. Valroot reads Solana SOL, fungible token and native staking history with it. Encrypted portable backups can include this key."

internal fun solanaAddressProblem(input: String): String? =
    if (input.isBlank() || SolanaIds.isAddress(input.trim())) null else "Enter a Solana public address (Base58, 32 bytes)."

internal fun saveHeliusKey(
    app: PortfolioApplication,
    key: String?,
): String? = saveProviderApiKey("That does not look like a Helius API key.") { app.solana.setHeliusApiKey(key) }

internal fun shortSolanaAddress(address: String): String = address.take(6) + "…" + address.takeLast(4)

@Composable
internal fun SolanaConnectDialog(
    app: PortfolioApplication,
    host: PlatformActions,
    data: PortfolioSnapshot,
    initialPortfolio: PortfolioId?,
    close: () -> Unit,
    onSaved: () -> Unit,
    notify: (String) -> Unit,
    syncStatus: SyncStatus = SyncStatus(),
) {
    val scope = rememberCoroutineScope()
    var label by rememberSaveable { mutableStateOf("") }
    var address by rememberSaveable { mutableStateOf("") }
    val ownershipScope = rememberPortfolioOwnerScope(data, initialPortfolio)
    // Tracking accepts the provider disclosure below.
    var keyPresent by remember { mutableStateOf<Boolean?>(null) }
    var keyDialog by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var tracked by rememberSaveable { mutableStateOf<String?>(null) }
    val sync =
        rememberConnectSyncState(syncStatus, SyncOperation.HISTORY) { message ->
            notify(message)
            close()
        }
    val canonical = address.trim().takeIf { SolanaIds.isAddress(it) }
    val addressProblem = solanaAddressProblem(address)
    val blocker =
        when {
            keyDialog -> "Save or cancel the key edit before connecting."
            label.isBlank() -> "Enter an account name."
            canonical == null -> "Enter a valid Solana public address."
            tracked == null &&
                data.ownership.targets.any {
                    it.identity.networkId == SolanaIds.NETWORK_ID && it.identity.canonicalKey == canonical
                } -> "This address is already tracked."
            keyPresent != true -> "Add a Helius key first. Helius reads the address history."
            ownershipScope.missingOwner -> "No owner in this portfolio can hold the address. Choose another portfolio."
            else -> null
        }

    LaunchedEffect(Unit) {
        keyPresent = withContext(host.dispatcher) { app.solana.heliusApiKey() != null }
    }

    fun requestRefresh() {
        val account = tracked?.let(::AccountId) ?: return
        sync.start { host.refreshAccount(account, it) }
    }

    fun submit(valid: String) {
        saving = true
        error = null
        val suffix = randomIdSuffix()
        val accountId = AccountId("solana-account-$suffix")
        val ownerId = ownershipScope.ownerChoice ?: OwnerId("owner-$suffix")
        val title = label.trim()
        scope.launch {
            try {
                val savedAccount =
                    tracked ?: withContext(host.dispatcher) {
                        saveTrackedAccount(
                            app,
                            data.ownership.owners.isEmpty(),
                            ownerId,
                            Account(accountId, ownerId, title, AccountKind.WALLET),
                            TrackingTarget(
                                TrackingTargetId("solana-$suffix"),
                                accountId,
                                TargetIdentity(SolanaIds.NETWORK_ID, "address", valid),
                                TargetRole.LEAF,
                                title,
                            ),
                            ownershipScope.selectedPortfolio,
                        )
                        accountId.value
                    }
                tracked = savedAccount
                withContext(host.dispatcher) { app.solana.setConsent(true) }
                val scheduled = host.rescheduleSourceRefresh()
                onSaved()
                if (!scheduled) notify(SOURCE_SCHEDULE_FAILURE)
                requestRefresh()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (rejected: IllegalArgumentException) {
                error = rejected.message ?: "Could not track this address. Check the input and retry."
            } catch (_: Exception) {
                error = "Could not save this address. Check available storage, then retry."
            } finally {
                saving = false
            }
        }
    }

    AccountFlowDialog("Connect Solana address", saving, close) {
        val editable = tracked == null && !saving
        Text("Watch-only · Solana mainnet")
        OutlinedTextField(
            label,
            { label = it },
            enabled = editable,
            singleLine = true,
            label = { Text("Account name") },
            keyboardOptions = enterKeyboard(),
            modifier = Modifier.fillMaxWidth().testTag("solana-connect-name"),
        )
        OutlinedTextField(
            address,
            { address = it },
            enabled = editable,
            singleLine = true,
            isError = addressProblem != null,
            label = { Text("Solana address") },
            keyboardOptions = enterKeyboard(last = true),
            keyboardActions = enterActions { if (!sync.requested && !saving && blocker == null) canonical?.let { submit(it) } },
            supportingText = {
                addressProblem?.let {
                    Text(
                        it,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("solana-connect-address-error"),
                    )
                }
            },
            modifier = Modifier.fillMaxWidth().testTag("solana-connect-address"),
        )
        canonical?.let { Text("Address: $it", style = MaterialTheme.typography.bodySmall) }
        Text("Public address only. Never enter a private key or recovery phrase.")
        when (keyPresent) {
            true -> Text("Helius key: added on this device.", modifier = Modifier.testTag("solana-key-status"))
            false -> {
                Text(
                    "Helius reads address history and needs a free key. Add one here, or later in Settings › Provider access.",
                    modifier = Modifier.testTag("solana-key-status"),
                )
                OutlinedButton(
                    enabled = editable && !keyDialog,
                    onClick = { keyDialog = true },
                    modifier = Modifier.testTag("solana-key-add"),
                ) {
                    Text("Add Helius key")
                }
            }
            null -> Unit
        }
        if (keyDialog) {
            ProviderKeyEditor(
                "Helius",
                "helius",
                hasKey = keyPresent == true,
                help = HELIUS_KEY_HELP,
                valid = { it.isNotBlank() },
                save = { key ->
                    val problem = withContext(host.dispatcher) { saveHeliusKey(app, key) }
                    if (problem == null) keyPresent = key != null
                    problem
                },
                close = { keyDialog = false },
            )
        }
        PortfolioChoiceField(ownershipScope)
        OwnerChoiceField(ownershipScope)
        Text(
            "Helius receives this address and your IP address to read its history.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ConnectSubmitFooter(
            sync = sync,
            saving = saving,
            blocker = blocker,
            error = error,
            tagPrefix = "solana-connect",
            pendingStatus = "Tracked. Loading history…",
            savingLabel = "Saving…",
            submitLabel = "Track address",
            retryLabel = "Retry refresh",
            runningLabel = "Refreshing…",
            onSubmit = { canonical?.let(::submit) },
            onRetry = ::requestRefresh,
        )
    }
}

@Composable
internal fun SolanaAddressDetails(
    app: PortfolioApplication,
    host: PlatformActions,
    account: AccountId,
    address: String,
    revision: Long,
    onChanged: () -> Unit,
) {
    var state by remember(address) { mutableStateOf<SolanaWalletState?>(null) }
    var failed by remember(address) { mutableStateOf(false) }
    var ownedStake by remember(address) { mutableStateOf(0) }
    var delegatedStake by remember(address) { mutableStateOf(0) }
    var refreshing by remember(address) { mutableStateOf(false) }
    LaunchedEffect(address, revision) {
        state = host.loadOrNull { app.solana.state(address) }
        failed = state == null
        val stakes = host.loadOrNull { app.solana.stakeAccounts(address) }
        ownedStake = stakes?.values?.count { it.withdrawer == address } ?: 0
        delegatedStake = stakes?.values?.count { it.staker == address && it.withdrawer != address } ?: 0
    }
    Column(Modifier.fillMaxWidth().testTag("solana-address-details"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Solana ${shortSolanaAddress(address)}", fontWeight = FontWeight.SemiBold)
        Text(address, style = MaterialTheme.typography.bodySmall)
        if (failed) Text("Account details could not be loaded.", color = MaterialTheme.colorScheme.error)
        state?.let { current ->
            Text("Last sync: ${current.lastSuccessMillis?.let { evmSyncTime(it) } ?: "not yet"}")
            Text(
                when (current.balanceState) {
                    SolanaService.MATCHED -> "Balances match Helius"
                    SolanaService.DIFFERENT -> "Balances differ from Helius"
                    SolanaService.INCOMPLETE -> "Balance check incomplete"
                    else -> "Balance check pending while history is being read"
                },
                modifier = Modifier.testTag("solana-balance-state"),
            )
            current.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            current.coverage?.let { Text(it, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("solana-coverage")) }
            current.balanceDifference?.takeIf { current.balanceState == SolanaService.DIFFERENT }?.let {
                Text(it, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (ownedStake > 0) Text("$ownedStake stake accounts owned by this wallet", modifier = Modifier.testTag("solana-owned-stake"))
        if (delegatedStake >
            0
        ) {
            Text(
                "$delegatedStake stake accounts delegated by this wallet, not owned",
                modifier = Modifier.testTag("solana-delegated-stake"),
            )
        }
        TextButton(enabled = !refreshing, modifier = Modifier.testTag("solana-retry"), onClick = {
            refreshing = true
            host.refreshAccount(account) {
                refreshing = false
                onChanged()
            }
        }) { Text(if (refreshing) "Refreshing…" else "Retry refresh") }
    }
}
