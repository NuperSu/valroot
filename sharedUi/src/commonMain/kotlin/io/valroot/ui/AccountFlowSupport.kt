package io.valroot.ui

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.model.OwnerId
import io.valroot.core.model.PortfolioId
import io.valroot.core.ownership.Account
import io.valroot.core.ownership.Owner
import io.valroot.core.ownership.Portfolio
import io.valroot.core.ownership.TrackingTarget
import kotlinx.coroutines.delay
import kotlin.random.Random

private const val CONNECT_REPLY_WAIT_MILLIS = 3_000L

internal fun randomIdSuffix(): String = Random.nextLong().toString().removePrefix("-")

internal fun saveProviderApiKey(
    fallback: String,
    write: () -> Unit,
): String? =
    try {
        write()
        null
    } catch (rejected: IllegalArgumentException) {
        rejected.message ?: fallback
    }

/** Creates the Personal owner when needed, saves [account] and [target], and includes [account] in [portfolio]. */
internal fun saveTrackedAccount(
    app: PortfolioApplication,
    ownersEmpty: Boolean,
    ownerId: OwnerId,
    account: Account,
    target: TrackingTarget,
    portfolio: Portfolio?,
) {
    if (ownersEmpty) app.accounts.saveOwner(Owner(ownerId, "Personal"))
    app.accounts.saveAccountAndTarget(account, target)
    portfolio?.takeIf { it.accountIds.isNotEmpty() }?.let {
        app.accounts.savePortfolio(it.copy(accountIds = it.accountIds + account.id))
    }
}

internal class PortfolioOwnerScope(
    val data: PortfolioSnapshot,
    val portfolio: String,
    val setPortfolio: (String) -> Unit,
    val owner: String,
    val setOwner: (String) -> Unit,
) {
    val selectedPortfolio: Portfolio? = data.ownership.portfolios.find { it.id.value == portfolio }
    val owners: List<Owner> =
        data.ownership.owners.filter {
            selectedPortfolio == null || selectedPortfolio.ownerIds.isEmpty() || it.id in selectedPortfolio.ownerIds
        }
    val ownerChoice: OwnerId? = owners.firstOrNull { it.id.value == owner }?.id ?: owners.firstOrNull()?.id
    val missingOwner: Boolean get() = owners.isNotEmpty() && ownerChoice == null
}

@Composable
internal fun rememberPortfolioOwnerScope(
    data: PortfolioSnapshot,
    initialPortfolio: PortfolioId?,
): PortfolioOwnerScope {
    var portfolio by rememberSaveable { mutableStateOf(initialPortfolio?.value.orEmpty()) }
    var owner by rememberSaveable { mutableStateOf("") }
    return PortfolioOwnerScope(data, portfolio, { portfolio = it }, owner, { owner = it })
}

@Composable
internal fun PortfolioChoiceField(
    scope: PortfolioOwnerScope,
    onChange: () -> Unit = {},
) {
    TransactionChoice(
        "Portfolio",
        listOf("" to "All portfolios") +
            scope.data.ownership.portfolios
                .map { it.id.value to it.label },
        scope.portfolio,
    ) {
        scope.setPortfolio(it)
        scope.setOwner("")
        onChange()
    }
}

@Composable
internal fun OwnerChoiceField(scope: PortfolioOwnerScope) {
    if (scope.owners.isNotEmpty()) {
        TransactionChoice("Owner", scope.owners.map { it.id.value to it.label }, scope.ownerChoice?.value.orEmpty()) {
            scope.setOwner(it)
        }
    }
}

/** Tracks a refresh or discovery started from a connect dialog, including its retry fallback after an unanswered reply. */
internal class ConnectSyncState(
    val requested: Boolean,
    val status: SyncStatus?,
    val hostReply: String?,
    val failed: Boolean,
    val start: (trigger: ((String) -> Unit) -> Unit) -> Unit,
)

@Composable
internal fun rememberConnectSyncState(
    syncStatus: SyncStatus,
    operation: SyncOperation,
    active: Boolean? = null,
    onSuccess: (String) -> Unit,
): ConnectSyncState {
    var requested by remember { mutableStateOf(false) }
    var baseline by remember { mutableStateOf<SyncStatus?>(null) }
    var hostReply by remember { mutableStateOf<String?>(null) }
    var replyUnanswered by remember { mutableStateOf(false) }
    val isActive = active ?: requested
    // Only a status published after the request started counts as progress.
    val matching = syncStatus.takeIf { isActive && it != baseline && it.operation == operation }
    val failed = isActive && (matching?.phase == SyncPhase.ERROR || (matching == null && replyUnanswered))

    LaunchedEffect(hostReply, matching == null) {
        replyUnanswered = false
        if (isActive && hostReply != null && matching == null) {
            delay(CONNECT_REPLY_WAIT_MILLIS)
            replyUnanswered = true
        }
    }
    LaunchedEffect(matching) {
        if (matching?.phase == SyncPhase.SUCCESS) onSuccess(matching.message)
    }

    return ConnectSyncState(
        requested = isActive,
        status = matching,
        hostReply = hostReply,
        failed = failed,
        start = { trigger ->
            baseline = syncStatus
            hostReply = null
            requested = true
            trigger { hostReply = it }
        },
    )
}

@Composable
internal fun ConnectSubmitFooter(
    sync: ConnectSyncState,
    saving: Boolean,
    blocker: String?,
    error: String?,
    tagPrefix: String,
    errorTag: String = "$tagPrefix-error",
    pendingStatus: String,
    savingLabel: String,
    submitLabel: String,
    retryLabel: String,
    runningLabel: String,
    onSubmit: () -> Unit,
    onRetry: () -> Unit,
) {
    if (!sync.requested) {
        blocker?.let { Text(it, modifier = Modifier.testTag("$tagPrefix-blocker")) }
    } else {
        Text(
            sync.status?.message ?: sync.hostReply ?: pendingStatus,
            color = if (sync.status?.phase == SyncPhase.ERROR) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.testTag("$tagPrefix-status"),
        )
    }
    Button(
        enabled = if (!sync.requested) !saving && blocker == null else sync.failed,
        modifier = Modifier.fillMaxWidth().testTag("$tagPrefix-confirm"),
        onClick = { if (sync.requested) onRetry() else onSubmit() },
    ) {
        Text(
            when {
                saving -> savingLabel
                !sync.requested -> submitLabel
                sync.failed -> retryLabel
                else -> runningLabel
            },
        )
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag(errorTag)) }
}
