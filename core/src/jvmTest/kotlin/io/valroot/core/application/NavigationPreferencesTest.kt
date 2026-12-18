package io.valroot.core.application

import io.valroot.core.application.NavigationDestination.ACCOUNTS
import io.valroot.core.application.NavigationDestination.ACTIVITY
import io.valroot.core.application.NavigationDestination.ALERTS
import io.valroot.core.application.NavigationDestination.ANALYSIS
import io.valroot.core.application.NavigationDestination.FAVORITES
import io.valroot.core.application.NavigationDestination.MARKETS
import io.valroot.core.application.NavigationDestination.PORTFOLIO
import io.valroot.core.storage.BundledSqliteDatabase
import java.nio.file.Files
import kotlin.test.Test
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
}
