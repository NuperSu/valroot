package io.valroot.desktop

import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DesktopLocalFilesTest {
    private val home = Path.of("test home")
    private val demoDirectory = home.resolve("valroot-demo-123")

    @Test
    fun installedProfilesExposeOnlyDataAndLogFolders() {
        for (os in DesktopOs.entries) {
            val profile = DesktopPaths.of(os, home) { null }
            val visible = visibleLocalFiles(profile.data, profile.cache, demo = false, locked = false)

            assertEquals(DesktopLocalFiles(profile.data, profile.cache), visible, os.name)
        }
    }

    @Test
    fun demoShowsItsTemporaryFolderButNoRealProfileLogs() {
        val profile = DesktopPaths.of(DesktopOs.LINUX, home)

        assertEquals(DesktopLocalFiles(demoDirectory, null), visibleLocalFiles(demoDirectory, profile.cache, demo = true, locked = false))
    }

    @Test
    fun privacyLockSuppressesEitherKindOfProfile() {
        val profile = DesktopPaths.of(DesktopOs.LINUX, home)

        assertNull(visibleLocalFiles(profile.data, profile.cache, demo = false, locked = true))
        assertNull(visibleLocalFiles(demoDirectory, profile.cache, demo = true, locked = true))
    }
}
