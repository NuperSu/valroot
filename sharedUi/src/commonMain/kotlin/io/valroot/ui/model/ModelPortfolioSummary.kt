package io.valroot.ui.model

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.valroot.ui.TouchTarget
import io.valroot.ui.ValrootColors
import io.valroot.ui.ValrootShape
import io.valroot.ui.tabular

/** Preformatted values and normalized chart observations supplied by the host. */
data class ModelPortfolioSummaryState(
    val balance: String,
    val currency: String,
    val change: String,
    val percentChange: String,
    val selectedRange: String,
    val chartPoints: List<Float?>,
    val changeTone: ModelChangeTone = ModelChangeTone.NEUTRAL,
    val smoothChart: Boolean = false,
    val enabledRanges: Set<String> = setOf("1H", "1D", "1W", "1M", "YTD", "1Y", "ALL"),
    val chartTopLabel: String,
    val chartBottomLabel: String,
    val ranges: List<String> = listOf("1H", "1D", "1W", "1M", "YTD", "1Y", "ALL"),
    val changeLabel: String? = null,
    /** What the change owes to balances recorded activity does not account for, already formatted. */
    val changeNote: String? = null,
    val changeIncludesMovements: Boolean = false,
    val historyCoverage: String? = null,
    val compactChart: Boolean = false,
    /** The total in the secondary currency from Settings, already formatted. */
    val secondaryBalance: String? = null,
    val showChart: Boolean = true,
    /** Amounts are already replaced by the caller; this only selects the eye icon. */
    val amountsHidden: Boolean = false,
    /** Values and times for the interactive chart; without it the plain [chartPoints] line is drawn. */
    val chart: ChartData? = null,
    /** A new range is loading; the previous chart and change stay visible, dimmed. */
    val loading: Boolean = false,
    val balanceLabel: String = "Portfolio value",
    /** Separate current valuation provenance from the selected chart range's coverage. */
    val valuationNote: String? = null,
    val historyError: Boolean = false,
)

enum class ModelChangeTone { POSITIVE, NEGATIVE, NEUTRAL }

data class ModelSummaryColors(
    val foreground: Color = Color(0xFFF5F5F5),
    val muted: Color = Color(0xFF969696),
    val capsule: Color = Color(0xFF252525),
    val positive: Color = Color(0xFF38DC5B),
    val negative: Color = Color(0xFFFF5268),
    val selected: Color = positive,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelPortfolioSummary(
    state: ModelPortfolioSummaryState,
    wide: Boolean,
    short: Boolean,
    onRangeSelected: (String) -> Unit,
    onExplain: (() -> Unit)? = null,
    onCurrency: (() -> Unit)? = null,
    onToggleAmounts: (() -> Unit)? = null,
    currencyMenuContent: @Composable () -> Unit = {},
    colors: ModelSummaryColors =
        ModelSummaryColors(
            foreground = MaterialTheme.colorScheme.onSurface,
            muted = MaterialTheme.colorScheme.onSurfaceVariant,
            capsule = ValrootColors.current.selectedSurface,
            positive = ValrootColors.current.positive,
            negative = ValrootColors.current.negative,
            selected = MaterialTheme.colorScheme.primary,
        ),
    onChartCursorTime: ((Long) -> Unit)? = null,
) {
    val changeColor =
        when (state.changeTone) {
            ModelChangeTone.POSITIVE -> colors.positive
            ModelChangeTone.NEGATIVE -> colors.negative
            ModelChangeTone.NEUTRAL -> colors.muted
        }
    val theme = MaterialTheme.typography
    val showChartPlaceholder =
        state.showChart && state.chart == null && state.chartPoints.count { it != null } < 2
    val chartHeight =
        when {
            short -> 110.dp
            state.compactChart -> 108.dp
            wide -> 224.dp
            else -> 165.dp
        }
    Column(
        Modifier.fillMaxWidth().testTag("portfolio-summary"),
        verticalArrangement = Arrangement.spacedBy(if (wide) 10.dp else 5.dp),
    ) {
        // Controls sit above the large number instead of squeezing it horizontally.
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    state.balanceLabel,
                    color = colors.muted,
                    style = theme.labelLarge,
                    modifier = Modifier.testTag("portfolio-balance-label"),
                )
                state.valuationNote?.let {
                    Text(it, color = colors.muted, style = theme.bodySmall, modifier = Modifier.testTag("portfolio-price-coverage"))
                }
            }
            if (onCurrency != null) {
                Box {
                    TextButton(
                        onClick = onCurrency,
                        modifier =
                            Modifier
                                .testTag("portfolio-currency")
                                .semantics { stateDescription = "Display currency" },
                    ) { Text(state.currency, fontWeight = FontWeight.Medium, maxLines = 1) }
                    currencyMenuContent()
                }
            } else {
                Text(state.currency, color = colors.muted, style = theme.labelLarge, maxLines = 1)
            }
            onToggleAmounts?.let { toggle ->
                TouchTarget(
                    target =
                        Modifier
                            .clip(CircleShape)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = if (state.amountsHidden) "Show amounts" else "Hide amounts",
                                onClick = toggle,
                            ).semantics {
                                contentDescription = if (state.amountsHidden) "Show amounts" else "Hide amounts"
                                stateDescription = if (state.amountsHidden) "Amounts hidden" else "Amounts shown"
                            }.testTag("balance-visibility"),
                ) {
                    Canvas(Modifier.size(25.dp).padding(3.dp)) { drawEye(colors.muted, closed = state.amountsHidden) }
                }
            }
        }

        PortfolioBalance(state.balance, colors.foreground, wide)
        state.secondaryBalance?.let {
            Text(
                it,
                color = colors.muted,
                style = theme.bodyMedium.tabular,
                modifier = Modifier.testTag("portfolio-secondary-balance"),
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val label =
                when {
                    state.loading && (state.chart != null || state.changeIncludesMovements || state.chartPoints.any { it != null }) ->
                        "Previous history shown · loading ${state.selectedRange}…"
                    state.loading -> "Updating ${state.selectedRange} history…"
                    state.historyError -> "History unavailable · ${state.selectedRange}"
                    else -> state.changeLabel ?: "Value change · ${state.selectedRange}"
                }
            Text(label, color = colors.muted, style = theme.labelMedium, modifier = Modifier.testTag("portfolio-range-status"))
            FlowRow(
                Modifier.testTag("portfolio-value-change"),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    state.change,
                    color = if (state.loading || state.historyError) colors.muted else changeColor,
                    style = theme.titleMedium.tabular,
                )
                if (state.percentChange != "—") {
                    Text(
                        state.percentChange,
                        color = if (state.loading || state.historyError) colors.muted else changeColor,
                        style = theme.titleMedium.tabular.copy(fontWeight = FontWeight.Normal),
                    )
                }
            }
            if (state.changeIncludesMovements) {
                Text("Includes deposits and withdrawals · not an investment return", color = colors.muted, style = theme.bodySmall)
            }
        }

        PortfolioRangeControls(state, colors, wide, onRangeSelected)
        if (state.showChart && state.chart != null) {
            // A portfolio's value is not traded, so it has no candles: always a line.
            ModelInteractiveChart(
                state.chart,
                ChartStyle.LINE,
                Modifier
                    .testTag("portfolio-chart")
                    .alpha(if (state.loading || state.historyError) .55f else 1f)
                    .fillMaxWidth()
                    .height(chartHeight),
                tint = colors.positive,
                falling = colors.negative,
                smooth = state.smoothChart,
                onCursorTime = onChartCursorTime,
            )
        } else if (state.showChart && state.chartPoints.count { it != null } >= 2) {
            Box(
                Modifier.testTag("portfolio-chart").fillMaxWidth().height(chartHeight),
            ) {
                Canvas(Modifier.fillMaxSize().padding(vertical = 20.dp)) {
                    val values = state.chartPoints
                    val trend = trendColor(values.map { it?.toDouble() }, colors.positive, colors.negative)
                    if (values.size >= 2) {
                        repeat(2) { row ->
                            val y = size.height * row
                            var x = 0f
                            while (x < size.width) {
                                drawLine(colors.muted, Offset(x, y), Offset(x + 1, y), 1f)
                                x += 4.dp.toPx()
                            }
                        }
                        var start = 0
                        while (start < values.size) {
                            while (start < values.size && values[start] == null) start++
                            var end = start
                            while (end < values.size && values[end] != null) end++
                            if (end - start >= 2) {
                                val path = Path()
                                for (i in start until end) {
                                    val x = size.width * i / values.lastIndex
                                    val y = size.height * (1 - values[i]!!)
                                    if (i == start) {
                                        path.moveTo(x, y)
                                    } else {
                                        val px = size.width * (i - 1) / values.lastIndex
                                        val py = size.height * (1 - values[i - 1]!!)
                                        if (state.smoothChart) path.cubicTo((px + x) / 2, py, (px + x) / 2, y, x, y) else path.lineTo(x, y)
                                    }
                                }
                                val area =
                                    Path().apply {
                                        addPath(path)
                                        lineTo(size.width * (end - 1) / values.lastIndex, size.height)
                                        lineTo(size.width * start / values.lastIndex, size.height)
                                        close()
                                    }
                                drawPath(
                                    area,
                                    Brush.verticalGradient(listOf(trend.copy(alpha = .12f), trend.copy(alpha = 0f))),
                                )
                                drawPath(path, trend, style = Stroke(1.6.dp.toPx()))
                            }
                            start = end + 1
                        }
                    }
                }
                Text(state.chartTopLabel, color = colors.muted, fontSize = 10.sp, modifier = Modifier.align(Alignment.TopEnd))
                Text(state.chartBottomLabel, color = colors.muted, fontSize = 10.sp, modifier = Modifier.align(Alignment.BottomEnd))
            }
        }
        if (showChartPlaceholder) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 60.dp)
                    .clip(ValrootShape.selection)
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    when {
                        state.loading -> "Waiting for saved observations…"
                        state.historyError -> "Saved history could not be loaded."
                        else -> state.historyCoverage ?: "Not enough saved observations to draw a chart."
                    },
                    color = colors.muted,
                    style = theme.bodySmall,
                    modifier = Modifier.testTag("portfolio-history-coverage"),
                )
            }
        }
        val coverage = state.historyCoverage.takeUnless { showChartPlaceholder }
        if (coverage != null || state.changeNote != null || onExplain != null) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (coverage != null || state.changeNote != null) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        coverage?.let {
                            Text(
                                it,
                                color = colors.muted,
                                style = theme.bodySmall,
                                modifier = Modifier.testTag("portfolio-history-coverage"),
                            )
                        }
                        state.changeNote?.let {
                            Text(it, color = colors.muted, style = theme.bodySmall, modifier = Modifier.testTag("portfolio-change-note"))
                        }
                    }
                }
                if (onExplain != null) {
                    TextButton(onClick = onExplain) { Text("Explain value change", style = theme.labelMedium) }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PortfolioRangeControls(
    state: ModelPortfolioSummaryState,
    colors: ModelSummaryColors,
    wide: Boolean,
    onRangeSelected: (String) -> Unit,
) {
    val pad = if (!wide && LocalDensity.current.fontScale > 1f) 6.dp else 9.dp
    // Wrap actions, not their labels, at enlarged text sizes.
    FlowRow(
        Modifier.fillMaxWidth().testTag("portfolio-range-controls"),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        state.ranges.forEach { label ->
            val selected = label == state.selectedRange
            val enabled = label in state.enabledRanges
            Box(
                Modifier
                    .defaultMinSize(minWidth = 42.dp, minHeight = 44.dp)
                    .clip(ValrootShape.selection)
                    .background(if (selected) colors.capsule else Color.Transparent)
                    .selectable(selected = selected, role = Role.Tab, enabled = enabled) { onRangeSelected(label) }
                    .padding(horizontal = pad, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    maxLines = 1,
                    softWrap = false,
                    color = if (selected && enabled) colors.selected else colors.muted,
                    fontSize = 12.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                )
            }
        }
    }
}

/** Fit an ordinary exact amount on one line; exceptionally long amounts wrap without losing digits. */
@Composable
private fun PortfolioBalance(
    value: String,
    color: Color,
    wide: Boolean,
) {
    val base = TextStyle(fontWeight = FontWeight.SemiBold, letterSpacing = (-0.9).sp, fontFeatureSettings = "tnum")
    val measurer = rememberTextMeasurer()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = with(LocalDensity.current) { maxWidth.roundToPx() }
        val maxSize = if (wide) 56 else 46
        val minSize = 11
        val size =
            remember(value, width, measurer, maxSize) {
                fun fits(n: Int): Boolean =
                    measurer.measure(value, style = base.copy(fontSize = n.sp), softWrap = false, maxLines = 1).size.width <= width
                if (!fits(minSize)) {
                    null
                } else {
                    var low = minSize
                    var high = maxSize
                    while (low < high) {
                        val mid = (low + high + 1) / 2
                        if (fits(mid)) low = mid else high = mid - 1
                    }
                    low
                }
            }
        BasicText(
            value,
            modifier = Modifier.fillMaxWidth().testTag("portfolio-balance"),
            style = base.copy(color = color, fontSize = (size ?: minSize).sp),
            softWrap = size == null,
            maxLines = if (size == null) Int.MAX_VALUE else 1,
        )
    }
}

/** An open eye, or a closed one with lashes, so the button shows the current state at a glance. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawEye(
    tint: Color,
    closed: Boolean,
) {
    val w = size.width
    val h = size.height
    val stroke = Stroke(width = w * 0.09f)
    if (closed) {
        val lid =
            Path().apply {
                moveTo(w * 0.06f, h * 0.42f)
                quadraticTo(w * 0.5f, h * 0.86f, w * 0.94f, h * 0.42f)
            }
        drawPath(lid, tint, style = stroke)
        listOf(0.22f, 0.5f, 0.78f).forEach { x ->
            val y = if (x == 0.5f) h * 0.64f else h * 0.58f
            drawLine(tint, Offset(w * x, y), Offset(w * x + (x - 0.5f) * w * 0.2f, y + h * 0.18f), strokeWidth = w * 0.08f)
        }
    } else {
        val eye =
            Path().apply {
                moveTo(w * 0.06f, h * 0.5f)
                quadraticTo(w * 0.5f, h * 0.06f, w * 0.94f, h * 0.5f)
                quadraticTo(w * 0.5f, h * 0.94f, w * 0.06f, h * 0.5f)
                close()
            }
        drawPath(eye, tint, style = stroke)
        drawCircle(tint, w * 0.14f, Offset(w * 0.5f, h * 0.5f))
    }
}
