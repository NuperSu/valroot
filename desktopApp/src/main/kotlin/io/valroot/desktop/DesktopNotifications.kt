package io.valroot.desktop

import java.awt.Color
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import javax.swing.SwingUtilities

/**
 * Shows alerts and updates as system notifications. Linux uses `notify-send` when it is on PATH, which reaches the desktop's
 * notification daemon directly. macOS posts them from Valroot itself ([MacNotifications]); when Valroot does not run as
 * an app bundle, `osascript` posts them as Script Editor instead. Otherwise (Windows, or Linux without `notify-send`) a
 * system tray balloon is used where the platform has a tray; `notify-send` failing (no notification service) falls back to
 * it too. [show] never throws and returns whether a notification was handed to the system, so the caller can offer it
 * again later. Call it from a background thread: it waits for the helper process and the tray.
 */
internal object DesktopNotifications {
    private const val SEND_TIMEOUT_SECONDS = 5L
    private const val NOTIFY_SCRIPT = "display notification (item 2 of argv) with title (item 1 of argv)"
    private val notifySend: String? by lazy { findOnPath("notify-send") }

    /** Created on first use and touched only on the Swing thread. */
    private var trayIcon: TrayIcon? = null
    private var applicationTrayIcon: TrayIcon? = null

    /** Reuse the app's explicit tray indicator for balloons instead of showing a second Valroot icon. */
    internal fun useApplicationTray(
        tray: SystemTray,
        icon: TrayIcon,
    ) {
        trayIcon?.let(tray::remove)
        trayIcon = null
        applicationTrayIcon = icon
    }

    internal fun releaseApplicationTray(icon: TrayIcon) {
        if (applicationTrayIcon === icon) applicationTrayIcon = null
    }

    fun show(
        title: String,
        body: String,
    ): Boolean =
        runCatching {
            val command = notifySend
            when {
                command != null -> sendWithNotifySend(command, title, body) || tray(title, body)
                DesktopOs.current() == DesktopOs.MACOS ->
                    runCatching { MacNotifications.post(title, body) }.getOrDefault(false) ||
                        // The text reaches the script as arguments, never as script source.
                        send(listOf("osascript", "-e", "on run argv", "-e", NOTIFY_SCRIPT, "-e", "end run", "--", title, body))
                else -> tray(title, body)
            }
        }.getOrDefault(false)

    /** A tray balloon where the platform has a tray; false when it has none or the balloon fails. */
    private fun tray(
        title: String,
        body: String,
    ): Boolean {
        if (!SystemTray.isSupported()) return false
        var shown = false
        SwingUtilities.invokeAndWait { shown = runCatching { showInTray(title, body) }.isSuccess }
        return shown
    }

    private fun sendWithNotifySend(
        command: String,
        title: String,
        body: String,
    ): Boolean =
        // Arguments go straight to the process without a shell. "--" ends option parsing, so text starting with "-" is shown.
        send(listOf(command, "--app-name=Valroot", "--", title, body))

    /** Runs [command] and returns whether it exited successfully within the timeout. */
    internal fun send(command: List<String>): Boolean {
        val process =
            ProcessBuilder(command)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .redirectError(ProcessBuilder.Redirect.DISCARD)
                .start()
        process.outputStream.close()
        if (!process.waitFor(SEND_TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly()
            return false
        }
        return process.exitValue() == 0
    }

    private fun showInTray(
        title: String,
        body: String,
    ) {
        val icon =
            applicationTrayIcon ?: trayIcon ?: TrayIcon(trayImage()).also {
                SystemTray.getSystemTray().add(it)
                trayIcon = it
            }
        icon.displayMessage(title, body, TrayIcon.MessageType.INFO)
    }

    /** The app logo at tray size; the tray needs an image even though it is only a balloon source. */
    internal fun trayImage(): BufferedImage {
        val logo = DesktopNotifications::class.java.getResourceAsStream("/valroot.png")?.use { javax.imageio.ImageIO.read(it) }
        return BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB).also { image ->
            val graphics = image.createGraphics()
            graphics.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC)
            if (logo != null) {
                graphics.drawImage(logo, 0, 0, 16, 16, null)
            } else {
                graphics.color = Color(0x000000)
                graphics.fillRect(0, 0, 16, 16)
            }
            graphics.dispose()
        }
    }

    private fun findOnPath(name: String): String? =
        runCatching {
            System
                .getenv("PATH")
                .orEmpty()
                .split(File.pathSeparatorChar)
                .filter { it.isNotEmpty() }
                .map { Path.of(it, name) }
                .firstOrNull { Files.isRegularFile(it) && Files.isExecutable(it) }
                ?.toString()
        }.getOrNull()
}
