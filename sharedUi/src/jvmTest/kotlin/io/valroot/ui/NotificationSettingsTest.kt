package io.valroot.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test
import kotlin.test.assertEquals

@OptIn(ExperimentalTestApi::class)
class NotificationSettingsTest {
    @Test fun notificationSwitchesPersistAndTellTheHostOnEachChange() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { delegate ->
                val app = PortfolioApplication(db) { System.currentTimeMillis() }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                var notified = 0
                val host =
                    object : PlatformActions by delegate {
                        override fun notificationSettingsChanged() {
                            notified++
                        }
                    }
                runDesktopComposeUiTest(width = 600, height = 1400) {
                    setContent { Column { NotificationSettingsSection(app, host) } }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("notify-daily").fetchSemanticsNodes().isNotEmpty() }
                    // Market data is off, so price notifications say what they need.
                    onNodeWithText("Price notifications need market data in Markets. The daily update still works.").assertIsDisplayed()

                    onNodeWithTag("notify-daily").performClick()
                    waitUntil(timeoutMillis = 10_000) { app.notifications.preferences().dailyUpdate }
                    onNodeWithTag("notify-moves").performClick()
                    waitUntil(timeoutMillis = 10_000) { app.notifications.preferences().priceMoves }
                    onNodeWithTag("notify-extremes").performClick()
                    waitUntil(timeoutMillis = 10_000) { app.notifications.preferences().highsAndLows }
                    onNodeWithTag("notify-daily").performClick()
                    waitUntil(timeoutMillis = 10_000) { !app.notifications.preferences().dailyUpdate }
                    // The host hears about each change after it is saved.
                    waitUntil(timeoutMillis = 10_000) { notified == 4 }
                    assertEquals(4, notified)

                    onNodeWithText("No price alerts are on.").assertIsDisplayed()
                    onNodeWithText("No notifications yet.").assertIsDisplayed()
                    onNodeWithTag("notifications-check").performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("No new notifications.").fetchSemanticsNodes().isNotEmpty() }
                    assertEquals(4, notified, "Checking for notifications does not change settings")
                }
            }
        }
    }

    @Test fun addAlertSelectsACoinAndSavesFromSettings() {
        BundledSqliteDatabase(":memory:").use { db ->
            TestHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.market.setConsent(true)
                app.market.refreshFeeds({ url, _ ->
                    if (url.contains("/coins/markets")) {
                        """[{"id":"bitcoin","symbol":"btc","name":"Bitcoin","market_cap_rank":1,"current_price":90000}]"""
                    } else {
                        """{"coins":[]}"""
                    }
                })
                runDesktopComposeUiTest(width = 420, height = 860) {
                    setContent { Column { NotificationSettingsSection(app, host) } }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("notifications-add-alert").fetchSemanticsNodes().isNotEmpty() }
                    onNodeWithTag("notifications-add-alert").performClick()
                    onNodeWithTag("notification-alert-search").performTextInput("bitcoin")
                    onNodeWithTag("notification-alert-coin-bitcoin").performClick()
                    onNodeWithText("New Bitcoin price alert").assertIsDisplayed()
                    onNodeWithTag("alert-threshold").performTextInput("100000")
                    onNodeWithTag("alert-save").performClick()
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithText("1 price alert is on.").fetchSemanticsNodes().isNotEmpty() }
                    assertEquals(
                        "bitcoin",
                        app.notifications
                            .alerts()
                            .single()
                            .coinId,
                    )
                }
            }
        }
    }
}
