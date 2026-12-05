package io.valroot.desktop

import java.nio.file.Files
import java.nio.file.Path

/** Detects the preview profile without opening, moving or changing its files. */
internal fun legacyWindowsProfile(
    os: DesktopOs,
    home: Path,
    paths: DesktopPaths,
): Path? {
    if (os != DesktopOs.WINDOWS || Files.exists(paths.data.resolve("portfolio.sqlite"))) return null
    return home.resolve(".local/share/valroot").takeIf { Files.isRegularFile(it.resolve("portfolio.sqlite")) }
}

internal fun legacyWindowsProfileNotice(
    legacy: Path,
    destination: Path,
): String =
    "A Valroot 1.0.0 Windows profile was found at $legacy. Its files are untouched. " +
        "This version uses $destination. To bring your portfolio here, open Valroot 1.0.0 and choose " +
        "Settings › Devices & Data › Back up, then return to this version and choose Settings › Devices & Data › Restore. " +
        "Keep the backup password. After restoring, enter your API keys again and set up the privacy lock again; " +
        "backups exclude API keys and the lock password."
