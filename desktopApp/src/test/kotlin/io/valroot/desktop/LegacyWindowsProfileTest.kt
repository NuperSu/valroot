package io.valroot.desktop

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LegacyWindowsProfileTest {
    @Test fun onlyAnExistingLegacyWindowsDatabaseWithoutACurrentDatabaseNeedsANotice() {
        val home = Files.createTempDirectory("valroot-legacy-profile")
        try {
            val paths = DesktopPaths.of(DesktopOs.WINDOWS, home) { null }
            assertNull(legacyWindowsProfile(DesktopOs.WINDOWS, home, paths))
            val legacy = home.resolve(".local/share/valroot")
            Files.createDirectories(legacy)
            val file = legacy.resolve("portfolio.sqlite")
            Files.writeString(file, "untouched legacy database")
            assertEquals(legacy, legacyWindowsProfile(DesktopOs.WINDOWS, home, paths))
            assertNull(legacyWindowsProfile(DesktopOs.LINUX, home, paths))
            assertNull(legacyWindowsProfile(DesktopOs.MACOS, home, paths))
            val notice = legacyWindowsProfileNotice(legacy, paths.data)
            for (required in listOf(legacy.toString(), paths.data.toString(), "Back up", "Restore", "API keys", "privacy lock")) {
                assertTrue(required in notice)
            }
            Files.createDirectories(paths.data)
            Files.writeString(paths.data.resolve("portfolio.sqlite"), "current database")
            assertNull(legacyWindowsProfile(DesktopOs.WINDOWS, home, paths))
            assertEquals("untouched legacy database", Files.readString(file))
        } finally {
            home.toFile().deleteRecursively()
        }
    }
}
