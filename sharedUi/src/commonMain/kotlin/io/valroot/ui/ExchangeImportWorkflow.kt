package io.valroot.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.PortfolioSnapshot
import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.imports.AccountChoice
import io.valroot.core.exchange.imports.ExportReports
import io.valroot.core.exchange.imports.FuturesFlow
import io.valroot.core.exchange.imports.GroupDecision
import io.valroot.core.exchange.imports.ImportAssignment
import io.valroot.core.exchange.imports.ImportChoices
import io.valroot.core.exchange.imports.ImportOffset
import io.valroot.core.exchange.imports.ImportPreview
import io.valroot.core.exchange.imports.ImportReceipt
import io.valroot.core.exchange.imports.ImportStatus
import io.valroot.core.exchange.imports.ImportTable
import io.valroot.core.model.AccountId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The preview is tied to the application instance, so a restored database never receives an old preview. */
@Composable
internal fun ExchangeImportDialog(
    app: PortfolioApplication,
    host: PlatformActions,
    data: PortfolioSnapshot,
    close: () -> Unit,
    changed: (String) -> Unit,
) {
    androidx.compose.runtime.key(app) { ExchangeImportContent(app, host, data, close, changed) }
}

@Composable
private fun ExchangeImportContent(
    app: PortfolioApplication,
    host: PlatformActions,
    data: PortfolioSnapshot,
    close: () -> Unit,
    changed: (String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var active by remember(app) { mutableStateOf(true) }
    var tables by remember(app) { mutableStateOf<List<ImportTable>>(emptyList()) }
    var choices by remember(app) { mutableStateOf(ImportChoices()) }
    var preview by remember(app) { mutableStateOf<ImportPreview?>(null) }
    var receipts by remember(app) { mutableStateOf<List<ImportReceipt>>(emptyList()) }
    var targets by remember(app) { mutableStateOf<Map<ExchangeKind, List<Pair<AccountId, String>>>>(emptyMap()) }
    var flows by remember(app) { mutableStateOf<List<FuturesFlow>>(emptyList()) }
    var busy by remember(app) { mutableStateOf(false) }
    var error by remember(app) { mutableStateOf<String?>(null) }
    var message by remember(app) { mutableStateOf<String?>(null) }
    var refresh by remember(app) { mutableStateOf(0) }
    var undo by remember(app) { mutableStateOf<String?>(null) }
    DisposableEffect(app) { onDispose { active = false } }
    LaunchedEffect(app, refresh) {
        try {
            withContext(host.dispatcher) {
                val currentTargets = ExchangeKind.entries.associateWith { app.exchanges.targets(it) }
                val currentReceipts = app.exchangeImports.receipts()
                val currentFlows = currentTargets.values.flatten().flatMap { app.exchangeImports.futuresFlows(it.first) }
                Triple(currentTargets, currentReceipts, currentFlows)
            }.let { (accounts, history, futures) ->
                targets = accounts
                receipts = history
                flows = futures
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            error = "Import history could not be loaded."
        }
    }
    LaunchedEffect(app, tables, choices) {
        preview = null
        if (tables.isNotEmpty()) {
            busy = true
            try {
                preview = withContext(host.dispatcher) { app.exchangeImports.preview(tables, choices) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = "The import could not be previewed. Choose the files again."
            } finally {
                busy = false
            }
        }
    }
    FormDialog("Import exchange exports", { if (!busy) close() }) {
        Text("Choose Binance or Bybit ZIP/CSV exports, or MEXC XLSX exports. Files stay on this device.")
        OutlinedButton(enabled = !busy, modifier = Modifier.testTag("exchange-import-files"), onClick = {
            busy = true
            error = null
            host.openExchangeExports { selected, failure ->
                if (active) {
                    busy = false
                    error = failure
                    if (selected != null) {
                        choices = ImportChoices()
                        tables = selected
                        message = null
                    }
                }
            }
        }) { Text("Choose export files") }
        if (busy) Text("Reading exchange history…")
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        message?.let { Text(it) }
        preview?.let { current ->
            if (current.tables.any { it.fromMillis != null } || current.groups.isNotEmpty()) {
                Text("Preview times use the device time zone (${localZoneName()}).")
            }
            current.tables.forEach { table ->
                Text(table.label, fontWeight = FontWeight.SemiBold)
                Text("${table.report?.let { "${it.exchange.label} · ${it.label}" } ?: "Not a report Valroot reads"} · ${rows(table.rows)}")
                table.fromMillis?.let { from ->
                    val start = importTimestamp(from)
                    val end = table.toMillis
                    Text(if (end == null || end == from) start else "$start – ${importTimestamp(end)}")
                }
                table.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
            if (current.tables.any { it.needsOffset } || choices.offset != null) {
                OffsetChoice(choices.offset) { choices = choices.copy(offset = it) }
            }
            current.assignments.forEach { assignment ->
                ImportAccountChoice(assignment, targets[assignment.exchange].orEmpty(), data, choices.accounts[assignment.key]) {
                    choices = choices.copy(accounts = choices.accounts + (assignment.key to it))
                }
            }
            ImportCounts(current.counts)
            current.warnings.forEach { Text(it, color = MaterialTheme.colorScheme.error) }
            current.groups.forEach { group ->
                HorizontalDivider()
                Text("${group.exchange.label} · ${group.kind.name.lowercase().replace('_', ' ')} · ${importTimestamp(group.atMillis)}")
                Text(
                    "${rows(group.records)} may be the same as ${group.candidates} saved " +
                        if (group.candidates == 1) "transaction. Is it the same?" else "transactions. Are they the same?",
                )
                val hidden = LocalAmountsHidden.current
                Text(group.coins.entries.joinToString { "${"${it.value}".hiddenIf(hidden)} ${it.key}" })
                GroupDecision.entries.forEach { decision ->
                    TextButton(onClick = { choices = choices.copy(decisions = choices.decisions + (group.key to decision)) }) {
                        Text(
                            when (decision) {
                                GroupDecision.SAME -> "Same event"
                                GroupDecision.DISTINCT -> "Distinct event"
                                GroupDecision.EXCLUDED -> "Exclude"
                            },
                        )
                    }
                }
            }
            if (listOf(ImportStatus.EXCLUDED, ImportStatus.CONFLICT, ImportStatus.UNRESOLVED).any { (current.counts[it] ?: 0) > 0 }) {
                TextButton(onClick = { choices = choices.copy(acknowledgeExclusions = !choices.acknowledgeExclusions) }) {
                    Checkbox(choices.acknowledgeExclusions, null)
                    Text("I acknowledge excluded, conflicting and unresolved rows are left out")
                }
            }
            FuturesSummary(current.futuresFlows)
            current.blockers.forEach { Text(it, color = MaterialTheme.colorScheme.error) }
            OutlinedButton(enabled = !busy && current.canCommit, modifier = Modifier.testTag("exchange-import-commit"), onClick = {
                busy = true
                scope.launch {
                    try {
                        withContext(host.dispatcher) { app.exchangeImports.commit(current) }
                        tables = emptyList()
                        preview = null
                        refresh++
                        message = "Exchange history imported"
                        changed("Exchange history imported")
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        error = "Import could not be saved. Preview the files again; the account may have changed."
                        preview = null
                    } finally {
                        busy = false
                    }
                }
            }) { Text("Import history") }
        }
        HorizontalDivider()
        Text("Import receipts", fontWeight = FontWeight.SemiBold)
        if (receipts.isEmpty()) Text("No exchange exports imported yet")
        receipts.forEach { receipt ->
            Text(importTimestamp(receipt.importedAtMillis), fontWeight = FontWeight.SemiBold)
            Text(receipt.files.joinToString { it.name })
            Text(receipt.reports.entries.joinToString { "${importReceiptReportLabel(it.key)} · ${rows(it.value)}" })
            ImportCounts(receipt.counts)
            ExchangeImportReceiptSources(app, host, receipt, data)
            if (receipt.undoneAtMillis != null) {
                Text("Undone")
            } else if (undo == receipt.id) {
                Text("Remove this batch's contributions? Events supported by other imports or API history stay.")
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        try {
                            withContext(host.dispatcher) { app.exchangeImports.undo(receipt.id) }
                            undo = null
                            tables = emptyList()
                            preview = null
                            refresh++
                            changed("Exchange import undone")
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            error = "This import could not be undone."
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("Confirm undo") }
                TextButton(enabled = !busy, onClick = { undo = null }) { Text("Keep import") }
            } else {
                TextButton(enabled = !busy, onClick = { undo = receipt.id }) { Text("Undo import") }
            }
        }
        FuturesSummary(flows)
    }
}

@Composable
private fun ImportAccountChoice(
    assignment: ImportAssignment,
    targets: List<Pair<AccountId, String>>,
    data: PortfolioSnapshot,
    choice: AccountChoice?,
    choose: (AccountChoice) -> Unit,
) {
    var creating by remember(assignment.key) { mutableStateOf(choice is AccountChoice.New) }
    var label by remember(assignment.key) { mutableStateOf(assignment.exchange.label) }
    var uid by remember(assignment.key) { mutableStateOf(assignment.uid.orEmpty()) }
    HorizontalDivider()
    Text("Which ${assignment.exchange.label} account? ${rows(assignment.records)}", fontWeight = FontWeight.SemiBold)
    assignment.uid?.let { Text("${assignment.exchange.label} user ID $it, from the files") }
    assignment.account?.let { account ->
        Text(
            "Assigned to ${data.ownership.accounts
                .find { it.id == account }
                ?.label ?: "exchange account"}",
        )
    }
    targets.forEach { (account, accountUid) ->
        TextButton(onClick = {
            creating = false
            choose(AccountChoice.Existing(account))
        }) {
            Text(
                "${data.ownership.accounts
                    .find { it.id == account }
                    ?.label ?: assignment.exchange.label} (user ID $accountUid)",
            )
        }
    }
    TextButton(onClick = { creating = true }) { Text("Create account from exports") }
    if (creating) {
        Field("Account label", label) { label = it }
        if (assignment.uid == null) Field("Exchange user ID", uid) { uid = it }
        OutlinedButton(
            enabled = label.isNotBlank() && uid.isNotBlank(),
            onClick = { choose(AccountChoice.New(label.trim(), uid.trim())) },
        ) {
            Text("Use new account")
        }
        if (choice is AccountChoice.New) Text("New account: ${choice.label} · ${choice.uid}")
    }
}

@Composable
private fun OffsetChoice(
    offset: ImportOffset?,
    choose: (ImportOffset) -> Unit,
) {
    var value by remember(offset?.minutes) {
        mutableStateOf(offset?.minutes?.let { importOffsetText(it) }.orEmpty())
    }
    Text("Some report times do not say their time zone. Enter the zone the exchange used for them; times that state one keep it.")
    Field("Hours from UTC, for example 0, 8, -5.5 or 5:45", value) { value = it }
    val minutes = parseImportOffsetMinutes(value)
    if (value.isNotBlank() && minutes == null) {
        Text(
            "Use decimal hours or H:MM. The offset must resolve to a whole minute between UTC−14:00 and UTC+14:00.",
            color = MaterialTheme.colorScheme.error,
        )
    }
    TextButton(enabled = minutes != null, onClick = { minutes?.let { choose(ImportOffset(it)) } }) { Text("Apply time zone") }
    offset?.let { Text("Selected: ${it.label}") }
}

@Composable
private fun ImportCounts(counts: Map<ImportStatus, Int>) {
    Text(counts.entries.filter { it.value > 0 }.joinToString(" · ") { "${it.value} ${importStatusText(it.key)}" })
}

private fun rows(count: Int) = if (count == 1) "1 row" else "$count rows"

internal fun importOffsetText(minutes: Int): String =
    if (minutes % 60 == 0) {
        "${minutes / 60}"
    } else {
        val sign = if (minutes < 0) "-" else ""
        val absolute = kotlin.math.abs(minutes)
        "$sign${absolute / 60}:${(absolute % 60).toString().padStart(2, '0')}"
    }

private val OFFSET_HOURS = Regex("""([+-]?)([0-9]{0,2})(?:[.,]([0-9]+)|:([0-5][0-9]))?""")

/** Accepts decimal hours or signed hours:minutes, with exact minute precision. */
internal fun parseImportOffsetMinutes(input: String): Int? {
    val (sign, hours, fraction, minutes) = OFFSET_HOURS.matchEntire(input.trim())?.destructured ?: return null
    if (hours.isEmpty() && fraction.isEmpty()) return null
    // Decimal hours divide into whole minutes only at multiples of 0.05 hours (three minutes).
    val hundredths = fraction.trimEnd('0').padEnd(2, '0')
    if (hundredths.length > 2) return null
    val fractionHours = hundredths.toInt()
    if (fractionHours % 5 != 0) return null
    val magnitude = (hours.toIntOrNull() ?: 0) * 60 + (minutes.toIntOrNull() ?: fractionHours / 5 * 3)
    return magnitude.takeIf { it <= 14 * 60 }?.let { if (sign == "-") -it else it }
}

/** What happened to an imported row, in words: "3 new", "2 imported before". */
internal fun importStatusText(status: ImportStatus): String =
    when (status) {
        ImportStatus.NEW -> "new"
        ImportStatus.MATCHED -> "already in the account"
        ImportStatus.ALREADY_IMPORTED -> "imported before"
        ImportStatus.SUPPORTING -> "order details kept as evidence"
        ImportStatus.CHECKPOINT -> "balance checks"
        ImportStatus.DEFERRED -> "futures rows kept to read later"
        ImportStatus.FUTURES -> "futures records"
        ImportStatus.NOT_COMPLETED -> "not completed"
        ImportStatus.INTERNAL -> "moves between own wallets"
        ImportStatus.UNRESOLVED -> "not recognised yet"
        ImportStatus.AMBIGUOUS -> "waiting for your choice"
        ImportStatus.EXCLUDED -> "excluded"
        ImportStatus.COIN_PENDING -> "waiting for a coin choice"
        ImportStatus.CONFLICT -> "disagree with other rows"
    }

@Composable
internal fun FuturesSummary(flows: List<FuturesFlow>) {
    if (flows.isEmpty()) return
    Column {
        Text("Futures transfers", fontWeight = FontWeight.SemiBold)
        val perps = flows.any { it.exchange == ExchangeKind.HYPERLIQUID }
        val apart = flows.any { it.exchange != ExchangeKind.HYPERLIQUID }
        Text(
            "Transfers only; coins returning from futures have unknown cost basis. " +
                when {
                    perps && apart -> "Hyperliquid perps count in USDC holdings; other futures balances stay outside portfolio totals."
                    perps -> "Hyperliquid perps count in USDC holdings."
                    else -> "Futures balances stay outside portfolio totals."
                },
        )
        val hidden = LocalAmountsHidden.current
        flows.forEach { flow ->
            Text(
                "${flow.exchange.label} ${flow.coin}: to futures ${"${flow.toFutures}".hiddenIf(hidden)}, " +
                    "from futures ${"${flow.fromFutures}".hiddenIf(hidden)}, net ${"${flow.net}".hiddenIf(hidden)}",
            )
        }
    }
}

internal fun importTimestamp(millis: Long?): String = millis?.let(::dateTime) ?: "Unknown time"

internal fun importReceiptReportLabel(id: String): String =
    ExportReports.all.firstOrNull { it.id == id }?.let { "${it.exchange.label} · ${it.label}" } ?: "Other exchange report"
