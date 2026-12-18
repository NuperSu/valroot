package io.valroot.ui.model

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.valroot.ui.ValrootShape
import io.valroot.ui.ValrootSpacing
import io.valroot.ui.tabular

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
    val portfolio: String = "All portfolios",
    val range: String = "1M",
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
    data object OpenAccounting : ModelInsightsAction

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
    gainsSummary: @Composable () -> Unit = {},
    onAction: (ModelInsightsAction) -> Unit,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val pairAllocation = wide && maxWidth >= 780.dp * fontScale
        val pairPeriodCards = wide && maxWidth >= 580.dp * fontScale
        Column(verticalArrangement = Arrangement.spacedBy(ValrootSpacing.large)) {
            Text(
                state.portfolio,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelLarge,
            )
            gainsSummary()
            if (pairAllocation) {
                Row(horizontalArrangement = Arrangement.spacedBy(ValrootSpacing.medium)) {
                    AllocationSection(state, true, Modifier.weight(1f), onAction)
                    AccountAllocationSection(state, true, Modifier.weight(1f))
                }
            } else {
                AllocationSection(state, false, onAction = onAction)
                AccountAllocationSection(state, false)
            }
            GainsSection(state, onAction)
            WorthSection(state, wide, onAction)
            if (pairPeriodCards && state.trades != "0") {
                Row(horizontalArrangement = Arrangement.spacedBy(ValrootSpacing.medium)) {
                    TradesCard(state, Modifier.weight(1f))
                    FeesCard(state, Modifier.weight(1f))
                }
            } else {
                // A period without trades still has nothing to count.
                if (state.trades != "0") TradesCard(state)
                FeesCard(state)
            }
        }
    }
}

@Composable
private fun InsightsSection(
    title: String,
    explanation: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ValrootSpacing.small)) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            MarketHeading(title)
            InsightNote(explanation)
        }
        content()
    }
}

@Composable
private fun InsightNote(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall,
        modifier = modifier,
    )
}

@Composable
private fun InsightsRule() {
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun InsightsDisclosure(
    title: String,
    tag: String,
    caption: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val c = MaterialTheme.colorScheme
    var expanded by rememberSaveable { mutableStateOf(false) }
    Column {
        Row(
            Modifier
                .fillMaxWidth()
                .clip(ValrootShape.control)
                .clickable(role = Role.Button) { expanded = !expanded }
                .semantics { stateDescription = if (expanded) "Expanded" else "Collapsed" }
                .testTag(tag)
                .heightIn(min = ValrootSpacing.control)
                .padding(vertical = ValrootSpacing.small),
            horizontalArrangement = Arrangement.spacedBy(ValrootSpacing.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(title, color = c.onSurface, style = MaterialTheme.typography.titleSmall)
                caption?.let { InsightNote(it) }
            }
            Canvas(Modifier.size(24.dp)) {
                val halfWidth = 4.dp.toPx()
                val tip = (if (expanded) -2.dp else 2.dp).toPx()
                val caret =
                    Path().apply {
                        moveTo(center.x - halfWidth, center.y - tip)
                        lineTo(center.x, center.y + tip)
                        lineTo(center.x + halfWidth, center.y - tip)
                    }
                drawPath(caret, c.primary, style = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
        if (expanded) {
            Column(
                Modifier.fillMaxWidth().padding(bottom = ValrootSpacing.small),
                verticalArrangement = Arrangement.spacedBy(ValrootSpacing.small),
                content = content,
            )
        }
    }
}

@Composable
private fun GainsSection(
    state: ModelInsightsState,
    onAction: (ModelInsightsAction) -> Unit,
) {
    InsightsSection("Gains Reporting", "Results by asset across this portfolio’s recorded history") {
        MarketCard(Modifier.testTag("insights-gains"), gap = 8) {
            val fontScale = LocalDensity.current.fontScale
            var showClosed by rememberSaveable(state.portfolio) { mutableStateOf(false) }
            var showSmall by rememberSaveable(state.portfolio) { mutableStateOf(false) }
            val closed = remember(state.gains) { state.gains.count { it.closed } }
            val small = remember(state.gains) { state.gains.count { it.small && !it.closed } }
            val visible =
                remember(state.gains, showSmall, showClosed) {
                    state.gains.filter { (showClosed || !it.closed) && (showSmall || !it.small || it.closed) }
                }
            state.gainsNote?.let { InsightNote(it) }
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val table = maxWidth >= 540.dp * fontScale
                val stackAmounts = maxWidth < 225.dp * fontScale
                Column {
                    when {
                        state.gains.isEmpty() -> {
                            if (state.gainsNote == null) InsightNote("No holdings or disposals")
                        }
                        visible.isEmpty() -> InsightNote("Use the controls below to see small or sold-out holdings.")
                        else -> {
                            if (table) {
                                GainsTableHeader()
                                InsightsRule()
                            }
                            visible.forEachIndexed { index, row ->
                                if (index > 0) InsightsRule()
                                GainsEntry(row, table, stackAmounts) { onAction(ModelInsightsAction.OpenAsset(row.id)) }
                            }
                        }
                    }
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
            InsightsRule()
            InsightsDisclosure("How these gains work", "insights-gain-definitions") {
                InsightNote("Realized gains or losses come from assets you sold or otherwise disposed of.")
                InsightNote("Unrealized gains or losses compare the current value of holdings you still own with their cost basis.")
                state.gainsMethod?.let { InsightNote("Cost basis method: $it.") }
            }
            TextButton(
                onClick = { onAction(ModelInsightsAction.OpenAccounting) },
                modifier = Modifier.testTag("insights-accounting-action"),
            ) {
                Text("Cost basis records, classification and export", textAlign = TextAlign.Start)
            }
        }
    }
}

@Composable
private fun GainsTableHeader() {
    Row(
        Modifier.fillMaxWidth().padding(vertical = ValrootSpacing.small),
        horizontalArrangement = Arrangement.spacedBy(ValrootSpacing.small),
    ) {
        listOf("Asset" to 1.3f, "Owned" to 1f, "Realized" to 1.2f, "Unrealized" to 1.2f).forEachIndexed { index, (label, weight) ->
            Text(
                label,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
                textAlign = if (index == 0) TextAlign.Start else TextAlign.End,
                modifier = Modifier.weight(weight),
            )
        }
    }
}

@Composable
private fun GainsEntry(
    row: ModelGainRow,
    table: Boolean,
    stackAmounts: Boolean,
    open: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    val content =
        Modifier
            .fillMaxWidth()
            .clip(ValrootShape.control)
            .clickable(role = Role.Button, onClick = open)
            .heightIn(min = ValrootSpacing.control)
            .padding(vertical = ValrootSpacing.small)
    if (table) {
        Row(
            content,
            horizontalArrangement = Arrangement.spacedBy(ValrootSpacing.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1.3f)) { GainAssetLabel(row) }
            InsightAmount(row.owned, c.onSurface, Modifier.weight(1f), TextAlign.End)
            InsightAmount(row.realized, toneColor(row.realizedTone), Modifier.weight(1.2f), TextAlign.End)
            InsightAmount(row.unrealized, toneColor(row.unrealizedTone), Modifier.weight(1.2f), TextAlign.End)
        }
    } else {
        Column(
            content,
            verticalArrangement = Arrangement.spacedBy(ValrootSpacing.small),
        ) {
            GainAssetLabel(row)
            GainAmount("Owned", row.owned, c.onSurface, stackAmounts)
            GainAmount("Realized", row.realized, toneColor(row.realizedTone), stackAmounts)
            GainAmount("Unrealized", row.unrealized, toneColor(row.unrealizedTone), stackAmounts)
        }
    }
}

@Composable
private fun GainAssetLabel(row: ModelGainRow) {
    Text(row.asset, style = MaterialTheme.typography.titleSmall)
    row.place?.let { InsightNote(it) }
}

@Composable
private fun GainAmount(
    label: String,
    amount: String,
    color: Color,
    stacked: Boolean,
) {
    if (stacked) {
        Column {
            InsightNote(label)
            InsightAmount(amount, color)
        }
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(ValrootSpacing.small)) {
            InsightNote(label, Modifier.weight(1.1f))
            InsightAmount(amount, color, Modifier.weight(1.7f), TextAlign.End)
        }
    }
}

@Composable
private fun InsightAmount(
    amount: String,
    color: Color,
    modifier: Modifier = Modifier,
    align: TextAlign = TextAlign.Start,
) {
    Text(
        amount,
        color = color,
        style = MaterialTheme.typography.bodyMedium.tabular,
        fontWeight = FontWeight.SemiBold,
        textAlign = align,
        modifier = modifier,
    )
}

@Composable
private fun AllocationSection(
    state: ModelInsightsState,
    paired: Boolean,
    modifier: Modifier = Modifier,
    onAction: (ModelInsightsAction) -> Unit,
) {
    InsightsSection("Portfolio Diversity", "Each asset’s share of the portfolio value we could price", modifier) {
        MarketCard(Modifier.testTag("insights-diversity"), gap = 8) {
            var chosen by remember(state.diversity.map { it.id }) { mutableStateOf<String?>(null) }
            if (state.diversity.size > 1) {
                SliceDonut(
                    state.diversity,
                    chosen,
                    { chosen = it },
                    Modifier.align(Alignment.CenterHorizontally).size(if (paired) 184.dp else 200.dp).testTag("diversity-donut"),
                )
            }
            if (state.diversity.isEmpty()) InsightNote("No priced holdings to show")
            SliceLegend(state.diversity, chosen) {
                if (it == "other") chosen = it.takeUnless { id -> id == chosen } else onAction(ModelInsightsAction.OpenAsset(it))
            }
            state.diversityNote?.let { InsightNote(it) }
        }
    }
}

@Composable
private fun AccountAllocationSection(
    state: ModelInsightsState,
    paired: Boolean,
    modifier: Modifier = Modifier,
) {
    InsightsSection("Asset Location", "Portfolio value by account at the end of the selected range", modifier) {
        MarketCard(Modifier.testTag("insights-location"), gap = 8) {
            var chosen by remember(state.location.map { it.id }) { mutableStateOf<String?>(null) }
            if (state.location.size > 1) {
                SliceDonut(
                    state.location,
                    chosen,
                    { chosen = it },
                    Modifier.align(Alignment.CenterHorizontally).size(if (paired) 184.dp else 180.dp).testTag("location-donut"),
                )
            }
            if (state.location.isEmpty() && state.locationNote == null) InsightNote("No priced account balances to show")
            if (state.location.size > 1) {
                SliceLegend(state.location, chosen) { chosen = it.takeUnless { id -> id == chosen } }
            } else {
                SliceLegend(state.location, chosen)
            }
            state.locationNote?.let { InsightNote(it, Modifier.testTag("insights-location-note")) }
            InsightsRule()
            InsightsDisclosure("Most used accounts", "insights-account-activity-toggle", "Confirmed activity · ${state.range}") {
                if (state.accountUse.isEmpty()) InsightNote("No activity in this period")
                MetricRows(state.accountUse)
            }
        }
    }
}

@Composable
private fun TradesCard(
    state: ModelInsightsState,
    modifier: Modifier = Modifier,
) {
    val c = MaterialTheme.colorScheme
    MarketCard(modifier.testTag("insights-trades"), gap = 6) {
        MarketHeading("Trade Statistics")
        Text(state.trades, color = c.onSurface, style = MaterialTheme.typography.headlineSmall.tabular, fontWeight = FontWeight.Bold)
        InsightNote("Confirmed trades · ${state.tradedAssets} assets · ${state.range}")
    }
}

@Composable
private fun FeesCard(
    state: ModelInsightsState,
    modifier: Modifier = Modifier,
) {
    val c = MaterialTheme.colorScheme
    MarketCard(modifier.testTag("insights-fees"), gap = 6) {
        MarketHeading("Fees")
        InsightNote("Selected range · ${state.range}")
        if (state.feesTotal != null) {
            Text(state.feesTotal, color = c.onSurface, style = MaterialTheme.typography.headlineSmall.tabular, fontWeight = FontWeight.Bold)
        } else if (state.fees.isEmpty()) {
            InsightNote("No fees recorded in this period")
        } else {
            InsightAmount("—", c.onSurface)
        }
        if (state.fees.size > 1) {
            InsightsRule()
            InsightsDisclosure("Fee breakdown", "insights-fee-breakdown-toggle") { FeeRows(state.fees) }
        } else {
            FeeRows(state.fees)
        }
    }
}

@Composable
private fun FeeRows(fees: List<ModelFeeRow>) {
    fees.forEachIndexed { index, fee ->
        if (index > 0) InsightsRule()
        InsightNote("${fee.amount} · ${fee.value}")
    }
}

@Composable
private fun WorthSection(
    state: ModelInsightsState,
    wide: Boolean,
    onAction: (ModelInsightsAction) -> Unit,
) {
    val c = MaterialTheme.colorScheme
    InsightsSection("Asset Worth", "POSITION VALUE · QUANTITY × PRICE · ${state.range}") {
        MarketCard(Modifier.testTag("insights-worth"), gap = 8) {
            InsightNote("The value of what you held. It can rise because you bought more or because the price increased.")
            ModelScrollRow(wide, tag = "insights-worth-scroll") {
                state.worthAssets.forEach { asset ->
                    val chosen = asset.id == state.worthSelected
                    Text(
                        asset.label,
                        style = MaterialTheme.typography.labelMedium,
                        color = if (chosen) c.onPrimaryContainer else c.onSurfaceVariant,
                        modifier =
                            Modifier
                                .clip(CircleShape)
                                .background(if (chosen) c.primaryContainer else Color.Transparent)
                                .selectable(chosen, role = Role.RadioButton) { onAction(ModelInsightsAction.WorthAsset(asset.id)) }
                                .padding(horizontal = ValrootSpacing.medium, vertical = ValrootSpacing.small),
                    )
                }
            }
            state.worth?.let {
                val priced = it.values.count { value -> value != null }
                val sparse = priced < 2 || priced * 2 < it.values.size
                if (sparse) {
                    InsightNote(
                        "Limited price history · $priced of ${it.values.size} samples valued. Try a wider range or save historical prices.",
                    )
                }
                ModelInteractiveChart(
                    it,
                    ChartStyle.LINE,
                    Modifier.fillMaxWidth().height(if (sparse) 80.dp else 160.dp),
                    tint = c.primary,
                )
            } ?: InsightNote(if (state.loading) "Updating history…" else "No position in this period")
        }
    }
}

@Composable
private fun MetricRows(rows: List<ModelMetric>) {
    val c = MaterialTheme.colorScheme
    rows.forEachIndexed { index, row ->
        if (index > 0) InsightsRule()
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(ValrootSpacing.small),
        ) {
            InsightNote(row.label, Modifier.weight(1f))
            InsightAmount(row.value, c.onSurface, Modifier.weight(1f), TextAlign.End)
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
    val c = MaterialTheme.colorScheme
    val track = c.surfaceVariant
    val centreSize = if (LocalDensity.current.fontScale > 1.4f) 16.sp else 20.sp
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
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.fillMaxWidth(.55f).testTag("slice-donut-centre"),
            ) {
                Text(
                    slice.name ?: slice.label,
                    color = c.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    sharePercent(slice.share),
                    style = MaterialTheme.typography.titleMedium.tabular,
                    fontWeight = FontWeight.Bold,
                    fontSize = centreSize,
                    textAlign = TextAlign.Center,
                )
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
    onSlice: ((String) -> Unit)? = null,
) {
    val c = MaterialTheme.colorScheme
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val stackedValue = maxWidth < 305.dp * fontScale
        Column {
            slices.forEachIndexed { index, slice ->
                if (index > 0) InsightsRule()
                val behavior = onSlice?.let { action -> Modifier.clickable(role = Role.Button) { action(slice.id) } } ?: Modifier
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clip(ValrootShape.control)
                        .background(if (slice.id == chosen) c.surfaceVariant else Color.Transparent)
                        .then(behavior)
                        .heightIn(min = ValrootSpacing.control)
                        .padding(horizontal = ValrootSpacing.small, vertical = ValrootSpacing.small),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(ValrootSpacing.small),
                ) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(slice.color))
                    if (stackedValue) {
                        Column(Modifier.weight(1f)) {
                            Text(slice.label, style = MaterialTheme.typography.titleSmall)
                            InsightNote(slice.value)
                        }
                        InsightAmount(sharePercent(slice.share), c.onSurface)
                    } else {
                        Text(slice.label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        InsightAmount(slice.value, c.onSurfaceVariant, Modifier.weight(1f), TextAlign.End)
                        InsightAmount(sharePercent(slice.share), c.onSurface, Modifier.weight(.5f), TextAlign.End)
                    }
                }
            }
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
