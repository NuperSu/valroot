package io.valroot.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun ValrootStartScreen(failed: Boolean = false) {
    if (!failed) {
        StartupPending(ready = false)
        return
    }
    ValrootTheme(AppearanceTheme.DARK) {
        Surface(Modifier.fillMaxSize(), color = Paper) {
            Column(
                Modifier.windowInsetsPadding(WindowInsets.safeDrawing).padding(28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text("Could not open local data", style = MaterialTheme.typography.titleLarge, color = Ink)
                Text("Check storage and app compatibility. Saved data is intact.", color = Muted)
            }
        }
    }
}

/** Whether the appearance saved under [themeKey] is dark, for a host's system bar icons. */
fun valrootThemeIsDark(
    themeKey: String?,
    systemDark: Boolean,
): Boolean =
    when (AppearanceTheme.fromKey(themeKey.orEmpty())) {
        AppearanceTheme.DARK -> true
        AppearanceTheme.LIGHT -> false
        AppearanceTheme.SYSTEM -> systemDark
    }
