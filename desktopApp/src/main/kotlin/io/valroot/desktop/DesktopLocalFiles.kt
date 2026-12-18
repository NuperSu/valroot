package io.valroot.desktop

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.MenuBar
import io.valroot.ui.model.ModelTheme
import io.valroot.ui.valrootThemeIsDark
import java.nio.file.Path

internal data class DesktopLocalFiles(
    val data: Path,
    val logs: Path?,
)

/** No paths while locked, and no reference to the real profile's logs in demo mode. */
internal fun visibleLocalFiles(
    directory: Path,
    cache: Path,
    demo: Boolean,
    locked: Boolean,
): DesktopLocalFiles? = if (locked) null else DesktopLocalFiles(directory, cache.takeUnless { demo })

@Composable
internal fun FrameWindowScope.DesktopWindowMenu(
    files: DesktopLocalFiles?,
    themeKey: () -> String?,
    tray: DesktopTray?,
    onQuit: () -> Unit,
) {
    // A lock transition closes the dialog; unlocking doesn't bring it back.
    var show by remember(files) { mutableStateOf(false) }
    MenuBar {
        Menu("Window", mnemonic = 'W') {
            if (tray != null) {
                CheckboxItem(
                    if (tray.supported) "Keep running in tray after closing" else "System tray unavailable",
                    checked = tray.enabled,
                    enabled = tray.supported,
                    onCheckedChange = tray::setCloseToTray,
                )
                if (tray.saveFailed) Item("Tray preference could not be saved", enabled = false, onClick = {})
                Separator()
            }
            Item("Quit Valroot", mnemonic = 'Q', onClick = onQuit)
        }
        Menu("Help", mnemonic = 'H') {
            Item("Local files…", enabled = files != null, mnemonic = 'L', onClick = { show = true })
        }
    }
    if (show && files != null) {
        ModelTheme(dark = valrootThemeIsDark(themeKey(), isSystemInDarkTheme())) {
            AlertDialog(
                onDismissRequest = { show = false },
                title = { Text("Local files") },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        val logs = files.logs
                        if (logs == null) {
                            LocalFolder("Temporary demo folder", files.data)
                            Text("Valroot deletes this folder on normal exit. The demo doesn't write diagnostic logs.")
                        } else {
                            LocalFolder("Portfolio data folder", files.data)
                            LocalFolder("Diagnostic log folder", logs)
                            Text("Log files: ${DesktopLog.FILE_NAMES}.")
                            Text("To back up or move your portfolio, use Create Encrypted Backup in Settings → Devices & Data.")
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { show = false }) { Text("Done") } },
            )
        }
    }
}

@Composable
private fun LocalFolder(
    label: String,
    path: Path,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        SelectionContainer {
            Text(path.toString(), style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace))
        }
    }
}
