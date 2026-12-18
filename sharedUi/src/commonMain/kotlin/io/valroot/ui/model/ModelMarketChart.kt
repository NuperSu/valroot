package io.valroot.ui.model

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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
