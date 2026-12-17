package io.valroot.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag

internal enum class AppearanceTheme(
    val key: String,
    val label: String,
) {
    SYSTEM("system", "System"),
    LIGHT("light", "Light"),
    DARK("dark", "Dark"),
    ;

    companion object {
        fun fromKey(key: String): AppearanceTheme = entries.firstOrNull { it.key == key } ?: DARK
    }
}

@Composable
internal fun ValrootTheme(
    appearance: AppearanceTheme,
    content: @Composable () -> Unit,
) {
    val dark = appearance == AppearanceTheme.DARK || (appearance == AppearanceTheme.SYSTEM && isSystemInDarkTheme())
    ValrootDesignTheme(dark, content)
}

internal val Ink: Color @Composable get() = MaterialTheme.colorScheme.onSurface
internal val Muted: Color @Composable get() = MaterialTheme.colorScheme.onSurfaceVariant
internal val Paper: Color @Composable get() = MaterialTheme.colorScheme.background
internal val Line: Color @Composable get() = MaterialTheme.colorScheme.outlineVariant
internal val Teal: Color @Composable get() = MaterialTheme.colorScheme.primary
internal val Mint: Color @Composable get() = MaterialTheme.colorScheme.primaryContainer
internal val Orange: Color @Composable get() = ValrootColors.current.warning
internal val WarningSurface: Color @Composable get() = ValrootColors.current.warningSurface
internal val Corners = ValrootShape.panel

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AppearanceSelector(
    selected: AppearanceTheme,
    onSelect: (AppearanceTheme) -> Unit,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(ValrootSpacing.small)) {
        AppearanceTheme.entries.forEach { appearance ->
            FilterChip(
                selected = selected == appearance,
                onClick = { onSelect(appearance) },
                label = { Text(appearance.label) },
                // The selected theme in the app's green, not the chip's default secondary tone.
                colors =
                    androidx.compose.material3.FilterChipDefaults.filterChipColors(
                        selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                        selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
                modifier = Modifier.testTag("appearance-${appearance.key}"),
            )
        }
    }
}
