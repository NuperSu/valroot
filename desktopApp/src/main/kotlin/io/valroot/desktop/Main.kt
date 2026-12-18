package io.valroot.desktop

import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import io.valroot.core.ApplicationInfo
import io.valroot.core.storage.DeviceSecretKeyFile
import io.valroot.ui.ValrootApp
import io.valroot.ui.ValrootStartScreen
import io.valroot.ui.ValrootStartup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path

fun main(args: Array<String>) {
    val demo = "--demo" in args
    val os = DesktopOs.current()
    val home = Path.of(System.getProperty("user.home"))
    val paths = DesktopPaths.of(os, home)
    val legacy = if (demo) null else legacyWindowsProfile(os, home, paths)
    val directory =
        if (demo) {
            Files.createTempDirectory(
                "valroot-demo-",
            )
        } else {
            paths.data
        }
    // The demo's data is temporary: its folder goes when the process ends.
    if (demo) Runtime.getRuntime().addShutdownHook(Thread { directory.toFile().deleteRecursively() })

    fun dimension(
        option: String,
        fallback: Int,
    ): Int =
        args
            .indexOf(option)
            .takeIf { it >= 0 }
            ?.let { args.getOrNull(it + 1)?.toIntOrNull() }
            ?.coerceIn(320, 4096) ?: fallback
    if (!demo) DesktopLog.start(paths.cache)
    // API secrets in the database are sealed with a key kept outside the data folder; the demo keeps it in memory.
    if (!demo) DeviceSecretKeyFile.use(paths.secretKey)
    val appIcon =
        runCatching {
            androidx.compose.ui.graphics.painter
                .BitmapPainter(appIconImage())
        }.getOrNull()
    val trayPreference = if (demo) null else DesktopTrayPreference(directory)
    application {
        // The host lives with the application, not its window's visibility.
        val opened by produceState<Result<DesktopHost>?>(null) {
            var active: DesktopHost? = null
            try {
                value =
                    withContext(Dispatchers.IO) {
                        runCatching { DesktopHost(directory, demo, logoCache = paths.cache) }
                            .onSuccess { active = it }
                            .onFailure { if (it !is DataFolderInUse) DesktopLog.failure("Opening local data", it) }
                    }
                awaitCancellation()
            } finally {
                active?.close()
            }
        }
        val result = opened
        val host = result?.getOrNull()
        val currentHost by rememberUpdatedState(host)
        val showLegacy = remember { mutableStateOf(legacy != null) }
        val state = rememberWindowState(width = dimension("--width", 1100).dp, height = dimension("--height", 800).dp)
        var visible by remember { mutableStateOf(true) }
        var revealed by remember { mutableIntStateOf(0) }
        val tray =
            remember {
                val show = {
                    currentHost?.returned()
                    visible = true
                    state.isMinimized = false
                    revealed += 1
                }
                DesktopTray(
                    preference = trayPreference,
                    show = show,
                    hide = {
                        // "Close" must not leave an unlocked portfolio waiting behind the tray icon.
                        currentHost?.lock()
                        currentHost?.left()
                        visible = false
                    },
                    restoreIfHidden = { if (!visible) show() },
                    quit = ::exitApplication,
                )
            }
        DisposableEffect(tray, host != null) {
            if (host != null) tray.start()
            onDispose(tray::close)
        }
        Window(
            onCloseRequest = tray::windowClosed,
            title = ApplicationInfo.NAME,
            icon = appIcon,
            state = state,
            visible = visible,
        ) {
            LaunchedEffect(revealed) {
                if (revealed != 0) {
                    window.toFront()
                    window.requestFocus()
                }
            }
            val locked = host?.locked?.value ?: true
            DesktopWindowMenu(
                files = if (host == null) null else visibleLocalFiles(directory, paths.cache, demo, locked),
                themeKey = { host?.savedThemeKey },
                tray = tray.takeUnless { demo },
                onQuit = ::exitApplication,
            )
            ValrootStartup {
                if (result == null) {
                    ValrootStartScreen()
                    return@ValrootStartup
                }
                if (showLegacy.value && legacy != null) {
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = { showLegacy.value = false },
                        title = { Text("Restore your Windows portfolio") },
                        text = { Text(legacyWindowsProfileNotice(legacy, paths.data)) },
                        confirmButton = {
                            androidx.compose.material3.TextButton(onClick = { showLegacy.value = false }) { Text("Continue") }
                        },
                    )
                }
                if (host == null) {
                    Text(
                        if (result.exceptionOrNull() is DataFolderInUse) {
                            DataFolderInUse().message!!
                        } else {
                            "Could not open local data (${result.exceptionOrNull()?.let { it::class.simpleName }}). Check available " +
                                "storage and database compatibility; details are in ${DesktopLog.FILE_NAMES} in ${paths.cache}."
                        },
                    )
                } else {
                    DisposableEffect(window, host) {
                        // Every Valroot window counts, so focus moving between the main window and a dialog is not leaving
                        // the app, while leaving from a dialog is.
                        val listener =
                            java.awt.event.AWTEventListener { event ->
                                if (event is java.awt.event.WindowEvent && event.oppositeWindow == null) {
                                    when (event.id) {
                                        java.awt.event.WindowEvent.WINDOW_LOST_FOCUS -> host.left()
                                        java.awt.event.WindowEvent.WINDOW_GAINED_FOCUS -> host.returned()
                                    }
                                }
                            }
                        val toolkit = java.awt.Toolkit.getDefaultToolkit()
                        toolkit.addAWTEventListener(listener, java.awt.AWTEvent.WINDOW_FOCUS_EVENT_MASK)
                        onDispose { toolkit.removeAWTEventListener(listener) }
                    }
                    ValrootApp(host.app.value, host, locked)
                }
            }
        }
    }
}

/** The Linux data folder under [share]; see [DesktopPaths] for every platform. */
internal fun dataDirectory(share: Path): Path = share.resolve("valroot")

/** The Linux key that seals API secrets: in the configuration folder, so copying the data folder does not copy it. */
internal fun deviceSecretKeyFile(home: Path): Path = home.resolve(".config").resolve("valroot").resolve("device-secret.key")

/** The Valroot logo (watch-only wallet), rendered from `design/logo/valroot.svg`. */
internal fun appIconImage(): androidx.compose.ui.graphics.ImageBitmap =
    org.jetbrains.skia.Image
        .makeFromEncoded(requireNotNull(DesktopHost::class.java.getResourceAsStream("/valroot.png")).use { it.readAllBytes() })
        .toComposeImageBitmap()
