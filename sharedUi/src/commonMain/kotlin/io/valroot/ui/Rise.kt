package io.valroot.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

private class Startup(
    animate: Boolean,
) {
    val elapsed = Animatable(if (animate) 0f else 984f)
    var settled by mutableStateOf(!animate)
    var dismissed by mutableStateOf(false)
}

private val LocalStartup = staticCompositionLocalOf<Startup?> { null }

/** Keep one animation clock across host initialization, setup lookup and the first portfolio read. */
@Composable
fun ValrootStartup(
    animate: Boolean = true,
    content: @Composable () -> Unit,
) {
    val startup = remember { Startup(animate) }
    LaunchedEffect(startup) {
        if (startup.settled) return@LaunchedEffect
        startup.elapsed.animateTo(984f, tween(984, easing = LinearEasing))
        startup.settled = true
    }
    CompositionLocalProvider(LocalStartup provides startup, content = content)
}

@Composable
internal fun StartupPending(ready: Boolean): Boolean {
    val startup = LocalStartup.current ?: return false
    if (startup.dismissed) return false
    if (ready && startup.settled) {
        SideEffect { startup.dismissed = true }
        return false
    }
    Box(
        Modifier.fillMaxSize().background(Color(0xFF080809)).testTag("start-screen"),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(144.dp).semantics { contentDescription = "Opening Valroot" }) {
            val ms = startup.elapsed.value
            scale(size.minDimension / 128f, pivot = androidx.compose.ui.geometry.Offset.Zero) {
                bars.forEachIndexed { index, path ->
                    val time = ms - (1 + index * 4) * 100f / 3
                    val last = index == 2
                    val duration = if (last) 466.67f else 433.33f
                    val start = if (last) 21f else 19f
                    val peak = if (last) -1.15f else -1.35f
                    val y =
                        if (time < duration) {
                            start + (peak - start) * rise.transform((time / duration).coerceIn(0f, 1f))
                        } else {
                            peak * (1 - settle.transform(((time - duration) / 216.67f).coerceIn(0f, 1f)))
                        }
                    translate(top = y) {
                        drawPath(path, Color(0xFF38DC5B), alpha = fade.transform((time / 233.33f).coerceIn(0f, 1f)))
                    }
                }
            }
        }
    }
    return true
}

/** Settled C01 artwork without restarting the launch animation. */
@Composable
internal fun ValrootMark(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        scale(size.minDimension / 128f, pivot = androidx.compose.ui.geometry.Offset.Zero) {
            bars.forEach { drawPath(it, Color(0xFF38DC5B)) }
        }
    }
}

// The paths and spline controls from design/logo/valroot-rise.svg in its 128-unit coordinate system.
private val rise = CubicBezierEasing(0.25f, 0.53f, 0.28f, 1f)
private val settle = CubicBezierEasing(0.38f, 0f, 0.28f, 1f)
private val fade = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)
private val bars =
    listOf(
        "M24 38.6Q24 35 27.15 33.27 L41.85 25.18Q45 23.45 45 27.05 L45 76.85Q45 80.45 41.85 82.18 L27.15 90.27Q24 92 24 88.4Z",
        "M53 34.6Q53 31 56.15 29.27 L70.85 21.18Q74 19.45 74 23.05 L74 60.9Q74 64.5 70.85 66.23 L56.15 74.32Q53 76.05 53 72.45Z",
        "M82 31.6Q82 28 85.15 26.27 L99.85 18.18Q103 16.45 103 20.05 L103 77.05Q103 85.05 95.99 88.91 L60.31 108.54Q53.3 112.4 46.29 108.55 L32.16 100.78Q29 99.05 32.15 97.32 L78.85 71.63Q82 69.9 82 66.3Z",
    ).map { PathParser().parsePathString(it).toPath() }
