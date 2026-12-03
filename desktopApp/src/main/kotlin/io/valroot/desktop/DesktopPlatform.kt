package io.valroot.desktop

import java.nio.file.Path

/** The desktop operating systems Valroot runs on. */
internal enum class DesktopOs {
    LINUX,
    MACOS,
    WINDOWS,
    ;

    companion object {
        /** The current system, from the JVM's `os.name`; anything that is neither macOS nor Windows is treated as Linux. */
        fun current(name: String = System.getProperty("os.name").orEmpty()): DesktopOs =
            when {
                name.startsWith("Mac", ignoreCase = true) || name.startsWith("Darwin", ignoreCase = true) -> MACOS
                name.startsWith("Windows", ignoreCase = true) -> WINDOWS
                else -> LINUX
            }
    }
}

/**
 * Where the desktop app keeps its data folder and the key that seals API secrets. The key is outside the data folder,
 * so copying the data folder alone does not copy it:
 * - Linux: `~/.local/share/valroot` and `~/.config/valroot/device-secret.key`;
 * - macOS: `~/Library/Application Support/Valroot/Data` and `…/Valroot/Secrets/device-secret.key`;
 * - Windows: `%LOCALAPPDATA%\Valroot\Data` and `%LOCALAPPDATA%\Valroot\Secrets\device-secret.key`, which stay on this
 *   computer (a roaming profile does not copy them).
 */
internal data class DesktopPaths(
    val data: Path,
    val secretKey: Path,
) {
    companion object {
        fun of(
            os: DesktopOs,
            home: Path,
            environment: (String) -> String? = System::getenv,
        ): DesktopPaths =
            when (os) {
                DesktopOs.LINUX ->
                    DesktopPaths(
                        dataDirectory(home.resolve(".local").resolve("share")),
                        deviceSecretKeyFile(home),
                    )
                DesktopOs.MACOS -> {
                    val root = home.resolve("Library").resolve("Application Support").resolve("Valroot")
                    DesktopPaths(root.resolve("Data"), root.resolve("Secrets").resolve(SECRET_KEY_FILE))
                }
                DesktopOs.WINDOWS -> {
                    val local =
                        environment("LOCALAPPDATA")?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
                            ?: home.resolve("AppData").resolve("Local")
                    val root = local.resolve("Valroot")
                    DesktopPaths(root.resolve("Data"), root.resolve("Secrets").resolve(SECRET_KEY_FILE))
                }
            }

        private const val SECRET_KEY_FILE = "device-secret.key"
    }
}
