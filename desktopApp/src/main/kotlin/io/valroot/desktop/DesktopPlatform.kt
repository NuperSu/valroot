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
 * Where the desktop app keeps its data folder, the key that seals API secrets and its cache of downloaded coin logos. The key is outside the data folder,
 * so copying the data folder alone does not copy it:
 * - Linux: `~/.local/share/valroot`, `~/.config/valroot/device-secret.key` and `~/.cache/valroot`;
 * - macOS: `~/Library/Application Support/Valroot/Data`, `…/Valroot/Secrets/device-secret.key` and
 *   `~/Library/Caches/Valroot`;
 * - Windows: `%LOCALAPPDATA%\Valroot\Data`, `%LOCALAPPDATA%\Valroot\Secrets\device-secret.key` and
 *   `%LOCALAPPDATA%\Valroot\Cache`, which stay on this computer (a roaming profile does not copy them).
 */
internal data class DesktopPaths(
    val data: Path,
    val secretKey: Path,
    val cache: Path,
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
                        home.resolve(".cache").resolve("valroot"),
                    )
                DesktopOs.MACOS -> {
                    val root = home.resolve("Library").resolve("Application Support").resolve("Valroot")
                    DesktopPaths(
                        root.resolve("Data"),
                        root.resolve("Secrets").resolve(SECRET_KEY_FILE),
                        home.resolve("Library").resolve("Caches").resolve("Valroot"),
                    )
                }
                DesktopOs.WINDOWS -> {
                    val local =
                        environment("LOCALAPPDATA")?.takeIf { it.isNotBlank() }?.let { Path.of(it) }
                            ?: home.resolve("AppData").resolve("Local")
                    val root = local.resolve("Valroot")
                    DesktopPaths(root.resolve("Data"), root.resolve("Secrets").resolve(SECRET_KEY_FILE), root.resolve("Cache"))
                }
            }

        private const val SECRET_KEY_FILE = "device-secret.key"
    }
}
