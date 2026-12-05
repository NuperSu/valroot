package io.valroot.ui.model

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/**
 * A row that scrolls sideways. With [arrows] (wide windows, where a mouse has no sideways swipe) a back and a forward
 * button sit over its ends while there is more to scroll that way; each moves most of a view.
 */
@Composable
fun ModelScrollRow(
    arrows: Boolean,
    modifier: Modifier = Modifier,
    spacing: Dp = 8.dp,
    tag: String = "scroll-row",
    content: @Composable RowScope.() -> Unit,
) {
    val scroll = rememberScrollState()
    val scope = rememberCoroutineScope()
    BoxWithConstraints(modifier) {
        val step = with(LocalDensity.current) { maxWidth.toPx() } * 0.8f
        Row(Modifier.horizontalScroll(scroll), horizontalArrangement = Arrangement.spacedBy(spacing), content = content)
        if (arrows && scroll.canScrollBackward) {
            ScrollArrow("‹", "Scroll back", "$tag-back", Modifier.align(Alignment.CenterStart)) {
                scope.launch { scroll.animateScrollBy(-step) }
            }
        }
        if (arrows && scroll.canScrollForward) {
            ScrollArrow("›", "Scroll forward", "$tag-forward", Modifier.align(Alignment.CenterEnd)) {
                scope.launch { scroll.animateScrollBy(step) }
            }
        }
    }
}

@Composable
private fun ScrollArrow(
    mark: String,
    label: String,
    tag: String,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = c.surface.copy(alpha = 0.92f),
        border = BorderStroke(1.dp, c.outlineVariant),
        modifier =
            modifier
                .padding(horizontal = 4.dp)
                .size(36.dp)
                .semantics {
                    contentDescription = label
                    role = Role.Button
                }.testTag(tag),
    ) {
        Text(mark, color = c.onSurface, fontSize = 22.sp, modifier = Modifier.padding(start = 12.dp, top = 1.dp))
    }
}
