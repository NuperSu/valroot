package io.valroot.desktop

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.valroot.core.ApplicationInfo
import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.SystemTray
import java.awt.TrayIcon
import java.beans.PropertyChangeListener
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** A flag local to this desktop profile, not part of the portfolio or its device sync. */
internal class DesktopTrayPreference(
    directory: Path,
) {
    private val flag = directory.resolve("close-to-tray.enabled")

    val enabled: Boolean get() = Files.isRegularFile(flag, LinkOption.NOFOLLOW_LINKS)

    fun save(enabled: Boolean): Boolean =
        runCatching {
            if (enabled) {
                Files.createDirectories(flag.parent)
                if (!this.enabled) Files.createFile(flag)
            } else {
                Files.deleteIfExists(flag)
            }
        }.onFailure { DesktopLog.failure("Saving system tray preference", it) }.isSuccess
}

internal interface TrayIndicator : AutoCloseable {
    val available: Boolean
}

internal interface DesktopTrayPlatform {
    fun supported(): Boolean

    fun install(
        show: () -> Unit,
        quit: () -> Unit,
        lost: () -> Unit,
    ): TrayIndicator?
}

/** Owns the one optional tray indicator. Called on the desktop UI thread. */
internal class DesktopTray(
    private val preference: DesktopTrayPreference?,
    private val show: () -> Unit,
    private val hide: () -> Unit,
    private val restoreIfHidden: () -> Unit,
    private val quit: () -> Unit,
    private val platform: DesktopTrayPlatform = AwtDesktopTray,
) : AutoCloseable {
    var supported by mutableStateOf(false)
        private set
    var enabled by mutableStateOf(false)
        private set
    var saveFailed by mutableStateOf(false)
        private set

    private var indicator: TrayIndicator? = null

    fun start() {
        supported = preference != null && platform.supported()
        if (supported && preference?.enabled == true) install()
    }

    fun setCloseToTray(enabled: Boolean) {
        val preference = this.preference ?: return
        if (enabled == this.enabled) return
        saveFailed = false
        if (enabled) {
            if (!supported || !install()) return
            if (!preference.save(true)) {
                saveFailed = true
                close()
            }
        } else {
            saveFailed = !preference.save(false)
            close()
        }
    }

    fun windowClosed() {
        // Missing even momentarily must mean Quit, not an invisible app with no way back.
        if (enabled && indicator?.available == true) hide() else quit()
    }

    private fun install(): Boolean {
        if (indicator == null) indicator = platform.install(show, quit, ::lost)
        enabled = indicator?.available == true
        if (!enabled) lost()
        return enabled
    }

    private fun lost() {
        close()
        supported = false
        restoreIfHidden()
    }

    override fun close() {
        enabled = false
        val old = indicator
        indicator = null
        old?.close()
    }
}

private object AwtDesktopTray : DesktopTrayPlatform {
    override fun supported(): Boolean = runCatching { SystemTray.isSupported() }.getOrDefault(false)

    override fun install(
        show: () -> Unit,
        quit: () -> Unit,
        lost: () -> Unit,
    ): TrayIndicator? =
        runCatching {
            val tray = SystemTray.getSystemTray()
            val menu =
                PopupMenu().apply {
                    add(MenuItem("Show Valroot").apply { addActionListener { show() } })
                    addSeparator()
                    add(MenuItem("Quit Valroot").apply { addActionListener { quit() } })
                }
            val icon =
                TrayIcon(DesktopNotifications.trayImage(), ApplicationInfo.NAME, menu).apply {
                    isImageAutoSize = true
                    addActionListener { show() }
                }
            tray.add(icon)
            val registration =
                object : TrayIndicator {
                    override val available: Boolean
                        get() = supported() && tray.trayIcons.contains(icon)

                    private val watcher =
                        PropertyChangeListener {
                            if (!available) lost()
                        }

                    init {
                        tray.addPropertyChangeListener("systemTray", watcher)
                        tray.addPropertyChangeListener("trayIcons", watcher)
                        DesktopNotifications.useApplicationTray(tray, icon)
                    }

                    override fun close() {
                        tray.removePropertyChangeListener("systemTray", watcher)
                        tray.removePropertyChangeListener("trayIcons", watcher)
                        DesktopNotifications.releaseApplicationTray(icon)
                        tray.remove(icon)
                    }
                }
            registration
        }.onFailure { DesktopLog.failure("Opening system tray", it) }.getOrNull()
}
