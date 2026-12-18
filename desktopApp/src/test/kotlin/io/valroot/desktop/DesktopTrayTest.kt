package io.valroot.desktop

import java.awt.GraphicsEnvironment
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DesktopTrayTest {
    @Test
    fun closingQuitsByDefaultWithoutInstallingAnIconEvenWhenSupported() =
        withFixture { fixture ->
            fixture.tray.start()
            assertTrue(fixture.tray.supported)
            assertFalse(fixture.tray.enabled)
            assertEquals(0, fixture.platform.installs)
            fixture.tray.windowClosed()
            assertEquals(1, fixture.quits)
            assertTrue(fixture.visible)
        }

    @Test
    fun optInKeepsTheWindowRecoverableAndExplicitQuitStillExits() =
        withFixture { fixture ->
            fixture.tray.start()
            fixture.tray.setCloseToTray(true)
            assertTrue(fixture.preference.enabled)
            fixture.tray.windowClosed()
            assertFalse(fixture.visible)
            assertEquals(0, fixture.quits)

            fixture.platform.show()
            assertTrue(fixture.visible)
            fixture.platform.quit()
            assertEquals(1, fixture.quits)
            fixture.tray.close()
            assertEquals(1, fixture.platform.removals)
        }

    @Test
    fun aSavedOptInIsRestoredAndTurningItOffMakesCloseQuitAgain() =
        withFixture { fixture ->
            assertTrue(fixture.preference.save(true))
            fixture.tray.start()
            assertTrue(fixture.tray.enabled)
            fixture.tray.setCloseToTray(false)
            assertFalse(fixture.preference.enabled)
            assertEquals(1, fixture.platform.removals)
            fixture.tray.windowClosed()
            assertEquals(1, fixture.quits)
        }

    @Test
    fun noTrayOrFailedRegistrationDoesNotTurnCloseIntoHideEvenWithOptIn() =
        withFixture { fixture ->
            assertTrue(fixture.preference.save(true))
            fixture.platform.canInstall = false
            fixture.tray.start()
            assertFalse(fixture.tray.supported)
            fixture.tray.windowClosed()
            assertEquals(1, fixture.quits)

            fixture.platform.canInstall = true
            fixture.platform.isSupported = false
            fixture.tray.start()
            assertFalse(fixture.tray.supported)
            fixture.tray.windowClosed()
            assertEquals(2, fixture.quits)
            assertTrue(fixture.visible)
            assertTrue(fixture.preference.enabled, "keep the explicit preference for a later supported session")
        }

    @Test
    fun losingTheNativeTrayWhileHiddenRestoresTheWindowAndOrdinaryClose() =
        withFixture { fixture ->
            assertTrue(fixture.preference.save(true))
            fixture.tray.start()
            fixture.tray.windowClosed()
            assertFalse(fixture.visible)
            fixture.platform.disappear()
            assertTrue(fixture.visible)
            assertFalse(fixture.tray.enabled)
            assertEquals(1, fixture.platform.removals)
            fixture.tray.windowClosed()
            assertEquals(1, fixture.quits)
        }

    @Test
    fun aTrayWhichHasJustDisappearedCannotEndUpHidingTheWindow() =
        withFixture { fixture ->
            assertTrue(fixture.preference.save(true))
            fixture.tray.start()
            // The close event may be processed before AWT delivers its loss notification.
            fixture.platform.available = false
            fixture.tray.windowClosed()
            assertTrue(fixture.visible)
            assertEquals(1, fixture.quits)
        }

    @Test
    fun realAwtInHeadlessModeFallsBackToOrdinaryClose() {
        if (!GraphicsEnvironment.isHeadless()) return
        val directory = Files.createTempDirectory("valroot-tray-headless-")
        try {
            val preference = DesktopTrayPreference(directory)
            assertTrue(preference.save(true))
            var quit = false
            DesktopTray(preference, {}, { error("A headless app has no tray") }, {}, { quit = true }).use {
                it.start()
                assertFalse(it.supported)
                it.windowClosed()
            }
            assertTrue(quit)
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    private fun withFixture(test: (Fixture) -> Unit) {
        val directory = Files.createTempDirectory("valroot-close-to-tray-")
        try {
            val fixture = Fixture(DesktopTrayPreference(directory))
            fixture.tray.use { test(fixture) }
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    private class Fixture(
        val preference: DesktopTrayPreference,
    ) {
        val platform = FakeTray()
        var visible = true
        var quits = 0
        val tray =
            DesktopTray(
                preference,
                show = { visible = true },
                hide = { visible = false },
                restoreIfHidden = { if (!visible) visible = true },
                quit = { quits += 1 },
                platform,
            )
    }

    private class FakeTray : DesktopTrayPlatform {
        var isSupported = true
        var canInstall = true
        var available = true
        var installs = 0
        var removals = 0
        lateinit var show: () -> Unit
        lateinit var quit: () -> Unit
        private lateinit var lost: () -> Unit

        override fun supported(): Boolean = isSupported

        override fun install(
            show: () -> Unit,
            quit: () -> Unit,
            lost: () -> Unit,
        ): TrayIndicator? {
            installs += 1
            if (!canInstall) return null
            this.show = show
            this.quit = quit
            this.lost = lost
            return object : TrayIndicator {
                override val available: Boolean get() = this@FakeTray.available

                override fun close() {
                    removals += 1
                }
            }
        }

        fun disappear() {
            available = false
            lost()
        }
    }
}
