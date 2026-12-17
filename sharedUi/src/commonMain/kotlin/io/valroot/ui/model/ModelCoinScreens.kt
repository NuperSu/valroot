package io.valroot.ui.model

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class ModelCoinTab(
    val label: String,
    internal val testName: String = label,
) {
    GENERAL("Overview", "General"),
    TRANSACTIONS("Activity", "Transactions"),
    ALERTS("Alerts"),
    ORDER_BOOK("Order book"),
}

data class ModelMetric(
    val label: String,
    val value: String,
    val tone: ModelChangeTone = ModelChangeTone.NEUTRAL,
)

data class ModelTransactionCard(
    val id: String,
    val kind: String,
    val dateAndSource: String,
    val from: String,
    val to: String,
    val amount: String,
    val fee: String,
    val worthNow: String,
    val worthThen: String,
    val account: String = "—",
    val consideration: String? = null,
)

data class ModelAlertRule(
    val id: String,
    val title: String,
    val description: String,
    val enabled: Boolean,
    val source: String,
)

data class ModelOrderRow(
    val amountBid: String,
    val bid: String,
    val ask: String,
    val amountAsk: String,
)

data class ModelCoinDetailState(
    val ticker: String,
    val mark: String,
    val logoColor: Color,
    /** Coin ID used to find the provider logo. */
    val coinId: String = "",
    val portfolio: String,
    val metrics: List<ModelMetric>,
    val breakdownExpanded: Boolean,
    val tab: ModelCoinTab,
    val price: String,
    val change: String,
    val priceSource: String,
    val selectedRange: String,
    val chartPoints: List<Float?>,
    val chartTopLabel: String,
    val chartBottomLabel: String,
    val transactionMetrics: List<ModelMetric>,
    val transactions: List<ModelTransactionCard>,
    val alerts: List<ModelAlertRule>,
    val orderSource: String,
    val orderRows: List<ModelOrderRow>,
    val enabledRanges: Set<String> = COIN_RANGES.toSet(),
    val transactionEmpty: String = "No transactions",
    /** Why new alerts cannot be added; shown in the Alerts tab. */
    val alertsUnavailable: String? = null,
    /** Footer under the alert list: how often this device checks prices. */
    val alertCheckNote: String = ALERT_CHECK_NOTE,
    /** Result of the last alert change that failed. */
    val alertNotice: String? = null,
    val orderUnavailable: String? = null,
    /** True while the user must allow Kraken order books before any are requested. */
    val orderConsentNeeded: Boolean = false,
    /** Result of the last order book setting change that failed. */
    val orderNotice: String? = null,
    /** The last order book request failed; the message is shown above the last loaded rows. */
    val orderIssue: String? = null,
    /** The shown book is older than 30 seconds or the last request failed. */
    val orderOutOfDate: Boolean = false,
    val canAddTransaction: Boolean = true,
    val canAddAlert: Boolean = false,
    val changeTone: ModelChangeTone = ModelChangeTone.POSITIVE,
    val changeSource: String? = null,
    val hasHolding: Boolean = true,
    val orderAmountUnit: String = ticker,
    val bidHeader: String = "Bid",
    val askHeader: String = "Ask",
    val coinName: String = ticker,
    val smoothChart: Boolean = false,
    /** Prices and times for the interactive chart; without it the plain [chartPoints] line is drawn. */
    val chart: ChartData? = null,
    val chartStyle: ChartStyle = ChartStyle.LINE,
    /** Under the chart: where its candles come from, or why it shows a line instead. */
    val chartNote: String? = null,
    /** Candles for the chosen range are loading: the chart dims the previous ones, or stays empty until the first arrive. */
    val chartLoading: Boolean = false,
    /** The held coin on each chain, shown under the portfolio name when the coin is held on more than one chain. */
    val chainRows: List<ModelChainRow> = emptyList(),
    val positionMetrics: List<ModelMetric> = emptyList(),
    val marketMetrics: List<ModelMetric> = emptyList(),
    val favorite: Boolean = false,
)

data class ModelChainRow(
    val chain: String,
    val quantity: String,
    val value: String,
)

data class ModelCoinDetailActions(
    val onBreakdown: (Boolean) -> Unit,
    val onTab: (ModelCoinTab) -> Unit,
    val onRange: (String) -> Unit,
    val onAddTransaction: () -> Unit,
    val onTransaction: (String) -> Unit = {},
    val onAddAlert: () -> Unit = {},
    val onChartStyle: ((ChartStyle) -> Unit)? = null,
    val onAlertEnabled: (String, Boolean) -> Unit = { _, _ -> },
    /** Opens the editor for an existing alert. */
    val onAlertOpen: (String) -> Unit = {},
    val onOrderConsent: () -> Unit = {},
    val onOrderRetry: () -> Unit = {},
    val onAddSource: (() -> Unit)? = null,
    val onToggleFavorite: (() -> Unit)? = null,
)

/** Footer under the alert list on hosts that check every 5 minutes while Valroot is open. */
const val ALERT_CHECK_NOTE = "Price checks use CoinGecko’s top 250 about every 5 minutes while Valroot is open."

internal const val ORDER_BOOK_CONSENT_NOTE =
    "This shared Kraken setting enables order books and chart candles CoinGecko lacks. Kraken receives the trading pair and your IP address."

@Composable
private fun DetailMetric(
    metric: ModelMetric,
    modifier: Modifier = Modifier,
) {
    val c = MaterialTheme.colorScheme
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(metric.label, color = c.onSurfaceVariant, fontSize = 11.sp)
        // One line that shrinks to fit: a figure never breaks in the middle of its digits.
        BasicText(
            metric.value,
            style =
                TextStyle(
                    color =
                        when (metric.tone) {
                            ModelChangeTone.POSITIVE -> c.primary
                            ModelChangeTone.NEGATIVE -> c.error
                            else -> c.onSurface
                        },
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                ),
            maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = 15.sp),
        )
    }
}

@Composable
private fun MetricRows(metrics: List<ModelMetric>) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        // Three figures per row, or two where enlarged text leaves less than about 100 dp for each.
        val columns = if (maxWidth >= 300.dp * LocalDensity.current.fontScale) 3 else 2
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            metrics.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth()) {
                    row.forEach { DetailMetric(it, Modifier.weight(1f)) }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
fun ColumnScope.ModelCoinDetail(
    state: ModelCoinDetailState,
    actions: ModelCoinDetailActions,
    transactionControls: @Composable () -> Unit = {},
    transactionFooter: @Composable () -> Unit = {},
) {
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ModelCoinLogo(
                ModelCoinIdentity(state.ticker, state.coinName, state.logoColor, state.mark, state.coinId.ifEmpty { state.ticker }),
            )
            Column(Modifier.weight(1f)) {
                Text(
                    state.coinName,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { heading() },
                )
                if (state.coinName != state.ticker) {
                    Text(state.ticker, style = MaterialTheme.typography.labelMedium, color = c.onSurfaceVariant)
                }
            }
            actions.onToggleFavorite?.let { toggle ->
                IconButton(
                    onClick = toggle,
                    modifier =
                        Modifier
                            .testTag("coin-detail-favorite")
                            .semantics {
                                contentDescription =
                                    if (state.favorite) "Remove ${state.coinName} from Favorites" else "Add ${state.coinName} to Favorites"
                                stateDescription = if (state.favorite) "Favorite" else "Not favorite"
                            },
                ) {
                    Text(
                        if (state.favorite) "★" else "☆",
                        modifier = Modifier.clearAndSetSemantics {},
                        color = if (state.favorite) c.primary else c.onSurfaceVariant,
                        fontSize = 24.sp,
                    )
                }
            }
        }
        if (state.tab == ModelCoinTab.GENERAL) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    if (state.hasHolding) "Unit price used for valuation" else "Market price",
                    style = MaterialTheme.typography.labelMedium,
                    color = c.onSurfaceVariant,
                )
                Text(
                    state.price,
                    style = MaterialTheme.typography.headlineLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.testTag("coin-unit-price"),
                )
                Text(state.priceSource, color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
        CoinDetailTabs(state.tab, actions.onTab)
        HorizontalDivider(color = c.outlineVariant)
    }
    when (state.tab) {
        ModelCoinTab.GENERAL -> {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val wide = state.hasHolding && maxWidth >= 750.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
                if (wide) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        Column(Modifier.weight(2f)) { CoinPriceHistory(state, actions) }
                        Column(Modifier.weight(1f)) { CoinPosition(state, actions) }
                    }
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                        CoinPriceHistory(state, actions)
                        CoinPosition(state, actions)
                    }
                }
            }
            val market = state.marketMetrics.ifEmpty { if (state.hasHolding) emptyList() else state.metrics }
            if (market.isNotEmpty()) {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Market snapshot", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
                    MetricRows(market)
                }
            }
        }
        ModelCoinTab.TRANSACTIONS -> {
            val availableMetrics = state.transactionMetrics.filter { it.value != "—" }
            if (availableMetrics.isNotEmpty()) {
                androidx.compose.foundation.layout.FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    availableMetrics.forEach { metric ->
                        Text("${metric.label}: ${metric.value}", color = c.onSurfaceVariant, fontSize = 12.sp)
                    }
                }
            }
            transactionControls()
            val add = if (state.canAddTransaction) actions.onAddTransaction else actions.onAddSource
            if (add != null) {
                TextButton(
                    onClick = add,
                    modifier = Modifier.testTag("detail-add-transaction"),
                ) {
                    Text(
                        if (state.canAddTransaction) "New transaction" else "Add a source",
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            if (state.transactions.isEmpty()) Text(state.transactionEmpty, color = c.onSurfaceVariant)
            // A wide window lists one row per transaction; its details open on click, like a card's.
            androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
                if (maxWidth >= COMPACT_TRANSACTIONS_WIDTH) {
                    if (state.transactions.isNotEmpty()) TransactionRows(state.transactions, actions.onTransaction)
                } else {
                    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
                        state.transactions.forEach { transaction ->
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(
                                        transaction.kind,
                                        color = c.onSurface,
                                        fontSize = 12.sp,
                                        modifier =
                                            Modifier
                                                .border(1.dp, c.tertiary, CircleShape)
                                                .padding(horizontal = 13.dp, vertical = 7.dp),
                                    )
                                    Text(transaction.dateAndSource, color = c.onSurfaceVariant, fontSize = 12.sp)
                                }
                                Column(
                                    Modifier
                                        .fillMaxWidth()
                                        .background(c.surface, RoundedCornerShape(14.dp))
                                        .clickable(role = Role.Button) {
                                            actions.onTransaction(transaction.id)
                                        }.testTag("transaction-card-${transaction.id}")
                                        .padding(16.dp),
                                    verticalArrangement = Arrangement.spacedBy(14.dp),
                                ) {
                                    listOf(
                                        listOf("From" to transaction.from, "Amount" to transaction.amount),
                                        listOf("To" to transaction.to, "Fee" to transaction.fee),
                                        listOf("Worth Now" to transaction.worthNow, "Worth Then" to transaction.worthThen),
                                    ).forEach { pair ->
                                        Row(Modifier.fillMaxWidth()) {
                                            pair.forEach { (label, value) ->
                                                DetailMetric(ModelMetric(label, value), Modifier.weight(1f))
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
            transactionFooter()
        }
        ModelCoinTab.ALERTS -> {
            TextButton(onClick = actions.onAddAlert, enabled = state.canAddAlert, modifier = Modifier.testTag("alert-add")) {
                Text("＋  Add New Alert", color = if (state.canAddAlert) c.onSurface else c.onSurfaceVariant, fontWeight = FontWeight.Bold)
            }
            if (state.alerts.isEmpty()) {
                Text(
                    "Get notified when ${state.ticker} rises above or falls below a price, or moves by a percentage you choose.",
                    color = c.onSurfaceVariant,
                    fontSize = 13.sp,
                )
            }
            state.alertsUnavailable?.let { Text(it, color = c.onSurfaceVariant, fontSize = 12.sp) }
            state.alertNotice?.let { Text(it, color = c.error, fontSize = 12.sp) }
            state.alerts.forEach { rule ->
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(
                        Modifier
                            .weight(1f)
                            .clickable(role = Role.Button) { actions.onAlertOpen(rule.id) }
                            .testTag("alert-row-${rule.id}")
                            .padding(end = 12.dp),
                    ) {
                        Text(rule.title, fontWeight = FontWeight.SemiBold)
                        Text(rule.description, color = c.onSurfaceVariant, fontSize = 12.sp)
                        Text(rule.source, color = c.onSurfaceVariant, fontSize = 12.sp)
                    }
                    // The switch sits beside the row's clickable text, so it carries its own name instead of merging with it.
                    Switch(
                        rule.enabled,
                        { actions.onAlertEnabled(rule.id, it) },
                        modifier =
                            Modifier
                                .semantics { contentDescription = "Enable ${rule.title} alert" }
                                .testTag("alert-switch-${rule.id}"),
                    )
                }
            }
            Text(
                state.alertCheckNote,
                color = c.onSurfaceVariant,
                fontSize = 12.sp,
                lineHeight = 17.sp,
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        ModelCoinTab.ORDER_BOOK -> {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(0.dp)) {
                state.orderNotice?.let { Text(it, color = c.error, fontSize = 12.sp) }
                if (state.orderConsentNeeded) {
                    Text(ORDER_BOOK_CONSENT_NOTE, color = c.onSurfaceVariant, fontSize = 12.sp, lineHeight = 17.sp)
                    androidx.compose.material3.OutlinedButton(
                        onClick = actions.onOrderConsent,
                        modifier = Modifier.padding(top = 8.dp).testTag("order-consent"),
                    ) {
                        Text("Load order book from Kraken", color = c.onSurface, fontWeight = FontWeight.Bold)
                    }
                }
                state.orderUnavailable?.let { Text(it, color = c.onSurfaceVariant, fontSize = 12.sp) }
                if (state.orderSource.isNotEmpty()) Text(state.orderSource, color = c.onSurfaceVariant, fontSize = 12.sp)
                if (state.orderOutOfDate || state.orderIssue != null) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            if (state.orderOutOfDate) {
                                Text("Out of date", color = c.error, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                            state.orderIssue?.let { Text(it, color = c.onSurfaceVariant, fontSize = 12.sp) }
                        }
                        TextButton(onClick = actions.onOrderRetry, modifier = Modifier.testTag("order-retry")) { Text("Retry") }
                    }
                }
                if (state.orderRows.isNotEmpty()) {
                    BoxWithConstraints(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 540.dp).fillMaxWidth()) {
                        val compact = maxWidth < 500.dp * LocalDensity.current.fontScale
                        Column {
                            if (compact) {
                                CompactOrderBookHeading(
                                    Modifier.padding(vertical = 8.dp).testTag("order-column-headings"),
                                    state.bidHeader,
                                    state.askHeader,
                                    state.orderAmountUnit,
                                )
                            } else {
                                OrderBookLine(
                                    Modifier.padding(vertical = 8.dp).testTag("order-column-headings"),
                                    "Amount (${state.orderAmountUnit})",
                                    state.bidHeader,
                                    state.askHeader,
                                    "Amount (${state.orderAmountUnit})",
                                    c.primary,
                                    c.error,
                                )
                            }
                            Column(
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 252.dp)
                                    .verticalScroll(rememberScrollState())
                                    .testTag("order-levels"),
                            ) {
                                state.orderRows.forEachIndexed { index, row ->
                                    val rowModifier =
                                        Modifier
                                            .background(if (index % 2 == 0) c.surface else Color.Transparent)
                                            .padding(vertical = 5.dp)
                                            .testTag("order-row-$index")
                                    if (compact) {
                                        CompactOrderBookRow(rowModifier, row, state.orderAmountUnit, c.primary, c.error)
                                    } else {
                                        OrderBookLine(rowModifier, row.amountBid, row.bid, row.ask, row.amountAsk, c.primary, c.error)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CoinPriceHistory(
    state: ModelCoinDetailState,
    actions: ModelCoinDetailActions,
) {
    val c = MaterialTheme.colorScheme
    val changeColor =
        when (state.changeTone) {
            ModelChangeTone.POSITIVE -> c.primary
            ModelChangeTone.NEGATIVE -> c.error
            else -> c.onSurfaceVariant
        }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        androidx.compose.foundation.layout.FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text("Price history", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            Text(
                listOfNotNull(state.change.takeUnless { it.isBlank() }, state.changeSource).joinToString(" · "),
                color = changeColor,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
            )
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val fits = maxWidth / COIN_RANGES.size >= 36.dp * LocalDensity.current.fontScale
            Row(if (fits) Modifier.fillMaxWidth() else Modifier.horizontalScroll(rememberScrollState())) {
                COIN_RANGES.forEach { range ->
                    if (fits) {
                        CoinRangeChip(range, state, actions, Modifier.weight(1f), 0.dp)
                    } else {
                        CoinRangeChip(range, state, actions, Modifier, 12.dp)
                    }
                }
            }
        }
        actions.onChartStyle?.let { onStyle ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { ChartStyleToggle(state.chartStyle, onStyle) }
        }
        when {
            state.chart != null ->
                ModelInteractiveChart(
                    state.chart,
                    state.chartStyle,
                    Modifier
                        .fillMaxWidth()
                        .height(182.dp)
                        .alpha(if (state.chartLoading) .4f else 1f)
                        .testTag("coin-chart"),
                    smooth = state.smoothChart,
                )
            state.chartLoading ->
                Text(
                    "Loading price history…",
                    style = MaterialTheme.typography.bodySmall,
                    color = c.onSurfaceVariant,
                    modifier = Modifier.testTag("coin-chart-loading"),
                )
            state.chartPoints.isNotEmpty() -> DetailChart(state.chartPoints, state.chartTopLabel, state.chartBottomLabel, state.smoothChart)
            state.chartNote == null ->
                Text("Not enough prices for this range.", color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        state.chartNote?.let {
            Text(it, color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("coin-chart-note"))
        }
    }
}

@Composable
private fun CoinPosition(
    state: ModelCoinDetailState,
    actions: ModelCoinDetailActions,
) {
    val c = MaterialTheme.colorScheme
    if (!state.hasHolding) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(state.portfolio, color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.canAddTransaction) {
                    TextButton(onClick = actions.onAddTransaction) { Text("Add a ${state.ticker} transaction") }
                } else {
                    actions.onAddSource?.let { TextButton(onClick = it) { Text("Add a source") } }
                }
                CoinPriceAlertButton(state, actions)
            }
        }
        return
    }
    MarketCard(Modifier.testTag("coin-position"), gap = 10) {
        Text("Your position", style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
        Text(state.portfolio, color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        state.positionMetrics.forEach { metric ->
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(metric.label, color = c.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                Text(metric.value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
            }
        }
        if (state.chainRows.isNotEmpty()) {
            Column(Modifier.fillMaxWidth().testTag("coin-chains"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Where it’s held", color = c.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                state.chainRows.forEach { row ->
                    Row(
                        Modifier.fillMaxWidth().testTag("coin-chain-${row.chain}"),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(row.chain, style = MaterialTheme.typography.bodyMedium)
                            Text(row.quantity, color = c.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        }
                        Text(row.value, style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        if (state.metrics.isNotEmpty()) {
            TextButton(onClick = { actions.onBreakdown(!state.breakdownExpanded) }) {
                Text(if (state.breakdownExpanded) "Hide cost basis & gains" else "Show cost basis & gains")
            }
            if (state.breakdownExpanded) MetricRows(state.metrics)
        }
        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { actions.onTab(ModelCoinTab.TRANSACTIONS) }) { Text("View activity") }
            CoinPriceAlertButton(state, actions)
        }
    }
}

@Composable
private fun CoinPriceAlertButton(
    state: ModelCoinDetailState,
    actions: ModelCoinDetailActions,
) {
    TextButton(
        onClick = {
            actions.onTab(ModelCoinTab.ALERTS)
            if (state.canAddAlert) actions.onAddAlert()
        },
        modifier = Modifier.testTag("coin-alert-shortcut"),
    ) {
        Text(if (state.canAddAlert) "Set a price alert" else "Price alerts")
    }
}

@Composable
private fun DetailChart(
    points: List<Float?>,
    top: String,
    bottom: String,
    smooth: Boolean,
) {
    val c = MaterialTheme.colorScheme
    val line = trendColor(points.map { it?.toDouble() }, c.primary, c.error)
    Box(Modifier.fillMaxWidth().height(220.dp)) {
        Canvas(Modifier.fillMaxSize().padding(vertical = 20.dp)) {
            repeat(2) { row ->
                val y = size.height * row
                var x = 0f
                while (x < size.width) {
                    drawLine(c.onSurfaceVariant, Offset(x, y), Offset(x + 1, y), 1f)
                    x += 4.dp.toPx()
                }
            }
            var start = 0
            while (start < points.size) {
                while (start < points.size && points[start] == null) start++
                var end = start
                while (end < points.size && points[end] != null) end++
                if (end - start >= 2) {
                    val path = Path()
                    for (i in start until end) {
                        val x = size.width * i / points.lastIndex
                        val y = size.height * (1f - points[i]!!)
                        if (i == start) {
                            path.moveTo(x, y)
                        } else {
                            val px = size.width * (i - 1) / points.lastIndex
                            val py = size.height * (1f - points[i - 1]!!)
                            if (smooth) path.cubicTo((px + x) / 2, py, (px + x) / 2, y, x, y) else path.lineTo(x, y)
                        }
                    }
                    val area =
                        Path().apply {
                            addPath(path)
                            lineTo(size.width * (end - 1) / points.lastIndex, size.height)
                            lineTo(
                                size.width * start / points.lastIndex,
                                size.height,
                            )
                            close()
                        }
                    drawPath(area, Brush.verticalGradient(listOf(line.copy(alpha = .2f), line.copy(alpha = 0f))))
                    drawPath(path, line, style = Stroke(1.6.dp.toPx()))
                }
                start = end + 1
            }
        }
        Text(top, color = c.onSurfaceVariant, fontSize = 10.sp, modifier = Modifier.align(Alignment.TopEnd))
        Text(bottom, color = c.onSurfaceVariant, fontSize = 10.sp, modifier = Modifier.align(Alignment.BottomEnd))
    }
}

/**
 * Price and amount pairs for bids and asks, aligned with their pinned column headings.
 */
@Composable
private fun OrderBookLine(
    modifier: Modifier,
    bidAmount: String,
    bid: String,
    ask: String,
    askAmount: String,
    bidColor: Color,
    askColor: Color,
) {
    Row(modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OrderBookCell(bidAmount, Modifier.weight(1f), MaterialTheme.colorScheme.onSurface, TextAlign.End)
            OrderBookCell(bid, Modifier.weight(1f), bidColor, TextAlign.End)
        }
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OrderBookCell(ask, Modifier.weight(1f), askColor, TextAlign.Start)
            OrderBookCell(askAmount, Modifier.weight(1f), MaterialTheme.colorScheme.onSurface, TextAlign.Start)
        }
    }
}

@Composable
private fun OrderBookCell(
    text: String,
    modifier: Modifier,
    color: Color,
    align: TextAlign,
) {
    Text(text, modifier, color = color, fontSize = 12.sp, textAlign = align, maxLines = 1)
}

/** Coin chart ranges, shortest first. */
internal val COIN_RANGES =
    io.valroot.core.market.CandleRange.entries
        .map { it.label }

/** One coin chart range chip. */
@Composable
private fun CoinRangeChip(
    range: String,
    state: ModelCoinDetailState,
    actions: ModelCoinDetailActions,
    modifier: Modifier,
    labelPadding: androidx.compose.ui.unit.Dp,
) {
    val c = MaterialTheme.colorScheme
    Text(
        range,
        textAlign = TextAlign.Center,
        maxLines = 1,
        color =
            if (range in state.enabledRanges && range == state.selectedRange) {
                c.onSurface
            } else {
                c.onSurfaceVariant
            },
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        modifier =
            modifier
                .clip(CircleShape)
                .background(
                    if (range ==
                        state.selectedRange
                    ) {
                        c.surfaceVariant
                    } else {
                        Color.Transparent
                    },
                ).selectable(
                    selected = range == state.selectedRange,
                    enabled =
                        range in state.enabledRanges,
                    role = Role.RadioButton,
                ) { actions.onRange(range) }
                .padding(horizontal = labelPadding, vertical = 9.dp),
    )
}

/** From this width transactions are listed as rows, not cards. */
private val COMPACT_TRANSACTIONS_WIDTH = 720.dp

/** One row per transaction: kind, date and source, account, amount and its worth now; a click opens its details. */
@Composable
private fun TransactionRows(
    transactions: List<ModelTransactionCard>,
    onOpen: (String) -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val amountLabel = "Amount"
    val worthLabel = "Worth now"
    val columnSpacing = Arrangement.spacedBy(12.dp)
    val kindWidth = 110.dp
    val dateWeight = 1.2f
    val accountsWeight = 1f
    val amountWeight = 1f
    val worthWeight = 0.6f
    Column(Modifier.fillMaxWidth().background(c.surface, RoundedCornerShape(14.dp))) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = columnSpacing,
        ) {
            Text("Type", color = c.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.width(kindWidth))
            Text("Date / source", color = c.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.weight(dateWeight))
            Text("Account", color = c.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.weight(accountsWeight))
            Text(amountLabel, color = c.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.weight(amountWeight))
            Text(worthLabel, color = c.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.weight(worthWeight))
        }
        transactions.forEach { transaction ->
            androidx.compose.material3.HorizontalDivider(color = c.surfaceVariant)
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button) { onOpen(transaction.id) }
                    .testTag("transaction-card-${transaction.id}")
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = columnSpacing,
            ) {
                Text(
                    transaction.kind,
                    color = c.onSurface,
                    fontSize = 12.sp,
                    maxLines = 1,
                    modifier =
                        Modifier
                            .width(kindWidth)
                            .border(1.dp, c.tertiary, CircleShape)
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                )
                Text(transaction.dateAndSource, color = c.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.weight(dateWeight))
                Text(
                    transaction.account,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                    modifier = Modifier.weight(accountsWeight),
                )
                Column(Modifier.weight(amountWeight)) {
                    Text(
                        transaction.amount,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        modifier =
                            Modifier.clearAndSetSemantics {
                                contentDescription = "$amountLabel ${transaction.amount}"
                            },
                    )
                    transaction.consideration?.let { Text(it, color = c.onSurfaceVariant, fontSize = 12.sp) }
                }
                Text(
                    transaction.worthNow,
                    fontSize = 13.sp,
                    color = c.onSurfaceVariant,
                    modifier =
                        Modifier.weight(worthWeight).clearAndSetSemantics {
                            contentDescription = "$worthLabel ${transaction.worthNow}"
                        },
                )
            }
        }
    }
}
