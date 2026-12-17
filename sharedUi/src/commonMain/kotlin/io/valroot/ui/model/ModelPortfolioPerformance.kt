package io.valroot.ui.model

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** One performance figure: a label, a formatted value, and an optional signed detail such as a percentage. */
data class ModelStat(
    val label: String,
    val value: String,
    val detail: String? = null,
    val tone: ModelChangeTone = ModelChangeTone.NEUTRAL,
)

data class ModelAllocationSlice(
    val label: String,
    val share: Float,
    val color: Color,
)

/** Performance figures reflow to preserve their full values at narrow widths and larger text sizes. */
@Composable
fun ModelCostBasisSummary(
    stats: List<ModelStat>,
    wide: Boolean,
    note: String? = null,
    /** The cost basis method, such as "FIFO". */
    method: String = "FIFO",
) {
    val c = MaterialTheme.colorScheme
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("insights-cost-basis")) {
        val gap = 8.dp
        val cardWidth = 168.dp * fontScale
        val fits = ((maxWidth + gap) / (cardWidth + gap)).toInt().coerceIn(1, if (wide) 4 else 2)
        val columns = if (fits == 3 && stats.size == 4) 2 else fits
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            MarketHeading("Cost basis and gains", method.uppercase())
            stats.chunked(columns).forEachIndexed { rowIndex, row ->
                val shareHeight = row.size > 1
                // Measure the tallest card at the actual column widths; no placeholder lines in cards without detail.
                val rowHeight = if (shareHeight) Modifier.height(IntrinsicSize.Min) else Modifier
                val cardHeight = if (shareHeight) Modifier.fillMaxHeight() else Modifier
                Row(Modifier.fillMaxWidth().then(rowHeight), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEachIndexed { columnIndex, stat ->
                        val tint =
                            when (stat.tone) {
                                ModelChangeTone.POSITIVE -> c.primary
                                ModelChangeTone.NEGATIVE -> c.error
                                ModelChangeTone.NEUTRAL -> c.onSurface
                            }
                        Column(
                            Modifier
                                .weight(1f)
                                .then(cardHeight)
                                .testTag("cost-basis-stat-${rowIndex * columns + columnIndex}")
                                .clip(RoundedCornerShape(14.dp))
                                .background(c.surface)
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(stat.label, color = c.onSurfaceVariant, fontSize = 12.sp)
                            Text(stat.value, color = tint, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                            stat.detail?.let {
                                val detailColor = if (stat.tone == ModelChangeTone.NEUTRAL) c.onSurfaceVariant else tint
                                Text(it, color = detailColor, fontSize = 12.sp)
                            }
                        }
                    }
                    repeat(columns - row.size) { Box(Modifier.weight(1f)) }
                }
            }
            note?.let { Text(it, color = c.onSurfaceVariant, fontSize = 12.sp) }
        }
    }
}

/** A single stacked bar of holdings by value, with a legend of the largest holdings. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelAllocationBar(slices: List<ModelAllocationSlice>) {
    if (slices.size < 2) return
    val c = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.testTag("portfolio-allocation")) {
        MarketHeading("Allocation", "SHARE OF PRICED VALUE")
        Row(Modifier.fillMaxWidth().height(12.dp).clip(CircleShape), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            slices.forEach { slice ->
                Box(Modifier.weight(slice.share.coerceAtLeast(0.005f)).height(12.dp).background(slice.color))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            slices.forEach { slice ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(slice.color))
                    Text(slice.label, color = c.onSurface, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text(sharePercent(slice.share), color = c.onSurfaceVariant, fontSize = 13.sp)
                }
            }
        }
    }
}
