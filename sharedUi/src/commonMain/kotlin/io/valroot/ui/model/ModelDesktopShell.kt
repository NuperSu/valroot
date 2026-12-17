package io.valroot.ui.model

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.valroot.ui.ValrootBrand

internal fun desktopNavigationWidth(compact: Boolean) = if (compact) 64.dp else 184.dp

/** Wide-window navigation uses labels; medium windows keep the same destinations in a compact rail. */
@Composable
internal fun ModelDesktopNavigation(
    state: ModelShellState,
    compact: Boolean,
    onPage: (ModelPage) -> Unit,
    onMenu: (String) -> Unit,
    onAccounts: (() -> Unit)?,
    accountsSelected: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val accent = colors.primary
    Row(
        Modifier
            .width(desktopNavigationWidth(compact))
            .fillMaxHeight()
            .background(colors.surfaceContainerLowest),
    ) {
        Column(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = if (compact) 8.dp else 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(bottom = 7.dp),
                horizontalArrangement = if (compact) Arrangement.Center else Arrangement.spacedBy(9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                DesktopBrandMark(ValrootBrand.green)
                if (!compact) {
                    Text(
                        "Valroot",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                val pages =
                    if (state.pinSettings) listOf(ModelPage.PORTFOLIO, ModelPage.MAIN, ModelPage.ACTIVITY, ModelPage.INSIGHTS)
                    else state.navigation
                pages.forEach { page ->
                    DesktopNavigationItem(
                        page.label,
                        page.name.lowercase(),
                        "model-${page.name}",
                        page == state.page && !state.settingsOpen && !accountsSelected,
                        compact,
                        accent,
                    ) { onPage(page) }
                }
                if (onAccounts != null || (state.pinSettings || "Settings" in state.menuItems)) {
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 10.dp),
                        color = colors.outlineVariant,
                    )
                }
                onAccounts?.let {
                    DesktopNavigationItem("Accounts", "accounts", "model-ACCOUNTS", accountsSelected, compact, accent, it)
                }
                if ((state.pinSettings || "Settings" in state.menuItems)) {
                    DesktopNavigationItem("Settings", "settings", "model-SETTINGS", state.settingsOpen, compact, accent) {
                        onMenu("Settings")
                    }
                }
            }
            if (!compact) {
                Text(
                    state.sidebarFooter ?: "Watch-only portfolio",
                    modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 20.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
        VerticalDivider(color = colors.outlineVariant)
    }
}

@Composable
private fun DesktopNavigationItem(
    label: String,
    icon: String,
    tag: String,
    selected: Boolean,
    compact: Boolean,
    accent: Color,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 46.dp)
            .clip(RoundedCornerShape(7.dp))
            .background(if (selected) colors.surfaceContainerHigh else Color.Transparent)
            .selectable(selected = selected, role = Role.Tab, onClick = onClick)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .padding(start = 1.dp)
                .size(width = 3.dp, height = 18.dp)
                .background(if (selected) accent else Color.Transparent, RoundedCornerShape(2.dp)),
        )
        Row(
            Modifier
                .weight(1f)
                .padding(start = if (compact) 0.dp else 8.dp, end = if (compact) 4.dp else 8.dp)
                .padding(vertical = 7.dp),
            horizontalArrangement = if (compact) Arrangement.Center else Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val tint = if (selected) accent else colors.onSurfaceVariant
            Box(Modifier.size(17.dp).semantics { if (compact) contentDescription = label }) {
                if (icon == "accounts" || icon == "activity") {
                    DesktopUtilityIcon(icon, tint, Modifier.size(17.dp))
                } else {
                    ModelIcon(icon, Modifier.size(17.dp), tint)
                }
            }
            if (!compact) {
                Text(
                    label,
                    color = if (selected) colors.onSurface else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
internal fun ModelDesktopToolbar(
    state: ModelShellState,
    compact: Boolean,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onAdd: (() -> Unit)?,
    onSearch: (() -> Unit)?,
    toolActions: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().heightIn(min = 55.dp).padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (state.showBack) {
            DesktopToolbarAction("Back", "back", "model-back", onBack, compact)
        }
        Text(
            state.title,
            modifier = Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        onSearch?.let {
            DesktopToolbarAction("Search coins", "search", "search-coins", it, compact)
        }
        if (state.showRefresh) {
            val label =
                when {
                    state.refreshing -> "Refreshing prices"
                    state.refreshQueued -> "Price refresh queued"
                    else -> "Refresh prices"
                }
            DesktopToolbarAction(
                label,
                "refresh",
                "model-refresh",
                onRefresh,
                compact && !state.refreshing && !state.refreshQueued,
                enabled = !state.refreshQueued && !state.refreshing,
            )
        }
        onAdd?.let {
            DesktopToolbarAction("Add", "add", "add-transaction", it, compact, accent = colors.primary)
        }
        toolActions()
    }
}

@Composable
private fun DesktopToolbarAction(
    label: String,
    icon: String,
    tag: String,
    onClick: () -> Unit,
    compact: Boolean,
    enabled: Boolean = true,
    accent: Color? = null,
) {
    val colors = MaterialTheme.colorScheme
    val tint = accent ?: if (enabled) colors.onSurface else colors.onSurfaceVariant
    Row(
        Modifier
            .clip(RoundedCornerShape(6.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .testTag(tag)
            .semantics { if (compact) contentDescription = label }
            .heightIn(min = 42.dp)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon == "refresh" || icon == "back") {
            DesktopUtilityIcon(icon, tint, Modifier.size(16.dp))
        } else {
            ModelIcon(icon, Modifier.size(16.dp), tint)
        }
        if (!compact) {
            Text(label, color = tint, style = MaterialTheme.typography.labelLarge, maxLines = 1)
        }
    }
}

@Composable
private fun DesktopBrandMark(tint: Color) {
    Canvas(Modifier.size(22.dp).clearAndSetSemantics {}) {
        val w = size.width
        val h = size.height
        for (index in 0..2) {
            val barHeight = h * (.35f + .22f * index)
            val x = w * (.04f + .32f * index)
            drawRoundRect(tint, Offset(x, h * .88f - barHeight), Size(w * .24f, barHeight), CornerRadius(w * .05f))
        }
    }
}

@Composable
private fun DesktopUtilityIcon(
    name: String,
    tint: Color,
    modifier: Modifier,
) {
    Canvas(modifier.clearAndSetSemantics {}) {
        val w = size.width
        val h = size.height
        val stroke = 1.5.dp.toPx()

        fun line(
            x: Float,
            y: Float,
            x2: Float,
            y2: Float,
        ) = drawLine(
            tint,
            Offset(w * x, h * y),
            Offset(w * x2, h * y2),
            stroke,
            StrokeCap.Round,
        )
        when (name) {
            "activity" -> {
                line(.38f, .25f, .83f, .25f)
                line(.38f, .50f, .83f, .50f)
                line(.38f, .75f, .83f, .75f)
                for (y in listOf(.25f, .50f, .75f)) drawCircle(tint, w * .05f, Offset(w * .17f, h * y))
            }
            "accounts" -> {
                drawRoundRect(
                    tint,
                    Offset(w * .10f, h * .24f),
                    Size(w * .8f, h * .55f),
                    CornerRadius(2.dp.toPx()),
                    style = Stroke(stroke),
                )
                line(.64f, .51f, .77f, .51f)
            }
            "back" -> {
                line(.79f, .5f, .22f, .5f)
                line(.22f, .5f, .47f, .23f)
                line(.22f, .5f, .47f, .77f)
            }
            "refresh" -> {
                drawArc(
                    tint,
                    -25f,
                    295f,
                    false,
                    Offset(w * .17f, h * .17f),
                    Size(w * .66f, h * .66f),
                    style = Stroke(stroke, cap = StrokeCap.Round),
                )
                line(.5f, .1f, .5f, .29f)
                line(.5f, .29f, .31f, .18f)
            }
        }
    }
}
