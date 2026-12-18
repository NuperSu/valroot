package io.valroot.core.application

import io.valroot.core.application.NavigationDestination.ACCOUNTS
import io.valroot.core.application.NavigationDestination.ACTIVITY
import io.valroot.core.application.NavigationDestination.ALERTS
import io.valroot.core.application.NavigationDestination.ANALYSIS
import io.valroot.core.application.NavigationDestination.FAVORITES
import io.valroot.core.application.NavigationDestination.MARKETS
import io.valroot.core.application.NavigationDestination.PORTFOLIO
import io.valroot.core.backup.ByteArraySink
import io.valroot.core.storage.BundledSqliteDatabase
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class NavigationPreferencesTest {
    @Test
    fun rearrangingShortcutsKeepsTheConfiguredBounds() {
        val defaults = NavigationPreferences()
        assertEquals(listOf(PORTFOLIO, MARKETS, ANALYSIS), defaults.primary)
        assertEquals(defaults, defaults.move(PORTFOLIO, -1))
        assertEquals(defaults, defaults.move(FAVORITES, 1))
        assertEquals(defaults, defaults.show(ANALYSIS))
        val changed =
            defaults
                .hide(MARKETS)
                .show(ACTIVITY)
                .move(ACTIVITY, -1)
                .show(FAVORITES)
        assertEquals(listOf(PORTFOLIO, ACTIVITY, ANALYSIS, FAVORITES), changed.primary)
        assertEquals(changed, changed.show(ALERTS))
        val minimum = changed.hide(PORTFOLIO).hide(FAVORITES)
        assertEquals(listOf(ACTIVITY, ANALYSIS), minimum.primary)
        assertEquals(minimum, minimum.hide(ANALYSIS))
        assertFailsWith<IllegalArgumentException> { NavigationPreferences(listOf(ACCOUNTS, ACCOUNTS)) }
    }

    @Test
    fun preferencesSurviveReopeningTheDatabaseAndDecodeBackwardCompatibly() {
        val directory = Files.createTempDirectory("valroot-navigation")
        try {
            val path = directory.resolve("valroot.sqlite").toString()
            val custom = NavigationPreferences(listOf(FAVORITES, ANALYSIS, ALERTS, MARKETS))
            BundledSqliteDatabase(path).use { db ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                assertEquals(NavigationPreferences(), app.settings.navigation())
                app.settings.setNavigation(custom)
                app.settings.setLandingPage(LandingPage.INSIGHTS)
            }
            BundledSqliteDatabase(path).use { db ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                assertEquals(custom, app.settings.general().navigation)
                assertEquals(LandingPage.INSIGHTS, app.settings.general().landing)
                db.execute(
                    "UPDATE application_settings SET value=? WHERE key='primary_navigation'",
                    listOf("FAVORITES,future-destination,ANALYSIS,FAVORITES"),
                )
                assertEquals(listOf(FAVORITES, ANALYSIS), app.settings.navigation().primary)
                db.execute("UPDATE application_settings SET value='unknown' WHERE key='primary_navigation'")
                assertEquals(NavigationPreferences(), app.settings.navigation())
            }
        } finally {
            directory.toFile().deleteRecursively()
        }
    }

    @Test
    fun encryptedBackupsRetainShortcutsButDeviceSyncKeepsTheInstallationChoices() {
        val password = "navigation backup password".toCharArray()
        val incoming = NavigationPreferences(listOf(ACTIVITY, FAVORITES))
        val local = NavigationPreferences(listOf(ANALYSIS, PORTFOLIO, ALERTS))
        val now = { 1_800_000_000_000L }
        BundledSqliteDatabase(":memory:").use { sourceDb ->
            val source = PortfolioApplication(sourceDb, now)
            val before = ByteArraySink().also { source.backup.deviceSnapshot(it) }
            source.settings.setNavigation(incoming)
            source.settings.setLandingPage(LandingPage.FAVORITES)
            val after = ByteArraySink()
            val syncArchive = ByteArraySink()
            source.backup.deviceSnapshot(after, password, syncArchive)
            // Local presentation edits don't cause a new WebDAV snapshot.
            assertContentEquals(before.toByteArray(), after.toByteArray())

            BundledSqliteDatabase(":memory:").use { staging ->
                source.backup.restoreToStaging(staging, syncArchive.toByteArray(), password)
                val imported = PortfolioApplication(staging, now)
                assertEquals(NavigationPreferences(), imported.settings.navigation())
                assertEquals(LandingPage.MAIN, imported.settings.general().landing)
                // A peer running an older version might have included these keys in its transfer.
                imported.settings.setNavigation(incoming)
                imported.settings.setLandingPage(LandingPage.FAVORITES)
                BundledSqliteDatabase(":memory:").use { live ->
                    val device = PortfolioApplication(live, now)
                    device.settings.setNavigation(local)
                    device.settings.setLandingPage(LandingPage.INSIGHTS)
                    device.backup.carryDeviceSettings(staging, mapOf("navigation-test-baseline" to "record"))
                }
                assertEquals(local, imported.settings.navigation())
                assertEquals(LandingPage.INSIGHTS, imported.settings.general().landing)
            }

            BundledSqliteDatabase(":memory:").use { staging ->
                source.backup.restoreToStaging(staging, source.backup.export(password), password)
                val restored = PortfolioApplication(staging, now)
                assertEquals(incoming, restored.settings.navigation())
                assertEquals(LandingPage.FAVORITES, restored.settings.general().landing)
            }
        }
    }
}
