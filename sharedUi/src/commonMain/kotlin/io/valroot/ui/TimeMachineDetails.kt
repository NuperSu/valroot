package io.valroot.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.valroot.core.application.AccountingView
import io.valroot.core.application.AssetValuation
import io.valroot.core.application.HistoricalActivityPage
import io.valroot.core.application.HistoricalGap
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.application.TimeMachineSnapshot
import io.valroot.core.bitcoin.BITCOIN_ASSET
import io.valroot.core.market.PriceStatus
import io.valroot.core.model.AccountId
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.ExactInteger
import io.valroot.core.model.PortfolioId
import io.valroot.core.model.Rational
import io.valroot.core.model.Rounding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

@Composable
internal fun HistoricalHoldings(
    snapshot: TimeMachineSnapshot,
    account: AccountId?,
    asset: AssetId?,
    hidden: Boolean,
    onAsset: (AssetId) -> Unit,
) {
    val holdings = historicalHoldings(snapshot, account, asset)
    val rows =
        remember(holdings) {
            holdings.sortedWith(compareByDescending<AssetValuation> { it.value }.thenBy { it.metadata?.symbol ?: it.asset.value })
        }
    if (rows.isEmpty()) {
        HistoricalNote("No nonzero holdings could be reconstructed for this selection.")
        return
    }
    val positive =
        remember(rows) {
            rows.mapNotNull { it.value }.filter { it.coefficient.sign > 0 }.fold(ExactDecimal.parse("0")) { sum, it -> sum + it }
        }
    val recorded =
        remember(snapshot, account) {
            buildMap<AssetId, ExactInteger> {
                snapshot.recordedQuantities.forEach { (key, quantity) ->
                    if (account == null || key.account == account) put(key.asset, (get(key.asset) ?: ExactInteger.ZERO) + quantity)
                }
            }
        }
    var page by rememberSaveable(snapshot.atMillis, account?.value, asset?.value) { mutableStateOf(0) }
    val displayRows = if (asset == null) rows.drop(page * HISTORICAL_PAGE_SIZE).take(HISTORICAL_PAGE_SIZE) else rows
    displayRows.forEach { row ->
        val quote = row.price
        val value = row.value
        val allocation =
            if (asset == null && value != null && value.coefficient.sign > 0 && positive.coefficient.sign > 0) {
                val share = (Rational.fromDecimal(value) / Rational.fromDecimal(positive)) * Rational.units(ExactInteger.parse("100"))
                share.truncatedDecimal(1).toString() + "% of priced assets"
            } else {
                null
            }
        val units = recorded[row.asset] ?: ExactInteger.ZERO
        val quantity = historicalQuantity(units, row.asset, snapshot).hiddenIf(hidden)
        HistoricalRow(
            row.metadata?.symbol ?: row.asset.value,
            listOfNotNull(
                if (units == row.amount.atomicUnits) quantity else "Recorded: $quantity",
                allocation?.hiddenIf(hidden),
                if (row.priceStatus == PriceStatus.STALE) "Stale quote" else null,
            ).joinToString(" · "),
            value?.let { historicalMoney(it, snapshot.currency).hiddenIf(hidden) } ?: "Unpriced",
            onClick = if (asset == null) ({ onAsset(row.asset) }) else null,
        )
        if (asset != null && quote != null) {
            val unitPrice =
                historicalMoney(quote.price.value, snapshot.currency).hiddenIf(
                    hidden && (quote.manual || quote.providerId == null),
                )
            HistoricalNote(
                "Unit price: $unitPrice · " +
                    "${quote.providerId?.value ?: "saved override"}, ${historicalTimestamp(quote.validAtMillis)} UTC",
            )
        }
    }
    if (asset != null && account == null) {
        val perAccount =
            remember(snapshot, asset) {
                snapshot.accounts.mapNotNull { scoped -> scoped.holdings.firstOrNull { it.asset == asset }?.let { scoped.label to it } }
            }
        perAccount.drop(page * HISTORICAL_PAGE_SIZE).take(HISTORICAL_PAGE_SIZE).forEach { (label, holding) ->
            HistoricalRow(
                label,
                historicalQuantity(holding.amount.atomicUnits, holding.asset, snapshot).hiddenIf(hidden),
                holding.value?.let { historicalMoney(it, snapshot.currency).hiddenIf(hidden) } ?: "Unpriced",
            )
        }
        HistoricalPager(page, (page + 1) * HISTORICAL_PAGE_SIZE < perAccount.size) { page = it }
    } else {
        HistoricalPager(page, (page + 1) * HISTORICAL_PAGE_SIZE < rows.size) { page = it }
    }
}

@Composable
internal fun HistoricalAccounts(
    snapshot: TimeMachineSnapshot,
    asset: AssetId?,
    hidden: Boolean,
    onAccount: (AccountId) -> Unit,
) {
    var page by rememberSaveable(snapshot.atMillis, asset?.value) { mutableStateOf(0) }
    if (snapshot.accounts.isEmpty()) HistoricalNote("No accounts in the current scope.")
    snapshot.accounts.drop(page * HISTORICAL_PAGE_SIZE).take(HISTORICAL_PAGE_SIZE).forEach { account ->
        val rows = if (asset == null) account.holdings else account.holdings.filter { it.asset == asset }
        val total = pricingSummary(rows).total
        HistoricalRow(
            account.label,
            account.gaps.joinToString(" · ", transform = ::historicalGap).ifBlank { "Confirmed ledger only" },
            total?.let { historicalMoney(it, snapshot.currency).hiddenIf(hidden) } ?: "—",
        ) { onAccount(account.id) }
    }
    HistoricalPager(page, (page + 1) * HISTORICAL_PAGE_SIZE < snapshot.accounts.size) { page = it }
}

@Composable
internal fun HistoricalActivityList(
    app: PortfolioApplication,
    host: PlatformActions,
    snapshot: TimeMachineSnapshot,
    portfolio: PortfolioId?,
    account: AccountId?,
    asset: AssetId?,
    hidden: Boolean,
) {
    var page by rememberSaveable(snapshot.atMillis, account?.value, asset?.value) { mutableStateOf(0) }
    var rows by remember(snapshot, account, asset, page) { mutableStateOf<HistoricalActivityPage?>(null) }
    var failed by remember(snapshot, account, asset, page) { mutableStateOf(false) }
    LaunchedEffect(app, host, snapshot, portfolio, account, asset, page) {
        rows =
            host.loadOrNull {
                app.timeMachine.activity(snapshot.atMillis, portfolio, account, asset, page * HISTORICAL_PAGE_SIZE, HISTORICAL_PAGE_SIZE)
            }
        failed = rows == null
    }
    val data = rows
    if (data == null) {
        HistoricalNote(if (failed) "Could not read historical activity." else "Loading confirmed activity…")
    } else {
        if (data.items.isEmpty()) HistoricalNote("No confirmed activity for this selection by that time.")
        val labels = remember(snapshot) { snapshot.accounts.associate { it.id to it.label } }
        data.items.forEach { row ->
            Text(
                row.kind.name
                    .lowercase()
                    .replaceFirstChar { it.uppercase() },
                style = MaterialTheme.typography.titleSmall,
            )
            HistoricalNote(historicalTimestamp(row.atMillis) + " UTC")
            row.movements.forEach { movement ->
                HistoricalNote(
                    "${labels[movement.accountId] ?: movement.accountId.value} · " +
                        historicalQuantity(movement.amount.atomicUnits, movement.amount.assetId, snapshot).hiddenIf(hidden),
                )
            }
            HorizontalDivider()
        }
        HistoricalPager(page, data.hasMore) { page = it }
    }
}

@Composable
internal fun HistoricalCostBasis(
    app: PortfolioApplication,
    host: PlatformActions,
    snapshot: TimeMachineSnapshot,
    portfolio: PortfolioId?,
    account: AccountId?,
    asset: AssetId?,
    hidden: Boolean,
) {
    var view by remember(snapshot) { mutableStateOf<AccountingView?>(null) }
    var failed by remember(snapshot) { mutableStateOf(false) }
    LaunchedEffect(app, host, snapshot, portfolio) {
        val calculate = host.loadOrNull { app.timeMachine.prepareAccounting(snapshot.atMillis, portfolio) }
        view =
            calculate?.let {
                loadInsightPart {
                    withContext(Dispatchers.Default) {
                        val job = coroutineContext
                        calculate { job.ensureActive() }
                    }
                }
            }
        failed = view == null
    }
    val report = view
    if (report == null) {
        HistoricalNote(if (failed) "Historical cost basis is unavailable." else "Replaying historical lots…")
        return
    }

    fun included(
        lotAccount: AccountId,
        lotAsset: AssetId,
    ) = (account == null || lotAccount == account) && (asset == null || lotAsset == asset)
    val lots = remember(report, account, asset) { report.report.lots.filter { included(it.account, it.asset) } }
    val realized =
        remember(report, account, asset) {
            report.report.disposals
                .filter { included(it.account, it.asset) }
                .map { it.gain }
        }
    val unrealized =
        remember(report, account, asset) {
            report.report.valuations
                .filter { included(it.lot.account, it.lot.asset) }
                .map { it.unrealizedGain }
        }
    HistoricalNote("${report.report.method.name} · corrected confirmed ledger through this instant")
    if (report.transfersCrossingCutoff.isNotEmpty()) {
        HistoricalNote(
            "This date falls between the two recorded sides of an owned transfer. It does not create a purchase or sale. " +
                "Recorded balances may not match the lot report until both sides post.",
        )
    }
    HistoricalAccountMetric("Remaining basis", lots.map { it.basis }, snapshot.currency, hidden)
    HistoricalAccountMetric("Realized gain", realized, snapshot.currency, hidden)
    HistoricalAccountMetric("Unrealized gain", unrealized, snapshot.currency, hidden)
    if (report.missingTreatments.isNotEmpty() ||
        report.invalidTreatments.isNotEmpty() ||
        report.orderingUncertain.isNotEmpty() ||
        report.currencyMismatch.isNotEmpty() ||
        report.estimatedBasis.isNotEmpty()
    ) {
        HistoricalNote("Some lots or gains have missing, estimated or uncertain evidence. Known subtotals are not whole-portfolio gains.")
    }
    var page by rememberSaveable(snapshot.atMillis, account?.value, asset?.value) { mutableStateOf(0) }
    lots.drop(page * HISTORICAL_PAGE_SIZE).take(HISTORICAL_PAGE_SIZE).forEach { lot ->
        HistoricalRow(
            historicalQuantity(lot.quantity, lot.asset, snapshot).hiddenIf(hidden),
            "Acquired ${historicalTimestamp(lot.acquiredAt)} UTC",
            lot.basis?.let { historicalMoney(it.truncatedDecimal(8), snapshot.currency).hiddenIf(hidden) } ?: "Basis unknown",
        )
    }
    if (lots.isEmpty()) HistoricalNote("No open lots with usable accounting records for this selection.")
    HistoricalPager(page, (page + 1) * HISTORICAL_PAGE_SIZE < lots.size) { page = it }
}

@Composable
private fun HistoricalAccountMetric(
    label: String,
    values: List<Rational?>,
    quote: AssetId,
    hidden: Boolean,
) {
    val known = values.filterNotNull()
    val total = known.takeIf { it.isNotEmpty() }?.fold(Rational.ZERO) { sum, value -> sum + value }
    HistoricalRow(
        label,
        if (known.size < values.size) "${values.size - known.size} components unknown" else "",
        total?.let { historicalMoney(it.truncatedDecimal(8), quote).hiddenIf(hidden) } ?: "—",
    )
}

@Composable
internal fun HistoricalIncomeList(
    snapshot: TimeMachineSnapshot,
    account: AccountId?,
    asset: AssetId?,
    hidden: Boolean,
) {
    val rows = snapshot.income.filter { (account == null || it.key.account == account) && (asset == null || it.key.asset == asset) }
    var page by rememberSaveable(snapshot.atMillis, account?.value, asset?.value) { mutableStateOf(0) }
    HistoricalNote("Net amounts recorded through this time, in their original assets. Rewards may include other income besides staking.")
    if (rows.isEmpty()) HistoricalNote("No confirmed fees or rewards recorded for this selection.")
    val labels = remember(snapshot) { snapshot.accounts.associate { it.id to it.label } }
    rows.drop(page * HISTORICAL_PAGE_SIZE).take(HISTORICAL_PAGE_SIZE).forEach { row ->
        val key = row.key
        Text(labels[key.account] ?: key.account.value, style = MaterialTheme.typography.titleSmall)
        if (row.netFees.sign != 0) HistoricalNote("Fees · " + historicalQuantity(row.netFees, key.asset, snapshot).hiddenIf(hidden))
        if (row.netRewards.sign != 0) {
            HistoricalNote("Rewards · " + historicalQuantity(row.netRewards, key.asset, snapshot).hiddenIf(hidden))
        }
        HorizontalDivider()
    }
    HistoricalPager(page, (page + 1) * HISTORICAL_PAGE_SIZE < rows.size) { page = it }
}

@Composable
private fun HistoricalRow(
    title: String,
    subtitle: String,
    value: String,
    onClick: (() -> Unit)? = null,
) {
    val action = if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClick = onClick)
    Column(Modifier.fillMaxWidth().then(action)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge)
                if (subtitle.isNotBlank()) HistoricalNote(subtitle)
            }
            Text(value, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(0.45f))
        }
        HorizontalDivider()
    }
}

@Composable
private fun HistoricalPager(
    page: Int,
    more: Boolean,
    onPage: (Int) -> Unit,
) {
    if (page == 0 && !more) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { onPage(page - 1) }, enabled = page > 0) { Text("Previous results") }
        TextButton(onClick = { onPage(page + 1) }, enabled = more) { Text("Next results") }
    }
}

@Composable
internal fun HistoricalNote(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

internal fun historicalMoney(
    value: ExactDecimal,
    currency: AssetId,
): String =
    if (currency == BITCOIN_ASSET) {
        formatUnits(value.rescale(8, Rounding.HALF_EVEN).coefficient, 8) + " BTC"
    } else {
        money(value, currency)
    }

private fun historicalQuantity(
    units: ExactInteger,
    asset: AssetId,
    snapshot: TimeMachineSnapshot,
): String =
    snapshot.metadata[asset]?.let { "${formatUnits(units, it.decimals)} ${it.symbol}" }
        ?: "$units atomic units · ${asset.value}"

private fun historicalGap(gap: HistoricalGap): String =
    when (gap) {
        HistoricalGap.NO_CONFIRMED_ACTIVITY -> "No confirmed activity by this time"
        HistoricalGap.BEFORE_EXCHANGE_HISTORY -> "Before saved exchange history"
        HistoricalGap.EXCHANGE_HISTORY_INCOMPLETE -> "Exchange history incomplete"
        HistoricalGap.SOLANA_HISTORY_INCOMPLETE -> "Solana history incomplete"
        HistoricalGap.REPORTED_BALANCE_UNEXPLAINED -> "Reported balance differs from recorded history"
        HistoricalGap.UNSUPPORTED_FUTURES -> "Historical futures positions unavailable"
    }
