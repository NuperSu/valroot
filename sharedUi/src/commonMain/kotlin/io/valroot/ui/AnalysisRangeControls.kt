package io.valroot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
internal fun AnalysisRangeControls(
    period: Int,
    onPeriod: (Int) -> Unit,
    onTimeMachine: () -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.testTag("analysis-range")) {
        HISTORY_RANGE_LABELS.filterKeys { it != -1 || period == -1 }.forEach { (time, label) ->
            FilterChip(
                selected = time == period,
                onClick = { onPeriod(time) },
                label = { Text(label) },
                modifier = Modifier.testTag("analysis-range-$label"),
            )
        }
    }
    TextButton(onClick = onTimeMachine, modifier = Modifier.testTag("analysis-open-time-machine")) {
        Text("Time Machine")
    }
}
