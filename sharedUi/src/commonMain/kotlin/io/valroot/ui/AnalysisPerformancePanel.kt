package io.valroot.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.valroot.core.application.HistoryPoint
import io.valroot.core.model.AssetId
import io.valroot.core.model.ExactDecimal
import io.valroot.ui.model.ModelMetric

@Composable
internal fun AnalysisMetrics(
    title: String,
    figures: List<ModelMetric>,
    note: String?,
    tag: String,
    content: @Composable () -> Unit = {},
) {
    BoxWithConstraints(Modifier.fillMaxWidth().testTag(tag)) {
        val columns = if (maxWidth >= 560.dp * LocalDensity.current.fontScale) 2 else 1
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            figures.chunked(columns).forEach { group ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    group.forEach { item ->
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                item.label,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelMedium,
                            )
                            Text(item.value, style = MaterialTheme.typography.titleMedium.tabular)
                        }
                    }
                    repeat(columns - group.size) { Column(Modifier.weight(1f)) {} }
                }
            }
            content()
            note?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
            HorizontalDivider(Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
}

private data class SampledValue(
    val time: Long,
    val value: ExactDecimal,
)

internal data class SampledRecords(
    val high: Pair<Long, ExactDecimal>,
    val low: Pair<Long, ExactDecimal>,
    val sampleCount: Int,
)

/** Observed nominal records only. A later confirmed exit to zero counts; an empty or unpriced point does not. */
internal fun sampledRecords(samples: List<HistoryPoint>): SampledRecords? {
    val values =
        samples.mapNotNull { point ->
            if (point.historicalPerpPnlIncomplete || point.reportedBalanceDifferences.isNotEmpty() || historyUnpriced(point) > 0) {
                return@mapNotNull null
            }
            historyTotal(point)?.let { SampledValue(point.atMillis, it) }
        }
    val first = values.indexOfFirst { it.value.coefficient.sign != 0 }
    if (first < 0) return null
    val comparable = values.drop(first)
    val high = comparable.maxBy { it.value }
    val low = comparable.minBy { it.value }
    return SampledRecords(high.time to high.value, low.time to low.value, comparable.size)
}

@Composable
internal fun AnalysisValueRecords(
    chart: List<HistoryPoint>,
    currency: AssetId,
    amountsHidden: Boolean,
    onHistory: (Long) -> Unit,
) {
    if (amountsHidden) return
    val records = androidx.compose.runtime.remember(chart) { sampledRecords(chart) } ?: return
    val high = records.high
    val low = records.low
    AnalysisMetrics(
        "Recorded portfolio values",
        emptyList(),
        "Highest and lowest among ${records.sampleCount} usable samples in this range. Includes deposits and withdrawals; " +
            "not an investment return or an intraday record.",
        "analysis-value-records",
    ) {
        TextButton(onClick = { onHistory(high.first) }) { Text("High: ${money(high.second, currency)} · ${dateTime(high.first)}") }
        TextButton(onClick = { onHistory(low.first) }) { Text("Low: ${money(low.second, currency)} · ${dateTime(low.first)}") }
    }
}

/** Same value scale for both lines. Null points break the line instead of masking missing observations. */
@Composable
internal fun AnalysisComparisonChart(
    times: List<Long>,
    actual: List<ExactDecimal?>,
    benchmark: List<ExactDecimal?>,
) {
    val a = actual.map { it?.toString()?.toDoubleOrNull()?.takeIf(Double::isFinite) }
    val b = benchmark.map { it?.toString()?.toDoubleOrNull()?.takeIf(Double::isFinite) }
    val known = (a + b).filterNotNull()
    if (known.size < 2 || times.size < 2 || times.last() <= times.first()) return
    val low = known.min()
    val high = known.max()
    val spread = high - low
    val actualColor = MaterialTheme.colorScheme.primary
    val bitcoinColor = Color(0xFFF7931A)
    Canvas(Modifier.fillMaxWidth().height(112.dp).testTag("analysis-btc-comparison-chart")) {
        fun drawSeries(
            values: List<Double?>,
            color: Color,
        ) {
            var previous: Offset? = null
            values.forEachIndexed { index, value ->
                val current =
                    value?.let {
                        val y = if (spread == 0.0 || !spread.isFinite()) 0.5 else (it - low) / spread
                        val fraction = (times[index].toDouble() - times.first()) / (times.last().toDouble() - times.first())
                        Offset(
                            (4.dp.toPx() + fraction.toFloat() * (size.width - 8.dp.toPx())),
                            (4.dp.toPx() + (1 - y).toFloat() * (size.height - 8.dp.toPx())),
                        )
                    }
                current?.let { point ->
                    previous?.let { start -> drawLine(color, start, point, strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round) }
                    if (previous == null) drawCircle(color, 1.5.dp.toPx(), point)
                }
                previous = current
            }
        }
        drawSeries(a, actualColor)
        drawSeries(b, bitcoinColor)
    }
    Text("Portfolio (green)  ·  Bitcoin benchmark (orange)", style = MaterialTheme.typography.labelMedium)
}

@Composable
internal fun AnalysisMethodDisclosure() {
    var expanded by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide methodology" else "How these are calculated") }
    if (expanded) {
        Text(
            "Money-weighted return uses the amounts and dates of transfers into and out of this portfolio. " +
                "Transfers between its own accounts are not new investments. " +
                "The Bitcoin comparison starts with the opening portfolio value and applies the same cash flows " +
                "at saved BTC prices. " +
                "Bitcoin’s price change is shown separately and does not use those cash flows.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
