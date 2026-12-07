package io.valroot.ui.model

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** One labelled share of a whole, such as an asset's share of priced value. */
data class ModelSlice(
    val id: String,
    val label: String,
    val share: Float,
    val value: String,
    val color: Color,
    /** The full name the donut shows when the slice is chosen ("Bitcoin"); [label] when null. */
    val name: String? = null,
)

/** The money-weighted return card, already formatted; [status] explains a missing rate. */
data class ModelReturnState(
    val periodReturn: String = "—",
    val annualReturn: String? = null,
    val tone: ModelChangeTone = ModelChangeTone.NEUTRAL,
    val rows: List<ModelMetric> = emptyList(),
    val status: String? = null,
    val available: Boolean = false,
    val recovery: String? = null,
)

data class ModelGainRow(
    val id: String,
    val asset: String,
    val owned: String,
    val realized: String,
    val unrealized: String,
    val unrealizedTone: ModelChangeTone = ModelChangeTone.NEUTRAL,
    /** Sold out: nothing of it is held, only its realized result remains. */
    val closed: Boolean = false,
    val realizedTone: ModelChangeTone = ModelChangeTone.NEUTRAL,
    /** Where it is held, for rows that share a symbol (USDC on two networks). */
    val place: String? = null,
    /** Worth less than one unit of the currency with a realized result under one, while small holdings are hidden. */
    val small: Boolean = false,
)

data class ModelFeeRow(
    val amount: String,
    val value: String,
)

data class ModelInsightsState(
    val balance: String = "—",
    val portfolio: String = "All portfolios",
    val range: String = "1M",
    val ranges: List<String> = emptyList(),
    val history: ChartData? = null,
    val historyNote: String? = null,
    val performance: ModelReturnState = ModelReturnState(),
    val diversity: List<ModelSlice> = emptyList(),
    val diversityNote: String? = null,
    val gains: List<ModelGainRow> = emptyList(),
    val gainsNote: String? = null,
    /** The cost basis method the gains use; null while they are calculated. */
    val gainsMethod: String? = null,
    val location: List<ModelSlice> = emptyList(),
    /** Holdings without a price, which account values and shares leave out. */
    val locationNote: String? = null,
    val accountUse: List<ModelMetric> = emptyList(),
    val trades: String = "—",
    val tradedAssets: String = "—",
    val fees: List<ModelFeeRow> = emptyList(),
    val feesTotal: String? = null,
    val worthAssets: List<ModelSlice> = emptyList(),
    val worthSelected: String? = null,
    val worth: ChartData? = null,
    /** History for the range is still being read: charts without values say so instead of reporting none. */
    val loading: Boolean = false,
)

sealed interface ModelInsightsAction {
    data object OpenPortfolio : ModelInsightsAction

    data object OpenAccounting : ModelInsightsAction

    data class Range(
        val label: String,
    ) : ModelInsightsAction

    data class OpenAsset(
        val id: String,
    ) : ModelInsightsAction

    data class WorthAsset(
        val id: String,
    ) : ModelInsightsAction
}

@Composable
fun ModelInsights(
    state: ModelInsightsState,
    wide: Boolean,
    onAction: (ModelInsightsAction) -> Unit,
) {
    val c = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(22.dp)) {
        Text(state.portfolio, color = c.onSurfaceVariant, fontSize = 12.sp)
        // The balance and the range that every section below uses; Portfolio shows the value's chart.
        MarketSection("Portfolio range", "APPLIES TO EVERY SECTION") {
            MarketCard(Modifier.testTag("insights-history")) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text("Balance", color = c.onSurfaceVariant, fontSize = 12.sp)
                        Text(state.balance, fontWeight = FontWeight.Bold, fontSize = 22.sp)
                    }
                }
                if (state.history ==
                    null
                ) {
                    Text(if (state.loading) "Updating history…" else "History unavailable", color = c.onSurfaceVariant)
                }
                state.historyNote?.let { Text(it, color = c.onSurfaceVariant, fontSize = 12.sp) }
                RangeRow(state.ranges, state.range) { onAction(ModelInsightsAction.Range(it)) }
                TextButton(onClick = { onAction(ModelInsightsAction.OpenPortfolio) }) { Text("View Portfolio chart · ${state.range}") }
            }
        }
        MarketSection("Portfolio Performance", "MONEY-WEIGHTED RETURN · ${state.range}") {
            MarketCard(Modifier.testTag("insights-performance")) {
                val tint =
                    when (state.performance.tone) {
                        ModelChangeTone.POSITIVE -> c.primary
                        ModelChangeTone.NEGATIVE -> c.error
                        ModelChangeTone.NEUTRAL -> c.onSurface
                    }
                if (state.performance.available) {
                    Text(state.performance.periodReturn, color = tint, fontWeight = FontWeight.Bold, fontSize = 30.sp)
                    state.performance.annualReturn?.let { Text(it, color = tint, fontSize = 14.sp) }
                }
                state.performance.status?.let { Text(it, color = c.onSurfaceVariant, fontSize = 13.sp) }
                if (state.performance.available) {
                    MetricRows(state.performance.rows)
                    Text(
                        "Deposits and withdrawals count by when they happened, so the rate reflects your timing. Trades, fees and " +
                            "rewards are part of the return.",
                        color = c.onSurfaceVariant,
                        fontSize = 12.sp,
                    )
                }
                state.performance.recovery?.let { label ->
                    TextButton(onClick = { onAction(ModelInsightsAction.OpenPortfolio) }) { Text(label) }
                }
            }
        }
        MarketSection("Portfolio Diversity", "SHARE OF PRICED VALUE") {
            MarketCard(Modifier.testTag("insights-diversity")) {
                var chosen by remember(state.diversity.map { it.id }) { mutableStateOf<String?>(null) }
                if (state.diversity.size > 1) {
                    SliceDonut(
                        state.diversity,
                        chosen,
                        { chosen = it },
                        Modifier.align(Alignment.CenterHorizontally).size(if (wide) 240.dp else 200.dp).testTag("diversity-donut"),
                    )
                }
                SliceLegend(state.diversity, chosen) { onAction(ModelInsightsAction.OpenAsset(it)) }
                state.diversityNote?.let { Text(it, color = c.onSurfaceVariant, fontSize = 12.sp) }
            }
        }
        MarketSection(
            "Gains Reporting",
            listOfNotNull(state.gainsMethod?.uppercase(), "REALIZED AND UNREALIZED").joinToString(" · "),
        ) {
            MarketCard(Modifier.testTag("insights-gains")) {
                Row(Modifier.fillMaxWidth()) {
                    listOf("Asset" to 1f, "Owned" to 1.2f, "Realized" to 1.1f, "Unrealized" to 1.1f).forEachIndexed {
                        index,
                        (label, weight),
                        ->
                        Text(
                            label,
                            color = c.onSurfaceVariant,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(weight),
                            textAlign = if (index == 0) TextAlign.Start else TextAlign.End,
                        )
                    }
                }
                if (state.gains.isEmpty()) Text("No holdings or disposals", color = c.onSurfaceVariant, fontSize = 12.sp)
                // Coins still held come first; sold-out and small ones fold behind toggles so the table stays short.
                var showClosed by remember { mutableStateOf(false) }
                var showSmall by remember { mutableStateOf(false) }
                val closed = state.gains.count { it.closed }
                val small = state.gains.count { it.small && !it.closed }
                state.gains.filter { (showClosed || !it.closed) && (showSmall || !it.small || it.closed) }.forEach { row ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable(
                                role = Role.Button,
                            ) { onAction(ModelInsightsAction.OpenAsset(row.id)) }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(row.asset, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                            row.place?.let {
                                Text(
                                    it,
                                    color = c.onSurfaceVariant,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        Text(
                            row.owned,
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1.2f),
                            textAlign = TextAlign.End,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            row.realized,
                            color = toneColor(row.realizedTone),
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1.1f),
                            textAlign = TextAlign.End,
                        )
                        Text(
                            row.unrealized,
                            color = toneColor(row.unrealizedTone),
                            fontSize = 12.sp,
                            modifier = Modifier.weight(1.1f),
                            textAlign = TextAlign.End,
                        )
                    }
                }
                if (small > 0) {
                    TextButton(onClick = { showSmall = !showSmall }, modifier = Modifier.testTag("gains-small-toggle")) {
                        Text(if (showSmall) "Hide small holdings" else "Show $small small holding${if (small == 1) "" else "s"}")
                    }
                }
                if (closed > 0) {
                    TextButton(onClick = { showClosed = !showClosed }, modifier = Modifier.testTag("gains-closed-toggle")) {
                        Text(if (showClosed) "Hide sold-out coins" else "Show $closed sold-out coin${if (closed == 1) "" else "s"}")
                    }
                }
                state.gainsNote?.let { Text(it, color = c.onSurfaceVariant, fontSize = 12.sp) }
                TextButton(onClick = { onAction(ModelInsightsAction.OpenAccounting) }) {
                    Text("Cost basis records, classification and export")
                }
            }
        }
        MarketSection("Asset Location", "VALUE BY ACCOUNT") {
            MarketCard(Modifier.testTag("insights-location")) {
                var chosen by remember(state.location.map { it.id }) { mutableStateOf<String?>(null) }
                if (state.location.size > 1) {
                    SliceDonut(
                        state.location,
                        chosen,
                        { chosen = it },
                        Modifier.align(Alignment.CenterHorizontally).size(if (wide) 220.dp else 180.dp).testTag("location-donut"),
                    )
                }
                SliceLegend(state.location, chosen) {}
                state.locationNote?.let {
                    Text(
                        it,
                        color = c.onSurfaceVariant,
                        fontSize = 12.sp,
                        modifier = Modifier.testTag("insights-location-note"),
                    )
                }
                Text("Most used accounts · ${state.range}", fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 8.dp))
                if (state.accountUse.isEmpty()) Text("No activity in this period", color = c.onSurfaceVariant, fontSize = 12.sp)
                MetricRows(state.accountUse)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            // A period without trades has nothing to count, so the card is left out.
            if (state.trades != "0") {
                MarketCard(Modifier.weight(1f).testTag("insights-trades")) {
                    Text("Trade Statistics", fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
                    Text(state.trades, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                    Text("trades · ${state.tradedAssets} assets · ${state.range}", color = c.onSurfaceVariant, fontSize = 12.sp)
                }
            }
            MarketCard(Modifier.weight(1f).testTag("insights-fees")) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Fees", fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() })
                    Text("  ·  ${state.range}", color = c.onSurfaceVariant, fontSize = 12.sp)
                }
                Text(
                    state.feesTotal ?: if (state.fees.isEmpty()) "No fees recorded in this period" else "—",
                    fontSize = if (state.fees.isEmpty()) 13.sp else 24.sp,
                    color = if (state.fees.isEmpty()) c.onSurfaceVariant else c.onSurface,
                    fontWeight = if (state.fees.isEmpty()) FontWeight.Normal else FontWeight.Bold,
                )
                state.fees.forEach { Text("${it.amount} · ${it.value}", color = c.onSurfaceVariant, fontSize = 12.sp) }
            }
        }
        MarketSection("Asset Worth", "POSITION VALUE · QUANTITY × PRICE") {
            MarketCard(Modifier.testTag("insights-worth")) {
                ModelScrollRow(wide, tag = "insights-worth-scroll") {
                    state.worthAssets.forEach { asset ->
                        val chosen = asset.id == state.worthSelected
                        Text(
                            asset.label,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (chosen) c.onSurface else c.onSurfaceVariant,
                            modifier =
                                Modifier
                                    .clip(CircleShape)
                                    .background(if (chosen) c.surfaceVariant else Color.Transparent)
                                    .selectable(chosen, role = Role.RadioButton) { onAction(ModelInsightsAction.WorthAsset(asset.id)) }
                                    .padding(horizontal = 12.dp, vertical = 7.dp),
                        )
                    }
                }
                state.worth?.let {
                    val priced = it.values.count { value -> value != null }
                    val sparse = priced < 2 || priced * 2 < it.values.size
                    if (sparse) {
                        Text(
                            "Limited price history · $priced of ${it.values.size} samples valued. Try a wider range or save historical prices.",
                            color = c.onSurfaceVariant,
                            fontSize = 12.sp,
                        )
                    }
                    ModelInteractiveChart(
                        it,
                        ChartStyle.LINE,
                        Modifier.fillMaxWidth().height(if (sparse) 80.dp else 160.dp),
                        tint = c.tertiary,
                    )
                } ?: Text(if (state.loading) "Updating history…" else "No position in this period", color = c.onSurfaceVariant)
                Text(
                    "The value of the position you held: it rises when you buy as well as when the price rises.",
                    color = c.onSurfaceVariant,
                    fontSize = 12.sp,
                )
            }
        }
    }
}

@Composable
private fun RangeRow(
    ranges: List<String>,
    selected: String,
    onRange: (String) -> Unit,
) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        ranges.forEach { range ->
            val chosen = range == selected
            Text(
                range,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (chosen) c.onSurface else c.onSurfaceVariant,
                modifier =
                    Modifier
                        .clip(CircleShape)
                        .background(if (chosen) c.surfaceVariant else Color.Transparent)
                        .selectable(chosen, role = Role.RadioButton) { onRange(range) }
                        .testTag("insights-range-$range")
                        .padding(horizontal = 9.dp, vertical = 8.dp),
            )
        }
    }
}

@Composable
private fun MetricRows(rows: List<ModelMetric>) {
    val c = MaterialTheme.colorScheme
    rows.forEach { row ->
        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(row.label, color = c.onSurfaceVariant, fontSize = 13.sp)
            Text(row.value, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
        }
    }
}

/**
 * A donut with one arc per slice; an empty list draws nothing. Tapping a slice chooses it: it is drawn thicker, the
 * others fade, and the centre names it with its share. Tapping it again, the centre or outside the ring goes back to
 * the largest slice, which the centre names while none is chosen.
 */
@Composable
private fun SliceDonut(
    slices: List<ModelSlice>,
    chosen: String?,
    onChoose: (String?) -> Unit,
    modifier: Modifier,
) {
    val track = MaterialTheme.colorScheme.surfaceVariant
    val shown = slices.find { it.id == chosen } ?: slices.firstOrNull()
    Box(modifier, contentAlignment = Alignment.Center) {
        Canvas(
            Modifier
                .fillMaxSize()
                .padding(12.dp)
                .pointerInput(slices, chosen) {
                    detectTapGestures { tap ->
                        val diameter = minOf(size.width, size.height) * .8f
                        val ring = diameter * .22f
                        val dx = tap.x - size.width / 2f
                        val dy = tap.y - size.height / 2f
                        val distance = kotlin.math.sqrt(dx * dx + dy * dy)
                        val hit =
                            if (distance < diameter / 2 - ring * .75f || distance > diameter / 2 + ring * .75f) {
                                null
                            } else {
                                sliceAt(slices, (kotlin.math.atan2(dy, dx) * 180f / kotlin.math.PI.toFloat()))
                            }
                        onChoose(hit?.id?.takeIf { it != chosen })
                    }
                },
        ) {
            val diameter = minOf(size.width, size.height) * .8f
            val topLeft = Offset((size.width - diameter) / 2, (size.height - diameter) / 2)
            val stroke = Stroke(diameter * .22f)
            val wide = Stroke(diameter * .3f)
            drawArc(track, 0f, 360f, false, topLeft, Size(diameter, diameter), style = stroke)
            var start = -90f
            slices.forEach { slice ->
                val sweep = 360f * slice.share.coerceIn(0f, 1f)
                val picked = slice.id == chosen
                // A hairline gap separates neighbouring slices; the chosen one is thicker and the rest fade.
                drawArc(
                    if (chosen == null || picked) slice.color else slice.color.copy(alpha = .35f),
                    start,
                    (sweep - 1f).coerceAtLeast(0.5f),
                    false,
                    topLeft,
                    Size(diameter, diameter),
                    style = if (picked) wide else stroke,
                )
                start += sweep
            }
        }
        shown?.let { slice ->
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.testTag("slice-donut-centre")) {
                Text(slice.name ?: slice.label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp, maxLines = 1)
                Text(sharePercent(slice.share), fontWeight = FontWeight.Bold, fontSize = 20.sp)
            }
        }
    }
}

/** The slice at [degrees] from the positive x axis, clockwise on screen, with slices running clockwise from the top. */
internal fun sliceAt(
    slices: List<ModelSlice>,
    degrees: Float,
): ModelSlice? {
    val fromTop = ((degrees + 90f) % 360f + 360f) % 360f
    var start = 0f
    slices.forEach { slice ->
        val sweep = 360f * slice.share.coerceIn(0f, 1f)
        if (fromTop >= start && fromTop < start + sweep) return slice
        start += sweep
    }
    return null
}

@Composable
private fun SliceLegend(
    slices: List<ModelSlice>,
    chosen: String?,
    onSlice: (String) -> Unit,
) {
    val c = MaterialTheme.colorScheme
    slices.forEach { slice ->
        Row(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(if (slice.id == chosen) c.surfaceVariant else Color.Transparent)
                .clickable(role = Role.Button) { onSlice(slice.id) }
                .padding(vertical = 4.dp, horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(slice.color))
            Text(slice.label, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, modifier = Modifier.weight(1f))
            Text(slice.value, color = c.onSurfaceVariant, fontSize = 13.sp)
            Text(sharePercent(slice.share), fontSize = 13.sp, modifier = Modifier.padding(start = 6.dp))
        }
    }
}

/** A share of the whole to the nearest tenth of a percent; a share too small to show is "<0.1%". */
internal fun sharePercent(share: Float): String {
    val tenths = kotlin.math.round(share * 1000).toInt()
    return if (share > 0 && tenths < 1) "<0.1%" else "${tenths / 10}.${tenths % 10}%"
}

@Composable
internal fun MarketChart(
    points: List<Float?>,
    modifier: Modifier,
    tint: Color,
    labels: Boolean = true,
    topLabel: String = "—",
    bottomLabel: String = "—",
    smooth: Boolean = false,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val line = trendColor(points.map { it?.toDouble() }, tint, MaterialTheme.colorScheme.error)
    Box(modifier) {
        // Paths and gradient are built once per size and points, and the chart has its own layer, so a scrolling page
        // moves it without drawing it again.
        Spacer(
            Modifier
                .fillMaxSize()
                .padding(vertical = if (labels) 20.dp else 0.dp)
                .graphicsLayer()
                .drawWithCache {
                    val segments = mutableListOf<Pair<Path, Path>>()
                    if (points.size >= 2) {
                        var start = 0
                        while (start < points.size) {
                            while (start < points.size && points[start] == null) start++
                            var end = start
                            while (end < points.size && points[end] != null) end++
                            if (end - start >= 2) {
                                val path = Path()
                                for (i in start until end) {
                                    val x = size.width * i / points.lastIndex
                                    val y = size.height * (1 - points[i]!!)
                                    if (i == start) {
                                        path.moveTo(x, y)
                                    } else {
                                        val px = size.width * (i - 1) / points.lastIndex
                                        val py = size.height * (1 - points[i - 1]!!)
                                        if (smooth) path.cubicTo((px + x) / 2, py, (px + x) / 2, y, x, y) else path.lineTo(x, y)
                                    }
                                }
                                val area =
                                    Path().apply {
                                        addPath(path)
                                        lineTo(size.width * (end - 1) / points.lastIndex, size.height)
                                        lineTo(size.width * start / points.lastIndex, size.height)
                                        close()
                                    }
                                segments += path to area
                            }
                            start = end + 1
                        }
                    }
                    val fill = Brush.verticalGradient(listOf(line.copy(alpha = .2f), line.copy(alpha = 0f)))
                    val stroke = Stroke(1.6.dp.toPx())
                    onDrawBehind {
                        if (labels && points.size >= 2) {
                            repeat(2) { row ->
                                var x = 0f
                                val y = size.height * row
                                while (x < size.width) {
                                    drawLine(muted, Offset(x, y), Offset(x + 1, y), 1f)
                                    x += 4.dp.toPx()
                                }
                            }
                        }
                        segments.forEach { (path, area) ->
                            drawPath(area, fill)
                            drawPath(path, line, style = stroke)
                        }
                    }
                },
        )
        if (labels) {
            Text(topLabel, color = muted, fontSize = 10.sp, modifier = Modifier.align(Alignment.TopEnd))
            Text(bottomLabel, color = muted, fontSize = 10.sp, modifier = Modifier.align(Alignment.BottomEnd))
        }
    }
}

/** Green for a gain, red for a loss, plain for none or unknown. */
@Composable
private fun toneColor(tone: ModelChangeTone) =
    when (tone) {
        ModelChangeTone.POSITIVE -> MaterialTheme.colorScheme.primary
        ModelChangeTone.NEGATIVE -> MaterialTheme.colorScheme.error
        ModelChangeTone.NEUTRAL -> MaterialTheme.colorScheme.onSurface
    }
