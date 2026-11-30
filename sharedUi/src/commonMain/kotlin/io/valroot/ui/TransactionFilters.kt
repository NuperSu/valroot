package io.valroot.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * A filter as a pill with its menu: it shows [label] while "All" is chosen and the chosen name otherwise, filled so a
 * narrowed list is visible at a glance.
 */
@Composable
internal fun FilterPill(
    label: String,
    choices: List<Pair<String, String>>,
    selected: String,
    change: (String) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val active = selected != "All"
    val shown = if (active) choices.find { it.first == selected }?.second ?: selected else label
    Box {
        Text(
            "$shown ▾",
            color = if (active) colors.onSurface else colors.onSurfaceVariant,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier =
                Modifier
                    .clip(CircleShape)
                    .background(if (active) colors.surfaceVariant else Color.Transparent)
                    .border(1.dp, colors.surfaceVariant, CircleShape)
                    .clickable(role = Role.Button) { open = true }
                    .semantics { contentDescription = "$label: ${choices.find { it.first == selected }?.second ?: selected}" }
                    .padding(horizontal = 13.dp, vertical = 9.dp)
                    .testTag("transaction-choice-$label"),
        )
        DropdownMenu(open, { open = false }) {
            choices.forEach { (id, name) ->
                DropdownMenuItem({ Text(name) }, {
                    change(id)
                    open = false
                })
            }
        }
    }
}

/** A "more actions" pill opening a menu of [actions], by label. */
@Composable
internal fun MoreActionsPill(
    description: String,
    actions: List<Pair<String, () -> Unit>>,
) {
    var open by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    Box {
        Text(
            "⋯",
            color = colors.onSurfaceVariant,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            modifier =
                Modifier
                    .clip(CircleShape)
                    .border(1.dp, colors.surfaceVariant, CircleShape)
                    .clickable(role = Role.Button) { open = true }
                    .semantics { contentDescription = description }
                    .padding(horizontal = 13.dp, vertical = 7.dp)
                    .testTag("transaction-more"),
        )
        DropdownMenu(open, { open = false }) {
            actions.forEach { (label, action) ->
                DropdownMenuItem({ Text(label) }, {
                    open = false
                    action()
                })
            }
        }
    }
}
