package io.valroot.ui.model

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.valroot.ui.MinimumTouchTarget

@Composable
internal fun CoinDetailTabs(
    current: ModelCoinTab,
    onSelect: (ModelCoinTab) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val style = LocalTextStyle.current.copy(fontSize = 14.sp, fontWeight = FontWeight.Bold)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val gap = 8.dp
    val inset = 16.dp

    // Keep the original strip where it fits, then a two-column grid, then a single column at the largest text sizes.
    // Use actual label widths so changing text scale never trades away the last destination.
    BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup().testTag("coin-detail-tabs")) {
        val tabs = ModelCoinTab.entries
        val widths =
            with(density) {
                tabs.map { tab ->
                    val textWidth = measurer.measure(tab.label, style, softWrap = false, maxLines = 1).size.width
                    maxOf(MinimumTouchTarget.roundToPx(), textWidth + inset.roundToPx() * 2)
                }
            }
        val gapPx = with(density) { gap.roundToPx() }
        val contentWidth = constraints.maxWidth
        val gridWidth = contentWidth - gapPx
        val minimumStart = maxOf(widths[0], widths[2])
        val minimumEnd = maxOf(widths[1], widths[3])
        val columns =
            when {
                widths.sum() + (tabs.size - 1) * gapPx <= contentWidth -> tabs.size
                minimumStart + minimumEnd <= gridWidth -> 2
                else -> 1
            }
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            tabs.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEachIndexed { index, tab ->
                        val selected = tab == current
                        val size =
                            when {
                                columns == 1 -> Modifier.fillMaxWidth()
                                columns != 2 -> Modifier
                                index == 0 -> {
                                    val start = (gridWidth / 2).coerceIn(minimumStart, gridWidth - minimumEnd)
                                    Modifier.width(with(density) { start.toDp() })
                                }
                                else -> Modifier.weight(1f)
                            }
                        Box(
                            size
                                .widthIn(min = MinimumTouchTarget)
                                .heightIn(min = MinimumTouchTarget)
                                .clip(CircleShape)
                                .background(if (selected) colors.surfaceVariant else Color.Transparent)
                                .border(1.dp, colors.surfaceVariant, CircleShape)
                                .selectable(selected = selected, role = Role.Tab) { onSelect(tab) }
                                .testTag("detail-${tab.testName}")
                                .padding(horizontal = inset, vertical = 10.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(tab.label, style = style, color = if (selected) colors.onSurface else colors.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}
