package io.valroot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.valroot.core.application.CsvImportReceipt
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.imports.LedgerLiveAccount
import io.valroot.core.imports.LedgerLivePreview
import io.valroot.core.imports.LedgerLiveService
import io.valroot.core.imports.LedgerLiveStatus
import io.valroot.ui.model.SettingsNote
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The import of a Ledger Live operations export, shown in place of column choices once the file is recognised: one
 * card per Ledger account with where its operations go, the coins to choose, and Import. Nothing is saved before Import.
 */
@Composable
internal fun LedgerLiveImport(
    app: PortfolioApplication,
    host: PlatformActions,
    fileName: String,
    text: String,
    onChanged: () -> Unit,
    onClose: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var preview by remember(text) { mutableStateOf<LedgerLivePreview?>(null) }
    var problem by remember(text) { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    var receipt by remember { mutableStateOf<CsvImportReceipt?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    LaunchedEffect(text, revision) {
        try {
            preview = withContext(host.dispatcher) { app.ledgerLive.preview(fileName, text) }
            problem = null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: IllegalArgumentException) {
            problem = failure.message ?: "This file cannot be imported."
        } catch (_: Exception) {
            problem = "The file could not be checked. Try again."
        }
    }

    fun choose(change: () -> Unit) {
        scope.launch {
            try {
                withContext(host.dispatcher) { change() }
                revision++
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                problem = "The choice could not be saved. Try again."
            }
        }
    }

    Column(Modifier.fillMaxWidth().testTag("ledger-import"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        val done = receipt
        if (done != null) {
            Text(
                "Imported ${transactions(done.imported)}. Skipped ${done.alreadyImported} already in Valroot and " +
                    "${done.invalid} that can't be imported.",
                modifier = Modifier.testTag("ledger-receipt"),
            )
            Button(onClick = onClose, modifier = Modifier.testTag("ledger-done")) { Text("Done") }
            return@Column
        }
        Text("Ledger Live export · $fileName", style = MaterialTheme.typography.titleSmall)
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        val current = preview
        if (current == null) {
            if (problem == null) SettingsNote("Checking the export…")
            return@Column
        }
        Text(
            "Each Ledger account goes to the Valroot account that tracks the same address, skipping transactions its sync " +
                "already has, or to a new local account. Staking operations count only their fee; staked coins stay in the account.",
            style = MaterialTheme.typography.bodySmall,
        )
        current.unresolved.forEach { (ticker, coins) ->
            Column(Modifier.fillMaxWidth().testTag("ledger-unresolved-$ticker")) {
                Text("Which coin is $ticker?", fontWeight = FontWeight.SemiBold)
                coins.take(6).forEach { (id, name) ->
                    TextButton(
                        onClick = { choose { app.exchanges.chooseCoin(LedgerLiveService.EXCHANGE, ticker, id) } },
                        modifier = Modifier.testTag("ledger-coin-$ticker-$id"),
                    ) { Text("$name ($id)") }
                }
                TextButton(
                    onClick = { choose { app.exchanges.markCoinUnlisted(LedgerLiveService.EXCHANGE, ticker) } },
                    modifier = Modifier.testTag("ledger-coin-$ticker-none"),
                ) { Text("Count it without a price") }
            }
        }
        current.accounts.forEach { LedgerAccountCard(it) }
        Button(
            onClick = {
                scope.launch {
                    importing = true
                    try {
                        receipt = withContext(host.dispatcher) { app.ledgerLive.commit(current) }
                        onChanged()
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: IllegalArgumentException) {
                        problem = failure.message ?: "Nothing was saved. Try again."
                    } catch (_: Exception) {
                        problem = "Nothing was saved. Try again."
                    } finally {
                        importing = false
                    }
                }
            },
            enabled = current.importable > 0 && !importing,
            modifier = Modifier.fillMaxWidth().testTag("ledger-import-confirm"),
        ) { Text(if (importing) "Importing…" else "Import ${transactions(current.importable)}") }
    }
}

@Composable
private fun LedgerAccountCard(account: LedgerLiveAccount) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().testTag("ledger-account-${account.name}")) {
        Text(account.name, fontWeight = FontWeight.SemiBold)
        Text(
            when {
                account.family == null -> "Valroot does not read this kind of Ledger account."
                account.synced -> "Into ${account.targetLabel ?: "the account"}, which syncs this address; transactions it has are skipped."
                account.target != null -> "Into ${account.targetLabel ?: "the account"} from an earlier import."
                else -> "Into a new local account, “${account.newLabel}”."
            },
            style = MaterialTheme.typography.bodySmall,
            color = muted,
        )
        val counts =
            listOfNotNull(
                (account.count(LedgerLiveStatus.NEW) + account.count(LedgerLiveStatus.RESTORE)).takeIf { it > 0 }?.let { "$it new" },
                account.count(LedgerLiveStatus.ALREADY_IMPORTED).takeIf { it > 0 }?.let { "$it already imported" },
                account.count(LedgerLiveStatus.ALREADY_SYNCED).takeIf { it > 0 }?.let { "$it already synced" },
                account.count(LedgerLiveStatus.NEEDS_COIN).takeIf { it > 0 }?.let { "$it need a coin" },
                account.count(LedgerLiveStatus.INVALID).takeIf { it > 0 }?.let { "$it can't be read" },
            )
        Text(counts.joinToString(" · ").ifEmpty { "Nothing to import" }, style = MaterialTheme.typography.bodySmall)
        account.operations
            .filter { it.status == LedgerLiveStatus.INVALID }
            .mapNotNull { it.message }
            .distinct()
            .take(3)
            .forEach { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
        account.fallsBelowZero.takeIf { it.isNotEmpty() }?.let { tickers ->
            Text(
                "Its ${tickers.joinToString()} balance falls below zero: Ledger's export leaves out some amounts received " +
                    "(staking rewards, payments made by contracts). Add them as deposits to correct it.",
                style = MaterialTheme.typography.bodySmall,
                color = muted,
                modifier = Modifier.testTag("ledger-short-${account.name}"),
            )
        }
    }
}
