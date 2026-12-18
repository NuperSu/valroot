package io.valroot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.valroot.core.application.AssetValuation
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.TimeMachineSnapshot
import io.valroot.core.model.AccountId
import io.valroot.core.model.AssetId
import io.valroot.core.model.PortfolioId
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toInstant
import kotlin.time.Instant

private const val UTC_DAY = 86_400_000L
internal const val HISTORICAL_PAGE_SIZE = 12

private enum class HistoryTab(
    val title: String,
) {
    HOLDINGS("Holdings"),
    ACCOUNTS("Accounts"),
    ACTIVITY("Activity"),
    ACCOUNTING("Cost basis"),
    INCOME("Fees & rewards"),
}

@Composable
internal fun TimeMachineWorkspace(
    app: PortfolioApplication,
    host: PlatformActions,
    portfolio: PortfolioId?,
    dataRevision: Long,
    initialAtMillis: Long?,
    amountsHidden: Boolean,
    onReturnToPresent: () -> Unit,
) {
    val now = app.clockMillis()
    var at by rememberSaveable(portfolio?.value, initialAtMillis) {
        mutableStateOf(initialAtMillis?.coerceAtMost(now) ?: (now.floorDiv(UTC_DAY) * UTC_DAY - 1))
    }
    var accountKey by rememberSaveable(portfolio?.value) { mutableStateOf<String?>(null) }
    var assetKey by rememberSaveable(portfolio?.value) { mutableStateOf<String?>(null) }
    var tab by rememberSaveable(portfolio?.value) { mutableStateOf(HistoryTab.HOLDINGS.name) }
    var retry by remember { mutableStateOf(0) }
    var data by remember(app, at, portfolio, dataRevision, retry) { mutableStateOf<TimeMachineSnapshot?>(null) }
    var failed by remember(app, at, portfolio, dataRevision, retry) { mutableStateOf(false) }
    LaunchedEffect(app, at, portfolio, dataRevision, retry) {
        data = host.loadOrNull { app.timeMachine.snapshot(at, portfolio) }
        failed = data == null
    }

    val account = accountKey?.let(::AccountId)
    val asset = assetKey?.let(::AssetId)
    val active = HistoryTab.valueOf(tab)
    Column(Modifier.fillMaxWidth().testTag("time-machine"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("Time Machine", style = MaterialTheme.typography.headlineSmall)
        Text(
            "Viewing ${historicalTimestamp(at)} UTC · read-only",
            color = MaterialTheme.colorScheme.primary,
            style = MaterialTheme.typography.titleMedium,
        )
        HistoricalNote("Reconstructed from currently saved activity and corrections. This does not show what was known at the time.")
        TimeMachineDate(at, now, data?.earliestActivityMillis, { at = it }, onReturnToPresent)
        HorizontalDivider()
        val snapshot = data
        if (snapshot == null) {
            Text(if (failed) "Could not reconstruct this instant." else "Reconstructing saved activity…")
            if (failed) TextButton(onClick = { retry++ }) { Text("Retry") }
        } else {
            HistoricalOverview(snapshot, account, asset, amountsHidden)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                HistoryTab.entries.forEach { option ->
                    FilterChip(
                        selected = active == option,
                        onClick = { tab = option.name },
                        label = { Text(option.title) },
                        modifier = Modifier.testTag("time-machine-tab-${option.name.lowercase()}"),
                    )
                }
            }
            if (account != null || asset != null) {
                HistoricalNote(
                    listOfNotNull(
                        account?.let { snapshot.accounts.firstOrNull { row -> row.id == it }?.label ?: "Selected account" },
                        asset?.let { snapshot.metadata[it]?.symbol ?: it.value },
                    ).joinToString(" · "),
                )
                TextButton(
                    onClick = {
                        accountKey = null
                        assetKey = null
                    },
                    modifier = Modifier.testTag("time-machine-reset-scope"),
                ) { Text("Clear scope") }
            }
            when (active) {
                HistoryTab.HOLDINGS -> HistoricalHoldings(snapshot, account, asset, amountsHidden) { assetKey = it.value }
                HistoryTab.ACCOUNTS ->
                    HistoricalAccounts(snapshot, asset, amountsHidden) {
                        accountKey = it.value
                        tab = HistoryTab.HOLDINGS.name
                    }
                HistoryTab.ACTIVITY -> HistoricalActivityList(app, host, snapshot, portfolio, account, asset, amountsHidden)
                HistoryTab.ACCOUNTING -> HistoricalCostBasis(app, host, snapshot, portfolio, account, asset, amountsHidden)
                HistoryTab.INCOME -> HistoricalIncomeList(snapshot, account, asset, amountsHidden)
            }
        }
    }
}

@Composable
private fun TimeMachineDate(
    at: Long,
    now: Long,
    first: Long?,
    onChange: (Long) -> Unit,
    onReturn: () -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val timestamp = Instant.fromEpochMilliseconds(at).toString()
    var day by rememberSaveable(at) { mutableStateOf(timestamp.substringBefore('T')) }
    var time by rememberSaveable(at) {
        mutableStateOf(if (at % UTC_DAY == UTC_DAY - 1) "" else timestamp.substringAfter('T').removeSuffix("Z"))
    }
    var problem by remember(at) { mutableStateOf<String?>(null) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = { onChange(at - UTC_DAY) }, modifier = Modifier.testTag("time-machine-previous")) { Text("Previous day") }
        TextButton(
            onClick = { onChange(minOf(now, at + UTC_DAY)) },
            enabled = at < now,
            modifier = Modifier.testTag("time-machine-next"),
        ) { Text("Next day") }
        TextButton(onClick = { expanded = !expanded }, modifier = Modifier.testTag("time-machine-date")) {
            Text(if (expanded) "Hide date editor" else "Choose date & time")
        }
        if (first != null && first != at) TextButton(onClick = { onChange(first) }) { Text("First activity") }
        TextButton(onClick = onReturn, modifier = Modifier.testTag("time-machine-present")) { Text("Return to present") }
    }
    if (expanded) {
        OutlinedTextField(
            day,
            { day = it.take(10) },
            label = { Text("Date (YYYY-MM-DD)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("time-machine-date-input"),
        )
        OutlinedTextField(
            time,
            { time = it.take(18) },
            label = { Text("Time (UTC; blank for end of day)") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("time-machine-time-input"),
        )
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        TextButton(
            onClick = {
                val next = historicalInstant(day, time, now)
                if (next == null) {
                    problem = "Enter a valid past date and a UTC time (HH:mm or HH:mm:ss)."
                } else {
                    onChange(next)
                    expanded = false
                    problem = null
                }
            },
            modifier = Modifier.testTag("time-machine-show-date"),
        ) { Text("View this time") }
    }
}

internal fun historicalInstant(
    day: String,
    time: String,
    now: Long,
): Long? =
    try {
        val date = LocalDate.parse(day.trim())
        val utc = TimeZone.UTC
        val start = date.atStartOfDayIn(utc).toEpochMilliseconds()
        if (start > now) {
            null
        } else {
            val text = time.trim()
            val at =
                if (text.isEmpty()) {
                    minOf(start + UTC_DAY - 1, now)
                } else {
                    LocalDateTime(date, LocalTime.parse(text)).toInstant(utc).toEpochMilliseconds()
                }
            at.takeIf { it <= now }
        }
    } catch (_: IllegalArgumentException) {
        null
    }

@Composable
private fun HistoricalOverview(
    snapshot: TimeMachineSnapshot,
    account: AccountId?,
    asset: AssetId?,
    hidden: Boolean,
) {
    val rows = historicalHoldings(snapshot, account, asset)
    val pricing = remember(rows) { pricingSummary(rows) }
    val gaps = snapshot.accounts.count { (account == null || it.id == account) && it.gaps.isNotEmpty() }
    val partial = gaps > 0 || pricing.missing > 0 || snapshot.historicalPerpPnlIncomplete
    val label =
        when {
            pricing.total == null -> "No priced holdings at this time"
            partial -> "Priced subtotal"
            pricing.stale > 0 || snapshot.historicalPerpPnlEstimated -> "Estimated recorded value"
            else -> "Recorded value"
        }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.titleMedium)
        pricing.total?.let { Text(historicalMoney(it, snapshot.currency).hiddenIf(hidden), style = MaterialTheme.typography.headlineSmall) }
        if (gaps > 0) HistoricalNote("History is limited for $gaps ${if (gaps == 1) "account" else "accounts"}. See Accounts for details.")
        if (pricing.missing > 0) HistoricalNote("${pricing.missing} unpriced holdings are outside the subtotal.")
        if (pricing.stale > 0) HistoricalNote(stalePriceMessage(pricing.stale))
        if (snapshot.hiddenHoldings > 0) HistoricalNote("${snapshot.hiddenHoldings} hidden assets are outside the portfolio valuation.")
        if (snapshot.historicalPerpPnlEstimated) HistoricalNote("Pooled perpetual equity includes estimated historical mark-to-market.")
        if (snapshot.historicalPerpPnlIncomplete) HistoricalNote("Some historical perpetual positions could not be valued.")
        HistoricalNote("Current account scope and asset visibility apply. Only quotes dated at or before this time are used.")
    }
}

internal fun historicalHoldings(
    snapshot: TimeMachineSnapshot,
    account: AccountId?,
    asset: AssetId?,
): List<AssetValuation> {
    val rows =
        if (account == null) {
            snapshot.holdings
        } else {
            snapshot.accounts
                .firstOrNull { it.id == account }
                ?.holdings
                .orEmpty()
        }
    return if (asset == null) rows else rows.filter { it.asset == asset }
}

internal fun historicalTimestamp(at: Long): String =
    Instant
        .fromEpochMilliseconds(at)
        .toString()
        .removeSuffix("Z")
        .replace('T', ' ')
