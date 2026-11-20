package io.valroot.ui

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import io.valroot.core.application.PortfolioApplication
import io.valroot.core.onboarding.OnboardingAction
import io.valroot.core.storage.BundledSqliteDatabase
import kotlin.test.Test

/** Settings › Devices & Data › Import exchange exports opens the import, in the app as shipped. */
@OptIn(ExperimentalTestApi::class)
class ExchangeImportEntryTest {
    @Test fun settingsOpensTheExchangeImport() {
        BundledSqliteDatabase(":memory:").use { db ->
            ModelWorkspaceRestorationTest.RestorationHost().use { host ->
                val app = PortfolioApplication(db) { 1_800_000_000_000L }
                app.settings.updateOnboarding(OnboardingAction.Skip)
                runDesktopComposeUiTest(width = 390, height = 844) {
                    setContent { ValrootApp(app, host) }
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("model-menu").fetchSemanticsNodes().isNotEmpty() }
                    openSettings()
                    openSettingsRow("settings-data")
                    openSettingsRow("settings-exchange-import")
                    waitUntil(timeoutMillis = 10_000) { onAllNodesWithTag("exchange-import-files").fetchSemanticsNodes().isNotEmpty() }
                }
            }
        }
    }
}
