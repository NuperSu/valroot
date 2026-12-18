package io.valroot.ui.model

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

enum class ChartStyle(
    val label: String,
) {
    LINE("Line"),
    CANDLES("Candles"),
}

/** Raw values with their times; formatting stays with the caller so the chart never guesses currencies or time zones. */
data class ChartData(
    val values: List<Double?>,
    val times: List<Long>,
    val formatValue: (Double) -> String,
    val formatTime: (Long) -> String,
    /** Amounts are hidden: the tooltip and axis keep percentages and times only. */
    val hideValues: Boolean = false,
    /** Market candles for the same range, with a null slot at a gap. Without candles the chart draws its line. */
    val candles: List<Candle?>? = null,
    /** Start a separate line segment at these samples without discarding their values or times. */
    val breakBefore: Set<Int> = emptySet(),
    /** Context shown alongside the selected sample. */
    val pointNotes: Map<Int, String> = emptyMap(),
    /** Exact display text for a selected line observation; Float/Double still drive drawing only. */
    val exactValueAt: ((Int) -> String?)? = null,
) {
    init {
        require(values.size == times.size)
    }

    val known: List<Double> get() = values.filterNotNull()

    /** The range ends lower than it starts. */
    val falls: Boolean get() = known.size >= 2 && known.last() < known.first()
}

/** The contiguous line segment containing [index], bounded by gaps and explicit breaks. */
internal fun ChartData.segmentAt(index: Int): IntRange? {
    if (values.getOrNull(index) == null) return null
    var start = index
    while (start > 0 && start !in breakBefore && values[start - 1] != null) start--
    var end = index
    while (end < values.lastIndex && end + 1 !in breakBefore && values[end + 1] != null) end++
    return start..end
}

internal fun ChartData.segmentFalls(index: Int): Boolean = segmentAt(index)?.let { values[it.last]!! < values[it.first]!! } ?: false

internal fun ChartData.segmentPercent(index: Int): String? =
    segmentAt(index)?.takeIf { it.first != it.last }?.let { chartPercent(values[it.first], values[index]!!) }

/** The line colour for [values]: [rising] unless the range ends lower than it starts. */
fun trendColor(
    values: List<Double?>,
    rising: Color,
    falling: Color,
): Color = values.filterNotNull().let { if (it.size >= 2 && it.last() < it.first()) falling else rising }

/** One market candle: open, high, low and close prices traded from [start] to [end]; a [forming] one is still open. */
data class Candle(
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val start: Long,
    val end: Long,
    val forming: Boolean = false,
)

/** "+3.21%" style change from [from] to [to]; "—" without a positive starting value. */
internal fun chartPercent(
    from: Double?,
    to: Double,
): String {
    if (from == null || from <= 0) return "—"
    val change = (to - from) / from * 100
    val hundredths = (abs(change) * 100).roundToLong()
    val sign =
        if (hundredths == 0L) {
            ""
        } else if (change < 0) {
            "-"
        } else {
            "+"
        }
    return "$sign${hundredths / 100}.${(hundredths % 100).toString().padStart(2, '0')}%"
}

private const val HIDDEN = "*****"

/**
 * What a screen reader says for the chart, from the mode it is drawn in: its time range, first and last values, the
 * change between them, and the low and high. Candles give the first open, last close and the candles' own low and high.
 * With amounts hidden only the times and the change remain; values that may not be compared give no change.
 */
internal fun chartSummary(
    data: ChartData,
    candles: List<Candle?> = emptyList(),
): String {
    val first: Double
    val last: Double
    val low: Double
    val high: Double
    val from: Long
    val to: String
    val knownCandles = candles.filterNotNull()
    if (knownCandles.isNotEmpty()) {
        first = knownCandles.first().open
        last = knownCandles.last().close
        low = knownCandles.minOf { it.low }
        high = knownCandles.maxOf { it.high }
        from = knownCandles.first().start
        to = knownCandles.last().let { if (it.forming) "now" else data.formatTime(it.end) }
    } else {
        val points = data.values.indices.filter { data.values[it] != null }
        if (points.isEmpty()) return "Chart: no values in this range"
        first = data.values[points.first()]!!
        last = data.values[points.last()]!!
        low = data.known.min()
        high = data.known.max()
        from = data.times[points.first()]
        to = data.formatTime(data.times[points.last()])
    }
    val range = "Chart from ${data.formatTime(from)} to $to"
    val change = if (data.breakBefore.isEmpty()) "change ${chartPercent(first, last)}" else "values shown in separate segments"
    if (data.hideValues) return "$range: $change"
    return "$range: from ${data.formatValue(first)} to ${data.formatValue(last)}, $change, " +
        "low ${data.formatValue(low)}, high ${data.formatValue(high)}"
}

/**
 * A line or candle chart that shows the value under the pointer: hover with a mouse, drag, or use arrow keys. The readout
 * gives the value, its change since the first value in its segment, and the time. Candles are drawn only from [ChartData.candles];
 * without them the chart draws its line.
 */
@Composable
fun ModelInteractiveChart(
    data: ChartData,
    style: ChartStyle,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.primary,
    falling: Color = MaterialTheme.colorScheme.error,
    smooth: Boolean = false,
    onCursorTime: ((Long) -> Unit)? = null,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val known = remember(data.values) { data.known }

    fun lineColor(index: Int) = if (data.segmentFalls(index)) falling else tint
    val candles = if (style == ChartStyle.CANDLES) data.candles.orEmpty() else emptyList()
    val knownCandles = remember(candles) { candles.filterNotNull() }
    val candleMode = knownCandles.isNotEmpty()
    // Changes are measured from the range's first price: the first candle's open, or the line's first value.
    val first = if (candleMode) knownCandles.first().open else data.values.firstOrNull { it != null }
    val low = if (candleMode) knownCandles.minOf { it.low } else known.minOrNull()
    val high = if (candleMode) knownCandles.maxOf { it.high } else known.maxOrNull()
    // Keyed on the numbers, not on the formatting lambdas, which callers may recreate on every recomposition.
    var selected by remember(data.values, data.times, candleMode) { mutableStateOf<Int?>(null) }
    var keyboardSelection by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }
    val slots = if (candleMode) candles.size else data.values.size
    val cursorCallback by rememberUpdatedState(onCursorTime)

    fun reportCursor(index: Int) {
        data.times.getOrNull(index)?.let { cursorCallback?.invoke(it) }
    }

    fun selectCursor(
        index: Int,
        notify: Boolean = true,
    ) {
        if (selected == index) return
        selected = index
        if (notify) reportCursor(index)
    }

    fun y(
        value: Double,
        height: Float,
    ): Float = if (low == null || high == null || high == low) height / 2 else height * (1 - ((value - low) / (high - low)).toFloat())

    fun label(value: Double?) = value?.let { if (data.hideValues) HIDDEN else data.formatValue(it) } ?: "—"

    // The change since the range's first value; none when the values may not be compared.
    fun percent(value: Double): String? = chartPercent(first, value)
    val summary = remember(data, candles) { chartSummary(data, candles) }
    val readout =
        selected?.let { index ->
            if (candleMode) {
                candles.getOrNull(index)?.let { candle ->
                    listOf(
                        "O ${label(candle.open)}  C ${label(candle.close)}",
                        "H ${label(candle.high)}  L ${label(candle.low)}",
                        listOfNotNull(percent(candle.close), data.formatTime(candle.start)).joinToString(" · ") + " – " +
                            if (candle.forming) "now" else data.formatTime(candle.end),
                    )
                } ?: listOf(
                    "No price in this period",
                    data.times
                        .getOrNull(index)
                        ?.let(data.formatTime)
                        .orEmpty(),
                )
            } else {
                val value = data.values.getOrNull(index)
                val time =
                    data.times
                        .getOrNull(index)
                        ?.let(data.formatTime)
                        .orEmpty()
                if (value == null) {
                    listOf("No value", time)
                } else {
                    val amount = if (data.hideValues) HIDDEN else data.exactValueAt?.invoke(index) ?: label(value)
                    listOfNotNull(
                        listOfNotNull(amount, data.segmentPercent(index)).joinToString(" · "),
                        time,
                        data.pointNotes[index],
                    )
                }
            }
        }
    val fontScale = LocalDensity.current.fontScale
    val c = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Box(
            modifier
                .testTag("interactive-chart")
                .semantics {
                    contentDescription = summary
                    if (keyboardSelection && readout != null) stateDescription = readout.joinToString(". ")
                }.onFocusChanged {
                    focused = it.isFocused
                    if (!it.isFocused && keyboardSelection) {
                        selected = null
                        keyboardSelection = false
                    }
                }.onKeyEvent {
                    if (slots < 2 || it.type != KeyEventType.KeyDown) {
                        false
                    } else {
                        val next =
                            when (it.key) {
                                Key.DirectionLeft -> (selected ?: slots).minus(1).coerceAtLeast(0)
                                Key.DirectionRight -> ((selected ?: -1) + 1).coerceAtMost(slots - 1)
                                else -> null
                            }
                        if (next == null) {
                            false
                        } else {
                            keyboardSelection = true
                            selectCursor(next)
                            true
                        }
                    }
                }.focusable(enabled = slots >= 2),
        ) {
            Canvas(
                Modifier
                    .fillMaxSize()
                    .padding(vertical = 10.dp)
                    .pointerInput(data.values, data.times, slots, candleMode) {
                        awaitPointerEventScope {
                            // A touch scrubs once it moves sideways; a drag that goes up or down first scrolls the page.
                            var origin: Offset? = null
                            var scrubbing = false
                            var scrolling = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull() ?: continue

                                fun select(notify: Boolean = true) {
                                    if (slots < 2 || size.width < 1) return
                                    keyboardSelection = false
                                    val fraction = (change.position.x / size.width).coerceIn(0f, 1f)
                                    selectCursor(
                                        if (candleMode) {
                                            (fraction * slots).toInt().coerceIn(0, slots - 1)
                                        } else {
                                            (fraction * (slots - 1)).roundToInt()
                                        },
                                        notify,
                                    )
                                }
                                if (change.type != PointerType.Touch) {
                                    when (event.type) {
                                        PointerEventType.Exit -> if (!keyboardSelection) selected = null
                                        PointerEventType.Enter, PointerEventType.Press, PointerEventType.Move -> select()
                                        else -> Unit
                                    }
                                    continue
                                }
                                when (event.type) {
                                    PointerEventType.Press -> {
                                        origin = change.position
                                        scrubbing = false
                                        scrolling = false
                                        select(notify = false)
                                    }
                                    PointerEventType.Move ->
                                        if (change.pressed && !scrolling) {
                                            val start = origin ?: change.position
                                            val across = abs(change.position.x - start.x)
                                            val down = abs(change.position.y - start.y)
                                            if (!scrubbing && down > viewConfiguration.touchSlop && down > across) {
                                                scrolling = true
                                                selected = null
                                            } else if (!scrubbing && across > viewConfiguration.touchSlop) {
                                                scrubbing = true
                                            }
                                            if (scrubbing) {
                                                select()
                                                change.consume()
                                            }
                                        }
                                    PointerEventType.Release -> {
                                        if (origin != null && !scrolling) selected?.let(::reportCursor)
                                        selected = null
                                        origin = null
                                    }
                                    else -> Unit
                                }
                            }
                        }
                    },
            ) {
                repeat(3) { row ->
                    val lineY = size.height * row / 2
                    drawLine(c.outlineVariant.copy(alpha = .62f), Offset(0f, lineY), Offset(size.width, lineY), 1.dp.toPx())
                }
                if (candleMode) {
                    val slot = size.width / candles.size
                    candles.forEachIndexed { index, candle ->
                        if (candle == null) return@forEachIndexed
                        val color = if (candle.close >= candle.open) tint else falling
                        val center = slot * index + slot / 2
                        drawLine(
                            color,
                            Offset(center, y(candle.high, size.height)),
                            Offset(center, y(candle.low, size.height)),
                            1.2.dp.toPx(),
                        )
                        val top = y(maxOf(candle.open, candle.close), size.height)
                        val bottom = y(minOf(candle.open, candle.close), size.height)
                        drawRect(
                            color,
                            Offset(center - slot * 0.32f, top),
                            Size(slot * 0.64f, (bottom - top).coerceAtLeast(1.5.dp.toPx())),
                        )
                    }
                    selected?.let { index ->
                        val x = slot * index + slot / 2
                        drawLine(muted, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                    }
                } else {
                    val values = data.values
                    if (values.size < 2) return@Canvas
                    var start = 0
                    while (start < values.size) {
                        while (start < values.size && values[start] == null) start++
                        var end = start
                        while (end < values.size && values[end] != null && (end == start || end !in data.breakBefore)) end++
                        val line = lineColor(start)
                        if (end - start >= 2) {
                            val path = Path()
                            for (i in start until end) {
                                val x = size.width * i / values.lastIndex
                                val y = y(values[i]!!, size.height)
                                if (i == start) {
                                    path.moveTo(x, y)
                                } else {
                                    val px = size.width * (i - 1) / values.lastIndex
                                    val py = y(values[i - 1]!!, size.height)
                                    if (smooth) path.cubicTo((px + x) / 2, py, (px + x) / 2, y, x, y) else path.lineTo(x, y)
                                }
                            }
                            val area =
                                Path().apply {
                                    addPath(path)
                                    lineTo(size.width * (end - 1) / values.lastIndex, size.height)
                                    lineTo(size.width * start / values.lastIndex, size.height)
                                    close()
                                }
                            drawPath(area, Brush.verticalGradient(listOf(line.copy(alpha = .08f), line.copy(alpha = 0f))))
                            drawPath(path, line, style = Stroke(1.9.dp.toPx()))
                        } else if (end - start == 1) {
                            drawCircle(line, 2.dp.toPx(), Offset(size.width * start / values.lastIndex, y(values[start]!!, size.height)))
                        }
                        start = if (end < values.size && values[end] != null) end else end + 1
                    }
                    selected?.let { index ->
                        val x = size.width * index / values.lastIndex
                        drawLine(muted, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                        values[index]?.let { drawCircle(lineColor(index), 4.dp.toPx(), Offset(x, y(it, size.height))) }
                    }
                }
            }
        }
        // The readout sits under the plot, stays in bounds near both edges, and never covers a candle.
        // Reserve room for keyboard/hover/touch so inspecting a sample does not move neighboring content.
        val reserved = if (candleMode || data.pointNotes.isNotEmpty()) 52.dp else 34.dp
        Box(
            Modifier
                .fillMaxWidth()
                .heightIn(min = reserved * fontScale.coerceAtLeast(1f)),
        ) {
            if (readout != null) {
                Column(Modifier.testTag("chart-tooltip"), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    readout.forEachIndexed { index, value ->
                        Text(
                            value,
                            style = if (index == 0) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
                            color = if (index == 0) c.onSurface else muted,
                            fontWeight = if (index == 0) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                }
            } else if (focused && slots >= 2) {
                Text("Use the arrow keys to inspect values.", color = muted, style = MaterialTheme.typography.bodySmall)
            } else if (!data.hideValues && low != null && high != null) {
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text("Low ${label(low)}", color = muted, style = MaterialTheme.typography.labelMedium)
                    Text("High ${label(high)}", color = muted, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}

/** Line or candles, as two small pills. */
@Composable
fun ChartStyleToggle(
    style: ChartStyle,
    onStyle: (ChartStyle) -> Unit,
) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.clip(CircleShape).background(c.surfaceVariant.copy(alpha = .5f)).padding(2.dp)) {
        ChartStyle.entries.forEach { option ->
            val chosen = option == style
            Box(
                Modifier
                    .clip(CircleShape)
                    .background(if (chosen) c.surfaceVariant else Color.Transparent)
                    .selectable(selected = chosen, role = Role.RadioButton) { onStyle(option) }
                    .testTag("chart-style-${option.name.lowercase()}")
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    option.label,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (chosen) c.onSurface else c.onSurfaceVariant,
                )
            }
        }
    }
}
