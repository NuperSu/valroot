package io.valroot.ui.model

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** One coin chart range chip. */
@Composable
internal fun CoinRangeChip(
    range: String,
    state: ModelCoinDetailState,
    actions: ModelCoinDetailActions,
    modifier: Modifier,
    labelPadding: androidx.compose.ui.unit.Dp,
) {
    val c = MaterialTheme.colorScheme
    Text(
        range,
        textAlign = TextAlign.Center,
        maxLines = 1,
        color =
            if (range in state.enabledRanges && range == state.selectedRange) {
                c.onSurface
            } else {
                c.onSurfaceVariant
            },
        fontSize = 12.sp,
        fontWeight = FontWeight.SemiBold,
        modifier =
            modifier
                .clip(CircleShape)
                .background(
                    if (range ==
                        state.selectedRange
                    ) {
                        c.surfaceVariant
                    } else {
                        Color.Transparent
                    },
                ).selectable(
                    selected = range == state.selectedRange,
                    enabled =
                        range in state.enabledRanges,
                    role = Role.RadioButton,
                ) { actions.onRange(range) }
                .padding(horizontal = labelPadding, vertical = 9.dp),
    )
}
